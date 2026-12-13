package org.privatedialer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors

/**
 * Archivio condiviso di rubrica e registro chiamate, uno per tutto il processo.
 *
 * Una sola lettura serve la schermata principale, la schermata di chiamata e le
 * registrazioni; se la schermata principale viene ricreata (tema, animazioni)
 * i dati restano e non si rileggono. Le letture avvengono su un unico thread.
 */
object Data {
    class Snapshot(
        val contacts: List<Contact>,
        val people: List<Contact>,
        val favorites: List<Contact>,
        val recents: List<RecentCall>,
        /** Impronta di rubrica e registro al momento della lettura. */
        val print: String,
        /** Impostazioni e permessi con cui è stata fatta la lettura. */
        val sig: String,
        private val byNumber: Map<String, Contact>,
    ) {
        fun contactFor(number: String): Contact? = byNumber[number]
    }

    @Volatile var snapshot: Snapshot? = null
        private set

    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "dati").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** Rilegge tutto in background e consegna il risultato sul thread grafico. */
    fun load(ctx: Context, sig: String, done: (Snapshot) -> Unit) {
        val app = ctx.applicationContext
        loader.execute {
            val s = runCatching { read(app, sig) }.getOrElse {
                Log.w(TAG, "lettura non riuscita", it)
                Snapshot(emptyList(), emptyList(), emptyList(), emptyList(), "", sig, emptyMap())
            }
            snapshot = s
            main.post { done(s) }
        }
    }

    /** Lavoro su rubrica o registro (per esempio eliminazioni), in coda alle letture. */
    fun io(task: () -> Unit) = loader.execute { runCatching(task).onFailure { Log.w(TAG, "operazione non riuscita", it) } }

    /** Controllo leggero: true se rubrica o registro sono cambiati rispetto all'ultima lettura. */
    fun checkChanged(ctx: Context, result: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        loader.execute {
            val now = runCatching { Contacts.fingerprint(app) }.getOrDefault("")
            val changed = now != snapshot?.print
            main.post { result(changed) }
        }
    }

    /** (nome, foto) dal numero: prima dai dati già letti, poi dalla rubrica di sistema. */
    fun lookup(ctx: Context, number: String): Pair<String, String?>? {
        if (number.isBlank()) return null
        snapshot?.let { s -> s.contactFor(key(number))?.let { return it.name to it.photo } }
        return Contacts.lookup(ctx, number)
    }

    /** Memoria scarsa: si libera tutto, alla prossima apertura si rilegge. */
    fun clear() {
        snapshot = null
    }

    /**
     * Chiave per riconoscere lo stesso numero scritto in modi diversi ("0445 539069", "+39 0445 539069"):
     * le ultime 9 cifre, come nel confronto in Rust; i numeri brevi (meno di 7 cifre) per intero.
     */
    internal fun key(number: String): String {
        val digits = runCatching { NativeCore.normalize(number) }.getOrDefault(number).filter { it in '0'..'9' }
        return if (digits.length < 7) digits else digits.takeLast(9)
    }

    @Volatile private var prunedAt = 0L
    @Volatile private var prunedDays = 0

    /**
     * Pulizia automatica del registro (spenta di default): elimina le chiamate più vecchie dei giorni scelti.
     * Al massimo una volta ogni 10 minuti, oppure subito se la scelta è cambiata. Da chiamare sul thread dei dati.
     */
    fun pruneCalls(app: Context) {
        val days = Prefs(app).callRetentionDays
        if (days <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (days == prunedDays && prunedAt != 0L && now - prunedAt < 10 * 60_000L) return
        prunedAt = now
        prunedDays = days
        val n = runCatching { Contacts.deleteCallsOlderThan(app, days) }
            .onFailure { Log.w(TAG, "pulizia del registro non riuscita", it) }.getOrDefault(0)
        Log.i(TAG, "pulizia registro: $n chiamate più vecchie di $days giorni eliminate")
    }

    private fun read(app: Context, sig: String): Snapshot {
        val t0 = SystemClock.elapsedRealtime()
        // prima della lettura: le chiamate scadute non compaiono nemmeno per un attimo
        pruneCalls(app)
        // impronta letta prima dei dati: un cambiamento a metà lettura viene visto al prossimo controllo
        val print = runCatching { Contacts.fingerprint(app) }.getOrDefault("")
        val contacts = runCatching { Contacts.all(app) }.getOrDefault(emptyList())
        Contacts.prepareSearch(contacts)
        val byNumber = HashMap<String, Contact>(contacts.size * 2)
        contacts.forEach { c ->
            val key = key(c.number)
            if (key.isNotEmpty()) byNumber.putIfAbsent(key, c)
        }
        val recents = runCatching { Contacts.recents(app) }.getOrDefault(emptyList())
        // Il nome salvato nel registro chiamate è una copia fatta al momento della chiamata e Android
        // non la aggiorna: un numero salvato (o rinominato) dopo resterebbe senza nome. Vale la rubrica attuale.
        recents.forEach { r ->
            val c = byNumber[key(r.number)] ?: return@forEach
            r.name = c.name
            if (c.photo != null) r.photo = c.photo
            r.typeLabel = c.typeLabel
        }
        if (Prefs(app).businessIds) recents.forEach { r ->
            if (r.name.isNullOrBlank() && r.number.isNotEmpty()) r.business = BusinessDb.name(app, r.number)
        }
        runCatching { markSuspects(app, recents) }.onFailure { Log.w(TAG, "sospetti spam non calcolati", it) }
        markBlocked(app, recents)
        Log.i(TAG, "ricarica: ${SystemClock.elapsedRealtime() - t0} ms, ${contacts.size} numeri in rubrica, ${recents.size} righe di registro")
        return Snapshot(contacts, Contacts.people(contacts), Contacts.favorites(contacts), recents, print, sig, byNumber)
    }

    /** "Sospetto spam" sui numeri non in rubrica che il filtro bloccherebbe (elenchi e call center). */
    private fun markSuspects(app: Context, recents: List<RecentCall>) {
        val p = Prefs(app)
        if (!p.spamEnabled) return
        val rows = recents.filter { it.name.isNullOrBlank() && it.number.isNotEmpty() }
        if (rows.isEmpty()) return
        val flags = NativeCore.spamSuspects(
            rows.joinToString("\n") { it.number.replace('\n', ' ') }, p.blockTelemarketing, p.countryCode,
            p.spamList + "\n" + SpamLists.combined(app), p.spamAllow,
        )
        rows.forEachIndexed { i, r -> r.spam = flags.getOrNull(i) == '1' }
    }

    /** "Bloccato" sui numeri della lista di blocco del telefono (una sola lettura della lista). */
    private fun markBlocked(app: Context, recents: List<RecentCall>) {
        runCatching { Blocked.expire(app) }
        val keys = Blocked.list(app).mapTo(HashSet()) { key(it.number) }.apply { remove("") }
        if (keys.isEmpty()) return
        recents.forEach { r -> if (r.number.isNotEmpty() && key(r.number) in keys) r.blocked = true }
    }

    private const val TAG = "Dialer"
}

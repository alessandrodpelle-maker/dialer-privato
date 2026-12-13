package org.privatedialer

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.BlockedNumberContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone

data class Contact(
    val id: Long,
    val name: String,
    val number: String,
    val typeLabel: String,
    val photo: String?,
    val starred: Boolean,
) {
    /** Nome in minuscolo, calcolato una volta sola (ricerca per testo). */
    val nameLower: String by lazy { name.lowercase() }
}

data class RecentCall(
    val id: Long,
    val number: String,
    /** Nome dalla rubrica attuale (o, se il numero non c'è, quello salvato nel registro). */
    var name: String?,
    val type: Int,
    val date: Long,
    val duration: Long,
    var photo: String?,
    var typeLabel: String,
    var count: Int = 1,
    /** Nome dell'attività (database OpenStreetMap) se il numero non è in rubrica. */
    var business: String? = null,
    /** In elenco spam o call center: "Sospetto spam" nei Recenti. */
    var spam: Boolean = false,
    /** Nella lista dei numeri bloccati del telefono: "Bloccato" nei Recenti. */
    var blocked: Boolean = false,
) {
    /** Id di tutte le chiamate raggruppate in questa riga (per eliminarle insieme). */
    val ids = ArrayList<Long>(1).apply { add(id) }
    /** Data e durata di ogni chiamata della riga, dalla più recente (per la finestra dei dettagli). */
    val calls = ArrayList<Pair<Long, Long>>(1).apply { add(date to duration) }
}

/** Accesso locale a rubrica, registro chiamate e numeri bloccati di sistema. */
object Contacts {
    private fun can(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    /** Tutti i numeri della rubrica, ordinati come scelto nelle impostazioni. */
    fun all(ctx: Context): List<Contact> {
        if (!can(ctx, Manifest.permission.READ_CONTACTS)) return emptyList()
        val prefs = Prefs(ctx)
        val nameCol = if (prefs.nameLastFirst) Phone.DISPLAY_NAME_ALTERNATIVE else Phone.DISPLAY_NAME_PRIMARY
        val sortCol = if (prefs.sortByLastName) Phone.SORT_KEY_ALTERNATIVE else Phone.SORT_KEY_PRIMARY
        val out = ArrayList<Contact>()
        ctx.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.CONTACT_ID, nameCol, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.PHOTO_THUMBNAIL_URI, Phone.STARRED),
            null, null, "$sortCol COLLATE LOCALIZED ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val label = Phone.getTypeLabel(ctx.resources, c.getInt(3), c.getString(4)).toString()
                out += Contact(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", label, c.getString(5), c.getInt(6) == 1)
            }
        }
        return out
    }

    /** Un contatto per persona (per la scheda Contatti). */
    fun people(all: List<Contact>): List<Contact> = all.distinctBy { it.id }

    fun favorites(all: List<Contact>): List<Contact> = all.filter { it.starred }.distinctBy { it.id }

    fun numbersOf(all: List<Contact>, id: Long): List<Contact> =
        all.filter { it.id == id }.distinctBy { NativeCore.normalize(it.number) }

    fun nameFor(ctx: Context, number: String): String? = lookup(ctx, number)?.first

    /** (nome, foto) dal numero. */
    fun lookup(ctx: Context, number: String): Pair<String, String?>? {
        if (number.isBlank() || !can(ctx, Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            ctx.contentResolver.query(
                uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI),
                null, null, null,
            )?.use { c -> if (c.moveToFirst()) (c.getString(0) ?: "") to c.getString(1) else null }
        }.getOrNull()
    }

    /** Cronologia, con le chiamate consecutive dello stesso numero raggruppate come in AOSP. */
    fun recents(ctx: Context, limit: Int = 300): List<RecentCall> {
        if (!can(ctx, Manifest.permission.READ_CALL_LOG)) return emptyList()
        val out = ArrayList<RecentCall>()
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.CACHED_PHOTO_URI,
                CallLog.Calls.CACHED_NUMBER_TYPE, CallLog.Calls.CACHED_NUMBER_LABEL,
            ),
            null, null, "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val number = c.getString(1) ?: ""
                val type = c.getInt(3)
                val last = out.lastOrNull()
                if (last != null && last.type == type && NativeCore.sameNumber(last.number, number)) {
                    last.count++
                    last.ids += c.getLong(0)
                    last.calls += c.getLong(4) to c.getLong(5)
                    continue
                }
                // tipo di numero solo per i contatti in rubrica; "Personalizzato" senza etichetta non dice nulla
                val label = when {
                    c.isNull(7) || c.getString(2).isNullOrBlank() -> ""
                    c.getInt(7) == Phone.TYPE_CUSTOM && c.getString(8).isNullOrBlank() -> ""
                    else -> Phone.getTypeLabel(ctx.resources, c.getInt(7), c.getString(8)).toString()
                }
                out += RecentCall(c.getLong(0), number, c.getString(2), type, c.getLong(4), c.getLong(5), c.getString(6), label)
            }
        }
        return out
    }

    fun deleteCallsFrom(ctx: Context, number: String) {
        if (!can(ctx, Manifest.permission.WRITE_CALL_LOG)) return
        runCatching { ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls.NUMBER} = ?", arrayOf(number)) }
    }

    /**
     * Impronta leggera di rubrica e registro (ultimo id/aggiornamento e numero di righe).
     * Serve a capire al ritorno nell'app se qualcosa è cambiato anche quando gli avvisi
     * di sistema non arrivano (app congelata in background dalle versioni recenti di Android).
     */
    fun fingerprint(ctx: Context): String {
        val calls = if (!can(ctx, Manifest.permission.READ_CALL_LOG)) "-" else runCatching {
            ctx.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID), null, null, "${CallLog.Calls._ID} DESC")
                ?.use { c -> (if (c.moveToFirst()) c.getLong(0) else 0L).toString() + "/" + c.count } ?: "?"
        }.getOrDefault("?")
        val people = if (!can(ctx, Manifest.permission.READ_CONTACTS)) "-" else runCatching {
            val col = ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP
            ctx.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(col), null, null, "$col DESC")
                ?.use { c -> (if (c.moveToFirst()) c.getLong(0) else 0L).toString() + "/" + c.count } ?: "?"
        }.getOrDefault("?")
        return "$calls|$people"
    }

    /** Elimina dal registro le chiamate indicate. Restituisce quante ne ha eliminate. */
    fun deleteCalls(ctx: Context, ids: Collection<Long>): Int {
        if (ids.isEmpty() || !can(ctx, Manifest.permission.WRITE_CALL_LOG)) return 0
        var n = 0
        ids.chunked(200).forEach { chunk ->
            n += ctx.contentResolver.delete(
                CallLog.Calls.CONTENT_URI, "${CallLog.Calls._ID} IN (${chunk.joinToString(",")})", null,
            )
        }
        return n
    }

    /** Elimina dal registro le chiamate più vecchie di [days] giorni. Restituisce quante ne ha eliminate. */
    fun deleteCallsOlderThan(ctx: Context, days: Int): Int {
        if (days <= 0 || !can(ctx, Manifest.permission.WRITE_CALL_LOG)) return 0
        val limit = System.currentTimeMillis() - days * 86_400_000L
        if (limit <= 0) return 0 // orologio del telefono non valido: meglio non toccare nulla
        return ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls.DATE} < $limit", null)
    }

    fun clearCallLog(ctx: Context) {
        if (!can(ctx, Manifest.permission.WRITE_CALL_LOG)) return
        runCatching { ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, null, null) }
    }

    /** Ricerca smart-dial: cifre → T9 in Rust; testo → nome o numero. */
    /** Elenco per cui è stato preparato l'indice T9 in Rust (stesso ordine). */
    @Volatile private var indexed: List<Contact>? = null

    /** Da chiamare fuori dal thread grafico dopo ogni caricamento della rubrica. */
    fun prepareSearch(contacts: List<Contact>) {
        val sb = StringBuilder(contacts.size * 32)
        contacts.forEach { c ->
            sb.append(c.name.replace('\n', ' ').replace('\u0001', ' ')).append('\u0001')
                .append(c.number.replace('\n', ' ')).append('\n')
        }
        runCatching { NativeCore.t9SetContacts(sb.toString()) }.onSuccess { indexed = contacts }
    }

    fun search(contacts: List<Contact>, query: String, limit: Int = 50): List<Contact> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val digitsOnly = q.all { it.isDigit() || it == '+' || it == '*' || it == '#' }
        val scored = if (digitsOnly) {
            // una sola chiamata a Rust per tutta la rubrica, se l'indice corrisponde a questo elenco
            val all = if (indexed === contacts) NativeCore.t9ScoreAll(q)?.takeIf { it.size == contacts.size } else null
            if (all != null) contacts.asSequence().mapIndexed { i, c -> c to all[i] }
            else contacts.asSequence().map { it to NativeCore.t9Score(q, it.name, it.number) }
        } else {
            val low = q.lowercase()
            contacts.asSequence().map {
                val n = it.nameLower
                it to when {
                    n.startsWith(low) -> 3
                    n.split(' ').any { w -> w.startsWith(low) } -> 2
                    n.contains(low) -> 1
                    else -> -1
                }
            }
        }
        return scored.filter { it.second >= 0 }
            .sortedWith(compareByDescending<Pair<Contact, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
            .distinctBy { NativeCore.normalize(it.number) }
            .take(limit)
            .toList()
    }
}

/** Numeri bloccati di sistema (BlockedNumberContract): accessibili al dialer predefinito. */
object Blocked {
    data class Entry(val id: Long, val number: String)

    /** Cresce a ogni blocco o sblocco fatto dal dialer: i Recenti si ricaricano per mostrare "Bloccato". */
    @Volatile var rev = 0
        private set

    fun available(ctx: Context) = runCatching { BlockedNumberContract.canCurrentUserBlockNumbers(ctx) }.getOrDefault(false)

    fun list(ctx: Context): List<Entry> = runCatching {
        val out = ArrayList<Entry>()
        ctx.contentResolver.query(
            BlockedNumberContract.BlockedNumbers.CONTENT_URI,
            arrayOf(BlockedNumberContract.BlockedNumbers.COLUMN_ID, BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER),
            null, null, null,
        )?.use { c -> while (c.moveToNext()) out += Entry(c.getLong(0), c.getString(1) ?: "") }
        out
    }.getOrDefault(emptyList())

    /**
     * Blocca il numero; con [untilMs] > 0 si sblocca da solo a quell'ora (vedi [expire]).
     * Un blocco senza scadenza toglie l'eventuale scadenza di prima per lo stesso numero.
     */
    fun add(ctx: Context, number: String, untilMs: Long = 0): Boolean = runCatching {
        val v = ContentValues().apply { put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number) }
        ctx.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, v) != null
    }.getOrDefault(false).also {
        if (it) {
            rev++
            setTimer(ctx, number, untilMs)
        }
    }

    fun remove(ctx: Context, id: Long) {
        runCatching {
            ctx.contentResolver.delete(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                "${BlockedNumberContract.BlockedNumbers.COLUMN_ID} = ?", arrayOf(id.toString()),
            )
        }
        rev++
    }

    fun isBlocked(ctx: Context, number: String) =
        runCatching { BlockedNumberContract.isBlocked(ctx, number) }.getOrDefault(false)

    // ---------- blocchi a tempo ----------

    /** Durate proposte quando si blocca un numero, in ore (0 = per sempre). */
    val DURATIONS = listOf(24, 24 * 7, 0)

    fun durationLabel(hours: Int) = when (hours) {
        0 -> tr("Per sempre")
        24 -> tr("Per 24 ore")
        else -> tr("Per 7 giorni")
    }

    /** Scadenza in ms per un blocco di [hours] ore da adesso (0 = per sempre). */
    fun untilFor(hours: Int) = if (hours <= 0) 0L else System.currentTimeMillis() + hours * 3_600_000L

    private class Timer(val until: Long, val number: String)

    private fun timers(p: Prefs): List<Timer> = p.blockedUntil.lineSequence().mapNotNull { l ->
        val t = l.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
        val n = l.substringAfter('\t', "").trim()
        if (n.isEmpty()) null else Timer(t, n)
    }.toList()

    private fun save(p: Prefs, list: List<Timer>) {
        p.blockedUntil = list.joinToString("\n") { "${it.until}\t${it.number.replace('\n', ' ')}" }
    }

    private fun same(a: String, b: String) = a == b || runCatching { NativeCore.sameNumber(a, b) }.getOrDefault(false)

    /** Imposta (o toglie, con 0) la scadenza del blocco di [number] e riprogramma lo sblocco. */
    @Synchronized
    fun setTimer(ctx: Context, number: String, untilMs: Long) {
        val p = Prefs(ctx)
        val old = timers(p)
        if (untilMs <= 0 && old.none { same(it.number, number) }) return
        val list = old.filterNot { same(it.number, number) } + listOfNotNull(if (untilMs > 0) Timer(untilMs, number) else null)
        save(p, list)
        schedule(ctx, list.minOfOrNull { it.until })
    }

    /** "il 14/12/26 alle 09:30" per i messaggi e l'elenco dei bloccati. */
    fun untilLabel(ctx: Context, ms: Long): String {
        val d = java.util.Date(ms)
        return tr("il {0} alle {1}", android.text.format.DateFormat.getDateFormat(ctx).format(d), android.text.format.DateFormat.getTimeFormat(ctx).format(d))
    }

    /** Ora in cui il numero si sbloccherà da solo, o null se il blocco è per sempre. */
    fun until(ctx: Context, number: String): Long? = timers(Prefs(ctx)).firstOrNull { same(it.number, number) }?.until

    /**
     * Sblocca i numeri il cui blocco a tempo è scaduto e programma il prossimo controllo.
     * Si chiama all'avvio dell'app, alla sveglia di [BlockExpiryReceiver] e prima di leggere i Recenti.
     * Senza accesso alla lista di blocco (dialer non predefinito) non tocca niente e riprova la volta dopo.
     */
    @Synchronized
    fun expire(ctx: Context) {
        val p = Prefs(ctx)
        val all = timers(p)
        if (all.isEmpty()) return
        if (!available(ctx)) return
        val now = System.currentTimeMillis()
        val current = list(ctx)
        // le scadenze dei numeri già sbloccati a mano non servono più
        val live = all.filter { t -> current.any { same(it.number, t.number) } }
        val (due, keep) = live.partition { it.until <= now }
        due.forEach { t -> current.filter { same(it.number, t.number) }.forEach { remove(ctx, it.id) } }
        if (due.isNotEmpty()) android.util.Log.i("Dialer", "blocchi a tempo scaduti: ${due.size}")
        if (keep.size != all.size) save(p, keep)
        schedule(ctx, keep.minOfOrNull { it.until })
    }

    /** Sveglia non esatta (nessun permesso in più): basta che lo sblocco arrivi entro qualche minuto. */
    private fun schedule(ctx: Context, at: Long?) {
        val am = ctx.getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = android.app.PendingIntent.getBroadcast(
            ctx, 0, android.content.Intent(ctx, BlockExpiryReceiver::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            if (at == null) am.cancel(pi)
            else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}

/** Sveglia dei blocchi a tempo: sblocca i numeri scaduti fuori dal thread principale. */
class BlockExpiryReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent?) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread({
            try { runCatching { Blocked.expire(app) } } finally { pending.finish() }
        }, "block-expiry").start()
    }
}

/** Preferiti (stella della rubrica di sistema): lettura e modifica per numero. */
object Favorites {
    /** (id contatto, è preferito) per il numero, o null se non è in rubrica. */
    fun state(ctx: android.content.Context, number: String): Pair<Long, Boolean>? = runCatching {
        if (number.isEmpty() || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        // stessa corrispondenza dei nomi nei Recenti (ultime 9 cifre): funziona anche con prefissi scritti diversamente
        Data.snapshot?.contactFor(Data.key(number))?.let { return it.id to it.starred }
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.STARRED), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) to (c.getInt(1) == 1) else null }
    }.getOrNull()

    /** true se la modifica è riuscita. */
    fun set(ctx: android.content.Context, contactId: Long, starred: Boolean): Boolean = runCatching {
        val v = android.content.ContentValues().apply { put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0) }
        ctx.contentResolver.update(
            ContactsContract.Contacts.CONTENT_URI, v, "${ContactsContract.Contacts._ID} = ?", arrayOf(contactId.toString()),
        ) > 0
    }.getOrDefault(false)
}

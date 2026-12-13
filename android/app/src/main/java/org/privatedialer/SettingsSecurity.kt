package org.privatedialer

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

// Impostazioni: Sicurezza e privacy (spam, numeri bloccati, blocco app).

/** Sicurezza e privacy: filtro spam e ID chiamante, numeri bloccati, blocco dell'app. */
internal fun SettingsActivity.security() {
    header(tr("Chiamate indesiderate"))
    val lists = SpamLists.all(this).count { it.enabled }
    row(
        tr("Filtro spam e ID chiamante"),
        (if (prefs.spamEnabled) tr("Attivo") else tr("Disattivato")) + (if (lists > 0) tr(" · {0} liste", lists) else "") +
            (if (prefs.businessIds) tr(" · riconosce le attività") else ""),
        R.drawable.ic_report,
    ) { open("spam") }
    val blocked = if (Blocked.available(this)) Blocked.list(this).size else -1
    row(
        tr("Numeri bloccati"),
        if (blocked < 0) tr("Disponibile quando il dialer è l'app Telefono predefinita") else if (blocked == 1) tr("1 numero") else tr("{0} numeri", blocked),
        R.drawable.ic_block,
    ) { open("blocked") }

    header(tr("Blocco app"))
    lock()

    header(tr("Schermo e notifiche"))
    switchRow(
        tr("Blocca gli screenshot"),
        tr("Niente screenshot o registrazioni dello schermo nell'app, e anteprima nascosta tra le app recenti"),
        { prefs.blockScreenshots }, iconRes = R.drawable.ic_screenshot_block,
    ) { prefs.blockScreenshots = it; recreate() }
    switchRow(
        tr("Notifiche discrete sulla schermata di blocco"),
        tr("A telefono bloccato le notifiche non mostrano nomi e numeri"),
        { prefs.discreetLock }, iconRes = R.drawable.ic_lock_screen,
    ) { prefs.discreetLock = it }

    header(tr("Cronologia chiamate"))
    callRetention()

    header(tr("Backup"))
    backupRow()
}

/** "1 giorno", "1 settimana", "1 mese" o "N giorni". */
private fun retentionLabel(days: Int) = when (days) {
    1 -> tr("1 giorno")
    7 -> tr("1 settimana")
    30 -> tr("1 mese")
    else -> tr("{0} giorni", days)
}

/** Eliminazione automatica delle chiamate vecchie dal registro (spenta di default). */
internal fun SettingsActivity.callRetention() {
    val presets = listOf(0 to tr("Mai"), 1 to tr("Dopo 1 giorno"), 7 to tr("Dopo 1 settimana"), 30 to tr("Dopo 1 mese"))
    val cur = prefs.callRetentionDays
    val custom = presets.none { it.first == cur }
    val opts = presets + (-1 to (if (custom) tr("Personalizzato: dopo {0} giorni", cur) else tr("Personalizzato…")))
    choice(tr("Elimina automaticamente le chiamate"), opts, if (custom) -1 else cur, iconRes = R.drawable.ic_auto_delete) { v ->
        when {
            v == 0 -> prefs.callRetentionDays = 0
            v > 0 -> confirmCallRetention(v)
            else -> {
                val input = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    hint = tr("Giorni (1-3650)")
                    if (custom) setText(cur.toString())
                }
                AlertDialog.Builder(this).setTitle(tr("Dopo quanti giorni"))
                    .setView(vbox(input).apply { setPadding(dp(20), dp(8), dp(20), 0) })
                    .setPositiveButton(tr("Salva")) { _, _ ->
                        val d = input.text.toString().toIntOrNull()
                        if (d == null || d !in 1..3650) Toast.makeText(this, tr("Inserisci un numero di giorni tra 1 e 3650"), Toast.LENGTH_LONG).show()
                        else confirmCallRetention(d)
                    }
                    .setNegativeButton(tr("Annulla"), null).show()
            }
        }
    }
}

/**
 * Chiede conferma solo se la scelta elimina chiamate in più rispetto a prima (attivazione o periodo più breve):
 * le chiamate eliminate non si recuperano. La pulizia parte subito.
 */
private fun SettingsActivity.confirmCallRetention(days: Int) {
    val old = prefs.callRetentionDays
    fun apply() {
        prefs.callRetentionDays = days
        Data.io { Data.pruneCalls(applicationContext) }
        build()
    }
    if (days == old) return
    if (old in 1 until days) { apply(); return }
    AlertDialog.Builder(this).setTitle(tr("Eliminare le chiamate vecchie?"))
        .setMessage(tr("Le chiamate più vecchie di {0} verranno eliminate dal registro del telefono, adesso e poi automaticamente. Non si possono recuperare.\n\nLe registrazioni non vengono toccate: hanno la loro scadenza in Registrazione.", retentionLabel(days)))
        .setPositiveButton(tr("Elimina")) { _, _ -> apply() }
        .setNegativeButton(tr("Annulla"), null).show()
}

internal fun SettingsActivity.blocked() {
    if (!Blocked.available(this)) {
        note(tr("Per gestire i numeri bloccati il dialer deve essere l'app Telefono predefinita."))
        return
    }
    note(tr("Non riceverai chiamate né messaggi da questi numeri. L'elenco è quello di sistema, condiviso con l'app SMS."))
    row(tr("Aggiungi un numero"), null, R.drawable.ic_block) {
        editText(tr("Blocca numero"), "", false, tr("Numero di telefono")) { if (it.isNotBlank()) Blocked.add(this, it.trim()) }
    }
    Blocked.expire(this)
    Blocked.list(this).forEach { e ->
        val until = Blocked.until(this, e.number)
        val sub = if (until != null) tr("Si sblocca da solo {0}. Tocca per sbloccare ora", Blocked.untilLabel(this, until)) else tr("Tocca per sbloccare")
        row(e.number, sub, R.drawable.ic_phone_locked) {
            AlertDialog.Builder(this).setMessage(tr("Sbloccare {0}?", e.number))
                .setPositiveButton(tr("Sblocca")) { _, _ -> Blocked.remove(this, e.id); Blocked.setTimer(this, e.number, 0); build() }
                .setNegativeButton(tr("Annulla"), null).show()
        }
    }
}

internal fun SettingsActivity.spam() {
    note(tr("Il filtro funziona solo sul telefono: nessun numero viene inviato a servizi esterni."))
    switchRow(tr("Filtra chiamate spam"), null, { prefs.spamEnabled }, iconRes = R.drawable.ic_report) { prefs.spamEnabled = it }
    val on = prefs.spamEnabled
    header(tr("ID chiamante"))
    switchRow(
        tr("Riconosci le attività commerciali"),
        if (!BusinessDb.available(this)) tr("Database non incluso in questa versione")
        else if (prefs.countryCode != "39") tr("Database disponibile solo per l'Italia")
        else tr("Nome di negozi e uffici da OpenStreetMap, cercato sul telefono"),
        { prefs.businessIds }, iconRes = R.drawable.ic_store
    ) { prefs.businessIds = it }

    header(tr("Chiamate in uscita"))
    switchRow(tr("Avvisa prima dei numeri a pagamento"), tr("Chiede conferma prima di chiamare un numero italiano a sovrapprezzo (892, 893, 894, 895, 899, da 1240 a 1299)"), { prefs.premiumWarn }, iconRes = R.drawable.ic_warning) { prefs.premiumWarn = it }

    header(tr("Regole"))
    switchRow(tr("Non bloccare mai i contatti"), tr("I numeri in rubrica passano sempre, anche se sono esteri o in una lista antispam"), { prefs.neverBlockContacts }, on, iconRes = R.drawable.ic_verified_user) { prefs.neverBlockContacts = it }
    switchRow(tr("Blocca numeri nascosti"), tr("Chiamate con ID chiamante privato"), { prefs.blockHidden }, on, iconRes = R.drawable.ic_visibility_off) { prefs.blockHidden = it }
    switchRow(tr("Blocca i call center"), tr("Numeri che iniziano con 0843 (sondaggi) o 0844 (telemarketing)"), { prefs.blockTelemarketing }, on, iconRes = R.drawable.ic_report) { prefs.blockTelemarketing = it }
    if (on) choice(tr("Numeri non in rubrica"), listOf(0 to tr("Fanno squillare il telefono"), 1 to tr("Silenziati: niente squillo, restano nei Recenti"), 2 to tr("Bloccati: passano solo i tuoi contatti")), prefs.unknownMode, iconRes = R.drawable.ic_person_off) { prefs.unknownMode = it }
    else row(tr("Numeri non in rubrica"), null, R.drawable.ic_person_off, null)
    switchRow(tr("Blocca numeri esteri"), tr("Numeri con prefisso diverso da +{0}", prefs.countryCode), { prefs.blockForeign }, on, iconRes = R.drawable.ic_public) { prefs.blockForeign = it }
    if (prefs.blockForeign) row(tr("Paesi esteri consentiti"), foreignAllowedLabel(), R.drawable.ic_check_circle, if (on) ({ pickForeignAllowed() }) else null)
    switchRow(tr("Numeri falsificati"), tr("Quando la verifica dell'operatore (STIR/SHAKEN) fallisce. Nessun dato esce dal telefono"), { prefs.flagSpoofed }, on, iconRes = R.drawable.ic_gpp_bad) { prefs.flagSpoofed = it }
    switchRow(tr("Prefissi esteri a rischio"), tr("Chiamate \"squillo e riattacca\" da paesi spesso usati per truffe"), { prefs.flagRiskyPrefixes }, on, iconRes = R.drawable.ic_warning) { prefs.flagRiskyPrefixes = it }
    if (prefs.flagRiskyPrefixes) row(tr("Modifica prefissi a rischio"), null, iconRes = R.drawable.ic_edit) {
        editText(tr("Prefissi a rischio (uno per riga)"), prefs.riskyPrefixes, true) { prefs.riskyPrefixes = it }
    }
    row(tr("Paese di utilizzo"), countryLabel(), R.drawable.ic_globe) { pickCountry() }
    header(tr("Liste antispam"))
    val lists = SpamLists.all(this)
    if (lists.isEmpty()) note(tr("Nessuna lista importata. Le liste sono file di testo che puoi scaricare o preparare tu."))
    val df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
    lists.forEach { l ->
        val parts = mutableListOf(
            if (l.enabled) tr("{0} numeri", l.count) else tr("disattivata"),
            if (l.updated > 0) tr("agg. ") + df.format(java.util.Date(l.updated)) else tr("mai aggiornata"),
        )
        if (l.auto) parts += tr("automatica")
        if (l.error != null) parts += "⚠ ${l.error}"
        row(l.name, parts.joinToString(" · "), R.drawable.ic_list) { listActions(l) }
    }
    row(tr("Aggiungi lista da file"), tr("File .txt o .csv, da questo telefono o da un'app di sincronizzazione"), R.drawable.ic_note_add) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/csv", "application/octet-stream"))
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, SettingsActivity.REQ_LIST) }
            .onFailure { Toast.makeText(this, tr("Nessuna app per scegliere i file"), Toast.LENGTH_LONG).show() }
    }
    row(tr("Come preparare una lista"), tr("Formato, esempi e aggiornamento automatico"), R.drawable.ic_help) {
        AlertDialog.Builder(this).setTitle(tr("Liste antispam")).setMessage(SpamLists.FORMAT_HELP)
            .setPositiveButton("OK", null).show()
            .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }
    if (lists.isNotEmpty()) row(tr("Aggiorna tutte ora"), null, R.drawable.ic_refresh) { refreshLists(lists) }

    header(tr("Lista personale"))
    val listCount = prefs.spamList.lines().count { it.substringBefore('#').isNotBlank() }
    row(tr("Elenco personale"), tr("{0} schemi · es. +39899* blocca i numeri a sovrapprezzo", listCount), iconRes = R.drawable.ic_rule) {
        editText(tr("Elenco spam (uno per riga)"), prefs.spamList, true) { prefs.spamList = it }
    }
    row(tr("Blocca un prefisso"), tr("Tutti i numeri che iniziano così, es. 0571"), iconRes = R.drawable.ic_block) {
        editText(tr("Blocca un prefisso"), "", false, tr("Es. 0571 oppure +44")) { addPrefix(it) }
    }
    val allowCount = prefs.spamAllow.lines().count { it.substringBefore('#').isNotBlank() }
    row(tr("Eccezioni"), tr("{0} numeri sempre consentiti", allowCount), iconRes = R.drawable.ic_check_circle) {
        editText(tr("Sempre consentiti (uno per riga)"), prefs.spamAllow, true) { prefs.spamAllow = it }
    }
    header(tr("Azione"))
    choice(tr("Cosa fare con lo spam"), listOf(0 to tr("Rifiuta la chiamata"), 1 to tr("Lascia squillare in silenzio, con \"Sospetto spam\""), 2 to tr("Fai squillare, mostrando \"Sospetto spam\"")), prefs.spamAction, iconRes = R.drawable.ic_pan_tool) { prefs.spamAction = it }
    switchRow(tr("Non registrare nella cronologia"), tr("Le chiamate rifiutate non compaiono nei Recenti"), { prefs.spamSkipLog }, on && prefs.spamAction == 0, iconRes = R.drawable.ic_history_off) { prefs.spamSkipLog = it }
    switchRow(tr("Avvisa delle chiamate bloccate"), tr("Notifica silenziosa"), { prefs.spamNotify }, on && prefs.spamAction == 0, iconRes = R.drawable.ic_notifications) { prefs.spamNotify = it }
}

internal fun SettingsActivity.foreignAllowedLabel(): String {
    val names = prefs.foreignAllowed.map { Country.name(it) }.sorted()
    return when {
        names.isEmpty() -> tr("Nessuno: tocca per scegliere i paesi che possono chiamarti")
        names.size <= 3 -> names.joinToString(", ")
        else -> names.take(2).joinToString(", ") + " " + tr("e altri {0}", names.size - 2)
    }
}

/** Paesi esteri che passano il blocco degli esteri (scelta multipla; le altre regole valgono ancora). */
internal fun SettingsActivity.pickForeignAllowed() {
    val home = prefs.countryCode
    val list = Country.all().filter { it.third != home }
    val checked = list.map { it.first in prefs.foreignAllowed }.toBooleanArray()
    AlertDialog.Builder(this).setTitle(tr("Paesi esteri consentiti"))
        .setMultiChoiceItems(list.map { "${it.second} (+${it.third})" }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
        .setPositiveButton(tr("Salva")) { _, _ ->
            prefs.foreignAllowed = list.filterIndexed { i, _ -> checked[i] }.map { it.first }.toSet()
            build()
        }
        .setNegativeButton(tr("Annulla"), null).show()
}

/** Aggiunge "<prefisso>*" all'elenco personale (almeno 3 cifre: un prefisso corto bloccherebbe troppo). */
internal fun SettingsActivity.addPrefix(input: String) {
    val p = input.trim().filter { it.isDigit() || it == '+' }.let { if (it.startsWith("+")) "+" + it.drop(1).filter(Char::isDigit) else it }
    if (p.count(Char::isDigit) < 3) {
        if (input.isNotBlank()) Toast.makeText(this, tr("Scrivi almeno 3 cifre"), Toast.LENGTH_LONG).show()
        return
    }
    val prefs = Prefs(this)
    if (prefs.spamList.lineSequence().any { it.substringBefore('#').trim() == "$p*" }) return
    prefs.spamList = prefs.spamList.trimEnd() + "\n$p*   # " + tr("prefisso") + "\n"
    Toast.makeText(this, tr("Bloccati i numeri che iniziano con {0}", p), Toast.LENGTH_SHORT).show()
}

internal fun SettingsActivity.listActions(l: SpamList) {
    iconMenu(l.name, listOf(
        MenuEntry(R.drawable.ic_refresh, tr("Aggiorna ora")) { refreshLists(listOf(l)) },
        MenuEntry(R.drawable.ic_toggle, if (l.enabled) tr("Disattiva") else tr("Attiva")) { SpamLists.setEnabled(this, l.id, !l.enabled); build() },
        MenuEntry(R.drawable.ic_update, if (l.auto) tr("Aggiornamento automatico: disattiva") else tr("Aggiornamento automatico: attiva")) {
            SpamLists.setAuto(this, l.id, !l.auto); build()
        },
        MenuEntry(R.drawable.ic_delete, tr("Elimina")) {
            AlertDialog.Builder(this).setMessage(tr("Eliminare la lista \"{0}\"?", l.name))
                .setPositiveButton(tr("Elimina")) { _, _ -> SpamLists.delete(this, l.id); build() }
                .setNegativeButton(tr("Annulla"), null).show()
        },
    ))
}

internal fun SettingsActivity.refreshLists(lists: List<SpamList>) {
    Thread {
        val res = lists.map { it.name to SpamLists.refreshOne(applicationContext, it) }
        runOnUiThread {
            val msg = res.joinToString("\n") { (n, c) -> if (c >= 0) tr("{0}: {1} numeri", n, c) else tr("{0}: non aggiornata", n) }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            build()
        }
    }.start()
}

internal fun SettingsActivity.lock() {
    note(tr("Chiede di sbloccare il dialer quando lo apri. La schermata di chiamata non è mai bloccata: puoi sempre rispondere, e dal blocco puoi chiamare il 112."))
    choice(
        tr("Metodo di sblocco"),
        listOf(
            AppLock.OFF to tr("Nessuno"),
            AppLock.SYSTEM to tr("Impronta, volto o PIN del telefono"),
            AppLock.PIN to tr("PIN dell'app"),
            AppLock.SWIPE to tr("Scorrimento (contro le aperture accidentali)"),
        ),
        prefs.lockMode, iconRes = R.drawable.ic_lock
    ) { m ->
        when (m) {
            AppLock.PIN -> askNewPin { prefs.lockMode = AppLock.PIN; AppLock.markUnlocked(); build() }
            AppLock.SYSTEM -> {
                val km = getSystemService(android.app.KeyguardManager::class.java)
                if (km?.isDeviceSecure != true) {
                    Toast.makeText(this, tr("Imposta prima un blocco schermo nel telefono"), Toast.LENGTH_LONG).show()
                } else Security.requireUnlock(this, tr("Conferma")) { prefs.lockMode = m; AppLock.markUnlocked(); build() }
            }
            else -> { prefs.lockMode = m; AppLock.markUnlocked() }
        }
    }
    if (prefs.lockMode == AppLock.PIN) row(tr("Cambia PIN"), null, iconRes = R.drawable.ic_pin) { askNewPin { build() } }
    val presets = listOf(0 to tr("Subito"), 15 to tr("15 secondi"), 30 to tr("30 secondi"), 60 to tr("1 minuto"), 300 to tr("5 minuti"))
    val cur = prefs.lockTimeoutSec
    val custom = presets.none { it.first == cur }
    val opts = presets + (-1 to (if (custom) tr("Personalizzato: {0} min", cur / 60) else tr("Personalizzato…")))
    choice(tr("Blocca di nuovo dopo"), opts, if (custom) -1 else cur, iconRes = R.drawable.ic_lock_clock) { v ->
        if (v >= 0) prefs.lockTimeoutSec = v
        else {
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = tr("Minuti (1-1440)")
                if (custom) setText((cur / 60).toString())
            }
            AlertDialog.Builder(this).setTitle(tr("Tempo personalizzato"))
                .setView(vbox(input).apply { setPadding(dp(20), dp(8), dp(20), 0) })
                .setPositiveButton(tr("Salva")) { _, _ ->
                    val m = input.text.toString().toIntOrNull()
                    if (m == null || m !in 1..1440) Toast.makeText(this, tr("Inserisci un numero di minuti tra 1 e 1440"), Toast.LENGTH_LONG).show()
                    else { prefs.lockTimeoutSec = m * 60; build() }
                }
                .setNegativeButton(tr("Annulla"), null).show()
        }
    }
}

internal fun SettingsActivity.askNewPin(onSet: () -> Unit) {
    fun field(h: String) = EditText(this).apply {
        hint = h
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    }
    val a = field(tr("Nuovo PIN (almeno 4 cifre)"))
    val b = field(tr("Ripeti il PIN"))
    AlertDialog.Builder(this).setTitle(tr("PIN dell'app"))
        .setView(vbox(a, b).apply { setPadding(dp(20), dp(8), dp(20), 0) })
        .setPositiveButton(tr("Salva")) { _, _ ->
            val p = a.text.toString()
            when {
                p.length < 4 -> Toast.makeText(this, tr("Il PIN deve avere almeno 4 cifre"), Toast.LENGTH_LONG).show()
                p != b.text.toString() -> Toast.makeText(this, tr("I due PIN non coincidono"), Toast.LENGTH_LONG).show()
                else -> { AppLock.setPin(this, p); onSet() }
            }
        }
        .setNegativeButton(tr("Annulla"), null).show()
}

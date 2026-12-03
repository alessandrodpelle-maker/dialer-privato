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
    header("Chiamate indesiderate")
    val lists = SpamLists.all(this).count { it.enabled }
    row(
        "Filtro spam e ID chiamante",
        (if (prefs.spamEnabled) "Attivo" else "Disattivato") + (if (lists > 0) " · $lists liste" else "") +
            (if (prefs.businessIds) " · riconosce le attività" else ""),
        R.drawable.ic_report,
    ) { open("spam") }
    val blocked = if (Blocked.available(this)) Blocked.list(this).size else -1
    row(
        "Numeri bloccati",
        if (blocked < 0) "Disponibile quando il dialer è l'app Telefono predefinita" else if (blocked == 1) "1 numero" else "$blocked numeri",
        R.drawable.ic_block,
    ) { open("blocked") }

    header("Blocco app")
    lock()
}

internal fun SettingsActivity.blocked() {
    if (!Blocked.available(this)) {
        note("Per gestire i numeri bloccati il dialer deve essere l'app Telefono predefinita.")
        return
    }
    note("Non riceverai chiamate né messaggi da questi numeri. L'elenco è quello di sistema, condiviso con l'app SMS.")
    row("Aggiungi un numero", null, R.drawable.ic_block) {
        editText("Blocca numero", "", false, "Numero di telefono") { if (it.isNotBlank()) Blocked.add(this, it.trim()) }
    }
    Blocked.list(this).forEach { e ->
        row(e.number, "Tocca per sbloccare", R.drawable.ic_phone_locked) {
            AlertDialog.Builder(this).setMessage("Sbloccare ${e.number}?")
                .setPositiveButton("Sblocca") { _, _ -> Blocked.remove(this, e.id); build() }
                .setNegativeButton("Annulla", null).show()
        }
    }
}

internal fun SettingsActivity.spam() {
    note("Il filtro funziona solo sul telefono: nessun numero viene inviato a servizi esterni.")
    switchRow("Filtra chiamate spam", null, { prefs.spamEnabled }, iconRes = R.drawable.ic_report) { prefs.spamEnabled = it }
    val on = prefs.spamEnabled
    header("ID chiamante")
    switchRow(
        "Riconosci le attività commerciali",
        if (!BusinessDb.available(this)) "Database non incluso in questa versione"
        else if (prefs.countryCode != "39") "Database disponibile solo per l'Italia"
        else "Nome di negozi e uffici da OpenStreetMap, cercato sul telefono",
        { prefs.businessIds }, iconRes = R.drawable.ic_store
    ) { prefs.businessIds = it }

    header("Regole")
    switchRow("Blocca numeri nascosti", "Chiamate con ID chiamante privato", { prefs.blockHidden }, on, iconRes = R.drawable.ic_visibility_off) { prefs.blockHidden = it }
    switchRow("Blocca numeri non in rubrica", "Passano solo i tuoi contatti", { prefs.blockUnknown }, on, iconRes = R.drawable.ic_person_off) { prefs.blockUnknown = it }
    switchRow("Blocca numeri esteri", "Numeri con prefisso diverso da +${prefs.countryCode}", { prefs.blockForeign }, on, iconRes = R.drawable.ic_public) { prefs.blockForeign = it }
    switchRow("Numeri falsificati", "Quando la verifica dell'operatore (STIR/SHAKEN) fallisce. Nessun dato esce dal telefono", { prefs.flagSpoofed }, on, iconRes = R.drawable.ic_gpp_bad) { prefs.flagSpoofed = it }
    switchRow("Prefissi esteri a rischio", "Chiamate \"squillo e riattacca\" da paesi spesso usati per truffe", { prefs.flagRiskyPrefixes }, on, iconRes = R.drawable.ic_warning) { prefs.flagRiskyPrefixes = it }
    if (prefs.flagRiskyPrefixes) row("Modifica prefissi a rischio", null, iconRes = R.drawable.ic_edit) {
        editText("Prefissi a rischio (uno per riga)", prefs.riskyPrefixes, true) { prefs.riskyPrefixes = it }
    }
    row("Paese di utilizzo", countryLabel(), R.drawable.ic_globe) { pickCountry() }
    header("Liste antispam")
    val lists = SpamLists.all(this)
    if (lists.isEmpty()) note("Nessuna lista importata. Le liste sono file di testo che puoi scaricare o preparare tu.")
    val df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
    lists.forEach { l ->
        val parts = mutableListOf(
            if (l.enabled) "${l.count} numeri" else "disattivata",
            if (l.updated > 0) "agg. " + df.format(java.util.Date(l.updated)) else "mai aggiornata",
        )
        if (l.auto) parts += "automatica"
        if (l.error != null) parts += "⚠ ${l.error}"
        row(l.name, parts.joinToString(" · "), R.drawable.ic_list) { listActions(l) }
    }
    row("Aggiungi lista da file", "File .txt o .csv, da questo telefono o da un'app di sincronizzazione", R.drawable.ic_note_add) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/csv", "application/octet-stream"))
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, SettingsActivity.REQ_LIST) }
            .onFailure { Toast.makeText(this, "Nessuna app per scegliere i file", Toast.LENGTH_LONG).show() }
    }
    row("Come preparare una lista", "Formato, esempi e aggiornamento automatico", R.drawable.ic_help) {
        AlertDialog.Builder(this).setTitle("Liste antispam").setMessage(SpamLists.FORMAT_HELP)
            .setPositiveButton("OK", null).show()
            .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }
    if (lists.isNotEmpty()) row("Aggiorna tutte ora", null, R.drawable.ic_refresh) { refreshLists(lists) }

    header("Lista personale")
    val listCount = prefs.spamList.lines().count { it.substringBefore('#').isNotBlank() }
    row("Elenco personale", "$listCount schemi · es. +39899* blocca i numeri a sovrapprezzo", iconRes = R.drawable.ic_rule) {
        editText("Elenco spam (uno per riga)", prefs.spamList, true) { prefs.spamList = it }
    }
    val allowCount = prefs.spamAllow.lines().count { it.substringBefore('#').isNotBlank() }
    row("Eccezioni", "$allowCount numeri sempre consentiti", iconRes = R.drawable.ic_check_circle) {
        editText("Sempre consentiti (uno per riga)", prefs.spamAllow, true) { prefs.spamAllow = it }
    }
    header("Azione")
    choice("Cosa fare con lo spam", listOf(0 to "Rifiuta la chiamata", 1 to "Lascia squillare in silenzio, con \"Sospetto spam\"", 2 to "Fai squillare, mostrando \"Sospetto spam\""), prefs.spamAction, iconRes = R.drawable.ic_pan_tool) { prefs.spamAction = it }
    switchRow("Non registrare nella cronologia", "Le chiamate rifiutate non compaiono nei Recenti", { prefs.spamSkipLog }, on && prefs.spamAction == 0, iconRes = R.drawable.ic_history_off) { prefs.spamSkipLog = it }
    switchRow("Avvisa delle chiamate bloccate", "Notifica silenziosa", { prefs.spamNotify }, on && prefs.spamAction == 0, iconRes = R.drawable.ic_notifications) { prefs.spamNotify = it }
}

internal fun SettingsActivity.listActions(l: SpamList) {
    iconMenu(l.name, listOf(
        MenuEntry(R.drawable.ic_refresh, "Aggiorna ora") { refreshLists(listOf(l)) },
        MenuEntry(R.drawable.ic_toggle, if (l.enabled) "Disattiva" else "Attiva") { SpamLists.setEnabled(this, l.id, !l.enabled); build() },
        MenuEntry(R.drawable.ic_update, if (l.auto) "Aggiornamento automatico: disattiva" else "Aggiornamento automatico: attiva") {
            SpamLists.setAuto(this, l.id, !l.auto); build()
        },
        MenuEntry(R.drawable.ic_delete, "Elimina") {
            AlertDialog.Builder(this).setMessage("Eliminare la lista \"${l.name}\"?")
                .setPositiveButton("Elimina") { _, _ -> SpamLists.delete(this, l.id); build() }
                .setNegativeButton("Annulla", null).show()
        },
    ))
}

internal fun SettingsActivity.refreshLists(lists: List<SpamList>) {
    Thread {
        val res = lists.map { it.name to SpamLists.refreshOne(applicationContext, it) }
        runOnUiThread {
            val msg = res.joinToString("\n") { (n, c) -> if (c >= 0) "$n: $c numeri" else "$n: non aggiornata" }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            build()
        }
    }.start()
}

internal fun SettingsActivity.lock() {
    note("Chiede di sbloccare il dialer quando lo apri. La schermata di chiamata non è mai bloccata: puoi sempre rispondere, e dal blocco puoi chiamare il 112.")
    choice(
        "Metodo di sblocco",
        listOf(
            AppLock.OFF to "Nessuno",
            AppLock.SYSTEM to "Impronta, volto o PIN del telefono",
            AppLock.PIN to "PIN dell'app",
            AppLock.SWIPE to "Scorrimento (contro le aperture accidentali)",
        ),
        prefs.lockMode, iconRes = R.drawable.ic_lock
    ) { m ->
        when (m) {
            AppLock.PIN -> askNewPin { prefs.lockMode = AppLock.PIN; AppLock.markUnlocked(); build() }
            AppLock.SYSTEM -> {
                val km = getSystemService(android.app.KeyguardManager::class.java)
                if (km?.isDeviceSecure != true) {
                    Toast.makeText(this, "Imposta prima un blocco schermo nel telefono", Toast.LENGTH_LONG).show()
                } else Security.requireUnlock(this, "Conferma") { prefs.lockMode = m; AppLock.markUnlocked(); build() }
            }
            else -> { prefs.lockMode = m; AppLock.markUnlocked() }
        }
    }
    if (prefs.lockMode == AppLock.PIN) row("Cambia PIN", null, iconRes = R.drawable.ic_pin) { askNewPin { build() } }
    val presets = listOf(0 to "Subito", 15 to "15 secondi", 30 to "30 secondi", 60 to "1 minuto", 300 to "5 minuti")
    val cur = prefs.lockTimeoutSec
    val custom = presets.none { it.first == cur }
    val opts = presets + (-1 to (if (custom) "Personalizzato: ${cur / 60} min" else "Personalizzato…"))
    choice("Blocca di nuovo dopo", opts, if (custom) -1 else cur, iconRes = R.drawable.ic_lock_clock) { v ->
        if (v >= 0) prefs.lockTimeoutSec = v
        else {
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = "Minuti (1-1440)"
                if (custom) setText((cur / 60).toString())
            }
            AlertDialog.Builder(this).setTitle("Tempo personalizzato")
                .setView(vbox(input).apply { setPadding(dp(20), dp(8), dp(20), 0) })
                .setPositiveButton("Salva") { _, _ ->
                    val m = input.text.toString().toIntOrNull()
                    if (m == null || m !in 1..1440) Toast.makeText(this, "Inserisci un numero di minuti tra 1 e 1440", Toast.LENGTH_LONG).show()
                    else { prefs.lockTimeoutSec = m * 60; build() }
                }
                .setNegativeButton("Annulla", null).show()
        }
    }
}

internal fun SettingsActivity.askNewPin(onSet: () -> Unit) {
    fun field(h: String) = EditText(this).apply {
        hint = h
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    }
    val a = field("Nuovo PIN (almeno 4 cifre)")
    val b = field("Ripeti il PIN")
    AlertDialog.Builder(this).setTitle("PIN dell'app")
        .setView(vbox(a, b).apply { setPadding(dp(20), dp(8), dp(20), 0) })
        .setPositiveButton("Salva") { _, _ ->
            val p = a.text.toString()
            when {
                p.length < 4 -> Toast.makeText(this, "Il PIN deve avere almeno 4 cifre", Toast.LENGTH_LONG).show()
                p != b.text.toString() -> Toast.makeText(this, "I due PIN non coincidono", Toast.LENGTH_LONG).show()
                else -> { AppLock.setPin(this, p); onSet() }
            }
        }
        .setNegativeButton("Annulla", null).show()
}

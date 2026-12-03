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

// Impostazioni: pagina principale, Aspetto, Chiamate, Rete e SIM.

/** Sei sezioni, ognuna con la sua icona e lo stato attuale sotto il titolo. */
internal fun SettingsActivity.main() {
    val theme = listOf("tema di sistema", "tema chiaro", "tema scuro").getOrElse(prefs.theme) { "tema di sistema" }
    val anim = listOf("animazioni complete", "animazioni limitate", "animazioni disattivate").getOrElse(prefs.animations) { "" }
    row("Aspetto", "${theme.replaceFirstChar { it.uppercase() }} · $anim", R.drawable.ic_palette) { open("display") }
    val answer = listOf("scorri in verticale", "scorri in orizzontale", "pulsanti").getOrElse(prefs.answerStyle) { "" }
    row("Chiamate", "Risposta: $answer · risposte rapide, suoni, segreteria", R.drawable.ic_call) { open("calls") }
    row("Rete e SIM", "Account, VoLTE, chiamate Wi-Fi, deviazioni", R.drawable.ic_signal) { open("network") }
    row(
        "Registrazione",
        (if (prefs.autoRecord) "Automatica" else "Manuale") + " · ${prefs.format.label} · " + if (prefs.encrypt) "cifrate" else "in chiaro",
        R.drawable.ic_mic,
    ) { open("recording") }
    row(
        "Sicurezza e privacy",
        "Spam: " + (if (prefs.spamEnabled) "attivo" else "spento") + " · Blocco app: " + (if (prefs.lockMode == AppLock.OFF) "spento" else "attivo"),
        R.drawable.ic_shield,
    ) { open("security") }
    val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
    row("Informazioni", "Versione $v · licenze, batteria", R.drawable.ic_info) { open("about") }
}

internal fun SettingsActivity.display() {
    header("Tema e animazioni")
    choice("Tema", listOf(0 to "Predefinito di sistema", 1 to "Chiaro", 2 to "Scuro"), prefs.theme, iconRes = R.drawable.ic_brightness) {
        prefs.theme = it; recreate()
    }
    choice("Animazioni", listOf(0 to "Complete", 1 to "Limitate (più reattiva)", 2 to "Disattivate (massima reattività)"), prefs.animations, iconRes = R.drawable.ic_animation) {
        prefs.animations = it; recreate()
    }
    header("Contatti e Recenti")
    choice("Ordina per", listOf(false to "Nome", true to "Cognome"), prefs.sortByLastName, iconRes = R.drawable.ic_sort) { prefs.sortByLastName = it }
    choice("Formato nome", listOf(false to "Prima il nome", true to "Prima il cognome"), prefs.nameLastFirst, iconRes = R.drawable.ic_badge) { prefs.nameLastFirst = it }
    switchRow("Durata delle chiamate nei Recenti", "Mostra quanto è durata ogni chiamata nell'elenco", { prefs.showCallDuration }, iconRes = R.drawable.ic_timer) { prefs.showCallDuration = it }
}

internal fun SettingsActivity.quick() {
    note("Messaggi inviati quando rifiuti una chiamata con \"Messaggio\". Li invia l'app SMS predefinita.")
    prefs.quickResponses().forEachIndexed { i, r ->
        row(r, null, R.drawable.ic_message) { editText("Risposta rapida", r, false) { prefs.setQuickResponse(i, it) } }
    }
    row("Ripristina predefinite", null, iconRes = R.drawable.ic_restore) { Prefs.DEFAULT_QR.forEachIndexed { i, s -> prefs.setQuickResponse(i, s) }; build() }
}

/** Chiamate: risposta, messaggi, suoni del tastierino, segreteria. */
internal fun SettingsActivity.calls() {
    header("Risposta")
    choice(
        "Come rispondere",
        listOf(
            0 to "Scorri in verticale (su rispondi, giù rifiuta)",
            1 to "Scorri in orizzontale (destra rispondi, sinistra rifiuta)",
            2 to "Pulsanti (tocca Rispondi o Rifiuta)",
        ),
        prefs.answerStyle, iconRes = R.drawable.ic_swipe
    ) { prefs.answerStyle = it }
    val qr = prefs.quickResponses()
    row("Risposte rapide", "${qr.size} messaggi per rifiutare con un SMS", R.drawable.ic_quickreply) { open("quick") }

    header("Suoni e tastierino")
    row("Suoneria e vibrazione del telefono", "Si cambiano nelle impostazioni audio di sistema", R.drawable.ic_volume_up) { Telephony.openSounds(this) }
    note("La suoneria di un singolo contatto si sceglie tenendo premuto il contatto › Card di chiamata e suoneria.")
    switchRow("Toni del tastierino", "Suono alla pressione dei tasti (disattivato per discrezione)", { prefs.dialpadTones }, iconRes = R.drawable.ic_dialpad) { prefs.dialpadTones = it }
    switchRow("Vibrazione del tastierino", null, { prefs.dialpadHaptics }, iconRes = R.drawable.ic_vibration) { prefs.dialpadHaptics = it }
    choice("Durata toni DTMF in chiamata", listOf(false to "Normale", true to "Lunghi (finché tieni premuto)"), prefs.longDtmf, iconRes = R.drawable.ic_settings_phone) { prefs.longDtmf = it }

    header("Segreteria")
    row("Segreteria", Telephony.voicemailNumber(this), R.drawable.ic_voicemail) { Telephony.openVoicemail(this) }
}

internal fun SettingsActivity.countryLabel(): String {
    val iso = Country.currentIso(this)
    val base = "${Country.name(iso)} (+${Country.codeOf(iso) ?: "?"})"
    return if (prefs.country.isEmpty()) "Automatico (da SIM): $base" else base
}

/** Paese di utilizzo: decide il prefisso di casa e come si toglie lo 0 iniziale. */
internal fun SettingsActivity.pickCountry() {
    val sim = Country.simIso(this)
    val auto = "Automatico (da SIM)" + (sim?.let { ": ${Country.name(it)} (+${Country.codeOf(it)})" } ?: "")
    val list = Country.all()
    val labels = listOf(auto) + list.map { "${it.second} (+${it.third})" }
    val idx = if (prefs.country.isEmpty()) 0 else list.indexOfFirst { it.first == prefs.country } + 1
    AlertDialog.Builder(this).setTitle("Paese di utilizzo")
        .setSingleChoiceItems(labels.toTypedArray(), idx.coerceAtLeast(0)) { d, i ->
            prefs.country = if (i == 0) "" else list[i - 1].first
            BusinessDb.clearCache(); d.dismiss(); build()
        }.setNegativeButton("Annulla", null).show()
}

/** Rete e SIM: account, VoIP, VoLTE, Wi-Fi, operatore, accessibilità di sistema. */
internal fun SettingsActivity.network() {
    header("Paese")
    row("Paese di utilizzo", countryLabel(), R.drawable.ic_globe) { pickCountry() }
    note("Serve per riconoscere i numeri nazionali ed esteri, il filtro spam e il prefisso dei numeri senza +.")

    header("Account di chiamata")
    val accounts = Telephony.accounts(this)
    val opts = listOf("" to "Chiedi ogni volta") + accounts.map { Telephony.serialize(it.handle) to it.label }
    choice("Effettua chiamate con", opts, prefs.callAccount, iconRes = R.drawable.ic_call) { prefs.callAccount = it }
    accounts.forEach { a ->
        row(a.label, if (a.isSim) "SIM" else "VoIP / app esterna", if (a.isSim) R.drawable.ic_sim_card else R.drawable.ic_sip, null)
    }
    row("Gestisci account di chiamata", "Attiva o disattiva SIM e account VoIP", iconRes = R.drawable.ic_manage_accounts) { Telephony.openCallingAccounts(this) }

    header("VoIP")
    note(
        "Il dialer non ha accesso a Internet. Per le chiamate VoIP/SIP installa un'app open source " +
            "che si registra come account di chiamata di Android (per esempio Linphone o Baresip): " +
            "comparirà qui sopra e potrai sceglierla per chiamare. Le sue chiamate in arrivo appariranno in questo dialer."
    )

    header("Rete")
    val privileged = Prefs.isPrivileged(this)
    val volte = Telephony.volteEnabled()
    if (privileged && volte != null) {
        switchRow("Chiamate LTE avanzate (VoLTE)", "Migliore qualità audio e dati durante le chiamate", { volte }, iconRes = R.drawable.ic_lte) {
            if (!Telephony.setVolte(it)) Toast.makeText(this, "Il telefono non permette di cambiarlo da qui", Toast.LENGTH_LONG).show()
        }
    } else {
        row("Chiamate LTE avanzate (VoLTE)", stateText(volte) + " · apre le impostazioni di rete", iconRes = R.drawable.ic_lte) { Telephony.openMobileNetwork(this) }
    }
    val wfc = Telephony.wifiCallingEnabled()
    if (privileged && wfc != null) {
        switchRow("Chiamate Wi-Fi", "Chiama tramite Wi-Fi quando la rete mobile è debole", { wfc }, iconRes = R.drawable.ic_wifi_calling) {
            if (!Telephony.setWifiCalling(it)) Toast.makeText(this, "Il telefono non permette di cambiarlo da qui", Toast.LENGTH_LONG).show()
        }
    } else {
        row("Chiamate Wi-Fi", stateText(wfc) + " · apre le impostazioni di sistema", iconRes = R.drawable.ic_wifi_calling) { Telephony.openWifiCalling(this) }
    }
    if (!privileged) note("Con il modulo Magisk (modalità root) VoLTE e chiamate Wi-Fi si attivano direttamente da qui.")
    row("Rete mobile", "Modalità di rete preferita, roaming", iconRes = R.drawable.ic_network_cell) { Telephony.openMobileNetwork(this) }

    header("Operatore")
    row("Deviazione, avviso di chiamata, ID chiamante", "Impostazioni di chiamata dell'operatore", iconRes = R.drawable.ic_forward) { Telephony.openCarrierCallSettings(this) }

    header("Accessibilità")
    row("TTY e apparecchi acustici", "Impostazioni di sistema per l'accessibilità delle chiamate", iconRes = R.drawable.ic_accessibility) { Telephony.openAccessibility(this) }
}

internal fun SettingsActivity.stateText(v: Boolean?) = when (v) { true -> "Attive"; false -> "Disattivate"; null -> "Stato non leggibile" }

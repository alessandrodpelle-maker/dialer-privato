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
    val theme = listOf(tr("tema di sistema"), tr("tema chiaro"), tr("tema scuro")).getOrElse(prefs.theme) { tr("tema di sistema") }
    val anim = listOf(tr("animazioni complete"), tr("animazioni limitate"), tr("animazioni disattivate")).getOrElse(prefs.animations) { "" }
    row(tr("Aspetto"), "${theme.replaceFirstChar { it.uppercase() }} · $anim", R.drawable.ic_palette) { open("display") }
    val answer = listOf(tr("scorri in verticale"), tr("scorri in orizzontale"), tr("pulsanti")).getOrElse(prefs.answerStyle) { "" }
    row(tr("Chiamate"), tr("Risposta: {0} · risposte rapide, suoni, segreteria", answer), R.drawable.ic_call) { open("calls") }
    row(tr("Rete e SIM"), tr("Account, VoLTE, chiamate Wi-Fi, deviazioni"), R.drawable.ic_signal) { open("network") }
    row(
        tr("Registrazione"),
        (if (prefs.autoRecord) tr("Automatica") else tr("Manuale")) + " · ${prefs.format.label} · " + if (prefs.encrypt) tr("cifrate") else tr("in chiaro"),
        R.drawable.ic_mic,
    ) { open("recording") }
    row(
        tr("Sicurezza e privacy"),
        tr("Spam: ") + (if (prefs.spamEnabled) tr("attivo") else tr("spento")) + tr(" · Blocco app: ") + (if (prefs.lockMode == AppLock.OFF) tr("spento") else tr("attivo")),
        R.drawable.ic_shield,
    ) { open("security") }
    val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
    row(tr("Informazioni"), tr("Versione {0} · licenze, batteria", v), R.drawable.ic_info) { open("about") }
}

internal fun SettingsActivity.display() {
    header(tr("Tema e animazioni"))
    choice(tr("Tema"), listOf(0 to tr("Predefinito di sistema"), 1 to tr("Chiaro"), 2 to tr("Scuro")), prefs.theme, iconRes = R.drawable.ic_brightness) {
        prefs.theme = it; recreate()
    }
    choice(tr("Animazioni"), listOf(0 to tr("Complete"), 1 to tr("Limitate (più reattiva)"), 2 to tr("Disattivate (massima reattività)")), prefs.animations, iconRes = R.drawable.ic_animation) {
        prefs.animations = it; recreate()
    }
    accentRow()
    header(tr("Lingua"))
    val cur = prefs.language
    val langs = listOf("" to tr("Automatica (lingua del telefono)")) + I18n.LANGS
    choice(tr("Lingua dell'app"), langs, cur, iconRes = R.drawable.ic_translate) { code ->
        if (code == cur) return@choice
        prefs.language = code
        I18n.ensure(this)
        App.createChannels(this)
        // si ricostruiscono tutte le schermate nella nuova lingua
        startActivities(arrayOf(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            Intent(this, SettingsActivity::class.java),
            Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "display"),
        ))
    }
    if (I18n.experimental) note(tr("Traduzione sperimentale: se trovi errori, segnalali da Informazioni › Segnala un bug."))

    header(tr("Contatti e Recenti"))
    choice(tr("Ordina per"), listOf(false to tr("Nome"), true to tr("Cognome")), prefs.sortByLastName, iconRes = R.drawable.ic_sort) { prefs.sortByLastName = it }
    choice(tr("Formato nome"), listOf(false to tr("Prima il nome"), true to tr("Prima il cognome")), prefs.nameLastFirst, iconRes = R.drawable.ic_badge) { prefs.nameLastFirst = it }
    switchRow(tr("Durata delle chiamate nei Recenti"), tr("Mostra quanto è durata ogni chiamata nell'elenco"), { prefs.showCallDuration }, iconRes = R.drawable.ic_timer) { prefs.showCallDuration = it }
}

internal fun SettingsActivity.quick() {
    note(tr("Messaggi inviati quando rifiuti una chiamata con \"Messaggio\". Li invia l'app SMS predefinita."))
    prefs.quickResponses().forEachIndexed { i, r ->
        row(r, null, R.drawable.ic_message) { editText(tr("Risposta rapida"), r, false) { prefs.setQuickResponse(i, it) } }
    }
    row(tr("Ripristina predefinite"), null, iconRes = R.drawable.ic_restore) { Prefs.DEFAULT_QR.forEachIndexed { i, s -> prefs.setQuickResponse(i, s) }; build() }
}

/** Chiamate: risposta, messaggi, suoni del tastierino, segreteria. */
internal fun SettingsActivity.calls() {
    header(tr("Risposta"))
    choice(
        tr("Come rispondere"),
        listOf(
            0 to tr("Scorri in verticale (su rispondi, giù rifiuta)"),
            1 to tr("Scorri in orizzontale (destra rispondi, sinistra rifiuta)"),
            2 to tr("Pulsanti (tocca Rispondi o Rifiuta)"),
        ),
        prefs.answerStyle, iconRes = R.drawable.ic_swipe
    ) { prefs.answerStyle = it }
    val qr = prefs.quickResponses()
    row(tr("Risposte rapide"), tr("{0} messaggi per rifiutare con un SMS", qr.size), R.drawable.ic_quickreply) { open("quick") }
    row(tr("Chiamata rapida"), tr("{0} tasti assegnati · pressione lunga da 2 a 9", SpeedDial.all(this).size), R.drawable.ic_flash_on) { open("speed") }
    row(tr("Non disturbare programmato"), quietSummary(), R.drawable.ic_do_not_disturb) { open("quiet") }

    header(tr("Suoni e tastierino"))
    row(tr("Suoneria e vibrazione del telefono"), tr("Si cambiano nelle impostazioni audio di sistema"), R.drawable.ic_volume_up) { Telephony.openSounds(this) }
    note(tr("La suoneria di un singolo contatto si sceglie tenendo premuto il contatto › Card di chiamata e suoneria."))
    switchRow(tr("Toni del tastierino"), tr("Suono alla pressione dei tasti (disattivato per discrezione)"), { prefs.dialpadTones }, iconRes = R.drawable.ic_dialpad) { prefs.dialpadTones = it }
    switchRow(tr("Vibrazione del tastierino"), null, { prefs.dialpadHaptics }, iconRes = R.drawable.ic_vibration) { prefs.dialpadHaptics = it }
    choice(tr("Durata toni DTMF in chiamata"), listOf(false to tr("Normale"), true to tr("Lunghi (finché tieni premuto)")), prefs.longDtmf, iconRes = R.drawable.ic_settings_phone) { prefs.longDtmf = it }

    header(tr("Segreteria"))
    row(tr("Segreteria"), Telephony.voicemailNumber(this), R.drawable.ic_voicemail) { Telephony.openVoicemail(this) }
}

internal fun SettingsActivity.countryLabel(): String {
    val iso = Country.currentIso(this)
    val base = "${Country.name(iso)} (+${Country.codeOf(iso) ?: "?"})"
    return if (prefs.country.isEmpty()) tr("Automatico (da SIM): {0}", base) else base
}

/** Paese di utilizzo: decide il prefisso di casa e come si toglie lo 0 iniziale. */
internal fun SettingsActivity.pickCountry() {
    val sim = Country.simIso(this)
    val auto = tr("Automatico (da SIM)") + (sim?.let { ": ${Country.name(it)} (+${Country.codeOf(it)})" } ?: "")
    val list = Country.all()
    val labels = listOf(auto) + list.map { "${it.second} (+${it.third})" }
    val idx = if (prefs.country.isEmpty()) 0 else list.indexOfFirst { it.first == prefs.country } + 1
    AlertDialog.Builder(this).setTitle(tr("Paese di utilizzo"))
        .setSingleChoiceItems(labels.toTypedArray(), idx.coerceAtLeast(0)) { d, i ->
            prefs.country = if (i == 0) "" else list[i - 1].first
            BusinessDb.clearCache(); d.dismiss(); build()
        }.setNegativeButton(tr("Annulla"), null).show()
}

/** Rete e SIM: account, VoIP, VoLTE, Wi-Fi, operatore, accessibilità di sistema. */
internal fun SettingsActivity.network() {
    header(tr("Paese"))
    row(tr("Paese di utilizzo"), countryLabel(), R.drawable.ic_globe) { pickCountry() }
    note(tr("Serve per riconoscere i numeri nazionali ed esteri, il filtro spam e il prefisso dei numeri senza +."))

    header(tr("Account di chiamata"))
    val accounts = Telephony.accounts(this)
    val opts = listOf("" to tr("Chiedi ogni volta")) + accounts.map { Telephony.serialize(it.handle) to it.label }
    choice(tr("Effettua chiamate con"), opts, prefs.callAccount, iconRes = R.drawable.ic_call) { prefs.callAccount = it }
    accounts.forEach { a ->
        row(a.label, if (a.isSim) "SIM" else tr("VoIP / app esterna"), if (a.isSim) R.drawable.ic_sim_card else R.drawable.ic_sip, null)
    }
    row(tr("Gestisci account di chiamata"), tr("Attiva o disattiva SIM e account VoIP"), iconRes = R.drawable.ic_manage_accounts) { Telephony.openCallingAccounts(this) }

    header("VoIP")
    note(
        tr("Il dialer non ha accesso a Internet. Per le chiamate VoIP/SIP installa un'app open source che si registra come account di chiamata di Android (per esempio Linphone o Baresip): comparirà qui sopra e potrai sceglierla per chiamare. Le sue chiamate in arrivo appariranno in questo dialer.")
    )

    header(tr("Rete"))
    val privileged = Prefs.isPrivileged(this)
    val volte = Telephony.volteEnabled()
    if (privileged && volte != null) {
        switchRow(tr("Chiamate LTE avanzate (VoLTE)"), tr("Migliore qualità audio e dati durante le chiamate"), { volte }, iconRes = R.drawable.ic_lte) {
            if (!Telephony.setVolte(it)) Toast.makeText(this, tr("Il telefono non permette di cambiarlo da qui"), Toast.LENGTH_LONG).show()
        }
    } else {
        row(tr("Chiamate LTE avanzate (VoLTE)"), stateText(volte) + tr(" · apre le impostazioni di rete"), iconRes = R.drawable.ic_lte) { Telephony.openMobileNetwork(this) }
    }
    val wfc = Telephony.wifiCallingEnabled()
    if (privileged && wfc != null) {
        switchRow(tr("Chiamate Wi-Fi"), tr("Chiama tramite Wi-Fi quando la rete mobile è debole"), { wfc }, iconRes = R.drawable.ic_wifi_calling) {
            if (!Telephony.setWifiCalling(it)) Toast.makeText(this, tr("Il telefono non permette di cambiarlo da qui"), Toast.LENGTH_LONG).show()
        }
    } else {
        row(tr("Chiamate Wi-Fi"), stateText(wfc) + tr(" · apre le impostazioni di sistema"), iconRes = R.drawable.ic_wifi_calling) { Telephony.openWifiCalling(this) }
    }
    if (!privileged) note(tr("Con il modulo Magisk (modalità root) VoLTE e chiamate Wi-Fi si attivano direttamente da qui."))
    row(tr("Rete mobile"), tr("Modalità di rete preferita, roaming"), iconRes = R.drawable.ic_network_cell) { Telephony.openMobileNetwork(this) }

    header(tr("Operatore"))
    row(tr("Deviazione, avviso di chiamata, ID chiamante"), tr("Impostazioni di chiamata dell'operatore"), iconRes = R.drawable.ic_forward) { Telephony.openCarrierCallSettings(this) }

    header(tr("Accessibilità"))
    row(tr("TTY e apparecchi acustici"), tr("Impostazioni di sistema per l'accessibilità delle chiamate"), iconRes = R.drawable.ic_accessibility) { Telephony.openAccessibility(this) }
}

internal fun SettingsActivity.stateText(v: Boolean?) = when (v) { true -> tr("Attive"); false -> tr("Disattivate"); null -> tr("Stato non leggibile") }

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

// Impostazioni: Registrazione e procedura guidata del connettore.

internal fun SettingsActivity.recording() {
    val full = Prefs.canCaptureCallAudio(this)
    note(
        if (full) tr("App privilegiata: viene registrato l'audio completo della chiamata (modalità root).")
        else tr("Modalità stock: viene registrato il microfono. Per entrambe le voci installa il modulo Magisk o attiva il vivavoce.")
    )
    if (!full) {
        // es. Samsung M31 (Android 12): Android silenzia tutte le sorgenti anche con il connettore attivo
        note(tr("Su alcuni telefoni, per esempio diversi Samsung, il produttore blocca il microfono durante le chiamate: le registrazioni restano mute anche con il connettore attivo. Su questi telefoni si può registrare solo in modalità root."))
        val on = RecorderConnector.isEnabled(this)
        row(
            tr("Connettore di registrazione"),
            if (on) tr("Attivo: il microfono non viene silenziato durante le chiamate")
            else tr("DISATTIVATO: senza connettore le registrazioni sono mute. Tocca per la procedura guidata"),
            R.drawable.ic_extension,
        ) { connectorHelp(on) }
    }
    if (RecordingService.lastPeak in 0 until RecordingService.SILENCE_PEAK) {
        note(
            if (full) tr("⚠ L'ultima registrazione è risultata muta.")
            else tr("⚠ L'ultima registrazione è risultata muta. Se succede a ogni chiamata, questo telefono blocca la registrazione senza root.")
        )
    }
    if (prefs.lastDiag.isNotEmpty()) {
        row(tr("Diagnosi ultima registrazione"), prefs.lastDiag, R.drawable.ic_troubleshoot) {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("diagnosi", prefs.lastDiag))
            Toast.makeText(this, tr("Diagnosi copiata"), Toast.LENGTH_SHORT).show()
        }
        row(tr("Invia la diagnosi su GitHub"), tr("Apre nel browser una segnalazione già compilata con la diagnosi, versione e telefono. Nulla viene inviato senza la tua conferma"), R.drawable.ic_bug) {
            val v = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
            // solo dati tecnici: niente numeri, nomi o file
            val body = "```\n${prefs.lastDiag}\n```\n\nApp: ${v?.versionName} (build ${v?.longVersionCode})\n" +
                "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
                "Telefono: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n"
            val uri = android.net.Uri.parse("https://${SettingsActivity.PROJECT_URL}/issues/new").buildUpon()
                .appendQueryParameter("title", "Diagnosi registrazione: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                .appendQueryParameter("body", body)
                .build()
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { Toast.makeText(this, tr("Nessun browser installato"), Toast.LENGTH_LONG).show() }
        }
    }
    switchRow(
        tr("Diagnostica dettagliata"),
        tr("Aggiunge alla diagnosi i dettagli tecnici del telefono, utili a capire gli errori. Nessun dato personale"),
        { prefs.diagDetail }, iconRes = R.drawable.ic_troubleshoot,
    ) { prefs.diagDetail = it }
    switchRow(tr("Registra automaticamente"), tr("Tutte le chiamate, senza alcun segnale acustico"), { prefs.autoRecord }, iconRes = R.drawable.ic_record) { prefs.autoRecord = it }
    choice(
        tr("Modalità"), listOf(
            RecMode.AUTO to tr("Automatica (root se disponibile)"),
            RecMode.STOCK to tr("Stock: microfono"),
            RecMode.ROOT to tr("Root: audio della chiamata"),
        ), prefs.mode, iconRes = R.drawable.ic_tune
    ) { if (it == RecMode.ROOT && !full) Toast.makeText(this, tr("Serve il modulo Magisk"), Toast.LENGTH_LONG).show(); prefs.mode = it }
    switchRow(tr("Vivavoce automatico (stock)"), tr("Cattura anche la voce dell'altra persona"), { prefs.autoSpeaker }, iconRes = R.drawable.ic_speakerphone) { prefs.autoSpeaker = it }
    choice(
        tr("Sorgente preferita (stock)"),
        listOf(0 to tr("Riconoscimento vocale (consigliata)"), 1 to tr("Comunicazione"), 2 to tr("Non elaborato"), 3 to tr("Generico")), prefs.preset, iconRes = R.drawable.ic_mic
    ) { prefs.preset = it }

    header(tr("Formato e qualità"))
    val f = prefs.format
    choice(tr("Formato"), RecFormat.entries.filter { it.available }.map { it to it.label }, f, iconRes = R.drawable.ic_audio_file) {
        prefs.format = it
        if (prefs.sampleRate !in it.rates) prefs.sampleRate = it.rates.minByOrNull { r -> kotlin.math.abs(r - 16000) }!!
    }
    if (f.rates.size > 1) {
        choice(tr("Frequenza di campionamento"), f.rates.map { it to "%.1f kHz".format(it / 1000.0).replace(".0 ", " ") }, prefs.sampleRate, iconRes = R.drawable.ic_graphic_eq) { prefs.sampleRate = it }
    } else {
        row(tr("Frequenza di campionamento"), tr("{0} kHz (fissa per questo formato)", f.rates[0] / 1000), R.drawable.ic_graphic_eq, null)
    }
    if (f.bitrates.isNotEmpty()) {
        val labels = f.bitrates.map { kb -> kb to (if (f == RecFormat.AMR_NB || f == RecFormat.AMR_WB) "%.2f kbps".format(f.bps(kb) / 1000.0) else tr("{0} kbps", kb)) }
        choice(tr("Bitrate"), labels, prefs.bitrateKbps, iconRes = R.drawable.ic_speed) { prefs.bitrateKbps = it }
    }
    if (f == RecFormat.MP3) {
        choice(tr("Qualità encoder MP3"), (0..9).map { it to listOf(tr("Massima"), tr("Ottima"), tr("Molto alta"), tr("Alta"), tr("Buona"), tr("Standard"), tr("Discreta"), tr("Veloce"), tr("Molto veloce"), tr("Minima"))[it] }, prefs.mp3Quality, iconRes = R.drawable.ic_hq) { prefs.mp3Quality = it }
    }
    if (f != RecFormat.AMR_NB && f != RecFormat.AMR_WB) {
        switchRow(tr("Stereo"), tr("Solo modalità stock e microfoni stereo; raddoppia lo spazio"), { prefs.stereo }, iconRes = R.drawable.ic_headphones) { prefs.stereo = it }
    }
    note(estimate())

    header(tr("Crittografia e accesso"))
    switchRow(tr("Cifra le registrazioni"), tr("XChaCha20-Poly1305 durante la registrazione; chiave nel chip sicuro del telefono"), { prefs.encrypt }, iconRes = R.drawable.ic_encryption) {
        prefs.encrypt = it
        if (!it) Toast.makeText(this, tr("Le nuove registrazioni saranno file audio in chiaro"), Toast.LENGTH_LONG).show()
    }
    switchRow(tr("Blocca le registrazioni"), tr("Impronta, volto o PIN del telefono per aprire l'elenco e ascoltare"), { prefs.unlockToPlay }, iconRes = R.drawable.ic_fingerprint) { on ->
        // sia per attivare sia per disattivare serve lo sblocco: chi ha il telefono in mano non può toglierlo
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (on && km?.isDeviceSecure != true) {
            Toast.makeText(this, tr("Imposta prima un blocco schermo nel telefono"), Toast.LENGTH_LONG).show()
            build()
        } else Security.requireUnlock(this, tr("Conferma"), onCancel = { build() }) { prefs.unlockToPlay = on; build() }
    }
    row(tr("Mostra chiave di decifratura (per PC)"), tr("Per lo strumento dialer-decrypt"), iconRes = R.drawable.ic_key) {
        Security.requireUnlock(this, tr("Mostra chiave")) {
            AlertDialog.Builder(this)
                .setTitle(tr("Chiave registrazioni"))
                .setMessage(tr("Chi possiede questa chiave può ascoltare tutte le registrazioni cifrate.\n\n") + KeyVault.exportHex(this))
                .setPositiveButton(tr("Chiudi"), null)
                .show()
                .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        }
    }

    header(tr("Archivio"))
    choice(tr("Elimina automaticamente"), listOf(0 to tr("Mai"), 7 to tr("Dopo 7 giorni"), 30 to tr("Dopo 30 giorni"), 90 to tr("Dopo 90 giorni"), 365 to tr("Dopo un anno")), prefs.retentionDays, iconRes = R.drawable.ic_auto_delete) {
        prefs.retentionDays = it; RecordingService.applyRetention(this)
    }
    row(tr("Apri le registrazioni"), null, R.drawable.ic_folder) { startActivity(Intent(this, RecordingsActivity::class.java)) }
    note(tr("Registrare una conversazione senza avvisare l'interlocutore può essere illegale in alcuni Paesi."))
}

/**
 * Procedura guidata del connettore. Da Android 13, per le app installate da file,
 * il sistema blocca l'interruttore ("Impostazioni con limitazioni") finché non si
 * consente dalla pagina Info app; quella voce compare solo dopo un primo tentativo.
 */
internal fun SettingsActivity.connectorHelp(on: Boolean) {
    guideReturn = false
    if (on) {
        AlertDialog.Builder(this)
            .setTitle(tr("Connettore attivo"))
            .setMessage(
                tr("Il microfono non viene più silenziato durante le chiamate.\n\nDurante la chiamata tieni aperta la schermata di chiamata (anche a schermo spento va bene): se passi a un'altra app Android può silenziare di nuovo il microfono. La voce dell'altra persona si sente bene solo in vivavoce.")
            )
            .setPositiveButton("OK", null)
            .setNeutralButton(tr("Accessibilità")) { _, _ -> RecorderConnector.openSettings(this) }
            .show()
        return
    }
    val restricted = android.os.Build.VERSION.SDK_INT >= 33
    val step = if (restricted) prefs.connectorStep else 2
    val intro = tr("Da Android 10 il microfono viene silenziato per le app durante una chiamata. Il connettore toglie questo blocco: non legge lo schermo e non invia dati.\n\n")
    val (title, body, button, action) = when (step) {
        0 -> Quad(
            tr("Passo 1 di 3"),
            intro + tr("Android blocca questa impostazione per le app installate da file, e per sbloccarla bisogna prima provare ad attivarla una volta.\n\nTocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\". Comparirà \"Impostazioni con limitazioni\": premi OK e torna qui con il tasto Indietro."),
            tr("Apri Accessibilità"),
        ) { prefs.connectorStep = 1; RecorderConnector.openSettings(this) }
        1 -> Quad(
            tr("Passo 2 di 3"),
            tr("Ora sblocchiamo l'impostazione.\n\n1. Tocca \"Apri Info app\".\n2. Tocca il menu ⋮ in alto a destra.\n3. Scegli \"Consenti impostazioni con limitazioni\" e conferma con PIN o impronta.\n4. Torna qui con il tasto Indietro.\n\nSe il menu ⋮ non c'è, ripeti il passo 1."),
            tr("Apri Info app"),
        ) { prefs.connectorStep = 2; RecorderConnector.openAppInfo(this) }
        else -> Quad(
            if (restricted) tr("Passo 3 di 3") else tr("Attiva il connettore"),
            (if (restricted) "" else intro) +
                tr("Tocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\" e attiva l'interruttore.\n\nSe compare ancora \"Impostazioni con limitazioni\", torna al passo 2 con il pulsante \"Info app\"."),
            tr("Apri Accessibilità"),
        ) { RecorderConnector.openSettings(this) }
    }
    val d = AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(body)
        .setPositiveButton(button) { _, _ -> guideReturn = true; action() }
        .setNegativeButton(tr("Chiudi"), null)
    if (restricted && step == 2) d.setNeutralButton(tr("Info app")) { _, _ ->
        prefs.connectorStep = 1; connectorHelp(false)
    }
    if (restricted && step == 1) d.setNeutralButton(tr("Ripeti passo 1")) { _, _ ->
        prefs.connectorStep = 0; connectorHelp(false)
    }
    d.show()
}

private data class Quad(val a: String, val b: String, val c: String, val d: () -> Unit)

internal fun SettingsActivity.estimate(): String {
    val f = prefs.format
    val ch = if (prefs.stereo && f != RecFormat.AMR_NB && f != RecFormat.AMR_WB) 2 else 1
    val bps = if (f == RecFormat.WAV) NativeCore.effectiveSampleRate(f.id, prefs.sampleRate) * 16 * ch else f.bps(prefs.bitrateKbps) * ch
    val mbPerHour = bps / 8.0 * 3600 / 1_000_000
    return tr("Spazio stimato: circa %.0f MB per ora di chiamata.").format(mbPerHour)
}

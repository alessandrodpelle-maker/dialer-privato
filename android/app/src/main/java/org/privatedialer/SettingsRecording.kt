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
        if (full) "App privilegiata: viene registrato l'audio completo della chiamata (modalità root)."
        else "Modalità stock: viene registrato il microfono. Per entrambe le voci installa il modulo Magisk o attiva il vivavoce."
    )
    if (!full) {
        val on = RecorderConnector.isEnabled(this)
        row(
            "Connettore di registrazione",
            if (on) "Attivo: il microfono non viene silenziato durante le chiamate"
            else "DISATTIVATO: senza connettore le registrazioni sono mute. Tocca per la procedura guidata",
            R.drawable.ic_extension,
        ) { connectorHelp(on) }
    }
    if (RecordingService.lastPeak in 0 until RecordingService.SILENCE_PEAK) {
        note("⚠ L'ultima registrazione è risultata muta.")
    }
    if (prefs.lastDiag.isNotEmpty()) {
        row("Diagnosi ultima registrazione", prefs.lastDiag, R.drawable.ic_troubleshoot) {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("diagnosi", prefs.lastDiag))
            Toast.makeText(this, "Diagnosi copiata", Toast.LENGTH_SHORT).show()
        }
    }
    switchRow("Registra automaticamente", "Tutte le chiamate, senza alcun segnale acustico", { prefs.autoRecord }, iconRes = R.drawable.ic_record) { prefs.autoRecord = it }
    choice(
        "Modalità", listOf(
            RecMode.AUTO to "Automatica (root se disponibile)",
            RecMode.STOCK to "Stock: microfono",
            RecMode.ROOT to "Root: audio della chiamata",
        ), prefs.mode, iconRes = R.drawable.ic_tune
    ) { if (it == RecMode.ROOT && !full) Toast.makeText(this, "Serve il modulo Magisk", Toast.LENGTH_LONG).show(); prefs.mode = it }
    switchRow("Vivavoce automatico (stock)", "Cattura anche la voce dell'altra persona", { prefs.autoSpeaker }, iconRes = R.drawable.ic_speakerphone) { prefs.autoSpeaker = it }
    choice(
        "Sorgente preferita (stock)",
        listOf(0 to "Riconoscimento vocale (consigliata)", 1 to "Comunicazione", 2 to "Non elaborato", 3 to "Generico"), prefs.preset, iconRes = R.drawable.ic_mic
    ) { prefs.preset = it }

    header("Formato e qualità")
    val f = prefs.format
    choice("Formato", RecFormat.entries.map { it to it.label }, f, iconRes = R.drawable.ic_audio_file) {
        prefs.format = it
        if (prefs.sampleRate !in it.rates) prefs.sampleRate = it.rates.minByOrNull { r -> kotlin.math.abs(r - 16000) }!!
    }
    if (f.rates.size > 1) {
        choice("Frequenza di campionamento", f.rates.map { it to "%.1f kHz".format(it / 1000.0).replace(".0 ", " ") }, prefs.sampleRate, iconRes = R.drawable.ic_graphic_eq) { prefs.sampleRate = it }
    } else {
        row("Frequenza di campionamento", "${f.rates[0] / 1000} kHz (fissa per questo formato)", R.drawable.ic_graphic_eq, null)
    }
    if (f.bitrates.isNotEmpty()) {
        val labels = f.bitrates.map { kb -> kb to (if (f == RecFormat.AMR_NB || f == RecFormat.AMR_WB) "%.2f kbps".format(f.bps(kb) / 1000.0) else "$kb kbps") }
        choice("Bitrate", labels, prefs.bitrateKbps, iconRes = R.drawable.ic_speed) { prefs.bitrateKbps = it }
    }
    if (f == RecFormat.MP3) {
        choice("Qualità encoder MP3", (0..9).map { it to listOf("Massima", "Ottima", "Molto alta", "Alta", "Buona", "Standard", "Discreta", "Veloce", "Molto veloce", "Minima")[it] }, prefs.mp3Quality, iconRes = R.drawable.ic_hq) { prefs.mp3Quality = it }
    }
    if (f != RecFormat.AMR_NB && f != RecFormat.AMR_WB) {
        switchRow("Stereo", "Solo modalità stock e microfoni stereo; raddoppia lo spazio", { prefs.stereo }, iconRes = R.drawable.ic_headphones) { prefs.stereo = it }
    }
    note(estimate())

    header("Crittografia")
    switchRow("Cifra le registrazioni", "XChaCha20-Poly1305 durante la registrazione; chiave nel chip sicuro del telefono", { prefs.encrypt }, iconRes = R.drawable.ic_encryption) {
        prefs.encrypt = it
        if (!it) Toast.makeText(this, "Le nuove registrazioni saranno file audio in chiaro", Toast.LENGTH_LONG).show()
    }
    switchRow("Chiedi lo sblocco per ascoltare", "PIN, sequenza o impronta prima di aprire una registrazione", { prefs.unlockToPlay }, prefs.encrypt, iconRes = R.drawable.ic_fingerprint) { prefs.unlockToPlay = it }
    row("Mostra chiave di decifratura (per PC)", "Per lo strumento dialer-decrypt", iconRes = R.drawable.ic_key) {
        Security.requireUnlock(this, "Mostra chiave") {
            AlertDialog.Builder(this)
                .setTitle("Chiave registrazioni")
                .setMessage("Chi possiede questa chiave può ascoltare tutte le registrazioni cifrate.\n\n" + KeyVault.exportHex(this))
                .setPositiveButton("Chiudi", null)
                .show()
                .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        }
    }

    header("Archivio")
    choice("Elimina automaticamente", listOf(0 to "Mai", 7 to "Dopo 7 giorni", 30 to "Dopo 30 giorni", 90 to "Dopo 90 giorni", 365 to "Dopo un anno"), prefs.retentionDays, iconRes = R.drawable.ic_auto_delete) {
        prefs.retentionDays = it; RecordingService.applyRetention(this)
    }
    row("Apri le registrazioni", null, R.drawable.ic_folder) { startActivity(Intent(this, RecordingsActivity::class.java)) }
    note("Registrare una conversazione senza avvisare l'interlocutore può essere illegale in alcuni Paesi.")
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
            .setTitle("Connettore attivo")
            .setMessage(
                "Il microfono non viene più silenziato durante le chiamate.\n\n" +
                    "Durante la chiamata tieni aperta la schermata di chiamata (anche a schermo spento va bene): " +
                    "se passi a un'altra app Android può silenziare di nuovo il microfono. " +
                    "La voce dell'altra persona si sente bene solo in vivavoce."
            )
            .setPositiveButton("OK", null)
            .setNeutralButton("Accessibilità") { _, _ -> RecorderConnector.openSettings(this) }
            .show()
        return
    }
    val restricted = android.os.Build.VERSION.SDK_INT >= 33
    val step = if (restricted) prefs.connectorStep else 2
    val intro = "Da Android 10 il microfono viene silenziato per le app durante una chiamata. " +
        "Il connettore toglie questo blocco: non legge lo schermo e non invia dati.\n\n"
    val (title, body, button, action) = when (step) {
        0 -> Quad(
            "Passo 1 di 3",
            intro + "Android blocca questa impostazione per le app installate da file, e per sbloccarla " +
                "bisogna prima provare ad attivarla una volta.\n\n" +
                "Tocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\". " +
                "Comparirà \"Impostazioni con limitazioni\": premi OK e torna qui con il tasto Indietro.",
            "Apri Accessibilità",
        ) { prefs.connectorStep = 1; RecorderConnector.openSettings(this) }
        1 -> Quad(
            "Passo 2 di 3",
            "Ora sblocchiamo l'impostazione.\n\n" +
                "1. Tocca \"Apri Info app\".\n" +
                "2. Tocca il menu ⋮ in alto a destra.\n" +
                "3. Scegli \"Consenti impostazioni con limitazioni\" e conferma con PIN o impronta.\n" +
                "4. Torna qui con il tasto Indietro.\n\n" +
                "Se il menu ⋮ non c'è, ripeti il passo 1.",
            "Apri Info app",
        ) { prefs.connectorStep = 2; RecorderConnector.openAppInfo(this) }
        else -> Quad(
            if (restricted) "Passo 3 di 3" else "Attiva il connettore",
            (if (restricted) "" else intro) +
                "Tocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\" e attiva l'interruttore.\n\n" +
                "Se compare ancora \"Impostazioni con limitazioni\", torna al passo 2 con il pulsante \"Info app\".",
            "Apri Accessibilità",
        ) { RecorderConnector.openSettings(this) }
    }
    val d = AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(body)
        .setPositiveButton(button) { _, _ -> guideReturn = true; action() }
        .setNegativeButton("Chiudi", null)
    if (restricted && step == 2) d.setNeutralButton("Info app") { _, _ ->
        prefs.connectorStep = 1; connectorHelp(false)
    }
    if (restricted && step == 1) d.setNeutralButton("Ripeti passo 1") { _, _ ->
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
    return "Spazio stimato: circa %.0f MB per ora di chiamata.".format(mbPerHour)
}

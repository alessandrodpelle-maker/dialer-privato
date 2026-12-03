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

// Impostazioni: Informazioni e risparmio energetico.

internal fun SettingsActivity.about() {
    val v = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
    header(tr("Dialer Privato"))
    row(tr("Versione"), tr("{0} (build {1})", v?.versionName, v?.longVersionCode), R.drawable.ic_info, null)
    row(tr("Progetto"), SettingsActivity.PROJECT_URL + "\n" + tr("Codice sorgente e versioni · si apre nel browser"), R.drawable.ic_link) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://${SettingsActivity.PROJECT_URL}"))) }
            .onFailure { Toast.makeText(this, tr("Nessun browser installato"), Toast.LENGTH_LONG).show() }
    }
    row(tr("Segnala un bug"), tr("Apre nel browser un modulo già compilato con versione e telefono. Nulla viene inviato senza la tua conferma"), R.drawable.ic_bug) {
        val body = tr("**Cosa è successo**\n\n\n**Cosa ti aspettavi**\n\n\n**Come riprodurlo**\n1. \n\n---\nApp: {0} (build {1})\nAndroid: {2} (API {3})\nTelefono: {4} {5}\n", v?.versionName, v?.longVersionCode, android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT, android.os.Build.MANUFACTURER, android.os.Build.MODEL)
        val uri = android.net.Uri.parse("https://${SettingsActivity.PROJECT_URL}/issues/new").buildUpon()
            .appendQueryParameter("title", "Bug: ")
            .appendQueryParameter("body", body)
            .build()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, tr("Nessun browser installato"), Toast.LENGTH_LONG).show() }
    }
    if (I18n.experimental) row(
        tr("Traduzione sperimentale"),
        tr("Questa lingua è stata tradotta da poco e può contenere errori: segnalali con \"Segnala un bug\"."),
        R.drawable.ic_translate, null,
    )
    header(tr("Licenze e privacy"))
    row(tr("Licenza"), tr("GNU GPL v3 o successiva. Software libero, senza alcuna garanzia."), R.drawable.ic_description, null)
    row(tr("Privacy"), tr("Nessun permesso Internet, nessuna telemetria, nessun servizio Google. Tutto resta sul telefono."), R.drawable.ic_privacy, null)
    row(tr("Componenti"), tr("Logica in Rust (dialer_core), encoder MP3 LAME (LGPL), encoder AAC/Opus/AMR di Android."), R.drawable.ic_code, null)
    row(tr("Dati attività"), tr("Nomi e numeri delle attività © contributori OpenStreetMap, licenza ODbL (openstreetmap.org/copyright)."), R.drawable.ic_map, null)
    header(tr("Batteria"))
    batteryRow()
}

/** Risparmio energetico: l'app non deve essere fermata dal sistema durante chiamate e registrazioni. */
internal fun SettingsActivity.batteryRow() {
    val pm = getSystemService(android.os.PowerManager::class.java)
    val free = pm?.isIgnoringBatteryOptimizations(packageName) == true
    row(
        tr("Risparmio energetico"),
        if (free) tr("Senza restrizioni: il sistema non ferma l'app")
        else tr("Ottimizzata: su alcuni telefoni il sistema può fermare registrazione e connettore. Tocca per sistemare"),
        R.drawable.ic_battery,
    ) {
        AlertDialog.Builder(this)
            .setTitle(tr("Risparmio energetico"))
            .setMessage(
                tr("Le chiamate arrivano sempre: Android collega il dialer predefinito anche col telefono in standby. Alcuni produttori (Motorola, Samsung, Xiaomi…) però fermano le app in background in modo aggressivo, e questo può interrompere la registrazione o spegnere il connettore.\n\nTocca \"Info app\", poi Batteria (o \"Utilizzo batteria app\") e scegli \"Senza restrizioni\".\n\nSu Samsung controlla anche Impostazioni > Assistenza dispositivo > Batteria > Limiti utilizzo in background: l'app non deve essere tra le \"App in sospensione\".")
            )
            .setPositiveButton(if (free) tr("Info app") else tr("Senza limitazioni")) { _, _ ->
                if (free) RecorderConnector.openAppInfo(this) else App.requestBatteryUnrestricted(this)
            }
            .setNegativeButton(tr("Chiudi"), null)
            .show()
    }
}

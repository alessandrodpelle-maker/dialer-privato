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
    header("Dialer Privato")
    row("Versione", "${v?.versionName} (build ${v?.longVersionCode})", R.drawable.ic_info, null)
    row("Progetto", "$SettingsActivity.PROJECT_URL\nCodice sorgente e versioni · si apre nel browser", R.drawable.ic_link) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://$SettingsActivity.PROJECT_URL"))) }
            .onFailure { Toast.makeText(this, "Nessun browser installato", Toast.LENGTH_LONG).show() }
    }
    row("Segnala un bug", "Apre nel browser un modulo già compilato con versione e telefono. Nulla viene inviato senza la tua conferma", R.drawable.ic_bug) {
        val body = "**Cosa è successo**\n\n\n**Cosa ti aspettavi**\n\n\n**Come riprodurlo**\n1. \n\n" +
            "---\nApp: ${v?.versionName} (build ${v?.longVersionCode})\n" +
            "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
            "Telefono: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n"
        val uri = android.net.Uri.parse("https://$SettingsActivity.PROJECT_URL/issues/new").buildUpon()
            .appendQueryParameter("title", "Bug: ")
            .appendQueryParameter("body", body)
            .build()
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, "Nessun browser installato", Toast.LENGTH_LONG).show() }
    }
    header("Licenze e privacy")
    row("Licenza", "GNU GPL v3 o successiva. Software libero, senza alcuna garanzia.", R.drawable.ic_description, null)
    row("Privacy", "Nessun permesso Internet, nessuna telemetria, nessun servizio Google. Tutto resta sul telefono.", R.drawable.ic_privacy, null)
    row("Componenti", "Logica in Rust (dialer_core), encoder MP3 LAME (LGPL), encoder AAC/Opus/AMR di Android.", R.drawable.ic_code, null)
    row("Dati attività", "Nomi e numeri delle attività © contributori OpenStreetMap, licenza ODbL (openstreetmap.org/copyright).", R.drawable.ic_map, null)
    header("Batteria")
    batteryRow()
}

/** Risparmio energetico: l'app non deve essere fermata dal sistema durante chiamate e registrazioni. */
internal fun SettingsActivity.batteryRow() {
    val pm = getSystemService(android.os.PowerManager::class.java)
    val free = pm?.isIgnoringBatteryOptimizations(packageName) == true
    row(
        "Risparmio energetico",
        if (free) "Senza restrizioni: il sistema non ferma l'app"
        else "Ottimizzata: su alcuni telefoni il sistema può fermare registrazione e connettore. Tocca per sistemare",
        R.drawable.ic_battery,
    ) {
        AlertDialog.Builder(this)
            .setTitle("Risparmio energetico")
            .setMessage(
                "Le chiamate arrivano sempre: Android collega il dialer predefinito anche col telefono in standby. " +
                    "Alcuni produttori (Motorola, Samsung, Xiaomi…) però fermano le app in background in modo aggressivo, " +
                    "e questo può interrompere la registrazione o spegnere il connettore.\n\n" +
                    "Tocca \"Info app\", poi Batteria (o \"Utilizzo batteria app\") e scegli \"Senza restrizioni\".\n\n" +
                    "Su Samsung controlla anche Impostazioni > Assistenza dispositivo > Batteria > Limiti utilizzo in background: " +
                    "l'app non deve essere tra le \"App in sospensione\"."
            )
            .setPositiveButton(if (free) "Info app" else "Senza limitazioni") { _, _ ->
                if (free) RecorderConnector.openAppInfo(this) else App.requestBatteryUnrestricted(this)
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }
}

package org.privatedialer

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val root = vbox().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }

        root.addView(label("Impostazioni", 22f, bold = true))

        root.addView(Switch(this).apply {
            text = "Registra automaticamente tutte le chiamate"
            isChecked = prefs.autoRecord
            setOnCheckedChangeListener { _, v -> prefs.autoRecord = v }
        })

        val full = Prefs.canCaptureCallAudio(this)
        root.addView(TextView(this).apply {
            text = if (full) "✓ App privilegiata: audio completo della chiamata disponibile (modalità root)."
            else "Modalità stock: viene registrato solo il microfono. Per entrambe le voci installa il modulo Magisk."
            setPadding(0, dp(16), 0, dp(8))
        })

        root.addView(label("Modalità di registrazione", 16f, bold = true))
        val modes = listOf(
            RecMode.AUTO to "Automatica (root se disponibile)",
            RecMode.STOCK to "Stock: microfono",
            RecMode.ROOT to "Root: audio della chiamata",
        )
        root.addView(RadioGroup(this).apply {
            modes.forEachIndexed { i, (m, t) ->
                addView(RadioButton(context).apply {
                    id = 100 + i; text = t; isEnabled = m != RecMode.ROOT || full
                })
            }
            check(100 + modes.indexOfFirst { it.first == prefs.mode })
            setOnCheckedChangeListener { _, id -> prefs.mode = modes[id - 100].first }
        })

        root.addView(Switch(this).apply {
            text = "Stock: attiva il vivavoce quando registro (cattura anche l'altra persona)"
            isChecked = prefs.autoSpeaker
            setOnCheckedChangeListener { _, v -> prefs.autoSpeaker = v }
        })

        root.addView(label("Sorgente microfono (stock)", 16f, bold = true))
        val presets = listOf("Riconoscimento vocale", "Comunicazione", "Non elaborato", "Generico")
        root.addView(RadioGroup(this).apply {
            presets.forEachIndexed { i, t -> addView(RadioButton(context).apply { id = 200 + i; text = t }) }
            check(200 + prefs.preset)
            setOnCheckedChangeListener { _, id -> prefs.preset = id - 200 }
        })

        root.addView(button("Mostra chiave di decifratura (per PC)") {
            AlertDialog.Builder(this)
                .setTitle("Chiave registrazioni")
                .setMessage(
                    "Chi possiede questa chiave può ascoltare tutte le registrazioni. " +
                        "Usala con lo strumento dialer-decrypt.\n\n" + KeyVault.exportHex(this)
                )
                .setPositiveButton("Chiudi", null)
                .show()
                .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        })

        root.addView(TextView(this).apply {
            text = "Nessuna connessione a Internet, nessuna telemetria, nessun servizio Google. " +
                "Registrare una conversazione senza avvisare l'interlocutore può essere illegale in alcuni Paesi."
            setPadding(0, dp(24), 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }
}

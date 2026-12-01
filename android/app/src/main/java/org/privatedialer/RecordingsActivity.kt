package org.privatedialer

import android.app.Activity
import android.app.AlertDialog
import android.media.MediaPlayer
import android.os.Bundle
import android.text.format.DateFormat
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import java.io.File
import java.util.Date

/**
 * Elenco delle registrazioni cifrate. L'ascolto decifra in un WAV temporaneo
 * nella cache privata, cancellato appena finisce la riproduzione.
 */
class RecordingsActivity : Activity() {

    private val list by lazy { ListView(this) }
    private val status by lazy { label(size = 14f) }
    private var files: List<File> = emptyList()
    private var player: MediaPlayer? = null
    private val tmpWav by lazy { File(cacheDir, "play.wav") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list.setOnItemClickListener { _, _, pos, _ -> files.getOrNull(pos)?.let(::play) }
        list.setOnItemLongClickListener { _, _, pos, _ -> files.getOrNull(pos)?.let(::confirmDelete); true }
        val root = vbox().apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        root.addView(label("Registrazioni", 22f, bold = true))
        root.addView(status)
        root.weighted(list, 1f)
        root.addView(button("Ferma riproduzione") { stopPlayback() })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onStop() {
        stopPlayback()
        super.onStop()
    }

    private fun load() {
        files = RecordingService.recordingsDir(this).listFiles { f -> f.name.endsWith(".rdrec") }
            ?.sortedByDescending { it.name } ?: emptyList()
        status.text = if (files.isEmpty()) "Nessuna registrazione" else "Tocca per ascoltare, tieni premuto per eliminare"
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, files.map(::describe))
    }

    /** Nome file: <ms>_<in|out>_<numero>.rdrec (generato in Rust). */
    private fun describe(f: File): String {
        val parts = f.nameWithoutExtension.split('_')
        val ms = parts.getOrNull(0)?.toLongOrNull() ?: f.lastModified()
        val dir = if (parts.getOrNull(1) == "in") "↙" else "↗"
        val num = parts.getOrNull(2) ?: ""
        val who = Contacts.nameFor(this, num) ?: num
        val date = DateFormat.getMediumDateFormat(this).format(Date(ms)) + " " +
            DateFormat.getTimeFormat(this).format(Date(ms))
        val kb = f.length() / 1024
        return "$dir  $who\n$date · $kb KB"
    }

    private fun play(f: File) {
        stopPlayback()
        val key = KeyVault.dataKey(this)
        val err = try { NativeCore.decryptToWav(f.path, tmpWav.path, key) } finally { key.fill(0) }
        if (err != null) {
            Toast.makeText(this, "Impossibile decifrare: $err", Toast.LENGTH_LONG).show()
            tmpWav.delete()
            return
        }
        player = MediaPlayer().apply {
            setDataSource(tmpWav.path)
            setOnCompletionListener { stopPlayback() }
            prepare()
            start()
        }
        status.text = "▶ ${describe(f).lineSequence().first()}"
    }

    private fun stopPlayback() {
        player?.run { runCatching { stop() }; release() }
        player = null
        tmpWav.delete()
        if (files.isNotEmpty()) status.text = "Tocca per ascoltare, tieni premuto per eliminare"
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this)
            .setMessage("Eliminare questa registrazione?")
            .setPositiveButton("Elimina") { _, _ -> stopPlayback(); f.delete(); load() }
            .setNegativeButton("Annulla", null)
            .show()
    }
}

package org.privatedialer

import android.app.AlertDialog
import android.media.MediaPlayer
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Date

/**
 * Elenco delle registrazioni. Quelle cifrate vengono decifrate in un file
 * temporaneo nella cache privata, cancellato appena finisce l'ascolto.
 */
class RecordingsActivity : BaseActivity() {

    private lateinit var adapter: RowAdapter<File>
    private lateinit var status: TextView
    private lateinit var empty: TextView
    private var player: MediaPlayer? = null
    private var playing: File? = null
    private var tmp: File? = null
    private var unlocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val back = icon(R.drawable.ic_arrow_back, pal.text).apply {
            contentDescription = tr("Indietro")
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { finish() }
        }
        val toolbar = hbox(back, text(tr("Registrazioni"), 24f, pal.text).apply { setPadding(dp(12), 0, 0, 0) })
            .apply { setPadding(dp(4), dp(24), dp(16), dp(16)) }
        status = text("", 14f, pal.textSecondary).apply { setPadding(dp(16), 0, dp(16), dp(8)) }
        adapter = RowAdapter(this, pal, emptyList(), ::bind)
        val list = ListView(this).apply {
            this.adapter = this@RecordingsActivity.adapter
            divider = null
            setOnItemClickListener { _, _, pos, _ -> toggle(this@RecordingsActivity.adapter.items[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> confirmDelete(this@RecordingsActivity.adapter.items[pos]); true }
        }
        empty = text(tr("Nessuna registrazione"), 16f, pal.textSecondary, gravity = Gravity.CENTER).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        val frame = FrameLayout(this).apply {
            addView(list); addView(empty)
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
        }
        setContentView(vbox(toolbar, status, frame).apply {
            (frame.layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f; setMargins(dp(12), 0, dp(12), dp(12)) }
        })
    }

    override fun onResume() {
        super.onResume()
        RecordingService.applyRetention(this)
        load()
    }

    override fun onStop() {
        stopPlayback()
        super.onStop()
    }

    private fun load() {
        val files = RecordingService.recordingsDir(this).listFiles { f -> f.extension in RecordingService.AUDIO_EXT }
            ?.sortedByDescending { it.name } ?: emptyList()
        adapter.update(files)
        empty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        val total = files.sumOf { it.length() } / (1024 * 1024)
        status.text = if (files.isEmpty()) "" else tr("{0} registrazioni · {1} MB · tieni premuto per eliminare", files.size, total)
    }

    /** Nome file: <ms>_<in|out>_<numero>.<ext> (generato in Rust). */
    private fun bind(row: ListRow, f: File) {
        val parts = f.nameWithoutExtension.split('_')
        val ms = parts.getOrNull(0)?.toLongOrNull() ?: f.lastModified()
        val incoming = parts.getOrNull(1) == "in"
        val num = parts.getOrNull(2)?.takeIf { it != "sconosciuto" } ?: ""
        val contact = Data.lookup(this, num)
        row.avatar.setAvatar(contact?.first, num.ifEmpty { "?" }, contact?.second)
        row.title.text = contact?.first ?: num.ifEmpty { tr("Numero privato") }
        row.title.setTextColor(pal.text)
        row.subIcon.visibility = View.VISIBLE
        row.subIcon.setImageResource(if (incoming) R.drawable.ic_call_received else R.drawable.ic_call_made)
        row.subIcon.imageTintList = android.content.res.ColorStateList.valueOf(if (incoming) pal.primary else pal.green)
        val date = DateFormat.getMediumDateFormat(this).format(Date(ms)) + " " + DateFormat.getTimeFormat(this).format(Date(ms))
        val kind = if (f.extension == "rdrec") {
            val c = NativeCore.recordingCodec(f.path)
            (if (c >= 0) NativeCore.codecExtension(c).uppercase() else "?") + " 🔒"
        } else f.extension.uppercase()
        row.subtitle.text = tr("{0} · {1} · {2} KB", date, kind, f.length() / 1024)
        row.action.visibility = View.VISIBLE
        row.action.setImageResource(if (playing == f) R.drawable.ic_pause else R.drawable.ic_record)
        row.action.imageTintList = android.content.res.ColorStateList.valueOf(if (playing == f) pal.primary else pal.textSecondary)
        row.action.setOnClickListener { toggle(f) }
    }

    private fun toggle(f: File) {
        if (playing == f) { stopPlayback(); return }
        val encrypted = f.extension == "rdrec"
        if (encrypted && Prefs(this).unlockToPlay && !unlocked) {
            Security.requireUnlock(this, tr("Ascolta registrazione")) { unlocked = true; play(f) }
        } else play(f)
    }

    private fun play(f: File) {
        stopPlayback()
        val source = if (f.extension == "rdrec") {
            val codec = NativeCore.recordingCodec(f.path)
            if (codec < 0) { Toast.makeText(this, tr("File non valido"), Toast.LENGTH_LONG).show(); return }
            val out = File(cacheDir, "play." + NativeCore.codecExtension(codec))
            val key = KeyVault.dataKey(this)
            val err = try { NativeCore.decryptToWav(f.path, out.path, key) } finally { key.fill(0) }
            if (err != null) {
                out.delete()
                Toast.makeText(this, tr("Impossibile decifrare: {0}", err), Toast.LENGTH_LONG).show()
                return
            }
            tmp = out
            out
        } else f
        player = try {
            MediaPlayer().apply {
                setDataSource(source.path)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
        } catch (e: Exception) {
            Toast.makeText(this, tr("Riproduzione non riuscita: {0}", e.message), Toast.LENGTH_LONG).show()
            tmp?.delete(); tmp = null
            null
        }
        playing = if (player != null) f else null
        adapter.notifyDataSetChanged()
    }

    private fun stopPlayback() {
        player?.run { runCatching { stop() }; release() }
        player = null
        playing = null
        tmp?.delete()
        tmp = null
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this)
            .setMessage(tr("Eliminare questa registrazione?"))
            .setPositiveButton(tr("Elimina")) { _, _ -> if (playing == f) stopPlayback(); f.delete(); load() }
            .setNegativeButton(tr("Annulla"), null)
            .show()
    }
}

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
    /** Blocco opzionale (Impostazioni > Registrazione): l'elenco resta coperto finché non si sblocca. */
    private var unlocked = false
    private var authenticating = false
    private var cover: View? = null
    private var pending: android.os.CancellationSignal? = null
    private var all: List<File> = emptyList()
    private var query = ""
    /** Testo di ricerca per file, calcolato una volta per apertura (la rubrica non si interroga a ogni tasto). */
    private val hay = HashMap<String, String>()
    private lateinit var searchBox: android.widget.EditText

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
        searchBox = android.widget.EditText(this).apply {
            hint = tr("Cerca per nome, numero, data o nota")
            setHintTextColor(pal.textSecondary)
            setTextColor(pal.text)
            textSize = 16f
            background = null
            isSingleLine = true
            setPadding(dp(12), 0, dp(4), 0)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { query = s?.toString()?.trim() ?: ""; filter() }
            })
        }
        val searchBar = hbox(icon(R.drawable.ic_search, pal.textSecondary), searchBox).apply {
            searchBox.layoutParams = lp(0, WRAP, 1f)
            setPadding(dp(16), 0, dp(4), 0)
            minimumHeight = dp(48)
            background = roundRect(pal.surface, dpf(24f))
        }
        adapter = RowAdapter(this, pal, emptyList(), ::bind)
        val list = ListView(this).apply {
            this.adapter = this@RecordingsActivity.adapter
            divider = null
            setOnItemClickListener { _, _, pos, _ -> toggle(this@RecordingsActivity.adapter.items[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> actions(this@RecordingsActivity.adapter.items[pos]); true }
        }
        empty = text(tr("Nessuna registrazione"), 16f, pal.textSecondary, gravity = Gravity.CENTER).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        val frame = FrameLayout(this).apply {
            addView(list); addView(empty)
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
        }
        setContentView(vbox(toolbar, searchBar.also {
            it.layoutParams = lp().apply { setMargins(dp(12), 0, dp(12), dp(8)) }
        }, status, frame).apply {
            (frame.layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f; setMargins(dp(12), 0, dp(12), dp(12)) }
        })
        if (keepUnlocked) { unlocked = true; keepUnlocked = false }
    }

    override fun onStart() {
        super.onStart()
        // se c'è da sbloccare prima tutta l'app, la sua richiesta arriva per prima: qui solo la copertura
        if (Prefs(this).unlockToPlay && !unlocked) lock(prompt = !AppLock.needsUnlock(this))
    }

    /** Copre nomi, numeri e note e chiede lo sblocco del telefono; se si annulla, si torna indietro. */
    private fun lock(prompt: Boolean = true) {
        if (cover == null) {
            val c = vbox(
                icon(R.drawable.ic_lock, pal.textSecondary).apply { layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)) },
                text(tr("Registrazioni bloccate"), 18f, pal.text, gravity = Gravity.CENTER).apply { setPadding(0, dp(16), 0, dp(24)) },
                text(tr("Sblocca"), 16f, pal.onPrimary, medium = true, gravity = Gravity.CENTER).apply {
                    background = ripple(pal.ripple, roundRect(pal.primary, dpf(24f)))
                    setPadding(dp(24), dp(12), dp(24), dp(12))
                    setOnClickListener { ask() }
                },
            ).apply {
                gravity = Gravity.CENTER
                setBackgroundColor(pal.bg)
                isClickable = true // nessun tocco arriva all'elenco sotto
                isFocusable = true
            }
            (window.decorView as android.view.ViewGroup).addView(c, android.view.ViewGroup.LayoutParams(MATCH, MATCH))
            cover = c
        }
        if (prompt) ask()
    }

    private fun ask() {
        if (authenticating) return
        authenticating = true
        pending = Security.requireUnlock(this, tr("Apri le registrazioni"), onCancel = {
            authenticating = false
            pending = null
            if (!isFinishing) finish()
        }) {
            authenticating = false
            pending = null
            unlocked = true
            cover?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
            cover = null
        }
    }

    override fun onResume() {
        super.onResume()
        // con il blocco attivo l'elenco non compare né negli screenshot né nell'anteprima delle app recenti
        if (Prefs(this).unlockToPlay) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        RecordingService.applyRetention(this)
        load()
    }

    override fun onStop() {
        stopPlayback()
        // si blocca di nuovo appena si esce dalla schermata, tranne durante lo sblocco stesso
        // (su Android 10 il PIN di sistema è un'altra activity) e quando si ruota lo schermo
        if (Prefs(this).unlockToPlay && !authenticating) {
            if (isChangingConfigurations) keepUnlocked = unlocked else unlocked = false
        }
        super.onStop()
    }

    private fun load() {
        val listed = RecordingService.recordingsDir(this).listFiles { f -> f.extension in RecordingService.AUDIO_EXT }
        val files = listed?.sortedByDescending { it.name } ?: emptyList()
        all = files
        hay.clear()
        // cartella non leggibile (listFiles == null): le note restano, non si toglie nulla
        if (listed != null) RecNotes.prune(this, files.map { it.name }.toSet())
        filter()
    }

    /** Testo in cui cercare: nome della registrazione, nome del contatto, numero, data, nota. */
    private fun haystack(f: File): String = hay.getOrPut(f.name) { buildHaystack(f) }

    private fun buildHaystack(f: File): String {
        val (ms, _, num) = parse(f)
        val name = Data.lookup(this, num)?.first ?: ""
        val date = DateFormat.getLongDateFormat(this).format(Date(ms)) + " " + DateFormat.getMediumDateFormat(this).format(Date(ms))
        return "${RecNotes.title(this, f.name)} $name $num $date ${RecNotes.get(this, f.name)}".lowercase()
    }

    private fun filter() {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        val digits = query.filter { it.isDigit() }
        val shown = if (words.isEmpty()) all else all.filter { f ->
            val h = haystack(f)
            words.all { it in h } || (digits.length >= 3 && digits in parse(f).third.filter { it.isDigit() })
        }
        adapter.update(shown)
        empty.text = if (all.isEmpty()) tr("Nessuna registrazione") else tr("Nessun risultato")
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        val total = all.sumOf { it.length() } / (1024 * 1024)
        status.text = when {
            all.isEmpty() -> ""
            words.isNotEmpty() -> tr("{0} di {1} registrazioni", shown.size, all.size)
            else -> tr("{0} registrazioni · {1} MB · tieni premuto per nome, nota o eliminazione", all.size, total)
        }
    }

    private fun parse(f: File): Triple<Long, Boolean, String> {
        val parts = f.nameWithoutExtension.split('_')
        val ms = parts.getOrNull(0)?.toLongOrNull() ?: f.lastModified()
        return Triple(ms, parts.getOrNull(1) == "in", parts.getOrNull(2)?.takeIf { it != "sconosciuto" } ?: "")
    }

    private fun actions(f: File) {
        val blank = RecNotes.get(this, f.name).isEmpty() && RecNotes.title(this, f.name).isEmpty()
        iconMenu(null, listOf(
            MenuEntry(R.drawable.ic_speaker_notes, if (blank) tr("Aggiungi nome o nota") else tr("Modifica nome e nota")) { editNote(f) },
            MenuEntry(R.drawable.ic_delete, tr("Elimina")) { confirmDelete(f) },
        ))
    }

    /** Nome breve (diventa il titolo della riga) e nota libera, entrambi facoltativi e cercabili. */
    private fun editNote(f: File) {
        val nameInput = android.widget.EditText(this).apply {
            setText(RecNotes.title(this@RecordingsActivity, f.name))
            hint = tr("Es. Preventivo caldaia")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(RecNotes.MAX_TITLE))
        }
        val noteInput = android.widget.EditText(this).apply {
            setText(RecNotes.get(this@RecordingsActivity, f.name))
            hint = tr("Es. preventivo, appuntamento, numero di pratica")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            filters = arrayOf(android.text.InputFilter.LengthFilter(RecNotes.MAX_NOTE))
        }
        val label = { s: String -> text(s, 14f, pal.textSecondary).apply { setPadding(dp(4), dp(8), 0, 0) } }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label(tr("Nome")), lp()); addView(nameInput, lp())
            addView(label(tr("Nota")), lp()); addView(noteInput, lp())
        }
        AlertDialog.Builder(this).setTitle(tr("Nome e nota"))
            .setView(form)
            .setPositiveButton(tr("Salva")) { _, _ ->
                RecNotes.setTitle(this, f.name, nameInput.text.toString())
                RecNotes.set(this, f.name, noteInput.text.toString())
                hay.remove(f.name); filter()
            }
            .setNegativeButton(tr("Annulla"), null).show()
        nameInput.requestFocus()
    }

    /** Nome file: <ms>_<in|out>_<numero>.<ext> (generato in Rust). */
    private fun bind(row: ListRow, f: File) {
        val (ms, incoming, num) = parse(f)
        val contact = Data.lookup(this, num)
        row.avatar.setAvatar(contact?.first, num.ifEmpty { "?" }, contact?.second)
        val who = contact?.first ?: num.ifEmpty { tr("Numero privato") }
        val title = RecNotes.title(this, f.name)
        // con un nome, il titolo è il nome e chi ha chiamato passa nella seconda riga
        row.title.text = title.ifEmpty { who }
        row.title.setTextColor(pal.text)
        row.subIcon.visibility = View.VISIBLE
        row.subIcon.setImageResource(if (incoming) R.drawable.ic_call_received else R.drawable.ic_call_made)
        row.subIcon.imageTintList = android.content.res.ColorStateList.valueOf(if (incoming) pal.primary else pal.green)
        val date = DateFormat.getMediumDateFormat(this).format(Date(ms)) + " " + DateFormat.getTimeFormat(this).format(Date(ms))
        val kind = if (f.extension == "rdrec") {
            val c = NativeCore.recordingCodec(f.path)
            (if (c >= 0) NativeCore.codecExtension(c).uppercase() else "?") + " 🔒"
        } else f.extension.uppercase()
        val note = RecNotes.get(this, f.name)
        row.subtitle.text = (if (title.isNotEmpty()) "$who · " else "") +
            tr("{0} · {1} · {2} KB", date, kind, f.length() / 1024) + if (note.isNotEmpty()) " · " + note.replace('\n', ' ') else ""
        row.action.visibility = View.VISIBLE
        row.action.setImageResource(if (playing == f) R.drawable.ic_pause else R.drawable.ic_record)
        row.action.imageTintList = android.content.res.ColorStateList.valueOf(if (playing == f) pal.primary else pal.textSecondary)
        row.action.setOnClickListener { toggle(f) }
    }

    private fun toggle(f: File) {
        if (playing == f) { stopPlayback(); return }
        if (Prefs(this).unlockToPlay && !unlocked) { lock(); return }
        play(f)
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
            .setPositiveButton(tr("Elimina")) { _, _ -> if (playing == f) stopPlayback(); f.delete(); RecNotes.forget(this, f.name); load() }
            .setNegativeButton(tr("Annulla"), null)
            .show()
    }

    override fun onDestroy() {
        // schermata chiusa mentre la richiesta di sblocco è ancora aperta: la si chiude
        pending?.let { runCatching { it.cancel() } }
        pending = null
        super.onDestroy()
    }

    companion object {
        /** Sblocco conservato solo durante una rotazione (la activity viene ricreata). */
        private var keepUnlocked = false
    }
}

/**
 * Nomi e note delle registrazioni, nella memoria privata dell'app (finiscono anche nel backup cifrato).
 * Chiave = nome del file per la nota, "nome:" + nome del file per il nome breve.
 */
object RecNotes {
    const val MAX_TITLE = 60
    const val MAX_NOTE = 1000
    private const val TITLE = "nome:"
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("rec_notes", android.content.Context.MODE_PRIVATE)
    fun get(ctx: android.content.Context, name: String): String = p(ctx).getString(name, "") ?: ""
    fun set(ctx: android.content.Context, name: String, note: String) = put(ctx, name, note.trim().take(MAX_NOTE))
    fun title(ctx: android.content.Context, name: String): String = p(ctx).getString(TITLE + name, "") ?: ""
    fun setTitle(ctx: android.content.Context, name: String, title: String) =
        put(ctx, TITLE + name, title.replace('\n', ' ').trim().take(MAX_TITLE))
    /** Registrazione eliminata: via nome e nota. */
    fun forget(ctx: android.content.Context, name: String) { p(ctx).edit().remove(name).remove(TITLE + name).apply() }
    private fun put(ctx: android.content.Context, key: String, v: String) {
        p(ctx).edit().apply { if (v.isEmpty()) remove(key) else putString(key, v) }.apply()
    }
    /** Toglie nomi e note di registrazioni che non esistono più (eliminate o scadute). */
    fun prune(ctx: android.content.Context, existing: Set<String>) {
        val stale = p(ctx).all.keys.filter { it.removePrefix(TITLE) !in existing }
        if (stale.isNotEmpty()) p(ctx).edit().apply { stale.forEach { remove(it) } }.apply()
    }
}

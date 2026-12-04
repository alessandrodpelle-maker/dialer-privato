package org.privatedialer

import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView

/**
 * Chiamata rapida: pressione lunga sui tasti 2-9 del tastierino (a numero vuoto) per chiamare
 * un contatto scelto. Salvata solo sul telefono, insieme alle altre impostazioni.
 */
object SpeedDial {
    val KEYS = 2..9

    data class Entry(val number: String, val name: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("speed_dial", Context.MODE_PRIVATE)

    fun get(ctx: Context, key: Int): Entry? {
        val v = prefs(ctx).getString("k$key", null) ?: return null
        val parts = v.split('\u0001')
        return Entry(parts[0], parts.getOrElse(1) { "" }).takeIf { it.number.isNotBlank() }
    }

    fun set(ctx: Context, key: Int, e: Entry?) {
        prefs(ctx).edit().apply {
            if (e == null) remove("k$key") else putString("k$key", e.number + "\u0001" + e.name.replace('\u0001', ' '))
        }.apply()
    }

    /** Tutte le assegnazioni (per l'esportazione). */
    fun all(ctx: Context): Map<Int, Entry> = KEYS.mapNotNull { k -> get(ctx, k)?.let { k to it } }.toMap()

    /** Pressione lunga su un tasto: chiama se assegnato, altrimenti propone di assegnarlo. */
    fun onLongPress(a: BaseActivity, key: Int) {
        val e = get(a, key)
        if (e != null) { Telephony.placeCall(a, e.number); return }
        AlertDialog.Builder(a).setTitle(tr("Chiamata rapida {0}", key))
            .setMessage(tr("Nessun contatto assegnato a questo tasto. Vuoi sceglierne uno?"))
            .setPositiveButton(tr("Scegli")) { _, _ -> pick(a, key) {} }
            .setNegativeButton(tr("Annulla"), null).show()
    }

    /** Elenco dei contatti (dai dati già letti) con ricerca, per assegnare un tasto. */
    fun pick(a: BaseActivity, key: Int, done: () -> Unit) {
        val all = Data.snapshot?.contacts ?: runCatching { Contacts.all(a) }.getOrDefault(emptyList())
        if (all.isEmpty()) {
            android.widget.Toast.makeText(a, tr("Nessun contatto in rubrica"), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        var shown = all
        fun label(c: Contact) = c.name + "\n" + c.number + (if (c.typeLabel.isNotBlank()) " · " + c.typeLabel else "")
        val adapter = ArrayAdapter(a, android.R.layout.simple_list_item_1, shown.map(::label).toMutableList())
        val list = ListView(a).apply { this.adapter = adapter }
        val search = EditText(a).apply { hint = tr("Cerca contatti"); isSingleLine = true }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty().trim()
                shown = if (q.isEmpty()) all else Contacts.search(all, q, 200)
                adapter.clear(); adapter.addAll(shown.map(::label))
            }
        })
        val box = a.vbox(search, list).apply { setPadding(a.dp(16), a.dp(8), a.dp(16), 0) }
        (list.layoutParams as android.widget.LinearLayout.LayoutParams).height = a.dp(360)
        val d = AlertDialog.Builder(a).setTitle(tr("Chiamata rapida {0}", key)).setView(box)
            .setNegativeButton(tr("Annulla"), null).show()
        list.setOnItemClickListener { _, _, i, _ ->
            val c = shown.getOrNull(i) ?: return@setOnItemClickListener
            set(a, key, Entry(c.number, c.name))
            d.dismiss()
            android.widget.Toast.makeText(a, tr("Tasto {0}: {1}", key, c.name), android.widget.Toast.LENGTH_SHORT).show()
            done()
        }
    }
}

/** Impostazioni › Chiamate › Chiamata rapida: un tasto per riga, tocco per assegnare o togliere. */
internal fun SettingsActivity.speedDialPage() {
    header(tr("Chiamata rapida"))
    note(tr("Tieni premuto un tasto da 2 a 9 sul tastierino vuoto per chiamare il contatto assegnato."))
    for (k in SpeedDial.KEYS) {
        val e = SpeedDial.get(this, k)
        row(tr("Tasto {0}", k), e?.let { "${it.name} · ${it.number}" } ?: tr("Non assegnato"), null) {
            if (e == null) SpeedDial.pick(this, k) { build() }
            else iconMenu(tr("Tasto {0}", k), listOf(
                MenuEntry(R.drawable.ic_edit, tr("Cambia contatto")) { SpeedDial.pick(this, k) { build() } },
                MenuEntry(R.drawable.ic_delete, tr("Togli")) { SpeedDial.set(this, k, null); build() },
            ))
        }
    }
}

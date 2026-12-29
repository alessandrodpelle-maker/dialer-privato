package org.privatedialer

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Schermata principale: titolo grande, barra di ricerca,
 * schede Preferiti / Recenti / Contatti, pulsante del tastierino e
 * tastierino a scomparsa con ricerca smart-dial (T9 in Rust).
 */
class MainActivity : BaseActivity() {

    internal lateinit var search: EditText
    internal var title: TextView? = null
    internal lateinit var pages: List<View>
    internal lateinit var tabs: List<LinearLayout>
    internal lateinit var bottomNav: LinearLayout
    internal lateinit var dialFab: View
    internal lateinit var dialpad: LinearLayout
    internal lateinit var rootFrame: FrameLayout
    internal val dialpadReady get() = ::dialpad.isInitialized

    internal fun ensureDialpad() {
        if (dialpadReady) return
        dialpad = buildDialpad()
        rootFrame.addView(dialpad, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        dialpad.visibility = View.GONE
    }
    internal lateinit var digits: EditText
    internal lateinit var results: ListView
    internal lateinit var recentsAdapter: RowAdapter<RecentCall>
    internal lateinit var contactsAdapter: RowAdapter<Contact>
    internal lateinit var resultsAdapter: RowAdapter<Contact>
    internal lateinit var favAdapter: FavAdapter
    internal lateinit var emptyFav: TextView
    internal lateinit var emptyRecents: TextView
    /** Tutte le chiamate recenti; l'elenco mostrato dipende dal filtro (0 tutte, 1 in entrata, 2 in uscita). */
    internal var allRecents: List<RecentCall> = emptyList()
    internal var recentFilter = 0
    internal val filterChips = mutableListOf<TextView>()
    internal var showDuration = false
    /** Selezione multipla nei Recenti: chiave = id della prima chiamata della riga. */
    internal var selecting = false
    internal val selected = HashSet<Long>()
    internal lateinit var chipsBar: LinearLayout
    internal lateinit var selBar: LinearLayout
    internal lateinit var selCount: TextView
    internal lateinit var selAll: TextView
    internal var createdAnim = Anim.level
    /** Rubrica o registro cambiati dall'ultimo caricamento (avvisi di sistema). */
    @Volatile internal var dataDirty = true
    internal var loadedSig = ""
    internal var resumed = false
    internal val ui = android.os.Handler(android.os.Looper.getMainLooper())
    internal val reloadSoon = Runnable { if (resumed) reload() }
    internal val changes = object : android.database.ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            dataDirty = true
            // schermata aperta: si aggiorna subito (raggruppando avvisi ravvicinati)
            if (resumed) { ui.removeCallbacks(reloadSoon); ui.postDelayed(reloadSoon, 400) }
        }
    }

    internal var all: List<Contact> = emptyList()
    internal var currentTab = 1
    internal var tone: ToneGenerator? = null
    internal var roleAsked = false
    internal var permsAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val t0 = android.os.SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val column = vbox()
        run {
            // titolo grande in alto, contenuti più vicini al pollice
            title = text(tr("Telefono"), 34f, pal.text, gravity = Gravity.CENTER).apply {
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            }
            column.addView(title, lp(MATCH, dp(150)))
        }
        column.addView(searchBar(), lp(MATCH, WRAP).apply { setMargins(dp(16), dp(12), dp(16), dp(8)) })

        val content = FrameLayout(this).apply {
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
        }
        recentsAdapter = RowAdapter(this, pal, emptyList(), this::bindRecent)
        contactsAdapter = RowAdapter(this, pal, emptyList(), this::bindContact)
        resultsAdapter = RowAdapter(this, pal, emptyList(), this::bindContact)
        favAdapter = FavAdapter()

        val favGrid = GridView(this).apply {
            numColumns = 3
            adapter = favAdapter
            verticalSpacing = dp(8)
            setPadding(dp(8), dp(8), dp(8), dp(88))
            clipToPadding = false
            setOnItemClickListener { _, _, pos, _ -> Telephony.placeCall(this@MainActivity, favAdapter.items[pos].number) }
            setOnItemLongClickListener { _, _, pos, _ ->
                favAdapter.items[pos].let { NumberActions.show(this@MainActivity, it.number, it.name, ::reload) }; true
            }
        }
        emptyFav = emptyText(tr("Nessun preferito.\nAggiungi una stella ai contatti nella rubrica."))
        val favPage = FrameLayout(this).apply { addView(favGrid); addView(emptyFav) }

        val recentsList = list(recentsAdapter).apply {
            setOnItemClickListener { _, _, pos, _ ->
                val c = recentsAdapter.items[pos]
                if (selecting) toggleSelected(c) else NumberActions.show(this@MainActivity, c.number, c.name, ::reload) { showCallDetails(c) }
            }
            setOnItemLongClickListener { _, v, pos, _ ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (!selecting) { selecting = true; selected.clear() }
                toggleSelected(recentsAdapter.items[pos]); true
            }
        }
        emptyRecents = emptyText(tr("Nessuna chiamata recente"))
        selCount = text("", 16f, pal.text, medium = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        selAll = text(tr("Seleziona tutto"), 14f, pal.primary, medium = true, gravity = Gravity.CENTER).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
            setOnClickListener { toggleSelectAll() }
        }
        fun barIcon(res: Int, desc: String, onClick: () -> Unit) = icon(res, pal.text).apply {
            contentDescription = desc
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { onClick() }
        }
        selBar = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(barIcon(R.drawable.ic_close, tr("Annulla selezione")) { endSelection() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(selCount, lp(0, WRAP, 1f).apply { leftMargin = dp(4) })
            addView(selAll, lp(WRAP, WRAP))
            addView(barIcon(R.drawable.ic_block, tr("Blocca i numeri selezionati")) { confirmBlock() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(barIcon(R.drawable.ic_delete, tr("Elimina le chiamate selezionate")) { confirmDelete() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            visibility = View.GONE
        }
        val chips = hbox().apply {
            setPadding(dp(12), dp(8), dp(12), dp(4))
            listOf(tr("Tutte"), tr("In entrata"), tr("In uscita")).forEachIndexed { i, label ->
                val chip = text(label, 14f, pal.text, medium = true, gravity = Gravity.CENTER).apply {
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    isClickable = true
                    setOnClickListener { recentFilter = i; endSelection(); applyRecentFilter() }
                }
                filterChips += chip
                addView(chip, lp(WRAP, WRAP).apply { rightMargin = dp(8) })
            }
        }
        chipsBar = chips
        val recentsPage = vbox(chips, selBar, FrameLayout(this).apply { addView(recentsList); addView(emptyRecents) }).apply {
            (getChildAt(2).layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f }
        }
        styleChips()

        val contactsList = list(contactsAdapter).apply {
            isFastScrollEnabled = true
            setOnItemClickListener { _, _, pos, _ -> pickNumber(contactsAdapter.items[pos]) }
        }
        results = list(resultsAdapter).apply {
            setOnItemClickListener { _, _, pos, _ ->
                val c = resultsAdapter.items[pos]
                if (c.id < 0) createContact(c.number) else Telephony.placeCall(this@MainActivity, c.number)
            }
            visibility = View.GONE
        }
        pages = listOf(favPage, recentsPage, contactsList)
        pages.forEach { content.addView(it) }
        content.addView(results)
        column.addView(content, lp(MATCH, 0, 1f).apply { setMargins(dp(12), dp(4), dp(12), dp(8)) })

        bottomNav = bottomNavigation()
        column.addView(bottomNav)
        root.addView(column)

        dialFab = fab(R.drawable.ic_dialpad, pal.primary, pal.onPrimary) { showDialpad(true) }.apply {
            contentDescription = tr("Tastierino")
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(16), dp(88))
            }
        }
        root.addView(dialFab)

        // il tastierino si costruisce al primo uso: avvio più rapido e meno memoria se non serve
        rootFrame = root

        setContentView(root)
        runCatching {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, changes)
            contentResolver.registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI, true, changes)
        }
        // schermata ricreata (tema, animazioni): si riusano i dati già letti, poi onResume li verifica
        Data.snapshot?.takeIf { it.sig == dataSignature() }?.let { snap ->
            dataDirty = false
            loadedSig = snap.sig
            show(snap)
        }
        selectTab(1)
        // schermata ricreata (rotazione, tema): si riprende tutto com'era. L'intent è quello
        // con cui l'app era stata aperta, già gestito: rileggerlo sostituirebbe il numero composto
        if (savedInstanceState == null) handleIntent(intent) else {
            restoreLists(savedInstanceState)
            restoreDialpad(savedInstanceState)
        }
        CrashReporter.showIfAny(this)
        val built = android.os.SystemClock.uptimeMillis() - t0
        window.decorView.post {
            android.util.Log.i(TAG, "avvio: app ${App.appInitMs} ms, schermata $built ms, primo disegno ${android.os.SystemClock.uptimeMillis() - t0} ms")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab)
        outState.putInt(STATE_FILTER, recentFilter)
        outState.putString(STATE_SEARCH, search.text.toString())
        saveDialpad(outState)
    }

    /** Scheda aperta, filtro dei Recenti e testo cercato, come prima che la schermata venisse ricreata. */
    private fun restoreLists(saved: Bundle) {
        selectTab(saved.getInt(STATE_TAB, 1).coerceIn(pages.indices))
        recentFilter = saved.getInt(STATE_FILTER, 0).coerceIn(filterChips.indices)
        applyRecentFilter()
        val q = saved.getString(STATE_SEARCH).orEmpty()
        if (q.isNotEmpty()) {
            search.setText(q)
            search.setSelection(search.text.length)
            search.requestFocus()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // animazioni cambiate nelle impostazioni: si ricostruisce la schermata
        if (createdAnim != Anim.level) { recreate(); return }
        ensureRoleAndPermissions()
        runCatching { SpamLists.refreshDue(this) }
        tone = if (Prefs(this).dialpadTones) runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 70) }.getOrNull() else null
        resumed = true
        if (dataDirty || dataSignature() != loadedSig) reload()
        else {
            // si aggiornano subito gli orari relativi ("5 minuti fa"); poi un controllo leggero
            // in background decide se serve rileggere (gli avvisi di sistema possono mancare)
            applyRecentFilter()
            Data.checkChanged(this) { changed ->
                if (isDestroyed) return@checkChanged
                if (changed) reload() else android.util.Log.i(TAG, "ricarica saltata: nessun cambiamento")
            }
        }
    }

    /** Impostazioni e permessi che cambiano il contenuto degli elenchi. */
    internal fun dataSignature(): String {
        val p = Prefs(this)
        return listOf(
            p.nameLastFirst, p.sortByLastName, p.businessIds, p.callRetentionDays,
            // "Sospetto spam" nei Recenti: si ricalcola se cambiano le regole
            p.spamEnabled, p.blockTelemarketing, p.spamList.hashCode(), p.spamAllow.hashCode(),
            // "Bloccato" nei Recenti: si ricalcola dopo un blocco o uno sblocco
            Blocked.rev,
            checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
            checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED,
        ).joinToString()
    }

    override fun onPause() {
        resumed = false
        ui.removeCallbacks(reloadSoon)
        tone?.release(); tone = null
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selecting -> endSelection()
            dialpadReady && dialpad.visibility == View.VISIBLE -> showDialpad(false)
            search.text.isNotEmpty() -> search.setText("")
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    internal fun handleIntent(i: Intent?) {
        val data = i?.data
        if (data?.scheme == "tel") {
            showDialpad(true)
            setDigits(NativeCore.normalize(data.schemeSpecificPart))
        } else if (i?.action == Intent.ACTION_DIAL) {
            showDialpad(true)
        }
    }

    @Volatile internal var loadPending = false

    /** Rilettura di rubrica e cronologia nell'archivio condiviso; una sola alla volta. */
    internal fun reload() {
        if (loadPending) return
        loadPending = true
        dataDirty = false
        loadedSig = dataSignature()
        Data.load(this, loadedSig) { snap ->
            loadPending = false
            if (!isDestroyed) show(snap)
        }
    }

    internal fun show(snap: Data.Snapshot) {
        all = snap.contacts
        contactsAdapter.update(snap.people)
        favAdapter.items = snap.favorites; favAdapter.notifyDataSetChanged()
        emptyFav.visibility = if (snap.favorites.isEmpty()) View.VISIBLE else View.GONE
        allRecents = snap.recents
        applyRecentFilter()
        // ricerca ripresa prima che la rubrica fosse caricata (app chiusa dal sistema): si ripete
        val q = if (dialpadReady && dialpad.visibility == View.VISIBLE) digits.text else search.text
        if (q.isNotEmpty()) onQuery(q.toString())
    }

    /** In background: si svuotano elenchi e rubrica in memoria (si ricaricano al ritorno). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Solo quando il sistema chiede davvero memoria (app in background da un po'):
        // all'uscita normale gli elenchi restano, così al ritorno non si rilegge nulla.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            dataDirty = true
            Data.clear()
            all = emptyList()
            contactsAdapter.update(emptyList())
            resultsAdapter.update(emptyList())
            allRecents = emptyList()
            recentsAdapter.update(emptyList())
            favAdapter.items = emptyList(); favAdapter.notifyDataSetChanged()
        }
    }

    override fun onDestroy() {
        runCatching { contentResolver.unregisterContentObserver(changes) }
        ui.removeCallbacks(reloadSoon)
        super.onDestroy()
    }

    // ---------- barra di ricerca ----------

    internal fun searchBar(): View {
        search = EditText(this).apply {
            hint = tr("Cerca contatti")
            setHintTextColor(pal.textSecondary)
            setTextColor(pal.text)
            textSize = 16f
            background = null
            isSingleLine = true
            setPadding(dp(12), 0, dp(4), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = onQuery(s?.toString() ?: "")
            })
        }
        val more = icon(R.drawable.ic_more_vert, pal.textSecondary).apply {
            contentDescription = tr("Altre opzioni")
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { v -> overflow(v) }
        }
        return hbox(icon(R.drawable.ic_search, pal.textSecondary), search, more).apply {
            search.layoutParams = lp(0, WRAP, 1f)
            setPadding(dp(16), 0, dp(4), 0)
            minimumHeight = dp(48)
            background = roundRect(pal.surface, dpf(24f))
        }
    }

    internal fun overflow(@Suppress("UNUSED_PARAMETER") anchor: View) {
        iconMenu(null, listOf(
            MenuEntry(R.drawable.ic_settings, tr("Impostazioni")) { startActivity(Intent(this, SettingsActivity::class.java)) },
            MenuEntry(R.drawable.ic_folder, tr("Registrazioni")) { startActivity(Intent(this, RecordingsActivity::class.java)) },
            MenuEntry(R.drawable.ic_delete, tr("Cancella cronologia chiamate")) {
                android.app.AlertDialog.Builder(this)
                    .setMessage(tr("Eliminare tutta la cronologia delle chiamate?"))
                    .setPositiveButton(tr("Elimina")) { _, _ -> Contacts.clearCallLog(this); reload() }
                    .setNegativeButton(tr("Annulla"), null).show()
            },
        ))
    }

    internal fun onQuery(q: String) {
        val searching = q.isNotEmpty()
        results.visibility = if (searching) View.VISIBLE else View.GONE
        pages.forEachIndexed { i, v -> v.visibility = if (!searching && i == currentTab) View.VISIBLE else View.GONE }
        if (!searching) return
        val t0 = System.nanoTime()
        val found = Contacts.search(all, q).toMutableList()
        // solo durata e lunghezza: mai il testo cercato nel registro
        android.util.Log.i(TAG, "ricerca: %.2f ms, %d caratteri, %d contatti".format((System.nanoTime() - t0) / 1e6, q.length, all.size))
        val digitsQuery = q.all { it.isDigit() || it in "+*#" }
        if (digitsQuery) found += Contact(-1, tr("Crea nuovo contatto"), q, "", null, false)
        resultsAdapter.update(found)
    }

    // ---------- schede ----------

    internal fun bottomNavigation(): LinearLayout {
        val items = listOf(R.drawable.ic_star to tr("Preferiti"), R.drawable.ic_history to tr("Recenti"), R.drawable.ic_person to tr("Contatti"))
        tabs = items.mapIndexed { i, (ic, label) ->
            vbox(
                icon(ic, pal.textSecondary).apply { (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL },
                text(label, 12f, pal.textSecondary, medium = true, gravity = Gravity.CENTER),
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(10))
                // nessun effetto alla pressione: il cambio scheda è segnalato dalla pillola
                background = null
                setOnClickListener { selectTab(i) }
            }
        }
        tabs.forEach { t ->
            t.getChildAt(0).visibility = View.GONE
            (t.getChildAt(1) as TextView).apply { textSize = 15f; setPadding(dp(16), dp(6), dp(16), dp(6)) }
            (t.getChildAt(1).layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            t.setPadding(0, dp(8), 0, dp(14))
        }
        return hbox().apply {
            tabs.forEach { addView(it, lp(0, WRAP, 1f)) }
            setBackgroundColor(pal.bg)
        }
    }

    internal fun selectTab(i: Int) {
        if (i != 1) endSelection()
        currentTab = i
        title?.text = listOf(tr("Preferiti"), tr("Recenti"), tr("Contatti"))[i]
        tabs.forEachIndexed { idx, tab ->
            val color = if (idx == i) pal.primary else pal.textSecondary
            (tab.getChildAt(0) as ImageView).imageTintList = android.content.res.ColorStateList.valueOf(color)
            (tab.getChildAt(1) as TextView).apply {
                setTextColor(if (idx == i) pal.text else pal.textSecondary)
                typeface = android.graphics.Typeface.create("sans-serif-medium", if (idx == i) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                background = if (idx == i) roundRect(if (pal.dark) 0x26FFFFFF else 0x14000000, dpf(18f)) else null
            }
        }
        if (search.text.isEmpty()) pages.forEachIndexed { idx, v -> v.visibility = if (idx == i) View.VISIBLE else View.GONE }
    }

    // ---------- elenchi ----------

    internal fun list(a: android.widget.ListAdapter) = ListView(this).apply {
        adapter = a
        divider = null
        selector = android.graphics.drawable.ColorDrawable(0)
        setPadding(0, 0, 0, dp(88))
        clipToPadding = false
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, state: Int) {
                if (state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) hideKeyboard()
            }
            override fun onScroll(v: AbsListView?, a: Int, b: Int, c: Int) {}
        })
    }

    internal fun emptyText(s: String) = text(s, 16f, pal.textSecondary, gravity = Gravity.CENTER).apply {
        layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        setPadding(dp(32), 0, dp(32), dp(80))
    }

    // ---------- selezione multipla nei Recenti ----------

    internal inner class FavAdapter : android.widget.BaseAdapter() {
        var items: List<Contact> = emptyList()
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convertView: View?, parent: android.view.ViewGroup?): View {
            val c = items[p]
            val img = ImageView(this@MainActivity).apply { setAvatar(c.name, c.id.toString(), c.photo, 72) }
            val name = text(c.name, 14f, pal.text, gravity = Gravity.CENTER).apply { maxLines = 1 }
            return vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                addView(img, LinearLayout.LayoutParams(dp(72), dp(72)))
                addView(name, lp(MATCH, WRAP).apply { topMargin = dp(8) })
            }
        }
    }

    // ---------- tastierino ----------

    // ---------- ruolo e permessi ----------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        reload()
    }

    companion object {
        internal const val TAG = "Dialer"
        internal const val REQ_ROLE = 1
        internal const val REQ_PERMS = 2
        private const val STATE_TAB = "scheda"
        private const val STATE_FILTER = "recenti.filtro"
        private const val STATE_SEARCH = "ricerca"
    }
}

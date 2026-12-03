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
import android.widget.PopupMenu
import android.widget.TextView

/**
 * Schermata principale: titolo grande, barra di ricerca,
 * schede Preferiti / Recenti / Contatti, pulsante del tastierino e
 * tastierino a scomparsa con ricerca smart-dial (T9 in Rust).
 */
class MainActivity : BaseActivity() {

    private lateinit var search: EditText
    private var title: TextView? = null
    private lateinit var pages: List<View>
    private lateinit var tabs: List<LinearLayout>
    private lateinit var bottomNav: LinearLayout
    private lateinit var dialFab: View
    private lateinit var dialpad: LinearLayout
    private lateinit var digits: TextView
    private lateinit var results: ListView
    private lateinit var recentsAdapter: RowAdapter<RecentCall>
    private lateinit var contactsAdapter: RowAdapter<Contact>
    private lateinit var resultsAdapter: RowAdapter<Contact>
    private lateinit var favAdapter: FavAdapter
    private lateinit var emptyFav: TextView
    private lateinit var emptyRecents: TextView
    /** Tutte le chiamate recenti; l'elenco mostrato dipende dal filtro (0 tutte, 1 in entrata, 2 in uscita). */
    private var allRecents: List<RecentCall> = emptyList()
    private var recentFilter = 0
    private val filterChips = mutableListOf<TextView>()
    private var showDuration = false
    /** Selezione multipla nei Recenti: chiave = id della prima chiamata della riga. */
    private var selecting = false
    private val selected = HashSet<Long>()
    private lateinit var chipsBar: LinearLayout
    private lateinit var selBar: LinearLayout
    private lateinit var selCount: TextView
    private lateinit var selAll: TextView
    private var createdAnim = Anim.level
    /** Rubrica o registro cambiati dall'ultimo caricamento (avvisi di sistema). */
    @Volatile private var dataDirty = true
    private var loadedSig = ""
    @Volatile private var loadedPrint = ""
    private var resumed = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val reloadSoon = Runnable { if (resumed) reload() }
    private val changes = object : android.database.ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            dataDirty = true
            // schermata aperta: si aggiorna subito (raggruppando avvisi ravvicinati)
            if (resumed) { ui.removeCallbacks(reloadSoon); ui.postDelayed(reloadSoon, 400) }
        }
    }

    private var all: List<Contact> = emptyList()
    private var currentTab = 1
    private var tone: ToneGenerator? = null
    private var roleAsked = false
    private var permsAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val column = vbox()
        run {
            // titolo grande in alto, contenuti più vicini al pollice
            title = text("Telefono", 34f, pal.text, gravity = Gravity.CENTER).apply {
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            }
            column.addView(title, lp(MATCH, dp(150)))
        }
        column.addView(searchBar(), lp(MATCH, WRAP).apply { setMargins(dp(16), dp(12), dp(16), dp(8)) })

        val content = FrameLayout(this).apply {
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
        }
        recentsAdapter = RowAdapter(this, pal, emptyList(), ::bindRecent)
        contactsAdapter = RowAdapter(this, pal, emptyList(), ::bindContact)
        resultsAdapter = RowAdapter(this, pal, emptyList(), ::bindContact)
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
        emptyFav = emptyText("Nessun preferito.\nAggiungi una stella ai contatti nella rubrica.")
        val favPage = FrameLayout(this).apply { addView(favGrid); addView(emptyFav) }

        val recentsList = list(recentsAdapter).apply {
            setOnItemClickListener { _, _, pos, _ ->
                val c = recentsAdapter.items[pos]
                if (selecting) toggleSelected(c) else NumberActions.show(this@MainActivity, c.number, c.name, ::reload)
            }
            setOnItemLongClickListener { _, v, pos, _ ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (!selecting) { selecting = true; selected.clear() }
                toggleSelected(recentsAdapter.items[pos]); true
            }
        }
        emptyRecents = emptyText("Nessuna chiamata recente")
        selCount = text("", 16f, pal.text, medium = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        selAll = text("Seleziona tutto", 14f, pal.primary, medium = true, gravity = Gravity.CENTER).apply {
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
            addView(barIcon(R.drawable.ic_close, "Annulla selezione") { endSelection() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(selCount, lp(0, WRAP, 1f).apply { leftMargin = dp(4) })
            addView(selAll, lp(WRAP, WRAP))
            addView(barIcon(R.drawable.ic_delete, "Elimina le chiamate selezionate") { confirmDelete() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            visibility = View.GONE
        }
        val chips = hbox().apply {
            setPadding(dp(12), dp(8), dp(12), dp(4))
            listOf("Tutte", "In entrata", "In uscita").forEachIndexed { i, label ->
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
            contentDescription = "Tastierino"
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(16), dp(88))
            }
        }
        root.addView(dialFab)

        dialpad = buildDialpad()
        root.addView(dialpad, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        dialpad.visibility = View.GONE

        setContentView(root)
        runCatching {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, changes)
            contentResolver.registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI, true, changes)
        }
        selectTab(1)
        handleIntent(intent)
        CrashReporter.showIfAny(this)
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
            val app = applicationContext
            loader.execute {
                val changed = runCatching { Contacts.fingerprint(app) }.getOrDefault("") != loadedPrint
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (changed) reload() else android.util.Log.i(TAG, "ricarica saltata: nessun cambiamento")
                }
            }
        }
    }

    /** Impostazioni e permessi che cambiano il contenuto degli elenchi. */
    private fun dataSignature(): String {
        val p = Prefs(this)
        return listOf(
            p.nameLastFirst, p.sortByLastName, p.businessIds,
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
            dialpad.visibility == View.VISIBLE -> showDialpad(false)
            search.text.isNotEmpty() -> search.setText("")
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun handleIntent(i: Intent?) {
        val data = i?.data
        if (data?.scheme == "tel") {
            showDialpad(true)
            digits.text = NativeCore.normalize(data.schemeSpecificPart)
            onQuery(digits.text.toString())
        } else if (i?.action == Intent.ACTION_DIAL) {
            showDialpad(true)
        }
    }

    /** Lettura di rubrica e cronologia fuori dal thread grafico; una sola alla volta. */
    private val loader = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var loadPending = false

    private fun reload() {
        if (loadPending) return
        loadPending = true
        dataDirty = false
        loadedSig = dataSignature()
        val app = applicationContext
        loader.execute {
            val t0 = android.os.SystemClock.elapsedRealtime()
            // impronta letta prima dei dati: un cambiamento a metà lettura viene visto al prossimo ritorno
            loadedPrint = runCatching { Contacts.fingerprint(app) }.getOrDefault("")
            val contacts = runCatching { Contacts.all(app) }.getOrDefault(emptyList())
            Contacts.prepareSearch(contacts)
            val people = Contacts.people(contacts)
            val favs = Contacts.favorites(contacts)
            val recents = runCatching { Contacts.recents(app) }.getOrDefault(emptyList())
            if (Prefs(app).businessIds) recents.forEach { r ->
                if (r.name.isNullOrBlank() && r.number.isNotEmpty()) r.business = BusinessDb.name(app, r.number)
            }
            android.util.Log.i(TAG, "ricarica: ${android.os.SystemClock.elapsedRealtime() - t0} ms, ${contacts.size} numeri in rubrica, ${recents.size} righe di registro")
            runOnUiThread {
                loadPending = false
                if (isDestroyed) return@runOnUiThread
                all = contacts
                contactsAdapter.update(people)
                favAdapter.items = favs; favAdapter.notifyDataSetChanged()
                emptyFav.visibility = if (favs.isEmpty()) View.VISIBLE else View.GONE
                allRecents = recents
                applyRecentFilter()
            }
        }
    }

    /** In background: si svuotano elenchi e rubrica in memoria (si ricaricano al ritorno). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Solo quando il sistema chiede davvero memoria (app in background da un po'):
        // all'uscita normale gli elenchi restano, così al ritorno non si rilegge nulla.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            dataDirty = true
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
        loader.shutdown()
        super.onDestroy()
    }

    // ---------- barra di ricerca ----------

    private fun searchBar(): View {
        search = EditText(this).apply {
            hint = "Cerca contatti"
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
            contentDescription = "Altre opzioni"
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

    private fun overflow(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Registrazioni")
            menu.add(0, 2, 1, "Cancella cronologia chiamate")
            menu.add(0, 3, 2, "Impostazioni")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> startActivity(Intent(this@MainActivity, RecordingsActivity::class.java))
                    2 -> android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("Eliminare tutta la cronologia delle chiamate?")
                        .setPositiveButton("Elimina") { _, _ -> Contacts.clearCallLog(this@MainActivity); reload() }
                        .setNegativeButton("Annulla", null).show()
                    3 -> startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                }
                true
            }
            show()
        }
    }

    private fun onQuery(q: String) {
        val searching = q.isNotEmpty()
        results.visibility = if (searching) View.VISIBLE else View.GONE
        pages.forEachIndexed { i, v -> v.visibility = if (!searching && i == currentTab) View.VISIBLE else View.GONE }
        if (!searching) return
        val t0 = System.nanoTime()
        val found = Contacts.search(all, q).toMutableList()
        // solo durata e lunghezza: mai il testo cercato nel registro
        android.util.Log.i(TAG, "ricerca: %.2f ms, %d caratteri, %d contatti".format((System.nanoTime() - t0) / 1e6, q.length, all.size))
        val digitsQuery = q.all { it.isDigit() || it in "+*#" }
        if (digitsQuery) found += Contact(-1, "Crea nuovo contatto", q, "", null, false)
        resultsAdapter.update(found)
    }

    // ---------- schede ----------

    private fun bottomNavigation(): LinearLayout {
        val items = listOf(R.drawable.ic_star to "Preferiti", R.drawable.ic_history to "Recenti", R.drawable.ic_person to "Contatti")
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

    private fun selectTab(i: Int) {
        if (i != 1) endSelection()
        currentTab = i
        title?.text = listOf("Preferiti", "Recenti", "Contatti")[i]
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

    private fun list(a: android.widget.ListAdapter) = ListView(this).apply {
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

    private fun emptyText(s: String) = text(s, 16f, pal.textSecondary, gravity = Gravity.CENTER).apply {
        layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        setPadding(dp(32), 0, dp(32), dp(80))
    }

    private fun styleChips() {
        filterChips.forEachIndexed { i, chip ->
            val on = i == recentFilter
            chip.background = roundRect(if (on) pal.primary else pal.card, dpf(16f))
            chip.setTextColor(if (on) pal.onPrimary else pal.text)
        }
    }

    /** Filtro dei Recenti: le perse e le rifiutate stanno con quelle in entrata. */
    private fun applyRecentFilter() {
        showDuration = Prefs(this).showCallDuration
        val shown = when (recentFilter) {
            1 -> allRecents.filter { it.type != CallLog.Calls.OUTGOING_TYPE }
            2 -> allRecents.filter { it.type == CallLog.Calls.OUTGOING_TYPE }
            else -> allRecents
        }
        recentsAdapter.update(shown)
        emptyRecents.text = when (recentFilter) {
            1 -> "Nessuna chiamata in entrata"
            2 -> "Nessuna chiamata in uscita"
            else -> "Nessuna chiamata recente"
        }
        emptyRecents.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        styleChips()
    }

    private fun durationLabel(sec: Long): String = when {
        sec <= 0 -> ""
        sec < 60 -> "$sec s"
        sec < 3600 -> if (sec % 60 == 0L) "${sec / 60} min" else "${sec / 60} min ${sec % 60} s"
        else -> "${sec / 3600} h ${sec / 60 % 60} min"
    }

    private fun bindRecent(row: ListRow, c: RecentCall) {
        val name = c.name?.takeIf { it.isNotBlank() } ?: c.business
        val isSel = selecting && c.id in selected
        row.avatar.imageTintList = null
        if (isSel) {
            row.avatar.setImageResource(R.drawable.ic_check)
            row.avatar.imageTintList = android.content.res.ColorStateList.valueOf(pal.onPrimary)
            row.avatar.background = oval(pal.primary)
            row.avatar.setPadding(dp(8), dp(8), dp(8), dp(8))
        } else {
            row.avatar.background = null
            row.avatar.setPadding(0, 0, 0, 0)
            row.avatar.setAvatar(name, c.number, c.photo)
        }
        row.foreground = if (isSel) android.graphics.drawable.ColorDrawable((pal.primary and 0x00FFFFFF) or 0x24000000) else null
        val missed = c.type == CallLog.Calls.MISSED_TYPE || c.type == CallLog.Calls.REJECTED_TYPE
        val title = (name ?: c.number.ifEmpty { "Numero privato" }) + if (c.count > 1) " (${c.count})" else ""
        row.title.text = title
        row.title.setTextColor(if (missed) pal.missed else pal.text)
        val (ic, tint) = when (c.type) {
            CallLog.Calls.OUTGOING_TYPE -> R.drawable.ic_call_made to pal.green
            CallLog.Calls.MISSED_TYPE -> R.drawable.ic_call_missed to pal.missed
            CallLog.Calls.BLOCKED_TYPE, CallLog.Calls.REJECTED_TYPE -> R.drawable.ic_block to pal.textSecondary
            CallLog.Calls.VOICEMAIL_TYPE -> R.drawable.ic_voicemail to pal.textSecondary
            else -> R.drawable.ic_call_received to pal.primary
        }
        row.subIcon.visibility = View.VISIBLE
        row.subIcon.setImageResource(ic)
        row.subIcon.imageTintList = android.content.res.ColorStateList.valueOf(tint)
        val whenTxt = DateUtils.getRelativeTimeSpanString(c.date, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        val status = when (c.type) {
            CallLog.Calls.MISSED_TYPE -> "Persa"
            CallLog.Calls.REJECTED_TYPE -> "Rifiutata"
            else -> ""
        }
        val dur = if (showDuration && c.type != CallLog.Calls.MISSED_TYPE && c.type != CallLog.Calls.REJECTED_TYPE) durationLabel(c.duration) else ""
        val line = listOf(status, c.typeLabel, whenTxt.toString(), dur).filter { it.isNotEmpty() }.joinToString(" · ")
        row.subtitle.text = if (status.isEmpty()) line else android.text.SpannableString(line).apply {
            setSpan(android.text.style.ForegroundColorSpan(pal.missed), 0, status.length, 0)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, status.length, 0)
        }
        row.action.visibility = if (c.number.isEmpty() || selecting) View.INVISIBLE else View.VISIBLE
        row.action.setImageResource(R.drawable.ic_call)
        row.action.setOnClickListener { Telephony.placeCall(this, c.number) }
    }

    // ---------- selezione multipla nei Recenti ----------

    private fun toggleSelected(c: RecentCall) {
        if (!selected.remove(c.id)) selected += c.id
        if (selected.isEmpty()) { endSelection(); return }
        updateSelectionBar()
    }

    private fun toggleSelectAll() {
        val visible = recentsAdapter.items
        if (visible.all { it.id in selected }) selected.clear() else visible.forEach { selected += it.id }
        if (selected.isEmpty()) { endSelection(); return }
        updateSelectionBar()
    }

    private fun updateSelectionBar() {
        chipsBar.visibility = if (selecting) View.GONE else View.VISIBLE
        selBar.visibility = if (selecting) View.VISIBLE else View.GONE
        val calls = recentsAdapter.items.filter { it.id in selected }.sumOf { it.ids.size }
        selCount.text = if (calls == 1) "1 chiamata" else "$calls chiamate"
        selAll.text = if (recentsAdapter.items.isNotEmpty() && recentsAdapter.items.all { it.id in selected }) "Deseleziona tutto" else "Seleziona tutto"
        recentsAdapter.notifyDataSetChanged()
    }

    private fun endSelection() {
        if (!selecting) return
        selecting = false
        selected.clear()
        updateSelectionBar()
    }

    private fun confirmDelete() {
        val rows = recentsAdapter.items.filter { it.id in selected }
        val ids = rows.flatMap { it.ids }
        if (ids.isEmpty()) return
        val msg = if (ids.size == 1) "Vuoi eliminare 1 chiamata dal registro?" else "Vuoi eliminare ${ids.size} chiamate dal registro?"
        android.app.AlertDialog.Builder(this)
            .setMessage(msg)
            .setNegativeButton("Annulla", null)
            .setPositiveButton("Elimina") { _, _ ->
                val app = applicationContext
                loader.execute {
                    val n = runCatching { Contacts.deleteCalls(app, ids) }.getOrDefault(0)
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        android.widget.Toast.makeText(this, if (n == 1) "1 chiamata eliminata" else "$n chiamate eliminate", android.widget.Toast.LENGTH_SHORT).show()
                        endSelection()
                        reload()
                    }
                }
            }
            .show()
    }

    private fun bindContact(row: ListRow, c: Contact) {
        if (c.id < 0) {
            row.avatar.setImageResource(R.drawable.ic_person)
            row.avatar.imageTintList = android.content.res.ColorStateList.valueOf(pal.primary)
            row.title.text = c.name
            row.title.setTextColor(pal.primary)
            row.subIcon.visibility = View.GONE
            row.subtitle.text = c.number
            row.action.visibility = View.INVISIBLE
            return
        }
        row.avatar.setAvatar(c.name, c.id.toString(), c.photo)
        row.title.text = c.name
        row.title.setTextColor(pal.text)
        row.subIcon.visibility = View.GONE
        row.subtitle.text = if (c.typeLabel.isNotEmpty()) "${c.typeLabel} · ${c.number}" else c.number
        row.action.visibility = View.VISIBLE
        row.action.setImageResource(R.drawable.ic_call)
        row.action.setOnClickListener { Telephony.placeCall(this, c.number) }
    }

    private fun pickNumber(c: Contact) {
        val nums = Contacts.numbersOf(all, c.id)
        if (nums.size <= 1) { NumberActions.show(this, c.number, c.name, ::reload); return }
        android.app.AlertDialog.Builder(this)
            .setTitle(c.name)
            .setItems(nums.map { "${it.typeLabel}: ${it.number}" }.toTypedArray()) { _, i ->
                NumberActions.show(this, nums[i].number, c.name, ::reload)
            }.show()
    }

    private fun createContact(number: String) {
        startActivity(
            Intent(Intent.ACTION_INSERT_OR_EDIT).setType(android.provider.ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, number)
        )
    }

    private inner class FavAdapter : android.widget.BaseAdapter() {
        var items: List<Contact> = emptyList()
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convertView: View?, parent: android.view.ViewGroup?): View {
            val c = items[p]
            val img = ImageView(this@MainActivity).apply { setAvatar(c.name, c.id.toString(), c.photo) }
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

    private fun buildDialpad(): LinearLayout {
        digits = text("", 32f, pal.text, gravity = Gravity.CENTER).apply { maxLines = 1 }
        val back = icon(R.drawable.ic_backspace, pal.textSecondary).apply {
            contentDescription = "Cancella"
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener {
                val t = digits.text
                if (t.isNotEmpty()) setDigits(t.subSequence(0, t.length - 1).toString())
            }
            setOnLongClickListener { setDigits(""); true }
        }
        val header = hbox(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)) }, digits, back).apply {
            digits.layoutParams = lp(0, WRAP, 1f)
            setPadding(dp(16), dp(12), dp(8), dp(4))
        }
        val keys = listOf(
            "1" to "", "2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO",
            "7" to "PQRS", "8" to "TUV", "9" to "WXYZ", "*" to "", "0" to "+", "#" to "",
        )
        val grid = GridLayout(this).apply {
            columnCount = 3
            keys.forEach { (d, letters) ->
                val key = vbox(
                    text(d, 30f, pal.text, gravity = Gravity.CENTER),
                    text(letters.ifEmpty { if (d == "1") "∞" else " " }, 11f, pal.textSecondary, medium = true, gravity = Gravity.CENTER),
                ).apply {
                    gravity = Gravity.CENTER
                    background = ripple(pal.ripple, null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
                    setOnClickListener { v -> pressKey(v, d[0]) }
                    when (d) {
                        "0" -> setOnLongClickListener { pressKey(it, '+'); true }
                        "1" -> setOnLongClickListener { Telephony.callVoicemail(this@MainActivity); true }
                    }
                }
                addView(key, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; height = dp(68)
                })
            }
        }
        val call = fab(R.drawable.ic_call, pal.green, 0xFFFFFFFF.toInt(), 64, 28) {
            val n = digits.text.toString()
            if (n.isEmpty()) {
                // come AOSP: il tasto verde a vuoto richiama l'ultimo numero composto
                Contacts.recents(this).firstOrNull { it.type == CallLog.Calls.OUTGOING_TYPE }?.let { setDigits(it.number) }
            } else {
                Telephony.placeCall(this, n)
                setDigits("")
                showDialpad(false)
            }
        }
        return vbox(header, grid).apply {
            addView(call, lp(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, dp(8), 0, dp(20)) })
            val r = dpf(28f)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(pal.card)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dpf(12f)
            isClickable = true
        }
    }

    private fun pressKey(v: View, c: Char) {
        val p = Prefs(this)
        if (p.dialpadHaptics) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        tone?.let { t ->
            val id = when (c) {
                in '0'..'9' -> ToneGenerator.TONE_DTMF_0 + (c - '0')
                '*' -> ToneGenerator.TONE_DTMF_S
                '#' -> ToneGenerator.TONE_DTMF_P
                else -> -1
            }
            if (id >= 0) t.startTone(id, 120)
        }
        setDigits(digits.text.toString() + c)
    }

    private fun setDigits(s: String) {
        digits.text = s
        onQuery(s)
    }

    private fun showDialpad(show: Boolean) {
        dialpad.visibility = if (show) View.VISIBLE else View.GONE
        dialFab.visibility = if (show) View.GONE else View.VISIBLE
        bottomNav.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            hideKeyboard()
            search.setText("")
            val d = Anim.duration(200)
            if (d > 0) {
                dialpad.translationY = dpf(400f)
                dialpad.animate().translationY(0f).setDuration(d).start()
            } else dialpad.translationY = 0f
        } else {
            setDigits("")
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
    }

    // ---------- ruolo e permessi ----------

    private fun ensureRoleAndPermissions() {
        val rm = getSystemService(RoleManager::class.java) ?: return
        if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
            // una sola richiesta per avvio: se l'utente rifiuta non riproponiamo il dialogo in loop
            if (roleAsked) return
            roleAsked = true
            @Suppress("DEPRECATION")
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQ_ROLE)
            return
        }
        val wanted = mutableListOf(
            Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.RECORD_AUDIO,
        )
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty() && !permsAsked) {
            permsAsked = true
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
        }
        if (missing.isEmpty()) {
            if (!maybeBatteryHint()) maybeConnectorHint()
        }
    }

    /** Una volta sola: batteria "senza limitazioni", con spiegazione prima della finestra di sistema. */
    private fun maybeBatteryHint(): Boolean {
        val prefs = Prefs(this)
        if (prefs.batteryAsked || App.batteryUnrestricted(this)) return false
        prefs.batteryAsked = true
        android.app.AlertDialog.Builder(this)
            .setTitle("Batteria senza limitazioni")
            .setMessage(
                "Alcuni telefoni (Samsung, Motorola, Xiaomi…) fermano le app in background per risparmiare batteria, " +
                    "e questo può interrompere registrazioni e filtro spam.\n\n" +
                    "Nella prossima finestra scegli \"Consenti\": il dialer non consuma di più, " +
                    "lavora solo durante le chiamate.\n\n" +
                    "Su Samsung controlla anche che l'app non sia tra le \"App in sospensione\" " +
                    "(Impostazioni > Batteria > Limiti utilizzo in background)."
            )
            .setPositiveButton("Continua") { _, _ -> App.requestBatteryUnrestricted(this) }
            .setNegativeButton("Più tardi", null)
            .show()
        return true
    }

    /** Una volta sola: in modalità stock senza connettore le registrazioni sarebbero mute. */
    private fun maybeConnectorHint() {
        val prefs = Prefs(this)
        if (prefs.connectorHintShown || !prefs.autoRecord) return
        if (Prefs.effectiveMode(this) != RecMode.STOCK || RecorderConnector.isEnabled(this)) return
        prefs.connectorHintShown = true
        android.app.AlertDialog.Builder(this)
            .setTitle("Registrazione delle chiamate")
            .setMessage(
                "Senza root Android silenzia il microfono durante le chiamate e le registrazioni risultano mute.\n\n" +
                    "Per registrare attiva il \"Connettore di registrazione\" (serve un minuto, lo trovi anche in " +
                    "Impostazioni > Registrazione chiamate)."
            )
            .setPositiveButton("Attiva") { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "recording"))
            }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        reload()
    }

    companion object {
        private const val TAG = "Dialer"
        private const val REQ_ROLE = 1
        private const val REQ_PERMS = 2
    }
}

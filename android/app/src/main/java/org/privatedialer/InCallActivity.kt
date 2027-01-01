package org.privatedialer

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Schermata di chiamata: sfondo scuro, avatar grande,
 * griglia di pulsanti tondi e pulsante rosso per chiudere.
 */
class InCallActivity : BaseActivity() {

    override val lockable = false

    private val bg = 0xFF0E0E10.toInt()
    private val fg = 0xFFE8EAED.toInt()
    private val fg2 = 0xFF9AA0A6.toInt()

    private lateinit var status: TextView
    private lateinit var name: TextView
    private lateinit var number: TextView
    private lateinit var timer: TextView
    private lateinit var avatar: ImageView
    private lateinit var recBadge: TextView
    private lateinit var quality: TextView
    private lateinit var spamBadge: TextView
    private lateinit var secondaryBar: TextView
    private lateinit var controls: GridLayout
    private lateinit var dtmfPad: LinearLayout
    private lateinit var dtmfDigits: TextView
    private lateinit var dtmfDelete: View
    private lateinit var incoming: LinearLayout
    private lateinit var endRow: LinearLayout
    private lateinit var endSides: List<View>
    private lateinit var header: LinearLayout
    private val landscape get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    /** Tastierino aperto: prende il posto dei pulsanti, così i tasti si vedono sempre tutti. */
    private var padOpen = false
    private var shownCall: Call? = null
    private lateinit var cardImg: ImageView
    private lateinit var cardScrim: View
    private lateinit var root: LinearLayout
    private var cardBitmap: android.graphics.Bitmap? = null
    private var swipe: SwipeAnswerView? = null
    private var ringingShown: Call? = null
    private val toggles = mutableMapOf<String, Pair<FrameLayout, ImageView>>()

    private var activeSince = 0L
    private var shownKey: String? = null
    private val ui = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { ui.post { refresh() } }
    /** Ogni secondo aggiorna solo il cronometro (niente query: consumi minimi). */
    private val ticker = object : Runnable {
        override fun run() { updateTimer(); ui.postDelayed(this, 1000) }
    }
    /** Cache dei dati che non cambiano durante la chiamata (rubrica, account). */
    private val contactCache = HashMap<String, Pair<String, String?>?>()
    private val accountCache = HashMap<android.telecom.PhoneAccountHandle, String?>()

    private val businessCache = HashMap<String, String?>()

    private fun businessFor(num: String): String? {
        if (!Prefs(this).businessIds) return null
        if (!businessCache.containsKey(num)) businessCache[num] = BusinessDb.name(this, num)
        return businessCache[num]
    }

    private fun contactFor(num: String): Pair<String, String?>? {
        if (!contactCache.containsKey(num)) contactCache[num] = Data.lookup(this, num)
        return contactCache[num]
    }
    private fun accountFor(h: android.telecom.PhoneAccountHandle?): String? {
        if (h == null) return null
        if (!accountCache.containsKey(h)) accountCache[h] = Telephony.accounts(this).firstOrNull { it.handle == h }?.label
        return accountCache[h]
    }

    private fun updateTimer() {
        val st = CallManager.primary()?.st() ?: return
        val t = if (activeSince > 0 && st != Call.STATE_DISCONNECTED) {
            val s = (SystemClock.elapsedRealtime() - activeSince) / 1000
            if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
        } else ""
        if (timer.text.toString() != t) timer.text = t
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        status = text("", 14f, fg2, gravity = Gravity.CENTER)
        name = text("", 32f, fg, gravity = Gravity.CENTER).apply { maxLines = 2 }
        number = text("", 16f, fg2, gravity = Gravity.CENTER)
        timer = text("", 16f, fg2, gravity = Gravity.CENTER)
        recBadge = text("", 13f, 0xFFF28B82.toInt(), medium = true, gravity = Gravity.CENTER)
        spamBadge = text("", 14f, 0xFFFFFFFF.toInt(), medium = true, gravity = Gravity.CENTER).apply {
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = roundRect(0xFFD93025.toInt(), dpf(14f))
            visibility = View.GONE
        }
        quality = text("", 12f, fg, medium = true, gravity = Gravity.CENTER).apply {
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = roundRect(0xFF2C2C30.toInt(), dpf(10f))
            visibility = View.GONE
        }
        avatar = ImageView(this)
        secondaryBar = text("", 14f, fg, gravity = Gravity.CENTER).apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = roundRect(0xFF3C4043.toInt(), dpf(20f))
            setOnClickListener { CallManager.swap() }
            visibility = View.GONE
        }

        header = vbox(spamBadge, status, name, number, timer, quality, recBadge).apply {
            (spamBadge.layoutParams as LinearLayout.LayoutParams).apply { width = WRAP; gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) }
            (quality.layoutParams as LinearLayout.LayoutParams).apply { width = WRAP; gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) }
            gravity = Gravity.CENTER_HORIZONTAL
        }
        controls = buildControls()
        dtmfPad = buildDtmf()
        incoming = buildIncoming()
        val endBtn = fab(R.drawable.ic_call_end, 0xFFD93025.toInt(), 0xFFFFFFFF.toInt(), 72, 32) {
            CallManager.primary()?.let(CallManager::hangup)
        }.apply { contentDescription = tr("Chiudi chiamata") }

        // con il tastierino aperto, accanto al pulsante rosso: chiudi tastierino e vivavoce
        endSides = listOf(
            roundToggle("pad2", R.drawable.ic_dialpad, tr("Tastiera")) { toggleDtmf() },
            roundToggle("speaker2", R.drawable.ic_volume_up, tr("Vivavoce")) { CallManager.setSpeaker(!CallManager.isSpeaker) },
        )
        endRow = hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(endSides[0], lp(0, WRAP, 1f))
            addView(FrameLayout(this@InCallActivity).apply {
                addView(endBtn, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
            }, lp(0, WRAP, 1f))
            addView(endSides[1], lp(0, WRAP, 1f))
        }

        val center = FrameLayout(this)
        val padParams = FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER)
        if (landscape) {
            // telefono in orizzontale: dati e pulsante rosso a sinistra, pulsanti o tastierino a destra
            center.addView(controls, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
            center.addView(incoming, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
            center.addView(dtmfPad, padParams)
            val left = vbox().apply {
                addView(header, lp(MATCH, 0, 1f))
                addView(secondaryBar, lp(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
                addView(endRow, lp(MATCH, WRAP).apply { setMargins(dp(24), 0, dp(24), dp(12)) })
            }
            root = hbox().apply {
                addView(left, lp(0, MATCH, 1f))
                addView(center, lp(0, MATCH, 1f).apply { rightMargin = dp(24) })
            }
        } else {
            center.addView(avatar, FrameLayout.LayoutParams(dp(128), dp(128), Gravity.CENTER))
            center.addView(dtmfPad, padParams)
            root = vbox().apply {
                addView(header)
                addView(secondaryBar, lp(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL })
                addView(center, lp(MATCH, 0, 1f))
                addView(controls, lp(MATCH, WRAP).apply { setMargins(dp(24), 0, dp(24), dp(16)) })
                addView(incoming, lp(MATCH, WRAP).apply { setMargins(dp(24), 0, dp(24), dp(32)) })
                addView(endRow, lp(MATCH, WRAP).apply { setMargins(dp(24), 0, dp(24), 0) })
            }
        }
        root.setBackgroundColor(bg)
        // schermata ricreata (rotazione): il tastierino resta aperto con le cifre già premute
        padOpen = savedInstanceState?.getBoolean(STATE_PAD) == true
        setPadDigits(savedInstanceState?.getString(STATE_PAD_DIGITS).orEmpty())
        layoutPad(padOpen)
        // Card del contatto: immagine a tutto schermo dietro i comandi, con velatura per leggere bene
        cardImg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        cardScrim = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xA6000000.toInt(), 0x33000000, 0xCC000000.toInt()),
            )
            visibility = View.GONE
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(bg)
            addView(cardImg, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(cardScrim, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        setContentView(frame)
        styleSystemBars(bg, true)
        handleAction(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PAD, padOpen)
        outState.putString(STATE_PAD_DIGITS, dtmfDigits.text.toString())
    }

    /** Indietro con il tastierino aperto chiude il tastierino, non la schermata di chiamata. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (padOpen) toggleDtmf() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAction(intent)
    }

    private fun handleAction(i: Intent?) {
        val call = CallManager.primary() ?: return
        when (i?.action) {
            ACTION_ANSWER -> CallManager.answer(call)
        }
    }

    override fun onStart() {
        super.onStart()
        CallManager.addListener(listener)
        refresh()
        ui.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        visible = true
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    /** Mostra la card del contatto; l'immagine resta in memoria solo finché la schermata è aperta. */
    private fun applyCard(card: CallCards.Card?) {
        cardImg.setImageDrawable(null)
        cardBitmap = null
        val bmp = card?.image?.let { CallCards.loadForScreen(this, it) }
        cardBitmap = bmp
        cardImg.setImageBitmap(bmp)
        cardImg.visibility = if (bmp != null) View.VISIBLE else View.GONE
        cardScrim.visibility = cardImg.visibility
        updateAvatar()
        val color = card?.color ?: bg
        (cardImg.parent as View).setBackgroundColor(color)
        root.setBackgroundColor(if (bmp != null || card?.color != null) 0 else bg)
        styleSystemBars(if (bmp != null) 0xFF000000.toInt() else color, true)
        name.typeface = CallCards.typeface(card?.font ?: 0)
    }

    override fun onDestroy() {
        if (::cardImg.isInitialized) cardImg.setImageDrawable(null)
        cardBitmap = null
        super.onDestroy()
    }

    override fun onStop() {
        CallManager.removeListener(listener)
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    // ---------- costruzione ----------

    private fun roundToggle(key: String, res: Int, label: String, onClick: () -> Unit): View {
        val ic = icon(res, fg, 28)
        val circle = FrameLayout(this).apply {
            contentDescription = label
            background = ripple(0x33FFFFFF, oval(0xFF3C4043.toInt()))
            isClickable = true
            setOnClickListener { onClick() }
            addView(ic, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }
        toggles[key] = circle to ic
        return vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(circle, LinearLayout.LayoutParams(dp(64), dp(64)))
            addView(text(label, 13f, fg2, gravity = Gravity.CENTER), lp(MATCH, WRAP).apply { topMargin = dp(6) })
            setPadding(0, dp(8), 0, dp(8))
        }
    }

    private fun buildControls() = GridLayout(this).apply {
        columnCount = 3
        val items = listOf(
            roundToggle("mute", R.drawable.ic_mic_off, tr("Disattiva audio")) { CallManager.setMuted(!CallManager.isMuted) },
            roundToggle("pad", R.drawable.ic_dialpad, tr("Tastiera")) { toggleDtmf() },
            roundToggle("speaker", R.drawable.ic_volume_up, tr("Vivavoce")) { CallManager.setSpeaker(!CallManager.isSpeaker) },
            roundToggle("add", R.drawable.ic_add_call, tr("Aggiungi")) {
                startActivity(Intent(this@InCallActivity, MainActivity::class.java).setAction(Intent.ACTION_DIAL))
            },
            roundToggle("hold", R.drawable.ic_pause, tr("Attesa")) { CallManager.primary()?.let(CallManager::toggleHold) },
            roundToggle("rec", R.drawable.ic_record, tr("Registra")) { toggleRecording() },
        )
        items.forEach {
            addView(it, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        }
    }

    /** Chiamata in arrivo a tutto schermo: cerchio da scorrere (su = rispondi, giù = rifiuta). */
    private fun buildIncoming(): LinearLayout {
        val answer = {
            android.util.Log.i("InCall", "risposta")
            CallManager.calls.firstOrNull { it.st() == Call.STATE_RINGING }?.let(CallManager::answer)
            Unit
        }
        val decline = {
            android.util.Log.i("InCall", "rifiuto")
            CallManager.calls.firstOrNull { it.st() == Call.STATE_RINGING }?.let(CallManager::hangup)
            Unit
        }
        val style = Prefs(this).answerStyle
        val gesture: View = if (style == 2) {
            fun labeled(v: View, label: String) = vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(v, LinearLayout.LayoutParams(dp(72), dp(72)))
                addView(text(label, 14f, fg2, gravity = Gravity.CENTER), lp(MATCH, WRAP).apply { topMargin = dp(8) })
            }
            hbox(
                labeled(fab(R.drawable.ic_call_end, 0xFFD93025.toInt(), 0xFFFFFFFF.toInt(), 72, 32) { decline() }
                    .apply { contentDescription = tr("Rifiuta") }, tr("Rifiuta")),
                labeled(fab(R.drawable.ic_call, 0xFF1E8E3E.toInt(), 0xFFFFFFFF.toInt(), 72, 32) { answer() }
                    .apply { contentDescription = tr("Rispondi") }, tr("Rispondi")),
            ).apply {
                for (i in 0 until childCount) getChildAt(i).layoutParams = lp(0, WRAP, 1f)
                setPadding(0, dp(24), 0, dp(24))
            }
        } else {
            SwipeAnswerView(this, onAnswer = answer, onDecline = decline, horizontal = style == 1).also { swipe = it }
        }
        val msg = hbox(
            icon(R.drawable.ic_message, fg, 20),
            text(tr("Rispondi con un messaggio"), 14f, fg).apply { setPadding(dp(8), 0, 0, 0) },
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = ripple(0x33FFFFFF, roundRect(0xFF3C4043.toInt(), dpf(20f)))
            contentDescription = tr("Messaggio")
            setOnClickListener { quickReply() }
        }
        return vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(msg, lp(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16) })
            addView(gesture, lp(MATCH, if (style == 2) WRAP else dp(if (style == 1 || landscape) 240 else 340)))
        }
    }

    private fun buildDtmf(): LinearLayout {
        dtmfDigits = text("", 28f, fg, gravity = Gravity.CENTER).apply {
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.START // si vedono sempre le ultime cifre
        }
        // solo le cifre sullo schermo: i toni già inviati al centralino non si possono ritirare
        dtmfDelete = icon(R.drawable.ic_backspace, fg2).apply {
            contentDescription = tr("Cancella")
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = ripple(0x33FFFFFF, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { setPadDigits(dtmfDigits.text.toString().dropLast(1)) }
            setOnLongClickListener { setPadDigits(""); true }
        }
        val digitsRow = hbox(View(this), dtmfDigits, dtmfDelete).apply {
            gravity = Gravity.CENTER_VERTICAL
            getChildAt(0).layoutParams = lp(dp(48), dp(48))
            dtmfDigits.layoutParams = lp(0, WRAP, 1f)
            dtmfDelete.layoutParams = lp(dp(48), dp(48))
        }
        fun key(c: Char) = text(c.toString(), 28f, fg, gravity = Gravity.CENTER).apply {
            background = ripple(0x33FFFFFF, roundRect(0xFF2C2C30.toInt(), dpf(28f)))
            setOnTouchListener { v, e ->
                val call = CallManager.calls.firstOrNull { it.st() == Call.STATE_ACTIVE }
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        call?.playDtmfTone(c)
                        setPadDigits(dtmfDigits.text.toString() + c)
                        v.isPressed = true
                        if (!Prefs(this@InCallActivity).longDtmf) ui.postDelayed({ call?.stopDtmfTone() }, 150)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (Prefs(this@InCallActivity).longDtmf) call?.stopDtmfTone()
                        v.isPressed = false
                    }
                }
                true
            }
        }
        // altezza elastica: quattro righe sempre intere, anche su schermi piccoli o con lo zoom dello schermo
        return object : LinearLayout(this) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(h), dp(400)), MeasureSpec.EXACTLY))
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(digitsRow, lp(MATCH, WRAP))
            "123456789*0#".chunked(3).forEach { row ->
                addView(hbox(*row.map { key(it) }.toTypedArray()).apply {
                    for (i in 0 until childCount) {
                        getChildAt(i).layoutParams = lp(0, MATCH, 1f).apply { setMargins(dp(5), dp(4), dp(5), dp(4)) }
                    }
                }, lp(MATCH, 0, 1f))
            }
            setPadding(dp(if (landscape) 8 else 28), 0, dp(if (landscape) 8 else 28), 0)
        }
    }

    // ---------- azioni ----------

    /** Cifre premute nel tastierino; il tasto per cancellare compare solo se ce n'è almeno una. */
    private fun setPadDigits(s: String) {
        dtmfDigits.text = s
        dtmfDelete.visibility = if (s.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    private fun toggleDtmf() {
        padOpen = !padOpen
        refresh()
    }

    /** Con il tastierino aperto spariscono i pulsanti e i dati in alto si riducono: tutto lo spazio va ai tasti. */
    private fun layoutPad(open: Boolean) {
        dtmfPad.visibility = if (open) View.VISIBLE else View.GONE
        endSides.forEach { it.visibility = if (open) View.VISIBLE else View.INVISIBLE }
        val compact = open && !landscape
        name.textSize = if (compact) 22f else 32f
        name.maxLines = if (compact) 1 else 2
        header.setPadding(dp(24), dp(if (compact || landscape) 12 else 48), dp(24), dp(if (compact) 0 else 8))
        endRow.setPadding(0, 0, 0, dp(if (open || landscape) 8 else 28))
        updateAvatar()
    }

    private fun updateAvatar() {
        avatar.visibility = if (dtmfPad.visibility == View.VISIBLE || cardBitmap != null) View.INVISIBLE else View.VISIBLE
    }

    private fun toggleRecording() {
        if (RecordingService.running) RecordingService.stop(this)
        else CallManager.calls.firstOrNull { it.st() == Call.STATE_ACTIVE }?.let { RecordingService.start(this, it) }
    }

    private fun quickReply() {
        val call = CallManager.primary() ?: return
        val responses = Prefs(this).quickResponses()
        AlertDialog.Builder(this)
            .setItems((responses + tr("Scrivi un messaggio…")).toTypedArray()) { _, i ->
                if (i < responses.size) {
                    CallManager.rejectWithMessage(call, responses[i])
                } else {
                    val input = android.widget.EditText(this)
                    AlertDialog.Builder(this).setTitle(tr("Messaggio")).setView(input)
                        .setPositiveButton(tr("Invia")) { _, _ -> CallManager.rejectWithMessage(call, input.text.toString()) }
                        .setNegativeButton(tr("Annulla"), null).show()
                }
            }.show()
    }

    // ---------- aggiornamento ----------

    private fun setToggle(key: String, on: Boolean, enabled: Boolean = true) {
        val (circle, ic) = toggles[key] ?: return
        circle.background = ripple(0x33FFFFFF, oval(if (on) fg else 0xFF3C4043.toInt()))
        ic.imageTintList = ColorStateList.valueOf(if (on) bg else fg)
        circle.isEnabled = enabled
        (circle.parent as View).alpha = if (enabled) 1f else 0.38f
    }

    private fun refresh() {
        val call = CallManager.primary()
        if (call == null) { finish(); return }
        val st = call.st()
        val num = call.number()
        val key = num.ifEmpty { "privato" }
        if (shownCall !== call) {
            // un'altra chiamata: cronometro e tastierino ripartono da capo
            if (shownCall != null) { activeSince = 0L; padOpen = false; setPadDigits("") }
            shownCall = call
        }
        val pad = padOpen && st != Call.STATE_RINGING
        layoutPad(pad)
        val contact = contactFor(num)
        val business = if (contact == null) businessFor(num) else null
        name.text = contact?.first ?: business ?: num.ifEmpty { tr("Numero privato") }
        number.text = when {
            contact != null -> num
            business != null -> tr("{0} · Attività", num)
            else -> ""
        }
        number.visibility = if (number.text.isNotEmpty()) View.VISIBLE else View.GONE
        if (shownKey != key) {
            avatar.setAvatar(contact?.first, key, contact?.second, 128)
            shownKey = key
            applyCard(if (contact != null) CallCards.forNumber(this, num) else null)
        }
        val account = accountFor(call.details.accountHandle)
        status.text = when (st) {
            Call.STATE_RINGING -> tr("Chiamata in arrivo") + (account?.let { tr(" tramite {0}", it) } ?: "")
            Call.STATE_DIALING, Call.STATE_CONNECTING -> tr("Chiamata in corso") + (account?.let { tr(" tramite {0}", it) } ?: "")
            Call.STATE_HOLDING -> tr("In attesa")
            Call.STATE_ACTIVE -> account ?: ""
            else -> stateLabel(st)
        }
        if (st == Call.STATE_ACTIVE && activeSince == 0L) {
            // dall'ora di inizio della chiamata: il cronometro non riparte da zero se la schermata viene ricreata (rotazione)
            val connected = call.details.connectTimeMillis
            val elapsed = System.currentTimeMillis() - connected
            activeSince = SystemClock.elapsedRealtime() - (if (connected > 0 && elapsed in 0..86_400_000L) elapsed else 0L)
        }
        updateTimer()

        val spam = if (st == Call.STATE_RINGING || st == Call.STATE_ACTIVE) SpamFlags.reasonFor(num) else null
        val quiet = spam == null && st == Call.STATE_RINGING && SpamFlags.silenced(num)
        spamBadge.text = spam?.let { tr("⚠ Sospetto spam · {0}", it) } ?: if (quiet) tr("🔕 Silenziata · non in rubrica") else ""
        spamBadge.visibility = if (spam != null || quiet) View.VISIBLE else View.GONE
        quality.text = if (st == Call.STATE_ACTIVE || st == Call.STATE_HOLDING) qualityLabel(call) else ""
        quality.visibility = if (quality.text.isEmpty()) View.GONE else View.VISIBLE

        val mode = Prefs.effectiveMode(this)
        recBadge.text = when {
            RecordingService.running && mode == RecMode.ROOT -> tr("● REC · audio chiamata")
            RecordingService.running -> tr("● REC · microfono")
            else -> ""
        }
        val second = CallManager.secondary()
        secondaryBar.visibility = if (second != null) View.VISIBLE else View.GONE
        if (second != null) {
            val who = contactFor(second.number())?.first ?: second.number().ifEmpty { tr("Numero privato") }
            secondaryBar.text = tr("{0}: {1} · tocca per scambiare", stateLabel(second.st()), who)
        }

        val ringing = st == Call.STATE_RINGING
        if (ringing && ringingShown !== call) { ringingShown = call; swipe?.reset() }
        if (!ringing) ringingShown = null
        incoming.visibility = if (ringing) View.VISIBLE else View.GONE
        controls.visibility = if (ringing || pad) View.GONE else View.VISIBLE
        endRow.visibility = if (ringing) View.GONE else View.VISIBLE
        if (pad && !landscape) {
            number.visibility = View.GONE
            quality.visibility = View.GONE
            status.visibility = View.GONE
        } else status.visibility = View.VISIBLE
        recBadge.visibility = if (recBadge.text.isEmpty()) View.GONE else View.VISIBLE
        val inCall = st == Call.STATE_ACTIVE || st == Call.STATE_HOLDING
        setToggle("mute", CallManager.isMuted, inCall)
        setToggle("pad", pad, st == Call.STATE_ACTIVE)
        setToggle("pad2", pad)
        setToggle("speaker", CallManager.isSpeaker)
        setToggle("speaker2", CallManager.isSpeaker)
        setToggle("add", false, inCall)
        setToggle("hold", st == Call.STATE_HOLDING, inCall && call.details.can(Call.Details.CAPABILITY_HOLD))
        setToggle("rec", RecordingService.running, st == Call.STATE_ACTIVE)
    }

    /** "HD · VoLTE", "HD · Wi-Fi", "4G"…: solo API pubbliche, nessun permesso in più. */
    private fun qualityLabel(call: Call): String {
        val d = call.details
        val parts = mutableListOf<String>()
        if (d.hasProperty(Call.Details.PROPERTY_HIGH_DEF_AUDIO)) parts += "HD"
        when {
            d.hasProperty(Call.Details.PROPERTY_WIFI) -> parts += "Wi-Fi"
            d.hasProperty(Call.Details.PROPERTY_SELF_MANAGED) || isVoip(d) -> parts += "VoIP"
            else -> networkLabel()?.let { parts += it }
        }
        return parts.joinToString(" · ")
    }

    private val voipCache = HashMap<android.telecom.PhoneAccountHandle, Boolean>()

    private fun isVoip(d: Call.Details): Boolean {
        val h = d.accountHandle ?: return false
        return voipCache.getOrPut(h) { Telephony.accounts(this).firstOrNull { it.handle == h }?.isSim == false }
    }

    @android.annotation.SuppressLint("MissingPermission") // protetta da runCatching: senza permesso nessuna etichetta
    private fun networkLabel(): String? = runCatching {
        val tm = getSystemService(android.telephony.TelephonyManager::class.java) ?: return null
        when (tm.voiceNetworkType) {
            android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> "VoLTE"
            android.telephony.TelephonyManager.NETWORK_TYPE_NR -> "VoNR (5G)"
            android.telephony.TelephonyManager.NETWORK_TYPE_IWLAN -> "Wi-Fi"
            android.telephony.TelephonyManager.NETWORK_TYPE_UMTS,
            android.telephony.TelephonyManager.NETWORK_TYPE_HSPA,
            android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP,
            android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA,
            android.telephony.TelephonyManager.NETWORK_TYPE_HSUPA -> "3G"
            android.telephony.TelephonyManager.NETWORK_TYPE_GSM,
            android.telephony.TelephonyManager.NETWORK_TYPE_EDGE,
            android.telephony.TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
            else -> null
        }
    }.getOrNull()

    companion object {
        /** true mentre la schermata di chiamata è in primo piano. */
        @Volatile var visible = false
            private set
        const val ACTION_ANSWER = "org.privatedialer.ANSWER"
        private const val STATE_PAD = "pad"
        private const val STATE_PAD_DIGITS = "pad_digits"
    }
}

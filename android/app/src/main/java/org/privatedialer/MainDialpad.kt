package org.privatedialer

import android.Manifest
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.util.TypedValue
import android.view.ActionMode
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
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
import android.widget.Toast

// Schermata principale: tastierino.

internal fun MainActivity.buildDialpad(): LinearLayout {
    // telefono in orizzontale: in altezza non ci stanno numero, tasti e pulsante verde uno sotto l'altro
    val screen = resources.configuration
    val wide = screen.screenWidthDp > screen.screenHeightDp && screen.screenHeightDp < 520
    val keyHeight = if (wide) ((screen.screenHeightDp - 80) / 4).coerceIn(40, 68) else 68
    // campo modificabile senza tastiera: cursore lampeggiante come in "Cerca contatti",
    // le cifre si inseriscono e si cancellano dove si trova il cursore
    digits = EditText(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
        setTextColor(pal.text)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER
        background = null
        setPadding(0, 0, 0, 0)
        isSingleLine = true
        showSoftInputOnFocus = false
        isCursorVisible = true
        contentDescription = tr("Numero")
        // solo caratteri componibili, anche da una tastiera fisica
        filters = arrayOf(InputFilter { src, start, end, _, _, _ ->
            val kept = src.subSequence(start, end).filter { it in '0'..'9' || it in "+*#" }
            if (kept.length == end - start) null else kept
        })
        // niente menu di sistema (incollerebbe testo non pulito): il nostro menu è sulla pressione lunga
        val noMenu = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false
            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false
            override fun onDestroyActionMode(mode: ActionMode?) {}
        }
        customSelectionActionModeCallback = noMenu
        customInsertionActionModeCallback = noMenu
        // come AOSP: pressione lunga sul numero per incollare (o copiare quello composto)
        setOnLongClickListener { numberMenu() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = onQuery(s?.toString() ?: "")
        })
    }
    val back = icon(R.drawable.ic_backspace, pal.textSecondary).apply {
        contentDescription = tr("Cancella")
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
        setOnClickListener { deleteAtCursor() }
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
                    "1" -> setOnLongClickListener { Telephony.callVoicemail(this@buildDialpad); true }
                    // chiamata rapida: solo a numero vuoto, altrimenti la pressione lunga non fa nulla di diverso
                    in SpeedDial.KEYS.map { it.toString() } -> setOnLongClickListener { v ->
                        if (digits.text.isEmpty()) SpeedDial.onLongPress(this@buildDialpad, d.toInt()) else pressKey(v, d[0])
                        true
                    }
                }
            }
            addView(key, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0; height = dp(keyHeight)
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
    }.apply { contentDescription = tr("Chiama") }
    val panel = if (wide) hbox().apply {
        // numero e pulsante verde a sinistra, tasti a destra
        val left = vbox(header).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(call, lp(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(16) })
        }
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, dp(8))
        addView(left, lp(0, WRAP, 1f))
        addView(grid, lp(0, WRAP, 1f))
    } else vbox(header, grid).apply {
        addView(call, lp(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, dp(8), 0, dp(20)) })
    }
    return panel.apply {
        val r = dpf(28f)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(pal.card)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        elevation = dpf(12f)
        isClickable = true
    }
}

internal fun MainActivity.pressKey(v: View, c: Char) {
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
    insertAtCursor(c.toString())
}

/** Posizione del cursore (inizio, fine); senza cursore si scrive in fondo. */
private fun MainActivity.cursor(): Pair<Int, Int> {
    val len = digits.text.length
    val a = digits.selectionStart.let { if (it < 0) len else it.coerceAtMost(len) }
    val b = digits.selectionEnd.let { if (it < 0) len else it.coerceAtMost(len) }
    return minOf(a, b) to maxOf(a, b)
}

private fun MainActivity.insertAtCursor(s: String) {
    val (lo, hi) = cursor()
    digits.text.replace(lo, hi, s)
}

private fun MainActivity.deleteAtCursor() {
    val (lo, hi) = cursor()
    when {
        lo < hi -> digits.text.delete(lo, hi)
        lo > 0 -> digits.text.delete(lo - 1, lo)
    }
}

/** Menu della pressione lunga sul numero: Incolla e, se c'è un numero, Copia numero. */
private fun MainActivity.numberMenu(): Boolean {
    val cm = getSystemService(ClipboardManager::class.java) ?: return false
    val items = mutableListOf<MenuEntry>()
    // solo l'etichetta: gli appunti si leggono quando si tocca Incolla, non prima
    if (cm.hasPrimaryClip()) items += MenuEntry(R.drawable.ic_paste, tr("Incolla")) { pasteNumber(cm) }
    val current = digits.text.toString()
    if (current.isNotEmpty()) items += MenuEntry(R.drawable.ic_copy, tr("Copia numero")) {
        cm.setPrimaryClip(ClipData.newPlainText("numero", current))
        Toast.makeText(this, tr("Numero copiato"), Toast.LENGTH_SHORT).show()
    }
    if (items.isEmpty()) return false
    iconMenu(null, items)
    return true
}

private fun MainActivity.pasteNumber(cm: ClipboardManager) {
    val raw = runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() }
        .getOrNull().orEmpty()
    val n = runCatching { NativeCore.fromPasted(raw) }.getOrDefault("")
    if (n.isEmpty()) {
        Toast.makeText(this, tr("Negli appunti non c'è un numero"), Toast.LENGTH_SHORT).show()
        return
    }
    // il numero incollato sostituisce quello composto, come quando si richiama l'ultimo numero
    setDigits(n)
}

/** Sostituisce tutto il numero e mette il cursore in fondo (la ricerca parte dal TextWatcher). */
internal fun MainActivity.setDigits(s: String) {
    digits.setText(s)
    digits.setSelection(digits.text.length)
}

private const val STATE_DIGITS = "tastierino.numero"
private const val STATE_SEL_START = "tastierino.cursore.inizio"
private const val STATE_SEL_END = "tastierino.cursore.fine"

/** Prima che la schermata venga ricreata (rotazione, tema): numero composto e cursore, se il tastierino è aperto. */
internal fun MainActivity.saveDialpad(out: Bundle) {
    if (!dialpadReady || dialpad.visibility != View.VISIBLE) return
    val (lo, hi) = cursor()
    out.putString(STATE_DIGITS, digits.text.toString())
    out.putInt(STATE_SEL_START, lo)
    out.putInt(STATE_SEL_END, hi)
}

internal fun MainActivity.restoreDialpad(saved: Bundle) {
    val number = saved.getString(STATE_DIGITS) ?: return
    showDialpad(true, animate = false)
    setDigits(number)
    val len = digits.text.length
    digits.setSelection(saved.getInt(STATE_SEL_START, len).coerceIn(0, len), saved.getInt(STATE_SEL_END, len).coerceIn(0, len))
}

internal fun MainActivity.showDialpad(show: Boolean, animate: Boolean = true) {
    if (show) ensureDialpad()
    if (dialpadReady) dialpad.visibility = if (show) View.VISIBLE else View.GONE
    dialFab.visibility = if (show) View.GONE else View.VISIBLE
    bottomNav.visibility = if (show) View.GONE else View.VISIBLE
    if (show) {
        hideKeyboard()
        search.setText("")
        digits.requestFocus()
        val d = if (animate) Anim.duration(200) else 0L
        if (d > 0) {
            dialpad.translationY = dpf(400f)
            dialpad.animate().translationY(0f).setDuration(d).start()
        } else dialpad.translationY = 0f
    } else if (dialpadReady) {
        setDigits("")
        digits.clearFocus()
    }
}

internal fun MainActivity.hideKeyboard() {
    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
}

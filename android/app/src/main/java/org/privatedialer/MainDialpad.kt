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
import android.widget.Toast

// Schermata principale: tastierino.

internal fun MainActivity.buildDialpad(): LinearLayout {
    digits = text("", 32f, pal.text, gravity = Gravity.CENTER).apply {
        maxLines = 1
        // come AOSP: pressione lunga sul numero per incollare (o copiare quello composto)
        setOnLongClickListener { numberMenu() }
    }
    val back = icon(R.drawable.ic_backspace, pal.textSecondary).apply {
        contentDescription = tr("Cancella")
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
                    "1" -> setOnLongClickListener { Telephony.callVoicemail(this@buildDialpad); true }
                    // chiamata rapida: solo a numero vuoto, altrimenti la pressione lunga non fa nulla di diverso
                    in SpeedDial.KEYS.map { it.toString() } -> setOnLongClickListener { v ->
                        if (digits.text.isEmpty()) SpeedDial.onLongPress(this@buildDialpad, d.toInt()) else pressKey(v, d[0])
                        true
                    }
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
    setDigits(digits.text.toString() + c)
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

internal fun MainActivity.setDigits(s: String) {
    digits.text = s
    onQuery(s)
}

internal fun MainActivity.showDialpad(show: Boolean) {
    if (show) ensureDialpad()
    if (dialpadReady) dialpad.visibility = if (show) View.VISIBLE else View.GONE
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
    } else if (dialpadReady) {
        setDigits("")
    }
}

internal fun MainActivity.hideKeyboard() {
    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
}

package org.privatedialer

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Piccoli helper per costruire la UI da codice, senza AndroidX. */
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.vbox(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    children.forEach { addView(it) }
}

fun Context.hbox(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    children.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
}

fun Context.label(text: String = "", size: Float = 16f, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    gravity = Gravity.CENTER
    if (bold) setTypeface(typeface, Typeface.BOLD)
    setPadding(dp(8), dp(6), dp(8), dp(6))
}

fun Context.button(text: String, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    setOnClickListener { onClick() }
}

fun LinearLayout.weighted(v: View, weight: Float = 1f): View {
    addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight))
    return v
}

package org.privatedialer

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.View
import android.view.WindowInsetsController

/** Colori ispirati al dialer AOSP, chiaro e scuro. */
class Palette(val dark: Boolean) {
    val bg = if (dark) 0xFF202124.toInt() else Color.WHITE
    val surface = if (dark) 0xFF2D2E31.toInt() else 0xFFF1F3F4.toInt()
    val text = if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
    val textSecondary = if (dark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
    val primary = if (dark) 0xFF8AB4F8.toInt() else 0xFF1A73E8.toInt()
    val onPrimary = if (dark) 0xFF202124.toInt() else Color.WHITE
    val divider = if (dark) 0xFF3C4043.toInt() else 0xFFE0E0E0.toInt()
    val green = 0xFF1E8E3E.toInt()
    val red = 0xFFD93025.toInt()
    val missed = if (dark) 0xFFF28B82.toInt() else 0xFFD93025.toInt()
    val ripple = if (dark) 0x33FFFFFF else 0x1F000000
}

fun Context.isDarkTheme(): Boolean = when (Prefs(this).theme) {
    1 -> false
    2 -> true
    else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

/** Base comune: tema chiaro/scuro scelto dall'utente e barre di sistema intonate. */
open class BaseActivity : Activity() {
    lateinit var pal: Palette

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = isDarkTheme()
        setTheme(
            if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar
        )
        pal = Palette(dark)
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(pal.bg))
        @Suppress("DEPRECATION")
        window.statusBarColor = pal.bg
        @Suppress("DEPRECATION")
        window.navigationBarColor = pal.bg
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        } else if (!dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }
}

fun roundRect(color: Int, radius: Float) = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radius
    setColor(color)
}

fun oval(color: Int) = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
}

/** Sfondo con effetto ripple; `content` null = solo ripple su sfondo trasparente. */
fun ripple(rippleColor: Int, content: Drawable?, mask: Drawable? = null): Drawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask ?: content ?: ColorDrawable(Color.WHITE))

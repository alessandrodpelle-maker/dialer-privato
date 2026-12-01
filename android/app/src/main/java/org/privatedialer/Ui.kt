package org.privatedialer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Helper per costruire la UI da codice, senza AndroidX. */
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float) = v * resources.displayMetrics.density

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

fun Context.vbox(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    children.forEach { addView(it) }
}

fun Context.hbox(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    children.forEach { addView(it) }
}

fun Context.text(
    s: CharSequence = "",
    size: Float = 16f,
    color: Int,
    medium: Boolean = false,
    gravity: Int = Gravity.START,
) = TextView(this).apply {
    text = s
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    setTextColor(color)
    this.gravity = gravity
    typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
}

fun Context.icon(res: Int, tint: Int, sizeDp: Int = 24) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

/** Pulsante tondo con icona, stile FAB. */
fun Context.fab(res: Int, bg: Int, fg: Int, sizeDp: Int = 56, iconDp: Int = 24, onClick: () -> Unit) =
    FrameLayout(this).apply {
        background = ripple(0x33FFFFFF, oval(bg))
        elevation = dpf(6f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(icon(res, fg, iconDp), FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER))
        layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

fun View.clipCircle() {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
    }
    clipToOutline = true
}

/** Avatar: foto della rubrica se c'è, altrimenti iniziale colorata. */
fun ImageView.setAvatar(name: String?, key: String, photo: String?) {
    clipCircle()
    scaleType = ImageView.ScaleType.CENTER_CROP
    imageTintList = null
    if (photo != null) {
        runCatching { setImageURI(Uri.parse(photo)) }.onFailure { setImageDrawable(LetterTile(name, key)) }
        if (drawable == null) setImageDrawable(LetterTile(name, key))
    } else {
        setImageDrawable(LetterTile(name, key))
    }
}

/** Riga di elenco stile AOSP: avatar, titolo, sottotitolo con icona, azione a destra. */
class ListRow(ctx: Context, pal: Palette) : LinearLayout(ctx) {
    val avatar = ImageView(ctx)
    val title = ctx.text(size = 16f, color = pal.text)
    val subIcon = ctx.icon(R.drawable.ic_call_received, pal.textSecondary, 16)
    val subtitle = ctx.text(size = 14f, color = pal.textSecondary)
    val action = ctx.icon(R.drawable.ic_call, pal.textSecondary, 24)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.dp(72)
        setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        background = ripple(pal.ripple, null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
        addView(avatar, LayoutParams(ctx.dp(40), ctx.dp(40)))
        title.maxLines = 1
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        subtitle.maxLines = 1
        subtitle.ellipsize = android.text.TextUtils.TruncateAt.END
        val subRow = ctx.hbox(subIcon, subtitle).apply {
            (subIcon.layoutParams as LayoutParams).rightMargin = ctx.dp(6)
        }
        addView(ctx.vbox(title, subRow).apply { setPadding(ctx.dp(16), 0, ctx.dp(8), 0) }, lp(0, WRAP, 1f))
        action.setPadding(ctx.dp(12), ctx.dp(12), ctx.dp(12), ctx.dp(12))
        action.background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
        addView(action, LayoutParams(ctx.dp(48), ctx.dp(48)))
    }
}

/** Adattatore generico che riusa le righe. */
class RowAdapter<T>(
    private val ctx: Context,
    private val pal: Palette,
    var items: List<T>,
    private val bind: (ListRow, T) -> Unit,
) : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val row = (convertView as? ListRow) ?: ListRow(ctx, pal)
        bind(row, items[position])
        return row
    }

    fun update(newItems: List<T>) {
        items = newItems
        notifyDataSetChanged()
    }
}

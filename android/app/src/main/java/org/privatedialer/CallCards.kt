package org.privatedialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.net.Uri
import android.provider.ContactsContract
import java.io.File

/**
 * Card di chiamata per contatto: un'immagine (salvata compressa nella memoria
 * privata dell'app), un colore di sfondo e un carattere per il nome.
 * Chiave: LOOKUP_KEY del contatto, stabile anche se il contatto cambia numero.
 * Nessuna immagine resta in memoria fuori dalla schermata di chiamata.
 */
object CallCards {
    data class Card(val key: String, val color: Int?, val font: Int, val image: File?)

    /** Lato lungo massimo dell'immagine salvata: basta per lo schermo, pesa poco. */
    private const val MAX_SIDE = 1440
    const val QUALITY = 80

    val COLORS get() = listOf(
        tr("Nessuno") to null,
        tr("Blu notte") to 0xFF1B2A4A.toInt(), tr("Petrolio") to 0xFF0F3D3E.toInt(), tr("Verde bosco") to 0xFF1F3B2A.toInt(),
        tr("Bordeaux") to 0xFF4A1726.toInt(), tr("Viola") to 0xFF33204D.toInt(), tr("Arancio bruciato") to 0xFF5A2E12.toInt(),
        tr("Grafite") to 0xFF2B2B2F.toInt(), tr("Rosa antico") to 0xFF5B2A3C.toInt(),
    )
    val FONTS get() = listOf(tr("Predefinito"), tr("Grassetto"), "Serif", tr("Serif corsivo"), tr("Monospazio"), tr("Condensato"))

    fun typeface(font: Int): Typeface = when (font) {
        1 -> Typeface.DEFAULT_BOLD
        2 -> Typeface.SERIF
        3 -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        4 -> Typeface.MONOSPACE
        5 -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        else -> Typeface.DEFAULT
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("cards", Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.filesDir, "cards").apply { mkdirs() }
    /** Nome del file derivato dalla chiave, senza dati personali leggibili. */
    private fun file(ctx: Context, key: String) =
        File(dir(ctx), Integer.toHexString(key.hashCode()) + "_" + key.length + ".jpg")

    /** LOOKUP_KEY del contatto con questo numero, o null se non è in rubrica. */
    fun keyFor(ctx: Context, number: String): String? {
        if (number.isBlank() || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.LOOKUP_KEY), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    /** Uri del contatto, per aprirlo nell'app Contatti (suoneria, modifica). */
    fun contactUri(ctx: Context, number: String): Uri? {
        if (number.isBlank() || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            ctx.contentResolver.query(
                uri, arrayOf(ContactsContract.PhoneLookup._ID, ContactsContract.PhoneLookup.LOOKUP_KEY), null, null, null,
            )?.use { c -> if (c.moveToFirst()) ContactsContract.Contacts.getLookupUri(c.getLong(0), c.getString(1)) else null }
        }.getOrNull()
    }

    fun get(ctx: Context, key: String): Card? {
        val p = prefs(ctx)
        val color = if (p.contains("c_$key")) p.getInt("c_$key", 0) else null
        val font = p.getInt("f_$key", 0)
        val f = file(ctx, key).takeIf { it.exists() }
        return if (color == null && font == 0 && f == null) null else Card(key, color, font, f)
    }

    fun forNumber(ctx: Context, number: String): Card? = keyFor(ctx, number)?.let { get(ctx, it) }

    fun setColor(ctx: Context, key: String, color: Int?) {
        prefs(ctx).edit().apply { if (color == null) remove("c_$key") else putInt("c_$key", color) }.apply()
    }

    fun setFont(ctx: Context, key: String, font: Int) {
        prefs(ctx).edit().apply { if (font == 0) remove("f_$key") else putInt("f_$key", font) }.apply()
    }

    fun remove(ctx: Context, key: String) {
        file(ctx, key).delete()
        prefs(ctx).edit().remove("c_$key").remove("f_$key").apply()
    }

    /**
     * Copia l'immagine scelta riducendola (lato lungo ≤ 1440 px) e comprimendola
     * in JPEG. Restituisce la dimensione salvata in byte.
     */
    fun importImage(ctx: Context, key: String, src: Uri): Long {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, src)) { d, info, _ ->
            val w = info.size.width; val h = info.size.height
            val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(1, maxOf(w, h)))
            d.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = file(ctx, key)
        val tmp = File(out.path + ".tmp")
        try {
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        } finally {
            bmp.recycle()
        }
        if (!tmp.renameTo(out)) { tmp.delete(); error(tr("salvataggio non riuscito")) }
        return out.length()
    }

    /**
     * Immagine ridotta alle dimensioni dello schermo, in memoria grafica quando
     * possibile: non pesa sull'heap dell'app. Va rilasciata chiudendo la schermata.
     */
    fun loadForScreen(ctx: Context, f: File): Bitmap? = runCatching {
        val dm = ctx.resources.displayMetrics
        val target = maxOf(dm.widthPixels, dm.heightPixels)
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, info, _ ->
            val w = info.size.width; val h = info.size.height
            val scale = minOf(1f, target.toFloat() / maxOf(1, maxOf(w, h)))
            d.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
            d.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
        }
    }.getOrNull()

    /** Spazio occupato da tutte le card. */
    fun totalBytes(ctx: Context): Long = dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
}

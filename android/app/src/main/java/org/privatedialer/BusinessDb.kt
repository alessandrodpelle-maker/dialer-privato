package org.privatedialer

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.util.LruCache

/**
 * Nomi delle attività commerciali da OpenStreetMap (© contributori OpenStreetMap, ODbL),
 * inclusi nell'APK. La ricerca avviene in Rust leggendo solo un blocco del file:
 * niente Internet, niente permessi, pochi KB di RAM.
 */
object BusinessDb {
    private var afd: AssetFileDescriptor? = null
    private var missing = false
    private val cache = LruCache<String, String>(200)
    private const val NONE = "\u0000"

    @Synchronized
    fun name(ctx: Context, number: String): String? {
        if (number.isBlank() || missing) return null
        cache.get(number)?.let { return if (it == NONE) null else it }
        val fd = afd ?: runCatching { ctx.applicationContext.assets.openFd("aziende.bin") }
            .onFailure { missing = true }.getOrNull()?.also { afd = it } ?: return null
        val found = runCatching {
            NativeCore.businessName(fd.parcelFileDescriptor.fd, fd.startOffset, fd.length, number, Prefs(ctx).countryCode)
        }.getOrNull()
        cache.put(number, found ?: NONE)
        return found
    }

    /** true se il database è presente in questa versione dell'app. */
    fun available(ctx: Context) = runCatching { ctx.assets.openFd("aziende.bin").use { it.length > 0 } }.getOrDefault(false)

    fun clearCache() = cache.evictAll()
}

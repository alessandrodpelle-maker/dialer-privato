package org.privatedialer

import android.content.Context
import android.content.pm.PackageManager

enum class RecMode { AUTO, STOCK, ROOT }

/** Impostazioni locali (nessuna sincronizzazione, nessun backup). */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var autoRecord: Boolean
        get() = p.getBoolean("auto_record", true)
        set(v) = p.edit().putBoolean("auto_record", v).apply()

    /** Solo modalità stock: attiva il vivavoce per catturare anche l'altra persona. */
    var autoSpeaker: Boolean
        get() = p.getBoolean("auto_speaker", false)
        set(v) = p.edit().putBoolean("auto_speaker", v).apply()

    var mode: RecMode
        get() = runCatching { RecMode.valueOf(p.getString("mode", "AUTO")!!) }.getOrDefault(RecMode.AUTO)
        set(v) = p.edit().putString("mode", v.name).apply()

    /** Preset AAudio in modalità stock: 0 riconoscimento vocale, 1 comunicazione, 2 non elaborato, 3 generico. */
    var preset: Int
        get() = p.getInt("preset", 0)
        set(v) = p.edit().putInt("preset", v).apply()

    var countryCode: String
        get() = p.getString("cc", "39")!!
        set(v) = p.edit().putString("cc", v).apply()

    companion object {
        /** true se l'app è installata come privilegiata (modulo Magisk / ROM custom). */
        fun canCaptureCallAudio(ctx: Context): Boolean =
            ctx.checkSelfPermission("android.permission.CAPTURE_AUDIO_OUTPUT") ==
                PackageManager.PERMISSION_GRANTED

        fun effectiveMode(ctx: Context): RecMode = when (Prefs(ctx).mode) {
            RecMode.STOCK -> RecMode.STOCK
            RecMode.ROOT, RecMode.AUTO -> if (canCaptureCallAudio(ctx)) RecMode.ROOT else RecMode.STOCK
        }
    }
}

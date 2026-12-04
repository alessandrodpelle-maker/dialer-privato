package org.privatedialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import java.util.Calendar

/**
 * Non disturbare programmato: nella fascia scelta le chiamate arrivano senza suoneria
 * (restano nei Recenti come perse). Passano i preferiti o i contatti, se scelto, e chi richiama
 * entro 15 minuti. Tutto deciso sul telefono, senza toccare il "Non disturbare" di sistema.
 */
object Quiet {
    private const val REPEAT_MS = 15 * 60 * 1000L

    /** Lunedì = bit 0 … domenica = bit 6. */
    fun dayBit(cal: Calendar): Int = 1 shl ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7)

    /** La fascia è attiva in questo momento? Una fascia notturna (22-7) conta per il giorno in cui inizia. */
    fun activeAt(prefs: Prefs, cal: Calendar): Boolean {
        if (!prefs.dndOn) return false
        val from = prefs.dndFrom
        val to = prefs.dndTo
        if (from == to) return false
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val startDay = cal.clone() as Calendar
        val inside = if (from < to) now in from until to else {
            if (now < to) startDay.add(Calendar.DAY_OF_YEAR, -1)
            now >= from || now < to
        }
        return inside && (prefs.dndDays and dayBit(startDay)) != 0
    }

    fun active(ctx: Context) = activeAt(Prefs(ctx), Calendar.getInstance())

    /** true se la chiamata va silenziata. In caso di dubbio o errore la chiamata squilla. */
    fun shouldSilence(ctx: Context, number: String, inContacts: Boolean): Boolean = runCatching {
        val prefs = Prefs(ctx)
        if (!activeAt(prefs, Calendar.getInstance())) return false
        if (number.isNotEmpty()) {
            if (prefs.dndAllow == 2 && inContacts) return false
            if (prefs.dndAllow == 1 && inContacts && starred(ctx, number)) return false
            if (prefs.dndRepeat && calledRecently(ctx, number)) return false
        }
        true
    }.getOrDefault(false)

    private fun starred(ctx: Context, number: String): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.STARRED), null, null, null)
            ?.use { c -> generateSequence { if (c.moveToNext()) c.getInt(0) else null }.any { it == 1 } } ?: false
    }

    private fun calledRecently(ctx: Context, number: String): Boolean {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return false
        val since = System.currentTimeMillis() - REPEAT_MS
        return ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER),
            "${CallLog.Calls.DATE} > ? AND ${CallLog.Calls.TYPE} IN (?, ?, ?)",
            arrayOf(since.toString(), CallLog.Calls.INCOMING_TYPE.toString(), CallLog.Calls.MISSED_TYPE.toString(), CallLog.Calls.REJECTED_TYPE.toString()),
            null,
        )?.use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.any { NativeCore.sameNumber(it ?: "", number) } } ?: false
    }
}

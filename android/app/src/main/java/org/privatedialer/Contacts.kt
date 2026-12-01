package org.privatedialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract

data class Contact(val name: String, val number: String)

data class RecentCall(val number: String, val name: String?, val type: Int, val date: Long, val duration: Long)

/** Accesso locale a rubrica e registro chiamate di sistema. */
object Contacts {
    private fun can(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    fun all(ctx: Context): List<Contact> {
        if (!can(ctx, Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = ArrayList<Contact>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                out += Contact(c.getString(0) ?: "", c.getString(1) ?: "")
            }
        }
        return out
    }

    fun nameFor(ctx: Context, number: String): String? {
        if (number.isBlank() || !can(ctx, Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    fun recents(ctx: Context, limit: Int = 100): List<RecentCall> {
        if (!can(ctx, Manifest.permission.READ_CALL_LOG)) return emptyList()
        val out = ArrayList<RecentCall>()
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                CallLog.Calls.DATE, CallLog.Calls.DURATION,
            ),
            null, null, "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                out += RecentCall(c.getString(0) ?: "", c.getString(1), c.getInt(2), c.getLong(3), c.getLong(4))
            }
        }
        return out
    }

    /** Ricerca smart-dial: il punteggio T9 è calcolato in Rust. */
    fun search(contacts: List<Contact>, query: String, limit: Int = 30): List<Contact> =
        contacts.asSequence()
            .map { it to NativeCore.t9Score(query, it.name, it.number) }
            .filter { it.second >= 0 }
            .sortedWith(compareByDescending<Pair<Contact, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
            .distinctBy { NativeCore.normalize(it.number) }
            .take(limit)
            .toList()
}

package org.privatedialer

import android.Manifest
import android.app.role.RoleManager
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

// Schermata principale: scheda Recenti (filtri, righe, selezione multipla).

internal fun MainActivity.styleChips() {
    filterChips.forEachIndexed { i, chip ->
        val on = i == recentFilter
        chip.background = roundRect(if (on) pal.primary else pal.card, dpf(16f))
        chip.setTextColor(if (on) pal.onPrimary else pal.text)
    }
}

/** Filtro dei Recenti: le perse e le rifiutate stanno con quelle in entrata. */
internal fun MainActivity.applyRecentFilter() {
    showDuration = Prefs(this).showCallDuration
    val shown = when (recentFilter) {
        1 -> allRecents.filter { it.type != CallLog.Calls.OUTGOING_TYPE }
        2 -> allRecents.filter { it.type == CallLog.Calls.OUTGOING_TYPE }
        else -> allRecents
    }
    recentsAdapter.update(shown)
    emptyRecents.text = when (recentFilter) {
        1 -> tr("Nessuna chiamata in entrata")
        2 -> tr("Nessuna chiamata in uscita")
        else -> tr("Nessuna chiamata recente")
    }
    emptyRecents.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
    styleChips()
}

internal fun MainActivity.durationLabel(sec: Long): String = when {
    sec <= 0 -> ""
    sec < 60 -> "$sec s"
    sec < 3600 -> if (sec % 60 == 0L) tr("{0} min", sec / 60) else tr("{0} min {1} s", sec / 60, sec % 60)
    else -> tr("{0} h {1} min", sec / 3600, sec / 60 % 60)
}

internal fun MainActivity.bindRecent(row: ListRow, c: RecentCall) {
    val name = c.name?.takeIf { it.isNotBlank() } ?: c.business
    val isSel = selecting && c.id in selected
    row.avatar.imageTintList = null
    if (isSel) {
        row.avatar.setImageResource(R.drawable.ic_check)
        row.avatar.imageTintList = android.content.res.ColorStateList.valueOf(pal.onPrimary)
        row.avatar.background = oval(pal.primary)
        row.avatar.setPadding(dp(8), dp(8), dp(8), dp(8))
    } else {
        row.avatar.background = null
        row.avatar.setPadding(0, 0, 0, 0)
        row.avatar.setAvatar(name, c.number, c.photo)
    }
    row.foreground = if (isSel) android.graphics.drawable.ColorDrawable((pal.primary and 0x00FFFFFF) or 0x24000000) else null
    val missed = c.type == CallLog.Calls.MISSED_TYPE || c.type == CallLog.Calls.REJECTED_TYPE
    val title = (name ?: c.number.ifEmpty { tr("Numero privato") }) + if (c.count > 1) " (${c.count})" else ""
    row.title.text = title
    row.title.setTextColor(if (missed) pal.missed else pal.text)
    val (ic, tint) = when (c.type) {
        CallLog.Calls.OUTGOING_TYPE -> R.drawable.ic_call_made to pal.green
        CallLog.Calls.MISSED_TYPE -> R.drawable.ic_call_missed to pal.missed
        CallLog.Calls.BLOCKED_TYPE, CallLog.Calls.REJECTED_TYPE -> R.drawable.ic_block to pal.textSecondary
        CallLog.Calls.VOICEMAIL_TYPE -> R.drawable.ic_voicemail to pal.textSecondary
        else -> R.drawable.ic_call_received to pal.primary
    }
    row.subIcon.visibility = View.VISIBLE
    row.subIcon.setImageResource(ic)
    row.subIcon.imageTintList = android.content.res.ColorStateList.valueOf(tint)
    val whenTxt = DateUtils.getRelativeTimeSpanString(c.date, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    val status = listOf(
        if (c.blocked) tr("Bloccato") else if (c.spam) tr("Sospetto spam") else "",
        when (c.type) {
            CallLog.Calls.MISSED_TYPE -> tr("Persa")
            CallLog.Calls.REJECTED_TYPE -> tr("Rifiutata")
            else -> ""
        },
    ).filter { it.isNotEmpty() }.joinToString(" · ")
    val dur = if (showDuration && c.type != CallLog.Calls.MISSED_TYPE && c.type != CallLog.Calls.REJECTED_TYPE) durationLabel(c.duration) else ""
    val line = listOf(status, c.typeLabel, whenTxt.toString(), dur).filter { it.isNotEmpty() }.joinToString(" · ")
    row.subtitle.text = if (status.isEmpty()) line else android.text.SpannableString(line).apply {
        setSpan(android.text.style.ForegroundColorSpan(pal.missed), 0, status.length, 0)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, status.length, 0)
    }
    row.action.visibility = if (c.number.isEmpty() || selecting) View.INVISIBLE else View.VISIBLE
    row.action.setImageResource(R.drawable.ic_call)
    row.action.setOnClickListener { Telephony.placeCall(this, c.number) }
}

internal fun MainActivity.toggleSelected(c: RecentCall) {
    if (!selected.remove(c.id)) selected += c.id
    if (selected.isEmpty()) { endSelection(); return }
    updateSelectionBar()
}

internal fun MainActivity.toggleSelectAll() {
    val visible = recentsAdapter.items
    if (visible.all { it.id in selected }) selected.clear() else visible.forEach { selected += it.id }
    if (selected.isEmpty()) { endSelection(); return }
    updateSelectionBar()
}

internal fun MainActivity.updateSelectionBar() {
    chipsBar.visibility = if (selecting) View.GONE else View.VISIBLE
    selBar.visibility = if (selecting) View.VISIBLE else View.GONE
    val calls = recentsAdapter.items.filter { it.id in selected }.sumOf { it.ids.size }
    selCount.text = if (calls == 1) tr("1 chiamata") else tr("{0} chiamate", calls)
    selAll.text = if (recentsAdapter.items.isNotEmpty() && recentsAdapter.items.all { it.id in selected }) tr("Deseleziona tutto") else tr("Seleziona tutto")
    recentsAdapter.notifyDataSetChanged()
}

internal fun MainActivity.endSelection() {
    if (!selecting) return
    selecting = false
    selected.clear()
    updateSelectionBar()
}

internal fun MainActivity.confirmDelete() {
    val rows = recentsAdapter.items.filter { it.id in selected }
    val ids = rows.flatMap { it.ids }
    if (ids.isEmpty()) return
    val msg = if (ids.size == 1) tr("Vuoi eliminare 1 chiamata dal registro?") else tr("Vuoi eliminare {0} chiamate dal registro?", ids.size)
    android.app.AlertDialog.Builder(this)
        .setMessage(msg)
        .setNegativeButton(tr("Annulla"), null)
        .setPositiveButton(tr("Elimina")) { _, _ ->
            val app = applicationContext
            Data.io {
                val n = runCatching { Contacts.deleteCalls(app, ids) }.getOrDefault(0)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    android.widget.Toast.makeText(this, if (n == 1) tr("1 chiamata eliminata") else tr("{0} chiamate eliminate", n), android.widget.Toast.LENGTH_SHORT).show()
                    endSelection()
                    reload()
                }
            }
        }
        .show()
}

/** Blocca in un colpo i numeri delle righe selezionate (i numeri privati non si possono bloccare). */
internal fun MainActivity.confirmBlock() {
    val numbers = recentsAdapter.items.filter { it.id in selected && it.number.isNotEmpty() && !it.blocked }
        .map { it.number }.distinctBy { Data.key(it) }
    if (numbers.isEmpty()) {
        android.widget.Toast.makeText(this, tr("Nessun numero da bloccare"), android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    if (!Blocked.available(this)) {
        android.widget.Toast.makeText(this, tr("Funziona quando il dialer è l'app Telefono predefinita."), android.widget.Toast.LENGTH_LONG).show()
        return
    }
    val msg = if (numbers.size == 1) tr("Vuoi bloccare 1 numero?") else tr("Vuoi bloccare {0} numeri?", numbers.size)
    android.app.AlertDialog.Builder(this)
        .setMessage(msg)
        .setNegativeButton(tr("Annulla"), null)
        .setPositiveButton(tr("Blocca")) { _, _ ->
            val app = applicationContext
            Data.io {
                val n = numbers.count { runCatching { Blocked.isBlocked(app, it) || Blocked.add(app, it) }.getOrDefault(false) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    android.widget.Toast.makeText(this, if (n == 1) tr("1 numero bloccato") else tr("{0} numeri bloccati", n), android.widget.Toast.LENGTH_SHORT).show()
                    endSelection()
                    reload()
                }
            }
        }
        .show()
}

/** "Dettagli chiamata": data, ora, tipo e durata di ogni chiamata raggruppata nella riga. */
internal fun MainActivity.showCallDetails(c: RecentCall) {
    val name = c.name?.takeIf { it.isNotBlank() } ?: c.business
    val missed = c.type == CallLog.Calls.MISSED_TYPE || c.type == CallLog.Calls.REJECTED_TYPE
    val kind = when (c.type) {
        CallLog.Calls.OUTGOING_TYPE -> tr("In uscita")
        CallLog.Calls.MISSED_TYPE -> tr("Persa")
        CallLog.Calls.REJECTED_TYPE -> tr("Rifiutata")
        CallLog.Calls.BLOCKED_TYPE -> tr("Bloccata")
        CallLog.Calls.VOICEMAIL_TYPE -> tr("Segreteria")
        else -> tr("In entrata")
    }
    val dateFmt = java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL)
    val timeFmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM)
    val box = vbox().apply { setPadding(dp(24), dp(4), dp(24), dp(8)) }
    if (c.number.isNotEmpty()) box.addView(text(listOf(c.number, c.typeLabel).filter { it.isNotEmpty() }.joinToString(" · "), 14f, pal.textSecondary).apply { setPadding(0, 0, 0, dp(4)) })
    c.calls.forEach { (date, duration) ->
        val d = java.util.Date(date)
        box.addView(text(dateFmt.format(d).replaceFirstChar { it.uppercase() }, 16f, pal.text).apply { setPadding(0, dp(12), 0, 0) })
        val dur = when {
            missed -> ""
            duration > 0 -> tr("Durata {0}", durationLabel(duration))
            else -> tr("Nessuna risposta")
        }
        val line = listOf(tr("Ora {0}", timeFmt.format(d)), kind, dur).filter { it.isNotEmpty() }.joinToString(" · ")
        box.addView(text(line, 14f, if (missed) pal.missed else pal.textSecondary))
    }
    android.app.AlertDialog.Builder(this).setTitle(name ?: c.number.ifEmpty { tr("Numero privato") })
        .setView(android.widget.ScrollView(this).apply { addView(box) })
        .setPositiveButton(tr("Chiudi"), null).show()
}

package org.privatedialer

import android.app.AlertDialog
import android.app.TimePickerDialog
import java.text.DateFormatSymbols
import java.util.Locale

// Impostazioni: non disturbare programmato.

private fun hhmm(min: Int) = String.format(Locale.ROOT, "%02d:%02d", min / 60, min % 60)

/** Nomi brevi dei giorni da lunedì a domenica, nella lingua dell'app. */
private fun dayNames(): List<String> {
    val loc = Locale.forLanguageTag(I18n.lang.ifEmpty { "it" })
    val w = DateFormatSymbols(loc).shortWeekdays // indice 1 = domenica
    return (0 until 7).map { w[(it + 1) % 7 + 1].replaceFirstChar { c -> c.uppercase(loc) } }
}

private fun daysLabel(bits: Int): String = when (bits and 127) {
    127 -> tr("Tutti i giorni")
    31 -> tr("Dal lunedì al venerdì")
    96 -> tr("Sabato e domenica")
    0 -> tr("Nessun giorno")
    else -> dayNames().filterIndexed { i, _ -> bits and (1 shl i) != 0 }.joinToString(", ")
}

internal fun SettingsActivity.quietSummary(): String =
    if (!prefs.dndOn) tr("Disattivato")
    else tr("Dalle {0} alle {1} · {2}", hhmm(prefs.dndFrom), hhmm(prefs.dndTo), daysLabel(prefs.dndDays)) +
        if (Quiet.active(this)) tr(" · attivo ora") else ""

internal fun SettingsActivity.quietPage() {
    note(tr("Nella fascia scelta le chiamate arrivano senza suoneria e restano nei Recenti come perse. Il \"Non disturbare\" di Android non viene toccato."))
    switchRow(tr("Non disturbare programmato"), quietSummary(), { prefs.dndOn }, iconRes = R.drawable.ic_do_not_disturb) { prefs.dndOn = it }
    val on = prefs.dndOn
    fun time(title: String, icon: Int, get: () -> Int, set: (Int) -> Unit) = row(title, hhmm(get()), icon) {
        TimePickerDialog(this, { _, h, m -> set(h * 60 + m); build() }, get() / 60, get() % 60, true).show()
    }
    if (on) {
        header(tr("Quando"))
        time(tr("Inizio"), R.drawable.ic_lock_clock, { prefs.dndFrom }) { prefs.dndFrom = it }
        time(tr("Fine"), R.drawable.ic_sunny, { prefs.dndTo }) { prefs.dndTo = it }
        row(tr("Giorni"), daysLabel(prefs.dndDays), R.drawable.ic_date_range) { pickDays() }
        if (prefs.dndFrom > prefs.dndTo) note(tr("La fascia passa la mezzanotte: conta il giorno in cui inizia."))
        header(tr("Chi squilla lo stesso"))
        choice(
            tr("Eccezioni"),
            listOf(0 to tr("Nessuno"), 1 to tr("Solo i preferiti"), 2 to tr("Tutti i contatti in rubrica")),
            prefs.dndAllow, iconRes = R.drawable.ic_star,
        ) { prefs.dndAllow = it }
        switchRow(
            tr("Chi richiama entro 15 minuti"),
            tr("Una seconda chiamata ravvicinata può essere un'urgenza: squilla"),
            { prefs.dndRepeat }, iconRes = R.drawable.ic_refresh,
        ) { prefs.dndRepeat = it }
    }
    if (!Blocked.available(this)) note(tr("Funziona quando il dialer è l'app Telefono predefinita."))
}

private fun SettingsActivity.pickDays() {
    val names = dayNames()
    val checked = BooleanArray(7) { prefs.dndDays and (1 shl it) != 0 }
    AlertDialog.Builder(this).setTitle(tr("Giorni"))
        .setMultiChoiceItems(names.toTypedArray(), checked) { _, i, v -> checked[i] = v }
        .setPositiveButton(tr("Salva")) { _, _ ->
            prefs.dndDays = checked.foldIndexed(0) { i, acc, v -> if (v) acc or (1 shl i) else acc }
            build()
        }.setNegativeButton(tr("Annulla"), null).show()
}

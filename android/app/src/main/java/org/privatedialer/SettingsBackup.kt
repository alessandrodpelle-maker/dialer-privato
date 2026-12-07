package org.privatedialer

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Impostazioni: backup cifrato (esportazione e importazione). Il file lo sceglie e lo sposta l'utente.

private const val MIN_PASSWORD = 8

/** Password e scelte in attesa mentre l'utente sceglie il file nel selettore di sistema. */
private object Pending {
    var password: CharArray? = null
    var withRecordings = false
    fun clear() { password?.fill('\u0000'); password = null }
}

internal fun SettingsActivity.backupRow() {
    row(tr("Backup cifrato"), tr("Esporta o importa impostazioni, numeri bloccati, liste, schede e registrazioni"), R.drawable.ic_backup) { open("backup") }
}

internal fun SettingsActivity.backupPage() {
    note(tr("Il file è protetto da una password scelta da te: senza, nessuno può leggerlo. L'app non lo invia da nessuna parte, decidi tu dove salvarlo. Il PIN e il blocco dell'app restano solo su questo telefono."))
    row(tr("Esporta backup"), tr("Crea un file cifrato"), R.drawable.ic_file_upload) { exportDialog() }
    row(tr("Importa backup"), tr("Mostra il contenuto prima di modificare qualcosa"), R.drawable.ic_file_download) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, SettingsActivity.REQ_BACKUP_OPEN) }
            .onFailure { toast(tr("Nessuna app per scegliere i file")) }
    }
}

private fun SettingsActivity.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

private fun SettingsActivity.passwordField(hint: String) = EditText(this).apply {
    this.hint = hint
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    isSingleLine = true
}

private fun SettingsActivity.sizeLabel(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    else -> "${(bytes + 1023) / 1024} KB"
}

private fun SettingsActivity.exportDialog() {
    val pw = passwordField(tr("Password (almeno {0} caratteri)", MIN_PASSWORD))
    val pw2 = passwordField(tr("Ripeti la password"))
    val (n, bytes) = Backup.recordingsSummary(this)
    val rec = CheckBox(this).apply {
        text = tr("Includi le registrazioni ({0}, {1})", n, sizeLabel(bytes))
        isChecked = false
        isEnabled = n > 0
        setTextColor(pal.text)
    }
    val warn = text(tr("Se dimentichi la password il backup non si può recuperare."), 14f, pal.textSecondary).apply { setPadding(0, dp(8), 0, 0) }
    val box = vbox(pw, pw2, rec, warn).apply { setPadding(dp(20), dp(8), dp(20), 0) }
    val dlg = AlertDialog.Builder(this).setTitle(tr("Esporta backup"))
        .setView(box)
        .setPositiveButton(tr("Continua"), null)
        .setNegativeButton(tr("Annulla"), null).create()
    dlg.setOnShowListener {
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val a = pw.text.toString(); val b = pw2.text.toString()
            when {
                a.length < MIN_PASSWORD -> pw.error = tr("Almeno {0} caratteri", MIN_PASSWORD)
                a != b -> pw2.error = tr("Le password non coincidono")
                else -> {
                    Pending.clear()
                    Pending.password = a.toCharArray()
                    Pending.withRecordings = rec.isChecked
                    pw.text.clear(); pw2.text.clear()
                    dlg.dismiss()
                    val name = "dialer-privato-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date()) + ".pdbk"
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name)
                    runCatching { @Suppress("DEPRECATION") startActivityForResult(i, SettingsActivity.REQ_BACKUP_SAVE) }
                        .onFailure { Pending.clear(); toast(tr("Nessuna app per scegliere i file")) }
                }
            }
        }
    }
    dlg.show()
}

/** Chiamata da onActivityResult. */
internal fun SettingsActivity.backupResult(requestCode: Int, uri: Uri?) {
    when (requestCode) {
        SettingsActivity.REQ_BACKUP_SAVE -> {
            val password = Pending.password
            if (uri == null || password == null) { Pending.clear(); return }
            val withRec = Pending.withRecordings
            Pending.password = null
            val wait = progress(tr("Creazione del backup…"))
            val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
            Thread {
                val err = runCatching {
                    (runCatching { contentResolver.openOutputStream(uri, "wt") }.getOrNull() ?: contentResolver.openOutputStream(uri, "w"))!!.use { Backup.export(applicationContext, it, password, withRec, version) }
                }.exceptionOrNull()
                password.fill('\u0000')
                // un file a metà non deve restare in giro
                if (err != null) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                runOnUiThread {
                    // la schermata può essere stata chiusa o ruotata nel frattempo: niente crash
                    runCatching { wait.dismiss() }
                    toast(if (err == null) tr("Backup salvato") else tr("Backup non riuscito: {0}", err.message))
                }
            }.start()
        }
        SettingsActivity.REQ_BACKUP_OPEN -> if (uri != null) askImportPassword(uri)
    }
}

private fun SettingsActivity.progress(msg: String): AlertDialog =
    AlertDialog.Builder(this).setMessage(msg).setCancelable(false).show()

private fun SettingsActivity.askImportPassword(uri: Uri) {
    val pw = passwordField(tr("Password del backup"))
    AlertDialog.Builder(this).setTitle(tr("Importa backup"))
        .setView(vbox(pw).apply { setPadding(dp(20), dp(8), dp(20), 0) })
        .setPositiveButton(tr("Apri")) { _, _ ->
            val password = pw.text.toString().toCharArray()
            pw.text.clear()
            val wait = progress(tr("Verifica del file…"))
            Thread {
                val r = runCatching { contentResolver.openInputStream(uri)!!.use { Backup.inspect(it, password) } }
                runOnUiThread {
                    runCatching { wait.dismiss() }
                    if (isFinishing || isDestroyed) { password.fill('\u0000'); return@runOnUiThread }
                    r.onSuccess { importPreview(uri, password, it) }.onFailure {
                        password.fill('\u0000')
                        val why = if (it is Backup.WrongPassword) tr("Password errata o file non valido.") else tr("File non leggibile: {0}", it.message)
                        toast(why + " " + tr("Non è stato modificato nulla."))
                    }
                }
            }.start()
        }
        .setNegativeButton(tr("Annulla"), null).show()
}

private fun SettingsActivity.importPreview(uri: Uri, password: CharArray, m: Backup.Manifest) {
    val labels = linkedMapOf(
        Backup.Part.SETTINGS to tr("Impostazioni"),
        Backup.Part.SPEED to tr("Chiamata rapida"),
        Backup.Part.SPAM to tr("Liste antispam"),
        Backup.Part.BLOCKED to tr("Numeri bloccati"),
        Backup.Part.CARDS to tr("Schede chiamata"),
        Backup.Part.RECORDINGS to tr("Registrazioni"),
    )
    val checks = mutableMapOf<Backup.Part, CheckBox>()
    val box = vbox().apply { setPadding(dp(20), dp(8), dp(20), 0) }
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(m.created))
    box.addView(text(tr("Creato il {0} con la versione {1}", date, m.app), 14f, pal.textSecondary).apply { setPadding(0, 0, 0, dp(8)) })
    labels.forEach { (part, label) ->
        val n = m.counts[part] ?: 0
        if (n <= 0) return@forEach
        val extra = when (part) {
            Backup.Part.SETTINGS -> ""
            Backup.Part.RECORDINGS -> " ($n, ${sizeLabel(m.recordingBytes)})"
            else -> " ($n)"
        }
        val cb = CheckBox(this).apply { text = label + extra; isChecked = true; setTextColor(pal.text) }
        checks[part] = cb
        box.addView(cb)
    }
    if (checks.isEmpty()) { password.fill('\u0000'); toast(tr("Il backup è vuoto")); return }
    val merge = RadioButton(this).apply { id = 1; text = tr("Unisci: aggiungi solo ciò che manca"); setTextColor(pal.text) }
    val replace = RadioButton(this).apply { id = 2; text = tr("Sostituisci le parti scelte"); setTextColor(pal.text) }
    box.addView(RadioGroup(this).apply { addView(merge); addView(replace); check(1); setPadding(0, dp(8), 0, 0) })
    box.addView(text(tr("Le registrazioni già presenti non vengono mai duplicate."), 14f, pal.textSecondary))
    var started = false
    AlertDialog.Builder(this).setTitle(tr("Contenuto del backup"))
        .setView(android.widget.ScrollView(this).apply { addView(box) })
        .setPositiveButton(tr("Importa")) { _, _ ->
            started = true
            val parts = checks.filterValues { it.isChecked }.keys
            if (parts.isEmpty()) { password.fill('\u0000'); return@setPositiveButton }
            runImport(uri, password, parts, replace.isChecked)
        }
        .setNegativeButton(tr("Annulla"), null)
        .setOnDismissListener { if (!started) password.fill('\u0000') }
        .show()
}

private fun SettingsActivity.runImport(uri: Uri, password: CharArray, parts: Set<Backup.Part>, replace: Boolean) {
    val wait = progress(tr("Importazione…"))
    Thread {
        val r = runCatching { contentResolver.openInputStream(uri)!!.use { Backup.import(applicationContext, it, password, parts, replace) } }
        password.fill('\u0000')
        runOnUiThread {
            runCatching { wait.dismiss() }
            r.onSuccess { res ->
                var msg = if (Backup.Part.RECORDINGS in parts) tr("Importazione completata · {0} registrazioni aggiunte", res.recordings) else tr("Importazione completata")
                if (Backup.Part.BLOCKED in parts) {
                    msg += if (res.blockedUnavailable) "\n" + tr("Numeri bloccati non importati: il dialer deve essere l'app Telefono predefinita.")
                    else "\n" + tr("{0} numeri bloccati aggiunti", res.blocked)
                }
                toast(msg)
                // lingua, tema e colore possono essere cambiati: si riparte dalla schermata principale
                if (Backup.Part.SETTINGS in parts) {
                    I18n.ensure(this)
                    App.createChannels(this)
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                } else build()
            }.onFailure { toast(tr("Importazione non riuscita: {0}", it.message)) }
        }
    }.start()
}

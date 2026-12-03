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

// Schermata principale: ruolo di app Telefono, permessi e consigli iniziali.

internal fun MainActivity.ensureRoleAndPermissions() {
    val rm = getSystemService(RoleManager::class.java) ?: return
    if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
        // una sola richiesta per avvio: se l'utente rifiuta non riproponiamo il dialogo in loop
        if (roleAsked) return
        roleAsked = true
        @Suppress("DEPRECATION")
        startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), MainActivity.REQ_ROLE)
        return
    }
    val wanted = mutableListOf(
        Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG,
        Manifest.permission.RECORD_AUDIO,
    )
    if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
    val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    if (missing.isNotEmpty() && !permsAsked) {
        permsAsked = true
        requestPermissions(missing.toTypedArray(), MainActivity.REQ_PERMS)
    }
    if (missing.isEmpty()) {
        if (!maybeBatteryHint()) maybeConnectorHint()
    }
}

/** Una volta sola: batteria "senza limitazioni", con spiegazione prima della finestra di sistema. */
internal fun MainActivity.maybeBatteryHint(): Boolean {
    val prefs = Prefs(this)
    if (prefs.batteryAsked || App.batteryUnrestricted(this)) return false
    prefs.batteryAsked = true
    android.app.AlertDialog.Builder(this)
        .setTitle("Batteria senza limitazioni")
        .setMessage(
            "Alcuni telefoni (Samsung, Motorola, Xiaomi…) fermano le app in background per risparmiare batteria, " +
                "e questo può interrompere registrazioni e filtro spam.\n\n" +
                "Nella prossima finestra scegli \"Consenti\": il dialer non consuma di più, " +
                "lavora solo durante le chiamate.\n\n" +
                "Su Samsung controlla anche che l'app non sia tra le \"App in sospensione\" " +
                "(Impostazioni > Batteria > Limiti utilizzo in background)."
        )
        .setPositiveButton("Continua") { _, _ -> App.requestBatteryUnrestricted(this) }
        .setNegativeButton("Più tardi", null)
        .show()
    return true
}

/** Una volta sola: in modalità stock senza connettore le registrazioni sarebbero mute. */
internal fun MainActivity.maybeConnectorHint() {
    val prefs = Prefs(this)
    if (prefs.connectorHintShown || !prefs.autoRecord) return
    if (Prefs.effectiveMode(this) != RecMode.STOCK || RecorderConnector.isEnabled(this)) return
    prefs.connectorHintShown = true
    android.app.AlertDialog.Builder(this)
        .setTitle("Registrazione delle chiamate")
        .setMessage(
            "Senza root Android silenzia il microfono durante le chiamate e le registrazioni risultano mute.\n\n" +
                "Per registrare attiva il \"Connettore di registrazione\" (serve un minuto, lo trovi anche in " +
                "Impostazioni > Registrazione chiamate)."
        )
        .setPositiveButton("Attiva") { _, _ ->
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "recording"))
        }
        .setNegativeButton("Più tardi", null)
        .show()
}

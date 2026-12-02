package org.privatedialer

import android.app.Notification
import android.app.NotificationManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

/**
 * Filtro chiamate: Android lo collega al dialer predefinito per ogni chiamata.
 * La decisione è presa in Rust (spam.rs) con regole locali; nessun numero
 * lascia il telefono.
 */
class SpamScreeningService : CallScreeningService() {

    override fun onScreenCall(details: Call.Details) {
        // qualunque errore: la chiamata passa (meglio uno spam in più che una chiamata persa)
        try {
            screen(details)
        } catch (e: Throwable) {
            android.util.Log.w("SpamScreening", "errore nel filtro", e)
            runCatching { respondToCall(details, CallResponse.Builder().build()) }
        }
    }

    private fun screen(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(details, allow); return
        }
        val prefs = Prefs(this)
        if (!prefs.spamEnabled) {
            respondToCall(details, allow); return
        }
        val number = details.handle?.schemeSpecificPart ?: ""
        val hidden = details.handlePresentation != TelecomManager.PRESENTATION_ALLOWED
        val inContacts = Contacts.nameFor(this, number) != null
        val verdict = runCatching {
            NativeCore.spamVerdict(
                number, inContacts, hidden,
                prefs.blockHidden, prefs.blockUnknown, prefs.blockForeign,
                prefs.countryCode, prefs.spamList + "\n" + SpamLists.combined(this), prefs.spamAllow,
            )
        }.getOrDefault(0)
        if (verdict == 0) {
            respondToCall(details, allow)
            runCatching { SpamLists.refreshDue(this) }
            return
        }
        val resp = CallResponse.Builder()
        if (prefs.spamAction == 1) {
            resp.setSilenceCall(true)
        } else {
            resp.setDisallowCall(true).setRejectCall(true).setSkipNotification(true)
                .setSkipCallLog(prefs.spamSkipLog)
        }
        respondToCall(details, resp.build())
        runCatching { SpamLists.refreshDue(this) }
        if (prefs.spamNotify) notifyBlocked(number.ifEmpty { "Numero privato" }, verdict, prefs.spamAction == 1)
    }

    private fun notifyBlocked(who: String, verdict: Int, silenced: Boolean) {
        val why = when (verdict) {
            1 -> "numero nascosto"
            2 -> "non in rubrica"
            3 -> "in elenco spam"
            4 -> "numero estero"
            else -> "spam"
        }
        val n = Notification.Builder(this, App.CH_SPAM)
            .setSmallIcon(R.drawable.ic_block)
            .setContentTitle(if (silenced) "Chiamata silenziata" else "Chiamata bloccata")
            .setContentText("$who · $why")
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java)?.notify(who.hashCode(), n) }
    }
}

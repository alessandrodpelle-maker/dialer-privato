package org.privatedialer

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService

/**
 * Servizio collegato da Telecom quando l'app è il dialer predefinito.
 * Come l'InCallService del dialer AOSP: riceve le chiamate e mostra la UI.
 * La suoneria resta gestita da Telecom (IN_CALL_SERVICE_RINGING non dichiarato).
 */
class DialerInCallService : InCallService() {

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            onState(call)
            CallManager.notifyChanged()
        }
        override fun onDetailsChanged(call: Call, details: Call.Details) = CallManager.notifyChanged()
    }

    override fun onCallAdded(call: Call) {
        CallManager.service = this
        CallManager.calls += call
        call.registerCallback(callback)
        if (call.st() == Call.STATE_RINGING) showIncoming(call) else openUi()
        onState(call)
        CallManager.notifyChanged()
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        CallManager.calls -= call
        if (CallManager.calls.none { it.st() == Call.STATE_ACTIVE || it.st() == Call.STATE_HOLDING }) {
            RecordingService.stop(this)
        }
        if (CallManager.calls.none { it.st() == Call.STATE_RINGING }) cancelIncoming()
        if (CallManager.calls.isEmpty()) CallManager.service = null
        CallManager.notifyChanged()
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        CallManager.audioState = audioState
        CallManager.notifyChanged()
    }

    private fun onState(call: Call) {
        when (call.st()) {
            Call.STATE_ACTIVE -> {
                cancelIncoming()
                if (Prefs(this).autoRecord && !RecordingService.running) RecordingService.start(this, call)
            }
            Call.STATE_DISCONNECTED -> cancelIncoming()
        }
    }

    private fun openUi() {
        runCatching { startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Notifica a schermo intero (le app non possono aprire activity dallo sfondo). */
    private fun showIncoming(call: Call) {
        val who = runCatching { Contacts.nameFor(this, call.number()) }.getOrNull() ?: call.number().ifEmpty { "Numero privato" }
        fun pi(action: String?, code: Int) = PendingIntent.getActivity(
            this, code,
            Intent(this, InCallActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, App.CH_INCOMING)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(who)
            .setContentText("Chiamata in arrivo")
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setFullScreenIntent(pi(null, 0), true)
            .setContentIntent(pi(null, 0))
            .addAction(Notification.Action.Builder(null, "Rifiuta", pi(InCallActivity.ACTION_DECLINE, 1)).build())
            .addAction(Notification.Action.Builder(null, "Rispondi", pi(InCallActivity.ACTION_ANSWER, 2)).build())
            .build()
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIF_INCOMING, n) }
        // senza permesso notifiche la schermata non comparirebbe: proviamo ad aprirla direttamente
        if (!nm.areNotificationsEnabled()) runCatching { openUi() }
    }

    private fun cancelIncoming() {
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIF_INCOMING) }
    }

    companion object {
        const val NOTIF_INCOMING = 10
    }
}

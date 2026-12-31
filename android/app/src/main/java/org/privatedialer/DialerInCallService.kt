package org.privatedialer

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService

/**
 * Servizio collegato da Telecom quando l'app è il dialer predefinito.
 * Come l'InCallService del dialer AOSP: riceve le chiamate e mostra la UI.
 * La suoneria resta gestita da Telecom (IN_CALL_SERVICE_RINGING non dichiarato).
 */
class DialerInCallService : InCallService() {

    /** Chiamate per cui abbiamo già controllato il vivavoce (non si interferisce con l'utente dopo). */
    private val speakerChecked = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Call, Boolean>())
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            onState(call)
            syncOngoing()
            CallManager.notifyChanged()
        }
        override fun onDetailsChanged(call: Call, details: Call.Details) {
            syncOngoing()
            CallManager.notifyChanged()
        }
    }

    private var commands: CallNotification.Commands? = null
    /** Cosa mostra ora la notifica della chiamata in corso; null = nessuna notifica. */
    private var ongoingShown: List<Any>? = null
    private var ongoingCaller: CallNotification.Caller? = null

    override fun onCreate() {
        super.onCreate()
        commands = CallNotification.Commands(this).also { it.register() }
    }

    override fun onDestroy() {
        commands?.unregister()
        commands = null
        removeOngoing()
        cancelIncoming()
        super.onDestroy()
    }

    /**
     * Notifica della chiamata in corso, sempre presente finché c'è una chiamata. Il servizio va in primo
     * piano: così Android 14 non permette di scartarla e la toglie da solo se l'app si chiude.
     */
    private fun syncOngoing() {
        val call = CallManager.ongoing()
        if (call == null) { removeOngoing(); return }
        val num = call.number()
        val who = ongoingCaller?.takeIf { it.number == num }
            ?: CallNotification.callerFor(this, call).also { ongoingCaller = it }
        // i dettagli cambiano spesso durante la chiamata: si ripubblica solo se cambia ciò che si vede
        val shown = listOf(System.identityHashCode(call), num, call.st(), call.details.connectTimeMillis, CallManager.isSpeaker, CallManager.isMuted)
        if (shown == ongoingShown) return
        ongoingShown = shown
        try {
            startForeground(CallNotification.ID, CallNotification.build(this, call, who), ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
        } catch (e: Exception) {
            android.util.Log.w("InCall", "servizio in primo piano rifiutato: notifica normale", e)
            runCatching {
                getSystemService(NotificationManager::class.java)
                    ?.notify(CallNotification.ID, CallNotification.build(this, call, who, callStyle = false))
            }
        }
    }

    private fun removeOngoing() {
        if (ongoingShown == null) return
        ongoingShown = null
        ongoingCaller = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(CallNotification.ID) }
    }

    override fun onCallAdded(call: Call) {
        CallManager.service = this
        CallManager.calls += call
        call.registerCallback(callback)
        if (call.st() == Call.STATE_RINGING) showIncoming(call) else openUi()
        onState(call)
        syncOngoing()
        CallManager.notifyChanged()
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        CallManager.calls -= call
        if (CallManager.calls.none { it.st() == Call.STATE_ACTIVE || it.st() == Call.STATE_HOLDING }) {
            RecordingService.stop(this)
        }
        if (CallManager.calls.none { it.st() == Call.STATE_RINGING }) cancelIncoming()
        syncOngoing()
        if (CallManager.calls.isEmpty()) CallManager.service = null
        CallManager.notifyChanged()
        // pulizia del registro anche se l'app non viene aperta per giorni (se attiva)
        if (CallManager.calls.isEmpty()) Data.io { Data.pruneCalls(applicationContext) }
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        CallManager.audioState = audioState
        syncOngoing()
        CallManager.notifyChanged()
    }

    private fun onState(call: Call) {
        when (call.st()) {
            Call.STATE_ACTIVE -> {
                cancelIncoming()
                // vivavoce spento alla risposta, salvo scelta esplicita dell'utente
                if (!Prefs(this).autoSpeaker && CallManager.isSpeaker && !speakerChecked.contains(call)) {
                    CallManager.setSpeaker(false)
                }
                speakerChecked += call
                if (Prefs(this).autoRecord && !RecordingService.running) RecordingService.start(this, call)
            }
            Call.STATE_DISCONNECTED -> cancelIncoming()
        }
    }

    private fun openUi() {
        runCatching { startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * Chiamata in arrivo: apre subito la schermata a tutto schermo (un InCallService collegato
     * da Telecom può avviare activity anche dallo sfondo). La notifica resta come riserva
     * e per tornare alla chiamata se si esce dalla schermata.
     */
    private fun showIncoming(call: Call) {
        runCatching { openUi() }
        // notifica discreta subito (niente banner sopra la schermata a tutto schermo)...
        postIncoming(call, fullScreen = false)
        // ...e se Android non ha aperto la schermata, notifica a schermo intero come riserva
        handler.postDelayed({
            if (call.st() == Call.STATE_RINGING && !InCallActivity.visible) postIncoming(call, fullScreen = true)
        }, 1500)
    }

    private fun postIncoming(call: Call, fullScreen: Boolean) {
        val who = CallNotification.callerFor(this, call).name
        fun pi(action: String?, code: Int) = PendingIntent.getActivity(
            this, code,
            Intent(this, InCallActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, if (fullScreen) App.CH_INCOMING else App.CH_ONGOING)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(who)
            .setContentText(tr("Chiamata in arrivo"))
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setContentIntent(pi(null, 0))
            .addAction(Notification.Action.Builder(null, tr("Rifiuta"), CallNotification.declineIntent(this)).build())
            .addAction(Notification.Action.Builder(null, tr("Rispondi"), pi(InCallActivity.ACTION_ANSWER, 2)).build())
        if (fullScreen) b.setFullScreenIntent(pi(null, 0), true)
        if (Prefs(this).discreetLock) {
            // sulla schermata di blocco la notifica non dice chi chiama
            b.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(
                Notification.Builder(this, if (fullScreen) App.CH_INCOMING else App.CH_ONGOING)
                    .setSmallIcon(android.R.drawable.sym_call_incoming)
                    .setContentTitle(tr("Chiamata in arrivo"))
                    .setCategory(Notification.CATEGORY_CALL).build(),
            )
        }
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_INCOMING, b.build()) }
    }

    private fun cancelIncoming() {
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIF_INCOMING) }
    }

    companion object {
        const val NOTIF_INCOMING = 10
    }
}

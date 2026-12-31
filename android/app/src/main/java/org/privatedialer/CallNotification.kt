package org.privatedialer

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.telecom.Call
import android.util.Log

/**
 * Notifica della chiamata in corso, con il comando per chiuderla: resta nella barra delle notifiche per
 * tutta la chiamata e riporta alla schermata se se ne esce.
 * È la stessa (stesso id) per [DialerInCallService] e [RecordingService], così non ce ne sono mai due.
 */
object CallNotification {
    const val ID = 20

    /**
     * Prima di Android 13 un receiver registrato dal codice è raggiungibile dalle altre app: il nome
     * dell'azione è casuale a ogni avvio, così nessun'altra app può chiudere le chiamate.
     */
    private val token = java.util.UUID.randomUUID().toString()
    private val actionHangup = "org.privatedialer.HANGUP.$token"
    private val actionDecline = "org.privatedialer.DECLINE.$token"

    fun hangupIntent(ctx: Context) = broadcast(ctx, actionHangup, 3)
    fun declineIntent(ctx: Context) = broadcast(ctx, actionDecline, 4)

    private fun broadcast(ctx: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        ctx, code,
        Intent(action).setPackage(ctx.packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Esegue i comandi della notifica su un thread suo, non su quello delle schermate:
     * la chiamata si chiude anche se l'interfaccia dell'app è bloccata.
     */
    class Commands(private val ctx: Context) : BroadcastReceiver() {
        private val thread = HandlerThread("call-commands").apply { start() }

        fun register() {
            val filter = IntentFilter().apply { addAction(actionHangup); addAction(actionDecline) }
            val handler = Handler(thread.looper)
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(this, filter, null, handler, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(this, filter, null, handler)
        }

        fun unregister() {
            runCatching { ctx.unregisterReceiver(this) }
            thread.quitSafely()
        }

        override fun onReceive(context: Context, intent: Intent) {
            val call = when (intent.action) {
                actionHangup -> CallManager.ongoing()
                actionDecline -> CallManager.calls.firstOrNull { it.st() == Call.STATE_RINGING }
                else -> null
            } ?: return
            Log.i("InCall", "comando dalla notifica")
            CallManager.hangup(call)
        }
    }

    fun nameFor(ctx: Context, call: Call): String =
        runCatching { Data.lookup(ctx, call.number())?.first }.getOrNull() ?: call.number().ifEmpty { tr("Numero privato") }

    /**
     * [callStyle]: aspetto "chiamata" di Android 12+, che non si può scartare con un gesto. Android lo
     * accetta solo per i servizi in primo piano, altrimenti si usa una notifica normale con il pulsante.
     */
    fun build(ctx: Context, call: Call, who: String = nameFor(ctx, call), callStyle: Boolean = true): Notification {
        val st = call.st()
        val state = if (st == Call.STATE_HOLDING) tr("In attesa") else tr("Chiamata in corso")
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun base() = Notification.Builder(ctx, App.CH_ONGOING)
            .setSmallIcon(R.drawable.ic_call)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
        val b = base().setContentTitle(who).setContentText(state).setContentIntent(open)
        val connected = call.details.connectTimeMillis
        if (st == Call.STATE_ACTIVE && connected > 0) b.setWhen(connected).setShowWhen(true).setUsesChronometer(true)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (callStyle && Build.VERSION.SDK_INT >= 31) {
            b.setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName(who).setImportant(true).build(), hangupIntent(ctx)))
        } else {
            b.addAction(Notification.Action.Builder(null, tr("Chiudi chiamata"), hangupIntent(ctx)).build())
        }
        if (Prefs(ctx).discreetLock) {
            // sulla schermata di blocco la notifica non dice con chi si parla
            b.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(base().setContentTitle(state).build())
        }
        return b.build()
    }
}

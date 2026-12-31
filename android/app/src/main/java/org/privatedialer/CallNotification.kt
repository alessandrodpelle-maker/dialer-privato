package org.privatedialer

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.telecom.Call
import android.util.Log

/**
 * Notifica della chiamata in corso, con i comandi per chiuderla, vivavoce e microfono: resta nella barra delle notifiche per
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
    private val actionSpeaker = "org.privatedialer.SPEAKER.$token"
    private val actionMute = "org.privatedialer.MUTE.$token"

    fun hangupIntent(ctx: Context) = broadcast(ctx, actionHangup, 3)
    fun declineIntent(ctx: Context) = broadcast(ctx, actionDecline, 4)

    fun speakerIntent(ctx: Context) = broadcast(ctx, actionSpeaker, 5)
    fun muteIntent(ctx: Context) = broadcast(ctx, actionMute, 6)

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
            val filter = IntentFilter().apply { listOf(actionHangup, actionDecline, actionSpeaker, actionMute).forEach(::addAction) }
            val handler = Handler(thread.looper)
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(this, filter, null, handler, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(this, filter, null, handler)
        }

        fun unregister() {
            runCatching { ctx.unregisterReceiver(this) }
            thread.quitSafely()
        }

        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                actionSpeaker -> { CallManager.setSpeaker(!CallManager.isSpeaker); return }
                actionMute -> { CallManager.setMuted(!CallManager.isMuted); return }
            }
            val call = when (intent.action) {
                actionHangup -> CallManager.ongoing()
                actionDecline -> CallManager.calls.firstOrNull { it.st() == Call.STATE_RINGING }
                else -> null
            } ?: return
            Log.i("InCall", "comando dalla notifica")
            CallManager.hangup(call)
        }
    }

    /** Nome e immagine di chi è in linea, come nella schermata di chiamata. */
    class Caller(val number: String, val name: String, val icon: Icon?)

    fun callerFor(ctx: Context, call: Call): Caller {
        val num = call.number()
        val contact = runCatching { Data.lookup(ctx, num) }.getOrNull()
        val name = contact?.first
            ?: (if (num.isNotEmpty() && Prefs(ctx).businessIds) runCatching { BusinessDb.name(ctx, num) }.getOrNull() else null)
            ?: num.ifEmpty { tr("Numero privato") }
        val icon = runCatching {
            val size = ctx.dp(48)
            val bmp = contact?.second?.let { Avatars.get(ctx, it, size) }
                ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                    LetterTile(contact?.first, num.ifEmpty { "privato" }).apply { setBounds(0, 0, size, size) }.draw(Canvas(it))
                }
            Icon.createWithBitmap(bmp)
        }.getOrNull()
        return Caller(num, name, icon)
    }

    /**
     * [callStyle]: aspetto "chiamata" di Android 12+, che non si può scartare con un gesto. Android lo
     * accetta solo per i servizi in primo piano, altrimenti si usa una notifica normale con il pulsante.
     */
    fun build(ctx: Context, call: Call, who: Caller = callerFor(ctx, call), callStyle: Boolean = true): Notification {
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
        val b = base().setContentTitle(who.name).setContentText(state).setContentIntent(open)
        val connected = call.details.connectTimeMillis
        if (st == Call.STATE_ACTIVE && connected > 0) b.setWhen(connected).setShowWhen(true).setUsesChronometer(true)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (callStyle && Build.VERSION.SDK_INT >= 31) {
            b.setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName(who.name).setIcon(who.icon).setImportant(true).build(), hangupIntent(ctx)))
        } else {
            b.addAction(Notification.Action.Builder(null, tr("Chiudi chiamata"), hangupIntent(ctx)).build())
        }
        fun action(res: Int, label: String, pi: PendingIntent) =
            b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, res), label, pi).build())
        action(R.drawable.ic_volume_up, if (CallManager.isSpeaker) tr("Togli vivavoce") else tr("Vivavoce"), speakerIntent(ctx))
        action(
            if (CallManager.isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic,
            if (CallManager.isMuted) tr("Riattiva audio") else tr("Silenzia"), muteIntent(ctx),
        )
        if (Prefs(ctx).discreetLock) {
            // sulla schermata di blocco la notifica non dice con chi si parla
            b.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(base().setContentTitle(state).build())
        }
        return b.build()
    }
}

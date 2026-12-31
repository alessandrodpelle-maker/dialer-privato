package org.privatedialer

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile

/** Stato condiviso delle chiamate, alimentato da [DialerInCallService]. */
object CallManager {
    /** Letta anche dal thread dei comandi della notifica. */
    val calls: MutableList<Call> = java.util.concurrent.CopyOnWriteArrayList()
    @Volatile var service: DialerInCallService? = null
    @Volatile var audioState: CallAudioState? = null
    private val listeners = linkedSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun notifyChanged() = listeners.toList().forEach { it() }

    /** La chiamata da mostrare: prima quella che squilla, poi quella attiva. */
    fun primary(): Call? =
        calls.firstOrNull { it.st() == Call.STATE_RINGING }
            ?: calls.firstOrNull { it.st() == Call.STATE_ACTIVE }
            ?: calls.firstOrNull { it.st() != Call.STATE_DISCONNECTED }

    /** La chiamata in corso (non quella che squilla): quella attiva, poi quella in uscita, poi quella in attesa. */
    fun ongoing(): Call? {
        val open = calls.filter { it.st() !in listOf(Call.STATE_RINGING, Call.STATE_DISCONNECTED) }
        return open.firstOrNull { it.st() == Call.STATE_ACTIVE }
            ?: open.firstOrNull { it.st() != Call.STATE_HOLDING }
            ?: open.firstOrNull()
    }

    fun answer(call: Call) = call.answer(VideoProfile.STATE_AUDIO_ONLY)

    fun hangup(call: Call) {
        if (call.st() == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
    }

    fun rejectWithMessage(call: Call, msg: String) = call.reject(true, msg)

    fun toggleHold(call: Call) {
        if (call.st() == Call.STATE_HOLDING) call.unhold() else call.hold()
    }

    /** Chiamata in attesa diversa da quella principale (avviso di chiamata). */
    fun secondary(): Call? {
        val p = primary()
        return calls.firstOrNull { it != p && it.st() != Call.STATE_DISCONNECTED }
    }

    fun swap() {
        val active = calls.firstOrNull { it.st() == Call.STATE_ACTIVE }
        val held = calls.firstOrNull { it.st() == Call.STATE_HOLDING }
        if (held != null) {
            active?.hold()
            held.unhold()
        }
    }

    fun setMuted(on: Boolean) { service?.setMuted(on) }

    @Suppress("DEPRECATION")
    fun setSpeaker(on: Boolean) {
        service?.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
    }

    val isSpeaker get() = audioState?.route == CallAudioState.ROUTE_SPEAKER
    val isMuted get() = audioState?.isMuted == true
}

@Suppress("DEPRECATION")
fun Call.st(): Int = if (Build.VERSION.SDK_INT >= 31) details.state else state

fun Call.number(): String = details.handle?.schemeSpecificPart ?: ""

fun Call.isIncoming(): Boolean = details.callDirection == Call.Details.DIRECTION_INCOMING

fun stateLabel(state: Int): String = when (state) {
    Call.STATE_RINGING -> tr("In arrivo")
    Call.STATE_DIALING, Call.STATE_CONNECTING -> tr("Chiamata in corso…")
    Call.STATE_ACTIVE -> tr("Attiva")
    Call.STATE_HOLDING -> tr("In attesa")
    Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> tr("Terminata")
    else -> ""
}

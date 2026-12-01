package org.privatedialer

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile

/** Stato condiviso delle chiamate, alimentato da [DialerInCallService]. */
object CallManager {
    val calls = mutableListOf<Call>()
    var service: DialerInCallService? = null
    var audioState: CallAudioState? = null
    private val listeners = linkedSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun notifyChanged() = listeners.toList().forEach { it() }

    /** La chiamata da mostrare: prima quella che squilla, poi quella attiva. */
    fun primary(): Call? =
        calls.firstOrNull { it.st() == Call.STATE_RINGING }
            ?: calls.firstOrNull { it.st() == Call.STATE_ACTIVE }
            ?: calls.firstOrNull { it.st() != Call.STATE_DISCONNECTED }

    fun answer(call: Call) = call.answer(VideoProfile.STATE_AUDIO_ONLY)

    fun hangup(call: Call) {
        if (call.st() == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
    }

    fun setMuted(on: Boolean) { service?.setMuted(on) }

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
    Call.STATE_RINGING -> "In arrivo"
    Call.STATE_DIALING, Call.STATE_CONNECTING -> "Chiamata in corso…"
    Call.STATE_ACTIVE -> "Attiva"
    Call.STATE_HOLDING -> "In attesa"
    Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> "Terminata"
    else -> ""
}

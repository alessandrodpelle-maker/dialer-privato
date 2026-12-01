package org.privatedialer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.view.View
import android.widget.Button

/** Schermata di chiamata: risposta, chiusura, muto, vivavoce, registrazione. */
class InCallActivity : Activity() {

    private val name by lazy { label(size = 28f, bold = true) }
    private val state by lazy { label(size = 18f) }
    private val recInfo by lazy { label(size = 14f) }
    private lateinit var answerBtn: Button
    private lateinit var hangupBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var speakerBtn: Button
    private lateinit var recBtn: Button
    private var activeSince = 0L
    private val ui = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { ui.post { refresh() } }
    private val ticker = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        answerBtn = button("Rispondi") { CallManager.primary()?.let(CallManager::answer) }
        hangupBtn = button("Chiudi") { CallManager.primary()?.let(CallManager::hangup) }
        muteBtn = button("Muto") { CallManager.setMuted(!CallManager.isMuted) }
        speakerBtn = button("Vivavoce") { CallManager.setSpeaker(!CallManager.isSpeaker) }
        recBtn = button("Registra") { toggleRecording() }
        val root = vbox().apply { setPadding(dp(24), dp(48), dp(24), dp(32)) }
        root.weighted(vbox(name, state, recInfo), 1f)
        root.addView(hbox(muteBtn, speakerBtn, recBtn))
        root.addView(hbox(hangupBtn, answerBtn))
        setContentView(root)
        handleAction(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAction(intent)
    }

    private fun handleAction(i: Intent?) {
        val call = CallManager.primary() ?: return
        when (i?.action) {
            ACTION_ANSWER -> CallManager.answer(call)
            ACTION_DECLINE -> CallManager.hangup(call)
        }
    }

    override fun onStart() {
        super.onStart()
        CallManager.addListener(listener)
        ui.post(ticker)
    }

    override fun onStop() {
        CallManager.removeListener(listener)
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    private fun toggleRecording() {
        if (RecordingService.running) RecordingService.stop(this)
        else CallManager.calls.firstOrNull { it.st() == Call.STATE_ACTIVE }?.let { RecordingService.start(this, it) }
    }

    private fun refresh() {
        val call = CallManager.primary()
        if (call == null) { finish(); return }
        val st = call.st()
        val number = call.number()
        name.text = Contacts.nameFor(this, number) ?: number.ifEmpty { "Numero privato" }
        if (st == Call.STATE_ACTIVE && activeSince == 0L) activeSince = SystemClock.elapsedRealtime()
        state.text = if (st == Call.STATE_ACTIVE) {
            val s = (SystemClock.elapsedRealtime() - activeSince) / 1000
            "%d:%02d".format(s / 60, s % 60)
        } else stateLabel(st)

        val mode = Prefs.effectiveMode(this)
        recInfo.text = when {
            RecordingService.running && mode == RecMode.ROOT -> "● Registrazione (audio chiamata)"
            RecordingService.running -> "● Registrazione (microfono)"
            RecordingService.lastError != null -> "Registrazione non riuscita: ${RecordingService.lastError}"
            else -> ""
        }
        answerBtn.visibility = if (st == Call.STATE_RINGING) View.VISIBLE else View.GONE
        hangupBtn.text = if (st == Call.STATE_RINGING) "Rifiuta" else "Chiudi"
        val inCall = st == Call.STATE_ACTIVE || st == Call.STATE_HOLDING
        listOf(muteBtn, speakerBtn, recBtn).forEach { it.isEnabled = inCall }
        muteBtn.text = if (CallManager.isMuted) "Muto ✓" else "Muto"
        speakerBtn.text = if (CallManager.isSpeaker) "Vivavoce ✓" else "Vivavoce"
        recBtn.text = if (RecordingService.running) "Ferma reg." else "Registra"
    }

    companion object {
        const val ACTION_ANSWER = "org.privatedialer.ANSWER"
        const val ACTION_DECLINE = "org.privatedialer.DECLINE"
    }
}

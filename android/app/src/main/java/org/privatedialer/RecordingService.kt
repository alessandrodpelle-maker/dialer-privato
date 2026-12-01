package org.privatedialer

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.telecom.Call
import android.util.Log
import java.io.File

/**
 * Registra la chiamata attiva senza riprodurre alcun suono.
 *  - modalità ROOT: AudioRecord(VOICE_CALL), entrambe le voci (serve CAPTURE_AUDIO_OUTPUT);
 *  - modalità STOCK: microfono catturato da Rust via AAudio (vivavoce opzionale).
 * Il file viene cifrato in Rust mentre si registra: in chiaro non tocca mai il disco.
 */
class RecordingService : Service() {

    @Volatile private var capturing = false
    private var rootThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        goForeground()
        val number = intent?.getStringExtra(EXTRA_NUMBER) ?: ""
        val incoming = intent?.getBooleanExtra(EXTRA_INCOMING, false) ?: false
        val err = begin(number, incoming)
        if (err != null) {
            Log.w(TAG, "registrazione non avviata: $err")
            lastError = err
            stopSelf()
        } else {
            running = true
            lastError = null
        }
        CallManager.notifyChanged()
        return START_NOT_STICKY
    }

    private fun begin(number: String, incoming: Boolean): String? {
        val prefs = Prefs(this)
        val fmt = prefs.format
        val dir = recordingsDir(this).apply { mkdirs() }
        val base = NativeCore.recordingFileName(number, System.currentTimeMillis(), incoming)
        // cifrato: .rdrec; in chiaro: estensione del formato, apribile da qualunque lettore
        val name = if (prefs.encrypt) base else base.removeSuffix(".rdrec") + "." + NativeCore.codecExtension(fmt.id)
        val file = File(dir, name)
        val rate = NativeCore.effectiveSampleRate(fmt.id, prefs.sampleRate)
        val channels = if (prefs.stereo && fmt != RecFormat.AMR_NB && fmt != RecFormat.AMR_WB) 2 else 1
        val bitrate = fmt.bps(prefs.bitrateKbps)
        val key = if (prefs.encrypt) KeyVault.dataKey(this) else null
        try {
            return when (Prefs.effectiveMode(this)) {
                RecMode.ROOT -> NativeCore.startRecording(
                    file.path, key, rate, 1, false, 0, fmt.id, bitrate, prefs.mp3Quality,
                ) ?: startRootCapture(rate)?.also { NativeCore.stopRecording(); file.delete() }
                else -> NativeCore.startRecording(
                    file.path, key, rate, channels, true, prefs.preset, fmt.id, bitrate, prefs.mp3Quality,
                ).also { if (it == null && prefs.autoSpeaker) CallManager.setSpeaker(true) }
            }
        } finally {
            key?.fill(0)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRootCapture(rate: Int): String? {
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_CALL, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate),
            )
        } catch (e: Exception) {
            return "AudioRecord VOICE_CALL: ${e.message}"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return "VOICE_CALL a $rate Hz non disponibile su questo dispositivo: prova 16000 o 8000 Hz"
        }
        capturing = true
        rootThread = Thread({
            val buf = ShortArray(rate / 10) // blocchi da 100 ms
            try {
                rec.startRecording()
                while (capturing) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) NativeCore.pushPcm(buf, n) else if (n < 0) break
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }, "rec-voice-call").apply { start() }
        return null
    }

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, InCallActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, App.CH_ONGOING)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("Chiamata in corso")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(
                NOTIF_ID, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
            )
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    override fun onDestroy() {
        capturing = false
        rootThread?.join(2000)
        if (NativeCore.isRecording()) NativeCore.stopRecording()
        running = false
        applyRetention(this)
        CallManager.notifyChanged()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val NOTIF_ID = 20
        private const val EXTRA_NUMBER = "number"
        private const val EXTRA_INCOMING = "incoming"

        @Volatile var running = false
            private set
        @Volatile var lastError: String? = null
            private set

        fun recordingsDir(ctx: Context) = File(ctx.filesDir, "recordings")

        val AUDIO_EXT = setOf("rdrec", "wav", "mp3", "aac", "opus", "amr")

        /** Elimina le registrazioni più vecchie della conservazione scelta. */
        fun applyRetention(ctx: Context) {
            val days = Prefs(ctx).retentionDays
            if (days <= 0) return
            val limit = System.currentTimeMillis() - days * 86_400_000L
            recordingsDir(ctx).listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
        }

        fun start(ctx: Context, call: Call) {
            val i = Intent(ctx, RecordingService::class.java)
                .putExtra(EXTRA_NUMBER, call.number())
                .putExtra(EXTRA_INCOMING, call.isIncoming())
            runCatching { ctx.startForegroundService(i) }
                .onFailure { lastError = it.message; Log.w(TAG, "avvio non consentito", it) }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RecordingService::class.java))
        }
    }
}

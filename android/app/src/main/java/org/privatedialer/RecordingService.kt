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
    private var stockMode = false
    private var startedAt = 0L
    private var rootThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        if (!goForeground()) {
            stopSelf()
            CallManager.notifyChanged()
            return START_NOT_STICKY
        }
        val number = intent?.getStringExtra(EXTRA_NUMBER) ?: ""
        val incoming = intent?.getBooleanExtra(EXTRA_INCOMING, false) ?: false
        val err = try {
            begin(number, incoming)
        } catch (e: Throwable) {
            Log.w(TAG, "errore nell'avvio della registrazione", e)
            e.message ?: e.javaClass.simpleName
        }
        if (err != null) {
            Log.w(TAG, "registrazione non avviata: $err")
            lastError = err
            stopSelf()
        } else {
            running = true
            lastError = null
            startedAt = System.currentTimeMillis()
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
                else -> {
                    // con il connettore attivo Android consente solo la sorgente "riconoscimento vocale"
                    val preset = if (RecorderConnector.isEnabled(this)) 0 else prefs.preset
                    stockMode = true
                    NativeCore.startRecording(
                        file.path, key, rate, channels, true, preset, fmt.id, bitrate, prefs.mp3Quality,
                    ).also { if (it == null && prefs.autoSpeaker) CallManager.setSpeaker(true) }
                }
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

    /** false se Android non consente il servizio in primo piano (l'app non deve chiudersi per questo). */
    private fun goForeground(): Boolean {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, InCallActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, App.CH_ONGOING)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("Chiamata in corso")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        val attempts = if (Build.VERSION.SDK_INT >= 30) listOf(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        ) else listOf(0)
        for (type in attempts) {
            try {
                if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, n, type) else startForeground(NOTIF_ID, n)
                return true
            } catch (e: Exception) {
                Log.w(TAG, "startForeground tipo $type rifiutato", e)
                lastError = "Android non consente la registrazione in questo momento"
            }
        }
        return false
    }

    override fun onDestroy() {
        capturing = false
        rootThread?.join(2000)
        val wasRecording = runCatching { NativeCore.isRecording() }.getOrDefault(false)
        runCatching { if (wasRecording) NativeCore.stopRecording() }
        if (wasRecording && System.currentTimeMillis() - startedAt > 3000) {
            val peak = runCatching { NativeCore.lastPeak() }.getOrDefault(-1)
            lastPeak = peak
            if (peak in 0 until SILENCE_PEAK) warnSilent()
        }
        running = false
        applyRetention(this)
        CallManager.notifyChanged()
        super.onDestroy()
    }

    /** Avvisa subito se la registrazione appena chiusa è muta, con la causa probabile. */
    private fun warnSilent() {
        val stock = stockMode
        val connector = RecorderConnector.isEnabled(this)
        val msg = when {
            stock && !connector -> "Android ha silenziato il microfono durante la chiamata. Attiva il connettore di registrazione: Impostazioni > Registrazione chiamate."
            stock -> "Android ha silenziato il microfono anche con il connettore attivo. Tieni aperta la schermata di chiamata e prova la sorgente \"Riconoscimento vocale\"."
            else -> "L'audio della chiamata non è arrivato: prova un'altra frequenza di campionamento (16 o 8 kHz)."
        }
        lastError = "registrazione muta"
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "recording")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, App.CH_REC_WARN)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Registrazione muta")
            .setContentText(msg)
            .setStyle(Notification.BigTextStyle().bigText(msg))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(android.app.NotificationManager::class.java)?.notify(NOTIF_SILENT, n) }
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val NOTIF_SILENT = 21
        /** Picco sotto cui la registrazione è considerata muta (rumore di fondo ~ centinaia). */
        const val SILENCE_PEAK = 40
        @Volatile var lastPeak = -1
            private set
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
            // startService (non startForegroundService): se Android rifiuta il primo piano
            // il servizio si ferma da solo invece di far chiudere l'app.
            runCatching { ctx.startService(i) }
                .onFailure { lastError = it.message; Log.w(TAG, "avvio non consentito", it) }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RecordingService::class.java))
        }
    }
}

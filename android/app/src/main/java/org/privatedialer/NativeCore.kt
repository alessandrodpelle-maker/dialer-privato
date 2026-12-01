package org.privatedialer

/** Ponte JNI verso la libreria Rust `libdialer_core.so` (cartella rust/). */
object NativeCore {
    init {
        System.loadLibrary("dialer_core")
    }

    /** Avvia la registrazione cifrata. Restituisce null se ok, altrimenti l'errore. */
    @JvmStatic external fun startRecording(
        path: String,
        key: ByteArray,
        sampleRate: Int,
        channels: Int,
        useAaudio: Boolean,
        preset: Int,
    ): String?

    /** Modalità root: invia a Rust i campioni letti da AudioRecord(VOICE_CALL). */
    @JvmStatic external fun pushPcm(data: ShortArray, len: Int)

    /** Chiude il file. Restituisce i campioni scritti oppure -1. */
    @JvmStatic external fun stopRecording(): Long

    @JvmStatic external fun isRecording(): Boolean

    /** Decifra un file .rdrec in un WAV temporaneo. null se ok. */
    @JvmStatic external fun decryptToWav(input: String, output: String, key: ByteArray): String?

    @JvmStatic external fun normalize(raw: String): String

    @JvmStatic external fun sameNumber(a: String, b: String): Boolean

    /** 3 = inizio nome, 2 = inizio parola, 1 = iniziali, 0 = numero, -1 = nessuna corrispondenza. */
    @JvmStatic external fun t9Score(query: String, name: String, number: String): Int

    @JvmStatic external fun recordingFileName(number: String, unixMs: Long, incoming: Boolean): String
}

package org.privatedialer

/** Ponte JNI verso la libreria Rust `libdialer_core.so` (cartella rust/). */
object NativeCore {
    init {
        System.loadLibrary("dialer_core")
    }

    /**
     * Avvia la registrazione. `key` null = file in chiaro.
     * `codec`: 0 WAV, 1 MP3, 2 AAC, 3 Opus, 4 AMR-NB, 5 AMR-WB. `bitrate` in bit/s, `quality` 0-9 (MP3).
     * Restituisce null se ok, altrimenti l'errore.
     */
    @JvmStatic external fun startRecording(
        path: String,
        key: ByteArray?,
        sampleRate: Int,
        channels: Int,
        useAaudio: Boolean,
        preset: Int,
        codec: Int,
        bitrate: Int,
        quality: Int,
    ): String?

    @JvmStatic external fun effectiveSampleRate(codec: Int, wanted: Int): Int

    /** Codec di un file .rdrec cifrato, -1 se non valido. */
    @JvmStatic external fun recordingCodec(path: String): Int

    @JvmStatic external fun codecExtension(codec: Int): String

    /** Modalità root: invia a Rust i campioni letti da AudioRecord(VOICE_CALL). */
    @JvmStatic external fun pushPcm(data: ShortArray, len: Int)

    /** Chiude il file. Restituisce i campioni scritti oppure -1. */
    @JvmStatic external fun stopRecording(): Long

    @JvmStatic external fun isRecording(): Boolean

    /** Picco (0-32767) dell'ultima registrazione chiusa, -1 se sconosciuto. Sotto ~40 = muta. */
    @JvmStatic external fun lastPeak(): Int

    /** Decifra un file .rdrec in un file audio (wav/mp3/aac/opus/amr). null se ok. */
    @JvmStatic external fun decryptToWav(input: String, output: String, key: ByteArray): String?

    /** Ricifra una registrazione importata con la chiave di questo telefono. null = riuscito, altrimenti l'errore. */
    @JvmStatic external fun rekeyRecording(input: String, output: String, oldKey: ByteArray, newKey: ByteArray): String?

    @JvmStatic external fun normalize(raw: String): String

    /** Testo incollato nel tastierino ridotto ai soli caratteri componibili; vuoto se non c'è un numero. */
    @JvmStatic external fun fromPasted(raw: String): String

    @JvmStatic external fun sameNumber(a: String, b: String): Boolean

    /** 3 = inizio nome, 2 = inizio parola, 1 = iniziali, 0 = numero, -1 = nessuna corrispondenza. */
    @JvmStatic external fun t9Score(query: String, name: String, number: String): Int

    @JvmStatic external fun recordingFileName(number: String, unixMs: Long, incoming: Boolean): String

    /** Filtro spam locale: 0 consenti, 1 nascosto, 2 sconosciuto, 3 in elenco, 4 estero, 5 call center. */
    @JvmStatic external fun spamVerdict(
        number: String,
        inContacts: Boolean,
        hidden: Boolean,
        blockHidden: Boolean,
        blockUnknown: Boolean,
        blockForeign: Boolean,
        /** Prefissi dei paesi esteri sempre consentiti, separati da virgola (es. "44,33"). */
        foreignAllowed: String,
        blockTelemarketing: Boolean,
        homeCc: String,
        blockList: String,
        allowList: String,
    ): Int

    /** "Sospetto spam" per i Recenti: numeri uno per riga, risposta un carattere per numero ('1' sospetto). */
    @JvmStatic external fun spamSuspects(numbers: String, blockTelemarketing: Boolean, homeCc: String, blockList: String, allowList: String): String

    /** Nome dell'attività dal database incluso (asset non compresso), null se sconosciuto. */
    /** Prepara in Rust la rubrica per la ricerca dal tastierino (righe "nome\u0001numero"). */
    @JvmStatic external fun t9SetContacts(contacts: String)
    /** Punteggi T9 di tutta la rubrica preparata, in un'unica chiamata (-1 = nessuna corrispondenza). */
    @JvmStatic external fun t9ScoreAll(query: String): IntArray?
    @JvmStatic external fun businessName(fd: Int, offset: Long, length: Long, number: String, cc: String): String?

    @JvmStatic external fun matchesPattern(pattern: String, number: String, homeCc: String): Boolean

    /** Numero italiano a sovrapprezzo (89x, 12xy, elenco in liste/italia-sovrapprezzo.txt). */
    @JvmStatic external fun premiumRate(number: String, homeCc: String): Boolean

    /** Non disturbare programmato: fascia attiva? weekday 0 = lunedì; days bit 0 = lunedì. */
    @JvmStatic external fun quietActive(nowMin: Int, weekday: Int, from: Int, to: Int, days: Int): Boolean
}

package org.privatedialer

import android.content.Context
import android.content.pm.PackageManager

enum class RecMode { AUTO, STOCK, ROOT }

/** Formati di registrazione: id = codec Rust. */
enum class RecFormat(val id: Int, private val rawLabel: String, val bitrates: List<Int>, val rates: List<Int>, val defBitrate: Int) {
    WAV(0, trKey("WAV (senza perdita)"), emptyList(), listOf(8000, 16000, 22050, 32000, 44100, 48000), 0),
    MP3(1, "MP3", listOf(32, 48, 64, 96, 128, 160, 192, 256, 320), listOf(8000, 16000, 22050, 32000, 44100, 48000), 48),
    AAC(2, "AAC (M4A/ADTS)", listOf(24, 32, 48, 64, 96, 128, 192, 256), listOf(8000, 16000, 22050, 32000, 44100, 48000), 32),
    OPUS(3, "Opus (OGG)", listOf(12, 16, 24, 32, 48, 64, 96, 128), listOf(8000, 12000, 16000, 24000, 48000), 24),
    AMR_NB(4, trKey("AMR-NB (molto leggero)"), listOf(5, 7, 10, 12), listOf(8000), 12),
    AMR_WB(5, "AMR-WB", listOf(7, 9, 12, 16, 19, 24), listOf(16000), 24);

    /** Nome mostrato, nella lingua dell'interfaccia. */
    val label: String get() = tr(rawLabel)

    /** Bitrate reale in bit/s (AMR usa i valori standard). */
    fun bps(kbps: Int): Int = when (this) {
        AMR_NB -> mapOf(5 to 4750, 7 to 7400, 10 to 10200, 12 to 12200)[kbps] ?: 12200
        AMR_WB -> mapOf(7 to 6600, 9 to 8850, 12 to 12650, 16 to 15850, 19 to 19850, 24 to 23850)[kbps] ?: 23850
        else -> kbps * 1000
    }

    /**
     * Formato proposto su questo telefono? WAV e MP3 sono in Rust; AAC e Opus usano gli encoder di
     * Android, che su alcuni telefoni mancano: in quel caso il formato non compare nelle opzioni.
     */
    val available: Boolean get() = when (this) {
        WAV, MP3 -> true
        AAC -> hasEncoder("audio/mp4a-latm")
        OPUS -> hasEncoder("audio/opus")
        // AMR non più proposti: restano solo per le vecchie registrazioni; chi li aveva scelti passa ad AAC
        AMR_NB, AMR_WB -> false
    }

    companion object {
        fun of(id: Int) = entries.firstOrNull { it.id == id } ?: AAC

        private val encoders: Set<String> by lazy {
            runCatching {
                android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { it.isEncoder }.flatMap { it.supportedTypes.asList() }.map { it.lowercase() }.toSet()
            }.getOrDefault(emptySet())
        }

        /** Se l'elenco non è leggibile si presume che l'encoder ci sia (comportamento di prima). */
        private fun hasEncoder(mime: String) = encoders.isEmpty() || mime in encoders
    }
}

/** Impostazioni locali (nessuna sincronizzazione, nessun backup). */
class Prefs(private val ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = p.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = p.edit().putBoolean(key, v).apply()
    private fun int(key: String, def: Int) = p.getInt(key, def)
    private fun setInt(key: String, v: Int) = p.edit().putInt(key, v).apply()
    private fun str(key: String, def: String) = p.getString(key, def) ?: def
    private fun setStr(key: String, v: String) = p.edit().putString(key, v).apply()

    // --- Visualizzazione ---
    /** 0 sistema, 1 chiaro, 2 scuro */
    var theme get() = int("theme", 0); set(v) = setInt("theme", v)
    /** Colore d'accento: 0 predefinito, 1 colore di sistema, altrimenti il colore (ARGB). */
    var accent get() = int("accent", Accent.DEFAULT); set(v) = setInt("accent", v)
    /** true = ordina per cognome */
    var sortByLastName get() = bool("sort_last", false); set(v) = setBool("sort_last", v)
    /** true = mostra "Cognome, Nome" */
    var nameLastFirst get() = bool("name_last_first", false); set(v) = setBool("name_last_first", v)

    // --- Blocco app (spento di default) ---
    var lockMode get() = int("lock_mode", AppLock.OFF); set(v) = setInt("lock_mode", v)
    var lockTimeoutSec get() = int("lock_timeout", 30); set(v) = setInt("lock_timeout", v)
    var lockPinHash get() = str("lock_pin", ""); set(v) = setStr("lock_pin", v)

    // --- Privacy dello schermo ---
    /** Blocca screenshot, registrazioni dello schermo e anteprima nelle app recenti (spento di default). */
    var blockScreenshots get() = bool("no_screenshots", false); set(v) = setBool("no_screenshots", v)
    /** Sulla schermata di blocco le notifiche non mostrano nomi e numeri (attivo di default). */
    var discreetLock get() = bool("discreet_lock", true); set(v) = setBool("discreet_lock", v)

    // --- Non disturbare programmato (spento di default) ---
    var dndOn get() = bool("dnd_on", false); set(v) = setBool("dnd_on", v)
    /** Minuti dalla mezzanotte. */
    var dndFrom get() = int("dnd_from", 22 * 60); set(v) = setInt("dnd_from", v)
    var dndTo get() = int("dnd_to", 7 * 60); set(v) = setInt("dnd_to", v)
    /** Giorni attivi come bit: 1 = lunedì … 64 = domenica (giorno in cui inizia la fascia). */
    var dndDays get() = int("dnd_days", 127); set(v) = setInt("dnd_days", v)
    /** Chi squilla lo stesso: 0 nessuno, 1 preferiti, 2 tutti i contatti. */
    var dndAllow get() = int("dnd_allow", 1); set(v) = setInt("dnd_allow", v)
    /** Chi richiama entro 15 minuti squilla (probabile urgenza). */
    var dndRepeat get() = bool("dnd_repeat", true); set(v) = setBool("dnd_repeat", v)

    // --- Suoni ---
    var dialpadTones get() = bool("dialpad_tones", false); set(v) = setBool("dialpad_tones", v)
    var dialpadHaptics get() = bool("dialpad_haptics", true); set(v) = setBool("dialpad_haptics", v)
    var longDtmf get() = bool("long_dtmf", false); set(v) = setBool("long_dtmf", v)

    // --- Risposte rapide ---
    fun quickResponses(): List<String> = (0 until 4).map { str("qr_$it", DEFAULT_QR[it]) }
    fun setQuickResponse(i: Int, v: String) = setStr("qr_$i", v)

    // --- Chiamata in arrivo ---
    /** 0 scorrimento verticale, 1 orizzontale (predefinito), 2 pulsanti */
    var answerStyle get() = int("answer_style2", 1); set(v) = setInt("answer_style", v)

    // --- Account di chiamata ---
    /** "" = chiedi ogni volta, altrimenti PhoneAccountHandle serializzato */
    var callAccount get() = str("call_account", ""); set(v) = setStr("call_account", v)

    // --- Filtro spam ---
    var spamEnabled get() = bool("spam_on", true); set(v) = setBool("spam_on", v)
    var blockHidden get() = bool("spam_hidden", false); set(v) = setBool("spam_hidden", v)
    /** Numeri non in rubrica: 0 squillano, 1 silenziati (restano nei Recenti), 2 bloccati. */
    var unknownMode get() = int("spam_unknown_mode", if (bool("spam_unknown", false)) 2 else 0); set(v) = setInt("spam_unknown_mode", v)
    /** Call center italiani: prefissi 0843 (sondaggi) e 0844 (telemarketing), bloccati di default. */
    var blockTelemarketing get() = bool("spam_callcenter", true); set(v) = setBool("spam_callcenter", v)
    var blockForeign get() = bool("spam_foreign", false); set(v) = setBool("spam_foreign", v)
    /** Paesi esteri che passano anche con "Blocca numeri esteri": codici ISO separati da virgola. */
    var foreignAllowed: Set<String>
        get() = str("spam_foreign_allow", "").split(',').filter { it.length == 2 }.toSet()
        set(v) = setStr("spam_foreign_allow", v.sorted().joinToString(","))
    /** Prefissi (senza +) dei paesi esteri consentiti, per il filtro in Rust. */
    val foreignAllowedCodes get() = foreignAllowed.mapNotNull { Country.codeOf(it) }.distinct().joinToString(",")
    /** I numeri in rubrica passano sempre, prima di qualunque regola o lista (attivo di default). */
    var neverBlockContacts get() = bool("spam_contacts_pass", true); set(v) = setBool("spam_contacts_pass", v)
    /** 0 rifiuta, 1 silenzia, 2 solo segnala ("Sospetto spam") */
    var spamAction get() = int("spam_action", 0); set(v) = setInt("spam_action", v)
    var spamSkipLog get() = bool("spam_skip_log", false); set(v) = setBool("spam_skip_log", v)
    var spamNotify get() = bool("spam_notify", true); set(v) = setBool("spam_notify", v)
    var spamList get() = str("spam_list", DEFAULT_SPAM); set(v) = setStr("spam_list", v)
    var spamAllow get() = str("spam_allow", ""); set(v) = setStr("spam_allow", v)
    /** Blocchi a tempo: una riga "scadenza in ms<TAB>numero" per ogni numero da sbloccare da solo. */
    var blockedUntil get() = str("blocked_until", ""); set(v) = setStr("blocked_until", v)
    /** Chiede conferma prima di chiamare un numero italiano a sovrapprezzo. */
    var premiumWarn get() = bool("premium_warn", true); set(v) = setBool("premium_warn", v)
    /** Mostra il nome delle attività (database OpenStreetMap incluso). */
    var businessIds get() = bool("business_ids", true); set(v) = setBool("business_ids", v)
    /** Durata delle chiamate nell'elenco dei Recenti (spenta di default). */
    /** Animazioni: 0 complete, 1 limitate (predefinito), 2 disattivate. */
    /** Lingua dell'interfaccia (codice), vuoto = quella del telefono. */
    var language get() = str("language", ""); set(v) = setStr("language", v)
    var animations get() = int("animations", 1); set(v) { setInt("animations", v); Anim.level = v }
    var showCallDuration get() = bool("show_call_duration", false); set(v) = setBool("show_call_duration", v)
    /** Giorni dopo cui le chiamate si eliminano dal registro, 0 = mai (spento di default). */
    var callRetentionDays get() = int("calls_retention", 0); set(v) = setInt("calls_retention", v)
    var flagSpoofed get() = bool("spam_spoofed", true); set(v) = setBool("spam_spoofed", v)
    var flagRiskyPrefixes get() = bool("spam_risky", false); set(v) = setBool("spam_risky", v)
    var riskyPrefixes get() = str("spam_risky_list", DEFAULT_RISKY); set(v) = setStr("spam_risky_list", v)
    /** Paese scelto a mano (codice ISO); vuoto = automatico dalla SIM. */
    var country get() = str("country", ""); set(v) = setStr("country", v)
    /** Ultimo paese rilevato dalla SIM, usato se la SIM manca. */
    var lastAutoCountry get() = str("country_auto", "it"); set(v) = setStr("country_auto", v)
    /** Prefisso internazionale in uso (senza +): dal paese scelto o dalla SIM. */
    val countryCode get() = Country.code(ctx)

    // --- Registrazione ---
    var autoRecord get() = bool("auto_record2", false); set(v) = setBool("auto_record2", v)
    var autoSpeaker get() = bool("auto_speaker2", false); set(v) = setBool("auto_speaker2", v)
    var mode: RecMode
        get() = runCatching { RecMode.valueOf(str("mode", "AUTO")) }.getOrDefault(RecMode.AUTO)
        set(v) = setStr("mode", v.name)
    /** Preset AAudio in modalità stock: 0 riconoscimento vocale, 1 comunicazione, 2 non elaborato, 3 generico. */
    var preset get() = int("preset", 0); set(v) = setInt("preset", v)
    /** Formato scelto; se su questo telefono non è disponibile si registra in AAC, poi MP3. */
    var format: RecFormat
        get() = RecFormat.of(int("rec_format", RecFormat.AAC.id)).takeIf { it.available }
            ?: if (RecFormat.AAC.available) RecFormat.AAC else RecFormat.MP3
        set(v) = setInt("rec_format", v.id)
    var sampleRate get() = int("rec_rate", 16000); set(v) = setInt("rec_rate", v)
    var bitrateKbps get() = int("rec_kbps_${format.id}", format.defBitrate); set(v) = setInt("rec_kbps_${format.id}", v)
    /** MP3: 0 migliore … 9 peggiore */
    var mp3Quality get() = int("mp3_q", 5); set(v) = setInt("mp3_q", v)
    var stereo get() = bool("rec_stereo", false); set(v) = setBool("rec_stereo", v)
    var encrypt get() = bool("rec_encrypt", true); set(v) = setBool("rec_encrypt", v)
    var unlockToPlay get() = bool("rec_unlock", false); set(v) = setBool("rec_unlock", v)
    /** Passo della procedura guidata del connettore (0 prova, 1 sblocca, 2 attiva). */
    var connectorStep get() = int("connector_step", 0); set(v) = setInt("connector_step", v)
    var lastDiag get() = str("rec_diag", ""); set(v) = setStr("rec_diag", v)
    /** Diagnostica dettagliata della registrazione (spenta di serie): solo dati tecnici, nessun dato personale. */
    var diagDetail get() = bool("diag_detail", false); set(v) = setBool("diag_detail", v)
    var batteryAsked get() = bool("battery_asked", false); set(v) = setBool("battery_asked", v)
    var connectorHintShown get() = bool("connector_hint", false); set(v) = setBool("connector_hint", v)
    /** giorni dopo cui eliminare le registrazioni, 0 = mai */
    var retentionDays get() = int("rec_retention", 0); set(v) = setInt("rec_retention", v)

    companion object {
        val DEFAULT_QR get() = listOf(
            tr("Non posso parlare ora. Che succede?"),
            tr("Ti richiamo subito."),
            tr("Ti richiamo più tardi."),
            tr("Non posso parlare ora. Mi chiami più tardi?"),
        )
        /** Prefissi spesso usati per le chiamate "squillo e riattacca" (modificabile). */
        val DEFAULT_RISKY get() = tr("# Uno per riga, modificabile\n+216*   # Tunisia\n+225*   # Costa d'Avorio\n+233*   # Ghana\n+234*   # Nigeria\n+269*   # Comore\n+373*   # Moldavia\n+882*   # reti internazionali\n+883*   # reti internazionali\n")
        val DEFAULT_SPAM get() = tr("# Uno schema per riga. * = qualsiasi seguito, ? = una cifra\n+39899*   # numeri a sovrapprezzo\n+39895*\n+39892*\n+39893*\n+39894*\n")

        /** true se l'app è installata come privilegiata (modulo Magisk / ROM custom). */
        fun canCaptureCallAudio(ctx: Context): Boolean =
            ctx.checkSelfPermission("android.permission.CAPTURE_AUDIO_OUTPUT") ==
                PackageManager.PERMISSION_GRANTED

        fun isPrivileged(ctx: Context): Boolean =
            ctx.checkSelfPermission("android.permission.MODIFY_PHONE_STATE") == PackageManager.PERMISSION_GRANTED

        fun effectiveMode(ctx: Context): RecMode = when (Prefs(ctx).mode) {
            RecMode.STOCK -> RecMode.STOCK
            RecMode.ROOT, RecMode.AUTO -> if (canCaptureCallAudio(ctx)) RecMode.ROOT else RecMode.STOCK
        }
    }
}

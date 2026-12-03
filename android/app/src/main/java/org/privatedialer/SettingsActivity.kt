package org.privatedialer

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Impostazioni sul modello del dialer AOSP. Una sola activity: ogni pagina
 * è indicata dall'extra "page" e costruita da codice.
 */
class SettingsActivity : BaseActivity() {

    private lateinit var body: LinearLayout
    private lateinit var prefs: Prefs
    /** true se l'utente è uscito per seguire un passo della procedura del connettore. */
    private var guideReturn = false
    private val page by lazy { intent.getStringExtra(EXTRA_PAGE) ?: "main" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        body = vbox().apply {
            background = roundRect(pal.card, dpf(26f))
            clipToOutline = true
            setPadding(0, dp(8), 0, dp(8))
        }
        val back = icon(R.drawable.ic_arrow_back, pal.text).apply {
            contentDescription = "Indietro"
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple(pal.ripple, null, oval(0xFFFFFFFF.toInt()))
            setOnClickListener { finish() }
        }
        val toolbar = hbox(back, text(TITLES[page] ?: "Impostazioni", 24f, pal.text).apply {
            setPadding(dp(12), 0, 0, 0)
        }).apply { setPadding(dp(4), dp(24), dp(16), dp(16)) }
        val scroll = ScrollView(this).apply {
            addView(body, android.widget.FrameLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(12), 0, dp(12), dp(16)) })
        }
        setContentView(vbox(toolbar, scroll).apply {
            (getChildAt(1).layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f }
        })
    }

    override fun onResume() {
        super.onResume()
        build()
        if (guideReturn && page == "recording") connectorHelp(RecorderConnector.isEnabled(this))
    }

    private fun build() {
        body.removeAllViews()
        when (page) {
            "display" -> display()
            "calls" -> calls()
            "quick" -> quick()
            "network" -> network()
            "recording" -> recording()
            "security" -> security()
            "blocked" -> blocked()
            "spam" -> spam()
            "about" -> about()
            else -> main()
        }
    }

    // ---------- elementi ----------

    private fun header(t: String) {
        body.addView(text(t, 14f, pal.primary, medium = true).apply { setPadding(dp(72), dp(24), dp(16), dp(8)) })
    }

    private fun note(t: String) {
        body.addView(text(t, 14f, pal.textSecondary).apply { setPadding(dp(72), dp(8), dp(16), dp(12)) })
    }

    private fun row(title: String, summary: String? = null, iconRes: Int? = null, onClick: (() -> Unit)?) {
        val col = vbox(text(title, 16f, pal.text)).apply {
            if (!summary.isNullOrEmpty()) addView(text(summary, 14f, pal.textSecondary))
        }
        val r = hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val ic = if (iconRes != null) icon(iconRes, pal.textSecondary) else View(this@SettingsActivity)
            addView(ic, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(32) })
            addView(col, lp(0, WRAP, 1f))
            if (onClick != null) {
                background = ripple(pal.ripple, null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
                setOnClickListener { onClick() }
            } else alpha = 0.6f
        }
        body.addView(r)
    }

    private fun switchRow(title: String, summary: String?, get: () -> Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) {
        val sw = Switch(this).apply {
            isChecked = get(); isEnabled = enabled; isClickable = false
            // colori espliciti: in modalità notte acceso e spento devono distinguersi bene
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            val thumbOff = if (pal.dark) 0xFF9A9AA0.toInt() else 0xFFFFFFFF.toInt()
            val trackOff = if (pal.dark) 0xFF3A3A3E.toInt() else 0xFFC7C7CC.toInt()
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(pal.primary, thumbOff))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf((pal.primary and 0x00FFFFFF) or 0x80000000.toInt(), trackOff))
        }
        val col = vbox(text(title, 16f, pal.text)).apply {
            if (!summary.isNullOrEmpty()) addView(text(summary, 14f, pal.textSecondary))
        }
        body.addView(hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(72), dp(12), dp(16), dp(12))
            addView(col, lp(0, WRAP, 1f))
            addView(sw)
            alpha = if (enabled) 1f else 0.5f
            if (enabled) {
                background = ripple(pal.ripple, null, android.graphics.drawable.ColorDrawable(0xFFFFFFFF.toInt()))
                setOnClickListener { sw.isChecked = !sw.isChecked; set(sw.isChecked); build() }
            }
        })
    }

    private fun <T> choice(title: String, options: List<Pair<T, String>>, current: T, set: (T) -> Unit) {
        val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        row(title, options.getOrNull(idx)?.second, null) {
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), idx) { d, i ->
                    set(options[i].first); d.dismiss(); build()
                }.setNegativeButton("Annulla", null).show()
        }
    }

    private fun editText(title: String, current: String, multiline: Boolean, hint: String = "", save: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            this.hint = hint
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 5
                gravity = Gravity.TOP
            }
        }
        AlertDialog.Builder(this).setTitle(title)
            .setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input, lp()) })
            .setPositiveButton("Salva") { _, _ -> save(input.text.toString()); build() }
            .setNegativeButton("Annulla", null).show()
    }

    private fun open(p: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, p))

    // ---------- pagine ----------

    /** Sei sezioni, ognuna con la sua icona e lo stato attuale sotto il titolo. */
    private fun main() {
        val theme = listOf("tema di sistema", "tema chiaro", "tema scuro").getOrElse(prefs.theme) { "tema di sistema" }
        val anim = listOf("animazioni complete", "animazioni limitate", "animazioni disattivate").getOrElse(prefs.animations) { "" }
        row("Aspetto", "${theme.replaceFirstChar { it.uppercase() }} · $anim", R.drawable.ic_palette) { open("display") }
        val answer = listOf("scorri in verticale", "scorri in orizzontale", "pulsanti").getOrElse(prefs.answerStyle) { "" }
        row("Chiamate", "Risposta: $answer · risposte rapide, suoni, segreteria", R.drawable.ic_call) { open("calls") }
        row("Rete e SIM", "Account, VoLTE, chiamate Wi-Fi, deviazioni", R.drawable.ic_signal) { open("network") }
        row(
            "Registrazione",
            (if (prefs.autoRecord) "Automatica" else "Manuale") + " · ${prefs.format.label} · " + if (prefs.encrypt) "cifrate" else "in chiaro",
            R.drawable.ic_mic,
        ) { open("recording") }
        row(
            "Sicurezza e privacy",
            "Spam: " + (if (prefs.spamEnabled) "attivo" else "spento") + " · Blocco app: " + (if (prefs.lockMode == AppLock.OFF) "spento" else "attivo"),
            R.drawable.ic_shield,
        ) { open("security") }
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        row("Informazioni", "Versione $v · licenze, batteria", R.drawable.ic_info) { open("about") }
    }

    private fun display() {
        header("Tema e animazioni")
        choice("Tema", listOf(0 to "Predefinito di sistema", 1 to "Chiaro", 2 to "Scuro"), prefs.theme) {
            prefs.theme = it; recreate()
        }
        choice("Animazioni", listOf(0 to "Complete", 1 to "Limitate (più reattiva)", 2 to "Disattivate (massima reattività)"), prefs.animations) {
            prefs.animations = it; recreate()
        }
        header("Contatti e Recenti")
        choice("Ordina per", listOf(false to "Nome", true to "Cognome"), prefs.sortByLastName) { prefs.sortByLastName = it }
        choice("Formato nome", listOf(false to "Prima il nome", true to "Prima il cognome"), prefs.nameLastFirst) { prefs.nameLastFirst = it }
        switchRow("Durata delle chiamate nei Recenti", "Mostra quanto è durata ogni chiamata nell'elenco", { prefs.showCallDuration }) { prefs.showCallDuration = it }
    }

    private fun quick() {
        note("Messaggi inviati quando rifiuti una chiamata con \"Messaggio\". Li invia l'app SMS predefinita.")
        prefs.quickResponses().forEachIndexed { i, r ->
            row(r, null, R.drawable.ic_message) { editText("Risposta rapida", r, false) { prefs.setQuickResponse(i, it) } }
        }
        row("Ripristina predefinite", null) { Prefs.DEFAULT_QR.forEachIndexed { i, s -> prefs.setQuickResponse(i, s) }; build() }
    }

    /** Chiamate: risposta, messaggi, suoni del tastierino, segreteria. */
    private fun calls() {
        header("Risposta")
        choice(
            "Come rispondere",
            listOf(
                0 to "Scorri in verticale (su rispondi, giù rifiuta)",
                1 to "Scorri in orizzontale (destra rispondi, sinistra rifiuta)",
                2 to "Pulsanti (tocca Rispondi o Rifiuta)",
            ),
            prefs.answerStyle,
        ) { prefs.answerStyle = it }
        val qr = prefs.quickResponses()
        row("Risposte rapide", "${qr.size} messaggi per rifiutare con un SMS", R.drawable.ic_message) { open("quick") }

        header("Suoni e tastierino")
        row("Suoneria e vibrazione del telefono", "Si cambiano nelle impostazioni audio di sistema", R.drawable.ic_volume_up) { Telephony.openSounds(this) }
        note("La suoneria di un singolo contatto si sceglie tenendo premuto il contatto › Card di chiamata e suoneria.")
        switchRow("Toni del tastierino", "Suono alla pressione dei tasti (disattivato per discrezione)", { prefs.dialpadTones }) { prefs.dialpadTones = it }
        switchRow("Vibrazione del tastierino", null, { prefs.dialpadHaptics }) { prefs.dialpadHaptics = it }
        choice("Durata toni DTMF in chiamata", listOf(false to "Normale", true to "Lunghi (finché tieni premuto)"), prefs.longDtmf) { prefs.longDtmf = it }

        header("Segreteria")
        row("Segreteria", Telephony.voicemailNumber(this), R.drawable.ic_voicemail) { Telephony.openVoicemail(this) }
    }

    /** Rete e SIM: account, VoIP, VoLTE, Wi-Fi, operatore, accessibilità di sistema. */
    private fun network() {
        header("Account di chiamata")
        val accounts = Telephony.accounts(this)
        val opts = listOf("" to "Chiedi ogni volta") + accounts.map { Telephony.serialize(it.handle) to it.label }
        choice("Effettua chiamate con", opts, prefs.callAccount) { prefs.callAccount = it }
        accounts.forEach { a ->
            row(a.label, if (a.isSim) "SIM" else "VoIP / app esterna", R.drawable.ic_call, null)
        }
        row("Gestisci account di chiamata", "Attiva o disattiva SIM e account VoIP") { Telephony.openCallingAccounts(this) }

        header("VoIP")
        note(
            "Il dialer non ha accesso a Internet. Per le chiamate VoIP/SIP installa un'app open source " +
                "che si registra come account di chiamata di Android (per esempio Linphone o Baresip): " +
                "comparirà qui sopra e potrai sceglierla per chiamare. Le sue chiamate in arrivo appariranno in questo dialer."
        )

        header("Rete")
        val privileged = Prefs.isPrivileged(this)
        val volte = Telephony.volteEnabled()
        if (privileged && volte != null) {
            switchRow("Chiamate LTE avanzate (VoLTE)", "Migliore qualità audio e dati durante le chiamate", { volte }) {
                if (!Telephony.setVolte(it)) Toast.makeText(this, "Il telefono non permette di cambiarlo da qui", Toast.LENGTH_LONG).show()
            }
        } else {
            row("Chiamate LTE avanzate (VoLTE)", stateText(volte) + " · apre le impostazioni di rete") { Telephony.openMobileNetwork(this) }
        }
        val wfc = Telephony.wifiCallingEnabled()
        if (privileged && wfc != null) {
            switchRow("Chiamate Wi-Fi", "Chiama tramite Wi-Fi quando la rete mobile è debole", { wfc }) {
                if (!Telephony.setWifiCalling(it)) Toast.makeText(this, "Il telefono non permette di cambiarlo da qui", Toast.LENGTH_LONG).show()
            }
        } else {
            row("Chiamate Wi-Fi", stateText(wfc) + " · apre le impostazioni di sistema") { Telephony.openWifiCalling(this) }
        }
        if (!privileged) note("Con il modulo Magisk (modalità root) VoLTE e chiamate Wi-Fi si attivano direttamente da qui.")
        row("Rete mobile", "Modalità di rete preferita, roaming") { Telephony.openMobileNetwork(this) }

        header("Operatore")
        row("Deviazione, avviso di chiamata, ID chiamante", "Impostazioni di chiamata dell'operatore") { Telephony.openCarrierCallSettings(this) }

        header("Accessibilità")
        row("TTY e apparecchi acustici", "Impostazioni di sistema per l'accessibilità delle chiamate") { Telephony.openAccessibility(this) }
    }

    /** Sicurezza e privacy: filtro spam e ID chiamante, numeri bloccati, blocco dell'app. */
    private fun security() {
        header("Chiamate indesiderate")
        val lists = SpamLists.all(this).count { it.enabled }
        row(
            "Filtro spam e ID chiamante",
            (if (prefs.spamEnabled) "Attivo" else "Disattivato") + (if (lists > 0) " · $lists liste" else "") +
                (if (prefs.businessIds) " · riconosce le attività" else ""),
            R.drawable.ic_shield,
        ) { open("spam") }
        val blocked = if (Blocked.available(this)) Blocked.list(this).size else -1
        row(
            "Numeri bloccati",
            if (blocked < 0) "Disponibile quando il dialer è l'app Telefono predefinita" else if (blocked == 1) "1 numero" else "$blocked numeri",
            R.drawable.ic_block,
        ) { open("blocked") }

        header("Blocco app")
        lock()
    }

    private fun stateText(v: Boolean?) = when (v) { true -> "Attive"; false -> "Disattivate"; null -> "Stato non leggibile" }

    private fun blocked() {
        if (!Blocked.available(this)) {
            note("Per gestire i numeri bloccati il dialer deve essere l'app Telefono predefinita.")
            return
        }
        note("Non riceverai chiamate né messaggi da questi numeri. L'elenco è quello di sistema, condiviso con l'app SMS.")
        row("Aggiungi un numero", null, R.drawable.ic_block) {
            editText("Blocca numero", "", false, "Numero di telefono") { if (it.isNotBlank()) Blocked.add(this, it.trim()) }
        }
        Blocked.list(this).forEach { e ->
            row(e.number, "Tocca per sbloccare", null) {
                AlertDialog.Builder(this).setMessage("Sbloccare ${e.number}?")
                    .setPositiveButton("Sblocca") { _, _ -> Blocked.remove(this, e.id); build() }
                    .setNegativeButton("Annulla", null).show()
            }
        }
    }

    private fun spam() {
        note("Il filtro funziona solo sul telefono: nessun numero viene inviato a servizi esterni.")
        switchRow("Filtra chiamate spam", null, { prefs.spamEnabled }) { prefs.spamEnabled = it }
        val on = prefs.spamEnabled
        header("ID chiamante")
        switchRow(
            "Riconosci le attività commerciali",
            if (BusinessDb.available(this)) "Nome di negozi e uffici da OpenStreetMap, cercato sul telefono"
            else "Database non incluso in questa versione",
            { prefs.businessIds },
        ) { prefs.businessIds = it }

        header("Regole")
        switchRow("Blocca numeri nascosti", "Chiamate con ID chiamante privato", { prefs.blockHidden }, on) { prefs.blockHidden = it }
        switchRow("Blocca numeri non in rubrica", "Passano solo i tuoi contatti", { prefs.blockUnknown }, on) { prefs.blockUnknown = it }
        switchRow("Blocca numeri esteri", "Numeri con prefisso diverso da +${prefs.countryCode}", { prefs.blockForeign }, on) { prefs.blockForeign = it }
        switchRow("Numeri falsificati", "Quando la verifica dell'operatore (STIR/SHAKEN) fallisce. Nessun dato esce dal telefono", { prefs.flagSpoofed }, on) { prefs.flagSpoofed = it }
        switchRow("Prefissi esteri a rischio", "Chiamate \"squillo e riattacca\" da paesi spesso usati per truffe", { prefs.flagRiskyPrefixes }, on) { prefs.flagRiskyPrefixes = it }
        if (prefs.flagRiskyPrefixes) row("Modifica prefissi a rischio", null) {
            editText("Prefissi a rischio (uno per riga)", prefs.riskyPrefixes, true) { prefs.riskyPrefixes = it }
        }
        row("Prefisso di casa", "+${prefs.countryCode}") {
            editText("Prefisso internazionale", prefs.countryCode, false, "39") { prefs.countryCode = it.trim().trimStart('+').ifEmpty { "39" } }
        }
        header("Liste antispam")
        val lists = SpamLists.all(this)
        if (lists.isEmpty()) note("Nessuna lista importata. Le liste sono file di testo che puoi scaricare o preparare tu.")
        val df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        lists.forEach { l ->
            val parts = mutableListOf(
                if (l.enabled) "${l.count} numeri" else "disattivata",
                if (l.updated > 0) "agg. " + df.format(java.util.Date(l.updated)) else "mai aggiornata",
            )
            if (l.auto) parts += "automatica"
            if (l.error != null) parts += "⚠ ${l.error}"
            row(l.name, parts.joinToString(" · "), R.drawable.ic_block) { listActions(l) }
        }
        row("Aggiungi lista da file", "File .txt o .csv, da questo telefono o da un'app di sincronizzazione", R.drawable.ic_add_call) {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/csv", "application/octet-stream"))
            runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ_LIST) }
                .onFailure { Toast.makeText(this, "Nessuna app per scegliere i file", Toast.LENGTH_LONG).show() }
        }
        row("Come preparare una lista", "Formato, esempi e aggiornamento automatico", R.drawable.ic_message) {
            AlertDialog.Builder(this).setTitle("Liste antispam").setMessage(SpamLists.FORMAT_HELP)
                .setPositiveButton("OK", null).show()
                .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        }
        if (lists.isNotEmpty()) row("Aggiorna tutte ora", null, R.drawable.ic_history) { refreshLists(lists) }

        header("Lista personale")
        val listCount = prefs.spamList.lines().count { it.substringBefore('#').isNotBlank() }
        row("Elenco personale", "$listCount schemi · es. +39899* blocca i numeri a sovrapprezzo") {
            editText("Elenco spam (uno per riga)", prefs.spamList, true) { prefs.spamList = it }
        }
        val allowCount = prefs.spamAllow.lines().count { it.substringBefore('#').isNotBlank() }
        row("Eccezioni", "$allowCount numeri sempre consentiti") {
            editText("Sempre consentiti (uno per riga)", prefs.spamAllow, true) { prefs.spamAllow = it }
        }
        header("Azione")
        choice("Cosa fare con lo spam", listOf(0 to "Rifiuta la chiamata", 1 to "Lascia squillare in silenzio, con \"Sospetto spam\"", 2 to "Fai squillare, mostrando \"Sospetto spam\""), prefs.spamAction) { prefs.spamAction = it }
        switchRow("Non registrare nella cronologia", "Le chiamate rifiutate non compaiono nei Recenti", { prefs.spamSkipLog }, on && prefs.spamAction == 0) { prefs.spamSkipLog = it }
        switchRow("Avvisa delle chiamate bloccate", "Notifica silenziosa", { prefs.spamNotify }, on && prefs.spamAction == 0) { prefs.spamNotify = it }
    }

    private fun recording() {
        val full = Prefs.canCaptureCallAudio(this)
        note(
            if (full) "App privilegiata: viene registrato l'audio completo della chiamata (modalità root)."
            else "Modalità stock: viene registrato il microfono. Per entrambe le voci installa il modulo Magisk o attiva il vivavoce."
        )
        if (!full) {
            val on = RecorderConnector.isEnabled(this)
            row(
                "Connettore di registrazione",
                if (on) "Attivo: il microfono non viene silenziato durante le chiamate"
                else "DISATTIVATO: senza connettore le registrazioni sono mute. Tocca per la procedura guidata",
                R.drawable.ic_record,
            ) { connectorHelp(on) }
        }
        if (RecordingService.lastPeak in 0 until RecordingService.SILENCE_PEAK) {
            note("⚠ L'ultima registrazione è risultata muta.")
        }
        if (prefs.lastDiag.isNotEmpty()) {
            row("Diagnosi ultima registrazione", prefs.lastDiag, null) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("diagnosi", prefs.lastDiag))
                Toast.makeText(this, "Diagnosi copiata", Toast.LENGTH_SHORT).show()
            }
        }
        switchRow("Registra automaticamente", "Tutte le chiamate, senza alcun segnale acustico", { prefs.autoRecord }) { prefs.autoRecord = it }
        choice(
            "Modalità", listOf(
                RecMode.AUTO to "Automatica (root se disponibile)",
                RecMode.STOCK to "Stock: microfono",
                RecMode.ROOT to "Root: audio della chiamata",
            ), prefs.mode,
        ) { if (it == RecMode.ROOT && !full) Toast.makeText(this, "Serve il modulo Magisk", Toast.LENGTH_LONG).show(); prefs.mode = it }
        switchRow("Vivavoce automatico (stock)", "Cattura anche la voce dell'altra persona", { prefs.autoSpeaker }) { prefs.autoSpeaker = it }
        choice(
            "Sorgente preferita (stock)",
            listOf(0 to "Riconoscimento vocale (consigliata)", 1 to "Comunicazione", 2 to "Non elaborato", 3 to "Generico"), prefs.preset,
        ) { prefs.preset = it }

        header("Formato e qualità")
        val f = prefs.format
        choice("Formato", RecFormat.entries.map { it to it.label }, f) {
            prefs.format = it
            if (prefs.sampleRate !in it.rates) prefs.sampleRate = it.rates.minByOrNull { r -> kotlin.math.abs(r - 16000) }!!
        }
        if (f.rates.size > 1) {
            choice("Frequenza di campionamento", f.rates.map { it to "%.1f kHz".format(it / 1000.0).replace(".0 ", " ") }, prefs.sampleRate) { prefs.sampleRate = it }
        } else {
            row("Frequenza di campionamento", "${f.rates[0] / 1000} kHz (fissa per questo formato)", null, null)
        }
        if (f.bitrates.isNotEmpty()) {
            val labels = f.bitrates.map { kb -> kb to (if (f == RecFormat.AMR_NB || f == RecFormat.AMR_WB) "%.2f kbps".format(f.bps(kb) / 1000.0) else "$kb kbps") }
            choice("Bitrate", labels, prefs.bitrateKbps) { prefs.bitrateKbps = it }
        }
        if (f == RecFormat.MP3) {
            choice("Qualità encoder MP3", (0..9).map { it to listOf("Massima", "Ottima", "Molto alta", "Alta", "Buona", "Standard", "Discreta", "Veloce", "Molto veloce", "Minima")[it] }, prefs.mp3Quality) { prefs.mp3Quality = it }
        }
        if (f != RecFormat.AMR_NB && f != RecFormat.AMR_WB) {
            switchRow("Stereo", "Solo modalità stock e microfoni stereo; raddoppia lo spazio", { prefs.stereo }) { prefs.stereo = it }
        }
        note(estimate())

        header("Crittografia")
        switchRow("Cifra le registrazioni", "XChaCha20-Poly1305 durante la registrazione; chiave nel chip sicuro del telefono", { prefs.encrypt }) {
            prefs.encrypt = it
            if (!it) Toast.makeText(this, "Le nuove registrazioni saranno file audio in chiaro", Toast.LENGTH_LONG).show()
        }
        switchRow("Chiedi lo sblocco per ascoltare", "PIN, sequenza o impronta prima di aprire una registrazione", { prefs.unlockToPlay }, prefs.encrypt) { prefs.unlockToPlay = it }
        row("Mostra chiave di decifratura (per PC)", "Per lo strumento dialer-decrypt") {
            Security.requireUnlock(this, "Mostra chiave") {
                AlertDialog.Builder(this)
                    .setTitle("Chiave registrazioni")
                    .setMessage("Chi possiede questa chiave può ascoltare tutte le registrazioni cifrate.\n\n" + KeyVault.exportHex(this))
                    .setPositiveButton("Chiudi", null)
                    .show()
                    .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
            }
        }

        header("Archivio")
        choice("Elimina automaticamente", listOf(0 to "Mai", 7 to "Dopo 7 giorni", 30 to "Dopo 30 giorni", 90 to "Dopo 90 giorni", 365 to "Dopo un anno"), prefs.retentionDays) {
            prefs.retentionDays = it; RecordingService.applyRetention(this)
        }
        row("Apri le registrazioni", null, R.drawable.ic_record) { startActivity(Intent(this, RecordingsActivity::class.java)) }
        note("Registrare una conversazione senza avvisare l'interlocutore può essere illegale in alcuni Paesi.")
    }

    /**
     * Procedura guidata del connettore. Da Android 13, per le app installate da file,
     * il sistema blocca l'interruttore ("Impostazioni con limitazioni") finché non si
     * consente dalla pagina Info app; quella voce compare solo dopo un primo tentativo.
     */
    private fun connectorHelp(on: Boolean) {
        guideReturn = false
        if (on) {
            AlertDialog.Builder(this)
                .setTitle("Connettore attivo")
                .setMessage(
                    "Il microfono non viene più silenziato durante le chiamate.\n\n" +
                        "Durante la chiamata tieni aperta la schermata di chiamata (anche a schermo spento va bene): " +
                        "se passi a un'altra app Android può silenziare di nuovo il microfono. " +
                        "La voce dell'altra persona si sente bene solo in vivavoce."
                )
                .setPositiveButton("OK", null)
                .setNeutralButton("Accessibilità") { _, _ -> RecorderConnector.openSettings(this) }
                .show()
            return
        }
        val restricted = android.os.Build.VERSION.SDK_INT >= 33
        val step = if (restricted) prefs.connectorStep else 2
        val intro = "Da Android 10 il microfono viene silenziato per le app durante una chiamata. " +
            "Il connettore toglie questo blocco: non legge lo schermo e non invia dati.\n\n"
        val (title, body, button, action) = when (step) {
            0 -> Quad(
                "Passo 1 di 3",
                intro + "Android blocca questa impostazione per le app installate da file, e per sbloccarla " +
                    "bisogna prima provare ad attivarla una volta.\n\n" +
                    "Tocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\". " +
                    "Comparirà \"Impostazioni con limitazioni\": premi OK e torna qui con il tasto Indietro.",
                "Apri Accessibilità",
            ) { prefs.connectorStep = 1; RecorderConnector.openSettings(this) }
            1 -> Quad(
                "Passo 2 di 3",
                "Ora sblocchiamo l'impostazione.\n\n" +
                    "1. Tocca \"Apri Info app\".\n" +
                    "2. Tocca il menu ⋮ in alto a destra.\n" +
                    "3. Scegli \"Consenti impostazioni con limitazioni\" e conferma con PIN o impronta.\n" +
                    "4. Torna qui con il tasto Indietro.\n\n" +
                    "Se il menu ⋮ non c'è, ripeti il passo 1.",
                "Apri Info app",
            ) { prefs.connectorStep = 2; RecorderConnector.openAppInfo(this) }
            else -> Quad(
                if (restricted) "Passo 3 di 3" else "Attiva il connettore",
                (if (restricted) "" else intro) +
                    "Tocca \"Apri Accessibilità\", poi \"Dialer Privato: registrazione chiamate\" e attiva l'interruttore.\n\n" +
                    "Se compare ancora \"Impostazioni con limitazioni\", torna al passo 2 con il pulsante \"Info app\".",
                "Apri Accessibilità",
            ) { RecorderConnector.openSettings(this) }
        }
        val d = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton(button) { _, _ -> guideReturn = true; action() }
            .setNegativeButton("Chiudi", null)
        if (restricted && step == 2) d.setNeutralButton("Info app") { _, _ ->
            prefs.connectorStep = 1; connectorHelp(false)
        }
        if (restricted && step == 1) d.setNeutralButton("Ripeti passo 1") { _, _ ->
            prefs.connectorStep = 0; connectorHelp(false)
        }
        d.show()
    }

    private data class Quad(val a: String, val b: String, val c: String, val d: () -> Unit)

    private fun listActions(l: SpamList) {
        val items = arrayOf(
            "Aggiorna ora",
            if (l.enabled) "Disattiva" else "Attiva",
            if (l.auto) "Aggiornamento automatico: disattiva" else "Aggiornamento automatico: attiva",
            "Elimina",
        )
        AlertDialog.Builder(this).setTitle(l.name).setItems(items) { _, i ->
            when (i) {
                0 -> refreshLists(listOf(l))
                1 -> { SpamLists.setEnabled(this, l.id, !l.enabled); build() }
                2 -> { SpamLists.setAuto(this, l.id, !l.auto); build() }
                3 -> AlertDialog.Builder(this).setMessage("Eliminare la lista \"${l.name}\"?")
                    .setPositiveButton("Elimina") { _, _ -> SpamLists.delete(this, l.id); build() }
                    .setNegativeButton("Annulla", null).show()
            }
        }.show()
    }

    private fun refreshLists(lists: List<SpamList>) {
        Thread {
            val res = lists.map { it.name to SpamLists.refreshOne(applicationContext, it) }
            runOnUiThread {
                val msg = res.joinToString("\n") { (n, c) -> if (c >= 0) "$n: $c numeri" else "$n: non aggiornata" }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                build()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_LIST || resultCode != RESULT_OK || uri == null) return
        Thread {
            val msg = runCatching { SpamLists.import(applicationContext, uri) }.getOrElse { "Importazione non riuscita: ${it.message}" }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); build() }
        }.start()
    }

    /** Risparmio energetico: l'app non deve essere fermata dal sistema durante chiamate e registrazioni. */
    private fun batteryRow() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val free = pm?.isIgnoringBatteryOptimizations(packageName) == true
        row(
            "Risparmio energetico",
            if (free) "Senza restrizioni: il sistema non ferma l'app"
            else "Ottimizzata: su alcuni telefoni il sistema può fermare registrazione e connettore. Tocca per sistemare",
            R.drawable.ic_history,
        ) {
            AlertDialog.Builder(this)
                .setTitle("Risparmio energetico")
                .setMessage(
                    "Le chiamate arrivano sempre: Android collega il dialer predefinito anche col telefono in standby. " +
                        "Alcuni produttori (Motorola, Samsung, Xiaomi…) però fermano le app in background in modo aggressivo, " +
                        "e questo può interrompere la registrazione o spegnere il connettore.\n\n" +
                        "Tocca \"Info app\", poi Batteria (o \"Utilizzo batteria app\") e scegli \"Senza restrizioni\".\n\n" +
                        "Su Samsung controlla anche Impostazioni > Assistenza dispositivo > Batteria > Limiti utilizzo in background: " +
                        "l'app non deve essere tra le \"App in sospensione\"."
                )
                .setPositiveButton(if (free) "Info app" else "Senza limitazioni") { _, _ ->
                    if (free) RecorderConnector.openAppInfo(this) else App.requestBatteryUnrestricted(this)
                }
                .setNegativeButton("Chiudi", null)
                .show()
        }
    }

    private fun lockLabel() = when (prefs.lockMode) {
        AppLock.SYSTEM -> "Impronta, volto o PIN del telefono"
        AppLock.PIN -> "PIN dell'app"
        AppLock.SWIPE -> "Scorrimento"
        else -> "Disattivato"
    }

    private fun lock() {
        note("Chiede di sbloccare il dialer quando lo apri. La schermata di chiamata non è mai bloccata: puoi sempre rispondere, e dal blocco puoi chiamare il 112.")
        choice(
            "Metodo di sblocco",
            listOf(
                AppLock.OFF to "Nessuno",
                AppLock.SYSTEM to "Impronta, volto o PIN del telefono",
                AppLock.PIN to "PIN dell'app",
                AppLock.SWIPE to "Scorrimento (contro le aperture accidentali)",
            ),
            prefs.lockMode,
        ) { m ->
            when (m) {
                AppLock.PIN -> askNewPin { prefs.lockMode = AppLock.PIN; AppLock.markUnlocked(); build() }
                AppLock.SYSTEM -> {
                    val km = getSystemService(android.app.KeyguardManager::class.java)
                    if (km?.isDeviceSecure != true) {
                        Toast.makeText(this, "Imposta prima un blocco schermo nel telefono", Toast.LENGTH_LONG).show()
                    } else Security.requireUnlock(this, "Conferma") { prefs.lockMode = m; AppLock.markUnlocked(); build() }
                }
                else -> { prefs.lockMode = m; AppLock.markUnlocked() }
            }
        }
        if (prefs.lockMode == AppLock.PIN) row("Cambia PIN", null) { askNewPin { build() } }
        val presets = listOf(0 to "Subito", 15 to "15 secondi", 30 to "30 secondi", 60 to "1 minuto", 300 to "5 minuti")
        val cur = prefs.lockTimeoutSec
        val custom = presets.none { it.first == cur }
        val opts = presets + (-1 to (if (custom) "Personalizzato: ${cur / 60} min" else "Personalizzato…"))
        choice("Blocca di nuovo dopo", opts, if (custom) -1 else cur) { v ->
            if (v >= 0) prefs.lockTimeoutSec = v
            else {
                val input = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    hint = "Minuti (1-1440)"
                    if (custom) setText((cur / 60).toString())
                }
                AlertDialog.Builder(this).setTitle("Tempo personalizzato")
                    .setView(vbox(input).apply { setPadding(dp(20), dp(8), dp(20), 0) })
                    .setPositiveButton("Salva") { _, _ ->
                        val m = input.text.toString().toIntOrNull()
                        if (m == null || m !in 1..1440) Toast.makeText(this, "Inserisci un numero di minuti tra 1 e 1440", Toast.LENGTH_LONG).show()
                        else { prefs.lockTimeoutSec = m * 60; build() }
                    }
                    .setNegativeButton("Annulla", null).show()
            }
        }
    }

    private fun askNewPin(onSet: () -> Unit) {
        fun field(h: String) = EditText(this).apply {
            hint = h
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val a = field("Nuovo PIN (almeno 4 cifre)")
        val b = field("Ripeti il PIN")
        AlertDialog.Builder(this).setTitle("PIN dell'app")
            .setView(vbox(a, b).apply { setPadding(dp(20), dp(8), dp(20), 0) })
            .setPositiveButton("Salva") { _, _ ->
                val p = a.text.toString()
                when {
                    p.length < 4 -> Toast.makeText(this, "Il PIN deve avere almeno 4 cifre", Toast.LENGTH_LONG).show()
                    p != b.text.toString() -> Toast.makeText(this, "I due PIN non coincidono", Toast.LENGTH_LONG).show()
                    else -> { AppLock.setPin(this, p); onSet() }
                }
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun estimate(): String {
        val f = prefs.format
        val ch = if (prefs.stereo && f != RecFormat.AMR_NB && f != RecFormat.AMR_WB) 2 else 1
        val bps = if (f == RecFormat.WAV) NativeCore.effectiveSampleRate(f.id, prefs.sampleRate) * 16 * ch else f.bps(prefs.bitrateKbps) * ch
        val mbPerHour = bps / 8.0 * 3600 / 1_000_000
        return "Spazio stimato: circa %.0f MB per ora di chiamata.".format(mbPerHour)
    }

    private fun about() {
        val v = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        header("Dialer Privato")
        row("Versione", "${v?.versionName} (build ${v?.longVersionCode})", R.drawable.ic_info, null)
        row("Progetto", "$PROJECT_URL\nCodice sorgente e versioni · si apre nel browser", R.drawable.ic_link) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://$PROJECT_URL"))) }
                .onFailure { Toast.makeText(this, "Nessun browser installato", Toast.LENGTH_LONG).show() }
        }
        row("Segnala un bug", "Apre nel browser un modulo già compilato con versione e telefono. Nulla viene inviato senza la tua conferma", R.drawable.ic_message) {
            val body = "**Cosa è successo**\n\n\n**Cosa ti aspettavi**\n\n\n**Come riprodurlo**\n1. \n\n" +
                "---\nApp: ${v?.versionName} (build ${v?.longVersionCode})\n" +
                "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
                "Telefono: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n"
            val uri = android.net.Uri.parse("https://$PROJECT_URL/issues/new").buildUpon()
                .appendQueryParameter("title", "Bug: ")
                .appendQueryParameter("body", body)
                .build()
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { Toast.makeText(this, "Nessun browser installato", Toast.LENGTH_LONG).show() }
        }
        header("Licenze e privacy")
        row("Licenza", "GNU GPL v3 o successiva. Software libero, senza alcuna garanzia.", null, null)
        row("Privacy", "Nessun permesso Internet, nessuna telemetria, nessun servizio Google. Tutto resta sul telefono.", null, null)
        row("Componenti", "Logica in Rust (dialer_core), encoder MP3 LAME (LGPL), encoder AAC/Opus/AMR di Android.", null, null)
        row("Dati attività", "Nomi e numeri delle attività © contributori OpenStreetMap, licenza ODbL (openstreetmap.org/copyright).", null, null)
        header("Batteria")
        batteryRow()
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val PROJECT_URL = "github.com/alessandrodpelle-maker/dialer-privato"
        private const val REQ_LIST = 7
        private val TITLES = mapOf(
            "main" to "Impostazioni", "display" to "Aspetto", "calls" to "Chiamate", "quick" to "Risposte rapide",
            "network" to "Rete e SIM", "recording" to "Registrazione", "security" to "Sicurezza e privacy",
            "blocked" to "Numeri bloccati", "spam" to "Filtro spam e ID chiamante", "about" to "Informazioni",
        )
    }
}

package org.privatedialer

import android.app.Notification
import android.app.NotificationManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager

/**
 * Filtro chiamate: Android lo collega al dialer predefinito per ogni chiamata.
 * La decisione è presa in Rust (spam.rs) con regole locali; nessun numero
 * lascia il telefono.
 */
class SpamScreeningService : CallScreeningService() {

    companion object {
        private const val TAG = "SpamScreening"
        const val V_SPOOFED = 10
        const val V_RISKY = 11

        fun reason(verdict: Int) = when (verdict) {
            1 -> tr("numero nascosto")
            2 -> tr("non in rubrica")
            3 -> tr("in elenco spam")
            4 -> tr("numero estero")
            5 -> tr("call center (0843/0844)")
            V_SPOOFED -> tr("numero falsificato (verifica dell'operatore fallita)")
            V_RISKY -> tr("prefisso estero a rischio")
            else -> "spam"
        }
    }

    override fun onScreenCall(details: Call.Details) {
        // qualunque errore: la chiamata passa (meglio uno spam in più che una chiamata persa)
        try {
            screen(details)
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "errore nel filtro", e)
            runCatching { respondToCall(details, CallResponse.Builder().build()) }
        }
    }

    private fun screen(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(details, allow); return
        }
        val prefs = Prefs(this)
        val number = details.handle?.schemeSpecificPart ?: ""
        val hidden = details.handlePresentation != TelecomManager.PRESENTATION_ALLOWED
        val inContacts = number.isNotEmpty() &&
            (Contacts.nameFor(this, number) != null || Data.snapshot?.contactFor(Data.key(number)) != null)
        // chiamata ammessa: squilla, oppure arriva senza suoneria se è attivo il non disturbare programmato
        val pass = if (Quiet.shouldSilence(this, number, inContacts)) CallResponse.Builder().setSilenceCall(true).build() else allow
        if (!prefs.spamEnabled) {
            respondToCall(details, pass); return
        }
        // contatti sempre ammessi: nessuna regola, lista o controllo li blocca
        if (inContacts && prefs.neverBlockContacts) {
            respondToCall(details, pass); return
        }
        var verdict = runCatching {
            NativeCore.spamVerdict(
                number, inContacts, hidden,
                prefs.blockHidden, prefs.unknownMode == 2, prefs.blockForeign, prefs.foreignAllowedCodes, prefs.blockTelemarketing,
                prefs.countryCode, prefs.spamList + "\n" + SpamLists.combined(this), prefs.spamAllow,
            )
        }.getOrDefault(0)
        val allowed = number.isNotEmpty() && prefs.spamAllow.lineSequence().map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }.any { runCatching { NativeCore.matchesPattern(it, number, prefs.countryCode) }.getOrDefault(false) }
        // verifica dell'operatore (STIR/SHAKEN): solo un esito "fallito" conta, "non verificato" è normale in Italia
        if (verdict == 0 && !allowed && prefs.flagSpoofed && android.os.Build.VERSION.SDK_INT >= 30 &&
            details.callerNumberVerificationStatus == android.telecom.Connection.VERIFICATION_STATUS_FAILED
        ) verdict = V_SPOOFED
        // prefissi esteri a rischio (chiamate "squillo e riattacca" verso numeri a pagamento)
        if (verdict == 0 && !allowed && !inContacts && prefs.flagRiskyPrefixes && number.isNotEmpty() &&
            prefs.riskyPrefixes.lineSequence().map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() && it.substringBefore(" ").trimEnd('*') != "+" + prefs.countryCode }
                .any { runCatching { NativeCore.matchesPattern(it, number, prefs.countryCode) }.getOrDefault(false) }
        ) verdict = V_RISKY
        if (verdict == 0) {
            // sconosciuto da silenziare: niente squillo, la chiamata resta nei Recenti
            if (prefs.unknownMode == 1 && !inContacts && !allowed) {
                if (number.isNotEmpty()) SpamFlags.mark(number, null)
                android.util.Log.i(TAG, "non in rubrica: silenzio")
                respondToCall(details, CallResponse.Builder().setSilenceCall(true).build())
                return
            }
            respondToCall(details, pass)
            runCatching { SpamLists.refreshDue(this) }
            return
        }
        val resp = CallResponse.Builder()
        when (prefs.spamAction) {
            1 -> resp.setSilenceCall(true)
            2 -> Unit // solo segnalazione: la chiamata squilla normalmente
            else -> resp.setDisallowCall(true).setRejectCall(true).setSkipNotification(true)
                .setSkipCallLog(prefs.spamSkipLog)
        }
        if (prefs.spamAction != 0) SpamFlags.mark(number, reason(verdict))
        // nel registro solo il tipo di verdetto e l'azione, mai il numero
        android.util.Log.i(TAG, "verdetto $verdict: " + when (prefs.spamAction) { 1 -> "silenzio"; 2 -> "segnala"; else -> "rifiuto" })
        respondToCall(details, resp.build())
        runCatching { SpamLists.refreshDue(this) }
        if (prefs.spamNotify && prefs.spamAction == 0) notifyBlocked(number.ifEmpty { tr("Numero privato") }, verdict, false)
    }

    private fun notifyBlocked(who: String, verdict: Int, silenced: Boolean) {
        val why = reason(verdict)
        val n = Notification.Builder(this, App.CH_SPAM)
            .setSmallIcon(R.drawable.ic_block)
            .setContentTitle(if (silenced) tr("Chiamata silenziata") else tr("Chiamata bloccata"))
            .setContentText("$who · $why")
            .setAutoCancel(true)
        if (Prefs(this).discreetLock) {
            // sulla schermata di blocco: niente numero né motivo
            n.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(
                Notification.Builder(this, App.CH_SPAM).setSmallIcon(R.drawable.ic_block)
                    .setContentTitle(if (silenced) tr("Chiamata silenziata") else tr("Chiamata bloccata")).build(),
            )
        }
        runCatching { getSystemService(NotificationManager::class.java)?.notify(who.hashCode(), n.build()) }
    }
}

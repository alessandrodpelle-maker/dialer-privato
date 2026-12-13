package org.privatedialer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.widget.Toast

/** Account di chiamata (SIM, VoIP di app esterne), avvio chiamate e funzioni di rete. */
object Telephony {
    data class Account(val handle: PhoneAccountHandle, val label: String, val isSim: Boolean)

    private fun telecom(ctx: Context) = ctx.getSystemService(TelecomManager::class.java)!!

    fun accounts(ctx: Context): List<Account> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val tm = telecom(ctx)
        return runCatching {
            tm.callCapablePhoneAccounts.mapNotNull { h ->
                val acc = tm.getPhoneAccount(h) ?: return@mapNotNull null
                val sim = acc.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)
                Account(h, acc.label?.toString() ?: h.id, sim)
            }
        }.getOrDefault(emptyList())
    }

    fun serialize(h: PhoneAccountHandle) = h.componentName.flattenToString() + "|" + h.id

    fun deserialize(s: String): PhoneAccountHandle? {
        val i = s.indexOf('|')
        if (i <= 0) return null
        val cn = ComponentName.unflattenFromString(s.substring(0, i)) ?: return null
        return PhoneAccountHandle(cn, s.substring(i + 1))
    }

    // ---- SIM preferita per numero (es. lavoro con una SIM, famiglia con l'altra) ----

    private fun simPrefs(ctx: Context) = ctx.getSharedPreferences("sim_pref", Context.MODE_PRIVATE)

    fun simFor(ctx: Context, number: String): PhoneAccountHandle? =
        Data.key(number).takeIf { it.isNotEmpty() }?.let { simPrefs(ctx).getString(it, null) }?.let { deserialize(it) }

    fun setSimFor(ctx: Context, number: String, h: PhoneAccountHandle?) {
        val k = Data.key(number).takeIf { it.isNotEmpty() } ?: return
        simPrefs(ctx).edit().apply { if (h == null) remove(k) else putString(k, serialize(h)) }.apply()
    }

    /** Scelta della SIM per un numero: "chiedi / predefinita" oppure una delle SIM. */
    fun pickSimFor(a: Activity, number: String) {
        val accounts = accounts(a)
        val cur = simFor(a, number)
        val labels = listOf(tr("Come da impostazioni")) + accounts.map { it.label }
        val idx = accounts.indexOfFirst { it.handle == cur } + 1
        AlertDialog.Builder(a).setTitle(tr("SIM preferita per {0}", number))
            .setSingleChoiceItems(labels.toTypedArray(), idx) { d, i ->
                setSimFor(a, number, if (i == 0) null else accounts[i - 1].handle); d.dismiss()
            }.setNegativeButton(tr("Annulla"), null).show()
    }

    /**
     * Chiama rispettando l'account preferito (o chiedendo, se ce n'è più d'uno).
     * Prima di un numero italiano a sovrapprezzo chiede conferma (si può spegnere nel Filtro spam).
     */
    fun placeCall(activity: Activity, raw: String) {
        val number = NativeCore.normalize(raw)
        if (number.isEmpty()) return
        val prefs = Prefs(activity)
        val premium = prefs.premiumWarn && runCatching { NativeCore.premiumRate(number, prefs.countryCode) }.getOrDefault(false)
        if (!premium) { placeCallNow(activity, number); return }
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(tr("Numero a pagamento"))
            .setMessage(tr("{0} è un numero a sovrapprezzo: la chiamata può costare fino a 1,50 € al minuto più lo scatto alla risposta.\n\nSe l'hai trovato in un SMS, in una segreteria o in una chiamata persa che non aspettavi, potrebbe essere una truffa.", number))
            .setPositiveButton(tr("Chiama lo stesso")) { _, _ -> placeCallNow(activity, number) }
            .setNegativeButton(tr("Annulla"), null)
            .show()
    }

    private fun placeCallNow(activity: Activity, number: String) {
        if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 9)
            return
        }
        val accounts = accounts(activity)
        // prima la SIM scelta per questo numero, poi quella generale; se non c'è più, si chiede
        val preferred = (simFor(activity, number) ?: deserialize(Prefs(activity).callAccount))?.takeIf { p -> accounts.any { it.handle == p } }
        when {
            preferred != null || accounts.size <= 1 -> doCall(activity, number, preferred)
            else -> AlertDialog.Builder(activity)
                .setTitle(tr("Chiama con"))
                .setItems(accounts.map { it.label }.toTypedArray()) { _, i -> doCall(activity, number, accounts[i].handle) }
                .show()
        }
    }

    private fun doCall(ctx: Context, number: String, account: PhoneAccountHandle?) {
        val extras = Bundle()
        if (account != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
        try {
            telecom(ctx).placeCall(Uri.fromParts("tel", number, null), extras)
        } catch (e: SecurityException) {
            Toast.makeText(ctx, tr("Permesso negato: {0}", e.message), Toast.LENGTH_LONG).show()
        }
    }

    fun callVoicemail(activity: Activity) {
        if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return
        runCatching { telecom(activity).placeCall(Uri.fromParts("voicemail", "", null), Bundle()) }
    }

    fun voicemailNumber(ctx: Context): String? = runCatching {
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        ctx.getSystemService(TelephonyManager::class.java)?.voiceMailNumber
    }.getOrNull()

    /** Apre la prima schermata di sistema disponibile tra quelle indicate. */
    fun openFirst(ctx: Context, vararg actions: String): Boolean {
        for (a in actions) {
            val i = Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (i.resolveActivity(ctx.packageManager) != null) {
                runCatching { ctx.startActivity(i) }.onSuccess { return true }
            }
        }
        Toast.makeText(ctx, tr("Impostazione non disponibile su questo telefono"), Toast.LENGTH_SHORT).show()
        return false
    }

    fun openCallingAccounts(ctx: Context) = openFirst(ctx, TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)
    fun openCarrierCallSettings(ctx: Context) = openFirst(ctx, TelecomManager.ACTION_SHOW_CALL_SETTINGS)
    fun openAccessibility(ctx: Context) = openFirst(ctx, TelecomManager.ACTION_SHOW_CALL_ACCESSIBILITY_SETTINGS)
    fun openVoicemail(ctx: Context) = openFirst(ctx, TelephonyManager.ACTION_CONFIGURE_VOICEMAIL)
    fun openSounds(ctx: Context) = openFirst(ctx, Settings.ACTION_SOUND_SETTINGS)
    fun openMobileNetwork(ctx: Context) =
        openFirst(ctx, Settings.ACTION_NETWORK_OPERATOR_SETTINGS, Settings.ACTION_DATA_ROAMING_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS)
    fun openWifiCalling(ctx: Context) =
        openFirst(ctx, "android.settings.WIFI_CALLING_SETTINGS", Settings.ACTION_NETWORK_OPERATOR_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS)

    // ---- VoLTE e chiamate Wi-Fi ----
    // Lettura: API pubblica (Android 11+) che richiede READ_PRECISE_PHONE_STATE.
    // Scrittura: API di sistema che richiede MODIFY_PHONE_STATE, concessa solo
    // all'app privilegiata (modulo Magisk). In modalità stock si apre la pagina di sistema.

    private fun imsManager(): Any? = runCatching {
        val subId = SubscriptionManager.getDefaultVoiceSubscriptionId()
        if (subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        val cls = Class.forName("android.telephony.ims.ImsMmTelManager")
        cls.getMethod("createForSubscriptionId", Int::class.javaPrimitiveType).invoke(null, subId)
    }.getOrNull()

    private fun imsGet(name: String): Boolean? = runCatching {
        val m = imsManager() ?: return null
        m.javaClass.getMethod(name).invoke(m) as Boolean
    }.getOrNull()

    private fun imsSet(name: String, on: Boolean): Boolean = runCatching {
        val m = imsManager() ?: return false
        m.javaClass.getMethod(name, Boolean::class.javaPrimitiveType).invoke(m, on)
        true
    }.getOrDefault(false)

    fun volteEnabled(): Boolean? = imsGet("isAdvancedCallingSettingEnabled")
    fun wifiCallingEnabled(): Boolean? = imsGet("isVoWiFiSettingEnabled")
    fun setVolte(on: Boolean) = imsSet("setAdvancedCallingSettingEnabled", on)
    fun setWifiCalling(on: Boolean) = imsSet("setVoWiFiSettingEnabled", on)
}

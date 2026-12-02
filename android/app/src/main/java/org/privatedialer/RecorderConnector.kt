package org.privatedialer

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * "Connettore" per la registrazione in modalità stock.
 *
 * Da Android 10 il sistema rende muto il microfono per le app normali durante una chiamata.
 * Le app con un servizio di accessibilità attivo sono esentate (sorgente "riconoscimento vocale"),
 * come fanno i registratori di chiamate noti. Questo servizio non legge lo schermo,
 * non riceve eventi utili e non invia nulla: serve solo a far riconoscere l'esenzione.
 */
class RecorderConnector : AccessibilityService() {

    override fun onServiceConnected() {
        connected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        super.onDestroy()
    }

    companion object {
        @Volatile var connected = false
            private set

        /** true se il connettore è attivato nelle impostazioni di accessibilità. */
        fun isEnabled(ctx: Context): Boolean {
            if (connected) return true
            val me = ComponentName(ctx, RecorderConnector::class.java)
            val list = runCatching {
                Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull() ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        fun openSettings(ctx: Context) {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

        /** Pagina "Informazioni app", da cui si consentono le impostazioni con restrizioni (Android 13+). */
        fun openAppInfo(ctx: Context) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
}

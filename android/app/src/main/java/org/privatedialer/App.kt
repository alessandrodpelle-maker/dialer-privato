package org.privatedialer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        val t0 = android.os.SystemClock.uptimeMillis()
        super.onCreate()
        if (runCatching { resources.getBoolean(R.bool.selftest) }.getOrDefault(false)) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectCustomSlowCalls().penaltyLog().build(),
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().penaltyLog().build(),
            )
        }
        CrashReporter.install(this)
        Anim.level = Prefs(this).animations
        AppLock.install(this)
        I18n.ensure(this)
        // avvio a freddo: i canali si ricreano solo al primo avvio o se è cambiata la lingua,
        // e la libreria Rust si carica in parallelo mentre si disegna la prima schermata
        val prefs = getSharedPreferences("startup", MODE_PRIVATE)
        if (prefs.getString("channels_lang", null) != I18n.lang) {
            createChannels(this)
            prefs.edit().putString("channels_lang", I18n.lang).apply()
        }
        Thread({
            runCatching { NativeCore.toString() }
            // blocchi a tempo scaduti mentre l'app era chiusa (per esempio dopo un riavvio)
            runCatching { Blocked.expire(this) }
        }, "core-preload").start()
        appInitMs = android.os.SystemClock.uptimeMillis() - t0
    }

    /** Android chiede memoria (o l'app è passata in background): liberiamo le cache. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            Avatars.clear()
            SpamLists.dropCache()
            BusinessDb.clearCache()
        }
    }

    companion object {
        /** Durata di App.onCreate, per la misura dell'avvio nei log (nessun dato personale). */
        @Volatile var appInitMs = 0L

        /** Canali di notifica; si ricreano dopo un cambio di lingua per aggiornarne i nomi. */
        fun createChannels(ctx: android.content.Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)!!
            // Canali senza suono: la suoneria la riproduce Telecom, la registrazione è muta.
            nm.createNotificationChannel(
                NotificationChannel(CH_INCOMING, tr("Chiamate in arrivo"), NotificationManager.IMPORTANCE_HIGH)
                    .apply { setSound(null, null); enableVibration(false) }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_SPAM, tr("Chiamate bloccate"), NotificationManager.IMPORTANCE_LOW)
                    .apply { setSound(null, null); enableVibration(false) }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_ONGOING, tr("Chiamata in corso"), NotificationManager.IMPORTANCE_LOW)
                    .apply { setSound(null, null); enableVibration(false); setShowBadge(false) }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_REC_WARN, tr("Avvisi registrazione"), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { setSound(null, null); enableVibration(false) }
            )
        }

        /** true se Android non applica le ottimizzazioni della batteria all'app. */
        fun batteryUnrestricted(ctx: android.content.Context) =
            ctx.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

        /** Finestra di sistema "Consentire sempre in esecuzione in background?" (un tocco). */
        @android.annotation.SuppressLint("BatteryLife")
        fun requestBatteryUnrestricted(ctx: android.content.Context) {
            runCatching {
                ctx.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:" + ctx.packageName)),
                )
            }.onFailure { RecorderConnector.openAppInfo(ctx) }
        }

        const val CH_REC_WARN = "rec_warn"
        const val CH_INCOMING = "incoming"
        const val CH_ONGOING = "ongoing"
        const val CH_SPAM = "spam"
    }
}

package org.privatedialer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        AppLock.install(this)
        val nm = getSystemService(NotificationManager::class.java)!!
        // Canali senza suono: la suoneria la riproduce Telecom, la registrazione è muta.
        nm.createNotificationChannel(
            NotificationChannel(CH_INCOMING, "Chiamate in arrivo", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null); enableVibration(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SPAM, "Chiamate bloccate", NotificationManager.IMPORTANCE_LOW)
                .apply { setSound(null, null); enableVibration(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "Chiamata in corso", NotificationManager.IMPORTANCE_LOW)
                .apply { setSound(null, null); enableVibration(false); setShowBadge(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REC_WARN, "Avvisi registrazione", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { setSound(null, null); enableVibration(false) }
        )
    }

    companion object {
        const val CH_REC_WARN = "rec_warn"
        const val CH_INCOMING = "incoming"
        const val CH_ONGOING = "ongoing"
        const val CH_SPAM = "spam"
    }
}

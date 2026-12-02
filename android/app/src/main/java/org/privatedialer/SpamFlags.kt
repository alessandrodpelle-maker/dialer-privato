package org.privatedialer

/**
 * Chiamate in arrivo segnalate dal filtro ma lasciate passare: la schermata di chiamata
 * mostra "Sospetto spam" con il motivo. Solo in memoria, dura pochi minuti.
 */
object SpamFlags {
    private class Flag(val number: String, val reason: String, val at: Long)
    private val flags = ArrayList<Flag>()

    @Synchronized fun mark(number: String, reason: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        flags.removeAll { now - it.at > 300_000 }
        flags += Flag(number, reason, now)
    }

    @Synchronized fun reasonFor(number: String): String? {
        val now = android.os.SystemClock.elapsedRealtime()
        return flags.lastOrNull { now - it.at < 300_000 && (it.number == number || runCatching { NativeCore.sameNumber(it.number, number) }.getOrDefault(false)) }?.reason
    }
}

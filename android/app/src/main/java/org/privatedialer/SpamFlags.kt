package org.privatedialer

/**
 * Chiamate in arrivo segnalate dal filtro ma lasciate passare: la schermata di chiamata
 * mostra "Sospetto spam" con il motivo. Solo in memoria, dura pochi minuti.
 */
object SpamFlags {
    /** reason null: chiamata solo silenziata (sconosciuto), non sospetta. */
    private class Flag(val number: String, val reason: String?, val at: Long)
    private val flags = ArrayList<Flag>()

    @Synchronized fun mark(number: String, reason: String?) {
        val now = android.os.SystemClock.elapsedRealtime()
        flags.removeAll { now - it.at > 300_000 }
        flags += Flag(number, reason, now)
    }

    @Synchronized fun reasonFor(number: String): String? = find(number)?.reason

    /** true se la chiamata è stata silenziata perché il numero non è in rubrica. */
    @Synchronized fun silenced(number: String): Boolean = find(number)?.let { it.reason == null } ?: false

    private fun find(number: String): Flag? {
        val now = android.os.SystemClock.elapsedRealtime()
        return flags.lastOrNull { now - it.at < 300_000 && (it.number == number || runCatching { NativeCore.sameNumber(it.number, number) }.getOrDefault(false)) }
    }
}

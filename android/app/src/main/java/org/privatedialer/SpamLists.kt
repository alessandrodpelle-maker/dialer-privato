package org.privatedialer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Una lista antispam importata da file. */
data class SpamList(
    val id: String,
    val name: String,
    val uri: String,
    val enabled: Boolean,
    val auto: Boolean,
    val updated: Long,
    val count: Int,
    val error: String?,
)

/**
 * Liste antispam esterne, senza Internet: l'utente sceglie un file (anche in una cartella
 * sincronizzata da un'altra app) e il dialer lo rilegge da solo una volta al giorno.
 * Il contenuto è copiato nella memoria privata dell'app, così il filtro funziona anche
 * se il file originale sparisce.
 */
object SpamLists {
    private const val TAG = "SpamLists"
    private const val MAX_BYTES = 20 * 1024 * 1024
    private const val AUTO_EVERY_MS = 24 * 3600_000L

    @Volatile private var cache: String? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, "spamlists").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("spamlists", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<SpamList> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("lists", "[]")) }.getOrElse { JSONArray() }
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SpamList(
                o.getString("id"), o.optString("name"), o.optString("uri"),
                o.optBoolean("enabled", true), o.optBoolean("auto", true),
                o.optLong("updated"), o.optInt("count"), o.optString("error").ifEmpty { null },
            )
        }
    }

    private fun save(ctx: Context, lists: List<SpamList>) {
        val arr = JSONArray()
        lists.forEach { l ->
            arr.put(
                JSONObject().put("id", l.id).put("name", l.name).put("uri", l.uri)
                    .put("enabled", l.enabled).put("auto", l.auto).put("updated", l.updated)
                    .put("count", l.count).put("error", l.error ?: ""),
            )
        }
        prefs(ctx).edit().putString("lists", arr.toString()).apply()
        cache = null
    }

    private fun update(ctx: Context, id: String, f: (SpamList) -> SpamList?) {
        save(ctx, all(ctx).mapNotNull { if (it.id == id) f(it) else it })
    }

    fun dropCache() { cache = null }

    /** Tutte le voci delle liste attive, da passare al filtro in Rust. */
    fun combined(ctx: Context): String {
        cache?.let { return it }
        val text = all(ctx).filter { it.enabled }.joinToString("\n") { l ->
            runCatching { File(dir(ctx), l.id + ".txt").readText() }.getOrDefault("")
        }
        cache = text
        return text
    }

    /** Importa un file scelto dall'utente. Restituisce un messaggio per l'utente. */
    fun import(ctx: Context, uri: Uri): String {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "Lista"
        val id = "l" + System.currentTimeMillis()
        val list = SpamList(id, name.substringBeforeLast('.'), uri.toString(), true, true, 0, 0, null)
        save(ctx, all(ctx) + list)
        val n = refreshOne(ctx, list)
        return if (n >= 0) "Importati $n numeri da \"${list.name}\"" else "File non leggibile: ${all(ctx).firstOrNull { it.id == id }?.error}"
    }

    /** Rilegge il file della lista. Numero di voci, oppure -1 se non riesce (resta la copia precedente). */
    fun refreshOne(ctx: Context, l: SpamList): Int {
        return try {
            val bytes = ctx.contentResolver.openInputStream(Uri.parse(l.uri))?.use { s ->
                val buf = s.readNBytesCompat(MAX_BYTES + 1)
                if (buf.size > MAX_BYTES) throw IllegalStateException("file oltre 20 MB")
                buf
            } ?: throw IllegalStateException("file non trovato")
            val text = String(bytes, Charsets.UTF_8)
            val count = countEntries(text)
            File(dir(ctx), l.id + ".txt").writeText(text)
            update(ctx, l.id) { it.copy(updated = System.currentTimeMillis(), count = count, error = null) }
            count
        } catch (e: Exception) {
            Log.w(TAG, "aggiornamento ${l.name} non riuscito", e)
            update(ctx, l.id) { it.copy(error = e.message ?: e.javaClass.simpleName) }
            -1
        }
    }

    /** Aggiorna le liste automatiche più vecchie di un giorno (in un thread a parte). */
    fun refreshDue(ctx: Context) {
        val app = ctx.applicationContext
        val due = all(app).filter { it.auto && System.currentTimeMillis() - it.updated > AUTO_EVERY_MS }
        if (due.isEmpty()) return
        Thread({ due.forEach { runCatching { refreshOne(app, it) } } }, "spam-refresh").start()
    }

    fun setEnabled(ctx: Context, id: String, v: Boolean) = update(ctx, id) { it.copy(enabled = v) }
    fun setAuto(ctx: Context, id: String, v: Boolean) = update(ctx, id) { it.copy(auto = v) }

    fun delete(ctx: Context, id: String) {
        all(ctx).firstOrNull { it.id == id }?.let { l ->
            runCatching {
                ctx.contentResolver.releasePersistableUriPermission(Uri.parse(l.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        File(dir(ctx), "$id.txt").delete()
        update(ctx, id) { null }
    }

    /** Stessa logica di Rules::parse_list in Rust, solo per mostrare il conteggio. */
    fun countEntries(text: String): Int = text.lineSequence().count { line ->
        val first = line.substringBefore('#').split(',', ';', '\t').first().trim().trim('"', '\'').trim()
        first.count { it.isDigit() } >= 3 && first.all { it.isDigit() || it in " +*?-()./" }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() <= max) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    const val FORMAT_HELP =
        "Una lista è un semplice file di testo (.txt o .csv) con un numero per riga.\n\n" +
            "Formati accettati per ogni riga:\n" +
            "• numero esatto: +390212345678 oppure 0212345678\n" +
            "• prefisso con *: +39899* blocca tutti i numeri che iniziano così\n" +
            "• ? per una cifra qualsiasi: +3933?1234567\n" +
            "• CSV: conta solo la prima colonna, es. +390212345678,call center\n" +
            "• # inizia un commento: +39895* # sovrapprezzo\n\n" +
            "Spazi, trattini e parentesi nei numeri vanno bene. Righe senza almeno 3 cifre " +
            "(per esempio l'intestazione di un CSV) vengono ignorate.\n\n" +
            "Esempio:\n" +
            "# Lista di casa\n+39899*\n+39 02 1234 5678\n0039895*; sovrapprezzo\n\n" +
            "Aggiornamento automatico: il dialer non usa Internet. Rilegge da solo il file una volta " +
            "al giorno dalla posizione da cui l'hai importato. Per tenerlo aggiornato, salva la nuova " +
            "versione con lo stesso nome nella stessa cartella (per esempio riscaricandola dal browser) " +
            "oppure usa un'app di sincronizzazione come Syncthing. Puoi anche aggiornare a mano con \"Aggiorna ora\".\n\n" +
            "Le liste valgono anche per i numeri in rubrica; i numeri in \"Eccezioni\" passano sempre."
}

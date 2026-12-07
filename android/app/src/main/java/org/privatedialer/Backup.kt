package org.privatedialer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Esportazione e importazione cifrate (file `.pdbackup`).
 *
 * Chiave: PBKDF2-HMAC-SHA256 dalla password (600.000 iterazioni, sale casuale).
 * Dati: AES-256-GCM a blocchi da 64 KiB, ognuno autenticato; l'intestazione e il flag "ultimo blocco"
 * sono dati autenticati, quindi un file troncato, manomesso o con password sbagliata viene rifiutato.
 * Le registrazioni cifrate viaggiano così come sono, con la loro chiave dentro il file protetto:
 * all'importazione vengono ricifrate con la chiave del nuovo telefono.
 * I numeri bloccati di sistema (BlockedNumberContract) viaggiano come elenco a parte: un'app più
 * vecchia che non conosce quella voce la salta senza errori.
 * Nulla esce dal telefono da solo: il file lo salva e lo sposta l'utente.
 */
object Backup {
    enum class Part { SETTINGS, SPEED, SPAM, BLOCKED, CARDS, RECORDINGS }

    class Manifest(
        val app: String,
        val created: Long,
        val counts: Map<Part, Int>,
        val recordingBytes: Long,
    )

    /** Esito dell'importazione. [blockedUnavailable]: c'erano numeri da bloccare ma il dialer non è l'app Telefono predefinita. */
    class ImportResult(val recordings: Int, val blocked: Int, val blockedUnavailable: Boolean)

    class WrongPassword : IOException("password errata o file non valido")

    private val MAGIC = byteArrayOf('P'.code.toByte(), 'D'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val VERSION: Byte = 1
    private const val HEADER = 40
    private const val CHUNK = 64 * 1024
    private const val ITERATIONS = 600_000

    private const val T_END = 0
    private const val T_MANIFEST = 1
    private const val T_PREFS = 2
    private const val T_FILE = 3
    private const val T_KEY = 4
    private const val T_BLOCKED = 5

    /** File di impostazioni e cartelle, con la parte a cui appartengono. La cassaforte delle chiavi non esce mai. */
    private val PREFS = mapOf("settings" to Part.SETTINGS, "speed_dial" to Part.SPEED, "spamlists" to Part.SPAM, "cards" to Part.CARDS, "rec_notes" to Part.RECORDINGS)
    /** Impostazioni legate a questo telefono: non escono e non vengono toccate dall'importazione (PIN e blocco compresi). */
    private val LOCAL_KEYS = setOf("lock_mode", "lock_pin", "lock_timeout", "battery_asked", "call_account", "connector_hint", "connector_step", "rec_diag")
    private fun local(name: String, key: String) = name == "settings" && key in LOCAL_KEYS

    private val DIRS = mapOf("spamlists" to Part.SPAM, "cards" to Part.CARDS, "recordings" to Part.RECORDINGS)

    // ---------- cifratura a blocchi ----------

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES").also { raw.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    private fun nonce(prefix: ByteArray, counter: Int) = ByteArray(12).also {
        System.arraycopy(prefix, 0, it, 0, 8)
        it[8] = (counter ushr 24).toByte(); it[9] = (counter ushr 16).toByte()
        it[10] = (counter ushr 8).toByte(); it[11] = counter.toByte()
    }

    private class EncOut(private val out: OutputStream, private val key: SecretKeySpec, private val header: ByteArray) : OutputStream() {
        private val prefix = header.copyOfRange(25, 33)
        private val buf = ByteArray(CHUNK)
        private var n = 0
        private var counter = 0

        override fun write(b: Int) { buf[n++] = b.toByte(); if (n == CHUNK) flushChunk(false) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off; var l = len
            while (l > 0) {
                val k = minOf(l, CHUNK - n)
                System.arraycopy(b, o, buf, n, k)
                n += k; o += k; l -= k
                if (n == CHUNK) flushChunk(false)
            }
        }

        private fun flushChunk(last: Boolean) {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, counter)))
            c.updateAAD(header); c.updateAAD(byteArrayOf(if (last) 1 else 0))
            val ct = c.doFinal(buf, 0, n)
            DataOutputStream(out).apply { writeInt(ct.size); write(ct); flush() }
            n = 0
            counter++
        }

        override fun close() { flushChunk(true); buf.fill(0); out.close() }
    }

    private class DecIn(private val inp: DataInputStream, private val key: SecretKeySpec, private val header: ByteArray) : InputStream() {
        private val prefix = header.copyOfRange(25, 33)
        private var buf = ByteArray(0)
        private var pos = 0
        private var counter = 0
        var finished = false
            private set

        private fun next(): Boolean {
            if (finished) return false
            val len = try { inp.readInt() } catch (e: EOFException) { throw IOException("file troncato") }
            if (len < 16 || len > CHUNK + 16) throw IOException("file danneggiato")
            val ct = ByteArray(len).also { inp.readFully(it) }
            for (last in listOf(false, true)) {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, counter)))
                c.updateAAD(header); c.updateAAD(byteArrayOf(if (last) 1 else 0))
                val pt = runCatching { c.doFinal(ct) }.getOrNull() ?: continue
                buf = pt; pos = 0; counter++
                if (last) finished = true
                return true
            }
            if (counter == 0) throw WrongPassword()
            throw IOException("file danneggiato o manomesso")
        }

        override fun read(): Int {
            while (pos >= buf.size) if (!next()) return -1
            return buf[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (pos >= buf.size) if (!next()) return -1
            val k = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, k)
            pos += k
            return k
        }
    }

    private fun openDecrypt(input: InputStream, password: CharArray): DecIn {
        val din = DataInputStream(input.buffered())
        val header = ByteArray(HEADER)
        try { din.readFully(header) } catch (e: EOFException) { throw IOException("file non riconosciuto") }
        if (!header.copyOfRange(0, 4).contentEquals(MAGIC)) throw IOException("file non riconosciuto")
        if (header[4] != VERSION) throw IOException("versione del file non supportata")
        val iterations = DataInputStream(header.inputStream(5, 4)).readInt()
        if (iterations !in 100_000..10_000_000) throw IOException("file non riconosciuto")
        val salt = header.copyOfRange(9, 25)
        return DecIn(din, deriveKey(password, salt, iterations), header)
    }

    // ---------- contenuto ----------

    private fun prefsJson(ctx: Context, name: String): JSONObject {
        val o = JSONObject()
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
            if (local(name, k)) return@forEach
            o.put(k, when (v) {
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is String -> JSONObject().put("t", "s").put("v", v)
                is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                else -> return@forEach
            })
        }
        return o
    }

    private fun applyPrefs(ctx: Context, name: String, data: JSONObject, replace: Boolean) {
        val p = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        val e = p.edit()
        if (replace) p.all.keys.filterNot { local(name, it) }.forEach { e.remove(it) }
        data.keys().forEach { k ->
            if (local(name, k) || (!replace && p.contains(k))) return@forEach
            val o = data.getJSONObject(k)
            when (o.getString("t")) {
                "b" -> e.putBoolean(k, o.getBoolean("v"))
                "i" -> e.putInt(k, o.getInt("v"))
                "l" -> e.putLong(k, o.getLong("v"))
                "f" -> e.putFloat(k, o.getDouble("v").toFloat())
                "s" -> e.putString(k, o.getString("v"))
                "set" -> o.getJSONArray("v").let { a -> e.putStringSet(k, (0 until a.length()).map(a::getString).toSet()) }
            }
        }
        e.commit()
    }

    private fun files(ctx: Context, dir: String): List<File> =
        File(ctx.filesDir, dir).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

    /** Numeri bloccati di sistema, senza doppioni (vuoto se il dialer non è predefinito). */
    private fun blockedNumbers(ctx: Context): List<String> =
        if (!Blocked.available(ctx)) emptyList()
        else Blocked.list(ctx).map { it.number.trim() }.filter { it.isNotEmpty() }.distinct()

    internal fun blockedJson(numbers: List<String>): ByteArray = JSONArray(numbers).toString().toByteArray()

    /** Legge l'elenco del file: solo stringhe non vuote e di lunghezza ragionevole, senza doppioni. */
    internal fun parseBlocked(bytes: ByteArray): List<String> {
        val a = JSONArray(String(bytes))
        return (0 until a.length()).mapNotNull { (a.opt(it) as? String)?.trim() }
            .filter { it.isNotEmpty() && it.length <= 64 }.distinct()
    }

    /**
     * Applica l'elenco dei numeri bloccati: con [replace] toglie prima quelli presenti,
     * altrimenti aggiunge solo quelli che mancano (stesso numero anche se scritto diversamente).
     */
    private fun applyBlocked(ctx: Context, numbers: List<String>, replace: Boolean): Int {
        val current = Blocked.list(ctx)
        if (replace) current.forEach { Blocked.remove(ctx, it.id) }
        val present = if (replace) mutableListOf() else current.map { it.number }.toMutableList()
        var added = 0
        numbers.forEach { n ->
            if (present.any { it == n || NativeCore.sameNumber(it, n) }) return@forEach
            if (Blocked.add(ctx, n)) { present += n; added++ }
        }
        return added
    }

    /** Cosa finirebbe nel file (per la finestra di esportazione). */
    fun recordingsSummary(ctx: Context): Pair<Int, Long> = files(ctx, "recordings").let { l -> l.size to l.sumOf { it.length() } }

    /** Intestazione e cifratura del flusso; [body] scrive le voci in chiaro. Separata per i test. */
    internal fun encryptTo(out: OutputStream, password: CharArray, iterations: Int = ITERATIONS, body: (DataOutputStream) -> Unit) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val prefix = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val header = ByteArray(HEADER).also {
            System.arraycopy(MAGIC, 0, it, 0, 4)
            it[4] = VERSION
            it[5] = (iterations ushr 24).toByte(); it[6] = (iterations ushr 16).toByte()
            it[7] = (iterations ushr 8).toByte(); it[8] = iterations.toByte()
            System.arraycopy(salt, 0, it, 9, 16)
            System.arraycopy(prefix, 0, it, 25, 8)
        }
        out.write(header)
        val key = deriveKey(password, salt, iterations)
        DataOutputStream(EncOut(out, key, header).buffered(CHUNK)).use { d -> body(d); d.writeByte(T_END) }
    }

    internal fun entry(d: DataOutputStream, type: Int, name: String, bytes: ByteArray) {
        d.writeByte(type); d.writeUTF(name); d.writeLong(bytes.size.toLong()); d.write(bytes)
    }

    fun export(ctx: Context, out: OutputStream, password: CharArray, withRecordings: Boolean, appVersion: String) {
        val dirs = DIRS.keys.filter { it != "recordings" || withRecordings }
        val blocked = blockedNumbers(ctx)
        val counts = mutableMapOf(
            Part.SETTINGS to prefsJson(ctx, "settings").length(),
            Part.SPEED to SpeedDial.all(ctx).size,
            Part.SPAM to files(ctx, "spamlists").size,
            Part.BLOCKED to blocked.size,
            Part.CARDS to files(ctx, "cards").size,
            Part.RECORDINGS to if (withRecordings) files(ctx, "recordings").size else 0,
        )
        val manifest = JSONObject().put("app", appVersion).put("created", System.currentTimeMillis())
            .put("recBytes", if (withRecordings) recordingsSummary(ctx).second else 0L)
        counts.forEach { (p, n) -> manifest.put(p.name, n) }
        encryptTo(out, password) { d ->
            fun entry(type: Int, name: String, bytes: ByteArray) = entry(d, type, name, bytes)
            entry(T_MANIFEST, "manifest", manifest.toString().toByteArray())
            PREFS.filter { withRecordings || it.value != Part.RECORDINGS }.keys.forEach { entry(T_PREFS, it, prefsJson(ctx, it).toString().toByteArray()) }
            if (blocked.isNotEmpty()) entry(T_BLOCKED, "blocked", blockedJson(blocked))
            if (withRecordings && counts[Part.RECORDINGS]!! > 0) {
                val k = KeyVault.dataKey(ctx)
                try { entry(T_KEY, "recordings", k) } finally { k.fill(0) }
            }
            dirs.forEach { dir ->
                files(ctx, dir).forEach { f ->
                    d.writeByte(T_FILE); d.writeUTF("$dir/${f.name}"); d.writeLong(f.length())
                    f.inputStream().use { it.copyTo(d) }
                }
            }
        }
    }

    /** Prima lettura: controlla password e integrità di tutto il file senza modificare nulla. */
    fun inspect(input: InputStream, password: CharArray): Manifest {
        val dec = openDecrypt(input, password)
        val d = DataInputStream(dec)
        var manifest: Manifest? = null
        while (true) {
            val type = d.readUnsignedByte()
            if (type == T_END) break
            d.readUTF()
            val len = d.readLong()
            if (type == T_MANIFEST) {
                val o = JSONObject(String(ByteArray(len.toInt()).also { d.readFully(it) }))
                manifest = Manifest(
                    o.optString("app"), o.optLong("created"),
                    Part.entries.associateWith { o.optInt(it.name) }, o.optLong("recBytes"),
                )
            } else skip(d, len)
        }
        // il resto deve chiudersi con il blocco finale autenticato
        if (d.read() != -1 || !dec.finished) throw IOException("file troncato")
        return manifest ?: throw IOException("file non riconosciuto")
    }

    private fun skip(d: DataInputStream, len: Long) {
        var left = len
        val b = ByteArray(8192)
        while (left > 0) { val n = d.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (n < 0) throw IOException("file troncato"); left -= n }
    }

    /**
     * Importa le parti scelte. Prima tutto in una cartella temporanea (file verificati per intero),
     * poi l'applicazione: se qualcosa va storto prima di quel punto, sul telefono non cambia nulla.
     * I numeri bloccati si applicano solo se il dialer è l'app Telefono predefinita.
     */
    fun import(ctx: Context, input: InputStream, password: CharArray, parts: Set<Part>, replace: Boolean): ImportResult {
        val staging = File(ctx.filesDir, "import_tmp").apply { deleteRecursively(); mkdirs() }
        try {
            val prefs = mutableMapOf<String, JSONObject>()
            var oldKey: ByteArray? = null
            var blocked: List<String>? = null
            val dec = openDecrypt(input, password)
            val d = DataInputStream(dec)
            while (true) {
                val type = d.readUnsignedByte()
                if (type == T_END) break
                val name = d.readUTF()
                val len = d.readLong()
                when (type) {
                    T_PREFS -> {
                        val bytes = ByteArray(len.toInt()).also { d.readFully(it) }
                        if (PREFS[name] in parts) prefs[name] = JSONObject(String(bytes))
                    }
                    T_BLOCKED -> {
                        if (len > 1_000_000) throw IOException("file danneggiato")
                        val bytes = ByteArray(len.toInt()).also { d.readFully(it) }
                        if (Part.BLOCKED in parts) blocked = parseBlocked(bytes)
                    }
                    T_KEY -> oldKey = ByteArray(len.toInt()).also { d.readFully(it) }
                    T_FILE -> {
                        val dir = name.substringBefore('/')
                        val file = name.substringAfter('/')
                        val ok = DIRS[dir] in parts && file.isNotEmpty() && '/' !in file && file != "." && file != ".."
                        if (!ok) { skip(d, len); continue }
                        val target = File(File(staging, dir).apply { mkdirs() }, file)
                        target.outputStream().use { o ->
                            var left = len
                            val b = ByteArray(64 * 1024)
                            while (left > 0) {
                                val n = d.read(b, 0, minOf(b.size.toLong(), left).toInt())
                                if (n < 0) throw IOException("file troncato")
                                o.write(b, 0, n); left -= n
                            }
                        }
                    }
                    else -> skip(d, len)
                }
            }
            if (d.read() != -1 || !dec.finished) throw IOException("file troncato")

            // ---- da qui si modifica il telefono ----
            prefs.forEach { (name, data) -> applyPrefs(ctx, name, data, replace) }
            var blockedAdded = 0
            var blockedUnavailable = false
            blocked?.takeIf { it.isNotEmpty() }?.let { list ->
                if (Blocked.available(ctx)) blockedAdded = applyBlocked(ctx, list, replace) else blockedUnavailable = true
            }
            for (dir in listOf("spamlists", "cards")) {
                if (DIRS[dir] !in parts) continue
                val src = File(staging, dir)
                val dst = File(ctx.filesDir, dir).apply { mkdirs() }
                if (replace) dst.listFiles()?.forEach { it.delete() }
                src.listFiles()?.forEach { f -> val t = File(dst, f.name); if (!t.exists()) f.copyTo(t) }
            }
            var added = 0
            if (Part.RECORDINGS in parts) {
                val dst = RecordingService.recordingsDir(ctx).apply { mkdirs() }
                val local = if (oldKey != null) KeyVault.dataKey(ctx) else null
                try {
                    File(staging, "recordings").listFiles()?.sortedBy { it.name }?.forEach { f ->
                        val t = File(dst, f.name)
                        if (t.exists()) return@forEach // mai doppioni
                        if (f.name.endsWith(".rdrec") && oldKey != null && local != null) {
                            val tmp = File(dst, f.name + ".part")
                            val err = NativeCore.rekeyRecording(f.path, tmp.path, oldKey!!, local)
                            if (err == null && tmp.renameTo(t)) added++ else tmp.delete()
                        } else if (f.copyTo(t).exists()) added++
                    }
                } finally {
                    local?.fill(0)
                }
            }
            oldKey?.fill(0)
            return ImportResult(added, blockedAdded, blockedUnavailable)
        } finally {
            staging.deleteRecursively()
        }
    }
}

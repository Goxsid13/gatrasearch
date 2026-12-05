package com.mediaforge.app

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Ruang privasi: data (halaman, riwayat, bookmark, pintasan, cookie, unduhan) terpisah, dibuka dengan sandi (PBKDF2, tidak disimpan polos). */
object Privacy {
    class Space(val id: String, val name: String, val salt: String, val hash: String, val dir: String)
    class PFile(val uri: Uri, val name: String, val size: Long, val enc: Boolean = false)

    private const val IT = 120_000
    private fun h(p: String, salt: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(p.toCharArray(), salt, IT, 256)).encoded

    fun list(c: Context): List<Space> = runCatching {
        val a = JSONArray(Prefs(c).str("spaces").ifBlank { "[]" })
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Space(o.getString("i"), o.getString("n"), o.getString("s"), o.getString("h"), o.optString("d")) } }
    }.getOrDefault(emptyList())

    private fun save(c: Context, l: List<Space>) = Prefs(c).setStr("spaces", JSONArray().also { a ->
        l.forEach { a.put(JSONObject().put("i", it.id).put("n", it.name).put("s", it.salt).put("h", it.hash).put("d", it.dir)) }
    }.toString())

    fun get(c: Context, id: String) = list(c).firstOrNull { it.id == id }
    fun prefs(c: Context, id: String) = Prefs(c, "mf_p_$id")
    fun verify(s: Space, pass: String): Boolean = runCatching {
        MessageDigest.isEqual(h(pass, Base64.decode(s.salt, Base64.NO_WRAP)), Base64.decode(s.hash, Base64.NO_WRAP))
    }.getOrDefault(false).also { if (it) unlock(s, pass) }

    // ---- Enkripsi file: AES-256-GCM per potongan 1 MB. Kunci diturunkan dari sandi (salt berbeda dari hash sandi), hanya ada di memori.
    private val keys = ConcurrentHashMap<String, SecretKeySpec>()
    private const val CH = 1 shl 20
    private val MAGIC = "GTR2".toByteArray()   // v2: header berisi iterasi + salt, file berdiri sendiri
    private val MAGIC1 = "GTR1".toByteArray()  // v1 (lama): dikonversi otomatis
    private val salts = ConcurrentHashMap<String, ByteArray>()
    private fun unlock(s: Space, pass: String) {
        val salt = Base64.decode(s.salt, Base64.NO_WRAP) + byteArrayOf(1)
        salts[s.id] = salt
        keys[s.id] = SecretKeySpec(h(pass, salt), "AES")
    }
    private fun rnd(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun cipher(k: SecretKeySpec, mode: Int, iv: ByteArray, idx: Int) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, k, GCMParameterSpec(128, iv)); updateAAD(ByteBuffer.allocate(4).putInt(idx).array()) }
    private fun readFully(i: InputStream, b: ByteArray, max: Int = b.size): Int {
        var n = 0
        while (n < max) { val r = i.read(b, n, max - n); if (r < 0) break; n += r }
        return n
    }
    private fun header(out: OutputStream, salt: ByteArray) {
        out.write(MAGIC); out.write(ByteBuffer.allocate(4).putInt(IT).array()); out.write(salt.size); out.write(salt)
    }
    private fun encrypt(k: SecretKeySpec, salt: ByteArray, name: String, len: Long, inp: InputStream, out: OutputStream) {
        header(out, salt)
        val iv0 = rnd(12)
        val m = cipher(k, Cipher.ENCRYPT_MODE, iv0, -1).doFinal(JSONObject().put("n", name).put("l", len).toString().toByteArray())
        out.write(ByteBuffer.allocate(4).putInt(m.size).array()); out.write(iv0); out.write(m)
        val buf = ByteArray(CH); var idx = 0
        while (true) {
            val n = readFully(inp, buf); if (n <= 0) break
            val iv = rnd(12); out.write(iv); out.write(cipher(k, Cipher.ENCRYPT_MODE, iv, idx++).doFinal(buf, 0, n))
        }
    }
    /** Baca header; null bila bukan file terenkripsi ruang ini. */
    private fun meta(k: SecretKeySpec, inp: InputStream): Pair<String, Long>? = runCatching {
        val mg = ByteArray(4); if (readFully(inp, mg) != 4) return null
        if (mg.contentEquals(MAGIC)) { val hh = ByteArray(5); readFully(inp, hh); readFully(inp, ByteArray(hh[4].toInt() and 0xff)) }
        else if (!mg.contentEquals(MAGIC1)) return null
        val l = ByteArray(4); readFully(inp, l); val size = ByteBuffer.wrap(l).int
        val iv = ByteArray(12); readFully(inp, iv); val m = ByteArray(size); readFully(inp, m)
        val j = JSONObject(String(cipher(k, Cipher.DECRYPT_MODE, iv, -1).doFinal(m)))
        j.getString("n") to j.getLong("l")
    }.getOrNull()
    private fun magicOf(c: Context, u: Uri): Int = runCatching { c.contentResolver.openInputStream(u)!!.use { i ->
        val b = ByteArray(4); if (readFully(i, b) != 4) 0 else if (b.contentEquals(MAGIC)) 2 else if (b.contentEquals(MAGIC1)) 1 else 0
    } }.getOrDefault(0)
    private fun isGtr(c: Context, u: Uri) = magicOf(c, u) != 0

    /** v1 -> v2: cukup menambah header di depan; potongan terenkripsi tidak berubah. */
    private fun migrate(c: Context, s: Space, u: Uri): Uri? = runCatching {
        val salt = salts[s.id] ?: return null
        val rn = UUID.randomUUID().toString().replace("-", "").take(12) + ".gtr"
        fun copy(o: OutputStream) { c.contentResolver.openInputStream(u)!!.use { i -> readFully(i, ByteArray(4)); header(o, salt); i.copyTo(o, 1 shl 20) } }
        val nu: Uri
        if (s.dir.isEmpty()) {
            val out = File(internalDir(c, s.id), rn); out.outputStream().buffered().use { copy(it) }
            File(u.path!!).delete(); nu = Uri.fromFile(out)
        } else {
            nu = DocumentsContract.createDocument(c.contentResolver, Uri.parse(s.dir), "application/octet-stream", rn)!!
            c.contentResolver.openOutputStream(nu)!!.buffered().use { copy(it) }
            DocumentsContract.deleteDocument(c.contentResolver, u)
        }
        nu
    }.getOrNull()

    /** Dekripsi ke cache sementara untuk diputar; dihapus lewat clearPlay saat pemutar ditutup. */
    fun decryptToCache(c: Context, s: Space, uri: Uri, name: String): File {
        val k = keys[s.id] ?: error("Ruang terkunci")
        val dir = File(c.cacheDir, "priv_play").apply { mkdirs() }
        val out = File(dir, UUID.randomUUID().toString().take(6) + "_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        c.contentResolver.openInputStream(uri)!!.use { inp ->
            meta(k, inp) ?: error("Bukan file ruang ini")
            out.outputStream().buffered().use { o ->
                var idx = 0; val iv = ByteArray(12); val ct = ByteArray(CH + 16)
                while (readFully(inp, iv) == 12) {
                    val n = readFully(inp, ct); if (n <= 0) break
                    o.write(cipher(k, Cipher.DECRYPT_MODE, iv, idx++).doFinal(ct, 0, n))
                }
            }
        }
        return out
    }
    fun clearPlay(c: Context) { File(c.cacheDir, "priv_play").deleteRecursively() }

    private fun internalDir(c: Context, id: String) = File(c.filesDir, "priv/$id").apply { mkdirs(); File(this, ".nomedia").createNewFile() }

    /** tree kosong = folder internal aplikasi (tak terlihat aplikasi lain); tree terpilih = subfolder tersembunyi (.nomedia) di folder itu. */
    fun create(c: Context, name: String, pass: String, tree: String): Space {
        val id = UUID.randomUUID().toString().take(8)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        var dir = ""
        if (tree.isNotEmpty()) dir = runCatching {
            val t = Uri.parse(tree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
            val d = DocumentsContract.createDocument(c.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, ".gatra_$id")!!
            DocumentsContract.createDocument(c.contentResolver, d, "application/octet-stream", ".nomedia")
            d.toString()
        }.getOrDefault("")
        if (dir.isEmpty()) internalDir(c, id)
        val s = Space(id, name, Base64.encodeToString(salt, Base64.NO_WRAP), Base64.encodeToString(h(pass, salt), Base64.NO_WRAP), dir)
        save(c, list(c) + s)
        unlock(s, pass)
        return s
    }

    fun delete(c: Context, id: String) {
        val s = get(c, id) ?: return
        save(c, list(c).filter { it.id != id })
        keys.remove(id)
        runCatching { c.deleteSharedPreferences("mf_p_$id") }
        File(c.filesDir, "priv/$id").deleteRecursively()
        if (s.dir.isNotEmpty()) runCatching { DocumentsContract.deleteDocument(c.contentResolver, Uri.parse(s.dir)) }
        runCatching { GeckoHost.rt.storageController.clearDataForSessionContext("p_$id") }
    }

    /** Simpan terenkripsi dengan nama acak; judul asli ada di header terenkripsi. */
    fun store(c: Context, s: Space, f: File, name: String, ext: String, mime: String): String {
        val k = keys[s.id] ?: error("Ruang terkunci: buka ruang dengan sandi lalu coba lagi")
        val rn = UUID.randomUUID().toString().replace("-", "").take(12) + ".gtr"
        if (s.dir.isEmpty()) {
            val out = File(internalDir(c, s.id), rn)
            f.inputStream().use { i -> out.outputStream().buffered().use { o -> encrypt(k, salts[s.id]!!, "$name.$ext", f.length(), i, o) } }
            return Uri.fromFile(out).toString()
        }
        val doc = DocumentsContract.createDocument(c.contentResolver, Uri.parse(s.dir), "application/octet-stream", rn)!!
        f.inputStream().use { i -> c.contentResolver.openOutputStream(doc)!!.buffered().use { o -> encrypt(k, salts[s.id]!!, "$name.$ext", f.length(), i, o) } }
        return doc.toString()
    }

    private fun raw(c: Context, s: Space): List<Triple<Uri, String, Long>> {
        if (s.dir.isEmpty()) return internalDir(c, s.id).listFiles().orEmpty().filter { !it.name.startsWith(".") }
            .sortedByDescending { it.lastModified() }.map { Triple(Uri.fromFile(it), it.name, it.length()) }
        return runCatching {
            val t = Uri.parse(s.dir)
            val ch = DocumentsContract.buildChildDocumentsUriUsingTree(t, DocumentsContract.getDocumentId(t))
            val out = mutableListOf<Triple<Uri, String, Long>>()
            c.contentResolver.query(ch, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { q ->
                while (q.moveToNext()) if (!q.getString(1).startsWith(".")) out += Triple(DocumentsContract.buildDocumentUriUsingTree(t, q.getString(0)), q.getString(1), q.getLong(2))
            }
            out
        }.getOrDefault(emptyList())
    }

    fun files(c: Context, s: Space): List<PFile> {
        val k = keys[s.id]
        return raw(c, s).mapNotNull { (u0, n, sz) ->
            var u = u0
            if (k != null && magicOf(c, u) == 1) migrate(c, s, u)?.let { u = it }
            if (!isGtr(c, u)) PFile(u, n, sz)
            else k?.let { key -> runCatching { c.contentResolver.openInputStream(u)!!.use { meta(key, it) } }.getOrNull()?.let { PFile(u, it.first, it.second, true) } }
        }
    }
}

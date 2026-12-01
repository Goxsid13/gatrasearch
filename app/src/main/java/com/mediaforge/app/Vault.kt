package com.mediaforge.app

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Penyimpanan sandi lokal: JSON dienkripsi AES-256-GCM, kunci di Android Keystore (tidak bisa diambil keluar perangkat). */
object Vault {
    class Login(val id: String, val origin: String, val user: String, val pass: String) {
        val host: String get() = Uri.parse(origin).host?.removePrefix("www.") ?: origin
    }

    private const val ALIAS = "gatra_vault"
    private lateinit var file: File
    private lateinit var prefs: Prefs
    private val items = mutableListOf<Login>()
    private val never = mutableSetOf<String>()
    private var ready = false

    var enabled: Boolean
        get() = prefs.bool("pw_on", true)
        set(v) = prefs.setBool("pw_on", v)

    @Synchronized fun init(c: Context) {
        if (ready) return
        file = File(c.filesDir, "vault.bin"); prefs = Prefs(c)
        runCatching {
            if (file.exists()) {
                val j = JSONObject(String(dec(file.readBytes())))
                j.optJSONArray("l")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { items += Login(it.getString("i"), it.getString("o"), it.optString("u"), it.optString("p")) } }
                j.optJSONArray("n")?.let { a -> for (i in 0 until a.length()) never += a.getString(i) }
            }
        }.onFailure { DebugLog.add("SANDI", "gagal membaca brankas: ${it.message}") }
        ready = true
        DebugLog.add("SANDI", "brankas siap: ${items.size} sandi")
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return kg.generateKey()
    }
    private fun enc(b: ByteArray): ByteArray { val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key()); return c.iv + c.doFinal(b) }
    private fun dec(b: ByteArray): ByteArray { val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)); return c.doFinal(b, 12, b.size - 12) }

    private fun persist() = runCatching {
        val j = JSONObject()
            .put("l", JSONArray().also { a -> items.forEach { a.put(JSONObject().put("i", it.id).put("o", it.origin).put("u", it.user).put("p", it.pass)) } })
            .put("n", JSONArray(never.toList()))
        file.writeBytes(enc(j.toString().toByteArray()))
    }.onFailure { DebugLog.add("SANDI", "gagal menyimpan: ${it.message}") }

    @Synchronized fun all(): List<Login> = items.sortedBy { it.host }
    @Synchronized fun forDomain(d: String): List<Login> = items.filter { it.host == d.removePrefix("www.") || it.origin.contains(d) }
    @Synchronized fun find(origin: String, user: String): Login? = items.firstOrNull { it.origin == origin && it.user == user }
    @Synchronized fun isNever(origin: String) = origin in never
    @Synchronized fun neverFor(origin: String) { never += origin; persist() }

    /** true = memperbarui sandi yang sudah ada. */
    @Synchronized fun save(origin: String, user: String, pass: String): Boolean {
        val old = find(origin, user)
        if (old != null) items[items.indexOf(old)] = Login(old.id, origin, user, pass) else items += Login(UUID.randomUUID().toString(), origin, user, pass)
        persist(); DebugLog.add("SANDI", "${if (old != null) "diperbarui" else "disimpan"}: $origin"); return old != null
    }
    @Synchronized fun edit(id: String, origin: String, user: String, pass: String) {
        val i = items.indexOfFirst { it.id == id }
        if (i >= 0) items[i] = Login(id, origin, user, pass) else items += Login(UUID.randomUUID().toString(), origin, user, pass)
        persist()
    }
    @Synchronized fun delete(id: String) { items.removeAll { it.id == id }; persist() }
    @Synchronized fun clear() { items.clear(); never.clear(); persist() }

    private fun esc(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    @Synchronized fun csv(): String = "url,username,password\n" + items.joinToString("\n") { "${esc(it.origin)},${esc(it.user)},${esc(it.pass)}" }

    private fun rows(t: String): List<List<String>> {
        val out = mutableListOf<List<String>>(); var row = mutableListOf<String>(); val sb = StringBuilder(); var q = false; var i = 0
        while (i < t.length) {
            val ch = t[i]
            when {
                q && ch == '"' && i + 1 < t.length && t[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> q = !q
                !q && ch == ',' -> { row += sb.toString(); sb.clear() }
                !q && (ch == '\n' || ch == '\r') -> { if (ch == '\n' || sb.isNotEmpty() || row.isNotEmpty()) { row += sb.toString(); sb.clear(); if (row.any { it.isNotEmpty() }) out += row; row = mutableListOf() } }
                else -> sb.append(ch)
            }
            i++
        }
        if (sb.isNotEmpty() || row.isNotEmpty()) { row += sb.toString(); if (row.any { it.isNotEmpty() }) out += row }
        return out
    }

    fun importCsv(text: String): Int {
        val r = rows(text.removePrefix("\uFEFF")); if (r.size < 2) return 0
        val h = r[0].map { it.trim().lowercase() }
        val iu = h.indexOfFirst { it == "url" || it == "origin" || it == "hostname" }; val iN = h.indexOf("username"); val iP = h.indexOf("password")
        if (iu < 0 || iP < 0) return 0
        var n = 0
        r.drop(1).forEach { c ->
            val u = c.getOrNull(iu)?.trim().orEmpty(); val p = c.getOrNull(iP).orEmpty()
            if (u.startsWith("http") && p.isNotEmpty()) { val uri = Uri.parse(u); save("${uri.scheme}://${uri.authority}", c.getOrNull(iN).orEmpty(), p); n++ }
        }
        return n
    }
}

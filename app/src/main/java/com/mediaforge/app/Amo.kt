package com.mediaforge.app

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Pencarian add-on Firefox lewat API resmi AMO (addons.mozilla.org), khusus ekstensi yang kompatibel dengan Android. */
object Amo {
    class Item(val guid: String, val name: String, val summary: String, val icon: String, val users: Long, val rating: Double, val xpi: String)

    private val http = OkHttpClient.Builder().dns(DohDns).connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    private fun loc(o: JSONObject, k: String): String = when (val v = o.opt(k)) {
        is String -> v
        is JSONObject -> v.optString("id-ID").ifEmpty { v.optString("en-US").ifEmpty { v.keys().asSequence().firstOrNull()?.let { v.optString(it) } ?: "" } }
        else -> ""
    }

    private fun fetch(q: String, recommended: Boolean): List<Item> {
        val u = StringBuilder("https://addons.mozilla.org/api/v4/addons/search/?app=android&type=extension&lang=id&page_size=30")
        if (q.isBlank()) u.append(if (recommended) "&promoted=recommended&sort=users" else "&sort=users")
        else u.append("&sort=relevance,users&q=").append(Uri.encode(q))
        val body = http.newCall(Request.Builder().url(u.toString()).header("Accept", "application/json").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            it.body!!.string()
        }
        val a = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val xpi = o.optJSONObject("current_version")?.optJSONObject("file")?.optString("url").orEmpty()
            if (xpi.isEmpty()) null else Item(o.optString("guid"), loc(o, "name"), loc(o, "summary"), o.optString("icon_url"),
                o.optLong("average_daily_users"), o.optJSONObject("ratings")?.optDouble("average") ?: 0.0, xpi)
        }
    }

    /** Blocking: panggil dari thread latar. Kata kunci kosong = rekomendasi. */
    fun search(q: String): List<Item> {
        val r = fetch(q.trim(), true).ifEmpty { if (q.isBlank()) fetch("", false) else emptyList() }
        DebugLog.add("AMO", "cari \"${q.trim()}\" -> ${r.size} ekstensi")
        return r
    }
}

package com.mediaforge.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.util.Base64
import android.webkit.WebResourceResponse
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

/** GatraSearch lokal: dilayani lewat shouldInterceptRequest untuk https://gatra.local/ (tanpa server). */
object Gatra {
    const val HOST = "gatra.local"
    fun isGatra(url: String) = url.startsWith("https://$HOST/")

    private const val UA = "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val jar = object : okhttp3.CookieJar {
        private val store = java.util.concurrent.ConcurrentHashMap<String, List<okhttp3.Cookie>>()
        override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
            store[url.host] = store[url.host].orEmpty().filter { o -> cookies.none { it.name == o.name } } + cookies
        }
        override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> =
            store[url.host].orEmpty().filter { it.expiresAt > System.currentTimeMillis() }
    }
    private val http = OkHttpClient.Builder().dns(DohDns).cookieJar(jar).connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val errs = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var notice = ""
    private var db: SQLiteDatabase? = null

    class R(val url: String, val title: String, val snip: String, val img: String = "") {
        val domain: String get() = Uri.parse(url).host?.removePrefix("www.") ?: ""
        var score = 0.0
    }

    private class Db(c: Context) : SQLiteOpenHelper(c, "gatra.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) { d.execSQL("CREATE VIRTUAL TABLE pages USING fts4(url, title, body)") }
        override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {}
    }
    private fun db(c: Context) = db ?: Db(c.applicationContext).writableDatabase.also { db = it }

    // ---------- Database lokal ----------
    private fun local(c: Context, q: String): List<R> = try {
        val m = Regex("[\\p{L}\\p{N}]+").findAll(q).map { it.value }.take(8).joinToString(" ") { "$it*" }
        if (m.isEmpty()) emptyList() else db(c).rawQuery("SELECT url,title,body FROM pages WHERE pages MATCH ? LIMIT 20", arrayOf(m)).use { cur ->
            buildList { while (cur.moveToNext()) add(R(cur.getString(0), cur.getString(1), cur.getString(2))) }
        }
    } catch (e: Exception) { emptyList() }

    private fun save(c: Context, rs: List<R>) = try {
        val d = db(c)
        d.beginTransaction()
        try {
            rs.forEach { r ->
                d.insertWithOnConflict("pages", null, ContentValues().apply {
                    put("docid", r.url.hashCode().toLong()); put("url", r.url); put("title", r.title); put("body", r.snip)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    } catch (_: Exception) {}

    // ---------- Scraper ----------
    private fun get(url: String): String? = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8").build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    private fun unBing(h: String): String {
        if ("bing.com/ck" !in h) return h
        val u = Uri.parse(h).getQueryParameter("u") ?: return h
        if (!u.startsWith("a1")) return h
        return try { String(Base64.decode(u.substring(2), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)) } catch (e: Exception) { h }
    }

    private fun bing(q: String, first: Int = 1): List<R> {
        val h = get("https://www.bing.com/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=$first") ?: return emptyList()
        val out = Jsoup.parse(h).select("li.b_algo, #b_results > li:has(h2 > a)").mapNotNull { e ->
            val a = e.selectFirst("h2 a") ?: return@mapNotNull null
            val u = unBing(a.attr("href")); if (!u.startsWith("http")) return@mapNotNull null
            R(u, a.text(), e.selectFirst(".b_caption p, p.b_lineclamp2, p.b_lineclamp3, p.b_lineclamp4, .b_algoSlug, .b_snippet")?.text() ?: "")
        }
        if (out.isEmpty()) errs.add(if ("captcha" in h.lowercase()) "bing.com: meminta verifikasi" else "bing.com: hasil tidak dikenali")
        return out
    }

    private fun mojeek(q: String, first: Int): List<R> {
        val h = get("https://www.mojeek.com/search?q=${Uri.encode(q)}&s=$first") ?: return emptyList()
        return Jsoup.parse(h).select("ul.results-standard > li").mapNotNull { e ->
            val a = e.selectFirst("a.title") ?: return@mapNotNull null
            val u = a.attr("href"); if (!u.startsWith("http")) return@mapNotNull null
            R(u, a.text(), e.selectFirst("p.s")?.text() ?: "")
        }
    }

    private fun ddg(q: String): List<R> {
        val h = get("https://html.duckduckgo.com/html/?q=${Uri.encode(q)}&kl=id-id") ?: return emptyList()
        return Jsoup.parse(h).select("div.result").mapNotNull { e ->
            val a = e.selectFirst("a.result__a") ?: return@mapNotNull null
            var u = a.attr("href"); if (u.startsWith("//")) u = "https:$u"
            Uri.parse(u).getQueryParameter("uddg")?.let { u = it }
            if (!u.startsWith("http") || "duckduckgo.com" in u) return@mapNotNull null
            R(u, a.text(), e.selectFirst(".result__snippet")?.text() ?: "")
        }
    }

    private fun images(q: String, page: Int): List<R> {
        val h = get("https://www.bing.com/images/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=${(page - 1) * 30 + 1}&count=30") ?: return emptyList()
        return Jsoup.parse(h).select("a.iusc").mapNotNull { a ->
            val m = try { JSONObject(a.attr("m")) } catch (e: Exception) { return@mapNotNull null }
            val t = m.optString("turl"); if (t.isEmpty()) null else R(m.optString("purl").ifEmpty { m.optString("murl") }, m.optString("t"), "", t)
        }
    }

    private fun news(q: String, page: Int): List<R> {
        val h = get("https://www.bing.com/news/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=${(page - 1) * 10 + 1}") ?: return emptyList()
        return Jsoup.parse(h).select("div.news-card, div.newsitem").mapNotNull { e ->
            val a = e.selectFirst("a.title") ?: return@mapNotNull null
            R(unBing(a.attr("href")), a.text(), e.selectFirst(".snippet")?.text() ?: "")
        }
    }

    // ---------- Pencarian + ranking ----------
    private fun norm(u: String) = u.lowercase().substringAfter("://").removePrefix("www.").trimEnd('/')
    private fun bonus(d: String) = when {
        d.endsWith(".go.id") || d.endsWith(".ac.id") || d.endsWith(".edu") -> 0.01
        d.endsWith("wikipedia.org") -> 0.008
        else -> 0.0
    }

    private fun search(c: Context, q: String, cat: String, page: Int): List<R> {
        errs.clear(); notice = ""
        fun fin(r: List<R>): List<R> { notice = errs.distinct().joinToString("; "); return r }
        if (cat == "img") return fin(images(q, page))
        if (cat == "news") return fin(news(q, page))
        val qq = if (cat == "edu") "$q (site:ac.id OR site:edu OR site:sch.id)" else q
        val s = (page - 1) * 20
        val live = runBlocking(Dispatchers.IO) {
            listOf(async { bing(qq, s + 1) }, async { bing(qq, s + 11) }, async { if (page == 1) ddg(qq) else emptyList() },
                async { mojeek(qq, s + 1) }, async { mojeek(qq, s + 11) }).awaitAll()
        }
        val lc = if (cat == "edu" || page > 1) emptyList() else local(c, q)
        val map = LinkedHashMap<String, R>()
        fun add(list: List<R>, w: Double, off: Int = 0) = list.forEachIndexed { i, r ->
            val x = map.getOrPut(norm(r.url)) { r }
            x.score += w / (60 + i + off)
        }
        add(lc, 1.2); add(live[0], 1.0); add(live[1], 1.0, 10); add(live[2], 1.0); add(live[3], 0.9); add(live[4], 0.9, 10)
        map.values.forEach { it.score += bonus(it.domain) }
        val out = map.values.sortedByDescending { it.score }
        val fresh = live.flatten().distinctBy { it.url }.filter { it.title.isNotBlank() }
        if (fresh.isNotEmpty()) Thread { save(c, fresh) }.start()
        return fin(out)
    }

    // ---------- HTML ----------
    private fun String.h() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private const val CSS = """*{box-sizing:border-box}body{margin:0;background:#040711;color:#f8fafc;font-family:Roboto,sans-serif}
.w{padding:16px 14px 0}.lg{font-size:30px;font-weight:500;letter-spacing:-.5px}.lg i{display:inline-block;width:7px;height:7px;background:#ef4444;border-radius:50%;margin-left:4px}
.sb{font-size:10px;letter-spacing:5px;margin-top:6px}form{margin:14px 0 8px}
input[type=text]{width:100%;background:#090d16;color:#f8fafc;border:1.5px solid #0284c7;border-radius:24px;padding:11px 16px;font-size:15px;outline:0}
.tb{display:flex;gap:6px;overflow-x:auto;padding:6px 14px}.t{background:#131c33;color:#94a3b8;border-radius:14px;padding:5px 12px;font-size:13px;text-decoration:none;white-space:nowrap}.t.on{background:#0284c7;color:#fff}
.n{font-size:12px;color:#94a3b8;padding:4px 14px 8px}.c{margin:0 12px 8px;background:#0d1426;border:.5px solid #1e2a48;border-radius:12px;padding:12px}.c.hide{display:none}
.s{display:flex;align-items:center;gap:10px}.s img{width:30px;height:30px;border-radius:50%;background:#fff;flex-shrink:0}.s b{display:block;font-weight:400;font-size:13px}.s span{font-size:11px;color:#94a3b8;word-break:break-all}
.c>a{display:block;font-size:16px;color:#60a5fa;text-decoration:none;margin:8px 0 4px;line-height:1.3}.c p{margin:0;font-size:12.5px;color:#94a3b8;line-height:1.5}
.m{display:block;width:calc(100% - 24px);margin:12px;background:#131c33;color:#f8fafc;border:0;border-radius:24px;padding:12px;font-size:13px}
.g{display:grid;grid-template-columns:1fr 1fr;gap:6px;padding:0 12px}.g img{width:100%;height:120px;object-fit:cover;border-radius:8px}
.pg{display:flex;justify-content:center;flex-wrap:wrap;gap:8px;padding:12px 12px 4px}.pn{min-width:38px;text-align:center;background:#131c33;color:#94a3b8;border-radius:19px;padding:9px 0;font-size:14px;text-decoration:none}.pn.on{background:#0284c7;color:#fff}
.f{margin-top:16px;padding:16px 12px;background:#02040a;text-align:center;font-size:12px;color:#94a3b8}.f a{color:#94a3b8;text-decoration:none;margin:0 8px;line-height:2}"""

    private val cats = listOf("all" to "Semua", "img" to "Gambar", "web" to "Web", "news" to "Berita", "edu" to "Edukasi")

    private fun page(q: String, cat: String, rs: List<R>?, p: Int = 1, note: String = ""): String {
        val sb = StringBuilder("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>${q.h()} - gatra</title><style>$CSS</style></head><body>")
        sb.append("<div class=w><div class=lg>gatra<i></i></div><div class=sb>SEARCH</div>")
        sb.append("<form action='/search'><input type=text name=q value=\"${q.h()}\" placeholder='Cari tahu apa saja' autocomplete=off><input type=hidden name=cat value='$cat'></form></div>")
        if (rs != null) {
            sb.append("<div class=tb>")
            cats.forEach { (k, v) -> sb.append("<a class='t${if (k == cat) " on" else ""}' href='/search?q=${Uri.encode(q)}&cat=$k'>$v</a>") }
            sb.append("</div>")
            if (rs.isEmpty()) sb.append("<div class=n>Tidak ada hasil.${if (note.isNotBlank()) " Penyebab: ${note.h()}." else " Periksa koneksi internet."}</div>")
            else {
                sb.append("<div class=n>Halaman $p untuk \"${q.h()}\"</div>")
                if (note.isNotBlank() && rs.size < 8) sb.append("<div class=n>Catatan: ${note.h()}</div>")
            }
            if (cat == "img") {
                sb.append("<div class=g>"); rs.forEach { sb.append("<a href=\"${it.url.h()}\"><img loading=lazy src=\"${it.img.h()}\" alt=\"${it.title.h()}\"></a>") }; sb.append("</div>")
            } else rs.forEach { r ->
                sb.append("<div class=c><div class=s><img src='https://www.google.com/s2/favicons?domain=${r.domain}&sz=64' alt=''><div><b>${r.domain.h()}</b><span>${r.url.h()}</span></div></div>")
                sb.append("<a href=\"${r.url.h()}\">${r.title.h()}</a>${if (r.snip.isNotBlank()) "<p>${r.snip.h()}</p>" else ""}</div>")
            }
            if (rs.isNotEmpty() || p > 1) {
                val st = maxOf(1, p - 2)
                fun lnk(n: Int, t: String, on: Boolean = false) = "<a class='pn${if (on) " on" else ""}' href='/search?q=${Uri.encode(q)}&cat=$cat&p=$n'>$t</a>"
                sb.append("<div class=pg>")
                if (p > 1) sb.append(lnk(p - 1, "‹"))
                for (n in st..(st + 4)) sb.append(lnk(n, "$n", n == p))
                if (rs.isNotEmpty()) sb.append(lnk(p + 1, "›"))
                sb.append("</div>")
            }
        }
        sb.append("<div class=f><div style='margin-bottom:8px'>Indonesia</div><a href='/info?p=help'>Bantuan</a><a href='/info?p=feedback'>Kirim masukan</a><a href='/info?p=privacy'>Privasi</a><a href='/info?p=terms'>Persyaratan</a></div></body></html>")
        return sb.toString()
    }

    private fun info(p: String?): String {
        val t = when (p) {
            "help" -> "Gatra mencari lewat Bing dan DuckDuckGo, lalu menyimpan indeks lokal di perangkatmu agar hasil berikutnya lebih relevan."
            "feedback" -> "Kirim masukan: isi alamat email atau tautan form kamu di Gatra.kt."
            "privacy" -> "Gatra tidak punya server. Riwayat dan indeks hanya tersimpan di perangkatmu. Kata kunci dikirim ke Bing dan DuckDuckGo untuk mengambil hasil."
            else -> "Gatra disediakan apa adanya, tanpa jaminan. Hasil berasal dari pihak ketiga."
        }
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><style>$CSS</style></head><body><div class=w><div class=lg>gatra<i></i></div><div class=sb>SEARCH</div><p style='margin-top:20px;line-height:1.6'>${t.h()}</p><a class=t href='/'>Kembali</a></div></body></html>"
    }

    fun serve(c: Context, u: Uri): WebResourceResponse {
        val cat = u.getQueryParameter("cat")?.takeIf { k -> cats.any { it.first == k } } ?: "all"
        val html = when (u.path) {
            "/search" -> u.getQueryParameter("q")?.trim().orEmpty().let { q ->
                val p = u.getQueryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                if (q.isEmpty()) page("", cat, null) else page(q, cat, search(c, q, cat, p), p, notice)
            }
            "/info" -> info(u.getQueryParameter("p"))
            else -> page("", "all", null)
        }
        return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(html.toByteArray()))
    }
}

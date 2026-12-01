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
        val src = linkedSetOf<String>()
    }

    private class Db(c: Context) : SQLiteOpenHelper(c, "gatra.db", null, 2) {
        private fun serp(d: SQLiteDatabase) = d.execSQL("CREATE TABLE IF NOT EXISTS serp(q TEXT, cat TEXT, pg INTEGER, rank INTEGER, url TEXT, title TEXT, snip TEXT, src TEXT, img TEXT, ts INTEGER)")
        override fun onCreate(d: SQLiteDatabase) { d.execSQL("CREATE VIRTUAL TABLE pages USING fts4(url, title, body)"); serp(d) }
        override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) { serp(d) }
    }
    private fun db(c: Context) = db ?: Db(c.applicationContext).writableDatabase.also { db = it }

    // ---------- Database lokal ----------
    private fun local(c: Context, q: String): List<R> = try {
        val m = Regex("[\\p{L}\\p{N}]+").findAll(q).map { it.value }.take(8).joinToString(" OR ") { "$it*" }
        if (m.isEmpty()) emptyList() else db(c).rawQuery("SELECT url,title,body FROM pages WHERE pages MATCH ? LIMIT 40", arrayOf(m)).use { cur ->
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

    // ---------- Cache halaman hasil (q + kategori + nomor halaman) ----------
    private const val TTL = 6 * 3600_000L
    private fun serpGet(c: Context, q: String, cat: String, pg: Int): List<R>? = try {
        db(c).rawQuery("SELECT url,title,snip,src,img,ts FROM serp WHERE q=? AND cat=? AND pg=? ORDER BY rank", arrayOf(q.lowercase(), cat, pg.toString())).use { cur ->
            val l = buildList { while (cur.moveToNext()) { if (System.currentTimeMillis() - cur.getLong(5) > TTL) return@use null
                add(R(cur.getString(0), cur.getString(1), cur.getString(2), cur.getString(4)).also { r -> cur.getString(3).split(",").filter { it.isNotBlank() }.forEach { r.src += it } }) } }
            l.ifEmpty { null }
        }
    } catch (e: Exception) { null }

    private fun serpPut(c: Context, q: String, cat: String, pg: Int, rs: List<R>) = try {
        val d = db(c); d.beginTransaction()
        try {
            d.delete("serp", "q=? AND cat=? AND pg=?", arrayOf(q.lowercase(), cat, pg.toString()))
            val now = System.currentTimeMillis()
            rs.forEachIndexed { i, r -> d.insert("serp", null, ContentValues().apply {
                put("q", q.lowercase()); put("cat", cat); put("pg", pg); put("rank", i); put("url", r.url); put("title", r.title)
                put("snip", r.snip); put("src", r.src.joinToString(",")); put("img", r.img); put("ts", now) }) }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    } catch (_: Exception) {}

    // ---------- Scraper ----------
    private val lastHit = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Jeda minimal (+ acak) antar-permintaan ke host yang sama agar tidak terlihat seperti bot. */
    private fun pace(host: String) {
        val gap = 700L + (Math.random() * 500).toLong()
        val wait = synchronized(lastHit) {
            val now = System.currentTimeMillis()
            val at = maxOf(now, (lastHit[host] ?: 0L) + gap)
            lastHit[host] = at
            at - now
        }
        if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) {}
    }

    private fun browserHeaders(b: Request.Builder, ref: String?): Request.Builder = b
        .header("User-Agent", UA)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
        .header("Upgrade-Insecure-Requests", "1")
        .header("Sec-Fetch-Dest", "document").header("Sec-Fetch-Mode", "navigate").header("Sec-Fetch-User", "?1")
        .header("Sec-Fetch-Site", if (ref == null) "none" else "same-origin")
        .apply { if (ref != null) header("Referer", ref) }

    private fun get(url: String, ref: String? = null): String? = try {
        pace(Uri.parse(url).host.orEmpty())
        http.newCall(browserHeaders(Request.Builder().url(url), ref).build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    private fun post(url: String, form: Map<String, String>, ref: String = "https://html.duckduckgo.com/"): String? = try {
        pace(Uri.parse(url).host.orEmpty())
        val fb = okhttp3.FormBody.Builder().also { b -> form.forEach { (k, v) -> b.add(k, v) } }.build()
        http.newCall(browserHeaders(Request.Builder().url(url).post(fb), ref).header("Origin", ref.trimEnd('/')).build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    @Volatile private var app: Context? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Ambil HTML lewat WebView tersembunyi (Chromium asli: TLS, header, dan JS sama dengan Chrome) agar Bing jarang menolak. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun viaWebView(url: String): String? {
        val c = app ?: return null
        val box = java.util.concurrent.LinkedBlockingQueue<String>()
        val ref = java.util.concurrent.atomic.AtomicReference<android.webkit.WebView?>()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        main.post {
            try {
                val w = android.webkit.WebView(c)
                ref.set(w)
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(v: android.webkit.WebView, u: String?) {
                        if (!done.compareAndSet(false, true)) return
                        main.postDelayed({ v.evaluateJavascript("document.documentElement.outerHTML") { r -> box.offer(r ?: "null") } }, 400)
                    }
                }
                w.loadUrl(url, mapOf("Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"))
            } catch (e: Exception) { box.offer("null") }
        }
        val raw = try { box.poll(15, TimeUnit.SECONDS) } catch (e: InterruptedException) { null }
        main.post { try { ref.get()?.let { it.stopLoading(); it.destroy() } } catch (_: Exception) {} }
        if (raw == null) { errs.add("bing.com: WebView habis waktu"); return null }
        return (try { org.json.JSONTokener(raw).nextValue() } catch (e: Exception) { null }) as? String
    }

    private fun getBing(url: String): String? = viaWebView(url)?.takeIf { it.length > 2000 } ?: get(url)

    private fun unBing(h: String): String {
        if ("bing.com/ck" !in h) return h
        val u = Uri.parse(h).getQueryParameter("u") ?: return h
        if (!u.startsWith("a1")) return h
        return try { String(Base64.decode(u.substring(2), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)) } catch (e: Exception) { h }
    }

    private fun bing(q: String, first: Int = 1): List<R> {
        val h = getBing("https://www.bing.com/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=$first") ?: return emptyList()
        val doc = Jsoup.parse(h, "https://www.bing.com/")
        var out = doc.select("li.b_algo, #b_results > li:has(h2 > a)").mapNotNull { e ->
            val a = e.selectFirst("h2 a") ?: return@mapNotNull null
            val u = unBing(a.absUrl("href")); if (!u.startsWith("http")) return@mapNotNull null
            R(u, a.text(), e.selectFirst(".b_caption p, p.b_lineclamp2, p.b_lineclamp3, p.b_lineclamp4, .b_algoSlug, .b_snippet")?.text() ?: "")
        }
        if (out.isEmpty()) { // cadangan: tata letak lain -> ambil semua judul h2 yang berisi tautan keluar
            out = doc.select("h2 a[href]").mapNotNull { a ->
                val u = unBing(a.absUrl("href"))
                if (!u.startsWith("http") || Uri.parse(u).host.orEmpty().endsWith("bing.com") || a.text().isBlank()) return@mapNotNull null
                val box = a.closest("li") ?: a.parent()?.parent()
                R(u, a.text(), box?.selectFirst("p, .b_caption, .b_snippet")?.text() ?: "")
            }.distinctBy { it.url }
        }
        if (out.isEmpty()) {
            DebugLog.add("GATRA", "bing kosong: judul=${doc.title()} h2=${doc.select("h2").size} href=${doc.selectFirst("h2 a")?.attr("href")?.take(120)} wadah=${doc.select("#b_results > *").take(6).joinToString { it.tagName() + "." + it.className() }}")
            errs.add(if ("captcha" in h.lowercase()) "bing.com: meminta verifikasi" else "bing.com: hasil tidak dikenali")
        }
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

    private val ddgNext = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()

    private fun ddgParse(h: String, q: String, p: Int): List<R> {
        val doc = Jsoup.parse(h)
        val nf = doc.select("form").firstOrNull { f -> f.selectFirst("input[name=s]") != null && f.select("input[type=submit]").any { it.attr("value").contains("next", true) } }
            ?: doc.select("form").lastOrNull { it.selectFirst("input[name=s]") != null && it.selectFirst("input[name=vqd]") != null }
        if (nf != null) ddgNext["$q|${p + 1}"] = nf.select("input[type=hidden]").associate { it.attr("name") to it.attr("value") }
        return doc.select("div.result").mapNotNull { e ->
            val a = e.selectFirst("a.result__a") ?: return@mapNotNull null
            var u = a.attr("href"); if (u.startsWith("//")) u = "https:$u"
            Uri.parse(u).getQueryParameter("uddg")?.let { u = it }
            if (!u.startsWith("http") || "duckduckgo.com" in u) return@mapNotNull null
            R(u, a.text(), e.selectFirst(".result__snippet")?.text() ?: "")
        }
    }

    /** DDG halaman ke-[page]: mengikuti formulir "Next" DDG (token disimpan per kata kunci) agar nomor halaman sama dengan Gatra. */
    private fun ddg(q: String, page: Int = 1): List<R> {
        var p = (page downTo 2).firstOrNull { ddgNext.containsKey("$q|$it") } ?: 1
        var out: List<R> = emptyList()
        while (p <= page) {
            val h = if (p == 1) get("https://html.duckduckgo.com/html/?q=${Uri.encode(q)}&kl=id-id")
                    else ddgNext["$q|$p"]?.let { post("https://html.duckduckgo.com/html/", it) }
            if (h == null) { errs.add("duckduckgo.com: halaman $p gagal"); return emptyList() }
            out = ddgParse(h, q, p)
            if (out.isEmpty() && p == 1 && "anomaly" in h) errs.add("duckduckgo.com: meminta verifikasi")
            p++
        }
        return if (out.isEmpty() && page == 1) ddgLite(q) else out
    }

    /** Cadangan bila halaman html DDG kosong/diblokir: versi lite. */
    private fun ddgLite(q: String): List<R> {
        val h = post("https://lite.duckduckgo.com/lite/", mapOf("q" to q, "kl" to "id-id"), "https://lite.duckduckgo.com/") ?: return emptyList()
        val doc = Jsoup.parse(h)
        val sn = doc.select("td.result-snippet").map { it.text() }
        return doc.select("a.result-link").mapIndexedNotNull { i, a ->
            var u = a.attr("href"); if (u.startsWith("//")) u = "https:$u"
            Uri.parse(u).getQueryParameter("uddg")?.let { u = it }
            if (!u.startsWith("http") || "duckduckgo.com" in u) null else R(u, a.text(), sn.getOrNull(i) ?: "")
        }
    }

    private fun images(q: String, page: Int): List<R> {
        val h = get("https://www.bing.com/images/async?q=${Uri.encode(q)}&first=${(page - 1) * 35 + 1}&count=35&mmasync=1&setlang=id&cc=ID") ?: return emptyList()
        return Jsoup.parse(h).select("a.iusc").mapNotNull { a ->
            val m = try { JSONObject(a.attr("m")) } catch (e: Exception) { return@mapNotNull null }
            val t = m.optString("turl").ifEmpty { m.optString("murl") }; if (t.isEmpty()) null else R(m.optString("purl").ifEmpty { m.optString("murl") }, m.optString("t"), "", t)
        }
    }

    private fun ddgImages(q: String, page: Int): List<R> {
        val e = Uri.encode(q)
        val h = get("https://duckduckgo.com/?q=$e&iax=images&ia=images") ?: return emptyList()
        val vqd = Regex("""vqd=["']?([\d-]+)""").find(h)?.groupValues?.get(1) ?: run { errs.add("duckduckgo.com: token gambar tidak ditemukan"); return emptyList() }
        val j = get("https://duckduckgo.com/i.js?l=id-id&o=json&q=$e&vqd=$vqd&f=,,,,,&p=1&s=${(page - 1) * 100}", "https://duckduckgo.com/") ?: return emptyList()
        return try {
            val a = JSONObject(j).optJSONArray("results") ?: return emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val t = o.optString("thumbnail").ifEmpty { o.optString("image") }
                if (t.isEmpty()) null else R(o.optString("url").ifEmpty { o.optString("image") }, o.optString("title"), "", t)
            }
        } catch (e: Exception) { errs.add("duckduckgo.com: gambar tidak dikenali"); emptyList() }
    }

    private fun news(q: String, page: Int): List<R> {
        val h = getBing("https://www.bing.com/news/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=${(page - 1) * 10 + 1}") ?: return emptyList()
        return Jsoup.parse(h, "https://www.bing.com/").select("div.news-card, div.newsitem").mapNotNull { e ->
            val a = e.selectFirst("a.title") ?: return@mapNotNull null
            R(unBing(a.absUrl("href")), a.text(), e.selectFirst(".snippet")?.text() ?: "")
        }
    }

    // ---------- Pencarian + ranking ----------
    private fun norm(u: String) = u.lowercase().substringAfter("://").removePrefix("www.").trimEnd('/')

    /** Gabung tanpa peringkat sendiri: selang-seling per mesin (urutan asli terjaga), duplikat dibuang. */
    private fun weave(lists: List<Pair<String, List<R>>>): List<R> {
        val map = LinkedHashMap<String, R>()
        for (i in 0 until (lists.maxOfOrNull { it.second.size } ?: 0)) for ((n, l) in lists) {
            val r = l.getOrNull(i) ?: continue
            if (r.title.isBlank() && r.img.isEmpty()) continue
            map.getOrPut(norm(r.url)) { r }.src += n
        }
        return map.values.toList()
    }

    private fun simplify(q: String) = q.replace(Regex("""["'+]|(^|\s)-|\b\w+:\S+"""), " ").replace(Regex("\\s+"), " ").trim()

    private fun both(a: () -> List<R>, b: () -> List<R>): List<Pair<String, List<R>>> {
        val (x, y) = runBlocking(Dispatchers.IO) { listOf(async { a() }, async { b() }).awaitAll() }
        return listOf("Bing" to x, "DuckDuckGo" to y)
    }

    private fun search(c: Context, q: String, cat: String, page: Int): List<R> {
        app = c.applicationContext; errs.clear(); notice = ""
        fun fin(r: List<R>): List<R> { notice = errs.distinct().joinToString("; "); return r }
        serpGet(c, q, cat, page)?.let { DebugLog.add("GATRA", "cache q=$q kat=$cat hal=$page hasil=${it.size}"); return fin(it) }
        val sq = simplify(q).takeIf { it.isNotBlank() && it != q }
        var how = "langsung"
        var out: List<R>
        if (cat == "img") {
            out = weave(both({ images(q, page) }, { ddgImages(q, page) }))
            if (out.isEmpty() && sq != null) { how = "kata disederhanakan"; out = weave(both({ images(sq, page) }, { ddgImages(sq, page) })) }
        } else if (cat == "news") {
            out = weave(listOf("Bing" to news(q, page)))
            if (out.isEmpty()) { how = "berita kosong, pakai web"; out = weave(both({ bing(q, (page - 1) * 10 + 1) }, { ddg(q, page) })) }
        } else {
            // Halaman Gatra N = halaman N di Bing dan DuckDuckGo.
            fun web(x: String) = weave(both({ bing(x, (page - 1) * 10 + 1) }, { ddg(x, page) }))
            out = web(if (cat == "edu") "$q (site:ac.id OR site:edu OR site:sch.id)" else q)
            if (out.isEmpty() && cat == "edu") { how = "filter edukasi dilepas"; out = web(q) }
            if (out.isEmpty() && sq != null) { how = "kata disederhanakan"; out = web(sq) }
            if (out.isEmpty()) { how = "Mojeek"; out = weave(listOf("Mojeek" to mojeek(q, (page - 1) * 10 + 1))) }
            if (out.isEmpty()) { how = "indeks lokal"; out = weave(listOf("Lokal" to local(c, q))) }
        }
        DebugLog.add("GATRA", "q=$q kat=$cat hal=$page hasil=${out.size} cara=$how${if (errs.isNotEmpty()) " galat=" + errs.distinct() else ""}")
        if (out.isNotEmpty() && how != "indeks lokal") Thread { serpPut(c, q, cat, page, out); if (cat != "img") save(c, out) }.start()
        if (how != "langsung" && out.isNotEmpty()) errs.add("hasil lewat cadangan: $how")
        return fin(out)
    }

    /** Uji semua bagian mesin cari (dipanggil dari Pengaturan > Debug). Jalankan di thread latar. */
    fun diag(c: Context): String {
        app = c.applicationContext; errs.clear()
        val sb = StringBuilder()
        fun t(n: String, f: () -> String) { val t0 = System.currentTimeMillis(); val r = try { f() } catch (e: Exception) { "GAGAL ${e.javaClass.simpleName}" }
            val l = "$n: $r (${System.currentTimeMillis() - t0} ms)"; sb.appendLine(l); DebugLog.add("UJI", l) }
        t("Server Gatra") { GatraServer.base() }
        t("Ekstensi Gatra Helper") { if (GeckoHost.ext != null) "OK" else "BELUM TERMUAT" }
        t("Bing hal.1") { bing("gatra", 1).size.let { if (it > 0) "OK $it hasil" else "KOSONG" } }
        t("Bing hal.2") { bing("gatra", 11).size.let { if (it > 0) "OK $it hasil" else "KOSONG" } }
        t("DuckDuckGo hal.1") { ddg("gatra", 1).size.let { if (it > 0) "OK $it hasil" else "KOSONG" } }
        t("DuckDuckGo hal.2") { ddg("gatra", 2).size.let { if (it > 0) "OK $it hasil" else "KOSONG" } }
        t("Gambar Bing") { images("gatra", 1).size.let { if (it > 0) "OK $it gambar" else "KOSONG" } }
        t("Gambar DuckDuckGo") { ddgImages("gatra", 1).size.let { if (it > 0) "OK $it gambar" else "KOSONG" } }
        t("Database") { db(c).rawQuery("SELECT (SELECT count(*) FROM pages),(SELECT count(*) FROM serp)", null).use { it.moveToFirst(); "OK ${it.getInt(0)} halaman terindeks, ${it.getInt(1)} baris cache" } }
        t("DNS aman") { if (Doh.enabled) "aktif" else "nonaktif" }
        if (errs.isNotEmpty()) sb.appendLine("Catatan: ${errs.distinct().joinToString("; ")}")
        return sb.toString().trim()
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
.g{display:grid;grid-template-columns:repeat(3,1fr);gap:4px;padding:0 8px}.g img{width:100%;height:110px;object-fit:cover;border-radius:8px}
.pg{display:flex;justify-content:center;flex-wrap:wrap;gap:8px;padding:12px 12px 4px}.pn{min-width:38px;text-align:center;background:#131c33;color:#94a3b8;border-radius:19px;padding:9px 0;font-size:14px;text-decoration:none}.pn.on{background:#0284c7;color:#fff}
.tg{display:inline-block;margin-top:6px;font-size:10px;color:#38bdf8;background:#0b2540;border-radius:8px;padding:1px 7px}.f{margin-top:16px;padding:16px 12px;background:#02040a;text-align:center;font-size:12px;color:#94a3b8}.f a{color:#94a3b8;text-decoration:none;margin:0 8px;line-height:2}"""

    private val cats = listOf("all" to "Semua", "img" to "Gambar", "web" to "Web", "news" to "Berita", "edu" to "Edukasi")

    private fun page(q: String, cat: String, rs: List<R>?, p: Int = 1, note: String = ""): String {
        val sb = StringBuilder("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>${q.h()} - gatra</title><style>$CSS</style></head><body>")
        sb.append("<div class=w><div class=lg>gatra<i></i></div><div class=sb>SEARCH</div>")
        sb.append("<form action='/search'><input type=text name=q value=\"${q.h()}\" placeholder='Cari tahu apa saja' autocomplete=off><input type=hidden name=cat value='$cat'></form></div>")
        if (rs != null) {
            sb.append("<div class=tb>")
            cats.forEach { (k, v) -> sb.append("<a class='t${if (k == cat) " on" else ""}' href='/search?q=${Uri.encode(q)}&cat=$k'>$v</a>") }
            sb.append("</div>")
            if (rs.isEmpty()) {
                sb.append("<div class=n>Tidak ada hasil.${if (note.isNotBlank()) " Penyebab: ${note.h()}." else " Periksa koneksi internet."}</div><div class=tb>")
                val e = Uri.encode(q)
                sb.append("<a class=t href='https://www.bing.com/search?q=$e'>Cari di Bing</a><a class=t href='https://duckduckgo.com/?q=$e'>Cari di DuckDuckGo</a><a class=t href='https://www.google.com/search?q=$e'>Cari di Google</a></div>")
            }
            else {
                sb.append("<div class=n>Halaman $p untuk \"${q.h()}\"</div>")
                if (note.isNotBlank() && rs.size < 8) sb.append("<div class=n>Catatan: ${note.h()}</div>")
            }
            if (cat == "img") {
                sb.append("<div class=g>"); rs.forEach { sb.append("<a href=\"${it.url.h()}\"><img loading=lazy src=\"${it.img.h()}\" alt=\"${it.title.h()}\"></a>") }; sb.append("</div>")
            } else rs.forEach { r ->
                sb.append("<div class=c><div class=s><img src='https://www.google.com/s2/favicons?domain=${r.domain}&sz=64' alt=''><div><b>${r.domain.h()}</b><span>${r.url.h()}</span></div></div>")
                sb.append("<a href=\"${r.url.h()}\">${r.title.h()}</a>${if (r.snip.isNotBlank()) "<p>${r.snip.h()}</p>" else ""}${if (r.src.isNotEmpty()) "<span class=tg>${r.src.joinToString(" · ").h()}</span>" else ""}</div>")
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
            "help" -> "Gatra menampilkan hasil Bing dan DuckDuckGo dengan nomor halaman yang sama, menggabungkannya tanpa duplikat, dan menyimpannya di perangkatmu."
            "feedback" -> "Kirim masukan: isi alamat email atau tautan form kamu di Gatra.kt."
            "privacy" -> "Gatra tidak punya server. Riwayat dan indeks hanya tersimpan di perangkatmu. Kata kunci dikirim ke Bing dan DuckDuckGo untuk mengambil hasil."
            else -> "Gatra disediakan apa adanya, tanpa jaminan. Hasil berasal dari pihak ketiga."
        }
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><style>$CSS</style></head><body><div class=w><div class=lg>gatra<i></i></div><div class=sb>SEARCH</div><p style='margin-top:20px;line-height:1.6'>${t.h()}</p><a class=t href='/'>Kembali</a></div></body></html>"
    }

    fun html(c: Context, u: Uri): String {
        val cat = u.getQueryParameter("cat")?.takeIf { k -> cats.any { it.first == k } } ?: "all"
        val html = when (u.path) {
            "/search" -> u.getQueryParameter("q")?.trim().orEmpty().let { q ->
                val p = u.getQueryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                if (q.isEmpty()) page("", cat, null) else page(q, cat, search(c, q, cat, p), p, notice)
            }
            "/info" -> info(u.getQueryParameter("p"))
            else -> page("", "all", null)
        }
        return html
    }
}

package com.mediaforge.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.webkit.WebResourceResponse
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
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

    private class Db(c: Context) : SQLiteOpenHelper(c, "gatra.db", null, 3) {
        private fun serp(d: SQLiteDatabase) = d.execSQL("CREATE TABLE IF NOT EXISTS serp(q TEXT, cat TEXT, pg INTEGER, rank INTEGER, url TEXT, title TEXT, snip TEXT, src TEXT, img TEXT, ts INTEGER)")
        override fun onCreate(d: SQLiteDatabase) { d.execSQL("CREATE VIRTUAL TABLE pages USING fts4(url, title, body)"); serp(d) }
        override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) { serp(d); d.execSQL("DELETE FROM serp") }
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
    private fun get(url: String, ref: String? = null): String? = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).apply { if (ref != null) header("Referer", ref) }.header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8").build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    private fun post(url: String, form: Map<String, String>): String? = try {
        val fb = okhttp3.FormBody.Builder().also { b -> form.forEach { (k, v) -> b.add(k, v) } }.build()
        http.newCall(Request.Builder().url(url).post(fb).header("User-Agent", UA).header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8").build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    private fun unBing(h: String): String {
        if ("bing.com/ck" !in h) return h
        val u = Uri.parse(h).getQueryParameter("u") ?: return h
        if (!u.startsWith("a1")) return h
        return try { String(Base64.decode(u.substring(2), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)) } catch (e: Exception) { h }
    }

    private fun getUa(url: String, ua: String): String? = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", ua).header("Accept-Language", "id-ID,id;q=0.9,en;q=0.8").build())
            .execute().use { if (it.isSuccessful) it.body?.string() else { errs.add("${Uri.parse(url).host}: HTTP ${it.code}"); null } }
    } catch (e: Exception) { errs.add("${Uri.parse(url).host}: ${e.javaClass.simpleName}"); null }

    private fun bing(q: String, first: Int = 1): List<R> {
        val h = get("https://www.bing.com/search?q=${Uri.encode(q)}&setlang=id&cc=ID&first=$first") ?: return emptyList()
        val items = Jsoup.parse(h).select("li.b_algo, #b_results > li:has(h2)")
        val out = items.mapNotNull { e ->
            val a = e.selectFirst("h2 a[href]") ?: e.selectFirst("a[href]:has(h2)")
                ?: e.select("a[href]").firstOrNull { x -> val hr = x.attr("href"); hr.startsWith("http") && ("bing.com" !in hr || "bing.com/ck" in hr) }
                ?: return@mapNotNull null
            val u = unBing(a.attr("href")); if (!u.startsWith("http")) return@mapNotNull null
            val t = e.selectFirst("h2")?.text().orEmpty().ifBlank { a.text() }
            R(u, t, e.selectFirst(".b_caption p, p.b_lineclamp2, p.b_lineclamp3, p.b_lineclamp4, .b_algoSlug, .b_snippet, p")?.text() ?: "")
        }
        if (out.isEmpty()) {
            errs.add(if ("captcha" in h.lowercase()) "bing.com: meminta verifikasi" else if ("safe-search-block" in h) "bing.com: diblokir SafeSearch" else "bing.com: hasil tidak dikenali")
            items.firstOrNull()?.let { DebugLog.add("GATRA", "bing html: " + it.outerHtml().replace(Regex("\\s+"), " ").take(900)) }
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
        if (out.isEmpty() && page == 1) out = ddgLite(q)
        return out
    }

    private fun bingImgs(q: String, first: Int): List<R> {
        val h = get("https://www.bing.com/images/async?q=${Uri.encode(q)}&first=$first&count=35&mmasync=1&setlang=id&cc=ID") ?: return emptyList()
        return Jsoup.parse(h).select("a.iusc").mapNotNull { a ->
            val m = try { JSONObject(a.attr("m")) } catch (e: Exception) { return@mapNotNull null }
            val t = m.optString("turl").ifEmpty { m.optString("murl") }; if (t.isEmpty()) return@mapNotNull null
            R(m.optString("purl").ifEmpty { m.optString("murl") }, m.optString("t").replace(Regex("[\uE000\uE001]"), ""), m.optString("murl"), t)
        }
    }

    /** Satu halaman Gatra = 3 halaman Bing Images (sekitar 100 gambar). Snip = alamat gambar penuh. */
    private fun images(q: String, page: Int): List<R> =
        runBlocking(Dispatchers.IO) { (0..2).map { k -> async { bingImgs(q, (page - 1) * 105 + k * 35 + 1) } }.awaitAll().flatten() }

    private fun ddgImages(q: String, page: Int): List<R> {
        val e = Uri.encode(q)
        val h = get("https://duckduckgo.com/?q=$e&iax=images&ia=images") ?: return emptyList()
        val vqd = Regex("""vqd=["']?([\d-]+)""").find(h)?.groupValues?.get(1) ?: run { errs.add("duckduckgo.com: token gambar tidak ditemukan"); return emptyList() }
        val j = get("https://duckduckgo.com/i.js?l=id-id&o=json&q=$e&vqd=$vqd&f=,,,,,&p=1&s=${(page - 1) * 100}", "https://duckduckgo.com/") ?: return emptyList()
        return try {
            val a = JSONObject(j).optJSONArray("results") ?: return emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val t = o.optString("thumbnail").ifEmpty { o.optString("image") }
                if (t.isEmpty()) null else R(o.optString("url").ifEmpty { o.optString("image") }, o.optString("title"), o.optString("image"), t)
            }
        } catch (e: Exception) { errs.add("duckduckgo.com: gambar tidak dikenali"); emptyList() }
    }

    private const val UA_PC = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private fun ddgLite(q: String): List<R> {
        val h = get("https://lite.duckduckgo.com/lite/?q=${Uri.encode(q)}&kl=id-id") ?: return emptyList()
        val doc = Jsoup.parse(h); val sn = doc.select("td.result-snippet")
        return doc.select("a.result-link").mapIndexedNotNull { i, a ->
            var u = a.attr("href"); if (u.startsWith("//")) u = "https:$u"
            Uri.parse(u).getQueryParameter("uddg")?.let { u = it }
            if (!u.startsWith("http") || "duckduckgo.com" in u) null else R(u, a.text(), sn.getOrNull(i)?.text() ?: "")
        }
    }

    private fun ddgVideos(q: String, page: Int): List<R> {
        val e = Uri.encode(q)
        val h = get("https://duckduckgo.com/?q=$e&iax=videos&ia=videos") ?: return emptyList()
        val vqd = Regex("""vqd=["']?([\d-]+)""").find(h)?.groupValues?.get(1) ?: run { errs.add("duckduckgo.com: token video tidak ditemukan"); return emptyList() }
        val j = get("https://duckduckgo.com/v.js?l=id-id&o=json&sr=1&q=$e&vqd=$vqd&f=,,,,,&p=1&s=${(page - 1) * 60}", "https://duckduckgo.com/") ?: return emptyList()
        return try {
            val a = JSONObject(j).optJSONArray("results") ?: return emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val u = o.optString("content"); if (!u.startsWith("http")) return@mapNotNull null
                val im = o.optJSONObject("images"); val t = im?.optString("medium").orEmpty().ifEmpty { im?.optString("small").orEmpty() }
                val by = listOf(o.optString("uploader").ifEmpty { o.optString("publisher") }, o.optString("provider")).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                R(u, o.optString("title"), o.optString("duration") + "|" + by, t)
            }
        } catch (e: Exception) { errs.add("duckduckgo.com: video tidak dikenali"); emptyList() }
    }

    private fun ytWalk(o: Any?, out: MutableList<JSONObject>) {
        when (o) {
            is JSONObject -> o.keys().forEach { k -> val v = o.opt(k); if (k == "videoRenderer" && v is JSONObject) out.add(v) else ytWalk(v, out) }
            is JSONArray -> for (i in 0 until o.length()) ytWalk(o.opt(i), out)
        }
    }

    private fun ytText(o: JSONObject?): String {
        if (o == null) return ""
        val s = o.optString("simpleText"); if (s.isNotEmpty()) return s
        val r = o.optJSONArray("runs") ?: return ""
        return (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text").orEmpty() }
    }

    /** Pencarian video YouTube (membaca ytInitialData dari halaman hasil; hanya halaman pertama). */
    private fun youtube(q: String): List<R> {
        val h = getUa("https://www.youtube.com/results?search_query=${Uri.encode(q)}&sp=EgIQAQ%3D%3D&hl=id&gl=ID", UA_PC) ?: return emptyList()
        val s = h.indexOf("ytInitialData = ")
        val st = if (s >= 0) h.indexOf('{', s) else -1
        val en = if (st >= 0) h.indexOf(";</script>", st) else -1
        if (st < 0 || en < 0) { errs.add("youtube.com: data tidak ditemukan"); return emptyList() }
        val vs = mutableListOf<JSONObject>()
        try { ytWalk(JSONObject(h.substring(st, en)), vs) } catch (e: Exception) { errs.add("youtube.com: data tidak dikenali"); return emptyList() }
        return vs.mapNotNull { v ->
            val id = v.optString("videoId"); if (id.isEmpty()) return@mapNotNull null
            val meta = listOf(ytText(v.optJSONObject("ownerText")), ytText(v.optJSONObject("viewCountText")), ytText(v.optJSONObject("publishedTimeText"))).filter { it.isNotBlank() }.joinToString(" · ")
            R("https://www.youtube.com/watch?v=$id", ytText(v.optJSONObject("title")), ytText(v.optJSONObject("lengthText")) + "|" + meta, "https://i.ytimg.com/vi/$id/hqdefault.jpg")
        }
    }

    /** SearXNG (opsional): alamat instance diatur di halaman Sumber. Perlu format JSON aktif di server. */
    private fun searx(base: String, q: String, cat: String, page: Int): List<R> {
        val cs = when (cat) { "img" -> "images"; "vid" -> "videos"; "news" -> "news"; else -> "general" }
        val j = get("$base/search?q=${Uri.encode(q)}&format=json&pageno=$page&language=id&categories=$cs") ?: return emptyList()
        return try {
            val a = JSONObject(j).optJSONArray("results") ?: return emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val u = o.optString("url"); if (!u.startsWith("http")) return@mapNotNull null
                val t = o.optString("title")
                when (cat) {
                    "img" -> { val f = o.optString("img_src"); val th = o.optString("thumbnail_src").ifEmpty { f }; if (th.isEmpty()) null else R(u, t, f, th) }
                    "vid" -> R(u, t, o.optString("length").ifEmpty { o.optString("duration") } + "|" + o.optString("author").ifEmpty { Uri.parse(u).host.orEmpty() }, o.optString("thumbnail").ifEmpty { o.optString("img_src") })
                    else -> R(u, t, o.optString("content"))
                }
            }
        } catch (e: Exception) { errs.add("SearXNG: format JSON tidak dikenali"); emptyList() }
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

    /** Gabung tanpa peringkat sendiri: selang-seling per mesin (urutan asli terjaga), duplikat dibuang. */
    private fun weave(lists: List<Pair<String, List<R>>>, byImg: Boolean = false): List<R> {
        val map = LinkedHashMap<String, R>()
        for (i in 0 until (lists.maxOfOrNull { it.second.size } ?: 0)) for ((n, l) in lists) {
            val r = l.getOrNull(i) ?: continue
            if (r.title.isBlank() && r.img.isEmpty()) continue
            map.getOrPut(if (byImg && r.snip.isNotEmpty()) r.snip else norm(r.url)) { r }.src += n
        }
        return map.values.toList()
    }

    /** Buang gambar yang URL aslinya sudah tampil di halaman sebelumnya untuk query sama (Bing/DDG kerap mengulang hasil saat offset tinggi). */
    private fun dedupAgainstPrevPages(c: Context, q: String, cat: String, page: Int, out: List<R>): List<R> = try {
        val seen = HashSet<String>()
        for (pg in 1 until page) serpGet(c, q, cat, pg)?.forEach { seen.add(norm(it.img.ifEmpty { it.url })) }
        out.filter { norm(it.img.ifEmpty { it.url }) !in seen }
    } catch (e: Exception) { out }

    private fun simplify(q: String) = q.replace(Regex("""["'+]|(^|\s)-|\b\w+:\S+"""), " ").replace(Regex("\\s+"), " ").trim()

    private fun par(l: List<Pair<String, () -> List<R>>>): List<Pair<String, List<R>>> =
        runBlocking(Dispatchers.IO) { l.map { (n, f) -> async { n to (try { f() } catch (e: Exception) { emptyList<R>() }) } }.awaitAll() }

    private fun search(c: Context, q: String, cat: String, page: Int): List<R> {
        errs.clear(); notice = ""
        fun fin(r: List<R>): List<R> { notice = errs.distinct().joinToString("; "); return r }
        serpGet(c, q, cat, page)?.let { DebugLog.add("GATRA", "cache q=$q kat=$cat hal=$page hasil=${it.size}"); return fin(it) }
        val sx = Prefs(c).str("searx").trim().trimEnd('/').takeIf { it.startsWith("http") }.orEmpty()
        fun ex(f: () -> List<R>): List<Pair<String, () -> List<R>>> = if (sx.isEmpty()) emptyList() else listOf("SearXNG" to f)
        val sq = simplify(q).takeIf { it.isNotBlank() && it != q }
        var how = "langsung"
        var out: List<R>
        // Halaman Gatra N = halaman N di setiap mesin.
        fun web(x: String) = weave(par(listOf<Pair<String, () -> List<R>>>("Bing" to { bing(x, (page - 1) * 10 + 1) }, "DuckDuckGo" to { ddg(x, page) }) + ex { searx(sx, x, "web", page) }))
        fun img(x: String) = weave(par(listOf<Pair<String, () -> List<R>>>("Bing" to { images(x, page) }, "DuckDuckGo" to { ddgImages(x, page) }) + ex { searx(sx, x, "img", page) }), true)
        when (cat) {
            "img" -> {
                out = img(q)
                if (out.isEmpty() && sq != null) { how = "kata disederhanakan"; out = img(sq) }
                if (page > 1) out = dedupAgainstPrevPages(c, q, cat, page, out)
            }
            "vid" -> {
                out = weave(par(listOf<Pair<String, () -> List<R>>>("YouTube" to { if (page == 1) youtube(q) else emptyList<R>() }, "DuckDuckGo" to { ddgVideos(q, page) }) + ex { searx(sx, q, "vid", page) }))
            }
            "news" -> {
                out = weave(par(listOf<Pair<String, () -> List<R>>>("Bing" to { news(q, page) }) + ex { searx(sx, q, "news", page) }))
                if (out.isEmpty()) { how = "berita kosong, pakai web"; out = web(q) }
            }
            else -> {
                out = web(q)
                if (out.isEmpty() && sq != null) { how = "kata disederhanakan"; out = web(sq) }
                if (out.isEmpty()) { how = "Mojeek"; out = weave(listOf("Mojeek" to mojeek(q, (page - 1) * 10 + 1))) }
                if (out.isEmpty()) { how = "indeks lokal"; out = weave(listOf("Lokal" to local(c, q))) }
            }
        }
        DebugLog.add("GATRA", "q=$q kat=$cat hal=$page hasil=${out.size} cara=$how${if (errs.isNotEmpty()) " galat=" + errs.distinct() else ""}")
        if (out.isNotEmpty() && how != "indeks lokal") Thread { serpPut(c, q, cat, page, out); if (cat != "img" && cat != "vid") save(c, out) }.start()
        if (how != "langsung" && out.isNotEmpty()) errs.add("hasil lewat cadangan: $how")
        return fin(out)
    }

    /** Uji semua bagian mesin cari (dipanggil dari Pengaturan > Debug). Jalankan di thread latar. */
    fun diag(c: Context): String {
        errs.clear()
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
        t("Video YouTube") { youtube("gatra").size.let { if (it > 0) "OK $it video" else "KOSONG" } }
        t("SearXNG") { val b = Prefs(c).str("searx").trim().trimEnd('/'); if (!b.startsWith("http")) "tidak diatur" else searx(b, "gatra", "web", 1).size.let { if (it > 0) "OK $it hasil" else "KOSONG" } }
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
.tg{display:inline-block;margin-top:6px;font-size:10px;color:#38bdf8;background:#0b2540;border-radius:8px;padding:1px 7px}.f{margin-top:16px;padding:16px 12px;background:#02040a;text-align:center;font-size:12px;color:#94a3b8}.f a{color:#94a3b8;text-decoration:none;margin:0 8px;line-height:2}
[hidden]{display:none!important}
.gi{column-count:2;column-gap:10px;padding:0 10px}.ti{display:block;break-inside:avoid;margin-bottom:14px;text-decoration:none;color:#e8eaed}.ti img{width:100%;min-height:80px;border-radius:14px;display:block;background:#0d1426}.ti span{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;font-size:13px;margin-top:5px;line-height:1.3}.ti em{display:block;font-style:normal;font-size:12px;color:#94a3b8;margin-top:1px}
.vc{display:block;margin:0 12px 16px;text-decoration:none;color:#f8fafc}.th{position:relative}.vc img{width:100%;aspect-ratio:16/9;object-fit:cover;border-radius:12px;background:#0d1426;display:block}.th b{position:absolute;right:6px;bottom:6px;background:rgba(0,0,0,.8);color:#fff;font-size:12px;font-weight:500;border-radius:4px;padding:1px 5px}.vc strong{display:block;font-weight:500;font-size:15px;margin-top:8px;line-height:1.3}.vc small{display:block;font-size:12px;color:#94a3b8;margin-top:3px}
#vw{position:fixed;inset:0;background:#171a21;z-index:9;display:flex;flex-direction:column}.vh{display:flex;align-items:center;gap:12px;padding:12px 14px;background:#202124}.vh img{width:34px;height:34px;border-radius:50%;background:#fff}.vh span{flex:1;font-size:18px;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}.vh button{background:0;border:0;color:#e8eaed;font-size:22px;padding:4px 8px}
#vm{position:absolute;right:12px;top:58px;background:#2d3340;border-radius:12px;z-index:10;overflow:hidden}#vm button{display:block;width:100%;background:0;border:0;color:#e8eaed;font-size:14px;padding:12px 18px;text-align:left}
#vb{flex:1;overflow-y:auto}#vi{width:100%;max-height:72vh;object-fit:contain;background:#000;display:block;min-height:160px}.vtr{display:flex;align-items:center;gap:12px;padding:14px}#vt{flex:1;font-size:19px;line-height:1.3}.ob{background:#a8c7fa;color:#062e6f;border-radius:20px;padding:11px 20px;text-decoration:none;font-size:15px;white-space:nowrap}.va{display:flex;gap:10px;padding:0 14px 14px}.va button{flex:1;background:#2d3340;color:#e8eaed;border:0;border-radius:22px;padding:13px;font-size:15px}.rg{column-count:2;column-gap:6px;padding:4px 8px 24px}.rt{display:block;break-inside:avoid;margin-bottom:6px}.rt img{width:100%;border-radius:12px;display:block;background:#0d1426}
#tt{position:fixed;bottom:28px;left:50%;transform:translateX(-50%);background:#e8eaed;color:#202124;padding:10px 18px;border-radius:20px;font-size:14px;z-index:20}"""

    private val cats = listOf("all" to "Semua", "img" to "Gambar", "vid" to "Video", "web" to "Web", "news" to "Berita")

    private const val VIEWER = """<div id=vw hidden><div class=vh><img id=vfv alt=''><span id=vs></span><button id=vk>&#8942;</button><button id=vx>&#10005;</button></div><div id=vm hidden><button id=vm1>Buka gambar asli</button><button id=vm2>Salin tautan gambar</button></div><div id=vb><img id=vi referrerpolicy=no-referrer alt=''><div class=vtr><div id=vt></div><a id=vo class=ob href='#'>Buka &#8250;</a></div><div class=va><button id=vsh>Bagikan</button><button id=vsv>Simpan</button></div><div id=vr class=rg></div></div></div><div id=tt hidden></div>"""

    private const val VJS = """var cur=-1;
function g(i){return document.getElementById(i)}
function tt(m){var t=g('tt');t.textContent=m;t.hidden=false;clearTimeout(window.tm);window.tm=setTimeout(function(){t.hidden=true},2200)}
function op(i,push){var d=D[i];cur=i;var im=g('vi');im.onerror=function(){im.onerror=null;im.src=d.m};im.src=d.f||d.m;
g('vt').textContent=d.t||d.d;g('vs').textContent=d.d;g('vfv').src='https://www.google.com/s2/favicons?domain='+d.d+'&sz=64';g('vo').href=d.s;g('vm').hidden=true;
var r=g('vr');r.innerHTML='';
for(var j=0;j<D.length;j++){if(j==i)continue;var a=document.createElement('a');a.className='rt';a.href='#';a.setAttribute('data-i',j);var x=document.createElement('img');x.loading='lazy';x.src=D[j].m;a.appendChild(x);r.appendChild(a)}
g('vw').hidden=false;g('vb').scrollTop=0;if(push)history.pushState({v:1},'')}
function cl(){g('vw').hidden=true;g('vi').removeAttribute('src')}
window.addEventListener('popstate',cl);
document.addEventListener('click',function(e){var a=e.target.closest?e.target.closest('a'):null;if(!a)return;
if(a.classList.contains('ti')){e.preventDefault();op(+a.getAttribute('data-i'),true)}
else if(a.classList.contains('rt')){e.preventDefault();op(+a.getAttribute('data-i'),false)}});
g('vx').onclick=function(){history.back()};
g('vk').onclick=function(){g('vm').hidden=!g('vm').hidden};
g('vsh').onclick=function(){var d=D[cur];fetch('/share?u='+encodeURIComponent(d.s)+'&t='+encodeURIComponent(d.t)).catch(function(){tt('Gagal membagikan')})};
g('vsv').onclick=function(){var d=D[cur];tt('Menyimpan...');fetch('/save?u='+encodeURIComponent(d.f||d.m)+'&n='+encodeURIComponent(d.t)+'&r='+encodeURIComponent(d.s)).then(function(r){return r.json()}).then(function(j){tt(j.msg)}).catch(function(){tt('Gagal menyimpan')})};
g('vm1').onclick=function(){var d=D[cur];location.href=d.f||d.m};
g('vm2').onclick=function(){var d=D[cur];g('vm').hidden=true;if(navigator.clipboard){navigator.clipboard.writeText(d.f||d.m).then(function(){tt('Tautan disalin')},function(){tt('Gagal menyalin')})}else{tt('Tidak didukung')}};"""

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
            when (cat) {
                "img" -> {
                    val arr = JSONArray()
                    sb.append("<div class=gi>")
                    rs.forEachIndexed { i, r ->
                        arr.put(JSONObject().put("t", r.title).put("s", r.url).put("f", r.snip).put("m", r.img).put("d", r.domain))
                        sb.append("<a class=ti href=\"${r.url.h()}\" data-i=$i><img loading=lazy src=\"${r.img.h()}\" alt=\"\"><span>${r.title.h()}</span><em>${r.domain.h()}</em></a>")
                    }
                    sb.append("</div>")
                    if (rs.isNotEmpty()) sb.append(VIEWER).append("<script>D=").append(arr.toString().replace("</", "<\\/")).append(";").append(VJS).append("</script>")
                }
                "vid" -> rs.forEach { r ->
                    val dur = r.snip.substringBefore('|', ""); val meta = r.snip.substringAfter('|', "")
                    sb.append("<a class=vc href=\"${r.url.h()}\"><div class=th><img loading=lazy referrerpolicy=no-referrer src=\"${r.img.h()}\" alt=\"\">${if (dur.isNotBlank()) "<b>${dur.h()}</b>" else ""}</div><strong>${r.title.h()}</strong><small>${meta.h()}</small></a>")
                }
                else -> rs.forEach { r ->
                    sb.append("<div class=c><div class=s><img src='https://www.google.com/s2/favicons?domain=${r.domain}&sz=64' alt=''><div><b>${r.domain.h()}</b><span>${r.url.h()}</span></div></div>")
                    sb.append("<a href=\"${r.url.h()}\">${r.title.h()}</a>${if (r.snip.isNotBlank()) "<p>${r.snip.h()}</p>" else ""}${if (r.src.isNotEmpty()) "<span class=tg>${r.src.joinToString(" · ").h()}</span>" else ""}</div>")
                }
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
        sb.append("<div class=f><div style='margin-bottom:8px'>Indonesia</div><a href='/info?p=src'>Sumber</a><a href='/info?p=help'>Bantuan</a><a href='/info?p=feedback'>Kirim masukan</a><a href='/info?p=privacy'>Privasi</a><a href='/info?p=terms'>Persyaratan</a></div></body></html>")
        return sb.toString()
    }

    private fun shell(body: String) = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><style>$CSS</style></head><body><div class=w><div class=lg>gatra<i></i></div><div class=sb>SEARCH</div>$body<p><a class=t href='/'>Kembali</a></p></div></body></html>"

    private fun info(p: String?): String {
        val t = when (p) {
            "help" -> "Gatra menampilkan hasil Bing dan DuckDuckGo (serta SearXNG bila diatur) dengan nomor halaman yang sama, menggabungkannya tanpa duplikat, dan menyimpannya di perangkatmu. Video diambil dari YouTube dan DuckDuckGo."
            "feedback" -> "Kirim masukan: isi alamat email atau tautan form kamu di Gatra.kt."
            "privacy" -> "Gatra tidak punya server. Riwayat dan indeks hanya tersimpan di perangkatmu. Kata kunci dikirim ke Bing, DuckDuckGo, YouTube, dan SearXNG (jika diatur) untuk mengambil hasil."
            else -> "Gatra disediakan apa adanya, tanpa jaminan. Hasil berasal dari pihak ketiga."
        }
        return shell("<p style='margin-top:20px;line-height:1.6'>${t.h()}</p>")
    }

    private fun srcPage(c: Context, msg: String): String {
        val cur = Prefs(c).str("searx")
        return shell("<p style='margin-top:20px;line-height:1.6'>Sumber hasil: Bing dan DuckDuckGo (selalu aktif), YouTube untuk video, dan SearXNG (opsional).</p>" +
            "<form action='/set'><input type=text name=searx value=\"${cur.h()}\" placeholder='https://alamat-searxng-kamu.org'><button class=m type=submit style='width:100%;margin:12px 0'>Simpan</button></form>" +
            "<p style='font-size:12.5px;color:#94a3b8;line-height:1.5'>Kosongkan untuk menonaktifkan. Server SearXNG harus mengizinkan format JSON (search.formats berisi json).</p>" +
            (if (msg.isNotBlank()) "<div class=n>${msg.h()}</div>" else ""))
    }

    private val dl by lazy { Http.download() }

    private fun json(ok: Boolean, msg: String) = JSONObject().put("ok", ok).put("msg", msg).toString()

    /** Simpan gambar ke Galeri (Pictures/Gatra) lewat MediaStore. */
    private fun saveImage(c: Context, url: String, name: String, ref: String): String {
        if (!url.startsWith("http")) return json(false, "Alamat gambar tidak valid")
        return try {
            val rq = Request.Builder().url(url).header("User-Agent", UA).apply { if (ref.startsWith("http")) header("Referer", ref) }.build()
            dl.newCall(rq).execute().use { rs ->
                if (!rs.isSuccessful) return@use json(false, "Gagal mengunduh (HTTP ${rs.code})")
                val ct = rs.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                if (!ct.startsWith("image/")) return@use json(false, "Bukan berkas gambar")
                val ext = when { "png" in ct -> "png"; "webp" in ct -> "webp"; "gif" in ct -> "gif"; else -> "jpg" }
                val base = name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifBlank { "gambar" }
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$base ${System.currentTimeMillis() % 100000}.$ext")
                    put(MediaStore.Images.Media.MIME_TYPE, ct)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Gatra")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return@use json(false, "Tidak bisa membuat berkas")
                val out = c.contentResolver.openOutputStream(uri) ?: return@use json(false, "Tidak bisa menulis berkas")
                out.use { o -> rs.body?.byteStream()?.copyTo(o) }
                c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                DebugLog.add("UNDUH", "gambar disimpan: $base.$ext")
                json(true, "Tersimpan di Galeri (Pictures/Gatra)")
            }
        } catch (e: Exception) { json(false, "Gagal: ${e.javaClass.simpleName}") }
    }

    private fun shareLink(c: Context, url: String, title: String): String = try {
        val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url); putExtra(Intent.EXTRA_SUBJECT, title) }
        c.startActivity(Intent.createChooser(i, "Bagikan").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        json(true, "")
    } catch (e: Exception) { json(false, "Gagal membagikan") }

    fun html(c: Context, u: Uri): String {
        val cat = u.getQueryParameter("cat")?.takeIf { k -> cats.any { it.first == k } } ?: "all"
        val html = when (u.path) {
            "/search" -> u.getQueryParameter("q")?.trim().orEmpty().let { q ->
                val p = u.getQueryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                if (q.isEmpty()) page("", cat, null) else page(q, cat, search(c, q, cat, p), p, notice)
            }
            "/save" -> saveImage(c, u.getQueryParameter("u").orEmpty(), u.getQueryParameter("n").orEmpty(), u.getQueryParameter("r").orEmpty())
            "/share" -> shareLink(c, u.getQueryParameter("u").orEmpty(), u.getQueryParameter("t").orEmpty())
            "/set" -> {
                Prefs(c).setStr("searx", u.getQueryParameter("searx")?.trim().orEmpty())
                try { db(c).execSQL("DELETE FROM serp") } catch (_: Exception) {}
                srcPage(c, "Tersimpan. Cache hasil lama dihapus.")
            }
            "/info" -> if (u.getQueryParameter("p") == "src") srcPage(c, "") else info(u.getQueryParameter("p"))
            else -> page("", "all", null)
        }
        return html
    }
}

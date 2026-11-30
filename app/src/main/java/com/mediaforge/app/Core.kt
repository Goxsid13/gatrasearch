package com.mediaforge.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

// ---------- Model & util ----------
enum class StreamType { DIRECT, HLS, DASH }
enum class TaskStatus { QUEUED, DOWNLOADING, MERGING, DONE, FAILED, PROTECTED, PAUSED }

data class DetectedVideoStream(
    val url: String, val type: StreamType, val headers: Map<String, String>, val pageUrl: String,
    val title: String = "", val thumb: String = ""
)

data class VideoQualityOption(
    val label: String, val url: String, val bandwidth: Long, val durationSec: Double,
    val sizeBytes: Long?, val audioUrl: String? = null, val repId: String? = null
) {
    val estimate: Long? get() = sizeBytes ?: if (bandwidth > 0 && durationSec > 0) (bandwidth * durationSec / 8).toLong() else null
}

data class DownloadTaskUiState(
    val id: String, val title: String, val progress: Float = 0f, val status: TaskStatus = TaskStatus.QUEUED,
    val uri: String? = null, val thumb: String = "", val referer: String = "", val detail: String = "",
    val total: Long? = null, val fileName: String = "", val speed: Long = 0L, val error: String = ""
)

fun Long.formatBytes(): String = when {
    this >= 1L shl 30 -> "%.2f GB".format(this / 1073741824.0)
    this >= 1L shl 20 -> "%.0f MB".format(this / 1048576.0)
    else -> "%.0f KB".format(this / 1024.0)
}

fun Double.fmtDur(): String { val s = toInt(); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

fun resolveUrl(base: String, u: String): String = URL(URL(base), u).toString()
fun hostOf(u: String): String = runCatching { URL(u).host }.getOrNull() ?: ""

// ---------- Ad-blocker + hook halaman ----------
object AdBlocker {
    private val hosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "adnxs.com", "taboola.com", "outbrain.com", "popads.net", "propellerads.com", "exoclick.com",
        "juicyads.com", "trafficjunky.com", "adsterra.com", "popcash.net", "onclickads.net"
    )

    fun isAd(url: String): Boolean {
        val h = runCatching { URL(url).host }.getOrNull() ?: return false
        return hosts.any { h == it || h.endsWith(".$it") }
    }

    private const val CSS = "ins.adsbygoogle,.ad-banner,.ad-overlay,.adsbox,[id^=google_ads]," +
        "iframe[src*=doubleclick],iframe[src*=googlesyndication]{display:none!important}"

    /** Dijalankan di document-start: sembunyikan iklan, blok popup, hook fetch/XHR (manifest tanpa ekstensi), pantau <video>. */
    val PAGE_JS = """(function(){
  if(window.__vdl)return;window.__vdl=1;
  var on=function(){try{return VDL.adOn()}catch(e){return true}};
  var rep=function(u,t){try{if(/mpegurl|dash\+xml/i.test(t||''))VDL.found(u,t)}catch(e){}};
  var ff=window.fetch;
  if(ff)window.fetch=function(){return ff.apply(this,arguments).then(function(r){try{rep(r.url,r.headers.get('content-type'))}catch(e){}return r})};
  var xo=XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open=function(m,u){var x=this;x.addEventListener('readystatechange',function(){if(x.readyState==2)rep(x.responseURL||u,x.getResponseHeader('content-type'))});return xo.apply(this,arguments)};
  var dk=function(){try{return VDL.desk()}catch(e){return false}};
  var vp=function(){if(dk())return;var m=document.querySelector('meta[name=viewport]');if(!m)return;var c=m.getAttribute('content')||'';if(/minimum-scale=1(\.0)?(,|$)/.test(c)&&/width=/.test(c))return;c=c.replace(/,?\s*(minimum-scale|initial-scale)\s*=\s*[^,]*/g,'');if(!/width=/.test(c))c='width=device-width'+(c?', '+c:'');m.setAttribute('content',c+', initial-scale=1, minimum-scale=1')};
  vp();document.addEventListener('DOMContentLoaded',vp);window.addEventListener('load',vp);
  try{new MutationObserver(vp).observe(document,{childList:true,subtree:true})}catch(e){}
  var wo=window.open;window.open=function(){return on()?null:wo.apply(window,arguments)};
  var css='$CSS';
  var st=function(){if(!on()||document.getElementById('__vdlcss'))return;var s=document.createElement('style');s.id='__vdlcss';s.textContent=css;(document.head||document.documentElement).appendChild(s)};
  st();document.addEventListener('DOMContentLoaded',st);
  var lm='';setInterval(function(){try{var q=function(s){var e=document.querySelector(s);return e?(e.content||''):''};var v=document.querySelector('video[poster]');var t=q('meta[property="og:title"]')||document.title||'';var p=(v&&v.poster)||q('meta[property="og:image"]')||q('meta[name="twitter:image"]');var k=t+'|'+p;if(k!==lm){lm=k;VDL.meta(t,p)}}catch(e){}},2000);
  setInterval(function(){document.querySelectorAll('video').forEach(function(v){var s=v.currentSrc||v.src;if(s&&s.indexOf('http')===0)VDL.found(s,'')})},1500);
})();"""
}

class JsBridge(private val c: SniffingClient) {
    @JavascriptInterface fun adOn() = c.active()
    @JavascriptInterface fun desk() = c.desktop
    @JavascriptInterface fun found(url: String, type: String) = c.report(url, type)
    @JavascriptInterface fun meta(title: String, thumb: String) = c.meta(title, thumb)
}

// ---------- WebView client + sniffer ----------
class SniffingClient(
    private val onAd: () -> Unit,
    private val onStream: (DetectedVideoStream) -> Unit,
    private val onPage: (String) -> Unit,
    private val onLoading: (Boolean) -> Unit = {},
    private val onMeta: (String, String) -> Unit = { _, _ -> }
) : WebViewClient() {
    @Volatile var adBlock = true
    @Volatile var desktop = false
    @Volatile var allow: Set<String> = emptySet() // situs yang dikecualikan dari ad-block
    fun active() = adBlock && hostOf(pageUrl) !in allow
    @Volatile var httpsOnly = false
    @Volatile var ua = ""
    @Volatile var proxyUser = ""
    @Volatile var proxyPass = ""
    private var authTries = 0

    override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
        if (proxyUser.isNotBlank() && authTries < 3) { authTries++; handler?.proceed(proxyUser, proxyPass) }
        else { authTries = 0; handler?.cancel() }
    }
    @Volatile private var pageUrl = ""
    @Volatile private var pTitle = ""
    @Volatile private var pThumb = ""
    private val siteSuffix = Regex("""\s*[-|–—]\s*[\w.]+\.\w{2,}\s*$""")

    fun meta(title: String, thumb: String) {
        val t = title.replace(siteSuffix, "").trim()
        if (t.isNotEmpty()) pTitle = t
        if (thumb.startsWith("http")) pThumb = thumb
        onMeta(pTitle, pThumb)
    }
    private val rx = Regex("""\.(mp4|webm|mkv|mov|m3u8|mpd)(\?|$)""", RegexOption.IGNORE_CASE)
    private val segRx = Regex("""(^|[/_.-])(seg(ment)?|frag(ment)?|chunk|init)[-_]?\d*\.(mp4|m4s)""", RegexOption.IGNORE_CASE)

    fun report(u: String, ctype: String, reqHeaders: Map<String, String> = emptyMap()) {
        val ext = rx.find(u)?.groupValues?.get(1)?.lowercase()
        val t = when {
            ctype.contains("mpegurl", true) || ext == "m3u8" -> StreamType.HLS
            ctype.contains("dash+xml", true) || ext == "mpd" -> StreamType.DASH
            ext != null && !segRx.containsMatchIn(u.substringBefore('?')) -> StreamType.DIRECT
            else -> return
        }
        onStream(DetectedVideoStream(u, t, reqHeaders + mapOf(
            "Cookie" to (CookieManager.getInstance().getCookie(u) ?: ""),
            "Referer" to pageUrl, "User-Agent" to ua
        ), pageUrl, pTitle, pThumb))
    }

    override fun onPageStarted(v: WebView, url: String, f: Bitmap?) {
        pageUrl = url; pTitle = ""; pThumb = ""; onPage(url); onLoading(true)
        v.evaluateJavascript(AdBlocker.PAGE_JS, null) // fallback bila document-start script tak didukung
    }

    override fun onPageFinished(v: WebView, url: String) {
        v.evaluateJavascript(AdBlocker.PAGE_JS, null); onLoading(false)
        if (pTitle.isEmpty()) meta(v.title ?: "", "")
    }

    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
        val u = r.url.toString()
        if (httpsOnly && u.startsWith("http://")) { v.loadUrl("https://" + u.removePrefix("http://")); return true }
        return !u.startsWith("http") || (active() && AdBlocker.isAd(u))
    }

    override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
        val u = r.url.toString()
        if (Gatra.isGatra(u)) return Gatra.serve(v.context, r.url)
        if (active() && AdBlocker.isAd(u)) {
            onAd(); return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        report(u, "", r.requestHeaders)
        return null
    }
}

// ---------- Fullscreen player ----------
class FullscreenChrome(private val act: Activity) : WebChromeClient() {
    private var view: View? = null
    private var cb: CustomViewCallback? = null
    val active get() = view != null

    private fun bars() = WindowCompat.getInsetsController(act.window, act.window.decorView)

    override fun onShowCustomView(v: View, c: CustomViewCallback) {
        if (view != null) { c.onCustomViewHidden(); return }
        view = v; cb = c
        v.setBackgroundColor(0xFF000000.toInt())
        (act.window.decorView as FrameLayout).addView(v, FrameLayout.LayoutParams(-1, -1))
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        bars().apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onHideCustomView() {
        view?.let { (act.window.decorView as FrameLayout).removeView(it) }
        view = null; cb?.onCustomViewHidden(); cb = null
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        bars().show(WindowInsetsCompat.Type.systemBars())
    }
}

@SuppressLint("SetJavaScriptEnabled")
fun WebView.setup(client: SniffingClient, chrome: WebChromeClient) {
    settings.apply {
        javaScriptEnabled = true; domStorageEnabled = true
        useWideViewPort = true; loadWithOverviewMode = true
        mediaPlaybackRequiresUserGesture = false
        setSupportMultipleWindows(false); javaScriptCanOpenWindowsAutomatically = false
    }
    client.ua = settings.userAgentString
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    addJavascriptInterface(JsBridge(client), "VDL")
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        WebViewCompat.addDocumentStartJavaScript(this, AdBlocker.PAGE_JS, setOf("*"))
    webViewClient = client; webChromeClient = chrome
}

// ---------- HLS ----------
data class Seg(val url: String, val key: String?, val iv: String?, val seq: Long)
data class MediaPlaylist(val segments: List<Seg>, val duration: Double, val init: String?, val drm: Boolean)

object HlsParser {
    private fun attr(l: String, k: String) =
        Regex("""(?:^|[:,])$k=("([^"]*)"|[^,]*)""").find(l)?.let { it.groupValues[2].ifEmpty { it.groupValues[1] } }

    fun parseMaster(t: String, base: String): List<VideoQualityOption> {
        val lines = t.lines().map { it.trim() }
        val audios = lines.filter { it.startsWith("#EXT-X-MEDIA") && attr(it, "TYPE") == "AUDIO" && attr(it, "URI") != null }
        val audio = (audios.firstOrNull { attr(it, "DEFAULT") == "YES" } ?: audios.firstOrNull())
            ?.let { resolveUrl(base, attr(it, "URI")!!) }
        return lines.withIndex().filter { it.value.startsWith("#EXT-X-STREAM-INF") }.map { (i, l) ->
            val bw = attr(l, "BANDWIDTH")?.toLongOrNull() ?: 0L
            val h = attr(l, "RESOLUTION")?.substringAfter('x')
            val uri = lines.drop(i + 1).first { it.isNotEmpty() && !it.startsWith("#") }
            VideoQualityOption(
                h?.let { "${it}p" } ?: "${bw / 1000}kbps", resolveUrl(base, uri), bw, 0.0, null,
                audioUrl = if (attr(l, "AUDIO") != null) audio else null
            )
        }.sortedByDescending { it.bandwidth }
    }

    fun parseMedia(t: String, base: String): MediaPlaylist {
        var dur = 0.0; var seq = 0L; var key: String? = null; var iv: String? = null
        var init: String? = null; var drm = false
        val segs = mutableListOf<Seg>()
        for (raw in t.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF:") -> dur += l.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-MAP:") -> init = attr(l, "URI")?.let { resolveUrl(base, it) }
                l.startsWith("#EXT-X-KEY:") -> {
                    val m = attr(l, "METHOD")
                    if (m == "NONE") { key = null; iv = null }
                    else if (m == "AES-128" && (attr(l, "KEYFORMAT") ?: "identity") == "identity") {
                        key = attr(l, "URI")?.let { resolveUrl(base, it) }; iv = attr(l, "IV")
                    } else drm = true // SAMPLE-AES / Widevine / FairPlay
                }
                l.isNotEmpty() && !l.startsWith("#") -> segs += Seg(resolveUrl(base, l), key, iv, seq + segs.size)
            }
        }
        return MediaPlaylist(segs, dur, init, drm)
    }
}

// ---------- DASH ----------
data class DashRep(val id: String, val bw: Long, val h: Int, val audio: Boolean, val urls: List<String>)
data class DashManifest(val reps: List<DashRep>, val duration: Double, val drm: Boolean)

object DashParser {
    private fun Element.kids(n: String) = (0 until childNodes.length).map { childNodes.item(it) }
        .filterIsInstance<Element>().filter { it.tagName.substringAfter(':') == n }
    private fun Element.a(k: String): String? = getAttribute(k).ifEmpty { null }
    private fun Element.baseUrl(parent: String) = kids("BaseURL").firstOrNull()?.textContent?.trim()?.let { resolveUrl(parent, it) } ?: parent

    private fun iso(s: String?): Double {
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?""").find(s ?: return 0.0) ?: return 0.0
        val (h, mi, sec) = m.destructured
        return (h.toIntOrNull() ?: 0) * 3600.0 + (mi.toIntOrNull() ?: 0) * 60 + (sec.toDoubleOrNull() ?: 0.0)
    }

    fun parse(xml: String, mpdUrl: String): DashManifest {
        val mpd = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        val period = mpd.kids("Period").first() // multi-period: hanya Period pertama
        val total = iso(period.a("duration")).takeIf { it > 0 } ?: iso(mpd.a("mediaPresentationDuration"))
        val base = period.baseUrl(mpd.baseUrl(mpdUrl))
        var drm = false
        val reps = mutableListOf<DashRep>()
        for (set in period.kids("AdaptationSet")) {
            if (set.kids("ContentProtection").isNotEmpty()) drm = true
            val sb = set.baseUrl(base)
            for (r in set.kids("Representation")) {
                if (r.kids("ContentProtection").isNotEmpty()) drm = true
                val mime = r.a("mimeType") ?: set.a("mimeType") ?: ""
                val ct = set.a("contentType") ?: ""
                val audio = mime.startsWith("audio") || ct == "audio"
                if (!audio && !(mime.startsWith("video") || ct == "video")) continue
                val id = r.a("id") ?: ""; val bw = r.a("bandwidth")?.toLongOrNull() ?: 0L
                val urls = segments(r, set, r.baseUrl(sb), id, bw, total)
                if (urls.isNotEmpty()) reps += DashRep(id, bw, r.a("height")?.toIntOrNull() ?: 0, audio, urls)
            }
        }
        return DashManifest(reps, total, drm)
    }

    fun options(m: DashManifest, mpdUrl: String): List<VideoQualityOption> {
        val aBw = m.reps.filter { it.audio }.maxOfOrNull { it.bw } ?: 0L
        return m.reps.filter { !it.audio }.sortedByDescending { it.bw }.map {
            VideoQualityOption(if (it.h > 0) "${it.h}p" else "${it.bw / 1000}kbps", mpdUrl, it.bw + aBw, m.duration, null, repId = it.id)
        }
    }

    private val tplRx = Regex("""\$(RepresentationID|Number|Bandwidth|Time)(?:%0(\d+)d)?\$""")

    private fun segments(r: Element, set: Element, base: String, id: String, bw: Long, total: Double): List<String> {
        val tpl = r.kids("SegmentTemplate").firstOrNull() ?: set.kids("SegmentTemplate").firstOrNull()
        if (tpl != null) {
            fun fill(t: String, n: Long, time: Long) = resolveUrl(base, tplRx.replace(t) { m ->
                val v = when (m.groupValues[1]) {
                    "RepresentationID" -> id; "Bandwidth" -> bw.toString(); "Number" -> n.toString(); else -> time.toString()
                }
                m.groupValues[2].toIntOrNull()?.let { v.padStart(it, '0') } ?: v
            })
            val out = mutableListOf<String>()
            tpl.a("initialization")?.let { out += fill(it, 0, 0) }
            val media = tpl.a("media") ?: return out
            val ts = tpl.a("timescale")?.toDoubleOrNull() ?: 1.0
            val start = tpl.a("startNumber")?.toLongOrNull() ?: 1L
            val tl = tpl.kids("SegmentTimeline").firstOrNull()
            if (tl != null) {
                var time = 0L; var n = start
                for (s in tl.kids("S")) {
                    s.a("t")?.toLongOrNull()?.let { time = it }
                    val d = s.a("d")?.toLongOrNull() ?: continue
                    val rp = s.a("r")?.toIntOrNull() ?: 0
                    val times = if (rp < 0) Math.ceil((total * ts - time) / d).toInt() else rp + 1
                    repeat(times) { out += fill(media, n++, time); time += d }
                }
            } else {
                val d = tpl.a("duration")?.toDoubleOrNull() ?: return out
                val count = Math.ceil(total / (d / ts)).toInt()
                for (i in 0 until count) out += fill(media, start + i, (i * d).toLong())
            }
            return out
        }
        val sl = r.kids("SegmentList").firstOrNull() ?: set.kids("SegmentList").firstOrNull()
        if (sl != null) {
            val out = mutableListOf<String>()
            sl.kids("Initialization").firstOrNull()?.a("sourceURL")?.let { out += resolveUrl(base, it) }
            sl.kids("SegmentURL").forEach { e -> e.a("media")?.let { out += resolveUrl(base, it) } }
            return out
        }
        // SegmentBase / on-demand: satu file utuh
        val single = r.kids("SegmentBase").isNotEmpty() || set.kids("SegmentBase").isNotEmpty() || r.kids("BaseURL").isNotEmpty()
        return if (single) listOf(base) else emptyList()
    }
}

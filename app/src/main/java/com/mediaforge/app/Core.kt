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
    val total: Long? = null, val fileName: String = "", val speed: Long = 0L, val error: String = "", val space: String = ""
)

fun Long.formatBytes(): String = when {
    this >= 1L shl 30 -> "%.2f GB".format(this / 1073741824.0)
    this >= 1L shl 20 -> "%.0f MB".format(this / 1048576.0)
    else -> "%.0f KB".format(this / 1024.0)
}

fun Double.fmtDur(): String { val s = toInt(); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

fun resolveUrl(base: String, u: String): String = URL(URL(base), u).toString()
fun hostOf(u: String): String = runCatching { URL(u).host }.getOrNull() ?: ""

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

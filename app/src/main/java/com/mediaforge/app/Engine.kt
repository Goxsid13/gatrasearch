package com.mediaforge.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.CookieManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit
import okhttp3.Request
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

typealias Progress = (TaskStatus, Float) -> Unit

/** Klien unduhan: HTTP/1.1 agar tiap permintaan paralel memakai koneksi TCP sendiri (bukan 1 koneksi HTTP/2 bersama). */
object Http {
    fun download(): OkHttpClient = OkHttpClient.Builder().dns(DohDns)
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
}

class DownloadEngine(private val ctx: Context, private val http: OkHttpClient) {

    // Cookie diambil ulang dari WebView tiap request (sesi/token cookie tetap segar).
    private fun req(u: String, h: Map<String, String>) = Request.Builder().url(u).apply {
        h.forEach { (k, v) -> if (v.isNotEmpty() && !k.equals("Range", true) && !k.equals("Cookie", true)) header(k, v) }
        (CookieManager.getInstance().getCookie(u) ?: h["Cookie"])?.takeIf { it.isNotEmpty() }?.let { header("Cookie", it) }
    }.build()

    private suspend fun get(u: String, h: Map<String, String>): ByteArray = withContext(Dispatchers.IO) {
        var err: Exception? = null
        repeat(4) { i ->
            try {
                val b = http.newCall(req(u, h)).execute().use {
                    if (!it.isSuccessful) throw HttpErr(it.code)
                    it.body!!.bytes()
                }
                Throttle.take(b.size)
                return@withContext b
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is HttpErr && !httpRetry(e.code)) throw e
                err = e; delay(500L * (i + 1))
            }
        }
        throw err!!
    }

    private suspend fun headLen(u: String, h: Map<String, String>): Long? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(req(u, h).newBuilder().head().build()).execute()
                .use { it.header("Content-Length")?.toLongOrNull() }
        }.getOrNull()
    }

    private suspend fun length(s: DetectedVideoStream) = headLen(s.url, s.headers)

    suspend fun loadOptions(s: DetectedVideoStream): List<VideoQualityOption> = when (s.type) {
        StreamType.DIRECT -> listOf(VideoQualityOption("Original", s.url, 0, 0.0, length(s)))
        StreamType.HLS -> runCatching {
            val t = get(s.url, s.headers).decodeToString()
            if ("#EXT-X-STREAM-INF" in t) {
                val v = HlsParser.parseMaster(t, s.url)
                val d = HlsParser.parseMedia(get(v.first().url, s.headers).decodeToString(), v.first().url).duration
                v.map { it.copy(durationSec = d) }
            } else {
                val mp = HlsParser.parseMedia(t, s.url)
                // perkiraan ukuran: ukuran segmen pertama x jumlah segmen
                val est = mp.segments.firstOrNull()?.let { headLen(it.url, s.headers) }?.times(mp.segments.size)
                val bw = if (est != null && mp.duration > 0) (est * 8 / mp.duration).toLong() else 0L
                listOf(VideoQualityOption("Auto", s.url, bw, mp.duration, null))
            }
        }.getOrDefault(emptyList())
        StreamType.DASH -> runCatching {
            val m = DashParser.parse(get(s.url, s.headers).decodeToString(), s.url)
            if (m.drm) emptyList() else DashParser.options(m, s.url)
        }.getOrDefault(emptyList())
    }

    /** Folder kerja per tugas: dipertahankan saat jeda/gagal agar bisa dilanjutkan. */
    fun discard(id: String) { AppScope.scope.launch(Dispatchers.IO) { File(ctx.cacheDir, "dl/$id").deleteRecursively() } }
    fun discardAll() { AppScope.scope.launch(Dispatchers.IO) { File(ctx.cacheDir, "dl").deleteRecursively() } }

    suspend fun download(
        s: DetectedVideoStream, o: VideoQualityOption, name: String, id: String, up: Progress,
        onError: (String) -> Unit = {}, onSaved: (String) -> Unit = {}
    ) {
        val dir = File(ctx.cacheDir, "dl/$id").apply { mkdirs() }
        var attempt = 0
        DebugLog.add("UNDUH", "mulai: $name")
        while (true) {
            try {
                once(s, o, name, dir, up, onSaved)
                dir.deleteRecursively()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attempt++
                DebugLog.add("UNDUH", "error percobaan $attempt: ${e.javaClass.simpleName}: ${e.message} • $name")
                if (attempt >= 3 || !retryable(e)) { onError(friendlyError(e)); up(TaskStatus.FAILED, 0f); return }
                onError("Koneksi bermasalah, mencoba lagi ($attempt/3)…")
                delay(2000L * attempt)
            }
        }
    }

    private suspend fun once(s: DetectedVideoStream, o: VideoQualityOption, name: String, dir: File, up: Progress, onSaved: (String) -> Unit) {
        fun f(n: String) = File(dir, n)
        val parts: List<File> = when (s.type) {
            StreamType.DIRECT -> listOf(f("d").also { direct(s, it, up) })
            StreamType.HLS -> hls(o, s, ::f, up) ?: return
            StreamType.DASH -> dash(o, s, ::f, up) ?: return
        }
        up(TaskStatus.MERGING, 0f)
        val saved: String = if (s.type == StreamType.DIRECT) {
            val e = s.url.substringBefore('?').substringAfterLast('.', "mp4").lowercase()
            save(parts[0], name, if (e in setOf("mp4", "webm", "mkv", "mov")) e else "mp4")
        } else {
            val out = f("out.mp4"); out.delete()
            val ok = runCatching { withContext(Dispatchers.IO) { mux(parts, out) { p -> up(TaskStatus.MERGING, p) } } }.isSuccess
            when {
                ok -> save(out, name, "mp4")
                parts.size == 1 -> save(parts[0], name, "ts") // codec tak didukung muxer: simpan mentah
                else -> throw IllegalStateException("Gagal menggabungkan video & audio (format tidak didukung).")
            }
        }
        DebugLog.add("UNDUH", "selesai disimpan: $saved")
        onSaved(saved)
        up(TaskStatus.DONE, 1f)
    }

    /** Total ukuran bila server mendukung Range (syarat unduh multi-koneksi), selain itu null. */
    private fun probeRange(s: DetectedVideoStream): Long? = runCatching {
        http.newCall(req(s.url, s.headers).newBuilder().header("Range", "bytes=0-0").build()).execute().use { r ->
            if (r.code == 206) r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() else null
        }
    }.getOrNull()

    /** Batasi frekuensi update progres (UI/notifikasi) agar tidak membebani CPU saat unduhan cepat. */
    private fun progressGate(up: Progress): Progress {
        var last = 0L; val lock = Any()
        val g: Progress = { st, p ->
            synchronized(lock) {
                val now = System.nanoTime()
                if (now - last > 200_000_000L) { last = now; up(st, p) }
            }
        }
        return g
    }

    private fun concat(out: File, parts: List<File>) {
        val tmp = File(out.path + ".cat")
        java.io.FileOutputStream(tmp).channel.use { oc ->
            parts.forEach { p ->
                java.io.FileInputStream(p).channel.use { ic ->
                    var pos = 0L; val sz = ic.size()
                    while (pos < sz) pos += ic.transferTo(pos, sz - pos, oc)
                }
            }
        }
        tmp.renameTo(out); parts.forEach { it.delete() }
    }

    private suspend fun direct(s: DetectedVideoStream, out: File, up: Progress) = withContext(Dispatchers.IO) {
        if (File(out.path + ".ok").exists() && out.exists()) return@withContext
        val gate = progressGate(up)
        val par = (Prefs(ctx).str("segpar").toIntOrNull() ?: 8).coerceIn(1, 16)
        val total = if (par > 1 && !(out.exists() && out.length() > 0)) probeRange(s) else null
        if (total != null && total >= (4L shl 20)) { multi(s, out, total, par, gate); File(out.path + ".ok").writeText("1") }
        else single(s, out, gate)
    }

    /** Unduh multi-koneksi: potong per bagian (Range), tiap bagian bisa dilanjutkan, lalu gabung. */
    private suspend fun multi(s: DetectedVideoStream, out: File, total: Long, par: Int, up: Progress) {
        val chunk = maxOf(2L shl 20, total / (par * 4))
        val count = ((total + chunk - 1) / chunk).toInt()
        val done = java.util.concurrent.atomic.AtomicLong()
        val sem = Semaphore(par)
        fun cf(i: Int) = File(out.path + ".c$i")
        coroutineScope {
            (0 until count).map { i ->
                async {
                    sem.withPermit {
                        val start = i * chunk; val end = minOf(start + chunk, total) - 1; val want = end - start + 1
                        val f = cf(i)
                        var have = if (f.exists()) f.length() else 0L
                        if (have > want) { f.delete(); have = 0L }
                        done.addAndGet(have)
                        if (have < want) {
                            val rq = req(s.url, s.headers).newBuilder().header("Range", "bytes=${start + have}-$end").build()
                            http.newCall(rq).execute().use { r ->
                                if (r.code != 206) throw HttpErr(r.code)
                                java.io.FileOutputStream(f, true).use { o ->
                                    val buf = ByteArray(128 * 1024)
                                    r.body!!.byteStream().use { ins ->
                                        while (true) {
                                            val n = ins.read(buf); if (n < 0) break
                                            o.write(buf, 0, n)
                                            Throttle.take(n)
                                            up(TaskStatus.DOWNLOADING, (done.addAndGet(n.toLong()).toFloat() / total).coerceAtMost(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        concat(out, (0 until count).map { cf(it) })
    }

    /** Satu koneksi (server tanpa Range / berkas kecil), bisa dilanjutkan. */
    private suspend fun single(s: DetectedVideoStream, out: File, up: Progress) = withContext(Dispatchers.IO) {
        val have = if (out.exists()) out.length() else 0L
        val rq = req(s.url, s.headers).newBuilder().apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(rq).execute().use { r ->
            if (r.code == 416) return@use // sudah lengkap
            if (!r.isSuccessful) throw HttpErr(r.code)
            check(r.body!!.contentType()?.type != "text") { "bukan video" }
            val resumed = r.code == 206
            val base = if (resumed) have else 0L
            val total = r.body!!.contentLength().let { if (it > 0) it + base else -1L }
            var read = base
            r.body!!.byteStream().use { i ->
                java.io.FileOutputStream(out, resumed).use { o ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n); read += n
                        Throttle.take(n)
                        if (total > 0) up(TaskStatus.DOWNLOADING, (read.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
        }
    }

    private fun ticker(total: Int, up: Progress): () -> Unit {
        val done = AtomicInteger(); val gate = progressGate(up)
        return { gate(TaskStatus.DOWNLOADING, (done.incrementAndGet().toFloat() / total).coerceAtMost(1f)) }
    }

    /** Unduh segmen paralel ke berkas per-segmen (bisa dilanjutkan), lalu gabungkan berurutan. */
    private suspend fun fetchTo(
        out: File, urls: List<String>, h: Map<String, String>, tick: () -> Unit,
        dec: (ByteArray, Int) -> ByteArray = { b, _ -> b }
    ) = withContext(Dispatchers.IO) {
        if (out.exists() && out.length() > 0) { urls.forEach { _ -> tick() }; return@withContext }
        val sem = Semaphore((Prefs(ctx).str("segpar").toIntOrNull() ?: 8).coerceIn(1, 16))
        fun seg(i: Int) = File(out.path + ".$i")
        coroutineScope {
            urls.indices.map { i ->
                async {
                    sem.withPermit {
                        val sf = seg(i)
                        if (!(sf.exists() && sf.length() > 0)) {
                            val t = File(sf.path + ".t")
                            t.writeBytes(dec(get(urls[i], h), i)); t.renameTo(sf)
                        }
                        tick()
                    }
                }
            }.awaitAll()
        }
        concat(out, urls.indices.map { seg(it) })
    }

    // ---- HLS (kunci per segmen, audio terpisah) ----
    private suspend fun hls(o: VideoQualityOption, s: DetectedVideoStream, tmp: (String) -> File, up: Progress): List<File>? {
        val v = HlsParser.parseMedia(get(o.url, s.headers).decodeToString(), o.url)
        val a = o.audioUrl?.let { HlsParser.parseMedia(get(it, s.headers).decodeToString(), it) }
        if (v.drm || a?.drm == true) { up(TaskStatus.PROTECTED, 0f); return null }
        val tick = ticker((v.segments.size + (a?.segments?.size ?: 0)).coerceAtLeast(1), up)
        val files = mutableListOf(tmp("v"))
        fetchHls(v, s.headers, files[0], tick)
        if (a != null) { files += tmp("a"); fetchHls(a, s.headers, files[1], tick) }
        return files
    }

    private suspend fun fetchHls(p: MediaPlaylist, h: Map<String, String>, out: File, tick: () -> Unit) {
        val keys = p.segments.mapNotNull { it.key }.distinct().associateWith { get(it, h) }
        val off = if (p.init != null) 1 else 0
        fetchTo(out, listOfNotNull(p.init) + p.segments.map { it.url }, h, tick) { b, i ->
            val sg = p.segments.getOrNull(i - off)
            val k = sg?.key?.let { keys[it] }
            if (sg == null || k == null) b else decrypt(b, k, sg.iv, sg.seq)
        }
    }

    private fun decrypt(b: ByteArray, key: ByteArray, iv: String?, seq: Long): ByteArray {
        val ivb = iv?.removePrefix("0x")?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
            ?: ByteArray(16).also { ByteBuffer.wrap(it).putLong(8, seq) }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivb)); doFinal(b)
        }
    }

    // ---- DASH (video + audio terbaik, lalu mux) ----
    private suspend fun dash(o: VideoQualityOption, s: DetectedVideoStream, tmp: (String) -> File, up: Progress): List<File>? {
        val m = DashParser.parse(get(s.url, s.headers).decodeToString(), s.url)
        if (m.drm) { up(TaskStatus.PROTECTED, 0f); return null }
        val v = m.reps.first { !it.audio && it.id == o.repId }
        val a = m.reps.filter { it.audio }.maxByOrNull { it.bw }
        val tick = ticker((v.urls.size + (a?.urls?.size ?: 0)).coerceAtLeast(1), up)
        suspend fun dl(out: File, urls: List<String>) =
            if (urls.size == 1) direct(s.copy(url = urls[0]), out, up) else fetchTo(out, urls, s.headers, tick)
        val files = mutableListOf(tmp("v"))
        dl(files[0], v.urls)
        if (a != null) { files += tmp("a"); dl(files[1], a.urls) }
        return files
    }

    /** Gabung track video+audio dari beberapa file ke MP4 (platform MediaMuxer, tanpa re-encode). */
    private fun mux(inputs: List<File>, out: File, onP: (Float) -> Unit = {}) {
        val total = inputs.sumOf { it.length() }.coerceAtLeast(1L).toFloat(); var done = 0L; var last = 0L
        class Src(val e: MediaExtractor, val map: MutableMap<Int, Int> = mutableMapOf())
        val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val srcs = mutableListOf<Src>()
        var hasV = false; var hasA = false
        try {
            for (f in inputs) {
                val e = MediaExtractor().also { it.setDataSource(f.path) }
                val src = Src(e).also { srcs += it }
                for (i in 0 until e.trackCount) {
                    val fmt = e.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    val take = when {
                        mime.startsWith("video/") && !hasV -> { hasV = true; true }
                        mime.startsWith("audio/") && !hasA -> { hasA = true; true }
                        else -> false
                    }
                    if (take) { e.selectTrack(i); src.map[i] = m.addTrack(fmt) }
                }
            }
            m.start()
            val buf = ByteBuffer.allocate(4 shl 20); val info = MediaCodec.BufferInfo()
            for (s in srcs) while (true) {
                val n = s.e.readSampleData(buf, 0); if (n < 0) break
                val key = if (s.e.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, n, s.e.sampleTime, key)
                m.writeSampleData(s.map[s.e.sampleTrackIndex]!!, buf, info); s.e.advance()
                done += n; if (done - last > (8L shl 20)) { last = done; onP((done / total).coerceAtMost(0.99f)) }
            }
            m.stop()
        } finally {
            srcs.forEach { it.e.release() }; runCatching { m.release() }
        }
    }

    private suspend fun save(f: File, name: String, ext: String) = withContext(Dispatchers.IO) {
        val mime = when (ext) {
            "ts" -> "video/mp2t"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"; else -> "video/mp4"
        }
        val sid = TaskStore.sp[f.parentFile?.name ?: ""].orEmpty()
        if (sid.isNotEmpty()) Privacy.get(ctx, sid)?.let { return@withContext Privacy.store(ctx, it, f, name, ext, mime) }
        val tree = Prefs(ctx).str("tree")
        if (tree.isNotEmpty()) runCatching {
            val t = Uri.parse(tree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
            val doc = DocumentsContract.createDocument(ctx.contentResolver, parent, mime, "$name.$ext")!!
            ctx.contentResolver.openOutputStream(doc)!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) } }
            return@withContext doc.toString()
        }
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MediaForge")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) } }
        cv.clear(); cv.put(MediaStore.Video.Media.IS_PENDING, 0)
        ctx.contentResolver.update(uri, cv, null, null)
        uri.toString()
    }
}

class HttpErr(val code: Int) : java.io.IOException("HTTP $code")

private fun httpRetry(c: Int) = c !in 400..499 || c == 408 || c == 429

private fun retryable(e: Exception) =
    e is java.io.IOException && !(e is HttpErr && !httpRetry(e.code)) && e.message?.contains("space", true) != true

/** Batas kecepatan global (byte/detik); 0 = tanpa batas. */
object Throttle {
    @Volatile var bytesPerSec = 0L
    private var next = 0L

    suspend fun take(n: Int) {
        val lim = bytesPerSec
        if (lim <= 0) return
        val wait = synchronized(this) {
            val now = System.currentTimeMillis()
            val start = maxOf(now, next)
            next = start + n * 1000L / lim
            start - now
        }
        if (wait > 0) delay(wait)
    }
}

fun friendlyError(e: Throwable): String = when {
    e is HttpErr -> when (e.code) {
        401, 403 -> "Akses ditolak (${e.code}): link kedaluwarsa atau butuh login. Buka ulang video di halaman, lalu unduh lagi."
        404, 410 -> "Video sudah tidak tersedia (${e.code})."
        429 -> "Terlalu banyak permintaan (429). Coba lagi nanti."
        in 500..599 -> "Server bermasalah (${e.code}). Coba lagi nanti."
        else -> "Gagal: HTTP ${e.code}"
    }
    e is java.net.UnknownHostException -> "Tidak ada koneksi internet atau server tidak ditemukan."
    e is java.net.SocketTimeoutException -> "Koneksi lambat (timeout)."
    e is javax.net.ssl.SSLException -> "Gagal koneksi aman (SSL)."
    e.message?.contains("space", true) == true -> "Penyimpanan penuh."
    e.message == "bukan video" -> "Link ini bukan berkas video (mungkin halaman atau iklan)."
    e is java.io.IOException -> "Koneksi terputus."
    else -> e.message?.takeIf { it.isNotBlank() } ?: "Gagal: ${e.javaClass.simpleName}"
}

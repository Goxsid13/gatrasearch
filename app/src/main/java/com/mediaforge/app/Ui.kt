package com.mediaforge.app

import android.app.Activity
import android.media.ThumbnailUtils
import java.io.File
import androidx.compose.ui.text.input.PasswordVisualTransformation
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import org.mozilla.geckoview.GeckoView
import android.graphics.BitmapFactory
import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import android.view.View
import android.util.LruCache
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executor
import android.content.ClipData
import android.content.ClipboardManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.Toast
import androidx.compose.ui.text.input.KeyboardType
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.delay

// ---------- Tema ----------
// Palet: hitam - biru - putih. Merah/kuning/hijau HANYA untuk status unduhan.
private val Bg = Color(0xFF05070C)
private val Sf = Color(0xFF0B1020)
private val SfHi = Color(0xFF121A2E)
private val Muted = Color(0xFF8B96AD)
private val Blue = Color(0xFF3B82F6)
private val Ok = Color(0xFF22C55E)
private val Warn = Color(0xFFEAB308)
private val Err = Color(0xFFEF4444)
private val BarIc = Color(0xFFE2E8F0)

@Composable
fun ForgeTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Blue, onPrimary = Color.White,
        primaryContainer = Color(0xFF14305E), onPrimaryContainer = Color(0xFFDBE7FF),
        background = Bg, surface = Sf, onSurface = Color(0xFFF1F5F9),
        surfaceVariant = SfHi, onSurfaceVariant = Muted, outline = Color(0xFF1F2A44), error = Err
    ),
    content = { CompositionLocalProvider(LocalContentColor provides Color(0xFFF1F5F9)) { content() } }
)

private fun vec(n: String, d: String) = ImageVector.Builder(n, 24.dp, 24.dp, 24f, 24f)
    .addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black)).build()
private fun vecS(n: String, vararg d: String) = ImageVector.Builder(n, 24.dp, 24.dp, 24f, 24f).apply {
    d.forEach { addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) }
}.build()
private val IcDownload = vecS("dl", "M12,4v11", "M7,10l5,5 5,-5", "M5,20h14")
private val IcGlobe = vecS("gl", "M12,3a9,9 0 1,0 0.01,0z", "M3,12h18", "M12,3c2.5,2.5 3.8,5.5 3.8,9s-1.3,6.5 -3.8,9c-2.5,-2.5 -3.8,-5.5 -3.8,-9S9.5,5.5 12,3z")
private val IcClock = vecS("ck", "M12,3a9,9 0 1,0 0.01,0z", "M12,7v5l3,2")
private val IcFolder = vecS("fd", "M3,7a2,2 0 0 1 2,-2h4l2,2h8a2,2 0 0 1 2,2v8a2,2 0 0 1 -2,2H5a2,2 0 0 1 -2,-2z")
private val Panel = Sf
private val PanelBorder = BorderStroke(1.dp, Color(0xFF1F2A44))
private val palette = listOf(Blue)
private var forceHttps = false
private fun treeLabel(s: String): String = runCatching {
    val id = DocumentsContract.getTreeDocumentId(Uri.parse(s)); val vol = id.substringBefore(":"); val path = id.substringAfter(":", "")
    (if (vol == "primary") "Memori internal" else "SD card ($vol)") + if (path.isEmpty()) "" else " / $path"
}.getOrDefault(s)
private val IcPuzzle = vec("pz", "M20.5,11H19V7c0,-1.1 -0.9,-2 -2,-2h-4V3.5C13,2.12 11.88,1 10.5,1S8,2.12 8,3.5V5H4c-1.1,0 -1.99,0.9 -1.99,2v3.8H3.5c1.49,0 2.7,1.21 2.7,2.7s-1.21,2.7 -2.7,2.7H2V20c0,1.1 0.9,2 2,2h3.8v-1.5c0,-1.49 1.21,-2.7 2.7,-2.7 1.49,0 2.7,1.21 2.7,2.7V22H17c1.1,0 2,-0.9 2,-2v-4h1.5c1.38,0 2.5,-1.12 2.5,-2.5S21.88,11 20.5,11z")
private val IcShield = vec("sh", "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5L12,1z")

// ---------- Thumbnail ----------
object ThumbCache {
    private val cache = LruCache<String, Bitmap>(40)
    private val http = OkHttpClient.Builder().dns(DohDns).build()

    fun load(url: String, referer: String): Bitmap? {
        cache.get(url)?.let { return it }
        return runCatching {
            http.newCall(Request.Builder().url(url).header("Referer", referer).build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val b = r.body!!.bytes()
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = (o.outWidth / 480).coerceAtLeast(1) })
            }?.also { cache.put(url, it) }
        }.getOrNull()
    }
}

@Composable
private fun Thumb(url: String, referer: String, modifier: Modifier) {
    var bmp by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) { if (url.startsWith("http")) bmp = withContext(Dispatchers.IO) { ThumbCache.load(url, referer) } }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Bg), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Icon(Icons.Default.PlayArrow, null, tint = Muted)
    }
}

// ---------- ViewModel ----------
class StreamInfo(val loading: Boolean, val options: List<VideoQualityOption> = emptyList())

class BrowserVM(private val app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val streams = mutableStateListOf<DetectedVideoStream>()
    val info = mutableStateMapOf<String, StreamInfo>()
    val tasks get() = TaskStore.tasks
    var space by mutableStateOf("")
    val shown get() = TaskStore.tasks.filter { it.space == space }
    var ads by mutableIntStateOf(0)
    var sheet by mutableStateOf(false)
    var pickedUrl by mutableStateOf<String?>(null)

    private val engine = DownloadEngine(app, Http.download())
    private var lastKey = ""
    private val spd = mutableMapOf<String, Triple<Long, Float, Long>>()

    /** Video unik di halaman ini; playlist varian HLS (anak dari master) disembunyikan. */
    fun visible(): List<DetectedVideoStream> {
        val kids = streams.flatMap { s ->
            info[s.url]?.options.orEmpty().filter { s.type == StreamType.HLS && it.url != s.url }.map { it.url }
        }.toSet()
        val base = streams.filter { it.url !in kids }
        val longOk = base.any { dur(it) >= 60.0 }
        return base.filter { !(longOk && dur(it) in 0.5..59.9) }.sortedByDescending { dur(it) }
    }

    fun dur(s: DetectedVideoStream): Double = info[s.url]?.options?.maxOfOrNull { it.durationSec } ?: 0.0

    fun reset() { streams.clear(); info.clear() }

    fun onStream(s: DetectedVideoStream) {
        viewModelScope.launch {
            if (streams.any { it.url == s.url }) return@launch
            streams += s
            info[s.url] = StreamInfo(true)
            val o = engine.loadOptions(s)
            info[s.url] = StreamInfo(false, o)
        }
    }

    fun onMeta(t: String, th: String) {
        viewModelScope.launch {
            streams.forEachIndexed { i, s ->
                if (s.title != t || s.thumb != th) streams[i] = s.copy(title = t.ifBlank { s.title }, thumb = th.ifBlank { s.thumb })
            }
        }
    }

    fun openSheet() { pickedUrl = visible().singleOrNull()?.url; sheet = true }
    fun closeSheet() { sheet = false; pickedUrl = null }

    fun start(s: DetectedVideoStream, o: VideoQualityOption) {
        val id = UUID.randomUUID().toString()
        val title = s.title.ifBlank { hostOf(s.pageUrl).ifBlank { "Video" } }
        val safe = title.replace(Regex("""[\\/:*?"<>|]"""), "").trim().take(100).trim().ifBlank { "Video" }
        tasks += DownloadTaskUiState(
            id, title, thumb = s.thumb, referer = s.pageUrl, detail = "${o.label} • ${s.fmt()}",
            total = o.estimate, fileName = safe, space = space
        )
        TaskStore.sp[id] = space; TaskStore.src[id] = s to o; closeSheet(); pump()
    }

    private fun edit(id: String, f: (DownloadTaskUiState) -> DownloadTaskUiState) {
        val i = tasks.indexOfFirst { it.id == id }
        if (i >= 0) tasks[i] = f(tasks[i])
    }

    init {
        Doh.init(prefs)
        Throttle.bytesPerSec = (prefs.str("speedkb").toIntOrNull() ?: 0) * 1024L
        TaskStore.onAction = { a ->
            when (a) {
                DownloadService.A_PAUSE -> pauseAll()
                DownloadService.A_RESUME -> resumeAll()
                DownloadService.A_CANCEL -> cancelAll()
                else -> Unit
            }
        }
        if (tasks.isEmpty()) engine.discardAll()
    }

    private fun isBusy(t: DownloadTaskUiState) =
        t.status == TaskStatus.DOWNLOADING || t.status == TaskStatus.MERGING || t.status == TaskStatus.QUEUED

    /** Jalankan tugas antre sesuai batas "unduhan bersamaan". */
    fun pump() {
        synchronized(TaskStore) {
            val max = (prefs.str("maxdl").toIntOrNull() ?: 2).coerceIn(1, 4)
            var running = TaskStore.jobs.size
            for (t in tasks.toList()) {
                if (running >= max) break
                if (t.status == TaskStatus.QUEUED && !TaskStore.jobs.containsKey(t.id) && TaskStore.src.containsKey(t.id)) {
                    launchTask(t.id); running++
                }
            }
        }
        refreshNotif()
    }

    private fun launchTask(id: String) {
        val (s, o) = TaskStore.src[id] ?: return
        val name = tasks.firstOrNull { it.id == id }?.fileName ?: return
        val job = AppScope.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val me = coroutineContext[kotlinx.coroutines.Job]
            val mine = { TaskStore.jobs[id] === me }
            try {
                edit(id) { it.copy(status = TaskStatus.DOWNLOADING, error = "") }
                spd.remove(id)
                engine.download(s, o, name, id, up = { st, p ->
                    if (mine()) {
                        val now = System.currentTimeMillis(); val tot = o.estimate; val pv = spd[id]; var sp = pv?.third ?: 0L
                        if (st == TaskStatus.DOWNLOADING && tot != null) {
                            if (pv == null) spd[id] = Triple(now, p, 0L)
                            else if (now - pv.first >= 1000) {
                                val inst = ((p - pv.second) * tot / ((now - pv.first) / 1000.0)).toLong().coerceAtLeast(0)
                                sp = if (pv.third == 0L) inst else (pv.third * 0.6 + inst * 0.4).toLong(); spd[id] = Triple(now, p, sp)
                            }
                        } else sp = 0
                        edit(id) {
                            it.copy(
                                status = st, progress = if (st == TaskStatus.FAILED) it.progress else p, speed = sp,
                                error = if (st == TaskStatus.DOWNLOADING || st == TaskStatus.MERGING) "" else it.error
                            )
                        }
                        notifyProgress()
                    }
                }, onError = { m -> if (mine()) edit(id) { it.copy(error = m) } },
                    onSaved = { uri -> edit(id) { it.copy(uri = uri) } })
            } finally {
                if (mine()) TaskStore.jobs.remove(id)
                pump()
            }
        }
        TaskStore.jobs[id] = job
        job.start()
    }

    private fun notifyProgress() {
        val act = tasks.filter { isBusy(it) }
        val pct = if (act.isEmpty()) 0 else (act.map { it.progress }.average() * 100).toInt()
        val key = "${act.size}-${tasks.count { it.status == TaskStatus.PAUSED }}-$pct"
        if (key != lastKey) { lastKey = key; refreshNotif() }
    }

    fun refreshNotif() {
        val act = tasks.filter { isBusy(it) }
        val paused = tasks.count { it.status == TaskStatus.PAUSED }
        if (act.isEmpty() && paused == 0) { lastKey = ""; DownloadService.stop(app); return }
        val pct = if (act.isEmpty()) 0 else (act.map { it.progress }.average() * 100).toInt()
        DownloadService.update(app, act.size, paused, pct, act.sumOf { it.speed })
    }

    fun pause(id: String) {
        val t = tasks.firstOrNull { it.id == id } ?: return
        if (t.status != TaskStatus.DOWNLOADING && t.status != TaskStatus.QUEUED) return
        TaskStore.jobs.remove(id)?.cancel()
        edit(id) { it.copy(status = TaskStatus.PAUSED, speed = 0L, error = "") }
        pump()
    }

    /** Lanjutkan unduhan yang dijeda, atau coba lagi yang gagal (segmen yang selesai tidak diunduh ulang). */
    fun run(id: String) {
        edit(id) { it.copy(status = TaskStatus.QUEUED, error = "", speed = 0L) }
        pump()
    }

    fun pauseAll() { tasks.toList().forEach { pause(it.id) } }
    fun resumeAll() {
        tasks.toList().filter { it.status == TaskStatus.PAUSED }.forEach { t -> edit(t.id) { it.copy(status = TaskStatus.QUEUED) } }
        pump()
    }
    fun cancelAll() { tasks.toList().filter { it.status != TaskStatus.DONE }.forEach { remove(it.id) } }

    fun remove(id: String) {
        TaskStore.jobs.remove(id)?.cancel(); TaskStore.src.remove(id); tasks.removeAll { it.id == id }
        engine.discard(id); pump()
    }
}

private fun DetectedVideoStream.fmt() = when (type) {
    StreamType.HLS -> "HLS"; StreamType.DASH -> "DASH"
    else -> url.substringBefore('?').substringAfterLast('.', "video").uppercase()
}

private var player by mutableStateOf<Pair<Uri, String>?>(null)
private var searchEngine = "google"
private fun engName(k: String) = when (k) { "bing" -> "Bing"; "ddg" -> "DuckDuckGo"; "gatra" -> "Gatra"; else -> "Google" }
private fun engUrl(k: String) = when (k) { "bing" -> "https://www.bing.com/search?q="; "ddg" -> "https://duckduckgo.com/?q="; "gatra" -> GatraServer.base() + "/search?q="; else -> "https://www.google.com/search?q=" }

private fun String.toUrl() = when {
    startsWith("http://") && forceHttps -> "https://" + removePrefix("http://")
    startsWith("http") -> this
    "." in this && " " !in this -> "https://$this"
    else -> engUrl(searchEngine) + Uri.encode(this)
}

private val TaskStatus.label get() = when (this) {
    TaskStatus.QUEUED -> "Antre"; TaskStatus.DOWNLOADING -> "Mengunduh"; TaskStatus.MERGING -> "Menggabungkan"
    TaskStatus.DONE -> "Selesai"; TaskStatus.FAILED -> "Gagal"; TaskStatus.PROTECTED -> "Terproteksi (DRM)"; TaskStatus.PAUSED -> "Dijeda"
}

private fun VideoQualityOption.sizeText() =
    sizeBytes?.formatBytes() ?: estimate?.let { "~" + it.formatBytes() } ?: "ukuran ?"

// ---------- Sheet: video terdeteksi & kualitas ----------
@Composable
private fun StreamCard(s: DetectedVideoStream, inf: StreamInfo?, onClick: () -> Unit) {
    val opts = inf?.options.orEmpty()
    val ok = opts.isNotEmpty()
    val line = when {
        inf == null || inf.loading -> "Memeriksa…"
        !ok -> "Tidak dapat diunduh (DRM/terproteksi)"
        else -> listOfNotNull(
            s.fmt(), opts.first().label, opts.maxOf { it.durationSec }.takeIf { it > 0 }?.fmtDur(), opts.first().sizeText(),
            "⚠ pendek, mungkin iklan".takeIf { opts.maxOf { o -> o.durationSec } in 0.5..59.9 }
        ).joinToString(" • ")
    }
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = SfHi, onClick = onClick, enabled = ok) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(s.thumb, s.pageUrl, Modifier.size(112.dp, 64.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title.ifBlank { hostOf(s.pageUrl) }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(line, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun PickerContent(vm: BrowserVM) {
    val list = vm.visible()
    val s = list.firstOrNull { it.url == vm.pickedUrl }
    Column(Modifier.padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
        if (s == null) {
            Text("Video terdeteksi", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("${list.size} video di halaman ini — pilih yang ingin diunduh", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(12.dp))
            if (list.isEmpty()) Text("Tidak ada video.")
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, key = { it.url }) { st -> StreamCard(st, vm.info[st.url]) { vm.pickedUrl = st.url } }
            }
        } else {
            val inf = vm.info[s.url]
            val opts = inf?.options.orEmpty()
            var sel by remember(s.url) { mutableIntStateOf(0) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (list.size > 1) IconButton({ vm.pickedUrl = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") }
                Thumb(s.thumb, s.pageUrl, Modifier.size(96.dp, 56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title.ifBlank { hostOf(s.pageUrl) }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val dd = vm.dur(s)
                    Text(listOfNotNull(s.fmt(), dd.takeIf { it > 0 }?.fmtDur()?.let { "Durasi $it" }, hostOf(s.pageUrl)).joinToString(" • "), style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (vm.dur(s) in 0.5..59.9) Text("⚠ Durasi di bawah 1 menit — kemungkinan iklan/intro.", style = MaterialTheme.typography.bodySmall, color = Warn)
            Text("Pilih kualitas", style = MaterialTheme.typography.labelLarge, color = Muted)
            Spacer(Modifier.height(6.dp))
            when {
                inf == null || inf.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                opts.isEmpty() -> Text("Tidak ada opsi (stream mungkin terproteksi DRM).")
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                opts.forEachIndexed { i, o ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), onClick = { sel = i },
                        color = if (sel == i) MaterialTheme.colorScheme.primaryContainer else SfHi
                    ) {
                        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(sel == i, { sel = i })
                            Text(o.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            Text(o.sizeText(), color = Muted, modifier = Modifier.padding(end = 8.dp))
                        }
                    }
                }
            }
            Button(
                { opts.getOrNull(sel)?.let { vm.start(s, it) } },
                Modifier.fillMaxWidth().padding(top = 14.dp).height(52.dp),
                enabled = opts.isNotEmpty(), shape = RoundedCornerShape(16.dp)
            ) { Icon(IcDownload, null); Spacer(Modifier.width(8.dp)); Text("Mulai unduh") }
        }
    }
}

// ---------- Sheet: daftar unduhan ----------
@Composable
private fun TaskCard(t: DownloadTaskUiState, vm: BrowserVM, act: Activity, container: Color = SfHi) {
    val running = t.status == TaskStatus.DOWNLOADING || t.status == TaskStatus.MERGING || t.status == TaskStatus.QUEUED
    val paused = t.status == TaskStatus.PAUSED
    val sizeTxt = t.total?.let { " • ${(t.progress * it).toLong().formatBytes()} / ~${it.formatBytes()}" } ?: ""
    val status = when (t.status) {
        TaskStatus.DOWNLOADING -> "Mengunduh • ${(t.progress * 100).toInt()}%$sizeTxt"
        TaskStatus.PAUSED -> "Dijeda • ${(t.progress * 100).toInt()}%$sizeTxt"
        TaskStatus.DONE -> "Selesai" + (t.total?.let { " • ~${it.formatBytes()}" } ?: "")
        else -> t.status.label
    }
    val color = when (t.status) {
        TaskStatus.FAILED, TaskStatus.PROTECTED -> Err
        TaskStatus.PAUSED -> Warn
        TaskStatus.DONE -> Ok
        else -> Blue
    }
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = container, border = PanelBorder) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(t.thumb, t.referer, Modifier.size(96.dp, 56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(t.detail, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (running || paused) LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(4.dp)), color = if (paused) Warn else Blue, trackColor = Color(0xFF1F2A44))
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(status, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodySmall)
                if (t.speed > 0) Text("${t.speed.formatBytes()}/s", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (t.error.isNotBlank()) Text(t.error, color = if (t.status == TaskStatus.FAILED) Err else Warn,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val pad = PaddingValues(horizontal = 10.dp)
                if (t.status == TaskStatus.FAILED && t.error.isNotBlank()) TextButton({
                    act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("error", "${t.title}\n${t.error}"))
                    Toast.makeText(act, "Log disalin", Toast.LENGTH_SHORT).show()
                }, contentPadding = pad) { Text("Salin") }
                if (t.status == TaskStatus.FAILED) TextButton({ vm.run(t.id) }, contentPadding = pad) { Text("Coba lagi") }
                if (t.status == TaskStatus.QUEUED || t.status == TaskStatus.DOWNLOADING) TextButton({ vm.pause(t.id) }, contentPadding = pad) { Text("Jeda") }
                if (paused) TextButton({ vm.run(t.id) }, contentPadding = pad) { Text("Lanjut") }
                if (t.status == TaskStatus.DONE && t.uri != null) TextButton({ player = Uri.parse(t.uri) to t.title }, contentPadding = pad) { Text("Putar") }
                TextButton({ vm.remove(t.id) }, contentPadding = pad) { Text(if (running || paused) "Batal" else "Hapus") }
            }
        }
    }
}

// ---------- Layar-layar ----------
private enum class Tab { BROWSER, DOWNLOADS, EXT, PROFILE }
private class Site(val label: String, val domain: String, val color: Color, val url: String = "https://$domain")
private fun loadSites(p: Prefs): List<Site> = if (!p.bool("sc_init", false)) sites else p.list("sc").mapNotNull { l ->
    val i = l.indexOf('|'); if (i < 0) null else { val u = l.substring(i + 1); val h = hostOf(u); Site(l.substring(0, i), h, palette[(h.hashCode() and 0x7fffffff) % palette.size], u) }
}
private fun saveSites(p: Prefs, l: List<Site>) { p.setBool("sc_init", true); p.setList("sc", l.map { "${it.label}|${it.url}" }) }
private val sites = listOf(
    Site("YouTube", "youtube.com", Color(0xFFE53935)), Site("Instagram", "instagram.com", Color(0xFFC13584)),
    Site("Netflix", "netflix.com", Color(0xFFB71C1C)), Site("Amazon", "amazon.com", Color(0xFFFF9900)),
    Site("Wikipedia", "wikipedia.org", Color(0xFF607D8B)), Site("Reddit", "reddit.com", Color(0xFFFF5700)),
    Site("Twitter", "twitter.com", Color(0xFF1DA1F2)), Site("GitHub", "github.com", Color(0xFF424242))
)

@Composable
private fun Favicon(s: Site) {
    var bmp by remember(s.domain) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(s.domain) {
        bmp = withContext(Dispatchers.IO) { ThumbCache.load("https://www.google.com/s2/favicons?domain=${s.domain}&sz=128", "") }
    }
    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(if (bmp == null) Color(0xFF14305E) else Color.White), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(32.dp)) }
            ?: Text(s.label.take(1), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
    }
}

@Composable
private fun Header(title: String, sub: String? = null, accent: Color = Blue) {
    Column(Modifier.padding(top = 20.dp, bottom = 16.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 2.dp)) }
    }
}

@Composable
private fun HomeScreen(onGo: (String) -> Unit, tasks: List<DownloadTaskUiState>, onOpenDownloads: () -> Unit, back: String?, onBack: () -> Unit,
    shortcuts: List<Site>, onAdd: (String, String) -> Unit, onRemove: (Site) -> Unit, engine: String = "google", onHistory: () -> Unit = {}) {
    var q by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(64.dp))
        Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.Bottom) {
            Text("gatra", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 52.sp, letterSpacing = (-1).sp)
            Box(Modifier.padding(start = 4.dp, bottom = 12.dp).size(10.dp)
                .shadow(8.dp, CircleShape, ambientColor = Color(0xFFEF4444), spotColor = Color(0xFFEF4444))
                .background(Color(0xFFEF4444), CircleShape))
        }
        Text("SEARCH", Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp), color = Color.White,
            fontWeight = FontWeight.Bold, fontSize = 14.sp, letterSpacing = 8.sp)
        Spacer(Modifier.height(10.dp))
        Text("Cari tahu apa saja, lebih cerdas dan akurat.", Modifier.align(Alignment.CenterHorizontally), color = Color(0xFFE2E8F0), fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        Spacer(Modifier.height(16.dp))
        Surface(modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(28.dp), color = SfHi,
            border = BorderStroke(1.5.dp, Brush.horizontalGradient(listOf(Color(0xFFEF4444), Color(0xFF3B82F6))))) {
            Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary)
                BasicTextField(
                    q, { q = it }, Modifier.weight(1f).padding(horizontal = 12.dp), singleLine = true,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (q.isNotBlank()) onGo(q.trim().toUrl()) }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (q.isEmpty()) Text("Cari di ${engName(engine)} atau ketik URL", color = Muted, fontSize = 16.sp)
                            inner()
                        }
                    }
                )
                Icon(IcGlobe, null, tint = Muted)
            }
        }
        if (back != null) {
            Spacer(Modifier.height(14.dp))
            Surface(onClick = onBack, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp), color = Blue.copy(alpha = 0.16f), border = BorderStroke(1.dp, Blue.copy(alpha = 0.7f))) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(20.dp), tint = Blue)
                    Spacer(Modifier.width(8.dp))
                    Text("Kembali ke ${hostOf(back).ifBlank { "halaman sebelumnya" }}", color = Blue, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Pintasan", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(onHistory) { Text("Riwayat", color = Muted) }
            TextButton({ editing = !editing }) { Text(if (editing) "Selesai" else "Edit", color = Blue) }
        }
        val items: List<Site?> = if (editing) shortcuts else shortcuts + listOf<Site?>(null)
        items.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { s ->
                    Box(Modifier.weight(1f).aspectRatio(0.9f)) {
                        Surface(modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(18.dp), color = Panel, border = PanelBorder,
                            onClick = { if (s == null) showAdd = true else if (editing) onRemove(s) else onGo(s.url) }) {
                            Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                                if (s == null) {
                                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Blue.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) { Icon(Icons.Default.Add, null, tint = Blue) }
                                    Spacer(Modifier.height(8.dp)); Text("Tambah", fontSize = 12.sp)
                                } else {
                                    Favicon(s); Spacer(Modifier.height(8.dp)); Text(s.label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (editing && s != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(Color(0xFF334155)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Close, null, Modifier.size(14.dp), tint = Color.White)
                        }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (showAdd) {
            var nm by remember { mutableStateOf("") }; var ur by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { showAdd = false }, containerColor = Sf, title = { Text("Tambah pintasan") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(nm, { nm = it.replace("|", "").replace("\n", "") }, singleLine = true, label = { Text("Nama (opsional)") })
                        OutlinedTextField(ur, { ur = it.trim() }, singleLine = true, label = { Text("Alamat situs, mis. detik.com") })
                    }
                },
                confirmButton = { TextButton({ onAdd(nm.trim(), ur); showAdd = false }, enabled = ur.isNotBlank()) { Text("Tambah", color = Blue) } },
                dismissButton = { TextButton({ showAdd = false }) { Text("Batal") } })
        }
        val active = tasks.filter { it.status == TaskStatus.DOWNLOADING || it.status == TaskStatus.MERGING || it.status == TaskStatus.QUEUED }
        if (active.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("Unduhan Aktif", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
            Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = Panel, onClick = onOpenDownloads) {
                Column {
                    active.forEachIndexed { i, t ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Thumb(t.thumb, t.referer, Modifier.size(56.dp, 42.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Row(Modifier.padding(top = 2.dp, bottom = 6.dp)) {
                                    val sz = t.total?.let { "${(t.progress * it).toLong().formatBytes()} / ~${it.formatBytes()}" } ?: t.detail
                                    Text(sz, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                    Text("${(t.progress * 100).toInt()}%", color = Muted, style = MaterialTheme.typography.bodySmall)
                                    if (t.speed > 0) Text("  ${t.speed.formatBytes()}/s", color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                                LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DownloadsScreen(vm: BrowserVM, act: Activity) {
    val n = vm.shown.count { it.status == TaskStatus.DOWNLOADING || it.status == TaskStatus.MERGING || it.status == TaskStatus.QUEUED }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Header("Unduhan", if (n > 0) "$n sedang berjalan" else "${vm.shown.size} item", Blue)
        if (vm.shown.isEmpty()) Text("Belum ada unduhan.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.shown.asReversed(), key = { it.id }) { t -> TaskCard(t, vm, act, Panel) }
        }
    }
}

@Composable
private fun UriThumb(act: Activity, uri: Uri, modifier: Modifier) {
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) { bmp = withContext(Dispatchers.IO) { runCatching { if (uri.scheme == "file") ThumbnailUtils.createVideoThumbnail(File(uri.path!!), Size(320, 180), null) else act.contentResolver.loadThumbnail(uri, Size(320, 180), null) }.getOrNull() } }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Bg), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(Icons.Default.PlayArrow, null, tint = Muted)
    }
}

private class VFile(val uri: Uri, val name: String, val size: Long, val dur: Long, val enc: Boolean = false)

@Composable
private fun FilesScreen(act: Activity, doneCount: Int, space: Privacy.Space? = null) {
    var files by remember { mutableStateOf<List<VFile>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick, doneCount, space?.id) {
        files = withContext(Dispatchers.IO) {
            if (space != null) return@withContext Privacy.files(act, space).map { VFile(it.uri, it.name, it.size, 0, it.enc) }
            val out = mutableListOf<VFile>(); val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val tree = Prefs(act).str("tree")
            if (tree.isNotEmpty()) runCatching {
                val t = Uri.parse(tree)
                val ch = DocumentsContract.buildChildDocumentsUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
                act.contentResolver.query(ch, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                    while (c.moveToNext()) if (c.getString(3)?.startsWith("video/") == true)
                        out += VFile(DocumentsContract.buildDocumentUriUsingTree(t, c.getString(0)), c.getString(1), c.getLong(2), 0)
                }
            } else runCatching {
                act.contentResolver.query(
                    base, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION),
                    "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("Movies/MediaForge%"), "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { c -> while (c.moveToNext()) out += VFile(ContentUris.withAppendedId(base, c.getLong(0)), c.getString(1), c.getLong(2), c.getLong(3)) }
            }
            out
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Header("File", "${files.size} video • " + (space?.let { "Privasi: ${it.name}" } ?: Prefs(act).str("tree").let { if (it.isEmpty()) "Movies/MediaForge" else treeLabel(it) }), Blue)
        if (files.isEmpty()) Text("Belum ada file.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(files, key = { it.uri.toString() }) { f ->
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Panel, border = PanelBorder, onClick = {
                    if (f.enc && space != null) {
                        Toast.makeText(act, "Membuka file…", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            val out = withContext(Dispatchers.IO) { runCatching { Privacy.decryptToCache(act, space, f.uri, f.name) }.getOrNull() }
                            if (out != null) player = Uri.fromFile(out) to f.name else Toast.makeText(act, "Gagal membuka file", Toast.LENGTH_SHORT).show()
                        }
                    } else player = f.uri to f.name
                }) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        UriThumb(act, f.uri, Modifier.size(96.dp, 56.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull(f.dur.takeIf { it > 0 }?.let { (it / 1000.0).fmtDur() }, f.size.formatBytes()).joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        IconButton({ runCatching { if (f.uri.scheme == "file") File(f.uri.path!!).delete() else if (DocumentsContract.isDocumentUri(act, f.uri)) DocumentsContract.deleteDocument(act.contentResolver, f.uri) else act.contentResolver.delete(f.uri, null, null) }; tick++ }) { Icon(Icons.Default.Delete, "Hapus", tint = Muted) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryScreen(history: List<String>, bookmarks: List<String>, onOpen: (String) -> Unit, onClearHist: () -> Unit, onRemoveBm: (String) -> Unit) {
    var bm by remember { mutableStateOf(false) }
    val list = if (bm) bookmarks else history.take(100)
    val chip = FilterChipDefaults.filterChipColors(selectedContainerColor = Blue.copy(alpha = 0.3f), selectedLabelColor = Color.White, labelColor = Color(0xFFD0D3E0))
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Header("Profil", (if (bm) "Bookmark" else "Riwayat") + " • ${list.size} item", Blue)
        Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!bm, { bm = false }, { Text("Riwayat") }, colors = chip); FilterChip(bm, { bm = true }, { Text("Bookmark") }, colors = chip)
            Spacer(Modifier.weight(1f))
            if (!bm && history.isNotEmpty()) TextButton(onClearHist) { Text("Hapus semua", color = Blue) }
        }
        if (list.isEmpty()) Text("Kosong.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list) { u ->
                val col = palette[(hostOf(u).hashCode() and 0x7fffffff) % palette.size]
                Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Panel, border = PanelBorder, onClick = { onOpen(u) }) {
                    Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).clip(CircleShape).background(col.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                            Text(hostOf(u).removePrefix("www.").take(1).uppercase().ifBlank { "?" }, color = col, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(hostOf(u).ifBlank { u }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(u, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (bm) IconButton({ onRemoveBm(u) }) { Icon(Icons.Default.Close, "Hapus", tint = Muted) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, accent: Color, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), color = Blue, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Sf, border = PanelBorder) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String?, on: Boolean, accent: Color = Blue, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Blue, checkedThumbColor = Color.White,
            uncheckedTrackColor = SfHi, uncheckedThumbColor = Muted, uncheckedBorderColor = Color(0xFF1F2A44)))
    }
}

@Composable
private fun ActionBtn(label: String, accent: Color, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp),
        color = SfHi, border = PanelBorder
    ) {
        Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else Muted, fontWeight = FontWeight.Medium)
        }
    }

@Composable
private fun SettingsScreen(
    act: Activity, adOn: Boolean, onAd: (Boolean) -> Unit, ads: Int, onResetAds: () -> Unit, allow: Set<String>, onAllow: (String) -> Unit,
    https: Boolean, onHttps: (Boolean) -> Unit, tp: Boolean, onTp: (Boolean) -> Unit, incog: Boolean, onIncog: (Boolean) -> Unit,
    vpn: Boolean, onVpn: (Boolean) -> Unit, proxy: String, onProxy: (String) -> Unit,
    pUser: String, pPass: String, onProxyAuth: (String, String) -> Unit, engine: String, onEngine: (String) -> Unit,
    onClearCookies: () -> Unit, onClearCache: () -> Unit, onClearHist: () -> Unit, onClearBm: () -> Unit,
    saveTree: String, onPickTree: () -> Unit, onResetTree: () -> Unit, prefs: Prefs
) {
    val score = listOf(adOn, https, tp, incog, vpn).count { it }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Header("Pengaturan", "Gatra Search", Blue)
        Section("Ad-Block", Blue, IcShield) {
            SwitchRow("Blokir iklan & popup", "$ads iklan diblokir", adOn, Blue, onAd)
            ActionBtn("Reset hitungan", Blue, onClick = onResetAds)
            Text("Situs dikecualikan", fontWeight = FontWeight.Medium)
            if (allow.isEmpty()) Text("Tidak ada.", style = MaterialTheme.typography.bodySmall, color = Muted)
            allow.forEach { h ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h, Modifier.weight(1f), color = Muted); TextButton({ onAllow(h) }) { Text("Hapus", color = Blue) }
                }
            }
        }
        Section("Keamanan & Privasi", Blue, Icons.Default.Lock) {
            Text("Perlindungan aktif: $score/5", color = Blue, fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator({ score / 5f }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)), color = Blue, trackColor = SfHi)
            SwitchRow("Paksa HTTPS", "Alihkan http:// ke https://", https, Blue, onHttps)
            SwitchRow("Blokir cookie pihak ketiga", "Kurangi pelacak lintas situs", tp, Blue, onTp)
            SwitchRow("Mode samaran", "Riwayat tidak disimpan", incog, Blue, onIncog)
            ActionBtn("Hapus semua cookie", Blue, onClick = onClearCookies)
            ActionBtn("Hapus cache", Blue, onClick = onClearCache)
        }
        Section("Pencarian & Terjemahan", Blue, Icons.Default.Search) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("google", "bing", "ddg", "gatra").forEach { k -> ActionBtn(if (engine == k) "✓ ${engName(k)}" else engName(k), Blue, Modifier.weight(1f)) { onEngine(k) } }
            }
            val langs = listOf("id" to "Indonesia", "en" to "Inggris", "ar" to "Arab", "ja" to "Jepang", "zh-CN" to "Mandarin", "es" to "Spanyol", "fr" to "Prancis")
            var lang by remember { mutableStateOf(prefs.str("trlang").ifBlank { "id" }) }
            ActionBtn("Terjemahkan halaman ke: ${langs.firstOrNull { it.first == lang }?.second ?: lang}", Blue) {
                val i = langs.indexOfFirst { it.first == lang }
                lang = langs[(i + 1) % langs.size].first; prefs.setStr("trlang", lang)
            }
        }
        Section("Unduhan", Blue, IcDownload) {
            var md by remember { mutableIntStateOf((prefs.str("maxdl").toIntOrNull() ?: 2).coerceIn(1, 4)) }
            var sp by remember { mutableIntStateOf(prefs.str("segpar").toIntOrNull() ?: 8) }
            var kb by remember { mutableIntStateOf(prefs.str("speedkb").toIntOrNull() ?: 0) }
            ActionBtn("Unduhan bersamaan: $md", Blue) { md = if (md >= 4) 1 else md + 1; prefs.setStr("maxdl", md.toString()) }
            ActionBtn("Koneksi paralel: $sp", Blue) { sp = when (sp) { 2 -> 4; 4 -> 8; 8 -> 16; else -> 2 }; prefs.setStr("segpar", sp.toString()) }
            ActionBtn("Batas kecepatan: " + (if (kb == 0) "tanpa batas" else if (kb >= 1024) "${kb / 1024} MB/s" else "$kb KB/s"), Blue) {
                kb = when (kb) { 0 -> 512; 512 -> 1024; 1024 -> 2048; 2048 -> 5120; else -> 0 }
                prefs.setStr("speedkb", kb.toString()); Throttle.bytesPerSec = kb * 1024L
            }
            Text("Jumlah unduhan bersamaan berlaku untuk antrean berikutnya. Unduhan yang dijeda atau gagal dilanjutkan tanpa mengulang bagian yang sudah selesai.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Section("DNS Aman", Blue, IcGlobe) {
            var pk by remember { mutableStateOf(prefs.str("dohp").ifBlank { "auto" }) }
            SwitchRow("DNS terenkripsi (DoH)", if (Doh.enabled) "Aktif • ${Doh.status}" else "Mati", Doh.enabled, Blue) { Doh.toggle(it) }
            val keys = listOf("auto") + Doh.providers.map { it.key }
            val pn = if (pk == "auto") "Otomatis (tercepat)" else Doh.providers.firstOrNull { it.key == pk }?.name ?: pk
            ActionBtn("Server DNS: $pn", Blue, enabled = Doh.enabled) { pk = keys[(keys.indexOf(pk) + 1) % keys.size]; Doh.setProvider(pk) }
            Text("Membuka situs yang diblokir lewat DNS (umum di Indonesia). Jika diblokir di tingkat IP, tetap butuh proxy/VPN. Tidak dipakai saat proxy di bawah aktif.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Section("VPN / Proxy", Blue, IcGlobe) {
            var txt by remember { mutableStateOf(proxy) }
            var us by remember { mutableStateOf(pUser) }
            var pw by remember { mutableStateOf(pPass) }
            SwitchRow("Proxy browser", if (vpn && proxy.isNotBlank()) "Aktif • $proxy" else "Mati", vpn, Blue) { if (!it || proxy.isNotBlank()) onVpn(it) }
            OutlinedTextField(txt, { txt = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("host:port (mis. 1.2.3.4:8080)") })
            OutlinedTextField(us, { us = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Username (opsional)") })
            OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Kata sandi (opsional)") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            ActionBtn("Terapkan & aktifkan", Blue, enabled = txt.isNotBlank()) { onProxyAuth(us.trim(), pw); onProxy(txt.trim()); onVpn(true) }
            ActionBtn("Buka pengaturan VPN sistem", Blue) { runCatching { act.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) } }
            Text("Proxy hanya berlaku untuk halaman di browser ini. VPN penuh butuh server; gunakan aplikasi VPN lewat pengaturan sistem.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Section("Penyimpanan Video", Blue, Icons.Default.Place) {
            Text("Disimpan di:", style = MaterialTheme.typography.bodySmall, color = Muted)
            Text(if (saveTree.isEmpty()) "Default • Movies/MediaForge" else treeLabel(saveTree), fontWeight = FontWeight.SemiBold)
            ActionBtn("Pilih penyimpanan & folder", Blue, onClick = onPickTree)
            ActionBtn("Kembali ke default", Blue, enabled = saveTree.isNotEmpty(), onClick = onResetTree)
            Text("Di layar pemilih, buka menu ☰ lalu pilih SD card, pilih atau buat folder, lalu tekan \"Gunakan folder ini\".", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Section("Data", Blue, Icons.Default.Delete) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionBtn("Hapus riwayat", Blue, Modifier.weight(1f), onClick = onClearHist)
                ActionBtn("Hapus bookmark", Blue, Modifier.weight(1f), onClick = onClearBm)
            }
        }
        Section("Pembaruan aplikasi", Blue, Icons.Default.Refresh) {
            var on by remember { mutableStateOf(Updater.enabled(act)) }
            val permL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
            var bg by remember { mutableStateOf(Updater.background(act)) }
            SwitchRow("Pembaruan otomatis", "Dicek saat aplikasi dibuka, lalu dipasang otomatis. Tanpa notifikasi.", on, Blue) { v ->
                on = v; Updater.setEnabled(act, v)
                if (v && !Updater.canInstall(act)) permL.launch(Updater.permIntent(act))
            }
            SwitchRow("Cek di latar belakang", "Opsional: tiap 2 hari (±09.00/21.00). Notifikasi hanya jika ada versi baru.", bg, Blue) { v -> bg = v; Updater.setBackground(act, v) }
            Text(Updater.status.ifEmpty { "Versi terpasang: ${Updater.versionName(act)}" }, style = MaterialTheme.typography.bodySmall, color = Muted)
            ActionBtn(if (Updater.checking) "Memeriksa…" else "Cek pembaruan sekarang", Blue, enabled = !Updater.checking) {
                if (!Updater.canInstall(act)) permL.launch(Updater.permIntent(act)) else Thread { Updater.runCheck(act, false) }.start()
            }
        }
        Section("Sandi & Privasi", Blue, Icons.Default.Lock) {
            var showPw by remember { mutableStateOf(false) }
            var showPol by remember { mutableStateOf(false) }
            val roleL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
            ActionBtn("Kelola sandi tersimpan", Blue) { showPw = true }
            ActionBtn("Syarat & Kebijakan Privasi", Blue) { showPol = true }
            ActionBtn("Jadikan browser default", Blue) { askDefaultBrowser(act) { roleL.launch(it) } }
            if (showPw) PasswordsSheet(act) { showPw = false }
            if (showPol) PolicyDialog { showPol = false }
        }
        Section("Log Debug", Blue, Icons.Default.Info) {
            var showLog by remember { mutableStateOf(false) }
            val n = DebugLog.rev.let { DebugLog.count() }
            Text("$n baris tercatat: navigasi, muat halaman, video terdeteksi, iklan diblokir, unduhan, pengaturan, dan crash.", style = MaterialTheme.typography.bodySmall, color = Muted)
            var diagTxt by remember { mutableStateOf<String?>(null) }
            var diagBusy by remember { mutableStateOf(false) }
            ActionBtn(if (diagBusy) "Menguji…" else "Cek semua fitur", Blue, enabled = !diagBusy) {
                diagBusy = true
                Thread { val r = Gatra.diag(act); act.runOnUiThread { diagTxt = r; diagBusy = false } }.start()
            }
            diagTxt?.let { t -> AlertDialog({ diagTxt = null }, confirmButton = { TextButton({ diagTxt = null }) { Text("Tutup") } }, title = { Text("Hasil uji") },
                text = { Text(t, fontSize = 12.sp, lineHeight = 17.sp) }) }
            ActionBtn("Lihat log", Blue) { showLog = true }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionBtn("Salin", Blue, Modifier.weight(1f)) {
                    (act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", DebugLog.text()))
                    android.widget.Toast.makeText(act, "Log disalin", android.widget.Toast.LENGTH_SHORT).show()
                }
                ActionBtn("Bagikan", Blue, Modifier.weight(1f)) {
                    runCatching {
                        act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, DebugLog.text().takeLast(150_000)) }, "Bagikan log"))
                    }
                }
                ActionBtn("Hapus", Blue, Modifier.weight(1f)) { DebugLog.clear() }
            }
            if (showLog) {
                val ls = rememberScrollState()
                val txt = DebugLog.rev.let { DebugLog.text(400) }
                LaunchedEffect(txt) { ls.scrollTo(ls.maxValue) }
                AlertDialog(
                    onDismissRequest = { showLog = false },
                    confirmButton = { TextButton({ showLog = false }) { Text("Tutup") } },
                    title = { Text("Log debug") },
                    text = { Box(Modifier.heightIn(max = 420.dp).verticalScroll(ls)) { Text(txt, fontSize = 10.sp, lineHeight = 13.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) } }
                )
            }
        }
        Section("Tentang", Blue, Icons.Default.Info) {
            Text("Gatra Search • Browser dengan pengunduh video, pemutar, Ad-Block, dan multi halaman.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.height(16.dp))
    }
}

// ---------- Ekstensi ----------
private fun permLabel(p: String) = when (p) {
    "<all_urls>" -> "Mengakses data Anda di semua situs web"
    "webRequest", "webRequestBlocking" -> "Memantau dan memblokir permintaan jaringan"
    "tabs" -> "Mengakses tab browser"
    "storage" -> "Menyimpan data ekstensi"
    "cookies" -> "Mengakses cookie"
    "downloads" -> "Mengunduh file"
    "history" -> "Mengakses riwayat penelusuran"
    "bookmarks" -> "Mengakses bookmark"
    "clipboardRead" -> "Membaca clipboard"
    "clipboardWrite" -> "Menulis ke clipboard"
    "notifications" -> "Menampilkan notifikasi"
    "nativeMessaging" -> "Bertukar pesan dengan aplikasi lain"
    "webNavigation" -> "Mengakses aktivitas navigasi"
    "geolocation" -> "Mengakses lokasi Anda"
    else -> if (p.contains("://") || p.startsWith("*")) "Mengakses data Anda untuk $p" else p
}

@Composable
private fun PermDialog(a: GeckoHost.PermAsk) {
    fun answer(ok: Boolean) { a.result.complete(WebExtension.PermissionPromptResponse(ok, false, false)); GeckoHost.permAsk = null }
    val items = (a.perms + a.origins).distinct().map { permLabel(it) }.distinct()
    AlertDialog(
        onDismissRequest = { answer(false) },
        title = { Text("Tambahkan ${a.name}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (items.isEmpty()) "Ekstensi ini tidak meminta izin khusus." else "Ekstensi ini meminta izin untuk:")
                items.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = { TextButton({ answer(true) }) { Text("Tambahkan") } },
        dismissButton = { TextButton({ answer(false) }) { Text("Batal") } }
    )
}

private fun fmtUsers(n: Long) = when { n >= 1_000_000 -> "${"%.1f".format(n / 1_000_000.0)} jt"; n >= 1000 -> "${n / 1000} rb"; else -> "$n" }

@Composable
private fun AmoIcon(url: String) {
    var bmp by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url) { if (url.startsWith("http")) bmp = withContext(Dispatchers.IO) { ThumbCache.load(url, "") } }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Bg), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } ?: Icon(IcPuzzle, null, Modifier.size(22.dp), tint = Muted)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionsSheet(act: Activity, onClose: () -> Unit) {
    var list by remember { mutableStateOf<List<WebExtension>>(emptyList()) }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf<WebExtension?>(null) }
    var q by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Amo.Item>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    fun refresh() = GeckoHost.extList { list = it }
    fun done(m: String) { act.runOnUiThread { busy = false; Toast.makeText(act, m, Toast.LENGTH_SHORT).show(); refresh() } }
    fun find(text: String) {
        loading = true; err = ""; shown = text.trim()
        Thread {
            val r = runCatching { Amo.search(text) }
            act.runOnUiThread {
                loading = false
                r.onSuccess { found = it; if (it.isEmpty()) err = "Tidak ada ekstensi untuk \"$shown\"" }.onFailure { found = emptyList(); err = "Gagal memuat dari AMO: ${it.message}" }
            }
        }.start()
    }
    fun go() {
        val t = q.trim()
        if (t.contains("addons.mozilla.org") || t.substringBefore('?').endsWith(".xpi")) { busy = true; GeckoHost.extInstallUrl(t, ::done); q = "" } else find(t)
    }
    LaunchedEffect(Unit) { refresh(); find("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { busy = true; GeckoHost.extInstallFile(u, ::done) }
    }
    val have = list.map { it.id }.toSet()
    Box(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ekstensi", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            list.forEach { e ->
                val core = e.id == GeckoHost.BUILTIN_ID || e.isBuiltIn
                val on = e.metaData?.enabled ?: true
                val ac = GeckoHost.actions[e.id]
                val ic = GeckoHost.icons[e.id]
                Surface(onClick = { onClose(); GeckoHost.clickAction(e.id) }, enabled = ac != null && on, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = SfHi) {
                    Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ic != null) Image(ic.asImageBitmap(), null, Modifier.padding(end = 10.dp).size(32.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(if (e.id == GeckoHost.BUILTIN_ID) "Gatra Helper" else e.metaData?.name ?: e.id, fontWeight = FontWeight.Medium, maxLines = 1)
                            Text((if (core) "Bawaan aplikasi • v${e.metaData?.version ?: ""}" else "v${e.metaData?.version ?: ""}") + (if (ac != null && on) " • ketuk untuk membuka" else ""), style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
                        }
                        Switch(on || core, { GeckoHost.extSet(e, it) { refresh() } }, enabled = !core)
                        IconButton({ del = e }, enabled = !core) { Icon(Icons.Default.Delete, "Hapus", tint = if (core) Muted.copy(alpha = 0.3f) else Muted) }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Cari ekstensi, mis. uBlock, dark mode") },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
                trailingIcon = { if (q.isNotEmpty()) IconButton({ q = ""; find("") }) { Icon(Icons.Default.Close, "Hapus", tint = Muted) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { go() }))
            Text(if (shown.isBlank()) "Rekomendasi untuk Android" else "Hasil untuk \"$shown\"", fontWeight = FontWeight.Medium, color = Blue)
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (err.isNotEmpty()) Text(err, style = MaterialTheme.typography.bodySmall, color = Muted)
            found.forEach { it0 ->
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = SfHi) {
                    Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        AmoIcon(it0.icon)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(it0.name, fontWeight = FontWeight.Medium, maxLines = 1)
                            if (it0.summary.isNotBlank()) Text(it0.summary, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2)
                            Text("${fmtUsers(it0.users)} pengguna" + if (it0.rating > 0) " • ★ ${"%.1f".format(it0.rating)}" else "", fontSize = 11.sp, color = Muted)
                        }
                        if (it0.guid in have) Text("Terpasang", fontSize = 12.sp, color = Muted, modifier = Modifier.padding(end = 10.dp))
                        else TextButton({ busy = true; GeckoHost.extInstallUrl(it0.xpi, ::done) }, enabled = !busy) { Text("Tambah", color = Blue) }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            TextButton({ manual = !manual }) { Text(if (manual) "Sembunyikan pemasangan manual" else "Pasang manual (tautan atau file .xpi)", color = Blue) }
            if (manual) {
                OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Tautan addons.mozilla.org atau .xpi") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                    keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank() && !busy) { busy = true; GeckoHost.extInstallUrl(link, ::done); link = "" } }))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionBtn(if (busy) "Memproses…" else "Pasang dari tautan", Blue, Modifier.weight(1f), enabled = link.isNotBlank() && !busy) {
                        busy = true; GeckoHost.extInstallUrl(link, ::done); link = ""
                    }
                    ActionBtn("Pilih file .xpi", Blue, Modifier.weight(1f), enabled = !busy) { pick.launch(arrayOf("*/*")) }
                }
            }
            Text("Daftar dari addons.mozilla.org (AMO). Gatra Helper bawaan aplikasi tidak dapat dimatikan atau dihapus.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    del?.let { e ->
        AlertDialog({ del = null }, title = { Text("Hapus ${e.metaData?.name ?: ""}?") }, text = { Text("Ekstensi akan dihapus dari aplikasi.") },
            confirmButton = { TextButton({ del = null; GeckoHost.extRemove(e) { refresh() } }) { Text("Hapus") } },
            dismissButton = { TextButton({ del = null }) { Text("Batal") } })
    }
}

@Composable
private fun PopupDialog(s: GeckoSession) {
    androidx.compose.ui.window.Dialog({ GeckoHost.closePopup() }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f).height(540.dp), shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column {
                Row(Modifier.fillMaxWidth().background(Sf).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(GeckoHost.popupName, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
                    IconButton({ GeckoHost.closePopup() }) { Icon(Icons.Default.Close, "Tutup", tint = Muted) }
                }
                AndroidView({ ctx -> GeckoView(ctx).also { it.setSession(s) } }, Modifier.fillMaxSize(), onRelease = { it.releaseSession() })
            }
        }
    }
}

// ---------- Syarat, privasi, browser default, sandi ----------
private const val POLICY = """Syarat Penggunaan
• Gatra Search disediakan apa adanya, tanpa jaminan. Hasil pencarian, situs, dan ekstensi berasal dari pihak ketiga.
• Anda bertanggung jawab atas konten yang diunduh dan wajib menghormati hak cipta serta aturan situs asal.
• Ekstensi yang Anda pasang adalah tanggung jawab pengembangnya, bukan Gatra.

Kebijakan Privasi
• Gatra tidak punya server, akun, iklan, atau telemetri. Tidak ada data Anda yang dikirim ke pengembang Gatra.
• Riwayat, bookmark, cache pencarian, dan indeks hanya tersimpan di perangkat Anda dan bisa dihapus di Pengaturan.
• Kata kunci yang Anda cari dikirim ke mesin pencari yang dipakai (Google, Bing, DuckDuckGo) agar hasil bisa ditampilkan.
• Sandi (jika Anda memilih menyimpannya) dienkripsi AES-256 dengan kunci Android Keystore di perangkat ini, dan tidak pernah dikirim ke mana pun. Melihat atau menyalin sandi meminta kunci layar Anda. Jika aplikasi dihapus, sandi ikut hilang.
• Situs web dan ekstensi yang Anda buka punya kebijakan privasinya sendiri."""

@Composable
private fun PolicyDialog(onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose, confirmButton = { TextButton(onClose) { Text("Tutup") } }, title = { Text("Syarat & Privasi") },
    text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(POLICY, fontSize = 13.sp, lineHeight = 19.sp) } })

private fun askDefaultBrowser(act: Activity, launch: (Intent) -> Unit) {
    runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val rm = act.getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                if (rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) { Toast.makeText(act, "Gatra sudah menjadi browser default", Toast.LENGTH_SHORT).show(); return }
                launch(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER)); return
            }
        }
        launch(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }
}

@Composable
private fun SaveLoginDialog(a: GeckoHost.SaveAsk) {
    AlertDialog(
        onDismissRequest = a.no,
        title = { Text(if (a.update) "Perbarui sandi?" else "Simpan sandi?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(Uri.parse(a.origin).host ?: a.origin, fontWeight = FontWeight.Medium)
                Text(if (a.user.isBlank()) "Tanpa nama pengguna" else a.user, color = Muted)
                TextButton(a.never) { Text("Jangan pernah untuk situs ini", color = Muted) }
            }
        },
        confirmButton = { TextButton(a.ok) { Text(if (a.update) "Perbarui" else "Simpan") } },
        dismissButton = { TextButton(a.no) { Text("Jangan sekarang") } })
}

@Composable
private fun SelectLoginDialog(a: GeckoHost.SelectAsk) {
    AlertDialog(
        onDismissRequest = a.cancel, title = { Text("Isi otomatis sandi") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { a.users.forEachIndexed { i, u -> TextButton({ a.pick(i) }, Modifier.fillMaxWidth()) { Text(u, Modifier.fillMaxWidth()) } } } },
        confirmButton = {}, dismissButton = { TextButton(a.cancel) { Text("Batal") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordsSheet(act: Activity, onClose: () -> Unit) {
    var ok by remember { mutableStateOf(false) }
    val km = remember { act.getSystemService(android.app.KeyguardManager::class.java) }
    val auth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> if (r.resultCode == Activity.RESULT_OK) ok = true else onClose() }
    LaunchedEffect(Unit) {
        @Suppress("DEPRECATION")
        val i = if (km != null && km.isDeviceSecure) km.createConfirmDeviceCredentialIntent("Sandi tersimpan", "Verifikasi untuk melihat sandi") else null
        if (i != null) auth.launch(i) else ok = true
    }
    if (!ok) return
    var items by remember { mutableStateOf(Vault.all()) }
    var shown by remember { mutableStateOf(setOf<String>()) }
    var enabled by remember { mutableStateOf(Vault.enabled) }
    var edit by remember { mutableStateOf<Vault.Login?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    fun reload() { items = Vault.all() }
    val clip = { l: String, v: String -> (act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(l, v)); Toast.makeText(act, "Disalin", Toast.LENGTH_SHORT).show() }
    val imp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            val n = runCatching { Vault.importCsv(act.contentResolver.openInputStream(u)!!.bufferedReader().readText()) }.getOrDefault(0)
            Toast.makeText(act, "$n sandi diimpor", Toast.LENGTH_SHORT).show(); reload()
        }
    }
    ModalBottomSheet(onClose, containerColor = Sf) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sandi tersimpan", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            SwitchRow("Tawarkan menyimpan sandi", "Terenkripsi, hanya di perangkat ini", enabled, Blue) { enabled = it; Vault.enabled = it }
            if (items.isEmpty()) Text("Belum ada sandi tersimpan.", color = Muted, style = MaterialTheme.typography.bodySmall)
            items.forEach { l ->
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = SfHi) {
                    Column(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 4.dp, end = 6.dp)) {
                        Text(l.host, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(l.user.ifBlank { "(tanpa nama pengguna)" }, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
                        Text(if (l.id in shown) l.pass else "••••••••", style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1)
                        Row {
                            TextButton({ shown = if (l.id in shown) shown - l.id else shown + l.id }) { Text(if (l.id in shown) "Sembunyi" else "Lihat", color = Blue) }
                            TextButton({ clip("sandi", l.pass) }) { Text("Salin", color = Blue) }
                            TextButton({ edit = l }) { Text("Ubah", color = Blue) }
                            TextButton({ Vault.delete(l.id); reload() }) { Text("Hapus", color = Blue) }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionBtn("Tambah", Blue, Modifier.weight(1f)) { adding = true }
                ActionBtn("Impor CSV", Blue, Modifier.weight(1f)) { imp.launch(arrayOf("*/*")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionBtn("Ekspor CSV", Blue, Modifier.weight(1f), enabled = items.isNotEmpty()) {
                    runCatching { act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Vault.csv()), "Ekspor sandi")) }
                }
                ActionBtn("Hapus semua", Blue, Modifier.weight(1f), enabled = items.isNotEmpty()) { confirmClear = true }
            }
            Text("Ekspor menghasilkan teks sandi tanpa enkripsi. Simpan dan hapus dengan hati-hati.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
    if (adding || edit != null) {
        val cur = edit
        var o by remember(cur, adding) { mutableStateOf(cur?.origin ?: "https://") }
        var u by remember(cur, adding) { mutableStateOf(cur?.user ?: "") }
        var p by remember(cur, adding) { mutableStateOf(cur?.pass ?: "") }
        val close = { adding = false; edit = null }
        AlertDialog(onDismissRequest = close, title = { Text(if (cur == null) "Tambah sandi" else "Ubah sandi") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(o, { o = it.trim() }, singleLine = true, label = { Text("Situs (https://…)") })
                    OutlinedTextField(u, { u = it }, singleLine = true, label = { Text("Nama pengguna") })
                    OutlinedTextField(p, { p = it }, singleLine = true, label = { Text("Sandi") })
                }
            },
            confirmButton = { TextButton({ if (o.startsWith("http") && p.isNotEmpty()) { Vault.edit(cur?.id ?: "", o, u, p); reload(); close() } }) { Text("Simpan") } },
            dismissButton = { TextButton(close) { Text("Batal") } })
    }
    if (confirmClear) AlertDialog({ confirmClear = false }, title = { Text("Hapus semua sandi?") }, text = { Text("Tindakan ini tidak bisa dibatalkan.") },
        confirmButton = { TextButton({ Vault.clear(); reload(); confirmClear = false }) { Text("Hapus") } }, dismissButton = { TextButton({ confirmClear = false }) { Text("Batal") } })
}

// ---------- Pengaturan awal (pemasangan pertama) ----------
@Composable
private fun Onboarding(act: Activity, engine: String, onEngine: (String) -> Unit, onPickFolder: () -> Unit, onDone: () -> Unit) {
    var notif by remember { mutableStateOf(android.os.Build.VERSION.SDK_INT < 33 || androidx.core.content.ContextCompat.checkSelfPermission(act, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notif = it }
    val roleL = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    var agree by remember { mutableStateOf(false) }
    var showPolicy by remember { mutableStateOf(false) }
    if (showPolicy) PolicyDialog { showPolicy = false }
    androidx.compose.ui.window.Dialog({}, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Selamat datang di Gatra Search", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text("Atur beberapa hal sebelum mulai. Semua bisa diubah lagi di Pengaturan.", color = Muted)
                Text("Izin", fontWeight = FontWeight.Medium, color = Blue)
                Surface(shape = RoundedCornerShape(14.dp), color = SfHi) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text("Notifikasi"); Text("Progres dan hasil unduhan video", style = MaterialTheme.typography.bodySmall, color = Muted) }
                            if (notif) Text("Diizinkan", color = Blue) else TextButton({ askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Izinkan") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text("Internet"); Text("Untuk menjelajah dan mencari", style = MaterialTheme.typography.bodySmall, color = Muted) }
                            Text("Otomatis", color = Blue)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text("Folder video"); Text("Default Movies/MediaForge (opsional)", style = MaterialTheme.typography.bodySmall, color = Muted) }
                            TextButton(onPickFolder) { Text("Pilih") }
                        }
                    }
                }
                Surface(shape = RoundedCornerShape(14.dp), color = SfHi) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Browser default"); Text("Buka tautan dari aplikasi lain di Gatra", style = MaterialTheme.typography.bodySmall, color = Muted) }
                        TextButton({ askDefaultBrowser(act) { roleL.launch(it) } }) { Text("Jadikan") }
                    }
                }
                Text("Mesin pencari", fontWeight = FontWeight.Medium, color = Blue)
                listOf("google" to "Google", "bing" to "Bing", "ddg" to "DuckDuckGo", "gatra" to "Gatra (gabungan Bing + DuckDuckGo)").forEach { (k, n) ->
                    Surface(Modifier.fillMaxWidth().clickable { onEngine(k) }, shape = RoundedCornerShape(14.dp), color = SfHi, border = if (engine == k) BorderStroke(1.5.dp, Blue) else null) {
                        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(engine == k, { onEngine(k) }); Text(n)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(agree, { agree = it })
                    Text("Saya menyetujui ", fontSize = 13.sp)
                    Text("Syarat & Kebijakan Privasi", fontSize = 13.sp, color = Blue, modifier = Modifier.clickable { showPolicy = true })
                }
                ActionBtn("Mulai", Blue, Modifier.fillMaxWidth(), enabled = agree) {
                    if (!notif && android.os.Build.VERSION.SDK_INT >= 33) askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    DebugLog.add("ONBOARD", "selesai mesin=$engine notif=$notif"); onDone()
                }
            }
        }
    }
}

// ---------- Layar utama ----------
private class WTab(val id: String, val web: GWeb, val client: GWeb) {
    var home by mutableStateOf(true)
    var url by mutableStateOf("")
    var title by mutableStateOf("Halaman baru")
    var orig by mutableStateOf<String?>(null)
    var pending: String? = null
    var thumb by mutableStateOf<Bitmap?>(null)
}

private const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

@Composable
private fun RowScope.NavItem(sel: Boolean, c: Color, label: String, onClick: () -> Unit, icon: @Composable () -> Unit) =
    NavigationBarItem(sel, onClick, icon, label = { Text(label, fontSize = 11.sp) }, colors = NavigationBarItemDefaults.colors(
        selectedIconColor = c, selectedTextColor = c, indicatorColor = c.copy(alpha = 0.16f), unselectedIconColor = Muted, unselectedTextColor = Muted))

@Composable
private fun ForgeNav(tab: Tab, tabsOpen: Boolean, active: Int, tabCount: Int, onTabs: () -> Unit, onTab: (Tab) -> Unit) {
    Column { HorizontalDivider(color = MaterialTheme.colorScheme.outline); NavigationBar(containerColor = Sf, tonalElevation = 0.dp) {
        NavItem(tab == Tab.BROWSER && !tabsOpen, Blue, "Browser", { onTab(Tab.BROWSER) }) { Icon(IcGlobe, null) }
        NavItem(tabsOpen, Blue, "Halaman", onTabs) {
            Box(Modifier.size(24.dp).border(1.5.dp, Blue, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) { Text("$tabCount", color = Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
        NavItem(tab == Tab.DOWNLOADS && !tabsOpen, Blue, "Unduhan", { onTab(Tab.DOWNLOADS) }) {
            BadgedBox(badge = { if (active > 0) Badge { Text("$active") } }) { Icon(IcDownload, null) }
        }
        NavItem(tab == Tab.EXT && !tabsOpen, Blue, "Ekstensi", { onTab(Tab.EXT) }) { Icon(IcPuzzle, null) }
        NavItem(tab == Tab.PROFILE && !tabsOpen, Blue, "Profil", { onTab(Tab.PROFILE) }) { Icon(Icons.Default.Person, null) }
    } }
}

@Composable
private fun RowScope.BarBtn(onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }

@Composable
private fun ToolBtn(c: Color, onClick: () -> Unit, content: @Composable () -> Unit) =
    Surface(onClick = onClick, modifier = Modifier.size(46.dp), shape = RoundedCornerShape(14.dp), color = c.copy(alpha = 0.18f), border = BorderStroke(1.dp, c.copy(alpha = 0.65f))) {
        Box(contentAlignment = Alignment.Center) { content() }
    }

/** Ambil cuplikan halaman untuk kartu di pengalih halaman. */
private fun snap(t: WTab) {
    if (t.home) return
    GeckoHost.snap(t.web) { b ->
        runCatching {
            val sc = 420f / b.width
            t.thumb = Bitmap.createScaledBitmap(b, 420, (b.height * sc).toInt().coerceAtLeast(1), true)
        }
    }
}

@Composable
private fun ModePill(on: Boolean, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) =
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = if (on) Blue.copy(alpha = 0.22f) else SfHi,
        border = BorderStroke(if (on) 1.5.dp else 1.dp, if (on) Blue else Color(0xFF1F2A44))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }

/** Pengalih halaman layar penuh: Halaman | Privasi, kartu 2 kolom, pencarian, tombol tambah, dan bar bawah yang sama. */
@Composable
private fun TabSwitcher(tabs: List<WTab>, sel: Int, onSelect: (Int) -> Unit, onClose: (Int) -> Unit,
    onAdd: () -> Unit, onCloseAll: () -> Unit, onDismiss: () -> Unit,
    spaces: List<Privacy.Space>, curSpace: String, onSpace: (String) -> Unit,
    onCreate: (String, String, String) -> Unit, onDelete: (String) -> Unit,
    pickedTree: String, onPickTree: () -> Unit, onResetTree: () -> Unit, bar: @Composable () -> Unit) {
    var q by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var adding by remember { mutableStateOf(false) }
    val shown = tabs.withIndex().filter { q.isBlank() || it.value.title.contains(q, true) || it.value.url.contains(q, true) }
    Column(Modifier.fillMaxSize().background(Bg)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModePill(mode == 0, { mode = 0 }) {
                        Box(Modifier.size(20.dp).border(1.5.dp, Blue, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                            Text("${tabs.size}", color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(8.dp)); Text("Halaman", fontWeight = FontWeight.Medium)
                    }
                    ModePill(mode == 1, { mode = 1 }) { Icon(Icons.Default.Lock, null, Modifier.size(18.dp), tint = Blue); Spacer(Modifier.width(8.dp)); Text("Privasi", fontWeight = FontWeight.Medium) }
                    Spacer(Modifier.weight(1f))
                    if (mode == 0 && tabs.isNotEmpty()) TextButton(onCloseAll) { Text("Tutup semua", color = Muted) }
                    TextButton(onDismiss) { Text("Selesai", color = Blue) }
                }
                if (mode == 0) {
                    if (curSpace.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, null, Modifier.size(16.dp), tint = Blue)
                        Text("  Ruang privasi: ${spaces.firstOrNull { it.id == curSpace }?.name ?: ""}", Modifier.weight(1f), color = Blue, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton({ onSpace("") }) { Text("Keluar", color = Muted) }
                    }
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(48.dp), shape = RoundedCornerShape(24.dp), color = SfHi, border = PanelBorder) {
                        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Search, null, tint = Muted)
                            BasicTextField(
                                q, { q = it }, Modifier.weight(1f).padding(start = 10.dp), singleLine = true,
                                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                                cursorBrush = SolidColor(Blue),
                                decorationBox = { inner ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (q.isEmpty()) Text("Telusuri halaman Anda", color = Muted, fontSize = 15.sp)
                                        inner()
                                    }
                                }
                            )
                        }
                    }
                    if (tabs.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Tidak ada halaman.", color = Muted) }
                    LazyVerticalGrid(
                        GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 112.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        gridItems(shown, key = { it.value.id }) { (i, t) ->
                            val on = i == sel
                            Surface(
                                onClick = { onSelect(i) }, shape = RoundedCornerShape(20.dp),
                                color = if (on) Blue.copy(alpha = 0.18f) else Sf,
                                border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Blue else Color(0xFF1F2A44))
                            ) {
                                Column(Modifier.padding(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF14305E)), contentAlignment = Alignment.Center) {
                                            Text((if (t.home) "M" else hostOf(t.url).removePrefix("www.").take(1).uppercase()).ifBlank { "?" },
                                                color = Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (t.home) "Halaman baru" else t.title, Modifier.weight(1f), maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                        IconButton({ onClose(i) }, Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Tutup", Modifier.size(18.dp)) }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(14.dp)).background(SfHi), contentAlignment = Alignment.Center) {
                                        val b = t.thumb
                                        if (b != null && !t.home) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                                        else Text(if (t.home) "Beranda" else hostOf(t.url).removePrefix("www."), color = Muted, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            val on = curSpace.isEmpty()
                            Surface(onClick = { if (on) mode = 0 else onSpace("") }, shape = RoundedCornerShape(16.dp), color = if (on) Blue.copy(alpha = 0.18f) else Sf,
                                border = BorderStroke(1.dp, if (on) Blue else Color(0xFF1F2A44))) {
                                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(IcGlobe, null, tint = Blue); Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) { Text("Umum", fontWeight = FontWeight.SemiBold); Text("Halaman biasa", style = MaterialTheme.typography.bodySmall, color = Muted) }
                                }
                            }
                        }
                        items(spaces, key = { it.id }) { sp ->
                            val on = sp.id == curSpace
                            Surface(onClick = { if (on) mode = 0 else ask = sp.id to false }, shape = RoundedCornerShape(16.dp), color = if (on) Blue.copy(alpha = 0.18f) else Sf,
                                border = BorderStroke(1.dp, if (on) Blue else Color(0xFF1F2A44))) {
                                Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Lock, null, tint = Blue); Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) { Text(sp.name, fontWeight = FontWeight.SemiBold, maxLines = 1); Text(if (on) "Aktif" else "Terkunci", style = MaterialTheme.typography.bodySmall, color = Muted) }
                                    IconButton({ ask = sp.id to true }) { Icon(Icons.Default.Delete, "Hapus", tint = Muted) }
                                }
                            }
                        }
                        item { ActionBtn("Tambah", Blue, Modifier.fillMaxWidth()) { adding = true } }
                    }
                }
            }
            if (mode == 0) FloatingActionButton(
                onClick = onAdd, shape = RoundedCornerShape(20.dp), containerColor = Blue, contentColor = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp).size(84.dp, 60.dp)
            ) { Icon(Icons.Default.Add, "Tambah halaman", Modifier.size(30.dp)) }
        }
        bar()
    }
    ask?.let { (sid, del) ->
        var pw by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
        val sp = spaces.firstOrNull { it.id == sid }
        AlertDialog(onDismissRequest = { ask = null }, title = { Text(if (del) "Hapus ruang privasi" else sp?.name ?: "Privasi") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (del) Text("Halaman, riwayat, cookie, dan unduhan ruang ini dihapus permanen.", fontSize = 13.sp, color = Muted)
                    OutlinedTextField(pw, { pw = it; bad = false }, singleLine = true, label = { Text("Sandi") }, isError = bad,
                        supportingText = { if (bad) Text("Sandi salah") }, visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = { TextButton({ if (sp != null && Privacy.verify(sp, pw)) { ask = null; if (del) onDelete(sid) else { onSpace(sid) } } else bad = true }) { Text(if (del) "Hapus" else "Masuk", color = Blue) } },
            dismissButton = { TextButton({ ask = null }) { Text("Batal", color = Muted) } })
    }
    if (adding) {
        var nm by remember { mutableStateOf("") }; var pw by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { adding = false; onResetTree() }, title = { Text("Ruang privasi baru") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(nm, { nm = it }, singleLine = true, label = { Text("Nama") })
                    OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text("Sandi (min. 4 karakter)") }, visualTransformation = PasswordVisualTransformation())
                    Text("Lokasi simpan unduhan", fontSize = 13.sp, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(pickedTree.isEmpty(), { onResetTree() }, { Text("Internal") })
                        FilterChip(pickedTree.isNotEmpty(), { onPickTree() }, { Text(if (pickedTree.isEmpty()) "Pilih folder" else treeLabel(pickedTree), maxLines = 1) })
                    }
                    Text("Internal: tidak terlihat aplikasi lain. Folder pilihan: subfolder tersembunyi (.nomedia), tidak muncul di galeri.", fontSize = 12.sp, color = Muted)
                }
            },
            confirmButton = { TextButton({ onCreate(nm.trim(), pw, pickedTree); adding = false }, enabled = nm.isNotBlank() && pw.length >= 4) { Text("Simpan", color = Blue) } },
            dismissButton = { TextButton({ adding = false; onResetTree() }) { Text("Batal", color = Muted) } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(vm: BrowserVM = viewModel()) {
    val act = LocalContext.current as Activity
    var tab by remember { mutableStateOf(Tab.BROWSER) }
    var input by remember { mutableStateOf("") }
    var adOn by remember { mutableStateOf(vm.prefs.adBlock) }
    var allow by remember { mutableStateOf(vm.prefs.list("allow").toSet()) }
    var bookmarks by remember { mutableStateOf(vm.prefs.list("bm")) }
    var history by remember { mutableStateOf(vm.prefs.list("hist")) }
    var httpsOnly by remember { mutableStateOf(vm.prefs.bool("https", false)) }
    var tpBlock by remember { mutableStateOf(vm.prefs.bool("tp", false)) }
    var incog by remember { mutableStateOf(vm.prefs.bool("incog", false)) }
    var vpnOn by remember { mutableStateOf(vm.prefs.bool("vpn", false)) }
    var proxy by remember { mutableStateOf(vm.prefs.str("proxy")) }
    var pUser by remember { mutableStateOf(vm.prefs.str("puser")) }
    var pPass by remember { mutableStateOf(vm.prefs.str("ppass")) }
    var engine by remember { mutableStateOf(vm.prefs.str("engine").ifBlank { "google" }) }
    var desktop by remember { mutableStateOf(false) }
    var saveTree by remember { mutableStateOf(vm.prefs.str("tree")) }
    var shortcuts by remember { mutableStateOf(loadSites(vm.prefs)) }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            runCatching { act.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            saveTree = u.toString(); vm.prefs.setStr("tree", saveTree)
        }
    }
    var pageLoading by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var onb by remember { mutableStateOf(!vm.prefs.bool("onb", false)) }
    var barsOn by remember { mutableStateOf(true) }
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var fs by remember { mutableStateOf(false) }
    val tabs = remember { mutableStateListOf<WTab>() }
    var curSpace by remember { mutableStateOf("") }
    var spaces by remember { mutableStateOf(Privacy.list(act)) }
    var newTree by remember { mutableStateOf("") }
    var profSettings by remember { mutableStateOf(false) }
    var dlSub by remember { mutableIntStateOf(0) }
    var lastBack by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { Privacy.clearPlay(act) }
    fun sp(): Prefs = if (curSpace.isEmpty()) vm.prefs else Privacy.prefs(act, curSpace)
    val spaceTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            runCatching { act.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            newTree = u.toString()
        }
    }
    var idx by remember { mutableIntStateOf((vm.prefs.str("tabidx").toIntOrNull() ?: 0).coerceIn(0, (vm.prefs.list("tabs").size - 1).coerceIn(0, 7))) }
    fun cur() = tabs.getOrNull(idx)
    fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_SHORT).show()
    val gv = remember {
        GeckoHost.init(act)
        GeckoView(act).also { GeckoHost.view = it }
    }
    remember {
        var sy = 0f; var wasOn = true; var atTop = false; var done = false
        gv.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sy = e.y; wasOn = barsOn; atTop = (cur()?.web?.scrollY ?: 0) == 0; done = false; tick++ }
                MotionEvent.ACTION_MOVE -> if (!done && wasOn && barsOn && (e.y - sy < -30f || (e.y - sy > 30f && !atTop))) { barsOn = false }
                else if (!done && e.y - sy > 140f) {
                    if (!wasOn) { barsOn = true; tick++; done = true }          // tarikan pertama: tampilkan bar & kolom link
                    else if (atTop && e.y - sy > 320f) { cur()?.web?.reload(); done = true; toast("Memuat ulang…") } // sudah di paling atas: refresh
                }
            }
            false
        }
        0
    }
    fun saveTabs() {
        if (incog) return
        sp().setList("tabs", tabs.map { if (it.home || !it.url.startsWith("http")) "-" else it.url })
        sp().setStr("tabidx", idx.toString())
    }
    fun ensureLoaded() { cur()?.let { t -> t.pending?.let { p -> t.pending = null; t.web.loadUrl(p) } } }
    Hooks.save = { saveTabs() }

    fun newTab(): WTab {
        lateinit var t: WTab
        val g = GWeb(act,
            onAd = { vm.ads++ },
            onStream = { s -> if (cur() === t) vm.onStream(s) },
            onPage = { u ->
                t.url = u; t.home = false; saveTabs()
                if (cur() === t) {
                    vm.reset(); input = u; barsOn = true; tick++
                    if (u.startsWith("http") && !incog) { sp().push("hist", u); history = sp().list("hist") }
                }
            },
            onLoading = { if (cur() === t) pageLoading = it },
            onMeta = { ti, th -> if (ti.isNotBlank()) t.title = ti; if (cur() === t) vm.onMeta(ti, th) },
            onFull = { on -> fs = on; if (on) barsOn = false },
            ctxId = if (curSpace.isEmpty()) null else "p_$curSpace"
        )
        t = WTab(UUID.randomUUID().toString(), g, g)
        g.adBlock = adOn; g.allow = allow; g.httpsOnly = httpsOnly
        return t
    }
    remember {
        val saved = sp().list("tabs").take(8)
        saved.forEach { u0 ->
            val t = newTab()
            if (u0.startsWith("http")) { t.url = u0; t.home = false; t.pending = u0 }
            tabs += t
        }
        ensureLoaded()
        0
    }

    fun addTab() { DebugLog.add("TAB", "halaman baru"); cur()?.let { snap(it) }; tabs += newTab(); idx = tabs.lastIndex; input = ""; vm.reset(); tab = Tab.BROWSER; barsOn = true; tick++; saveTabs() }
    fun selectTab(i: Int) { idx = i; vm.reset(); input = tabs[i].url; tab = Tab.BROWSER; barsOn = true; tick++; ensureLoaded(); saveTabs() }
    fun closeTab(i: Int) {
        val t = tabs.removeAt(i)
        if (i < idx) idx--
        t.web.destroy()
        idx = idx.coerceIn(0, maxOf(0, tabs.lastIndex)); vm.reset(); input = cur()?.url ?: ""; ensureLoaded(); saveTabs()
    }
    fun go(u: String) { if (cur() == null) { tabs += newTab(); idx = tabs.lastIndex }; cur()?.let { it.web.loadUrl(u); it.home = false }; tab = Tab.BROWSER }
    fun switchSpace(id: String) {
        saveTabs()
        tabs.toList().forEach { it.web.destroy() }; tabs.clear()
        curSpace = id; vm.space = id; GeckoHost.priv = id.isNotEmpty()
        val p = sp()
        history = p.list("hist"); bookmarks = p.list("bm"); shortcuts = loadSites(p)
        p.list("tabs").take(8).forEach { u0 ->
            val t = newTab()
            if (u0.startsWith("http")) { t.url = u0; t.home = false; t.pending = u0 }
            tabs += t
        }
        idx = (p.str("tabidx").toIntOrNull() ?: 0).coerceIn(0, maxOf(0, tabs.lastIndex))
        vm.reset(); input = cur()?.url ?: ""; tab = Tab.BROWSER; profSettings = false; showTabs = false; barsOn = true; tick++
        ensureLoaded()
    }
    LaunchedEffect(curSpace) {
        if (curSpace.isEmpty()) act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }
    LaunchedEffect(Incoming.url) { Incoming.url?.let { u -> Incoming.url = null; DebugLog.add("BUKA", u); addTab(); go(u) } }

    LaunchedEffect(adOn, allow, httpsOnly, tpBlock, incog, vpnOn, proxy, pUser, pPass, engine, Doh.enabled, tabs.size) {
        forceHttps = httpsOnly; searchEngine = engine
        DebugLog.add("SETEL", "adblock=$adOn https=$httpsOnly tp=$tpBlock incog=$incog vpn=$vpnOn doh=${Doh.enabled} mesin=$engine halaman=${tabs.size}")
        tabs.forEach {
            it.client.adBlock = adOn; it.client.allow = allow; it.client.httpsOnly = httpsOnly
            it.client.proxyUser = if (vpnOn) pUser else ""; it.client.proxyPass = pPass
        }
        GeckoHost.setThirdPartyBlock(tpBlock)
        vm.prefs.apply {
            adBlock = adOn; setList("allow", allow.toList()); setBool("https", httpsOnly); setBool("tp", tpBlock)
            setBool("incog", incog); setBool("vpn", vpnOn); setStr("proxy", proxy); setStr("puser", pUser); setStr("ppass", pPass); setStr("engine", engine)
        }
        runCatching {
            GeckoHost.proxyRule = if (vpnOn && proxy.isNotBlank()) proxy.trim() else if (Doh.enabled) "127.0.0.1:${DohProxy.start()}" else ""
        }
    }

    val c = cur()
    val onPage = tab == Tab.BROWSER && c != null && !c.home
    // Saat bar alamat tampil, halaman web turun seukuran bar (tidak tertutup); bar hilang -> halaman kembali penuh.
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val webTop by animateDpAsState(if (onPage && barsOn && !fs) topInset + 54.dp else 0.dp, label = "webTop")
    // Bar atas/bawah hilang otomatis setelah 4 detik tidak dipakai
    LaunchedEffect(tick, barsOn, onPage, editing, showTools, showTabs) {
        if (onPage && barsOn && !editing && !showTools && !showTabs) { delay(4000); barsOn = false }
    }
    BackHandler {
        when {
            fs -> cur()?.web?.exitFs()
            showTabs -> showTabs = false
            tab == Tab.PROFILE && profSettings -> profSettings = false
            tab != Tab.BROWSER -> tab = Tab.BROWSER
            c != null && !c.home && c.web.canGoBack() -> c.web.goBack()
            c != null && !c.home -> c.home = true
            else -> { val now = System.currentTimeMillis(); if (now - lastBack < 2000) act.finish() else { lastBack = now; toast("Tekan sekali lagi untuk keluar") } }
        }
    }
    val videos = vm.visible()
    val activeCount = vm.shown.count { it.status == TaskStatus.DOWNLOADING || it.status == TaskStatus.MERGING || it.status == TaskStatus.QUEUED }
    val openTabs: () -> Unit = { cur()?.let { snap(it) }; showTabs = true }
    val onTab: (Tab) -> Unit = { t -> showTabs = false; if (t == Tab.BROWSER && tab == Tab.BROWSER) { cur()?.let { if (it.home && it.url.startsWith("http")) it.home = false } } else tab = t; if (t == Tab.BROWSER) { barsOn = true; tick++ } }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (c != null) AndroidView({ gv }, Modifier.fillMaxSize().padding(top = webTop), update = { v ->
                    if (v.session !== c.web.session) runCatching { v.setSession(c.web.session) }
                    v.visibility = if (onPage && !showTabs) View.VISIBLE else View.INVISIBLE
                })
                when (tab) {
                    Tab.BROWSER -> if (c == null || c.home) HomeScreen({ u -> go(u) }, vm.shown, { tab = Tab.DOWNLOADS }, c?.url?.takeIf { it.startsWith("http") }, { c?.home = false },
                        shortcuts,
                        { n, u ->
                            val full = if (u.startsWith("http")) u else "https://$u"; val h = hostOf(full)
                            if (h.isNotBlank()) {
                                val nm = n.ifBlank { h.removePrefix("www.").substringBefore('.').replaceFirstChar { it.uppercase() } }
                                shortcuts = shortcuts + Site(nm, h, palette[(h.hashCode() and 0x7fffffff) % palette.size], full); saveSites(sp(), shortcuts)
                            }
                        },
                        { st -> shortcuts = shortcuts - st; saveSites(sp(), shortcuts) }, engine, { tab = Tab.PROFILE })
                    Tab.DOWNLOADS -> Column(Modifier.fillMaxSize()) {
                        Row(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModePill(dlSub == 0, { dlSub = 0 }) { Text("Unduhan") }
                            ModePill(dlSub == 1, { dlSub = 1 }) { Text("File") }
                        }
                        Box(Modifier.weight(1f)) {
                            if (dlSub == 0) DownloadsScreen(vm, act)
                            else FilesScreen(act, vm.shown.count { it.status == TaskStatus.DONE }, spaces.firstOrNull { it.id == curSpace })
                        }
                    }
                    Tab.EXT -> ExtensionsSheet(act) { tab = Tab.BROWSER }
                    Tab.PROFILE -> if (!profSettings) Box(Modifier.fillMaxSize()) {
                        HistoryScreen(history, bookmarks, { u -> go(u) }, { sp().setList("hist", emptyList()); history = emptyList() },
                            { u -> sp().setList("bm", bookmarks - u); bookmarks = sp().list("bm") })
                        IconButton({ profSettings = true }, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 6.dp, end = 6.dp)) { Icon(Icons.Default.Settings, "Pengaturan", tint = Muted) }
                    } else Box(Modifier.fillMaxSize()) {
                        SettingsScreen(
                        act, adOn, { adOn = it }, vm.ads, { vm.ads = 0 }, allow, { allow = allow - it },
                        httpsOnly, { httpsOnly = it }, tpBlock, { tpBlock = it }, incog, { incog = it }, vpnOn, { vpnOn = it }, proxy, { proxy = it },
                        pUser, pPass, { a, b -> pUser = a; pPass = b }, engine, { engine = it },
                        { GeckoHost.clearCookies(); toast("Cookie dihapus") },
                        { tabs.forEach { it.web.clearCache(true) }; toast("Cache dihapus") },
                        { sp().setList("hist", emptyList()); history = emptyList() }, { sp().setList("bm", emptyList()); bookmarks = emptyList() },
                        saveTree, { treePicker.launch(null) }, { saveTree = ""; vm.prefs.setStr("tree", "") }, vm.prefs)
                        TextButton({ profSettings = false }, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 6.dp, end = 6.dp)) { Text("Profil", color = Blue) }
                    }
                }
                if (onPage && c != null) {
                    if (pageLoading && !barsOn) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).align(Alignment.TopCenter))
                    androidx.compose.animation.AnimatedVisibility(barsOn && !fs, Modifier.align(Alignment.TopCenter), enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
                        Column(Modifier.fillMaxWidth().background(Sf).statusBarsPadding()) {
                            Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).height(40.dp), shape = RoundedCornerShape(20.dp), color = SfHi) {
                                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val sec = input.startsWith("https")
                                    Icon(if (sec) Icons.Default.Lock else Icons.Default.Search, null, Modifier.size(16.dp), tint = if (sec) Blue else Muted)
                                    BasicTextField(
                                        input, { input = it }, Modifier.weight(1f).padding(horizontal = 8.dp).onFocusChanged { editing = it.isFocused }, singleLine = true,
                                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                        keyboardActions = KeyboardActions(onGo = { c.web.loadUrl(input.trim().toUrl()) })
                                    )
                                    IconButton({ if (pageLoading) { c.web.stopLoading(); pageLoading = false } else c.web.reload() }, Modifier.size(38.dp)) {
                                        Icon(if (pageLoading) Icons.Default.Close else Icons.Default.Refresh, "Muat ulang", Modifier.size(18.dp), tint = Muted)
                                    }
                                    IconButton({ showTools = true }, Modifier.size(38.dp)) { Icon(Icons.Default.MoreVert, "Opsi halaman", Modifier.size(18.dp), tint = Muted) }
                                }
                            }
                            if (pageLoading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp)) else Spacer(Modifier.height(2.dp))
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(barsOn && !fs, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                        Box(Modifier.background(Sf)) { ForgeNav(tab, false, activeCount, tabs.size, openTabs, onTab) }
                    }
                    if (videos.isNotEmpty() && !showTabs && !fs) Surface(
                        { vm.openSheet() }, Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = if (barsOn) 96.dp else 24.dp),
                        shape = CircleShape, color = Blue, shadowElevation = 6.dp
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(IcDownload, "Unduh video", Modifier.size(20.dp), tint = Color.White)
                            if (videos.size > 1) Text(" ${videos.size}", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (!onPage) ForgeNav(tab, false, activeCount, tabs.size, openTabs, onTab)
        }
        if (showTabs) TabSwitcher(tabs, idx, { selectTab(it); showTabs = false },
            { closeTab(it); if (tabs.isEmpty()) { showTabs = false; tab = Tab.BROWSER } }, { addTab(); showTabs = false },
            { repeat(tabs.size) { closeTab(0) }; showTabs = false; tab = Tab.BROWSER }, { showTabs = false },
            spaces, curSpace, { id -> switchSpace(id) },
            { n, p, t -> Privacy.create(act, n, p, t); spaces = Privacy.list(act); newTree = ""; toast("Ruang \"$n\" dibuat") },
            { id -> if (curSpace == id) switchSpace(""); Privacy.delete(act, id); spaces = Privacy.list(act); toast("Ruang dihapus") },
            newTree, { spaceTree.launch(null) }, { newTree = "" },
            { ForgeNav(Tab.BROWSER, true, activeCount, tabs.size, {}, onTab) })
        player?.let { p -> VideoPlayer(p.first, p.second) { player = null; Privacy.clearPlay(act) } }
    }

    if (vm.sheet) ModalBottomSheet({ vm.closeSheet() }, containerColor = Sf) { PickerContent(vm) }
    GeckoHost.permAsk?.let { PermDialog(it) }
    GeckoHost.popup?.let { PopupDialog(it) }
    GeckoHost.saveAsk?.let { SaveLoginDialog(it) }
    GeckoHost.selectAsk?.let { SelectLoginDialog(it) }
    if (onb) Onboarding(act, engine, { engine = it }, { treePicker.launch(null) }) { vm.prefs.setBool("onb", true); onb = false }

    if (showTools) ModalBottomSheet({ showTools = false }, containerColor = Sf) {
        val host = hostOf(input)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Opsi halaman", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (host.isNotEmpty()) Text(host, style = MaterialTheme.typography.bodySmall, color = Muted)
            if (videos.isNotEmpty()) ActionBtn("Unduh video (${videos.size})", Blue, Modifier.fillMaxWidth()) { showTools = false; vm.openSheet() }
            ActionBtn("Beranda", Blue, Modifier.fillMaxWidth()) { cur()?.home = true; showTools = false }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionBtn("Maju", Blue, Modifier.weight(1f)) { cur()?.web?.goForward(); showTools = false }
                val tw = cur(); val trOn = host.endsWith("translate.goog") && tw?.orig != null
                ActionBtn(if (trOn) "Tampilkan asli" else "Terjemahkan", Blue, Modifier.weight(1f), enabled = trOn || input.startsWith("http")) {
                    if (tw != null) {
                        if (trOn) { tw.web.loadUrl(tw.orig!!); tw.orig = null }
                        else {
                            tw.orig = input
                            tw.web.loadUrl("https://translate.google.com/translate?sl=auto&tl=${vm.prefs.str("trlang").ifBlank { "id" }}&u=${Uri.encode(input)}")
                        }
                    }
                    showTools = false
                }
            }
            SwitchRow("Ad-Block (semua situs)", null, adOn, Blue) { adOn = it }
            if (host.isNotEmpty()) SwitchRow("Ad-Block di situs ini", null, host !in allow, Blue) { on -> allow = if (on) allow - host else allow + host }
            SwitchRow("Blokir cookie pihak ketiga", null, tpBlock, Blue) { tpBlock = it }
            SwitchRow("DNS aman (situs terblokir)", null, Doh.enabled, Blue) { Doh.toggle(it) }
            SwitchRow("Mode desktop", null, desktop, Blue) { d ->
                desktop = d
                cur()?.web?.let { w -> w.desktop = d; w.reload() }
            }
            val web = input.startsWith("http")
            ActionBtn("Hapus cookie situs ini", Blue, enabled = web) { GeckoHost.clearHost(hostOf(input)); toast("Data situs dihapus") }
            ActionBtn("Hapus cache & semua cookie", Blue) {
                GeckoHost.clearCookies(); GeckoHost.clearCache(); toast("Dibersihkan")
            }
            ActionBtn("Bookmark halaman ini", Blue, enabled = web) {
                sp().push("bm", input); bookmarks = sp().list("bm"); showTools = false; toast("Ditambahkan ke bookmark")
            }
            ActionBtn("Bagikan tautan", Blue, enabled = web) {
                runCatching { act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, input), "Bagikan")) }
            }
        }
    }
}

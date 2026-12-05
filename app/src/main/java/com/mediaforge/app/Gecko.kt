package com.mediaforge.app

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Satu GeckoRuntime untuk seluruh aplikasi + ekstensi bawaan (deteksi video, proxy/DNS aman). */
object GeckoHost {
    lateinit var ctx: Context
    lateinit var rt: GeckoRuntime
    var view: GeckoView? = null
    var ext: WebExtension? = null
    val tabs = mutableListOf<GWeb>()
    @Volatile var proxyRule = "" // "host:port" atau kosong
    @Volatile var adOn = true // status Ad-Block untuk ekstensi (pemblokir permintaan)
    @Volatile var allowHosts: Set<String> = emptySet()

    const val BUILTIN_ID = "mf@gatra.search"

    // ---------- Sandi tersimpan ----------
    class SaveAsk(val origin: String, val user: String, val update: Boolean, val ok: () -> Unit, val never: () -> Unit, val no: () -> Unit)
    class SelectAsk(val users: List<String>, val pick: (Int) -> Unit, val cancel: () -> Unit)
    var saveAsk by mutableStateOf<SaveAsk?>(null)
    var selectAsk by mutableStateOf<SelectAsk?>(null)

    private fun entry(l: Vault.Login) = Autocomplete.LoginEntry.Builder().guid(l.id).origin(l.origin).formActionOrigin(l.origin).username(l.user).password(l.pass).build()

    @Volatile var priv = false // ruang privasi aktif: brankas sandi umum tidak dipakai
    private val storage = object : Autocomplete.StorageDelegate {
        override fun onLoginFetch(domain: String): GeckoResult<Array<Autocomplete.LoginEntry>>? =
            GeckoResult.fromValue(if (priv) emptyArray() else Vault.forDomain(domain).map { entry(it) }.toTypedArray())
        override fun onLoginSave(login: Autocomplete.LoginEntry) {
            val o: String? = login.origin
            if (o != null && Vault.enabled && !priv) Vault.save(o, login.username ?: "", login.password ?: "")
        }
    }

    val promptDel = object : GeckoSession.PromptDelegate {
        override fun onLoginSave(session: GeckoSession, request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
            if (priv) return GeckoResult.fromValue(request.dismiss())
            val opt = request.options.firstOrNull() ?: return null
            val e = opt.value
            val origin: String = e.origin ?: return null
            val user = e.username ?: ""; val pass = e.password ?: ""
            val old = Vault.find(origin, user)
            if (!Vault.enabled || Vault.isNever(origin) || old?.pass == pass) return GeckoResult.fromValue(request.dismiss())
            val r = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            saveAsk = SaveAsk(origin, user, old != null,
                { saveAsk = null; r.complete(request.confirm(opt)) },
                { saveAsk = null; Vault.neverFor(origin); r.complete(request.dismiss()) },
                { saveAsk = null; r.complete(request.dismiss()) })
            return r
        }
        override fun onLoginSelect(session: GeckoSession, request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
            val opts = request.options.toList()
            if (opts.isEmpty() || !Vault.enabled || priv) return null
            val r = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            selectAsk = SelectAsk(opts.map { it.value.username ?: "(tanpa nama)" },
                { i -> selectAsk = null; r.complete(request.confirm(opts[i])) },
                { selectAsk = null; r.complete(request.dismiss()) })
            return r
        }
    }

    /** Aksi toolbar (popup) tiap ekstensi: ikon, judul, badge. */
    val actions = mutableStateMapOf<String, WebExtension.Action>()
    val icons = mutableStateMapOf<String, Bitmap>()
    var popup by mutableStateOf<GeckoSession?>(null)
    var popupName by mutableStateOf("")

    fun closePopup() { popup?.let { runCatching { it.close() } }; popup = null }

    private fun openPopup(e: WebExtension): GeckoResult<GeckoSession> {
        closePopup()
        val s = GeckoSession()
        s.contentDelegate = object : GeckoSession.ContentDelegate { override fun onCloseRequest(session: GeckoSession) { closePopup() } }
        s.open(rt)
        popup = s; popupName = if (e.id == BUILTIN_ID) "Gatra Helper" else e.metaData?.name ?: e.id
        DebugLog.add("EKSTENSI", "popup dibuka: $popupName")
        return GeckoResult.fromValue(s)
    }

    private val actionDel = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (session != null) return
            actions[extension.id] = action
            action.icon?.getBitmap(96)?.accept({ b -> if (b != null) icons[extension.id] = b }, { })
        }
        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = openPopup(extension)
        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? = openPopup(extension)
    }
    fun hook(e: WebExtension?) { if (e != null && e.id != BUILTIN_ID && !e.isBuiltIn) e.setActionDelegate(actionDel) }
    fun clickAction(id: String) { actions[id]?.let { DebugLog.add("EKSTENSI", "klik aksi $id"); it.click() } }

    /** Permintaan izin saat memasang ekstensi (dialog ditampilkan oleh UI). */
    class PermAsk(val name: String, val perms: List<String>, val origins: List<String>, val result: GeckoResult<WebExtension.PermissionPromptResponse>)
    var permAsk by mutableStateOf<PermAsk?>(null)

    private val prompt = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(extension: WebExtension, permissions: Array<String>, origins: Array<String>, dataCollectionPermissions: Array<String>): GeckoResult<WebExtension.PermissionPromptResponse>? {
            val r = GeckoResult<WebExtension.PermissionPromptResponse>()
            DebugLog.add("EKSTENSI", "minta izin: ${extension.metaData.name} ${permissions.toList()} ${origins.toList()}")
            permAsk = PermAsk(extension.metaData.name ?: extension.id, permissions.toList(), origins.toList(), r)
            return r
        }
    }

    fun extList(cb: (List<WebExtension>) -> Unit) {
        rt.webExtensionController.list().accept({ l -> l.orEmpty().forEach { hook(it) }; cb(l.orEmpty().sortedByDescending { it.id == BUILTIN_ID }) }, { t -> DebugLog.add("EKSTENSI", "gagal membaca daftar: ${t?.message}"); cb(emptyList()) })
    }
    fun extSet(e: WebExtension, on: Boolean, done: () -> Unit) {
        if (e.id == BUILTIN_ID) return
        val c = rt.webExtensionController
        (if (on) c.enable(e, WebExtensionController.EnableSource.USER) else c.disable(e, WebExtensionController.EnableSource.USER))
            .accept({ DebugLog.add("EKSTENSI", "${e.metaData.name} ${if (on) "diaktifkan" else "dinonaktifkan"}"); done() }, { t -> DebugLog.add("EKSTENSI", "gagal ubah status: ${t?.message}"); done() })
    }
    fun extRemove(e: WebExtension, done: () -> Unit) {
        if (e.id == BUILTIN_ID || e.isBuiltIn) return
        rt.webExtensionController.uninstall(e).accept({ DebugLog.add("EKSTENSI", "${e.metaData.name} dihapus"); done() }, { t -> DebugLog.add("EKSTENSI", "gagal hapus: ${t?.message}"); done() })
    }
    /** Pasang dari tautan AMO (halaman add-on) atau tautan langsung .xpi. [msg] dipanggil dengan hasil. */
    fun extInstallUrl(link: String, msg: (String) -> Unit) {
        val l = link.trim()
        val slug = Regex("""addons\.mozilla\.org/[^?#]*?/addon/([^/?#]+)""").find(l)?.groupValues?.get(1)
        val xpi = when {
            slug != null -> "https://addons.mozilla.org/firefox/downloads/latest/$slug/latest.xpi"
            l.startsWith("http") && l.substringBefore('?').endsWith(".xpi") -> l
            else -> { msg("Tautan tidak dikenali. Gunakan tautan addons.mozilla.org atau .xpi"); return }
        }
        install(xpi, msg)
    }
    fun extInstallXpi(xpi: String, msg: (String) -> Unit) = install(xpi, msg)

    // ---------- Katalog AMO (cari & jelajahi seperti Firefox) ----------
    class Addon(val guid: String, val name: String, val summary: String, val icon: String, val xpi: String, val users: Long, val rating: Double)
    private val amo = OkHttpClient.Builder().dns(DohDns).connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build()
    private fun JSONObject.loc(k: String): String = when (val v = opt(k)) {
        is String -> v
        is JSONObject -> v.optString("en-US").ifEmpty { v.keys().asSequence().firstOrNull()?.let { v.optString(it) } ?: "" }
        else -> ""
    }
    /** Kosong = ekstensi terpopuler untuk Android. Hasil dipanggil di thread latar. */
    fun amoSearch(q: String, cb: (List<Addon>?, String?) -> Unit) {
        Thread {
            try {
                val url = "https://addons.mozilla.org/api/v5/addons/search/?app=android&type=extension&sort=${if (q.isBlank()) "users" else "relevance,users"}&page_size=30&lang=id" + if (q.isBlank()) "" else "&q=${Uri.encode(q.trim())}"
                val body = amo.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { if (it.isSuccessful) it.body?.string() else throw RuntimeException("HTTP ${it.code}") }
                val arr = JSONObject(body ?: "{}").optJSONArray("results")
                val out = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it) }.mapNotNull { o ->
                    val xpi = o.optJSONObject("current_version")?.optJSONObject("file")?.optString("url").orEmpty()
                    if (xpi.isEmpty()) null else Addon(o.optString("guid"), o.loc("name"), o.loc("summary"), o.optString("icon_url"), xpi,
                        o.optLong("average_daily_users"), o.optJSONObject("ratings")?.optDouble("average") ?: 0.0)
                }
                DebugLog.add("EKSTENSI", "katalog AMO q='$q' hasil=${out.size}")
                cb(out, null)
            } catch (e: Exception) { DebugLog.add("EKSTENSI", "katalog AMO gagal: ${e.message}"); cb(null, "Gagal memuat katalog: ${e.message ?: e.javaClass.simpleName}") }
        }.start()
    }

    fun extInstallFile(u: Uri, msg: (String) -> Unit) {
        try {
            val f = java.io.File(ctx.cacheDir, "pasang.xpi")
            ctx.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            install(Uri.fromFile(f).toString(), msg)
        } catch (e: Exception) { DebugLog.add("EKSTENSI", "baca file gagal: ${e.message}"); msg("Gagal membaca file: ${e.message}") }
    }
    private fun install(uri: String, msg: (String) -> Unit) {
        DebugLog.add("EKSTENSI", "memasang $uri")
        rt.webExtensionController.install(uri, WebExtensionController.INSTALLATION_METHOD_MANAGER).accept(
            { e -> hook(e); DebugLog.add("EKSTENSI", "terpasang: ${e?.metaData?.name}"); msg("Terpasang: ${e?.metaData?.name ?: ""}") },
            { t -> DebugLog.add("EKSTENSI", "gagal pasang: ${t?.message}"); msg(if (permAsk == null && t?.message?.contains("USER_CANCELED") == true) "Dibatalkan" else "Gagal memasang: ${t?.message}") })
    }

    private val bg = object : WebExtension.MessageDelegate {
        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
            val m = message as? JSONObject ?: return null
            when (m.optString("k")) {
                "cfg" -> return GeckoResult.fromValue<Any>(JSONObject().put("p", proxyRule).put("ab", adOn).put("al", org.json.JSONArray(allowHosts.toList())))
                "b" -> {
                    val sh = view?.session
                    val tb = tabs.firstOrNull { it.session === sh }
                    DebugLog.add("ADBLOCK", "diblokir +${m.optInt("n", 1)}")
                    repeat(m.optInt("n", 1).coerceIn(1, 100)) { tb?.adBlocked() }
                }
                "s" -> {
                    val top = m.optString("top")
                    DebugLog.add("VIDEO", "aliran terdeteksi: ${m.optString("u").take(300)}")
                    val shown = view?.session
                    val t = tabs.firstOrNull { it.url == top } ?: tabs.firstOrNull { it.session === shown }
                    t?.stream(m)
                }
            }
            return null
        }
    }

    fun init(c: Context) {
        if (::rt.isInitialized) return
        ctx = c.applicationContext
        rt = GeckoRuntime.create(ctx)
        Vault.init(ctx)
        rt.settings.setLoginAutofillEnabled(true)
        rt.setAutocompleteStorageDelegate(storage)
        rt.webExtensionController.promptDelegate = prompt
        rt.webExtensionController.list().accept({ l -> l?.forEach { hook(it) } }, { })
        rt.settings.contentBlocking.setAntiTracking(ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.CRYPTOMINING)
        rt.webExtensionController.ensureBuiltIn("resource://android/assets/mf/", "mf@gatra.search").accept({ e ->
            if (e != null) { ext = e; e.setMessageDelegate(bg, "browser"); tabs.toList().forEach { it.attach(e) }; DebugLog.add("EKSTENSI", "Gatra Helper termuat") }
        }, { t -> DebugLog.add("EKSTENSI", "gagal memuat Gatra Helper: ${t?.message}") })
    }

    fun setThirdPartyBlock(on: Boolean) {
        rt.settings.contentBlocking.cookieBehavior =
            if (on) ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY else ContentBlocking.CookieBehavior.ACCEPT_ALL
    }
    fun clearCookies() { rt.storageController.clearData(StorageController.ClearFlags.COOKIES) }
    fun clearCache() { rt.storageController.clearData(StorageController.ClearFlags.ALL_CACHES) }
    fun clearHost(host: String) {
        if (host.isNotBlank()) rt.storageController.clearDataFromHost(host, StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES)
    }

    /** Cuplikan halaman (hanya untuk tab yang sedang tampil). */
    fun snap(t: GWeb, done: (Bitmap) -> Unit) {
        val v = view ?: return
        if (v.session !== t.session) return
        v.capturePixels().accept({ b -> if (b != null) done(b) }, { })
    }
}

/** Satu tab = satu GeckoSession. API sengaja dibuat mirip WebView agar UI tidak banyak berubah. */
class GWeb(
    private val act: Activity,
    private val onAd: () -> Unit,
    private val onStream: (DetectedVideoStream) -> Unit,
    private val onPage: (String) -> Unit,
    private val onLoading: (Boolean) -> Unit,
    private val onMeta: (String, String) -> Unit,
    private val onFull: (Boolean) -> Unit,
    ctxId: String? = null
) {
    val session = GeckoSession(GeckoSessionSettings.Builder().apply { if (ctxId != null) contextId(ctxId) }.build())
    @Volatile var adBlock = true
        set(v) { field = v; GeckoHost.adOn = v; applyTp() }
    @Volatile var allow: Set<String> = emptySet()
        set(v) { field = v; GeckoHost.allowHosts = v; applyTp() }
    @Volatile var httpsOnly = false
    @Volatile var proxyUser = ""
    @Volatile var proxyPass = ""
    var desktop = false
        set(v) {
            field = v
            session.settings.userAgentMode = if (v) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            session.settings.viewportMode = if (v) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
    @Volatile var url = ""
        private set
    var scrollY = 0
        private set
    private var canBack = false
    private var pTitle = ""
    private var pThumb = ""
    private val siteSuffix = Regex("""\s*[-|–—]\s*[\w.]+\.\w{2,}\s*$""")
    private val rx = Regex("""\.(mp4|webm|mkv|mov|m3u8|mpd)(\?|$)""", RegexOption.IGNORE_CASE)
    private val segRx = Regex("""(^|[/_.-])(seg(ment)?|frag(ment)?|chunk|init)[-_]?\d*\.(mp4|m4s)""", RegexOption.IGNORE_CASE)
    private val okSchemes = setOf("http", "https", "about", "data", "blob", "resource", "jar", "moz-extension")

    private fun active() = adBlock && hostOf(url) !in allow
    private fun applyTp() { session.settings.useTrackingProtection = active() }
    private fun isLocal(u: String) = u.startsWith("http://127.0.0.1") || u.startsWith("http://localhost")
    private fun deny(): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.DENY)

    fun adBlocked() { onAd() }
    fun canGoBack() = canBack
    fun loadUrl(u: String) { session.load(GeckoSession.Loader().uri(u)) }
    fun reload() { session.reload() }
    fun stopLoading() { session.stop() }
    fun goBack() { session.goBack() }
    fun goForward() { session.goForward() }
    fun exitFs() { session.exitFullScreen() }
    fun clearCache(all: Boolean) { GeckoHost.clearCache() }
    fun destroy() {
        GeckoHost.tabs.remove(this)
        val v = GeckoHost.view
        if (v != null && v.session === session) v.releaseSession()
        session.close()
    }

    private fun meta(title: String, thumb: String) {
        val t = title.replace(siteSuffix, "").trim()
        if (t.isNotEmpty()) pTitle = t
        if (thumb.startsWith("http")) pThumb = thumb
        onMeta(pTitle, pThumb)
    }

    fun stream(m: JSONObject) = report(m.optString("u"), m.optString("ct"), m.optString("ck"), m.optString("ua"))

    private fun report(u: String, ctype: String, ck: String = "", ua: String = "") {
        val ext = rx.find(u)?.groupValues?.get(1)?.lowercase()
        val seg = segRx.containsMatchIn(u.substringBefore('?'))
        val t = when {
            ctype.contains("mpegurl", true) || ext == "m3u8" -> StreamType.HLS
            ctype.contains("dash+xml", true) || ext == "mpd" -> StreamType.DASH
            ext != null && !seg -> StreamType.DIRECT
            ctype.startsWith("video/", true) && !seg -> StreamType.DIRECT
            else -> return
        }
        onStream(DetectedVideoStream(u, t, mapOf("Cookie" to ck, "Referer" to url, "User-Agent" to ua), url, pTitle, pThumb))
    }

    private fun setFs(f: Boolean) {
        act.requestedOrientation = if (f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val ic = WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (f) {
            ic.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ic.hide(WindowInsetsCompat.Type.systemBars())
        } else ic.show(WindowInsetsCompat.Type.systemBars())
        onFull(f)
    }

    fun attach(e: WebExtension) { session.webExtensionController.setMessageDelegate(e, cs, "browser") }

    private val cs = object : WebExtension.MessageDelegate {
        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
            val m = message as? JSONObject ?: return null
            when (m.optString("k")) {
                "m" -> meta(m.optString("t"), m.optString("p"))
                "v" -> report(m.optString("u"), "")
            }
            return null
        }
    }

    private val nav = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(s: GeckoSession, u: String?, perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
            if (u == null || u.startsWith("about:")) return
            DebugLog.add("NAV", u)
            url = u; applyTp(); onPage(u)
        }
        override fun onCanGoBack(s: GeckoSession, b: Boolean) { canBack = b }
        override fun onLoadRequest(s: GeckoSession, r: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            val u = r.uri
            val sc = u.substringBefore(':').lowercase()
            if (u.startsWith("https://gatra.local/")) { loadUrl(GatraServer.base() + u.removePrefix("https://gatra.local")); return deny() }
            if (u.startsWith("http://127.0.0.1:") && !u.startsWith(GatraServer.base())) {
                loadUrl(GatraServer.base() + "/" + u.substringAfter("http://127.0.0.1:").substringAfter('/')); return deny()
            }
            if (sc !in okSchemes) return deny()
            if (httpsOnly && sc == "http" && !isLocal(u)) { loadUrl("https://" + u.removePrefix("http://")); return deny() }
            if (r.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                if (active() && !r.hasUserGesture) { onAd(); return deny() }
                loadUrl(u); return deny()
            }
            return null
        }
        override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? = GeckoResult.fromValue<GeckoSession>(null)
    }

    private val prog = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(s: GeckoSession, u: String) { DebugLog.add("MUAT", "mulai $u"); pTitle = ""; pThumb = ""; onLoading(true) }
        override fun onPageStop(s: GeckoSession, success: Boolean) { DebugLog.add("MUAT", "selesai ok=$success"); onLoading(false) }
    }

    private val cont = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(s: GeckoSession, t: String?) { if (!t.isNullOrBlank()) meta(t, "") }
        override fun onFullScreen(s: GeckoSession, f: Boolean) { setFs(f) }
    }

    private val scr = object : GeckoSession.ScrollDelegate {
        override fun onScrollChanged(s: GeckoSession, x: Int, y: Int) { scrollY = y }
    }

    private val blk = object : ContentBlocking.Delegate {
        override fun onContentBlocked(s: GeckoSession, e: ContentBlocking.BlockEvent) { onAd() }
    }

    init {
        GeckoHost.init(act)
        session.navigationDelegate = nav
        session.progressDelegate = prog
        session.contentDelegate = cont
        session.scrollDelegate = scr
        session.contentBlockingDelegate = blk
        session.promptDelegate = GeckoHost.promptDel
        session.open(GeckoHost.rt)
        GeckoHost.tabs += this
        GeckoHost.ext?.let { attach(it) }
    }
}

/** Server HTTP kecil di 127.0.0.1 yang melayani halaman GatraSearch (tanpa domain, tanpa server luar). */
object GatraServer {
    @Volatile private var port = 0

    @Synchronized fun base(): String {
        if (port == 0) {
            val ss = try { ServerSocket(47831, 50, InetAddress.getByName("127.0.0.1")) } catch (e: Exception) { ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")) }
            port = ss.localPort
            Thread {
                while (true) {
                    val s = try { ss.accept() } catch (e: Exception) { break }
                    Thread { handle(s) }.start()
                }
            }.apply { isDaemon = true }.start()
        }
        return "http://127.0.0.1:$port"
    }

    private fun handle(sock: Socket) = sock.use { s ->
        try {
            s.soTimeout = 10000
            val rd = s.getInputStream().bufferedReader()
            val line = rd.readLine() ?: return@use
            while (true) { val h = rd.readLine() ?: break; if (h.isEmpty()) break }
            val target = line.split(" ").getOrNull(1) ?: "/"
            val u = Uri.parse("http://127.0.0.1$target")
            val fav = u.path == "/favicon.ico"
            val api = u.path == "/save" || u.path == "/share"
            val body = if (fav) ByteArray(0) else Gatra.html(GeckoHost.ctx, u).toByteArray()
            val out = s.getOutputStream()
            out.write("HTTP/1.1 ${if (fav) "404 Not Found" else "200 OK"}\r\nContent-Type: ${if (api) "application/json" else "text/html"}; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(body); out.flush()
        } catch (_: Exception) {}
    }
}

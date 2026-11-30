package com.mediaforge.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DohProvider(val key: String, val name: String, val url: String, val ips: List<String>)

/** DNS terenkripsi (DNS-over-HTTPS): melewati pemblokiran berbasis DNS dari ISP. Server dipilih otomatis yang tercepat. */
object Doh {
    val providers = listOf(
        DohProvider("cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
        DohProvider("google", "Google", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4")),
        DohProvider("quad9", "Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112"))
    )
    var enabled by mutableStateOf(true)
    var status by mutableStateOf("")
    private var prefs: Prefs? = null
    @Volatile private var resolver: DnsOverHttps? = null
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val plain = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).build()

    private fun build(p: DohProvider) = DnsOverHttps.Builder().client(plain).url(p.url.toHttpUrl())
        .bootstrapDnsHosts(p.ips.map { InetAddress.getByName(it) }).includeIPv6(false).build()

    @Synchronized fun init(p: Prefs) {
        if (prefs != null) return
        prefs = p; enabled = p.bool("doh", true); apply()
    }

    private fun provKey() = prefs?.str("dohp").orEmpty().ifBlank { "auto" }

    private fun apply() {
        cache.clear()
        val k = provKey()
        if (k == "auto") {
            val best = providers.firstOrNull { it.key == prefs?.str("dohbest") } ?: providers[0]
            resolver = build(best); status = best.name; benchmark()
        } else {
            val p = providers.firstOrNull { it.key == k } ?: providers[0]
            resolver = build(p); status = p.name
        }
    }

    fun toggle(b: Boolean) { enabled = b; prefs?.setBool("doh", b); cache.clear() }
    fun setProvider(k: String) { prefs?.setStr("dohp", k); apply() }

    private fun time(p: DohProvider): Long = try {
        val d = build(p); val t0 = System.nanoTime()
        d.lookup("www.wikipedia.org"); d.lookup("www.google.com")
        (System.nanoTime() - t0) / 2_000_000
    } catch (e: Exception) { -1L }

    /** Uji semua server secara paralel, pakai yang tercepat (mode Otomatis). */
    private fun benchmark() {
        AppScope.scope.launch(Dispatchers.IO) {
            status = "Menguji kecepatan…"
            val res = providers.map { p -> async { p to time(p) } }.awaitAll().filter { it.second > 0 }
            val best = res.minByOrNull { it.second }
            if (best == null) { status = "Gagal menguji (pakai DNS sistem)"; return@launch }
            prefs?.setStr("dohbest", best.first.key)
            if (provKey() == "auto") { resolver = build(best.first); status = "${best.first.name} • ${best.second} ms (tercepat)" }
        }
    }

    fun lookup(host: String): List<InetAddress> {
        if (!enabled || host == "localhost" || host.contains(':') || host.all { it.isDigit() || it == '.' }) return Dns.SYSTEM.lookup(host)
        val now = System.currentTimeMillis()
        cache[host]?.let { if (now - it.first < 300_000) return it.second }
        val res = try { resolver?.lookup(host)?.takeIf { it.isNotEmpty() } } catch (e: Exception) { null }
        if (res != null) { cache[host] = now to res; return res }
        return Dns.SYSTEM.lookup(host)
    }
}

/** DNS untuk OkHttp (unduhan, pratinjau). */
object DohDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = Doh.lookup(hostname)
}

/** Proxy lokal 127.0.0.1: WebView memakainya agar semua koneksi browser di-resolve lewat DoH. */
object DohProxy {
    @Volatile private var server: ServerSocket? = null
    @Volatile var port = 0

    @Synchronized fun start(): Int {
        if (server != null) return port
        val s = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        server = s; port = s.localPort
        thread(isDaemon = true, name = "doh-proxy") {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { runCatching { serve(c) }; runCatching { c.close() } }
            }
            server = null
        }
        return port
    }

    private fun readHead(i: InputStream): String? {
        val sb = ByteArrayOutputStream(); var m = 0
        while (sb.size() < 65536) {
            val b = i.read(); if (b < 0) return null
            sb.write(b)
            m = when {
                b == 13 && (m == 0 || m == 2) -> m + 1
                b == 10 && (m == 1 || m == 3) -> m + 1
                b == 13 -> 1
                else -> 0
            }
            if (m == 4) return sb.toString("ISO-8859-1")
        }
        return null
    }

    private fun open(host: String, port: Int): Socket? {
        val addrs = try { Doh.lookup(host) } catch (e: Exception) { return null }
        for (a in addrs) {
            val s = Socket()
            try { s.connect(InetSocketAddress(a, port), 8000); s.soTimeout = 300_000; s.tcpNoDelay = true; return s }
            catch (e: Exception) { runCatching { s.close() } }
        }
        return null
    }

    private fun serve(c: Socket) {
        c.soTimeout = 300_000; c.tcpNoDelay = true
        val out = c.getOutputStream()
        val head = readHead(c.getInputStream()) ?: return
        val lines = head.split("\r\n")
        val first = lines[0].split(" ")
        if (first.size < 3) return
        val bad = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray()
        if (first[0].equals("CONNECT", true)) {
            val host = first[1].substringBeforeLast(':'); val port = first[1].substringAfterLast(':').toIntOrNull() ?: 443
            val up = open(host, port) ?: run { out.write(bad); out.flush(); return }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray()); out.flush()
            pipe(c, up)
        } else {
            val url = runCatching { URL(first[1]) }.getOrNull() ?: return
            val up = open(url.host, if (url.port > 0) url.port else 80) ?: run { out.write(bad); out.flush(); return }
            val sb = StringBuilder("${first[0]} ${url.file.ifEmpty { "/" }} ${first[2]}\r\n")
            lines.drop(1).filter { it.isNotEmpty() && !it.startsWith("Proxy-", true) && !it.startsWith("Connection:", true) }
                .forEach { sb.append(it).append("\r\n") }
            sb.append("Connection: close\r\n\r\n")
            up.getOutputStream().write(sb.toString().toByteArray(Charsets.ISO_8859_1)); up.getOutputStream().flush()
            pipe(c, up)
        }
    }

    private fun copy(from: Socket, to: Socket) {
        try {
            val i = from.getInputStream(); val o = to.getOutputStream(); val buf = ByteArray(16384)
            while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); o.flush() }
        } catch (e: Exception) { }
        runCatching { to.shutdownOutput() }
    }

    private fun pipe(a: Socket, b: Socket) {
        val t = thread(isDaemon = true) { copy(a, b) }
        copy(b, a)
        t.join(60000)
        runCatching { a.close() }; runCatching { b.close() }
    }
}

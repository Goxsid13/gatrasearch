package com.mediaforge.app

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Log debug ringan: disimpan di memori + berkas (tetap ada setelah aplikasi ditutup/crash). */
object DebugLog {
    private const val MAX = 3000
    private val buf = ArrayDeque<String>()
    private var file: File? = null
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.US)
    var rev by mutableStateOf(0)
        private set
    // rev hanya boleh diubah di thread utama DI LUAR komposisi, jadi selalu lewat post (digabung agar tidak membanjiri).
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val pending = java.util.concurrent.atomic.AtomicBoolean(false)

    fun init(c: Context) {
        if (file != null) return
        val f = File(c.filesDir, "debug.log")
        file = f
        runCatching { if (f.length() > 1_000_000) f.writeText("") }
        runCatching { synchronized(this) { f.readLines().takeLast(MAX).forEach { buf.addLast(it) } } }
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { add("CRASH", "thread=${t.name}\n" + android.util.Log.getStackTraceString(e)) }
            old?.uncaughtException(t, e)
        }
        add("APP", "mulai • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) • ${Build.MODEL} • ${Build.SUPPORTED_ABIS.firstOrNull()}")
    }

    fun add(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] ${msg.take(1500)}"
        synchronized(this) {
            buf.addLast(line)
            while (buf.size > MAX) buf.removeFirst()
            runCatching { file?.appendText(line + "\n") }
        }
        if (pending.compareAndSet(false, true)) main.post { pending.set(false); rev++ }
    }

    fun text(last: Int = MAX): String = synchronized(this) { buf.toList().takeLast(last).joinToString("\n") }
    fun count(): Int = synchronized(this) { buf.size }

    fun clear() {
        synchronized(this) { buf.clear(); runCatching { file?.writeText("") } }
        add("APP", "log dihapus")
    }
}

package com.mediaforge.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** Pembaruan otomatis APK dari GitHub Releases: jam 09.00 & 21.00, plus setiap aplikasi dibuka. */
object Updater {
    const val REPO = "Goxsid13/gatrasearch"
    private const val WORK = "gatra_update"
    private const val CH = "upd"
    const val ACTION = "com.mediaforge.app.UPDATE_STATUS"

    private const val INTERVAL = 2 * 24 * 3600_000L

    /** Pengecekan otomatis hanya jalan bila sudah >= 2 hari sejak pengecekan terakhir yang berhasil. Tombol manual selalu boleh. */
    fun due(c: Context, every: Long = INTERVAL): Boolean = System.currentTimeMillis() - (Prefs(c).str("upd_check").toLongOrNull() ?: 0L) >= every
    private const val OPEN_EVERY = 3 * 3600_000L

    class Info(val code: Long, val url: String, val name: String, val size: Long)

    var status by mutableStateOf("")
    var checking by mutableStateOf(false)
    @Volatile var foreground = false

    private val http = OkHttpClient.Builder().dns(DohDns).connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    fun installedCode(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
    fun versionName(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""
    fun enabled(c: Context) = Prefs(c).bool("upd_on", true)
    fun canInstall(c: Context) = c.packageManager.canRequestPackageInstalls()
    fun permIntent(c: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))

    fun background(c: Context) = Prefs(c).bool("upd_bg", false)

    fun setEnabled(c: Context, v: Boolean) {
        Prefs(c).setBool("upd_on", v)
        if (v && background(c)) schedule(c, false) else WorkManager.getInstance(c).cancelUniqueWork(WORK)
        DebugLog.add("UPDATE", "pembaruan otomatis ${if (v) "aktif" else "mati"}")
    }

    /** Cek terjadwal di latar belakang (opsional, default mati): tiap 2 hari sekitar 09.00 / 21.00. */
    fun setBackground(c: Context, v: Boolean) {
        Prefs(c).setBool("upd_bg", v)
        if (v && enabled(c)) schedule(c, false) else WorkManager.getInstance(c).cancelUniqueWork(WORK)
        DebugLog.add("UPDATE", "cek latar belakang ${if (v) "aktif" else "mati"}")
    }

    private fun delayToNextSlot(): Long {
        val now = Calendar.getInstance()
        for (h in intArrayOf(9, 21)) {
            val t = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            if (t.after(now)) return t.timeInMillis - now.timeInMillis
        }
        val t = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        return t.timeInMillis - now.timeInMillis
    }

    /** [chain] true dipanggil dari worker yang sedang berjalan (antre setelahnya). */
    fun schedule(c: Context, chain: Boolean) {
        val req = OneTimeWorkRequestBuilder<UpdateWorker>().setInitialDelay(delayToNextSlot(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK, if (chain) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    /** Dipanggil tiap aplikasi dibuka. */
    fun onOpen(c: Context) {
        val p = Prefs(c); p.setStr("upd_open", System.currentTimeMillis().toString())
        if (!enabled(c)) return
        if (background(c)) schedule(c, false) else WorkManager.getInstance(c).cancelUniqueWork(WORK)
        if (due(c, OPEN_EVERY)) Thread { runCheck(c, false) }.start()
    }

    private fun latest(): Info? = try {
        val body = http.newCall(Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest").header("Accept", "application/vnd.github+json").build()).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}")
            it.body!!.string()
        }
        val j = JSONObject(body)
        val a = j.getJSONArray("assets")
        var res: Info? = null
        for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
            if (res == null && o.getString("name").endsWith(".apk")) res = Info(j.getString("tag_name").removePrefix("v").toLong(), o.getString("browser_download_url"), j.optString("name"), o.optLong("size"))
        }
        res
    } catch (e: Exception) { DebugLog.add("UPDATE", "gagal cek rilis: ${e.message}"); null }

    private fun download(c: Context, i: Info): File? = try {
        val dir = File(c.cacheDir, "update").apply { mkdirs(); listFiles()?.forEach { f -> if (!f.name.contains("${i.code}")) f.delete() } }
        val f = File(dir, "gatra-${i.code}.apk")
        if (!(f.exists() && (i.size <= 0 || f.length() == i.size))) {
            status = "Mengunduh pembaruan…"
            http.newCall(Request.Builder().url(i.url).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                f.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
            }
        }
        val info = c.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info == null || info.packageName != c.packageName) { f.delete(); error("APK tidak valid") }
        f
    } catch (e: Exception) { DebugLog.add("UPDATE", "gagal unduh: ${e.message}"); null }

    private fun install(c: Context, f: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            if (android.os.Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            f.inputStream().use { i -> s.openWrite("gatra.apk", 0, f.length()).use { o -> i.copyTo(o); s.fsync(o) } }
            val pend = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java).setAction(ACTION).setPackage(c.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pend.intentSender)
        }
    }

    /** Blocking. [background]=true dari jadwal. Mengembalikan pesan status. */
    fun runCheck(c: Context, background: Boolean): String {
        if (checking) return status
        checking = true
        try {
            status = "Memeriksa pembaruan…"
            val info = latest() ?: return "Gagal memeriksa pembaruan".also { status = it }
            Prefs(c).setStr("upd_check", System.currentTimeMillis().toString())
            val cur = installedCode(c)
            if (info.code <= cur) return "Sudah versi terbaru (${versionName(c)})".also { status = it; DebugLog.add("UPDATE", it) }
            DebugLog.add("UPDATE", "versi baru ${info.name} ($cur -> ${info.code})")
            if (!canInstall(c)) {
                status = "Pembaruan ${info.name} tersedia. Izinkan pemasangan dari Gatra di Pengaturan."
                if (background) notify(c, "Pembaruan Gatra tersedia", "Ketuk untuk mengizinkan pemasangan otomatis", PendingIntent.getActivity(c, 8, permIntent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                return status
            }
            val f = download(c, info) ?: return "Gagal mengunduh pembaruan".also { status = it }
            if (background && missedOpens(c) >= 2) notify(c, "Gatra diperbarui", "Memasang versi ${info.name} secara otomatis", null)
            status = "Memasang ${info.name}…"
            install(c, f)
            return status
        } catch (e: Exception) {
            DebugLog.add("UPDATE", "galat: ${e.message}"); status = "Gagal memperbarui: ${e.message}"; return status
        } finally { checking = false }
    }

    /** Berapa kali jadwal berturut-turut aplikasi tidak dibuka. */
    fun missedOpens(c: Context): Int = Prefs(c).str("upd_miss").toIntOrNull() ?: 0
    fun noteRun(c: Context) {
        val p = Prefs(c); val open = p.str("upd_open").toLongOrNull() ?: 0L; val run = p.str("upd_run").toLongOrNull() ?: 0L
        p.setStr("upd_miss", if (open < run || run == 0L && open == 0L) ((p.str("upd_miss").toIntOrNull() ?: 0) + 1).toString() else "0")
        p.setStr("upd_run", System.currentTimeMillis().toString())
    }

    fun notify(c: Context, title: String, text: String, tap: PendingIntent?) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Pembaruan aplikasi", NotificationManager.IMPORTANCE_DEFAULT))
        val b = android.app.Notification.Builder(c, CH).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).setContentText(text).setAutoCancel(true)
        if (tap != null) b.setContentIntent(tap)
        runCatching { nm.notify(4242, b.build()) }
    }
}

class UpdateWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result {
        val c = applicationContext
        DebugLog.init(c)
        if (!Updater.enabled(c) || !Updater.background(c)) return Result.success()
        Updater.noteRun(c)
        DebugLog.add("UPDATE", "jadwal berjalan (tak dibuka ${Updater.missedOpens(c)}x)")
        if (Updater.due(c)) runCatching { Updater.runCheck(c, true) } else DebugLog.add("UPDATE", "belum 2 hari sejak pengecekan terakhir, dilewati")
        Updater.schedule(c, true)
        return Result.success()
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val conf = (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)) ?: return
                conf.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                DebugLog.add("UPDATE", "butuh konfirmasi pengguna (foreground=${Updater.foreground})")
                if (Updater.foreground) c.startActivity(conf)
                else Updater.notify(c, "Pembaruan Gatra siap dipasang", "Ketuk untuk memasang versi terbaru", PendingIntent.getActivity(c, 7, conf, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            PackageInstaller.STATUS_SUCCESS -> DebugLog.add("UPDATE", "pemasangan berhasil")
            else -> { val m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "kode $st"; DebugLog.add("UPDATE", "pemasangan gagal: $m"); Updater.status = "Pemasangan gagal: $m" }
        }
    }
}

package com.mediaforge.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.ConcurrentHashMap

/** Scope & state level aplikasi: unduhan tetap jalan walau Activity ditutup. */
object AppScope { val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default) }

object TaskStore {
    val tasks = mutableStateListOf<DownloadTaskUiState>()
    val src = ConcurrentHashMap<String, Pair<DetectedVideoStream, VideoQualityOption>>()
    val jobs = ConcurrentHashMap<String, Job>()
    val sp = ConcurrentHashMap<String, String>() // id unduhan -> id ruang privasi
    var onAction: ((String) -> Unit)? = null
}

/** Kait siklus hidup Activity (simpan tab saat aplikasi ditinggalkan). */
object Hooks { var save: (() -> Unit)? = null }

/** Foreground service + notifikasi progres dengan tombol Jeda/Lanjut dan Batal. */
class DownloadService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val a = i?.action
        if (a != null) {
            val h = TaskStore.onAction
            if (h == null) stopSelf() else h(a)
            return START_NOT_STICKY
        }
        live = true
        startForeground(1, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        return START_NOT_STICKY
    }

    override fun onDestroy() { live = false; super.onDestroy() }

    companion object {
        const val A_PAUSE = "mf.pause"
        const val A_RESUME = "mf.resume"
        const val A_CANCEL = "mf.cancel"
        @Volatile private var live = false
        @Volatile private var nAct = 0
        @Volatile private var nPaused = 0
        @Volatile private var nPct = 0
        @Volatile private var nSpeed = 0L

        private fun pi(c: Context, a: String, code: Int) = PendingIntent.getService(
            c, code, Intent(c, DownloadService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun action(c: Context, icon: Int, label: String, a: String, code: Int) =
            Notification.Action.Builder(Icon.createWithResource(c, icon), label, pi(c, a, code)).build()

        private fun build(c: Context): Notification {
            c.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("dl", "Unduhan", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE
            )
            val b = Notification.Builder(c, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            if (nAct > 0) {
                b.setContentTitle(if (nAct == 1) "Mengunduh 1 video" else "Mengunduh $nAct video")
                    .setContentText(listOfNotNull("$nPct%", nSpeed.takeIf { it > 0 }?.let { "${it.formatBytes()}/s" }, "$nPaused dijeda".takeIf { nPaused > 0 }).joinToString(" • "))
                    .setProgress(100, nPct, false)
                b.addAction(action(c, android.R.drawable.ic_media_pause, "Jeda", A_PAUSE, 1))
            } else {
                b.setContentTitle("Unduhan dijeda").setContentText("$nPaused video menunggu dilanjutkan")
                b.addAction(action(c, android.R.drawable.ic_media_play, "Lanjut", A_RESUME, 2))
            }
            b.addAction(action(c, android.R.drawable.ic_menu_close_clear_cancel, "Batal", A_CANCEL, 3))
            return b.build()
        }

        fun update(c: Context, active: Int, paused: Int, pct: Int, speed: Long) {
            nAct = active; nPaused = paused; nPct = pct; nSpeed = speed
            if (!live) start(c) else c.getSystemService(NotificationManager::class.java).notify(1, build(c))
        }

        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, DownloadService::class.java)) }
    }
}

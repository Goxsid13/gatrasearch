package com.mediaforge.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** Pemutar layar penuh: ketuk = tampil/sembunyi kontrol, ketuk dua kali kiri/kanan = mundur/maju 10 detik. */
@Composable
fun VideoPlayer(uri: Uri, title: String, onClose: () -> Unit) {
    val act = LocalContext.current as Activity
    val prefs = remember { Prefs(act) }
    val key = "pos_" + uri.toString().hashCode()
    var vv by remember { mutableStateOf<VideoView?>(null) }
    var mp by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(true) }
    var pos by remember { mutableIntStateOf(0) }
    var dur by remember { mutableIntStateOf(0) }
    var showUi by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1f) }
    var seeking by remember { mutableStateOf(false) }
    var land by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf(false) }

    fun savePos() {
        vv?.let {
            val d = it.duration
            prefs.setStr(key, if (d > 0 && it.currentPosition >= d - 3000) "0" else it.currentPosition.toString())
        }
    }
    fun close() { savePos(); act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; onClose() }

    BackHandler { close() }
    DisposableEffect(Unit) { onDispose { savePos(); act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }

    LaunchedEffect(vv) {
        while (true) {
            vv?.let { v ->
                if (!seeking) pos = v.currentPosition
                dur = v.duration.coerceAtLeast(0)
                playing = v.isPlaying
            }
            delay(300)
        }
    }
    LaunchedEffect(showUi, playing, seeking) {
        if (showUi && playing && !seeking) { delay(3000); showUi = false }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            detectTapGestures(
                onTap = { showUi = !showUi },
                onDoubleTap = { o ->
                    val v = vv
                    if (v != null && v.duration > 0) {
                        val d = if (o.x > size.width / 2) 10000 else -10000
                        v.seekTo((v.currentPosition + d).coerceIn(0, v.duration)); showUi = true
                    }
                }
            )
        }
    ) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    setVideoURI(uri)
                    setOnPreparedListener { p ->
                        val saved = prefs.str(key).toIntOrNull() ?: 0
                        if (saved > 0) seekTo(saved)
                        mp = p; vv = this
                        start()
                    }
                    setOnErrorListener { _, _, _ -> err = true; true }
                    setOnCompletionListener { playing = false; showUi = true }
                }
            },
            modifier = Modifier.fillMaxSize().align(Alignment.Center)
        )

        if (err) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Video tidak bisa diputar di pemutar bawaan.", color = Color.White)
            TextButton({
                runCatching {
                    act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }) { Text("Buka dengan aplikasi lain") }
        }

        if (showUi || err) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).statusBarsPadding().padding(horizontal = 4.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton({ close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tutup", tint = Color.White) }
                Text(title, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                TextButton({
                    land = !land
                    act.requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }) { Text(if (land) "Tegak" else "Mendatar", color = Color.White) }
            }
            Column(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).navigationBarsPadding().padding(horizontal = 12.dp)
                    .align(Alignment.BottomCenter)
            ) {
                Slider(
                    value = pos.coerceIn(0, dur.coerceAtLeast(1)).toFloat(),
                    onValueChange = { seeking = true; pos = it.toInt() },
                    onValueChangeFinished = { vv?.seekTo(pos); seeking = false },
                    valueRange = 0f..dur.coerceAtLeast(1).toFloat()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({
                        vv?.let { v -> if (v.isPlaying) v.pause() else v.start(); playing = v.isPlaying }
                    }) { Text(if (playing) "❚❚" else "▶", color = Color.White, fontSize = 20.sp) }
                    Text("${(pos / 1000.0).fmtDur()} / ${(dur / 1000.0).fmtDur()}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.weight(1f))
                    TextButton({
                        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; 2f -> 0.5f; else -> 1f }
                        val was = vv?.isPlaying ?: true
                        runCatching { mp?.let { it.playbackParams = it.playbackParams.setSpeed(speed) } }
                        if (!was) vv?.pause()
                    }) { Text("${if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()}×", color = Color.White, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

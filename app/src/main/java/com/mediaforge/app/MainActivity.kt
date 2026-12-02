package com.mediaforge.app

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

/** URL yang dibuka dari aplikasi lain (browser default). */
object Incoming { var url by mutableStateOf<String?>(null) }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(applicationContext)
        handle(intent)
        setContent { ForgeTheme { BrowserScreen() } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handle(intent) }

    private fun handle(i: Intent?) { if (i?.action == Intent.ACTION_VIEW) i.dataString?.takeIf { it.startsWith("http") }?.let { Incoming.url = it } }

    override fun onStart() { super.onStart(); Updater.foreground = true; Updater.onOpen(applicationContext) }

    override fun onStop() { Updater.foreground = false; Hooks.save?.invoke(); super.onStop() }
}

package com.mediaforge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(applicationContext)
        setContent { ForgeTheme { BrowserScreen() } }
    }

    override fun onStop() { Hooks.save?.invoke(); super.onStop() }
}

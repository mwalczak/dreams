package com.mwalczak.dreams

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.data.Look
import com.mwalczak.dreams.ui.DreamsTheme
import com.mwalczak.dreams.ui.Root

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DreamsApp
        enableEdgeToEdge()
        setContent {
            val look by app.settings.look.collectAsStateWithLifecycle()
            val dark = if (look == Look.System) isSystemInDarkTheme() else look == Look.Dark
            // The bars of the system follow the look chosen in the app, not only the phone's.
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }
            DreamsTheme(dark) { Root(app.store, app.settings) }
        }
    }
}

package com.mwalczak.dreams

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mwalczak.dreams.data.Look
import com.mwalczak.dreams.ui.CantOpenScreen
import com.mwalczak.dreams.ui.DreamsTheme
import com.mwalczak.dreams.ui.Root
import com.mwalczak.dreams.ui.SignInScreen
import com.mwalczak.dreams.ui.UpdateProgress
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DreamsApp
        enableEdgeToEdge()
        // Also while the app stays open, so that an update shows up without leaving it.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.updater.watch() } }
        setContent {
            val look by app.settings.look.collectAsStateWithLifecycle()
            val dark = if (look == Look.System) isSystemInDarkTheme() else look == Look.Dark
            // The bars of the system follow the look chosen in the app, not only the phone's.
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }
            DreamsTheme(dark) {
                val opened by app.opened.collectAsStateWithLifecycle()
                when (val it = opened) {
                    Opened.NotYet -> Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
                    Opened.Failed -> CantOpenScreen()
                    is Opened.Ready -> {
                        val state by it.sync.state.collectAsStateWithLifecycle()
                        val trying by app.settings.trying.collectAsStateWithLifecycle()
                        LifecycleEventEffect(Lifecycle.Event.ON_START) { it.sync.lock(); it.sync.now() }
                        // Nothing of the journal is shown before signing in. Afterwards the network isn't needed.
                        if (state.account != null || state.expired || BuildConfig.DEBUG && trying) Root(it.store, it.sync, app.settings, app.updater, app.updateNotice)
                        else SignInScreen(it.sync, app.updater) { app.tryOut(it.store) }
                    }
                }
                UpdateProgress(app.updater)
            }
        }
    }
}

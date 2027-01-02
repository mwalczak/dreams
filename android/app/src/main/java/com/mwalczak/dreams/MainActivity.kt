package com.mwalczak.dreams

import android.content.Intent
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mwalczak.dreams.data.Look
import com.mwalczak.dreams.inbox.InboxNotice
import com.mwalczak.dreams.ui.CantOpenScreen
import com.mwalczak.dreams.ui.ChangesDialog
import com.mwalczak.dreams.ui.DreamsTheme
import com.mwalczak.dreams.ui.Root
import com.mwalczak.dreams.ui.SignInScreen
import com.mwalczak.dreams.ui.UpdateProgress
import com.mwalczak.dreams.update.Wish
import java.io.IOException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var changes by mutableStateOf(false)
    private var inbox by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DreamsApp
        enableEdgeToEdge()
        // Also while the app stays open, so that an update shows up without leaving it.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { app.updater.watch() } }
        lifecycleScope.launch {
            val ready = app.opened.first { it != Opened.NotYet } as? Opened.Ready ?: return@launch
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(ready.store.journal.filterNotNull(), ready.sync.state) { journal, state -> if (state.account != null && state.doneAt != null) app.inboxNotice.seen(journal, state.proposed) }.collect()
            }
        }
        // Not once more when Android brings the screen back.
        if (savedInstanceState == null) fulfil(intent)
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
                        if (state.account != null || state.expired || BuildConfig.DEBUG && trying) Root(it.store, it.sync, app.settings, app.updater, app.news, app.updateNotice, app.inboxNotice, inbox) { inbox = false }
                        else SignInScreen(it.sync, app.updater) { app.tryOut(it.store) }
                    }
                }
                if (changes) ChangesDialog(app.updater) { changes = false }
                UpdateProgress(app.updater)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fulfil(intent)
    }

    /** What was touched in a notification. */
    private fun fulfil(intent: Intent) {
        if (intent.action == InboxNotice.OPEN) inbox = true
        val wish = Wish.entries.find { it.action == intent.action } ?: return
        val app = application as DreamsApp
        app.updateNotice.hide()
        lifecycleScope.launch {
            // The app may have just been started for this, and know nothing yet.
            if (!app.updater.state.value.available) try { app.updater.look() } catch (_: IOException) { }
            if (wish == Wish.Changes) changes = true else app.updater.install(this@MainActivity)
        }
    }
}

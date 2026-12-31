package com.mwalczak.dreams.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.BuildConfig
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater

/** Offers a newer version, when there is one. */
@Composable
fun UpdateBanner(updater: Updater, modifier: Modifier = Modifier) {
    val state by updater.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    if (!state.available) return
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(horizontal = EDGE, vertical = BESIDE), Arrangement.spacedBy(GROUPS), Alignment.CenterVertically) {
            Text(state.message ?: "Jest nowa wersja aplikacji.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Button({ activity?.let(updater::install) }) { Text("Aktualizuj") }
        }
    }
}

/** Covers the app while a new version is on its way: Android closes the app to install it, and nothing being written may be lost. */
@Composable
fun UpdateProgress(updater: Updater) {
    val state by updater.state.collectAsStateWithLifecycle()
    val progress = state.progress ?: return
    AlertDialog(
        {}, { TextButton(updater::cancel) { Text("Anuluj") } },
        title = { Text(if (progress < 1f) "Pobieram nową wersję…" else "Instaluję nową wersję…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                Text("Aplikacja zamknie się na chwilę. Dziennik zostaje na telefonie.")
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
}

/** Asks once whether notifications may be shown, from Android 13 on. */
@Composable
fun AskForNotices(updater: Updater, notice: UpdateNotice) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && updater.state.value.currentBuild > 0 && notice.mayAsk()) {
            notice.asked()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
fun VersionSection(updater: Updater, notice: UpdateNotice) = Section("Wersja aplikacji") {
    val state by updater.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var allowed by remember { mutableStateOf(notice.allowed) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = notice.allowed }
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        Text("Masz wersję ${BuildConfig.VERSION_NAME}.", style = MaterialTheme.typography.bodyLarge)
        when {
            state.currentBuild == 0 -> Quiet("Ta wersja nie aktualizuje się sama.")
            state.available -> {
                Text(state.message ?: "Jest nowsza: 1.${state.latestBuild}.", style = MaterialTheme.typography.bodyLarge)
                Button({ activity?.let(updater::install) }) { Text("Aktualizuj") }
            }
            state.latestBuild > 0 -> Quiet("Jest najnowsza.")
        }
        if (state.currentBuild > 0) {
            if (allowed) Quiet("O nowej wersji powie też ciche powiadomienie.")
            else {
                Quiet("Powiadomienia o nowych wersjach są wyłączone w telefonie.")
                TextLink("Włącz powiadomienia") { activity?.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)) }
            }
        }
    }
}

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.BuildConfig
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.NewsEntry
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater

/** Offers a newer version, until the user puts it off. */
@Composable
fun UpdateBanner(updater: Updater, modifier: Modifier = Modifier) {
    val state by updater.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var reading by rememberSaveable { mutableStateOf(false) }
    if (!state.offered) return
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(horizontal = EDGE, vertical = BESIDE)) {
            Text(state.message ?: "Jest nowa wersja aplikacji: 1.${state.latestBuild}.", Modifier.padding(top = NEAR), style = MaterialTheme.typography.bodyMedium)
            Wrapped {
                Button({ activity?.let(updater::install) }) { Text("Aktualizuj teraz") }
                TextButton({ reading = true }) { Text("Zobacz zmiany") }
                TextButton(updater::later) { Text("Później") }
            }
        }
    }
    if (reading) ChangesDialog(updater) { reading = false }
}

/** What the newer version changes, before it is installed. */
@Composable
fun ChangesDialog(updater: Updater, onClose: () -> Unit) {
    val state by updater.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    if (!state.available) return
    AlertDialog(
        onClose, { TextButton({ onClose(); activity?.let(updater::install) }) { Text("Aktualizuj teraz") } },
        dismissButton = { TextButton({ onClose(); updater.later() }) { Text("Później") } },
        title = { Text("Co zmieni wersja 1.${state.latestBuild}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(GROUPS)) {
                if (state.news.isEmpty()) Text("Nie udało się wczytać listy zmian. Po aktualizacji znajdziesz ją w sekcji „O aplikacji”.")
                state.news.forEach { NewsText(it) }
                Quiet("Dziennik i ustawienia zostają na telefonie.")
            }
        },
    )
}

/** After an update, says that it went well and what it changed, once. */
@Composable
fun UpdatedDialog(news: News) {
    var open by remember { mutableStateOf(news.updated) }
    if (!open) return
    val close = { news.markSeen(); open = false }
    AlertDialog(
        close, { TextButton(close) { Text("Dobrze") } },
        title = { Text("Aplikacja zaktualizowana") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(GROUPS)) {
                Text("Masz teraz wersję ${BuildConfig.VERSION_NAME}. Twój dziennik i ustawienia są na miejscu.")
                news.unseen().forEach { NewsText(it) }
            }
        },
    )
}

@Composable
private fun NewsText(entry: NewsEntry) = Column(verticalArrangement = Arrangement.spacedBy(NEAR)) {
    Text(entry.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Text(entry.day.long(), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    entry.items.forEach { Row(horizontalArrangement = Arrangement.spacedBy(BESIDE)) { Text("•"); Text(it, style = MaterialTheme.typography.bodyMedium) } }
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
fun AboutSection(updater: Updater, news: News, notice: UpdateNotice) = Section("O aplikacji") {
    val state by updater.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var allowed by remember { mutableStateOf(notice.allowed) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = notice.allowed }
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        Text("Wersja ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyLarge)
        Quiet("Numer buildu: ${BuildConfig.VERSION_CODE}")
        Quiet("Ostatnia aktualizacja: ${news.updatedOn.long()}")
        when {
            state.currentBuild == 0 -> Quiet("Ta wersja nie aktualizuje się sama.")
            state.available -> {
                Text(state.message ?: "Jest nowsza wersja: 1.${state.latestBuild}.", style = MaterialTheme.typography.bodyLarge)
                Wrapped {
                    Button({ activity?.let(updater::install) }) { Text("Aktualizuj teraz") }
                    TextButton({ reading = true }) { Text("Zobacz zmiany") }
                }
            }
            else -> {
                (state.message ?: "Masz najnowszą wersję.".takeIf { state.latestBuild > 0 })?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                OutlinedButton(updater::checkNow, enabled = !state.checking) { Text(if (state.checking) "Sprawdzam…" else "Sprawdź aktualizacje") }
            }
        }
        if (state.currentBuild > 0) {
            if (allowed) Quiet("O nowej wersji powie też ciche powiadomienie.")
            else {
                Quiet("Powiadomienia o nowych wersjach są wyłączone w telefonie.")
                TextLink("Włącz powiadomienia") { activity?.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)) }
            }
        }
        TextLink("Historia zmian") { history = true }
    }
    if (reading) ChangesDialog(updater) { reading = false }
    if (history) Sheet("Historia zmian", { history = false }) { news.entries.forEach { NewsText(it) } }
}

package com.mwalczak.dreams.ui

import androidx.annotation.Keep
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.BuildConfig
import com.mwalczak.dreams.data.Look
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.inbox.InboxNotice
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater

/** The modules of this tab. Each has its place already; one that is built gets a route of its own instead of [ModuleScreen]. */
@Keep
enum class Module(val title: String, val about: String, val icon: ImageVector) {
    Portrait("Portret duszy", "Wartości i symbole, które Cię opisują", Icons.Outlined.WaterDrop),
    Numerology("Numerologia", "System symboliczny jako punkt wyjścia do refleksji", Icons.Outlined.Numbers),
    Name("Znaczenie imienia", "Pochodzenie imienia i Twoje skojarzenia z nim", Icons.Outlined.Badge),
    Code("Kod duszy", "Osobiste zestawienie ważnych dla Ciebie znaków", Icons.Outlined.Fingerprint),
    Insights("Wewnętrzne odkrycia", "Myśli, do których chcesz wracać", Icons.Outlined.Lightbulb),
    Intentions("Intencje i rytuały", "To, co chcesz pielęgnować", Icons.Outlined.Spa),
    Synchronicities("Synchroniczności", "Sny i przeczucia, które spotkały się z wydarzeniami", Icons.Outlined.AllInclusive),
    Library("Biblioteka wiedzy", "Książki i notatki z lektur", Icons.Outlined.LocalLibrary),
}

@Composable
fun MeScreen(onModule: (Module) -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = EDGE)) {
        Column(Modifier.padding(horizontal = EDGE).padding(top = EDGE, bottom = GROUPS), Arrangement.spacedBy(BESIDE)) {
            ScreenTitle("Ja")
            Quiet("Miejsce na Twój portret. Jego części będą powstawać po kolei.")
        }
        Module.entries.forEach {
            Leading(it.title, it.about, { onModule(it) }, icon = it.icon)
            Divider(Modifier.padding(horizontal = EDGE))
        }
        Leading("Ustawienia", "Wygląd, synchronizacja i aktualizacje", onSettings, Modifier.padding(top = GROUPS), Icons.Outlined.Settings)
    }
}

@Composable
fun ModuleScreen(module: Module, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        BackBar("", onBack)
        Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(GROUPS)) {
            Icon(module.icon, null, Modifier.size(40.dp), MaterialTheme.colorScheme.secondary)
            Text(module.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Text(module.about + ".", style = MaterialTheme.typography.bodyLarge)
            Quiet("Ta część jest w przygotowaniu.")
        }
    }
}

@Composable
fun SettingsScreen(settings: Settings, sync: Sync, updater: Updater, news: News, updateNotice: UpdateNotice, inboxNotice: InboxNotice, onChats: () -> Unit, onBack: () -> Unit) {
    val look by settings.look.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        BackBar("Ustawienia", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = EDGE).padding(bottom = APART), Arrangement.spacedBy(EDGE)) {
            Section("Wygląd") { Wrapped { Look.entries.forEach { Choice(it.label, look == it) { settings.choose(it) } } } }
            Section("Prywatność") {
                Text("Dziennik na tym telefonie jest zaszyfrowany kluczem, który nie opuszcza telefonu.", style = MaterialTheme.typography.bodyLarge)
                if (BuildConfig.DEBUG) Quiet("To wersja testowa z wymyślonymi snami. Nie zapisuj w niej prawdziwych.", Modifier.padding(top = BESIDE))
            }
            SyncSection(sync) { settings.tryOut(false); sync.lock() }
            Section("ChatGPT i Claude") {
                Quiet("Możesz dać czatowi dostęp do dziennika. Sama aplikacja nie korzysta z AI.")
                TextLink("Jak połączyć czat", onChats)
            }
            Section("Powiadomienia") { NoticeSwitch(inboxNotice) }
            AboutSection(updater, news, updateNotice)
        }
    }
}

package com.mwalczak.dreams.ui

import androidx.annotation.Keep
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.data.Look
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.agentPrompt

/** The modules of this tab. Each has its place already; one that is built gets a route of its own instead of [ModuleScreen]. */
@Keep
enum class Module(val title: String, val about: String, val icon: ImageVector) {
    Portrait("Portret duszy", "Wartości i symbole, które Cię opisują", Icons.Outlined.WaterDrop),
    Numerology("Numerologia", "System symboliczny jako punkt wyjścia do refleksji", Icons.Outlined.Numbers),
    Name("Znaczenie imienia", "Pochodzenie imienia i Twoje skojarzenia z nim", Icons.Outlined.Badge),
    Code("Kod duszy", "Osobiste zestawienie ważnych dla Ciebie znaków", Icons.Outlined.Fingerprint),
    Insights("Wewnętrzne odkrycia", "Myśli, do których chcesz wracać", Icons.Outlined.Lightbulb),
    Intentions("Intencje i rytuały", "To, co chcesz pielęgnować", Icons.Outlined.Spa),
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
        Leading("Ustawienia", "Wygląd, prywatność i synchronizacja", onSettings, Modifier.padding(top = GROUPS), Icons.Outlined.Settings)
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
fun SettingsScreen(settings: Settings, onAgent: () -> Unit, onBack: () -> Unit) {
    val look by settings.look.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        BackBar("Ustawienia", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = EDGE).padding(bottom = APART), Arrangement.spacedBy(EDGE)) {
            Section("Wygląd") { Wrapped { Look.entries.forEach { Choice(it.label, look == it) { settings.choose(it) } } } }
            Section("Prywatność") {
                Text("To prototyp z wymyślonymi snami. Nie zapisuj w nim jeszcze prawdziwych: baza na telefonie nie jest zaszyfrowana.", style = MaterialTheme.typography.bodyLarge)
                Quiet("Aplikacja nie ma dostępu do internetu, więc nic nie opuszcza telefonu.", Modifier.padding(top = BESIDE))
            }
            Section("Synchronizacja") { Quiet("Wyłączona. Pojawi się po ustaleniu prywatnego serwera i zabezpieczeń.") }
            Section("Agent AI") {
                Quiet("Prompt dla Twojego własnego agenta. Sama aplikacja nie korzysta z AI.")
                TextLink("Zobacz prompt i klucz", onAgent)
            }
        }
    }
}

/** The prompt for the user's own agent. There are no keys before signing in, so copying and resetting wait for that. */
@Composable
fun AgentScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        BackBar("Agent AI", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = EDGE).padding(bottom = APART), Arrangement.spacedBy(GROUPS)) {
            Text("Klucz pojawi się tu po uruchomieniu serwera i zalogowaniu. Tak będzie wyglądać gotowy prompt:", style = MaterialTheme.typography.bodyLarge)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(agentPrompt("<TWÓJ_KLUCZ>"), Modifier.padding(GROUPS), style = MaterialTheme.typography.bodyMedium)
            }
            Button({}, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = false) { Text("Kopiuj prompt z kluczem") }
            TextButton({}, Modifier.fillMaxWidth(), enabled = false) { Text("Resetuj klucz") }
            Quiet("Agent, któremu dasz klucz, przeczyta Twoje sny i prześle je do dostawcy swojego modelu AI. Klucz będzie można w każdej chwili zresetować, wtedy stary przestaje działać.")
        }
    }
}

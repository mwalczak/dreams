package com.mwalczak.dreams.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.mwalczak.dreams.BuildConfig
import com.mwalczak.dreams.data.Chat
import com.mwalczak.dreams.data.Problem
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.data.wordsFor
import com.mwalczak.dreams.update.Updater
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Asks Google for an ID token meant for the journal's server, whose client ID it uses. Google gives it only to an app
 * registered with this package name and signing key. Null when the user backed out.
 */
private suspend fun googleIdToken(context: Context, clientId: String): String? {
    val request = GetCredentialRequest.Builder().addCredentialOption(GetSignInWithGoogleOption.Builder(clientId).build()).build()
    val credential = try {
        CredentialManager.create(context).getCredential(context, request).credential
    } catch (e: GetCredentialCancellationException) {
        // Google also says "cancelled" when it doesn't know the app; then the message has its error number, like [28444].
        if (e.message?.contains('[') == true) throw Problem("Google nie potwierdził logowania: ${e.message}")
        return null
    } catch (_: NoCredentialException) {
        throw Problem("Na tym telefonie nie ma konta Google. Dodaj je w ustawieniach telefonu i spróbuj ponownie.")
    } catch (e: GetCredentialException) {
        throw Problem("Google nie potwierdził logowania: ${e.message ?: e.type}")
    }
    if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) throw Problem("Google nie potwierdził logowania.")
    return GoogleIdTokenCredential.createFrom(credential.data).idToken
}

/** Runs one thing at a time and keeps what went wrong with it. */
internal class Attempt(private val launch: (suspend () -> Unit) -> Unit) {
    var busy by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    operator fun invoke(what: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        launch {
            try {
                what()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = wordsFor(e)
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberAttempt(): Attempt {
    val scope = rememberCoroutineScope()
    return remember { Attempt { scope.launch { it() } } }
}

@Composable
internal fun Wrong(text: String?) { if (text != null) Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

/** The way into the journal. */
@Composable
fun SignInScreen(sync: Sync, updater: Updater, onTryOut: () -> Unit) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    val state by sync.state.collectAsStateWithLifecycle()
    val attempt = rememberAttempt()
    val activity = LocalActivity.current
    Column(Modifier.verticalScroll(rememberScrollState()).safeDrawingPadding().padding(horizontal = EDGE, vertical = APART), Arrangement.spacedBy(GROUPS, Alignment.CenterVertically)) {
        ScreenTitle("Atlas Wnętrza")
        Text("Twój prywatny dziennik snów, emocji i refleksji.", style = MaterialTheme.typography.bodyLarge)
        Quiet("Zapisy są zaszyfrowane na telefonie, a ich kopia trafia na prywatny serwer, dostępna tylko dla Twojego konta. Po zalogowaniu dziennik działa też bez internetu.")
        Button(
            { attempt { googleIdToken(activity ?: return@attempt, sync.googleClientId())?.let { sync.signIn(it) } } },
            Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !attempt.busy,
        ) { Text(if (attempt.busy) "Loguję…" else "Zaloguj się przez Google") }
        Wrong(attempt.problem ?: state.problem)
        // An older version may be why signing in fails.
        UpdateBanner(updater, Modifier.clip(MaterialTheme.shapes.large))
        if (BuildConfig.DEBUG) TextLink("Zobacz na wymyślonych snach", onTryOut)
    }
}

@Composable
fun SyncSection(sync: Sync, onSignIn: () -> Unit) = Section("Konto i synchronizacja") {
    val state by sync.state.collectAsStateWithLifecycle()
    val attempt = rememberAttempt()
    val activity = LocalActivity.current
    val account = state.account
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        if (account == null) {
            if (!state.expired) Quiet("Dziennik jest otwarty na próbę, bez logowania.")
            TextLink("Zaloguj się", onSignIn)
        } else {
            Text(account.email, style = MaterialTheme.typography.bodyLarge)
            Quiet(
                when {
                    state.running -> "Synchronizuję…"
                    state.waiting > 0 -> "Czeka na wysłanie: ${state.waiting}"
                    state.doneAt != null -> "Wszystko zapisane na serwerze, " + state.doneAt!!.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("H:mm"))
                    else -> "Jeszcze nie sprawdzono"
                },
            )
            Wrapped {
                TextButton({ sync.now() }, enabled = !state.running) { Text("Synchronizuj teraz") }
                TextButton({
                    attempt {
                        sync.signOut()
                        // So the next sign-in asks which account to use.
                        activity?.let { runCatching { CredentialManager.create(it).clearCredentialState(ClearCredentialStateRequest()) } }
                    }
                }, enabled = !attempt.busy) { Text("Wyloguj się") }
            }
            Quiet("Po wylogowaniu dziennik zostaje na telefonie, zaszyfrowany, i otworzy się dopiero po zalogowaniu.")
        }
        Wrong(attempt.problem ?: state.problem)
    }
}

/** How to connect a chat over MCP, and those that are connected. */
@Composable
fun ChatsScreen(sync: Sync, onBack: () -> Unit) {
    val state by sync.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val attempt = rememberAttempt()
    var chats by remember { mutableStateOf<List<Chat>?>(null) }
    var leaving by remember { mutableStateOf<Chat?>(null) }
    val signedIn = state.account != null
    fun look() = attempt { chats = sync.chats() }
    LaunchedEffect(signedIn) {
        chats = null
        if (signedIn) look()
    }
    Column(Modifier.fillMaxSize()) {
        BackBar("ChatGPT i Claude", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = EDGE).padding(bottom = APART), Arrangement.spacedBy(GROUPS)) {
            Text("Czat, któremu dasz dostęp, przeczyta Twoje sny i prześle je do dostawcy swojego modelu AI. Sama aplikacja nie korzysta z AI.", style = MaterialTheme.typography.bodyLarge)
            Quiet("Niczego nie zmieni. Może tylko dodać propozycje, a Ty je zaakceptujesz albo odrzucisz.")
            if (signedIn) Section("Połączone czaty") {
                val connected = chats
                when {
                    connected == null && attempt.busy -> Quiet("Sprawdzam…")
                    connected == null -> TextLink("Spróbuj ponownie", ::look)
                    connected.isEmpty() -> Quiet("Żaden czat nie jest połączony.")
                    else -> connected.forEach { chat ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(chat.name, style = MaterialTheme.typography.bodyLarge)
                                Quiet("Połączony " + OffsetDateTime.parse(chat.connectedAt).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate().long())
                            }
                            TextButton({ leaving = chat }, enabled = !attempt.busy) { Text("Rozłącz") }
                        }
                    }
                }
                Wrong(attempt.problem)
            }
            Section("Adres serwera MCP") {
                Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) {
                    SelectionContainer { Text(CHAT_ADDRESS, style = MaterialTheme.typography.titleMedium) }
                    Button({ copyAddress(context) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Kopiuj adres") }
                    Quiet("Czat łączy się raz, w przeglądarce, najwygodniej na komputerze. Przyciski mogą nazywać się trochę inaczej niż poniżej.")
                }
            }
            Steps(
                "Jak połączyć ChatGPT",
                "Otwórz chatgpt.com/plugins.",
                "Naciśnij „+”, a potem „Add custom MCP server”.",
                "Wpisz nazwę, na przykład Atlas Wnętrza, a w polu „Server URL” wklej adres.",
                "Jako sposób logowania wybierz OAuth. Jeśli pojawi się pytanie o rejestrację klienta, wybierz CIMD.",
                "Potwierdź ostrzeżenie i naciśnij „Create as a plugin”, a potem zainstaluj wtyczkę.",
                "Na stronie Atlasu naciśnij „Zezwól” i zaloguj się tym samym kontem Google co tutaj.",
                "W rozmowie wpisz @ i wybierz tę wtyczkę.",
            )
            Steps(
                "Jak połączyć Claude",
                "Otwórz claude.ai/customize/connectors.",
                "Naciśnij „+ Add”, a potem „Add custom connector”.",
                "Wklej adres i zostaw logowanie OAuth. Na koniec naciśnij „Add”.",
                "Na stronie Atlasu naciśnij „Zezwól” i zaloguj się tym samym kontem Google co tutaj.",
                "W rozmowie naciśnij „+”, wybierz „Connectors” i włącz Atlas.",
            )
            Steps(
                "Gdy czat nie widzi nowości",
                "W ChatGPT otwórz chatgpt.com/plugins, wybierz Atlas i naciśnij „Refresh”.",
                "W Claude otwórz claude.ai w przeglądarce. Jeśli to nie pomoże, odłącz Atlas i połącz go jeszcze raz.",
                "Zacznij nową rozmowę.",
            )
            Quiet("Czat pamięta listę możliwości z dnia połączenia. Po aktualizacji może nie wiedzieć na przykład, że umie zaproponować tytuł snu, który już jest w dzienniku.")
            Section("Na początek") {
                Text("Zapytaj czat: „Ile snów mam w dzienniku Atlas Wnętrza i z jakiego okresu? Na razie niczego nie dodawaj”.", style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    leaving?.let { chat ->
        AlertDialog(
            { leaving = null },
            { TextButton({ leaving = null; attempt { chats = sync.disconnect(chat) } }) { Text("Rozłącz") } },
            dismissButton = { TextButton({ leaving = null }) { Text("Zostaw") } },
            title = { Text("Rozłączyć ${chat.name}?") }, text = { Text("Od razu straci dostęp do dziennika. To, co już przeczytał, zostaje w jego rozmowach.") },
        )
    }
}

@Composable
private fun Steps(title: String, vararg steps: String) = Section(title) {
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        steps.forEachIndexed { i, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(BESIDE)) {
                Text("${i + 1}.", Modifier.widthIn(min = 20.dp), MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyLarge)
                Text(step, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Where a chat finds the journal's tools; what it is told there is in `backend/skills/dreams/MCP.md`. */
private const val CHAT_ADDRESS = "${BuildConfig.API_URL}/mcp"

private fun copyAddress(context: Context) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Adres dla czatu", CHAT_ADDRESS))

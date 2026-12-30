package com.mwalczak.dreams.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.DreamDraft
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Recall
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Survives Android closing the app in the background. */
private val DraftSaver = Saver<DreamDraft, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })

/** Write first, sort later: the text and one button are enough, and everything else is folded. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DreamForm(route: DreamFormRoute, journal: Journal, store: JournalStore, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    val old = remember { route.id?.let(journal::dream) }
    val start = rememberSaveable(saver = DraftSaver) { old?.let { DreamDraft.of(journal, it) } ?: DreamDraft(kind = route.kind, day = route.day ?: today.toString()) }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(start) }
    // What a finished dream left, when the next one is written right after it.
    var blank by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(start) }
    var more by rememberSaveable { mutableStateOf(old != null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    /** Written once, the original stays. */
    val locked = old?.original?.isNotEmpty() == true
    val remembered = draft.kind == EntryKind.Dream

    fun leave() { if (draft != blank) leaving = true else onClose() }
    fun save(then: (String) -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try { then(store.save(draft)) } finally { saving = false }
        }
    }
    BackHandler(onBack = ::leave)
    LaunchedEffect(saved) { if (old == null && remembered) focus.requestFocus() }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            { Text(if (old != null) "Zmień wpis" else if (saved > 0) "Następny sen" else "Nowy wpis", style = MaterialTheme.typography.titleLarge) },
            navigationIcon = { IconButton(::leave) { Icon(Icons.Outlined.Close, "Zamknij") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = EDGE).padding(bottom = EDGE), Arrangement.spacedBy(GROUPS)) {
            if (locked) {
                Text(old.original, style = DreamText)
                Quiet("Oryginalny zapis pozostaje bez zmian. Poprawioną wersję dodasz osobno, na ekranie snu.")
            } else if (remembered) {
                OutlinedTextField(
                    draft.original, { draft = draft.copy(original = it) }, Modifier.fillMaxWidth().heightIn(min = 220.dp).focusRequester(focus), textStyle = DreamText,
                    label = { Text("Co Ci się śniło?") }, placeholder = { Text("Tak, jak pamiętasz. Kolejność i styl nie mają znaczenia.", style = DreamText) },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
            } else {
                Text("To też jest wpis. Zapisujemy tylko, że tej nocy sen się nie zachował.", style = DreamText)
            }
            Column {
                Quiet("Jak to pamiętasz? (opcjonalnie)")
                Wrapped {
                    Recall.entries.forEach { one ->
                        Choice(one.label, remembered && draft.recall == one) { draft = draft.copy(kind = EntryKind.Dream, recall = one.takeIf { !remembered || draft.recall != one }) }
                    }
                    if (!locked) Choice("Nie pamiętam", !remembered) { draft = draft.copy(kind = if (remembered) EntryKind.NotRemembered else EntryKind.Dream) }
                }
            }
            Column {
                val day = LocalDate.parse(draft.day)
                TextButton({ picking = true }, Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Outlined.CalendarMonth, null, Modifier.padding(end = BESIDE))
                    Text("Data snu: ${day.near(today)}")
                }
                Row(
                    Modifier.toggleable(!draft.dayCertain, role = Role.Checkbox) { draft = draft.copy(dayCertain = !it) }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    Arrangement.spacedBy(BESIDE), Alignment.CenterVertically,
                ) {
                    Checkbox(!draft.dayCertain, null)
                    Text("Data jest niepewna", style = MaterialTheme.typography.bodyLarge)
                }
            }
            TextButton({ more = !more }) {
                Icon(if (more) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.padding(end = BESIDE))
                Text(if (more) "Zwiń szczegóły" else "Dodaj szczegóły (można później)")
            }
            if (more) {
                @Composable
                fun part(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
                    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    content()
                }
                if (remembered) {
                    OutlinedTextField(draft.title, { draft = draft.copy(title = it) }, Modifier.fillMaxWidth(), label = { Text("Tytuł") }, singleLine = true, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences))
                    part("Emocje podczas snu") { FeelingPicker(draft.during) { draft = draft.copy(during = it) } }
                }
                part("Emocje po przebudzeniu") { FeelingPicker(draft.after) { draft = draft.copy(after = it) } }
                if (remembered) part("Symbole, postacie i miejsca") { ElementPicker(journal, draft.elements) { draft = draft.copy(elements = it) } }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = EDGE, vertical = BESIDE), horizontalAlignment = Alignment.CenterHorizontally) {
            Button({ save(onSaved) }, Modifier.fillMaxWidth().heightIn(min = 60.dp), enabled = draft.ready && !saving, shape = Pebble) { Text("Zapisz", style = MaterialTheme.typography.titleMedium) }
            if (old == null && remembered) TextButton(
                { save { blank = DreamDraft(day = draft.day, dayCertain = draft.dayCertain); draft = blank; more = false; saved++ } }, enabled = draft.ready && !saving,
            ) { Text("Zapisz i dodaj następny sen") }
        }
    }
    if (picking) DayDialog(LocalDate.parse(draft.day), today, { picking = false }) { draft = draft.copy(day = it.toString()) }
    if (leaving) AlertDialog(
        { leaving = false }, { TextButton(onClose) { Text("Odrzuć") } }, dismissButton = { TextButton({ leaving = false }) { Text("Pisz dalej") } },
        title = { Text("Odrzucić niezapisane zmiany?") }, text = { Text("To, co zostało wpisane, nie zostanie zachowane.") },
    )
}

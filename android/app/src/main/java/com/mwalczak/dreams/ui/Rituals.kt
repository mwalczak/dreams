package com.mwalczak.dreams.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Ritual
import com.mwalczak.dreams.data.RitualDraft
import com.mwalczak.dreams.data.RitualStatus
import com.mwalczak.dreams.data.Synchronicity
import com.mwalczak.dreams.data.SynchronicityDraft
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private val SENTENCES = KeyboardOptions(KeyboardCapitalization.Sentences)

@Composable
fun RitualRow(ritual: Ritual, today: LocalDate, onClick: () -> Unit) =
    Leading(ritual.name, listOfNotNull(ritual.status.label, ritual.day?.near(today)).joinToString(" · "), onClick)

@Composable
fun SynchronicityRow(one: Synchronicity, today: LocalDate, onClick: () -> Unit) =
    Leading(one.name, listOfNotNull("Synchroniczność", one.day?.near(today), one.between).joinToString(" · "), onClick)

@Composable
internal fun ListScreen(title: String, add: String, onBack: () -> Unit, onAdd: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    BackBar(title, onBack)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp), content = content)
        ExtendedFloatingActionButton(
            onAdd, Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(GROUPS), shape = Pebble,
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Icon(Icons.Outlined.Add, null)
            Text(add, Modifier.padding(start = BESIDE))
        }
    }
}

@Composable
fun RitualsScreen(journal: Journal, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    ListScreen("Intencje i rytuały", "Nowy rytuał", onBack, onAdd) {
        if (journal.rituals.isEmpty()) item { Quiet("Tu będą Twoje rytuały: pomysły, plany i te już wykonane, z intencją i tym, co przyniosły.", Modifier.padding(EDGE)) }
        // What is ahead comes first.
        listOf(RitualStatus.Planned to "Zaplanowane", RitualStatus.Suggested to "Zaproponowane", RitualStatus.Done to "Wykonane").forEach { (status, title) ->
            val some = journal.rituals.filter { it.status == status }.sortedWith(compareByDescending(nullsLast<LocalDate>()) { it.day })
            if (some.isEmpty()) return@forEach
            item(title) { Text(title, Modifier.padding(horizontal = EDGE).padding(top = GROUPS).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
            items(some, { it.id }) { Leading(it.name, listOfNotNull(it.day?.near(today), it.intention.ifEmpty { null }).joinToString(" · ").ifEmpty { null }, { onOpen(it.id) }) }
        }
    }
}

@Composable
fun SynchronicitiesScreen(journal: Journal, onBack: () -> Unit, onAdd: () -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    ListScreen("Synchroniczności", "Nowy zapis", onBack, onAdd) {
        if (journal.synchronicities.isEmpty()) item { Quiet("Tu zapiszesz doświadczenia, w których sen albo przeczucie spotkało się z późniejszym wydarzeniem. Aplikacja liczy tylko dni, a znaczenie należy do Ciebie.", Modifier.padding(EDGE)) }
        items(journal.synchronicities.sortedByDescending { it.day ?: it.stamp.createdAt.day() }, { it.id }) { Leading(it.name, listOfNotNull(it.day?.near(today), it.between).joinToString(" · ").ifEmpty { null }, { onOpen(it.id) }) }
    }
}

/** A screen of a ritual, a synchronicity or an insight, with a question before deleting. */
@Composable
internal fun AboutScreen(title: String, question: String, onBack: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, gone: String = "Razem z nim znikną jego notatki i zdjęcia. Sny i symbole zostaną.", content: @Composable ColumnScope.() -> Unit) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BackBar(title, onBack) {
            IconButton(onEdit) { Icon(Icons.Outlined.Edit, "Zmień") }
            IconButton({ deleting = true }) { Icon(Icons.Outlined.DeleteOutline, "Usuń") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = APART), Arrangement.spacedBy(APART), content = content)
    }
    if (deleting) AlertDialog(
        { deleting = false }, { TextButton({ deleting = false; onBack(); onDelete() }) { Text("Usuń", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("Zostaw") } }, title = { Text(question) }, text = { Text(gone) },
    )
}

/** Dated notes of one kind, and adding another. */
@Composable
internal fun NotesAbout(title: String, empty: String, id: String, kind: NoteKind, journal: Journal, store: JournalStore) {
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf(false) }
    Section(title, Modifier.padding(horizontal = EDGE), { writing = true }, "Dodaj: ${title.lowercase()}") {
        val notes = journal.notesAbout(id, kind)
        if (notes.isEmpty()) Quiet(empty)
        Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { notes.forEach { NoteText(it) } }
    }
    if (writing) WritingSheet(title, empty, { writing = false }) { scope.launch { store.addNote(kind, it, aboutId = id) } }
}

@Composable
internal fun Facts(title: String, facts: List<String>) = Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(BESIDE)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
    facts.forEach { Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Symbols(elements: List<Element>, onElement: (String) -> Unit) = Section("Symbole, postacie i miejsca", Modifier.padding(horizontal = EDGE)) {
    if (elements.isEmpty()) Quiet("Nic jeszcze nie oznaczono.") else Wrapped { elements.forEach { Tag(it.name) { onElement(it.id) } } }
}

@Composable
internal fun Connected(title: String, empty: String?, content: (@Composable () -> Unit)?) {
    if (content == null && empty == null) return
    Column {
        Text(title, Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (content != null) content() else Quiet(empty!!, Modifier.padding(horizontal = EDGE, vertical = BESIDE))
    }
}

@Composable
fun RitualScreen(
    id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onEdit: () -> Unit, onDream: (String) -> Unit, onElement: (String) -> Unit, onSynchronicity: (String) -> Unit,
) {
    val ritual = journal.ritual(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    AboutScreen("Rytuał", "Usunąć ten rytuał?", onBack, onEdit, { scope.launch { store.deleteAbout(id) } }) {
        Facts(ritual.name, listOfNotNull(ritual.status.label, ritual.prepared?.let { "Przygotowanie: ${it.long()}" }, ritual.performed?.let { (if (ritual.status == RitualStatus.Done) "Wykonanie: " else "Planowane wykonanie: ") + it.long() }))
        if (ritual.status != RitualStatus.Done) TextButton(
            { scope.launch { store.save(RitualDraft.of(journal, ritual).copy(status = RitualStatus.Done, performed = today.toString())) } }, Modifier.padding(horizontal = 12.dp),
        ) { Text("Oznacz jako wykonany dziś") }
        if (ritual.intention.isNotEmpty()) Section("Intencja", Modifier.padding(horizontal = EDGE)) { Text(ritual.intention, style = DreamText) }
        if (ritual.about.isNotEmpty()) Section("Opis", Modifier.padding(horizontal = EDGE)) { Text(ritual.about, style = MaterialTheme.typography.bodyLarge) }
        Photos(id, journal, store)
        val feelings = journal.feelingsAbout(id)
        Section("Emocje", Modifier.padding(horizontal = EDGE)) { if (feelings.isEmpty()) Quiet("Nieokreślone") else Wrapped { feelings.forEach { Tag(it.worded) } } }
        NotesAbout("Osobiste refleksje", "Co ten rytuał dla Ciebie znaczy?", id, NoteKind.Reflection, journal, store)
        NotesAbout("Późniejsze obserwacje", "Co widać po czasie?", id, NoteKind.Observation, journal, store)
        Symbols(journal.elementsTied(id), onElement)
        val dreams = journal.dreamsTied(id)
        Connected("Powiązane sny", "Sny dodasz, zmieniając rytuał.", if (dreams.isEmpty()) null else ({ dreams.forEach { DreamRow(it, journal, today, { onDream(it.id) }) } }))
        val others = journal.synchronicitiesWith(id)
        Connected("Synchroniczności", null, if (others.isEmpty()) null else ({ others.forEach { SynchronicityRow(it, today) { onSynchronicity(it.id) } } }))
    }
}

@Composable
fun SynchronicityScreen(
    id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onEdit: () -> Unit, onDream: (String) -> Unit, onElement: (String) -> Unit, onRitual: (String) -> Unit,
) {
    val one = journal.synchronicity(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    AboutScreen("Synchroniczność", "Usunąć ten zapis?", onBack, onEdit, { scope.launch { store.deleteAbout(id) } }) {
        Facts(one.title ?: "Bez tytułu", listOfNotNull(one.foreseen?.let { "Sen lub przeczucie: ${it.long()}" }, one.happened?.let { "Późniejsze wydarzenie: ${it.long()}" }, one.between?.replaceFirstChar { it.titlecase(POLISH) }))
        Section("Doświadczenie", Modifier.padding(horizontal = EDGE)) { Text(one.text, style = DreamText) }
        NotesAbout("Osobiste znaczenie", "Co to znaczy dla Ciebie?", id, NoteKind.Meaning, journal, store)
        NotesAbout("Możliwe interpretacje", "Jak można to rozumieć? To hipotezy.", id, NoteKind.Interpretation, journal, store)
        NotesAbout("Alternatywne wyjaśnienia", "Jak jeszcze można to wyjaśnić? Może zbieg okoliczności?", id, NoteKind.Alternative, journal, store)
        if (journal.notesAbout(id, NoteKind.Reflection).isNotEmpty()) NotesAbout("Refleksje", "Pisz swobodnie", id, NoteKind.Reflection, journal, store)
        Symbols(journal.elementsTied(id), onElement)
        val dreams = journal.dreamsTied(id)
        Connected("Powiązane sny", "Sny dodasz, zmieniając zapis.", if (dreams.isEmpty()) null else ({ dreams.forEach { DreamRow(it, journal, today, { onDream(it.id) }) } }))
        val rituals = journal.ritualsTied(id)
        Connected("Powiązane rytuały", null, if (rituals.isEmpty()) null else ({ rituals.forEach { RitualRow(it, today) { onRitual(it.id) } } }))
    }
}

/** A form that asks before it drops what was written. [save] gives the id. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutForm(title: String, changed: Boolean, ready: Boolean, onClose: () -> Unit, save: suspend () -> String, onSaved: (String) -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    var leaving by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun leave() { if (changed) leaving = true else onClose() }
    BackHandler(onBack = ::leave)
    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            { Text(title, style = MaterialTheme.typography.titleLarge) }, navigationIcon = { IconButton(::leave) { Icon(Icons.Outlined.Close, "Zamknij") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = EDGE).padding(bottom = EDGE), Arrangement.spacedBy(GROUPS), content = content)
        Button(
            {
                saving = true
                scope.launch { try { onSaved(save()) } finally { saving = false } }
            },
            Modifier.navigationBarsPadding().padding(horizontal = EDGE, vertical = BESIDE).fillMaxWidth().heightIn(min = 60.dp), enabled = ready && !saving, shape = Pebble,
        ) { OnButton("Zapisz", MaterialTheme.typography.titleMedium) }
    }
    if (leaving) AlertDialog(
        { leaving = false }, { TextButton(onClose) { Text("Odrzuć") } }, dismissButton = { TextButton({ leaving = false }) { Text("Pisz dalej") } },
        title = { Text("Odrzucić niezapisane zmiany?") }, text = { Text("To, co zostało wpisane, nie zostanie zachowane.") },
    )
}

@Composable
internal fun Part(title: String, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    content()
}

@Composable
internal fun LongField(label: String, text: String, onChange: (String) -> Unit) =
    OutlinedTextField(text, onChange, Modifier.fillMaxWidth().heightIn(min = 110.dp), label = { Text(label) }, keyboardOptions = SENTENCES)

internal fun dreamsOf(journal: Journal) = journal.chronicle.filter { it.kind == EntryKind.Dream }.map { Tieable(it.id, journal.nameOf(it), it.day.long()) }

private val RitualSaver = Saver<RitualDraft, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
private val SynchronicitySaver = Saver<SynchronicityDraft, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })

@Composable
fun RitualForm(id: String?, journal: Journal, store: JournalStore, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val today = rememberToday()
    val start = rememberSaveable(saver = RitualSaver) { id?.let(journal::ritual)?.let { RitualDraft.of(journal, it) } ?: RitualDraft() }
    var draft by rememberSaveable(stateSaver = RitualSaver) { mutableStateOf(start) }
    AboutForm(if (id == null) "Nowy rytuał" else "Zmień rytuał", draft != start, draft.name.isNotBlank(), onClose, { store.save(draft) }, onSaved) {
        OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Nazwa") }, singleLine = true, keyboardOptions = SENTENCES)
        Wrapped { RitualStatus.entries.forEach { Choice(it.label, draft.status == it) { draft = draft.copy(status = it) } } }
        LongField("Intencja", draft.intention) { draft = draft.copy(intention = it) }
        LongField("Opis", draft.about) { draft = draft.copy(about = it) }
        Column {
            DayField("Przygotowanie", draft.prepared, today, future = true) { draft = draft.copy(prepared = it) }
            DayField("Wykonanie", draft.performed, today, future = draft.status != RitualStatus.Done) { draft = draft.copy(performed = it) }
        }
        Part("Powiązane sny") { TiePicker("Wybierz sny", dreamsOf(journal), draft.dreams) { draft = draft.copy(dreams = it) } }
        Part("Symbole, postacie i miejsca") { ElementPicker(journal, draft.elements) { draft = draft.copy(elements = it) } }
        Part("Emocje") { FeelingPicker(draft.feelings) { draft = draft.copy(feelings = it) } }
        Quiet("Zdjęcia, refleksje i obserwacje dodasz po zapisaniu.")
    }
}

@Composable
fun SynchronicityForm(id: String?, journal: Journal, store: JournalStore, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val today = rememberToday()
    val start = rememberSaveable(saver = SynchronicitySaver) { id?.let(journal::synchronicity)?.let { SynchronicityDraft.of(journal, it) } ?: SynchronicityDraft() }
    var draft by rememberSaveable(stateSaver = SynchronicitySaver) { mutableStateOf(start) }
    AboutForm(if (id == null) "Nowa synchroniczność" else "Zmień zapis", draft != start, draft.text.isNotBlank(), onClose, { store.save(draft) }, onSaved) {
        LongField("Co się wydarzyło?", draft.text) { draft = draft.copy(text = it) }
        OutlinedTextField(draft.title, { draft = draft.copy(title = it) }, Modifier.fillMaxWidth(), label = { Text("Tytuł (opcjonalnie)") }, singleLine = true, keyboardOptions = SENTENCES)
        Column {
            DayField("Sen lub przeczucie", draft.foreseen, today) { draft = draft.copy(foreseen = it) }
            DayField("Późniejsze wydarzenie", draft.happened, today) { draft = draft.copy(happened = it) }
        }
        Part("Powiązane sny") { TiePicker("Wybierz sny", dreamsOf(journal), draft.dreams) { draft = draft.copy(dreams = it) } }
        Part("Powiązane rytuały") { TiePicker("Wybierz rytuały", journal.rituals.map { Tieable(it.id, it.name, it.status.label) }, draft.rituals) { draft = draft.copy(rituals = it) } }
        Part("Symbole, postacie i miejsca") { ElementPicker(journal, draft.elements) { draft = draft.copy(elements = it) } }
        Quiet("Znaczenie, interpretacje i inne wyjaśnienia dodasz po zapisaniu.")
    }
}

package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Feeling
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Origin
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.Recall
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

@Composable
fun DreamScreen(
    id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onEdit: (String) -> Unit, onOpen: (String) -> Unit, onElement: (String) -> Unit, onEmotion: (String) -> Unit, onRitual: (String) -> Unit, onSynchronicity: (String) -> Unit, onInsight: (String) -> Unit,
) {
    // Gone right after it was deleted, while the screen closes.
    val dream = journal.dream(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf<NoteKind?>(null) }
    var linking by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BackBar("", onBack) {
            IconButton({ onEdit(id) }) { Icon(Icons.Outlined.Edit, "Zmień wpis") }
            IconButton({ deleting = true }) { Icon(Icons.Outlined.DeleteOutline, "Usuń wpis") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = APART)) {
            Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(APART)) {
                Heading(dream)
                journal.conflicts[id]?.let { other -> TwoVersions(dream, other) { mine -> scope.launch { store.settle(id, mine) } } }
                if (id in journal.proposals.byDream) ProposalList(journal.proposals.of(id), journal, onAccept = { one, edited -> scope.launch { store.accept(setOf(one), if (edited == null) emptyMap() else mapOf(one to edited)) } }, onReject = { scope.launch { store.reject(it) } })
                if (dream.kind == EntryKind.NotRemembered) {
                    Text("Tej nocy sen się nie zachował.", style = DreamText)
                } else {
                    DreamTexts(dream, journal.notesOf(id, NoteKind.Edited)) { writing = NoteKind.Edited }
                    Feelings("Emocje podczas snu", journal.feelingsOf(id, Phase.During), onEmotion)
                }
                Feelings("Emocje po przebudzeniu", journal.feelingsOf(id, Phase.After), onEmotion)
                if (dream.kind == EntryKind.Dream) {
                    Section("Symbole, postacie i miejsca") {
                        val elements = journal.elementsOf(id)
                        if (elements.isEmpty()) Quiet("Nic jeszcze nie oznaczono.")
                        ElementKind.entries.forEach { kind ->
                            val some = elements.filter { it.kind == kind }
                            if (some.isNotEmpty()) {
                                Quiet(kind.plural)
                                Wrapped { some.forEach { Tag(it.name) { onElement(it.id) } } }
                            }
                        }
                    }
                    Notes("Osobiste skojarzenia", journal.notesOf(id, NoteKind.Association), "Co Ci to przypomina?", "Dodaj skojarzenie") { writing = NoteKind.Association }
                    Section("Interpretacje", onAdd = { writing = NoteKind.Interpretation }, addLabel = "Dodaj interpretację") {
                        // An old one and a new one are never mixed.
                        val (old, new) = journal.notesOf(id, NoteKind.Interpretation).partition { it.origin == Origin.Archive }
                        if (old.isEmpty() && new.isEmpty()) Quiet("Interpretacje to hipotezy. Może ich być wiele albo żadna.")
                        Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) {
                            if (old.isNotEmpty() && new.isNotEmpty()) Quiet("Nowe")
                            new.forEach { NoteText(it) }
                            if (old.isNotEmpty()) Quiet("Archiwalne")
                            old.forEach { NoteText(it) }
                        }
                    }
                }
                Notes("Własne refleksje", journal.notesOf(id, NoteKind.Reflection), "Możesz tu wracać i dopisywać kolejne.", "Dodaj refleksję") { writing = NoteKind.Reflection }
            }
            if (dream.kind == EntryKind.Dream) {
                val linked = journal.linked(id)
                val alike = journal.alike(id).take(5)
                Section("Powiązane sny", Modifier.padding(top = APART).padding(horizontal = EDGE), { linking = true }, "Powiąż z innym snem") {
                    if (linked.isEmpty() && alike.isEmpty()) Quiet("Możesz powiązać ten sen z innym.")
                    else if (linked.isEmpty()) Quiet("Nie powiązano jeszcze żadnego snu.")
                }
                linked.forEach { DreamRow(it, journal, today, { onOpen(it.id) }, journal.linkOf(id, it.id)?.why ?: "powiązany przez Ciebie") }
                if (alike.isNotEmpty()) Quiet("Mają z tym snem coś wspólnego", Modifier.padding(horizontal = EDGE).padding(top = BESIDE))
                alike.forEach { (other, shared) -> DreamRow(other, journal, today, { onOpen(other.id) }, "wspólne: " + shared.joinToString(", ") { it.name }) }
            }
            val rituals = journal.ritualsWith(id)
            val synchronicities = journal.synchronicitiesWith(id)
            if (rituals.isNotEmpty() || synchronicities.isNotEmpty()) {
                Text("Rytuały i synchroniczności", Modifier.padding(horizontal = EDGE).padding(top = APART).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                rituals.forEach { RitualRow(it, today) { onRitual(it.id) } }
                synchronicities.forEach { SynchronicityRow(it, today) { onSynchronicity(it.id) } }
            }
            val insights = journal.insightsWith(id)
            if (insights.isNotEmpty()) {
                Text("Wewnętrzne odkrycia", Modifier.padding(horizontal = EDGE).padding(top = APART).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                insights.forEach { InsightRow(it, today, null) { onInsight(it.id) } }
            }
        }
    }
    writing?.let { kind -> NoteSheet(kind, if (kind == NoteKind.Edited) journal.textOf(dream) else "", { writing = null }) { text, origin -> scope.launch { store.addNote(kind, text, dreamId = id, origin = origin) } } }
    if (linking) LinkSheet(dream, journal, today, { linking = false }) { other -> scope.launch { store.link(id, other) } }
    if (deleting) AlertDialog(
        { deleting = false },
        { TextButton({ deleting = false; onBack(); scope.launch { store.delete(id) } }) { Text("Usuń", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("Zostaw") } },
        title = { Text("Usunąć ten wpis?") }, text = { Text("Razem z nim znikną jego emocje, skojarzenia, interpretacje i refleksje.") },
    )
}

@Composable
private fun Heading(dream: Dream) = Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
    Text(
        listOfNotNull(dream.day.weekday() + ", " + dream.day.long(), "data niepewna".takeIf { !dream.dayCertain }, "fragment".takeIf { dream.recall == Recall.Fragment }).joinToString(" · "),
        color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium,
    )
    Text(dream.title ?: if (dream.kind == EntryKind.NotRemembered) "Nie pamiętam snu" else "Sen bez tytułu", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
    // The day of writing is a fact of its own, worth telling when it is another one.
    val written = dream.stamp.createdAt.atZone(ZoneId.systemDefault()).toLocalDate()
    if (written != dream.day) Quiet("Zapisano ${written.long()}")
}

/** The last edited version goes first, and the original, which never changes, is a touch away. Without one, the original is all there is. */
@Composable
private fun DreamTexts(dream: Dream, edited: List<Note>, onAdd: () -> Unit) {
    val last = edited.lastOrNull()
    if (last == null) {
        Section("Oryginalny zapis") { Text(dream.original, style = DreamText) }
        Section("Wersja poprawiona", onAdd = onAdd, addLabel = ADD_EDITED) { Quiet("Możesz dodać uporządkowaną wersję. Oryginał zostanie bez zmian.") }
        return
    }
    var original by rememberSaveable { mutableStateOf(false) }
    var earlier by rememberSaveable { mutableStateOf(false) }
    Section("Wersja poprawiona", onAdd = onAdd, addLabel = ADD_EDITED) {
        Text(last.text, style = DreamText)
        Quiet(last.day.long())
        TextLink(if (original) "Ukryj oryginał" else "Pokaż oryginał") { original = !original }
        if (original) Section("Oryginalny zapis") { Text(dream.original, style = DreamText) }
        if (edited.size > 1) {
            TextLink(if (earlier) "Ukryj wcześniejsze poprawki" else "Pokaż wcześniejsze poprawki (${edited.size - 1})") { earlier = !earlier }
            if (earlier) Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { edited.dropLast(1).reversed().forEach { NoteText(it) } }
        }
    }
}

private const val ADD_EDITED = "Dodaj poprawioną wersję"

@Composable
private fun Feelings(title: String, feelings: List<Feeling>, onEmotion: (String) -> Unit) = Section(title) {
    if (feelings.isEmpty()) Quiet("Nieokreślone") else Wrapped { feelings.forEach { Tag(it.worded) { onEmotion(it.name) } } }
}

@Composable
private fun Notes(title: String, notes: List<Note>, empty: String, add: String, onAdd: () -> Unit) = Section(title, onAdd = onAdd, addLabel = add) {
    if (notes.isEmpty()) Quiet(empty)
    Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { notes.forEach { NoteText(it) } }
}

@Composable
fun NoteText(note: Note) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(note.text, style = MaterialTheme.typography.bodyLarge)
    val origin = if (note.origin == Origin.Agent && note.kind in listOf(NoteKind.Association, NoteKind.Reflection, NoteKind.Meaning, NoteKind.Motto)) "Spisane przez agenta" else note.origin?.label
    Text(listOfNotNull(origin, note.day.long()).joinToString(" · "), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun NoteSheet(kind: NoteKind, start: String, onClose: () -> Unit, onSave: (String, Origin?) -> Unit) {
    var origin by rememberSaveable { mutableStateOf(Origin.Own) }
    val (title, hint) = when (kind) {
        NoteKind.Edited -> "Wersja poprawiona" to "Oryginał zostanie bez zmian"
        NoteKind.Association -> "Skojarzenie" to "Co Ci to przypomina?"
        NoteKind.Interpretation -> "Interpretacja" to "Co to może znaczyć?"
        NoteKind.Reflection -> "Refleksja" to "Pisz swobodnie"
        else -> "Notatka" to ""
    }
    val source: @Composable ColumnScope.() -> Unit = {
        if (kind == NoteKind.Interpretation) Column {
            Quiet("Skąd pochodzi")
            Wrapped { (Origin.entries - Origin.Agent).forEach { Choice(it.label, origin == it) { origin = it } } }
        }
    }
    WritingSheet(title, hint, onClose, start, extra = source) { onSave(it, origin.takeIf { kind == NoteKind.Interpretation }) }
}

@Composable
private fun LinkSheet(dream: Dream, journal: Journal, today: LocalDate, onClose: () -> Unit, onPick: (String) -> Unit) = Sheet("Powiąż z innym snem", onClose) {
    val linked = journal.linked(dream.id).toSet()
    val others = journal.chronicle.filter { it.id != dream.id && it.kind == EntryKind.Dream && it !in linked }
    if (others.isEmpty()) Quiet("Nie ma innych snów do powiązania.")
    Column(Modifier.fillMaxWidth()) { others.forEach { DreamRow(it, journal, today, { onPick(it.id); onClose() }) } }
}

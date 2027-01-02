package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.InsightDraft
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Origin
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

@Composable
fun InsightRow(one: Insight, today: LocalDate, about: String?, onClick: () -> Unit) =
    Leading(one.name, listOfNotNull(one.dated(today), about).joinToString(" · "), onClick)

/** [onEdit] also opens a proposed one: saving it there accepts it. */
@Composable
fun InsightsScreen(journal: Journal, store: JournalStore, onBack: () -> Unit, onEdit: (String?) -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    val waiting = journal.proposals.insights
    ListScreen("Wewnętrzne odkrycia", "Nowe odkrycie", onBack, { onEdit(null) }) {
        if (waiting.isNotEmpty()) item("waiting") {
            Column(Modifier.padding(horizontal = GROUPS)) {
                Raised("Propozycje agenta AI") {
                    Quiet("Spisane z Twoich słów. Nic nie trafi do odkryć, dopóki tego nie przyjmiesz.")
                    waiting.forEach { one -> ProposedInsight(one, journal, today, { scope.launch { store.accept(setOf(one.id)) } }, { onEdit(one.id) }) { scope.launch { store.reject(setOf(one.id)) } } }
                }
            }
        }
        if (journal.insights.isEmpty()) item("empty") { Quiet("Tu będą myśli, do których chcesz wracać: to, co rozumiesz o sobie dziś, i to, co przyszło lata temu.", Modifier.padding(EDGE)) }
        items(journal.insights.sortedWith(compareByDescending(nullsFirst<LocalDate>()) { it.day }), { it.id }) { one ->
            val undecided = journal.proposals.about(one.id).notes.size
            InsightRow(one, today, if (undecided > 0) "${proposals(undecided)} od agenta" else one.context.ifEmpty { null }) { onOpen(one.id) }
        }
    }
}

@Composable
private fun ProposedInsight(one: Insight, journal: Journal, today: LocalDate, onAccept: () -> Unit, onEdit: () -> Unit, onReject: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(NEAR)) {
    Text(one.dated(today), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    Text(one.text, style = DreamText)
    if (one.context.isNotEmpty()) Quiet(one.context)
    val dreams = journal.dreamsTied(one.id)
    if (dreams.isNotEmpty()) Quiet((if (dreams.size == 1) "Powiązany sen: " else "Powiązane sny: ") + dreams.joinToString(", ") { journal.nameOf(it) })
    if (journal.proposals.about(one.id).notes.isNotEmpty()) Quiet("Jest też interpretacja agenta. Zdecydujesz o niej osobno, gdy przyjmiesz odkrycie.")
    Wrapped {
        OutlinedButton(onAccept, Modifier.semantics { contentDescription = "Przyjmij: ${one.name}" }) { Text("Przyjmij") }
        TextButton(onEdit, Modifier.semantics { contentDescription = "Zmień: ${one.name}" }) { Text("Zmień") }
        TextButton(onReject, Modifier.semantics { contentDescription = "Odrzuć: ${one.name}" }) { Text("Odrzuć") }
    }
}

@Composable
fun InsightScreen(id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onEdit: () -> Unit, onDream: (String) -> Unit) {
    val one = journal.insight(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    AboutScreen("Odkrycie", "Usunąć to odkrycie?", onBack, onEdit, { scope.launch { store.deleteAbout(id) } }, "Razem z nim znikną jego refleksje i interpretacje. Sny zostaną.") {
        Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(BESIDE)) {
            Text(listOfNotNull(one.day?.long() ?: "Bez daty", "data niepewna".takeIf { !one.dayCertain }, "spisane przez agenta".takeIf { one.origin == Origin.Agent }).joinToString(" · "), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
            Text(one.text, style = DreamText)
        }
        if (one.context.isNotEmpty()) Section("Kontekst", Modifier.padding(horizontal = EDGE)) { Text(one.context, style = MaterialTheme.typography.bodyLarge) }
        val dreams = journal.dreamsTied(id)
        Connected("Powiązane sny", "Sny dodasz, zmieniając odkrycie.", if (dreams.isEmpty()) null else ({ dreams.forEach { DreamRow(it, journal, today, { onDream(it.id) }) } }))
        NotesAbout("Refleksje", "Co myślisz o tym teraz?", id, NoteKind.Reflection, journal, store)
        val waiting = journal.proposals.about(id)
        if (waiting.notes.isNotEmpty()) Column(Modifier.padding(horizontal = GROUPS)) {
            ProposalList(waiting, journal, { note, edited -> scope.launch { store.accept(setOf(note), if (edited == null) emptyMap() else mapOf(note to edited)) } }) { scope.launch { store.reject(it) } }
        }
        val interpretations = journal.notesAbout(id, NoteKind.Interpretation)
        if (interpretations.isNotEmpty()) Section("Interpretacje agenta", Modifier.padding(horizontal = EDGE)) {
            Quiet("To hipotezy, a nie Twoje słowa.", Modifier.padding(bottom = BESIDE))
            Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { interpretations.forEach { NoteText(it) } }
        }
    }
}

private val InsightSaver = Saver<InsightDraft, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })

@Composable
fun InsightForm(id: String?, journal: Journal, store: JournalStore, onClose: () -> Unit, onSaved: (String) -> Unit) {
    val today = rememberToday()
    val start = rememberSaveable(saver = InsightSaver) { id?.let(journal::insight)?.let { InsightDraft.of(journal, it) } ?: InsightDraft(day = today.toString()) }
    val proposed = rememberSaveable { journal.proposals.insights.any { it.id == id } }
    var draft by rememberSaveable(stateSaver = InsightSaver) { mutableStateOf(start) }
    AboutForm(if (id == null) "Nowe odkrycie" else "Zmień odkrycie", draft != start, draft.text.isNotBlank(), onClose, { store.save(draft) }, onSaved) {
        if (proposed) Quiet("To propozycja agenta. Zapisanie ją przyjmie.")
        LongField("Co odkrywasz?", draft.text) { draft = draft.copy(text = it) }
        LongField("Kontekst (opcjonalnie)", draft.context) { draft = draft.copy(context = it) }
        Column {
            DayField("Kiedy", draft.day, today) { draft = draft.copy(day = it) }
            if (draft.day != null) Row(
                Modifier.fillMaxWidth().toggleable(!draft.dayCertain, role = Role.Checkbox) { draft = draft.copy(dayCertain = !it) }.heightIn(min = 48.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Checkbox(!draft.dayCertain, null)
                Text("Data jest niepewna")
            }
        }
        Part("Powiązane sny") { TiePicker("Wybierz sny", dreamsOf(journal), draft.dreams) { draft = draft.copy(dreams = it) } }
    }
}

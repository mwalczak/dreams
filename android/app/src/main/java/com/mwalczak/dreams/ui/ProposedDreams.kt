package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.AcceptedProposal
import com.mwalczak.dreams.data.Decisions
import com.mwalczak.dreams.data.EditedParts
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.LeftOut
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.ProposedDream
import com.mwalczak.dreams.data.ProposedNote
import com.mwalczak.dreams.data.Recall
import com.mwalczak.dreams.data.Sync

/** What was asked for and waits for a yes. */
private class Asked(val title: String, val text: String, val yes: String, val decisions: Decisions)

/** The queue of whole dreams from the user's agent. Nothing of it is in the journal before it is accepted here. */
@Composable
fun ProposedDreamsScreen(sync: Sync, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val attempt = rememberAttempt()
    var waiting by remember { mutableStateOf<List<ProposedDream>?>(null) }
    var done by rememberSaveable { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf<Asked?>(null) }
    val leftOut = remember { mutableStateMapOf<String, LeftOut>() }
    val edited = remember { mutableStateMapOf<String, EditedParts>() }

    fun decide(decisions: Decisions) = attempt {
        done = null
        // Also after a mistake halfway: some may have been decided.
        try {
            sync.decide(decisions)
        } finally {
            waiting = sync.proposedDreams()
        }
        done = listOfNotNull(
            "Dodano do dziennika: ${dreams(decisions.accept.size)}.".takeIf { decisions.accept.isNotEmpty() },
            "Odrzucono: ${proposals(decisions.reject.size)}.".takeIf { decisions.reject.isNotEmpty() },
        ).joinToString(" ")
    }
    fun accepted(all: List<ProposedDream>) = Decisions(accept = all.map { AcceptedProposal(it.id, leftOut[it.id] ?: LeftOut(), edited[it.id] ?: EditedParts()) })
    LaunchedEffect(Unit) { attempt { waiting = sync.proposedDreams() } }

    Column(Modifier.fillMaxSize()) {
        BackBar("Nowe sny od agenta", onBack)
        val all = waiting
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(start = EDGE, end = EDGE, bottom = APART + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(GROUPS),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
                    Text("Te wpisy czekają osobno. Do dziennika trafią tylko te, które przyjmiesz.", style = MaterialTheme.typography.bodyLarge)
                    done?.let { Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyLarge) }
                    Wrong(attempt.problem)
                    if (all == null) {
                        if (attempt.busy) Quiet("Wczytuję…") else TextLink("Spróbuj ponownie") { attempt { waiting = sync.proposedDreams() } }
                    } else if (all.isEmpty()) Quiet("Nic nie czeka na Twoją decyzję.")
                    else if (all.size > 1) {
                        val clear = all.filter { it.possibleDuplicates.isEmpty() }
                        Wrapped {
                            if (clear.isNotEmpty()) OutlinedButton({
                                asked = Asked(
                                    "Przyjąć ${proposals(clear.size)}?",
                                    if (clear.size == all.size) "Wszystkie wpisy z tej listy trafią do dziennika."
                                    else "Pozostałe wyglądają na powtórzone, więc zostaną na liście do sprawdzenia.",
                                    "Przyjmij", accepted(clear),
                                )
                            }, enabled = !attempt.busy) { Text(if (clear.size == all.size) "Przyjmij wszystkie (${all.size})" else "Przyjmij bez możliwych powtórzeń (${clear.size})") }
                            TextButton({
                                asked = Asked("Odrzucić wszystkie?", "Treść ${all.size} wpisów zniknie, a agent nie doda ich ponownie.", "Odrzuć wszystkie", Decisions(reject = all.map { it.id }))
                            }, enabled = !attempt.busy) { Text("Odrzuć wszystkie") }
                        }
                    }
                }
            }
            items(all.orEmpty(), { it.id }) { one ->
                ProposedDreamCard(
                    one, leftOut[one.id] ?: LeftOut(), { leftOut[one.id] = it }, edited[one.id] ?: EditedParts(), { edited[one.id] = it }, !attempt.busy, onOpen, { decide(accepted(listOf(one))) },
                ) { asked = Asked("Odrzucić ten wpis?", "Jego treść zniknie. Agent nie doda tego samego wpisu ponownie.", "Odrzuć wpis", Decisions(reject = listOf(one.id))) }
            }
        }
    }
    asked?.let { question ->
        AlertDialog(
            { asked = null }, { TextButton({ asked = null; decide(question.decisions) }) { Text(question.yes) } }, dismissButton = { TextButton({ asked = null }) { Text("Wróć") } },
            title = { Text(question.title) }, text = { Text(question.text) },
        )
    }
}

private val ProposedNote.label get() = when (kindOf) {
    NoteKind.Edited -> "Wersja poprawiona"
    NoteKind.Association -> "Skojarzenie"
    NoteKind.Interpretation -> "Interpretacja"
    NoteKind.Reflection -> "Refleksja"
    else -> "Notatka"
} + listOfNotNull(originOf?.label, date?.long()).joinToString("") { " · $it" }

@Composable
private fun ProposedDreamCard(
    dream: ProposedDream, leftOut: LeftOut, onLeaveOut: (LeftOut) -> Unit, edited: EditedParts, onEdit: (EditedParts) -> Unit, enabled: Boolean, onOpen: (String) -> Unit, onAccept: () -> Unit, onReject: () -> Unit,
) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
    val entry = dream.entry
    var whole by rememberSaveable { mutableStateOf(false) }
    val title = (edited.title ?: entry.title)?.ifEmpty { null }
    /** What is being changed: its text and where the new one goes. */
    var editing by remember { mutableStateOf<Pair<String, (String) -> Unit>?>(null) }
    val name = title ?: if (entry.kindOf == EntryKind.NotRemembered) "Nie pamiętam snu" else "Sen bez tytułu"
    val parts = entry.notes.size + entry.feelings.size + entry.elements.size
    Column(Modifier.padding(GROUPS), Arrangement.spacedBy(BESIDE)) {
        Text(
            listOfNotNull(entry.date.long(), "data niepewna".takeIf { !entry.dayCertain }, "fragment".takeIf { entry.recallOf == Recall.Fragment }, "wyraźnie".takeIf { entry.recallOf == Recall.Clear }).joinToString(" · "),
            color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium,
        )
        Text(name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (entry.titleByAgent && title == entry.title) Quiet("Tytuł zaproponowany przez agenta")
        if (entry.kindOf == EntryKind.Dream) Wrapped {
            TextLink(if (title == null) "Dodaj tytuł" else "Zmień tytuł") { editing = title.orEmpty() to { onEdit(edited.copy(title = it)) } }
            if (title != null) TextLink("Bez tytułu") { onEdit(edited.copy(title = "")) }
        }
        Quiet("Źródło: ${dream.source}")
        dream.possibleDuplicates.forEach { other ->
            val what = "Może to ten sam wpis: ${other.title ?: "bez tytułu"}, ${other.date.long()}"
            Text(what + if (other.inJournal) " (w dzienniku)" else " (na tej liście)", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyMedium)
            if (other.inJournal) other.id?.let { TextLink("Zobacz ten z dziennika") { onOpen(it) } }
        }
        if (entry.original.isNotEmpty()) Text(entry.original, style = DreamText, maxLines = if (whole) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
        if (whole) {
            if (parts > 0) Quiet("Odznacz to, czego nie chcesz w dzienniku. Dodatki możesz też zmienić, a oryginalny zapis zostaje, jaki jest.")
            fun Set<Int>.toggled(i: Int) = if (i in this) this - i else this + i
            entry.notes.forEachIndexed { i, note -> 
                val text = edited.notes[i] ?: note.text
                Part(note.label, text, i !in leftOut.notes, { editing = text to { onEdit(edited.copy(notes = edited.notes + (i to it))) } }) { onLeaveOut(leftOut.copy(notes = leftOut.notes.toggled(i))) }
            }
            entry.feelings.forEachIndexed { i, one ->
                val word = edited.feelings[i] ?: one.name
                Part("Emocja: ${one.phaseOf.label.lowercase()}", word + one.intensityOf?.let { " · ${it.label}" }.orEmpty(), i !in leftOut.feelings, { editing = word to { onEdit(edited.copy(feelings = edited.feelings + (i to it))) } }) { onLeaveOut(leftOut.copy(feelings = leftOut.feelings.toggled(i))) }
            }
            entry.elements.forEachIndexed { i, one ->
                val word = edited.elements[i] ?: one.name
                Part(one.kindOf.label, word, i !in leftOut.elements, { editing = word to { onEdit(edited.copy(elements = edited.elements + (i to it))) } }) { onLeaveOut(leftOut.copy(elements = leftOut.elements.toggled(i))) }
            }
        }
        if (entry.original.isNotEmpty() || parts > 0) TextLink(if (whole) "Zwiń" else if (parts == 0) "Pokaż całość" else "Pokaż całość i dodatki ($parts)") { whole = !whole }
        Wrapped {
            OutlinedButton(onAccept, Modifier.semantics { contentDescription = "Przyjmij: $name" }, enabled) { Text("Przyjmij") }
            TextButton(onReject, Modifier.semantics { contentDescription = "Odrzuć: $name" }, enabled) { Text("Odrzuć") }
        }
    }
    editing?.let { (text, save) -> WritingSheet("Zmień", "", { editing = null }, text, "Gotowe", onSave = save) }
}

/** Something that comes with a dream and can be changed or left out. */
@Composable
private fun Part(what: String, text: String, wanted: Boolean, onEdit: () -> Unit, onToggle: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).toggleable(wanted, role = Role.Checkbox) { onToggle() }.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Checkbox(wanted, null)
        Column(Modifier.weight(1f)) {
            Quiet(what)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (wanted) IconButton(onEdit) { Icon(Icons.Outlined.Edit, "Zmień: $text") }
}

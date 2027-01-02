package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Origin
import com.mwalczak.dreams.data.Proposals
import com.mwalczak.dreams.data.Recall

// What waits for the user's decision.

/** The app never chooses between two versions by itself. */
@Composable
fun TwoVersions(mine: Dream, other: Dream, onChoose: (mine: Boolean) -> Unit) = Raised("Dwie wersje tego wpisu") {
    Quiet("Zmieniono go na tym telefonie i na innym urządzeniu. Którą wersję zostawić?")
    Version("Na tym telefonie", mine, other, "Zostaw tę") { onChoose(true) }
    Divider()
    Version("Na innym urządzeniu", other, mine, "Wybierz tę") { onChoose(false) }
    if (mine.original.isNotEmpty() && other.original.isNotEmpty() && mine.original != other.original) Quiet("Oba teksty snu zostaną zachowane.")
}

@Composable
private fun Version(where: String, dream: Dream, than: Dream, choose: String, onChoose: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(NEAR)) {
    Quiet(where)
    Text(dream.name, style = MaterialTheme.typography.titleMedium)
    // Only what differs, besides the name.
    val facts = listOfNotNull(
        (dream.day.long() + if (dream.dayCertain) "" else " (data niepewna)").takeIf { dream.day != than.day || dream.dayCertain != than.dayCertain },
        (dream.recall?.label ?: "Bez określenia wyrazistości").takeIf { dream.recall != than.recall },
    )
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    if (dream.original != than.original && dream.original.isNotEmpty()) Text(dream.original, style = DreamText)
    OutlinedButton(onChoose, Modifier.semantics { contentDescription = "$choose: ${where.lowercase()}" }) { Text(choose) }
}

/** [onAccept] gets the user's text when they changed the agent's. */
@Composable
fun ProposalList(proposals: Proposals, journal: Journal, onAccept: (id: String, edited: String?) -> Unit, onReject: (Set<String>) -> Unit) = Raised("Propozycje agenta AI") {
    Quiet("Nic nie trafi do Twojego dziennika, dopóki tego nie przyjmiesz. Każdą propozycję możesz najpierw zmienić.")
    @Composable
    fun proposal(id: String, what: String, text: String, editable: String = text, about: String? = null) = key(id) { Proposal(what, text, editable, about, { onAccept(id, it) }) { onReject(setOf(id)) } }
    proposals.notes.sortedBy { ORDER.indexOf(it.kind) }.forEach { note ->
        val (what, about) = when (note.kind) {
            NoteKind.Title -> "Tytuł" to note.dreamId?.let(journal::dream)?.title?.let { "Zastąpi obecny: $it" }
            NoteKind.Edited -> "Wersja poprawiona" to "Oryginał zostanie bez zmian."
            NoteKind.Interpretation -> if (note.origin == Origin.Archive) "Interpretacja archiwalna" to "Przepisana z Twoich dawnych notatek." else "Nowa interpretacja" to "To hipoteza agenta."
            NoteKind.Association -> "Skojarzenie" to "Spisane z Twojej wypowiedzi."
            NoteKind.Reflection -> "Refleksja" to "Spisana z Twojej wypowiedzi."
            NoteKind.Summary -> "Podsumowanie miesiąca" to null
            NoteKind.Meaning, NoteKind.Observation, NoteKind.Sighting, NoteKind.Alternative -> "Notatka" to null
        }
        proposal(note.id, what, note.text, about = about)
    }
    proposals.feelings.forEach { proposal(it.id, "Emocja: ${it.phase.label.lowercase()}", it.worded, it.name) }
    proposals.occurrences.forEach { seen ->
        val element = proposals.elements.find { it.id == seen.elementId } ?: journal.element(seen.elementId) ?: return@forEach
        proposal(seen.id, element.kind.label, element.name)
    }
    proposals.links.forEach { link -> journal.dream(link.otherId)?.let { proposal(link.id, "Powiązanie ze snem: ${journal.nameOf(it)}, ${it.day.long()}", link.why.orEmpty()) } }
}

private val ORDER = listOf(NoteKind.Title, NoteKind.Edited, NoteKind.Association, NoteKind.Interpretation, NoteKind.Reflection)

@Composable
private fun Proposal(what: String, text: String, editable: String, about: String?, onAccept: (edited: String?) -> Unit, onReject: () -> Unit) = Column {
    var editing by rememberSaveable { mutableStateOf(false) }
    Quiet(what)
    Text(text, style = MaterialTheme.typography.bodyLarge)
    if (about != null) Text(about, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    Wrapped {
        OutlinedButton({ onAccept(null) }, Modifier.semantics { contentDescription = "Przyjmij: $what, $text" }) { Text("Przyjmij") }
        TextButton({ editing = true }, Modifier.semantics { contentDescription = "Zmień: $what, $text" }) { Text("Zmień") }
        TextButton(onReject, Modifier.semantics { contentDescription = "Odrzuć: $what, $text" }) { Text("Odrzuć") }
    }
    if (editing) WritingSheet(what, "", { editing = false }, editable, "Przyjmij po zmianie") { onAccept(it) }
}

@Composable
private fun Raised(title: String, content: @Composable () -> Unit) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
    Column(Modifier.padding(GROUPS), Arrangement.spacedBy(GROUPS)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        content()
    }
}

/** The encrypted journal can't be read. Nothing here offers to start anew: that would be the end of what was written. */
@Composable
fun CantOpenScreen() = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.safeDrawingPadding().padding(EDGE), Arrangement.spacedBy(GROUPS, Alignment.CenterVertically)) {
        ScreenTitle("Nie udało się otworzyć dziennika")
        Text("Twoje zapisy nadal są na telefonie, zaszyfrowane, i nic nie zostało usunięte.", style = MaterialTheme.typography.bodyLarge)
        Text("Uruchom telefon ponownie i otwórz aplikację jeszcze raz. Jeśli to nie pomoże, nie odinstalowuj jej i poproś o pomoc osobę, od której ją masz.", style = MaterialTheme.typography.bodyLarge)
    }
}

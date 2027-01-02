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
import com.mwalczak.dreams.data.DreamLink
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.ElementLink
import com.mwalczak.dreams.data.Feeling
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Occurrence
import com.mwalczak.dreams.data.Origin
import com.mwalczak.dreams.data.Proposals
import com.mwalczak.dreams.data.Recall
import com.mwalczak.dreams.data.Record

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

/** How a proposal is shown. [editable] is what the user can change in it. */
class Worded(val what: String, val text: String, val about: String? = null, val editable: String = text)

/** The same words on a dream, in an insight and in the inbox. */
fun worded(record: Record, journal: Journal): Worded = when (record) {
    is Note -> if (record.elementId != null) {
        val name = journal.anyElement(record.elementId)?.name.orEmpty()
        when (record.kind) {
            NoteKind.Interpretation -> Worded("Hipoteza: $name", record.text, "To przypuszczenie agenta, a nie Twoje słowa.")
            NoteKind.Association -> Worded("Skojarzenie: $name", record.text, "Spisane z Twojej wypowiedzi.")
            NoteKind.Motto -> Worded("Zdanie przewodnie: $name", record.text, "Spisane z Twojej wypowiedzi.")
            else -> Worded("Znaczenie: $name", record.text, "Spisane z Twojej wypowiedzi. Wcześniejsze znaczenia zostaną.")
        }
    } else {
        val (what, about) = when (record.kind) {
            NoteKind.Title -> "Tytuł" to record.dreamId?.let(journal::dream)?.title?.let { "Zastąpi obecny: $it" }
            NoteKind.Edited -> "Wersja poprawiona" to "Oryginał zostanie bez zmian."
            NoteKind.Interpretation -> if (record.origin == Origin.Archive) "Interpretacja archiwalna" to "Przepisana z Twoich dawnych notatek." else "Nowa interpretacja" to "To hipoteza agenta."
            NoteKind.Association -> "Skojarzenie" to "Spisane z Twojej wypowiedzi."
            NoteKind.Reflection -> "Refleksja" to "Spisana z Twojej wypowiedzi."
            NoteKind.Summary -> "Podsumowanie miesiąca" to null
            NoteKind.Meaning, NoteKind.Observation, NoteKind.Sighting, NoteKind.Alternative, NoteKind.Motto -> "Notatka" to null
        }
        Worded(what, record.text, about)
    }
    is Feeling -> Worded("Emocja: ${record.phase.label.lowercase()}", record.worded, editable = record.name)
    is Occurrence -> journal.anyElement(record.elementId).let { Worded(it?.kind?.label.orEmpty(), it?.name.orEmpty()) }
    is DreamLink -> Worded(journal.dream(record.otherId).let { "Powiązanie ze snem: " + if (it == null) "" else "${journal.nameOf(it)}, ${it.day.long()}" }, record.why.orEmpty())
    is Element -> Worded("Nowe hasło: ${record.kind.label.lowercase()}", record.name, "Jego znaczenie, skojarzenia i powiązania zatwierdzasz osobno. Jeśli je odrzucisz, znikną razem z nim.")
    is ElementLink -> Worded("Powiązanie: ${journal.anyElement(record.elementId)?.name.orEmpty()} i ${journal.anyElement(record.otherId)?.name.orEmpty()}", record.why.orEmpty())
    is Insight -> Worded(
        "Wewnętrzne odkrycie", record.text,
        listOfNotNull(
            (record.day?.long() ?: "Bez daty") + if (record.dayCertain) "" else " (data niepewna)", record.context.ifEmpty { null },
            "Jest też interpretacja agenta. Zdecydujesz o niej osobno, gdy zaakceptujesz odkrycie.".takeIf { journal.proposals.about(record.id).notes.isNotEmpty() },
        ).joinToString("\n"),
    )
    else -> Worded("", "")
}

/** [onAccept] gets the user's text when they changed the agent's. [entry] is an entry of the atlas that waits itself. */
@Composable
fun ProposalList(proposals: Proposals, journal: Journal, entry: Element? = null, onAccept: (id: String, edited: String?) -> Unit, onReject: (Set<String>) -> Unit) = Raised("Propozycje agenta AI") {
    Quiet("Nic nie trafi do Twojego dziennika, dopóki tego nie zaakceptujesz. Każdą propozycję możesz najpierw zmienić.")
    val all = listOfNotNull(entry) + proposals.notes.sortedBy { ORDER.indexOf(it.kind) } + proposals.feelings + proposals.occurrences.filter { seen -> (proposals.elements + journal.elements).any { it.id == seen.elementId } } +
        proposals.links.filter { journal.dream(it.otherId) != null } + proposals.elementLinks
    all.forEach { one -> key(one.id) { Proposal(worded(one, journal), { onAccept(one.id, it) }) { onReject(setOf(one.id)) } } }
}

private val ORDER = listOf(NoteKind.Title, NoteKind.Edited, NoteKind.Meaning, NoteKind.Motto, NoteKind.Association, NoteKind.Interpretation, NoteKind.Reflection)

@Composable
private fun Proposal(it: Worded, onAccept: (edited: String?) -> Unit, onReject: () -> Unit) = Column {
    var editing by rememberSaveable { mutableStateOf(false) }
    Quiet(it.what)
    Text(it.text, style = MaterialTheme.typography.bodyLarge)
    if (it.about != null) Text(it.about, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    DecisionButtons("${it.what}, ${it.text}", true, { onAccept(null) }, { editing = true }, onReject)
    if (editing) WritingSheet(it.what, "", { editing = false }, it.editable, SAVE_AND_ACCEPT) { onAccept(it) }
}

const val SAVE_AND_ACCEPT = "Zapisz i akceptuj"

/** The same three everywhere. [name] tells them apart for someone who doesn't see the screen. */
@Composable
fun DecisionButtons(name: String, enabled: Boolean, onAccept: () -> Unit, onEdit: (() -> Unit)?, onReject: () -> Unit) = Wrapped {
    OutlinedButton(onAccept, Modifier.semantics { contentDescription = "Akceptuj: $name" }, enabled) { Text("Akceptuj") }
    if (onEdit != null) TextButton(onEdit, Modifier.semantics { contentDescription = "Edytuj: $name" }, enabled) { Text("Edytuj") }
    TextButton(onReject, Modifier.semantics { contentDescription = "Odrzuć: $name" }, enabled) { Text("Odrzuć") }
}

@Composable
fun Raised(title: String, content: @Composable () -> Unit) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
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

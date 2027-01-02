package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.EditedParts
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.LeftOut
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.ProposedDream
import com.mwalczak.dreams.data.ProposedNote
import com.mwalczak.dreams.data.Recall

private val ProposedNote.label get() = when (kindOf) {
    NoteKind.Edited -> "Wersja poprawiona"
    NoteKind.Association -> "Skojarzenie"
    NoteKind.Interpretation -> "Interpretacja"
    NoteKind.Reflection -> "Refleksja"
    else -> "Notatka"
} + listOfNotNull(originOf?.label, date?.long()).joinToString("") { " · $it" }

/** A whole dream from the user's agent. Nothing of it is in the journal before it is accepted. */
@Composable
fun ProposedDreamCard(
    dream: ProposedDream, selected: Boolean, onSelect: (Boolean) -> Unit, leftOut: LeftOut, onLeaveOut: (LeftOut) -> Unit, edited: EditedParts, onEdit: (EditedParts) -> Unit, enabled: Boolean, onOpen: (String) -> Unit, onAccept: () -> Unit, onReject: () -> Unit,
) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
    val entry = dream.entry
    var whole by rememberSaveable { mutableStateOf(false) }
    val title = (edited.title ?: entry.title)?.ifEmpty { null }
    /** What is being changed: its text and where the new one goes. */
    var editing by remember { mutableStateOf<Pair<String, (String) -> Unit>?>(null) }
    val name = title ?: if (entry.kindOf == EntryKind.NotRemembered) "Nie pamiętam snu" else "Sen bez tytułu"
    val parts = entry.notes.size + entry.feelings.size + entry.elements.size
    Column(Modifier.padding(horizontal = GROUPS, vertical = BESIDE), Arrangement.spacedBy(BESIDE)) {
        OfferHeading("Nowy sen", dream.at, selected, name, onSelect)
        Text(
            listOfNotNull(entry.date.long(), "data niepewna".takeIf { !entry.dayCertain }, "fragment".takeIf { entry.recallOf == Recall.Fragment }, "wyraźnie".takeIf { entry.recallOf == Recall.Clear }).joinToString(" · "),
            color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium,
        )
        Text(name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (entry.titleByAgent && title == entry.title) Quiet("Tytuł zaproponowany przez agenta")
        if (whole && entry.kindOf == EntryKind.Dream) Wrapped {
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
        DecisionButtons(name, enabled, onAccept, if (!whole && (parts > 0 || entry.kindOf == EntryKind.Dream)) ({ whole = true }) else null, onReject)
    }
    editing?.let { (text, save) -> WritingSheet("Edytuj", "", { editing = null }, text, "Gotowe", onSave = save) }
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
    if (wanted) IconButton(onEdit) { Icon(Icons.Outlined.Edit, "Edytuj: $text") }
}

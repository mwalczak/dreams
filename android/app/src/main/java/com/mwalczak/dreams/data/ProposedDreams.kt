package com.mwalczak.dreams.data

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable

// Whole dreams proposed by the user's agent. They wait on the server, apart from the journal, and are never kept on the phone:
// an accepted one comes with the next synchronization (backend/src/routes/dreams.rs).

@Serializable
data class ProposedDream(val id: String, val source: String, val externalId: String, val entry: ProposedEntry, val possibleDuplicates: List<PossibleDuplicate> = emptyList(), private val proposedAt: String? = null) {
    val at: Instant? get() = proposedAt?.let { OffsetDateTime.parse(it).toInstant() }
}

@Serializable
data class ProposedEntry(
    private val kind: String, private val day: String, val dayCertain: Boolean, val title: String? = null, private val recall: String? = null, val original: String = "",
    val notes: List<ProposedNote> = emptyList(), val feelings: List<ProposedFeeling> = emptyList(), val elements: List<ProposedElement> = emptyList(),
    /** Not the user's own title. */
    val titleByAgent: Boolean = false,
) {
    val kindOf get() = named<EntryKind>(kind)
    val recallOf get() = recall?.let { named<Recall>(it) }
    val date: LocalDate get() = LocalDate.parse(day)
}

@Serializable
data class ProposedNote(private val kind: String, private val origin: String? = null, private val day: String? = null, val text: String) {
    val kindOf get() = named<NoteKind>(kind)
    val originOf get() = origin?.let { named<Origin>(it) }
    val date: LocalDate? get() = day?.let(LocalDate::parse)
}

@Serializable
data class ProposedFeeling(private val phase: String, val name: String, private val intensity: String? = null) {
    val phaseOf get() = named<Phase>(phase)
    val intensityOf get() = intensity?.let { named<Intensity>(it) }
}

@Serializable
data class ProposedElement(private val kind: String, val name: String) {
    val kindOf get() = named<ElementKind>(kind)
}

/** An entry that may be the same dream. [place] is `journal`, with the dream's [id], or `queue`. */
@Serializable
data class PossibleDuplicate(val place: String, val id: String? = null, private val day: String, val title: String? = null) {
    val date: LocalDate get() = LocalDate.parse(day)
    val inJournal get() = place == "journal"
}

@Serializable
data class ProposedPage(val items: List<ProposedDream>, val more: Boolean) {
    /** Fails on a word that only a newer app knows, before anything is shown. */
    fun checked() = apply {
        items.forEach { one ->
            one.at
            one.entry.run { kindOf; recallOf; date; notes.forEach { it.kindOf; it.originOf; it.date }; feelings.forEach { it.phaseOf; it.intensityOf }; elements.forEach { it.kindOf } }
            one.possibleDuplicates.forEach { it.date }
        }
    }
}

/** Parts of an entry that the user doesn't want, by their places in its lists. */
@Serializable
data class LeftOut(val notes: Set<Int> = emptySet(), val feelings: Set<Int> = emptySet(), val elements: Set<Int> = emptySet())

@Serializable
data class AcceptedProposal(val id: String, val without: LeftOut = LeftOut(), val edited: EditedParts = EditedParts())

/** What the user changed, by the same places. The original can't be changed here either. An empty title means none. */
@Serializable
data class EditedParts(val title: String? = null, val notes: Map<Int, String> = emptyMap(), val feelings: Map<Int, String> = emptyMap(), val elements: Map<Int, String> = emptyMap())

@Serializable
data class Decisions(val accept: List<AcceptedProposal> = emptyList(), val reject: List<String> = emptyList())

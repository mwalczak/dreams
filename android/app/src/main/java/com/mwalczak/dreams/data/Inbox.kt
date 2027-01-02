package com.mwalczak.dreams.data

import java.time.Instant

/** What the user can choose to see in the inbox. */
enum class ProposalSort(val label: String) {
    Dreams("Nowe sny"), Titles("Tytuły"), Edited("Poprawione teksty"), Marks("Emocje i symbole"), Interpretations("Interpretacje"),
    Own("Skojarzenia i refleksje"), Links("Powiązania snów"), Insights("Wewnętrzne odkrycia"), Atlas("Słownik Atlasu"), Summaries("Podsumowania miesięczne"),
}

/** One thing from the user's agent that waits for a decision. */
sealed interface Waiting {
    val id: String
    val sort: ProposalSort
    /** When it was proposed. */
    val at: Instant?
}

/** A record of the journal that is only proposed. */
data class Offer(val record: Record, override val sort: ProposalSort) : Waiting {
    override val id get() = record.id
    override val at: Instant get() = record.stamp.createdAt
}

/** A whole dream, which waits on the server. */
data class WholeDream(val dream: ProposedDream) : Waiting {
    override val id get() = dream.id
    override val sort get() = ProposalSort.Dreams
    override val at get() = dream.at
}

/**
 * All proposals that are on this phone, the newest first. What the agent makes of an insight that is itself only proposed comes once that is
 * accepted.
 */
fun offersOf(journal: Journal): List<Offer> = with(journal.proposals) {
    val elements = (journal.elements + elements).mapTo(HashSet()) { it.id }
    notes.filter { note -> insights.none { it.id == note.aboutId } }.map { Offer(it, sortOf(it)) } + feelings.map { Offer(it, ProposalSort.Marks) } +
        occurrences.filter { it.elementId in elements }.map { Offer(it, ProposalSort.Marks) } + links.filter { journal.dream(it.otherId) != null }.map { Offer(it, ProposalSort.Links) } + insights.map { Offer(it, ProposalSort.Insights) } +
        // One without a mark of its own waits with the dream it was seen in.
        this.elements.filter { it.proposed }.map { Offer(it, ProposalSort.Atlas) } + elementLinks.map { Offer(it, ProposalSort.Atlas) }
}.sortedWith(compareByDescending<Offer> { it.at }.thenBy { it.sort }.thenBy { it.id })

/** The dream that a proposal belongs to. */
fun dreamOf(record: Record): String? = when (record) { is Note -> record.dreamId; is Feeling -> record.dreamId; is Occurrence -> record.dreamId; is DreamLink -> record.dreamId; else -> null }

private fun sortOf(note: Note) = when {
    note.elementId != null -> ProposalSort.Atlas
    note.kind == NoteKind.Title -> ProposalSort.Titles
    note.kind == NoteKind.Edited -> ProposalSort.Edited
    note.kind == NoteKind.Summary -> ProposalSort.Summaries
    note.kind == NoteKind.Interpretation -> ProposalSort.Interpretations
    else -> ProposalSort.Own
}

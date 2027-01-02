package com.mwalczak.dreams.data

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Everything written down, without what was deleted. The screens read only this; [JournalStore] changes it. */
data class Journal(
    val dreams: List<Dream> = emptyList(),
    val notes: List<Note> = emptyList(),
    val feelings: List<Feeling> = emptyList(),
    val checkIns: List<CheckIn> = emptyList(),
    val elements: List<Element> = emptyList(),
    val occurrences: List<Occurrence> = emptyList(),
    val links: List<DreamLink> = emptyList(),
    /** What the user's agent proposed. It is nowhere else here, so it is neither counted nor found before it is accepted. */
    val proposals: Proposals = Proposals(),
    /** The server's versions of dreams that were changed in two places. */
    val conflicts: Map<String, Dream> = emptyMap(),
    val rituals: List<Ritual> = emptyList(),
    val synchronicities: List<Synchronicity> = emptyList(),
    val ties: List<Tie> = emptyList(),
    val photos: List<Photo> = emptyList(),
    /** The ids of those whose content is on this phone. */
    val photosHere: Set<String> = emptySet(),
    val insights: List<Insight> = emptyList(),
    val elementLinks: List<ElementLink> = emptyList(),
) {
    /** The newest first; those of one day in the order they were written, the last one first. */
    val chronicle: List<Dream> = dreams.sortedWith(compareByDescending<Dream> { it.day }.thenByDescending { it.stamp.createdAt })
    private val byId = dreams.associateBy { it.id }
    private val elementById = elements.associateBy { it.id }
    private val elementsByDream = occurrences.groupBy({ it.dreamId }, { it.elementId }).mapValues { (_, ids) -> ids.distinct().mapNotNull(elementById::get) }
    private val feelingsByDream = feelings.filter { it.dreamId != null }.groupBy { it.dreamId }
    private val notesByDream = notes.filter { it.dreamId != null }.groupBy { it.dreamId }

    fun dream(id: String) = byId[id]
    fun element(id: String) = elementById[id]
    /** Also one that only waits for the user's decision. */
    fun anyElement(id: String) = element(id) ?: proposals.elements.find { it.id == id }
    fun on(day: LocalDate) = chronicle.filter { it.day == day }

    /** The last dream that has something to read. */
    val latestDream get() = chronicle.firstOrNull { it.kind == EntryKind.Dream }

    /** Dreams changed in two places, of which the user has to choose one version. */
    val inTwoVersions get() = chronicle.filter { it.id in conflicts }

    /** What waits for a decision, for the inbox. */
    val offers: List<Offer> by lazy { offersOf(this) }

    fun notesOf(dreamId: String, kind: NoteKind) = notesByDream[dreamId].orEmpty().filter { it.kind == kind }.sortedBy { it.stamp.createdAt }
    /** What to read first: the last edited version that the user wrote or accepted, or else the original. */
    fun textOf(dream: Dream) = notesOf(dream.id, NoteKind.Edited).lastOrNull()?.text ?: dream.original
    fun feelingsOf(dreamId: String, phase: Phase) = feelingsByDream[dreamId].orEmpty().filter { it.phase == phase }.sortedBy { it.position }
    fun feelingsOf(checkIn: CheckIn) = feelings.filter { it.checkInId == checkIn.id }.sortedBy { it.position }
    fun elementsOf(dreamId: String) = elementsByDream[dreamId].orEmpty().sortedWith(compareBy({ it.kind }, { it.name }))

    fun reflectionsOn(day: LocalDate) = notes.filter { it.kind == NoteKind.Reflection && it.dreamId == null && it.aboutId == null && it.day == day }.sortedBy { it.stamp.createdAt }
    fun checkInOn(day: LocalDate) = checkIns.filter { it.day == day }.maxByOrNull { it.stamp.createdAt }

    /** The newest first, as meanings change. */
    fun meaningsOf(elementId: String) = notes.filter { it.kind == NoteKind.Meaning && it.elementId == elementId }.sortedByDescending { it.stamp.createdAt }
    /** In the user's own words, the oldest first; the same below. */
    fun associationsOf(elementId: String) = notes.filter { it.kind == NoteKind.Association && it.elementId == elementId }.sortedBy { it.stamp.createdAt }
    /** One sentence that says what it is for the user: the last one counts. */
    fun mottosOf(elementId: String) = notes.filter { it.kind == NoteKind.Motto && it.elementId == elementId }.sortedBy { it.stamp.createdAt }
    /** The agent's, which the user let in. */
    fun hypothesesOf(elementId: String) = notes.filter { it.kind == NoteKind.Interpretation && it.elementId == elementId }.sortedBy { it.stamp.createdAt }
    /** What the user connected it with, each with the connection. */
    fun relatedTo(elementId: String): List<Pair<Element, ElementLink>> = elementLinks.mapNotNull { link ->
        val other = when (elementId) { link.elementId -> link.otherId; link.otherId -> link.elementId; else -> return@mapNotNull null }
        element(other)?.let { it to link }
    }.sortedWith(compareBy({ it.first.kind }, { it.first.name }))
    /** When the symbol was met in waking life. */
    fun sightingsOf(elementId: String) = notes.filter { it.kind == NoteKind.Sighting && it.elementId == elementId }

    fun summariesOf(month: YearMonth) = notes.filter { it.kind == NoteKind.Summary && YearMonth.from(it.day) == month }.sortedBy { it.stamp.createdAt }

    fun ritual(id: String) = rituals.find { it.id == id }
    fun synchronicity(id: String) = synchronicities.find { it.id == id }
    /** Also one that only waits for the user's decision. */
    fun insight(id: String) = insights.find { it.id == id } ?: proposals.insights.find { it.id == id }
    /** About a ritual, a synchronicity or an insight, the oldest first; the same below. */
    fun notesAbout(id: String, kind: NoteKind) = notes.filter { it.aboutId == id && it.kind == kind }.sortedBy { it.stamp.createdAt }
    fun feelingsAbout(id: String) = feelings.filter { it.aboutId == id }.sortedBy { it.position }
    fun photosOf(id: String) = photos.filter { it.aboutId == id }.sortedBy { it.stamp.createdAt }
    private fun tied(id: String) = ties.filter { it.aboutId == id }.mapTo(HashSet()) { it.otherId }
    fun dreamsTied(id: String) = tied(id).let { ids -> chronicle.filter { it.id in ids } }
    fun elementsTied(id: String) = tied(id).let { ids -> elements.filter { it.id in ids } }.sortedWith(compareBy({ it.kind }, { it.name }))
    fun ritualsTied(id: String) = tied(id).let { ids -> rituals.filter { it.id in ids } }
    /** Those that the user connected with this dream, element or ritual. */
    fun ritualsWith(otherId: String) = abouts(otherId).let { ids -> rituals.filter { it.id in ids } }
    fun synchronicitiesWith(otherId: String) = abouts(otherId).let { ids -> synchronicities.filter { it.id in ids } }
    fun insightsWith(dreamId: String) = abouts(dreamId).let { ids -> insights.filter { it.id in ids } }
    private fun abouts(otherId: String) = ties.filter { it.otherId == otherId }.mapTo(HashSet()) { it.aboutId }

    /** Where a symbol came up, in dreams, rituals and waking life, and how its meaning changed. The oldest first. */
    fun historyOf(elementId: String): List<Moment> = (
        dreamsWith(elementId).map { Moment.InDream(it) } + ritualsWith(elementId).map { Moment.InRitual(it) } +
            synchronicitiesWith(elementId).map { Moment.InSynchronicity(it) } + sightingsOf(elementId).map { Moment.Awake(it) } +
            meaningsOf(elementId).sortedWith(compareBy({ it.day }, { it.stamp.createdAt })).mapIndexed { i, it -> Moment.Meant(it, first = i == 0) } +
            mottosOf(elementId).mapIndexed { i, it -> Moment.Meant(it, first = i == 0) }
        ).sortedWith(compareBy({ it.day }, { it.writtenAt }))

    fun dreamsWith(elementId: String): List<Dream> {
        val ids = occurrences.filter { it.elementId == elementId }.mapTo(HashSet()) { it.dreamId }
        return chronicle.filter { it.id in ids }
    }

    /** Elements of a kind with how many dreams they are in, the most frequent first. */
    fun atlas(kind: ElementKind): List<Pair<Element, Int>> {
        val counts = occurrences.filter { it.dreamId in byId }.distinctBy { it.dreamId to it.elementId }.groupingBy { it.elementId }.eachCount()
        return elements.filter { it.kind == kind }.map { it to (counts[it.id] ?: 0) }.sortedWith(compareByDescending<Pair<Element, Int>> { it.second }.thenBy { it.first.name })
    }

    /** Names of emotions with how many times each was written down. */
    val emotions: List<Pair<String, Int>>
        get() = feelings.groupingBy { it.name }.eachCount().toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    fun feelingsNamed(name: String) = feelings.filter { it.name == name }

    /** Dreams that the user connected with this one. */
    fun linked(dreamId: String): List<Dream> {
        val ids = links.mapNotNull { if (it.dreamId == dreamId) it.otherId else if (it.otherId == dreamId) it.dreamId else null }.toSet()
        return chronicle.filter { it.id in ids }
    }

    fun linkOf(dreamId: String, otherId: String) = links.find { setOf(it.dreamId, it.otherId) == setOf(dreamId, otherId) }

    /** Other dreams with the same elements, and what they share: the reason is always shown. The most alike first. */
    fun alike(dreamId: String): List<Pair<Dream, List<Element>>> {
        val own = elementsOf(dreamId).toSet()
        val linked = linked(dreamId).toSet()
        return chronicle.filter { it.id != dreamId && it !in linked }
            .map { it to elementsOf(it.id).filter(own::contains) }
            .filter { it.second.isNotEmpty() }.sortedByDescending { it.second.size }
    }

    val connections: List<Pair<Dream, Dream>>
        get() = links.mapNotNull { link -> dream(link.dreamId)?.let { a -> dream(link.otherId)?.let { b -> if (a.day <= b.day) a to b else b to a } } }.sortedByDescending { it.second.day }

    fun find(filter: DreamFilter, today: LocalDate): List<Dream> {
        val words = plain(filter.words).split(' ').filter { it.isNotEmpty() }
        val from = filter.period.days?.let { today.minusDays(it - 1) }
        return chronicle.filter { dream ->
            (filter.kind == null || dream.kind == filter.kind) &&
                (from == null || dream.day >= from) &&
                filter.elements.all { id -> elementsByDream[dream.id].orEmpty().any { it.id == id } } &&
                filter.emotions.all { name -> feelingsByDream[dream.id].orEmpty().any { it.name == name } } &&
                (words.isEmpty() || plain(wordsOf(dream)).let { text -> words.all { it in text } })
        }
    }

    /** All that can be searched for in a dream. */
    private fun wordsOf(dream: Dream) = buildList {
        add(dream.title.orEmpty())
        add(dream.original)
        notesByDream[dream.id].orEmpty().forEach { add(it.text) }
        elementsByDream[dream.id].orEmpty().forEach { add(it.name) }
        feelingsByDream[dream.id].orEmpty().forEach { add(it.name) }
    }.joinToString("\n")
}

/** [elements] are those that only a proposal needs. */
data class Proposals(
    val notes: List<Note> = emptyList(),
    val feelings: List<Feeling> = emptyList(),
    val occurrences: List<Occurrence> = emptyList(),
    val elements: List<Element> = emptyList(),
    val links: List<DreamLink> = emptyList(),
    /** What the agent makes of one is among [notes], and waits for a decision of its own. */
    val insights: List<Insight> = emptyList(),
    val elementLinks: List<ElementLink> = emptyList(),
) {
    val byDream: Map<String, Int> = (notes.mapNotNull { it.dreamId } + feelings.mapNotNull { it.dreamId } + occurrences.map { it.dreamId } + links.map { it.dreamId }).groupingBy { it }.eachCount()

    fun of(dreamId: String) = Proposals(notes.filter { it.dreamId == dreamId }, feelings.filter { it.dreamId == dreamId }, occurrences.filter { it.dreamId == dreamId }, elements, links.filter { it.dreamId == dreamId })

    /** All about an entry of the atlas, also where it was seen. */
    fun ofElement(id: String) = Proposals(
        notes.filter { it.elementId == id }, occurrences = occurrences.filter { it.elementId == id }, elements = elements,
        elementLinks = elementLinks.filter { it.elementId == id || it.otherId == id },
    )

    fun about(id: String) = Proposals(notes.filter { it.aboutId == id })
    /** Summaries by their months, the newest first. */
    val summaries: Map<YearMonth, List<Note>> get() = notes.filter { it.kind == NoteKind.Summary }.groupBy { YearMonth.from(it.day) }.toSortedMap(reverseOrder())
}

/** One place in the history of a symbol. Without a date of its own it stands at the day it was written down. */
sealed class Moment(day: LocalDate?, stamp: Stamp) {
    val writtenAt: Instant = stamp.createdAt
    val dated = day != null
    val day: LocalDate = day ?: writtenAt.atZone(ZoneId.systemDefault()).toLocalDate()

    class InDream(val dream: Dream) : Moment(dream.day, dream.stamp)
    class InRitual(val ritual: Ritual) : Moment(ritual.day, ritual.stamp)
    class InSynchronicity(val synchronicity: Synchronicity) : Moment(synchronicity.day, synchronicity.stamp)
    class Awake(val note: Note) : Moment(note.day, note.stamp)
    /** Another meaning or motto. */
    class Meant(val note: Note, val first: Boolean) : Moment(note.day, note.stamp)
}

enum class Period(val label: String, val days: Long?) { All("Cały czas", null), Week("7 dni", 7), Month("30 dni", 30), Year("Rok", 365) }

/** All conditions have to be met together. */
data class DreamFilter(
    val words: String = "",
    val kind: EntryKind? = null,
    val period: Period = Period.All,
    val elements: Set<String> = emptySet(),
    val emotions: Set<String> = emptySet(),
) {
    /** How many are chosen, besides the words. */
    val chosen get() = listOf(kind != null, period != Period.All).count { it } + elements.size + emotions.size
}

/** Lower case, without Polish marks, so that "zolw" finds "Żółw". */
fun plain(text: String): String =
    Normalizer.normalize(text.lowercase().replace('ł', 'l'), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

/** Weeks of a month from Monday, with null for days of other months. */
fun weeksOf(month: YearMonth): List<List<LocalDate?>> {
    val before = List<LocalDate?>(month.atDay(1).dayOfWeek.value - 1) { null }
    val days = before + (1..month.lengthOfMonth()).map(month::atDay)
    return days.chunked(7).map { it + List(7 - it.size) { null } }
}

/** A night with a dream and with "I don't remember" as well counts as one with a dream. */
data class MonthNumbers(val dreams: Int, val nights: Int, val forgotten: Int) {
    companion object {
        fun of(month: YearMonth, all: List<Dream>): MonthNumbers {
            val (dreams, forgotten) = all.filter { YearMonth.from(it.day) == month }.partition { it.kind == EntryKind.Dream }
            val nights = dreams.mapTo(HashSet()) { it.day }
            return MonthNumbers(dreams.size, nights.size, (forgotten.map { it.day } - nights).distinct().size)
        }
    }
}

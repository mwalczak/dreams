package com.mwalczak.dreams.data

import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth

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
    fun on(day: LocalDate) = chronicle.filter { it.day == day }

    /** The last dream that has something to read. */
    val latestDream get() = chronicle.firstOrNull { it.kind == EntryKind.Dream }

    /** Dreams on which the user has something to decide. */
    val toDecide get() = chronicle.filter { it.id in proposals.byDream || it.id in conflicts }

    fun notesOf(dreamId: String, kind: NoteKind) = notesByDream[dreamId].orEmpty().filter { it.kind == kind }.sortedBy { it.stamp.createdAt }
    fun feelingsOf(dreamId: String, phase: Phase) = feelingsByDream[dreamId].orEmpty().filter { it.phase == phase }.sortedBy { it.position }
    fun feelingsOf(checkIn: CheckIn) = feelings.filter { it.checkInId == checkIn.id }.sortedBy { it.position }
    fun elementsOf(dreamId: String) = elementsByDream[dreamId].orEmpty().sortedWith(compareBy({ it.kind }, { it.name }))

    fun reflectionsOn(day: LocalDate) = notes.filter { it.kind == NoteKind.Reflection && it.dreamId == null && it.day == day }.sortedBy { it.stamp.createdAt }
    fun checkInOn(day: LocalDate) = checkIns.filter { it.day == day }.maxByOrNull { it.stamp.createdAt }

    /** The newest first, as meanings change. */
    fun meaningsOf(elementId: String) = notes.filter { it.kind == NoteKind.Meaning && it.elementId == elementId }.sortedByDescending { it.stamp.createdAt }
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
                (words.isEmpty() || plain(textOf(dream)).let { text -> words.all { it in text } })
        }
    }

    /** All that can be searched for in a dream. */
    private fun textOf(dream: Dream) = buildList {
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
) {
    val byDream: Map<String, Int> = (notes.mapNotNull { it.dreamId } + feelings.mapNotNull { it.dreamId } + occurrences.map { it.dreamId }).groupingBy { it }.eachCount()

    fun of(dreamId: String) = Proposals(notes.filter { it.dreamId == dreamId }, feelings.filter { it.dreamId == dreamId }, occurrences.filter { it.dreamId == dreamId }, elements)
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

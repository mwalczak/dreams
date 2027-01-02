package com.mwalczak.dreams.data

import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
data class FeelingDraft(val name: String, val intensity: Intensity? = null)

@Serializable
data class ElementDraft(val kind: ElementKind, val name: String)

/** What the form edits. Kept as text while the app is in the background, so a dream half written is not lost. */
@Serializable
data class DreamDraft(
    val id: String? = null,
    val kind: EntryKind = EntryKind.Dream,
    val recall: Recall? = null,
    val day: String,
    val dayCertain: Boolean = true,
    val title: String = "",
    val original: String = "",
    val during: List<FeelingDraft> = emptyList(),
    val after: List<FeelingDraft> = emptyList(),
    val elements: List<ElementDraft> = emptyList(),
) {
    /** Only the dream itself is needed; everything else can wait. */
    val ready get() = kind == EntryKind.NotRemembered || original.isNotBlank()

    companion object {
        fun of(journal: Journal, dream: Dream) = DreamDraft(
            dream.id, dream.kind, dream.recall, dream.day.toString(), dream.dayCertain, dream.title.orEmpty(), dream.original,
            journal.feelingsOf(dream.id, Phase.During).map { FeelingDraft(it.name, it.intensity) },
            journal.feelingsOf(dream.id, Phase.After).map { FeelingDraft(it.name, it.intensity) },
            journal.elementsOf(dream.id).map { ElementDraft(it.kind, it.name) },
        )
    }
}

@Serializable
data class RitualDraft(
    val id: String? = null,
    val name: String = "",
    val about: String = "",
    val intention: String = "",
    val status: RitualStatus = RitualStatus.Planned,
    val prepared: String? = null,
    val performed: String? = null,
    val feelings: List<FeelingDraft> = emptyList(),
    val elements: List<ElementDraft> = emptyList(),
    val dreams: Set<String> = emptySet(),
) {
    companion object {
        fun of(journal: Journal, ritual: Ritual) = RitualDraft(
            ritual.id, ritual.name, ritual.about, ritual.intention, ritual.status, ritual.prepared?.toString(), ritual.performed?.toString(),
            journal.feelingsAbout(ritual.id).map { FeelingDraft(it.name, it.intensity) }, journal.elementsTied(ritual.id).map { ElementDraft(it.kind, it.name) },
            journal.dreamsTied(ritual.id).mapTo(LinkedHashSet()) { it.id },
        )
    }
}

@Serializable
data class SynchronicityDraft(
    val id: String? = null,
    val title: String = "",
    val text: String = "",
    val foreseen: String? = null,
    val happened: String? = null,
    val elements: List<ElementDraft> = emptyList(),
    val dreams: Set<String> = emptySet(),
    val rituals: Set<String> = emptySet(),
) {
    companion object {
        fun of(journal: Journal, one: Synchronicity) = SynchronicityDraft(
            one.id, one.title.orEmpty(), one.text, one.foreseen?.toString(), one.happened?.toString(), journal.elementsTied(one.id).map { ElementDraft(it.kind, it.name) },
            journal.dreamsTied(one.id).mapTo(LinkedHashSet()) { it.id }, journal.ritualsTied(one.id).mapTo(LinkedHashSet()) { it.id },
        )
    }
}

@Serializable
data class InsightDraft(
    val id: String? = null,
    val text: String = "",
    val context: String = "",
    val day: String? = null,
    val dayCertain: Boolean = true,
    val dreams: Set<String> = emptySet(),
) {
    companion object {
        fun of(journal: Journal, one: Insight) =
            InsightDraft(one.id, one.text, one.context, one.day?.toString(), one.dayCertain, journal.dreamsTied(one.id).mapTo(LinkedHashSet()) { it.id })
    }
}

/** For a name or a title: one line, not longer than the server takes. */
private fun named(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(150)

/** The only way to change the journal. Everything is saved on the phone first; [Sync] sends it later. */
class JournalStore(private val dao: JournalDao, changes: Flow<Any>, scope: CoroutineScope, private val clock: Clock = Clock.systemDefaultZone()) {
    /** Null until it is read. */
    val journal: StateFlow<Journal?> = changes.map { dao.journal() }.stateIn(scope, SharingStarted.Eagerly, null)
    /** One change at a time, as each starts from what is saved. */
    private val writing = Mutex()

    private fun now() = clock.instant()

    /** As it is saved now, also when no screen is open. */
    suspend fun read(): Journal = dao.journal()

    /** Lets [Sync] change the tables while nothing is being written here. */
    suspend fun <T> exclusively(block: suspend () -> T): T = writing.withLock { block() }

    /** Returns the id of the dream. The original text of a saved dream stays as it was, whatever the draft says. */
    suspend fun save(draft: DreamDraft): String = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val old = draft.id?.let { saved.dream(it) }
        val remembered = draft.kind == EntryKind.Dream
        val id = old?.id ?: newId()
        val dream = Dream(
            id, draft.kind, draft.recall.takeIf { remembered }, LocalDate.parse(draft.day), draft.dayCertain,
            draft.title.trim().ifEmpty { null },
            old?.original?.ifEmpty { null } ?: draft.original.takeIf { remembered }.orEmpty(),
            old?.stamp?.changed(now) ?: Stamp(now),
        )
        // What doesn't fit an entry without a dream isn't kept with it.
        val during = draft.during.takeIf { remembered }.orEmpty()
        val (fresh, wanted) = elements(saved, draft.elements.takeIf { remembered }.orEmpty())
        val present = saved.occurrences.filter { it.dreamId == id }
        val occurrences = present.filter { it.elementId !in wanted }.map { it.copy(stamp = it.stamp.deleted(now)) } +
            (wanted - present.map { it.elementId }.toSet()).map { Occurrence(newId(), id, it, Stamp(now)) }

        dao.save(Everything(
            dreams = listOf(dream), elements = fresh, occurrences = occurrences,
            feelings = feelings(saved.feelingsOf(id, Phase.During), during) { Feeling(newId(), id, null, Phase.During, it.name, stamp = Stamp(now)) } +
                feelings(saved.feelingsOf(id, Phase.After), draft.after) { Feeling(newId(), id, null, Phase.After, it.name, stamp = Stamp(now)) },
        ))
        id
    }

    /** The ids of these elements, and those of them that are new. */
    private fun elements(saved: Journal, drafts: List<ElementDraft>): Pair<List<Element>, List<String>> {
        val chosen = drafts.map { it.copy(name = it.name.trim()) }.filter { it.name.isNotEmpty() }.distinctBy { it.kind to plain(it.name) }
        val known = (saved.proposals.elements + saved.elements).associateBy { it.kind to plain(it.name) }
        val fresh = chosen.filter { (it.kind to plain(it.name)) !in known }.map { Element(newId(), it.kind, it.name, Stamp(now())) }
        val elements = known + fresh.associateBy { it.kind to plain(it.name) }
        return fresh to chosen.map { elements.getValue(it.kind to plain(it.name)).id }
    }

    /** What to save so that a ritual or a synchronicity is connected with just these. */
    private fun ties(saved: Journal, id: String, wanted: Set<String>): List<Tie> {
        val now = now()
        val present = saved.ties.filter { it.aboutId == id }
        return present.filter { it.otherId !in wanted }.map { it.copy(stamp = it.stamp.deleted(now)) } +
            (wanted - present.mapTo(HashSet()) { it.otherId }).map { Tie(newId(), id, it, Stamp(now)) }
    }

    suspend fun save(draft: RitualDraft): String = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val old = draft.id?.let(saved::ritual)
        val id = old?.id ?: newId()
        val (fresh, elements) = elements(saved, draft.elements)
        dao.save(Everything(
            rituals = listOf(Ritual(
                id, named(draft.name), draft.about.trim(), draft.intention.trim(), draft.status, draft.prepared?.let(LocalDate::parse), draft.performed?.let(LocalDate::parse),
                old?.stamp?.changed(now) ?: Stamp(now),
            )),
            elements = fresh, ties = ties(saved, id, draft.dreams + elements),
            feelings = feelings(saved.feelingsAbout(id), draft.feelings) { Feeling(newId(), null, null, Phase.Awake, it.name, stamp = Stamp(now), aboutId = id) },
        ))
        id
    }

    suspend fun save(draft: SynchronicityDraft): String = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val old = draft.id?.let(saved::synchronicity)
        val id = old?.id ?: newId()
        val (fresh, elements) = elements(saved, draft.elements)
        dao.save(Everything(
            synchronicities = listOf(Synchronicity(
                id, named(draft.title).ifEmpty { null }, draft.text.trim(), draft.foreseen?.let(LocalDate::parse), draft.happened?.let(LocalDate::parse), old?.stamp?.changed(now) ?: Stamp(now),
            )),
            elements = fresh, ties = ties(saved, id, draft.dreams + draft.rituals + elements),
        ))
        id
    }

    /** Saving one that the agent proposed accepts it. */
    suspend fun save(draft: InsightDraft): String = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val old = draft.id?.let(saved::insight)
        val id = old?.id ?: newId()
        dao.save(Everything(
            insights = listOf(Insight(
                id, draft.text.trim(), draft.context.trim(), draft.day?.let(LocalDate::parse), draft.dayCertain || draft.day == null, old?.origin,
                old?.stamp?.changed(now) ?: Stamp(now), proposed = false,
            )),
            ties = ties(saved, id, draft.dreams),
        ))
        id
    }

    /** A ritual, a synchronicity or an insight, with all that is about it. */
    suspend fun deleteAbout(id: String) = writing.withLock {
        val saved = dao.journal()
        val now = now()
        dao.save(Everything(
            rituals = saved.rituals.filter { it.id == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
            synchronicities = saved.synchronicities.filter { it.id == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
            insights = listOfNotNull(saved.insight(id)).map { it.copy(stamp = it.stamp.deleted(now)) },
            notes = (saved.notes + saved.proposals.notes).filter { it.aboutId == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
            feelings = saved.feelings.filter { it.aboutId == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
            ties = saved.ties.filter { it.aboutId == id || it.otherId == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
            photos = saved.photos.filter { it.aboutId == id }.map { it.copy(stamp = it.stamp.deleted(now)) },
        ))
    }

    suspend fun addPhoto(aboutId: String, jpeg: ByteArray) = writing.withLock {
        val photo = Photo(newId(), aboutId, Stamp(now()))
        dao.savePhoto(photo, PhotoContent(photo.id, jpeg, sent = false))
    }

    suspend fun deletePhoto(id: String) = writing.withLock {
        dao.save(Everything(photos = dao.journal().photos.filter { it.id == id }.map { it.copy(stamp = it.stamp.deleted(now())) }))
    }

    /** Null until it comes from the server. */
    suspend fun photo(id: String): ByteArray? = dao.content(id)?.data

    /** What to save so that there are just these feelings instead of [all]; the ones that stay keep their ids. */
    private fun feelings(all: List<Feeling>, drafts: List<FeelingDraft>, new: (FeelingDraft) -> Feeling): List<Feeling> {
        val now = now()
        val present = all.associateBy { it.name }
        val names = drafts.map { it.name }.toSet()
        val kept = drafts.mapIndexedNotNull { i, draft ->
            val old = present[draft.name] ?: return@mapIndexedNotNull new(draft).copy(intensity = draft.intensity, position = i)
            old.copy(intensity = draft.intensity, position = i, stamp = old.stamp.changed(now)).takeIf { old.intensity != draft.intensity || old.position != i }
        }
        return kept + present.values.filter { it.name !in names }.map { it.copy(stamp = it.stamp.deleted(now)) }
    }

    suspend fun delete(dreamId: String) = writing.withLock {
        val saved = dao.journal()
        val proposed = saved.proposals.of(dreamId)
        val now = now()
        fun Stamp.gone() = deleted(now)
        dao.settle(dreamId, Everything(
            // Deleting ends a conflict too: the version seen on the server goes with it.
            dreams = saved.dreams.filter { it.id == dreamId }.map { it.copy(stamp = it.stamp.gone().copy(revision = saved.conflicts[dreamId]?.stamp?.revision ?: it.stamp.revision)) },
            notes = (saved.notes.filter { it.dreamId == dreamId } + proposed.notes).map { it.copy(stamp = it.stamp.gone()) },
            feelings = (saved.feelings.filter { it.dreamId == dreamId } + proposed.feelings).map { it.copy(stamp = it.stamp.gone()) },
            elements = abandoned(saved, proposed.occurrences).map { it.copy(stamp = it.stamp.gone()) },
            occurrences = (saved.occurrences.filter { it.dreamId == dreamId } + proposed.occurrences).map { it.copy(stamp = it.stamp.gone()) },
            links = (saved.links + saved.proposals.links).filter { it.dreamId == dreamId || it.otherId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
            ties = saved.ties.filter { it.otherId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
        ))
    }

    /** Elements that nothing needs once these proposals are gone. */
    private fun abandoned(saved: Journal, gone: List<Occurrence>): List<Element> {
        val left = (saved.proposals.occurrences - gone.toSet()).map { it.elementId }.toSet()
        val ids = gone.map { it.elementId }.toSet() - left
        return saved.proposals.elements.filter { it.id in ids }
    }

    /**
     * Makes the user's own what their agent proposed, with the texts of [edited] in place of the agent's. What they have already is
     * not doubled. Ids of other records do nothing.
     */
    suspend fun accept(ids: Set<String>, edited: Map<String, String> = emptyMap()) = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val seen = HashSet<Any>()
        fun textOf(id: String, proposed: String) = edited[id]?.trim()?.ifEmpty { null } ?: proposed
        val (titles, notes) = saved.proposals.notes.filter { it.id in ids }.partition { it.kind == NoteKind.Title }
        val titled = titles.associateBy { it.dreamId }

        // Another name is another element, which may be there already.
        val renamed = saved.proposals.occurrences.filter { it.id in ids && it.id in edited }
        val elementOf = (saved.elements + saved.proposals.elements).associateBy { it.id }
        val fresh = mutableListOf<Element>()
        val occurrences = saved.proposals.occurrences.filter { it.id in ids }.map { seenIn ->
            val element = elementOf[seenIn.elementId] ?: return@map seenIn
            val name = if (seenIn.id in edited) named(textOf(seenIn.id, element.name)) else element.name
            val same = if (name == element.name) element else (saved.elements + saved.proposals.elements + fresh).find { it.kind == element.kind && plain(it.name) == plain(name) }
            seenIn.copy(elementId = (same ?: Element(newId(), element.kind, name, Stamp(now)).also(fresh::add)).id)
        }
        dao.save(Everything(
            // One title is enough, so the others that were proposed go.
            dreams = titled.mapNotNull { (id, note) -> saved.dream(id.orEmpty())?.let { it.copy(title = named(textOf(note.id, note.text)), stamp = it.stamp.changed(now)) } },
            notes = notes.map { it.copy(text = textOf(it.id, it.text), proposed = false, stamp = it.stamp.changed(now)) } +
                saved.proposals.notes.filter { it.kind == NoteKind.Title && it.dreamId in titled }.map { it.copy(stamp = it.stamp.deleted(now)) },
            feelings = saved.proposals.feelings.filter { it.id in ids }.mapIndexed { i, one ->
                val feeling = one.copy(name = if (one.id in edited) named(textOf(one.id, one.name)).lowercase() else one.name)
                val present = saved.feelingsOf(feeling.dreamId.orEmpty(), feeling.phase)
                if (present.any { own -> own.name == feeling.name } || !seen.add(Triple(feeling.dreamId, feeling.phase, feeling.name))) one.copy(stamp = one.stamp.deleted(now))
                else feeling.copy(proposed = false, position = (present.maxOfOrNull { own -> own.position } ?: -1) + 1 + i, stamp = feeling.stamp.changed(now))
            },
            elements = fresh + abandoned(saved, renamed.filter { old -> occurrences.none { it.elementId == old.elementId } }).map { it.copy(stamp = it.stamp.deleted(now)) },
            occurrences = occurrences.map {
                if (saved.occurrences.any { own -> own.dreamId == it.dreamId && own.elementId == it.elementId } || !seen.add(it.dreamId to it.elementId)) it.copy(stamp = it.stamp.deleted(now))
                else it.copy(proposed = false, stamp = it.stamp.changed(now))
            },
            links = saved.proposals.links.filter { it.id in ids }.map {
                if (saved.linked(it.dreamId).any { own -> own.id == it.otherId } || !seen.add(setOf(it.dreamId, it.otherId))) it.copy(stamp = it.stamp.deleted(now))
                else it.copy(why = it.why?.let { why -> textOf(it.id, why) }, proposed = false, stamp = it.stamp.changed(now))
            },
            insights = saved.proposals.insights.filter { it.id in ids }.map { it.copy(text = textOf(it.id, it.text), proposed = false, stamp = it.stamp.changed(now)) },
        ))
    }

    suspend fun reject(ids: Set<String>) = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val occurrences = saved.proposals.occurrences.filter { it.id in ids }
        val insights = saved.proposals.insights.filter { it.id in ids }
        dao.save(Everything(
            // What is about an insight goes with it.
            insights = insights.map { it.copy(stamp = it.stamp.deleted(now)) },
            ties = saved.ties.filter { tie -> insights.any { it.id == tie.aboutId } }.map { it.copy(stamp = it.stamp.deleted(now)) },
            notes = saved.proposals.notes.filter { note -> note.id in ids || insights.any { it.id == note.aboutId } }.map { it.copy(stamp = it.stamp.deleted(now)) },
            feelings = saved.proposals.feelings.filter { it.id in ids }.map { it.copy(stamp = it.stamp.deleted(now)) },
            elements = abandoned(saved, occurrences).map { it.copy(stamp = it.stamp.deleted(now)) },
            occurrences = occurrences.map { it.copy(stamp = it.stamp.deleted(now)) },
            links = saved.proposals.links.filter { it.id in ids }.map { it.copy(stamp = it.stamp.deleted(now)) },
        ))
    }

    /**
     * Ends a conflict with the version of this phone or the server's. The server keeps the original text it has, so if this
     * phone has another one, it stays beside it as an edited version, whatever the choice. It is as old as the dream, so a later correction goes first.
     */
    suspend fun settle(dreamId: String, mine: Boolean) = writing.withLock {
        val saved = dao.journal()
        val own = saved.dream(dreamId) ?: return@withLock
        val other = saved.conflicts[dreamId] ?: return@withLock
        val now = now()
        val original = other.original.ifEmpty { own.original }
        val dream = if (mine) own.copy(kind = if (original.isEmpty()) own.kind else EntryKind.Dream, original = original, stamp = own.stamp.changed(now).copy(revision = other.stamp.revision))
        else if (original == other.original) other
        else other.copy(kind = own.kind, recall = own.recall, original = original, stamp = other.stamp.changed(now))
        val beside = own.original.takeIf { it.isNotEmpty() && it != original }
            ?.let { Note(newId(), NoteKind.Edited, dreamId, day = LocalDate.now(clock), text = it, stamp = Stamp(now).copy(createdAt = own.stamp.createdAt)) }
        dao.settle(dreamId, Everything(dreams = listOf(dream), notes = listOfNotNull(beside)))
    }

    suspend fun addNote(kind: NoteKind, text: String, dreamId: String? = null, elementId: String? = null, origin: Origin? = null, aboutId: String? = null, day: LocalDate? = null) = writing.withLock {
        dao.save(Everything(notes = listOf(Note(newId(), kind, dreamId, elementId, origin, day ?: LocalDate.now(clock), text.trim(), Stamp(now()), aboutId = aboutId))))
    }

    suspend fun checkIn(mood: Mood?, feelings: List<FeelingDraft>) = writing.withLock {
        val stamp = Stamp(now())
        val checkIn = CheckIn(newId(), LocalDate.now(clock), mood, stamp)
        dao.save(Everything(checkIns = listOf(checkIn), feelings = feelings.mapIndexed { i, it -> Feeling(newId(), null, checkIn.id, Phase.Awake, it.name, it.intensity, i, stamp) }))
    }

    suspend fun link(dreamId: String, otherId: String) = writing.withLock {
        if (dreamId != otherId && dao.journal().linked(dreamId).none { it.id == otherId }) dao.save(Everything(links = listOf(DreamLink(newId(), dreamId, otherId, Stamp(now())))))
    }

    /** Fills a new journal with invented dreams. */
    suspend fun startWith(sample: Everything) = writing.withLock { if (dao.everWritten() == 0 && dao.syncPoint() == null) dao.save(sample) }
}

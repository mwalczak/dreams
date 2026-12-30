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

/** The only way to change the journal. Everything is saved on the phone first; [Sync] sends it later. */
class JournalStore(private val dao: JournalDao, changes: Flow<Any>, scope: CoroutineScope, private val clock: Clock = Clock.systemDefaultZone()) {
    /** Null until it is read. */
    val journal: StateFlow<Journal?> = changes.map { dao.journal() }.stateIn(scope, SharingStarted.Eagerly, null)
    /** One change at a time, as each starts from what is saved. */
    private val writing = Mutex()

    private fun now() = clock.instant()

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
        val chosen = draft.elements.takeIf { remembered }.orEmpty().map { it.copy(name = it.name.trim()) }.filter { it.name.isNotEmpty() }.distinctBy { it.kind to plain(it.name) }

        val known = (saved.proposals.elements + saved.elements).associateBy { it.kind to plain(it.name) }
        val fresh = chosen.filter { (it.kind to plain(it.name)) !in known }.map { Element(newId(), it.kind, it.name, Stamp(now)) }
        val elements = known + fresh.associateBy { it.kind to plain(it.name) }
        val wanted = chosen.map { elements.getValue(it.kind to plain(it.name)).id }
        val present = saved.occurrences.filter { it.dreamId == id }
        val occurrences = present.filter { it.elementId !in wanted }.map { it.copy(stamp = it.stamp.deleted(now)) } +
            (wanted - present.map { it.elementId }.toSet()).map { Occurrence(newId(), id, it, Stamp(now)) }

        dao.save(Everything(
            dreams = listOf(dream), elements = fresh, occurrences = occurrences,
            feelings = feelings(saved, id, Phase.During, during) + feelings(saved, id, Phase.After, draft.after),
        ))
        id
    }

    /** What to save so that a dream has just these feelings; the ones that stay keep their ids. */
    private fun feelings(saved: Journal, dreamId: String, phase: Phase, drafts: List<FeelingDraft>): List<Feeling> {
        val now = now()
        val present = saved.feelingsOf(dreamId, phase).associateBy { it.name }
        val names = drafts.map { it.name }.toSet()
        val kept = drafts.mapIndexedNotNull { i, draft ->
            val old = present[draft.name] ?: return@mapIndexedNotNull Feeling(newId(), dreamId, null, phase, draft.name, draft.intensity, i, Stamp(now))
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
            links = saved.links.filter { it.dreamId == dreamId || it.otherId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
        ))
    }

    /** Elements that nothing needs once these proposals are gone. */
    private fun abandoned(saved: Journal, gone: List<Occurrence>): List<Element> {
        val left = (saved.proposals.occurrences - gone.toSet()).map { it.elementId }.toSet()
        val ids = gone.map { it.elementId }.toSet() - left
        return saved.proposals.elements.filter { it.id in ids }
    }

    /** Makes the user's own what their agent proposed; what they have already is not doubled. Ids of other records do nothing. */
    suspend fun accept(ids: Set<String>) = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val seen = HashSet<Any>()
        dao.save(Everything(
            notes = saved.proposals.notes.filter { it.id in ids }.map { it.copy(proposed = false, stamp = it.stamp.changed(now)) },
            feelings = saved.proposals.feelings.filter { it.id in ids }.mapIndexed { i, it ->
                val present = saved.feelingsOf(it.dreamId.orEmpty(), it.phase)
                if (present.any { own -> own.name == it.name } || !seen.add(Triple(it.dreamId, it.phase, it.name))) it.copy(stamp = it.stamp.deleted(now))
                else it.copy(proposed = false, position = (present.maxOfOrNull { own -> own.position } ?: -1) + 1 + i, stamp = it.stamp.changed(now))
            },
            occurrences = saved.proposals.occurrences.filter { it.id in ids }.map {
                if (saved.occurrences.any { own -> own.dreamId == it.dreamId && own.elementId == it.elementId } || !seen.add(it.dreamId to it.elementId)) it.copy(stamp = it.stamp.deleted(now))
                else it.copy(proposed = false, stamp = it.stamp.changed(now))
            },
        ))
    }

    suspend fun reject(ids: Set<String>) = writing.withLock {
        val saved = dao.journal()
        val now = now()
        val occurrences = saved.proposals.occurrences.filter { it.id in ids }
        dao.save(Everything(
            notes = saved.proposals.notes.filter { it.id in ids }.map { it.copy(stamp = it.stamp.deleted(now)) },
            feelings = saved.proposals.feelings.filter { it.id in ids }.map { it.copy(stamp = it.stamp.deleted(now)) },
            elements = abandoned(saved, occurrences).map { it.copy(stamp = it.stamp.deleted(now)) },
            occurrences = occurrences.map { it.copy(stamp = it.stamp.deleted(now)) },
        ))
    }

    /**
     * Ends a conflict with the version of this phone or the server's. The server keeps the original text it has, so if this
     * phone has another one, it stays beside it as an edited version, whatever the choice.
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
            ?.let { Note(newId(), NoteKind.Edited, dreamId, day = LocalDate.now(clock), text = it, stamp = Stamp(now)) }
        dao.settle(dreamId, Everything(dreams = listOf(dream), notes = listOfNotNull(beside)))
    }

    suspend fun addNote(kind: NoteKind, text: String, dreamId: String? = null, elementId: String? = null, origin: Origin? = null) = writing.withLock {
        dao.save(Everything(notes = listOf(Note(newId(), kind, dreamId, elementId, origin, LocalDate.now(clock), text.trim(), Stamp(now())))))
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

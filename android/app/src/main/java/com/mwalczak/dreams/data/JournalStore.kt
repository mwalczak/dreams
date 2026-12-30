package com.mwalczak.dreams.data

import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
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

/** The only way to change the journal. Everything is saved on the phone first; sending it anywhere will be a separate step. */
class JournalStore(private val dao: JournalDao, changes: kotlinx.coroutines.flow.Flow<Any>, scope: CoroutineScope, private val clock: Clock = Clock.systemDefaultZone()) {
    /** Null until it is read. */
    val journal: StateFlow<Journal?> = changes.map { dao.journal() }.stateIn(scope, SharingStarted.Eagerly, null)
    /** One change at a time, as each starts from what is saved. */
    private val writing = Mutex()

    private fun now() = clock.instant()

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

        val known = saved.elements.associateBy { it.kind to plain(it.name) }
        val fresh = chosen.filter { (it.kind to plain(it.name)) !in known }.map { Element(newId(), it.kind, it.name, Stamp(now)) }
        val elements = known + fresh.associateBy { it.kind to plain(it.name) }
        val wanted = chosen.map { elements.getValue(it.kind to plain(it.name)).id }
        val present = saved.occurrences.filter { it.dreamId == id }
        val occurrences = present.filter { it.elementId !in wanted }.map { it.copy(stamp = it.stamp.deleted(now)) } +
            (wanted - present.map { it.elementId }.toSet()).map { Occurrence(newId(), id, it, Stamp(now)) }

        dao.save(Journal(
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
        val now = now()
        fun Stamp.gone() = deleted(now)
        dao.save(Journal(
            dreams = saved.dreams.filter { it.id == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
            notes = saved.notes.filter { it.dreamId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
            feelings = saved.feelings.filter { it.dreamId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
            occurrences = saved.occurrences.filter { it.dreamId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
            links = saved.links.filter { it.dreamId == dreamId || it.otherId == dreamId }.map { it.copy(stamp = it.stamp.gone()) },
        ))
    }

    suspend fun addNote(kind: NoteKind, text: String, dreamId: String? = null, elementId: String? = null, origin: Origin? = null) = writing.withLock {
        dao.save(Journal(notes = listOf(Note(newId(), kind, dreamId, elementId, origin, LocalDate.now(clock), text.trim(), Stamp(now())))))
    }

    suspend fun checkIn(mood: Mood?, feelings: List<FeelingDraft>) = writing.withLock {
        val stamp = Stamp(now())
        val checkIn = CheckIn(newId(), LocalDate.now(clock), mood, stamp)
        dao.save(Journal(checkIns = listOf(checkIn), feelings = feelings.mapIndexed { i, it -> Feeling(newId(), null, checkIn.id, Phase.Awake, it.name, it.intensity, i, stamp) }))
    }

    suspend fun link(dreamId: String, otherId: String) = writing.withLock {
        if (dreamId != otherId && dao.journal().linked(dreamId).none { it.id == otherId }) dao.save(Journal(links = listOf(DreamLink(newId(), dreamId, otherId, Stamp(now())))))
    }

    /** Fills a new journal with invented dreams. */
    suspend fun startWith(sample: Journal) = writing.withLock { if (dao.everWritten() == 0) dao.save(sample) }
}

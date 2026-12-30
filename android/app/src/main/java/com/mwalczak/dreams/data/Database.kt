package com.mwalczak.dreams.data

import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

class Converters {
    @TypeConverter fun day(value: LocalDate?): String? = value?.toString()
    @TypeConverter fun toDay(value: String?): LocalDate? = value?.let(LocalDate::parse)
    @TypeConverter fun instant(value: Instant?): Long? = value?.toEpochMilli()
    @TypeConverter fun toInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)
}

@Dao
interface JournalDao {
    @Query("SELECT * FROM dreams") suspend fun dreams(): List<Dream>
    @Query("SELECT * FROM notes") suspend fun notes(): List<Note>
    @Query("SELECT * FROM feelings") suspend fun feelings(): List<Feeling>
    @Query("SELECT * FROM check_ins") suspend fun checkIns(): List<CheckIn>
    @Query("SELECT * FROM elements") suspend fun elements(): List<Element>
    @Query("SELECT * FROM occurrences") suspend fun occurrences(): List<Occurrence>
    @Query("SELECT * FROM links") suspend fun links(): List<DreamLink>
    @Query("SELECT * FROM conflicts") suspend fun conflicts(): List<Conflict>
    @Query("SELECT * FROM sync") suspend fun syncPoint(): SyncPoint?

    /** All records, also deleted ones. In one transaction, so that no screen sees half of a change. */
    @Transaction
    suspend fun everything() = Everything(dreams(), notes(), feelings(), checkIns(), elements(), occurrences(), links())

    @Transaction
    suspend fun journal() = everything().journal(conflicts())

    /** Also counts deleted ones: an emptied journal is not a new one. */
    @Query("SELECT count(*) FROM dreams") suspend fun everWritten(): Int

    /** How many records the server doesn't have yet. Dreams waiting for the user's choice aren't sent before it. */
    @Query(
        "SELECT (SELECT count(*) FROM dreams WHERE pending AND id NOT IN (SELECT id FROM conflicts)) + (SELECT count(*) FROM notes WHERE pending) + " +
            "(SELECT count(*) FROM feelings WHERE pending) + (SELECT count(*) FROM check_ins WHERE pending) + (SELECT count(*) FROM elements WHERE pending) + " +
            "(SELECT count(*) FROM occurrences WHERE pending) + (SELECT count(*) FROM links WHERE pending)",
    )
    suspend fun waiting(): Int

    @Upsert suspend fun saveDreams(all: List<Dream>)
    @Upsert suspend fun saveNotes(all: List<Note>)
    @Upsert suspend fun saveFeelings(all: List<Feeling>)
    @Upsert suspend fun saveCheckIns(all: List<CheckIn>)
    @Upsert suspend fun saveElements(all: List<Element>)
    @Upsert suspend fun saveOccurrences(all: List<Occurrence>)
    @Upsert suspend fun saveLinks(all: List<DreamLink>)
    @Upsert suspend fun saveConflict(conflict: Conflict)
    @Upsert suspend fun savePoint(point: SyncPoint)
    @Query("DELETE FROM conflicts WHERE id = :id") suspend fun settle(id: String)

    suspend fun drop(record: Record) = when (record) {
        is Dream -> dropDream(record.id)
        is Note -> dropNote(record.id)
        is Feeling -> dropFeeling(record.id)
        is CheckIn -> dropCheckIn(record.id)
        is Element -> dropElement(record.id)
        is Occurrence -> dropOccurrence(record.id)
        is DreamLink -> dropLink(record.id)
    }

    @Query("DELETE FROM dreams WHERE id = :id") suspend fun dropDream(id: String)
    @Query("DELETE FROM notes WHERE id = :id") suspend fun dropNote(id: String)
    @Query("DELETE FROM feelings WHERE id = :id") suspend fun dropFeeling(id: String)
    @Query("DELETE FROM check_ins WHERE id = :id") suspend fun dropCheckIn(id: String)
    @Query("DELETE FROM elements WHERE id = :id") suspend fun dropElement(id: String)
    @Query("DELETE FROM occurrences WHERE id = :id") suspend fun dropOccurrence(id: String)
    @Query("DELETE FROM links WHERE id = :id") suspend fun dropLink(id: String)

    /** All records of [part] at once or none. */
    @Transaction
    suspend fun save(part: Everything) {
        saveDreams(part.dreams)
        saveNotes(part.notes)
        saveFeelings(part.feelings)
        saveCheckIns(part.checkIns)
        saveElements(part.elements)
        saveOccurrences(part.occurrences)
        saveLinks(part.links)
    }

    @Transaction
    suspend fun settle(id: String, with: Everything) {
        settle(id)
        save(with)
    }
}

/** The records as they are in the tables. */
data class Everything(
    val dreams: List<Dream> = emptyList(),
    val notes: List<Note> = emptyList(),
    val feelings: List<Feeling> = emptyList(),
    val checkIns: List<CheckIn> = emptyList(),
    val elements: List<Element> = emptyList(),
    val occurrences: List<Occurrence> = emptyList(),
    val links: List<DreamLink> = emptyList(),
) {
    val all: List<Record> get() = dreams + notes + feelings + checkIns + elements + occurrences + links

    /** What the screens read: without the deleted ones, those about a dream that is gone, and with the proposals apart. */
    fun journal(conflicts: List<Conflict> = emptyList()): Journal {
        val dreams = dreams.filter { it.stamp.deletedAt == null }
        val ids = dreams.mapTo(HashSet()) { it.id }
        fun there(dreamId: String?) = dreamId == null || dreamId in ids
        val notes = notes.filter { it.stamp.deletedAt == null && there(it.dreamId) }
        val feelings = feelings.filter { it.stamp.deletedAt == null && there(it.dreamId) }
        val occurrences = occurrences.filter { it.stamp.deletedAt == null && there(it.dreamId) }
        // An element known only from a proposal waits with it.
        val confirmed = occurrences.filter { !it.proposed }.mapTo(HashSet()) { it.elementId } + notes.mapNotNull { it.elementId }
        val onlyProposed = occurrences.filter { it.proposed }.mapTo(HashSet()) { it.elementId } - confirmed
        val (waiting, elements) = elements.filter { it.stamp.deletedAt == null }.partition { it.id in onlyProposed }
        return Journal(
            dreams, notes.filter { !it.proposed }, feelings.filter { !it.proposed }, checkIns.filter { it.stamp.deletedAt == null }, elements,
            occurrences.filter { !it.proposed }, links.filter { it.stamp.deletedAt == null && there(it.dreamId) && there(it.otherId) },
            Proposals(notes.filter { it.proposed }, feelings.filter { it.proposed }, occurrences.filter { it.proposed }, waiting),
            conflicts.filter { it.id in ids }.associate { it.id to dreamOf(it) },
        )
    }

    companion object {
        fun of(records: List<Record>) = Everything(
            records.filterIsInstance<Dream>(), records.filterIsInstance<Note>(), records.filterIsInstance<Feeling>(), records.filterIsInstance<CheckIn>(),
            records.filterIsInstance<Element>(), records.filterIsInstance<Occurrence>(), records.filterIsInstance<DreamLink>(),
        )
    }
}

@Database(
    entities = [
        Dream::class, Note::class, Feeling::class, CheckIn::class, Element::class, Occurrence::class, DreamLink::class, SyncPoint::class, Conflict::class,
    ],
    version = 2,
    autoMigrations = [AutoMigration(1, 2)],
)
@TypeConverters(Converters::class)
abstract class JournalDatabase : RoomDatabase() {
    abstract fun journal(): JournalDao

    /** Tells about every change of the journal, and once at the start. */
    fun changes(): Flow<Any> = invalidationTracker.createFlow("dreams", "notes", "feelings", "check_ins", "elements", "occurrences", "links", "conflicts")
}

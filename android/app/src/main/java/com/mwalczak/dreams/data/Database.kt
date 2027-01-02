package com.mwalczak.dreams.data

import androidx.room.AutoMigration
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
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
    @Query("SELECT * FROM rituals") suspend fun rituals(): List<Ritual>
    @Query("SELECT * FROM synchronicities") suspend fun synchronicities(): List<Synchronicity>
    @Query("SELECT * FROM connections") suspend fun ties(): List<Tie>
    @Query("SELECT * FROM photos") suspend fun photos(): List<Photo>
    @Query("SELECT * FROM insights") suspend fun insights(): List<Insight>
    @Query("SELECT * FROM element_links") suspend fun elementLinks(): List<ElementLink>
    @Query("SELECT * FROM conflicts") suspend fun conflicts(): List<Conflict>
    @Query("SELECT * FROM sync") suspend fun syncPoint(): SyncPoint?

    /** All records, also deleted ones. In one transaction, so that no screen sees half of a change. */
    @Transaction
    suspend fun everything() = Everything(dreams(), notes(), feelings(), checkIns(), elements(), occurrences(), links(), rituals(), synchronicities(), ties(), photos(), insights(), elementLinks())

    @Transaction
    suspend fun journal() = everything().journal(conflicts()).copy(photosHere = photosHere().toSet())

    /** Also counts deleted ones: an emptied journal is not a new one. */
    @Query("SELECT count(*) FROM dreams") suspend fun everWritten(): Int

    /** How many records the server doesn't have yet. Dreams waiting for the user's choice aren't sent before it. */
    @Query(
        "SELECT (SELECT count(*) FROM dreams WHERE pending AND id NOT IN (SELECT id FROM conflicts)) + (SELECT count(*) FROM notes WHERE pending) + " +
            "(SELECT count(*) FROM feelings WHERE pending) + (SELECT count(*) FROM check_ins WHERE pending) + (SELECT count(*) FROM elements WHERE pending) + " +
            "(SELECT count(*) FROM occurrences WHERE pending) + (SELECT count(*) FROM links WHERE pending) + " +
            "(SELECT count(*) FROM rituals WHERE pending) + (SELECT count(*) FROM synchronicities WHERE pending) + (SELECT count(*) FROM connections WHERE pending) + " +
            "(SELECT count(*) FROM photos WHERE pending) + (SELECT count(*) FROM insights WHERE pending) + (SELECT count(*) FROM element_links WHERE pending) + (SELECT count(*) FROM photo_contents WHERE NOT sent)",
    )
    suspend fun waiting(): Int

    @Upsert suspend fun saveDreams(all: List<Dream>)
    @Upsert suspend fun saveNotes(all: List<Note>)
    @Upsert suspend fun saveFeelings(all: List<Feeling>)
    @Upsert suspend fun saveCheckIns(all: List<CheckIn>)
    @Upsert suspend fun saveElements(all: List<Element>)
    @Upsert suspend fun saveOccurrences(all: List<Occurrence>)
    @Upsert suspend fun saveLinks(all: List<DreamLink>)
    @Upsert suspend fun saveRituals(all: List<Ritual>)
    @Upsert suspend fun saveSynchronicities(all: List<Synchronicity>)
    @Upsert suspend fun saveTies(all: List<Tie>)
    @Upsert suspend fun savePhotos(all: List<Photo>)
    @Upsert suspend fun saveInsights(all: List<Insight>)
    @Upsert suspend fun saveElementLinks(all: List<ElementLink>)
    @Upsert suspend fun saveContent(content: PhotoContent)
    @Query("SELECT * FROM photo_contents WHERE id = :id") suspend fun content(id: String): PhotoContent?
    /** Those whose record the server already has. */
    @Query("SELECT c.id FROM photo_contents c JOIN photos p ON p.id = c.id WHERE NOT c.sent AND p.revision > 0 AND p.deleted_at IS NULL") suspend fun unsentPhotos(): List<String>
    @Query("SELECT id FROM photos WHERE deleted_at IS NULL AND id NOT IN (SELECT id FROM photo_contents)") suspend fun missingPhotos(): List<String>
    @Query("SELECT id FROM photo_contents") suspend fun photosHere(): List<String>
    @Query("UPDATE photo_contents SET sent = 1 WHERE id = :id") suspend fun photoSent(id: String)
    @Query("DELETE FROM photo_contents WHERE id IN (:ids)") suspend fun dropContents(ids: List<String>)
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
        is Ritual -> dropRitual(record.id)
        is Synchronicity -> dropSynchronicity(record.id)
        is Tie -> dropTie(record.id)
        is Photo -> { dropContents(listOf(record.id)); dropPhoto(record.id) }
        is Insight -> dropInsight(record.id)
        is ElementLink -> dropElementLink(record.id)
    }

    @Query("DELETE FROM dreams WHERE id = :id") suspend fun dropDream(id: String)
    @Query("DELETE FROM notes WHERE id = :id") suspend fun dropNote(id: String)
    @Query("DELETE FROM feelings WHERE id = :id") suspend fun dropFeeling(id: String)
    @Query("DELETE FROM check_ins WHERE id = :id") suspend fun dropCheckIn(id: String)
    @Query("DELETE FROM elements WHERE id = :id") suspend fun dropElement(id: String)
    @Query("DELETE FROM occurrences WHERE id = :id") suspend fun dropOccurrence(id: String)
    @Query("DELETE FROM links WHERE id = :id") suspend fun dropLink(id: String)

    @Query("DELETE FROM rituals WHERE id = :id") suspend fun dropRitual(id: String)
    @Query("DELETE FROM synchronicities WHERE id = :id") suspend fun dropSynchronicity(id: String)
    @Query("DELETE FROM connections WHERE id = :id") suspend fun dropTie(id: String)
    @Query("DELETE FROM photos WHERE id = :id") suspend fun dropPhoto(id: String)
    @Query("DELETE FROM insights WHERE id = :id") suspend fun dropInsight(id: String)

    @Query("DELETE FROM element_links WHERE id = :id") suspend fun dropElementLink(id: String)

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
        saveRituals(part.rituals)
        saveSynchronicities(part.synchronicities)
        saveTies(part.ties)
        savePhotos(part.photos)
        saveInsights(part.insights)
        saveElementLinks(part.elementLinks)
        // A picture that was deleted doesn't wait for the server.
        dropContents(part.photos.filter { it.stamp.deletedAt != null }.map { it.id })
    }

    @Transaction
    suspend fun savePhoto(photo: Photo, content: PhotoContent) {
        savePhotos(listOf(photo))
        saveContent(content)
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
    val rituals: List<Ritual> = emptyList(),
    val synchronicities: List<Synchronicity> = emptyList(),
    val ties: List<Tie> = emptyList(),
    val photos: List<Photo> = emptyList(),
    val insights: List<Insight> = emptyList(),
    val elementLinks: List<ElementLink> = emptyList(),
) {
    val all: List<Record> get() = dreams + notes + feelings + checkIns + elements + occurrences + links + rituals + synchronicities + ties + photos + insights + elementLinks

    /** What the screens read: without the deleted ones, those about a dream that is gone, and with the proposals apart. */
    fun journal(conflicts: List<Conflict> = emptyList()): Journal {
        val dreams = dreams.filter { it.stamp.deletedAt == null }
        val ids = dreams.mapTo(HashSet()) { it.id }
        fun there(dreamId: String?) = dreamId == null || dreamId in ids
        val rituals = rituals.filter { it.stamp.deletedAt == null }
        val synchronicities = synchronicities.filter { it.stamp.deletedAt == null }
        val insights = insights.filter { it.stamp.deletedAt == null }
        val abouts = (rituals + synchronicities + insights).mapTo(HashSet()) { it.id }
        fun known(aboutId: String?) = aboutId == null || aboutId in abouts
        val present = elements.filter { it.stamp.deletedAt == null }
        val elementIds = present.mapTo(HashSet()) { it.id }
        val notes = notes.filter { it.stamp.deletedAt == null && there(it.dreamId) && known(it.aboutId) && (it.elementId == null || it.elementId in elementIds) }
        val feelings = feelings.filter { it.stamp.deletedAt == null && there(it.dreamId) && known(it.aboutId) }
        val ties = ties.filter { it.stamp.deletedAt == null && it.aboutId in abouts }
        val links = links.filter { it.stamp.deletedAt == null && there(it.dreamId) && there(it.otherId) }
        val occurrences = occurrences.filter { it.stamp.deletedAt == null && there(it.dreamId) }
        val elementLinks = elementLinks.filter { it.stamp.deletedAt == null && it.elementId in elementIds && it.otherId in elementIds }
        // An element that is proposed, or known only from a proposal, waits until something of the user's needs it.
        val confirmed = occurrences.filter { !it.proposed }.mapTo(HashSet()) { it.elementId } + notes.filter { !it.proposed }.mapNotNull { it.elementId } +
            elementLinks.filter { !it.proposed }.flatMap { listOf(it.elementId, it.otherId) } + ties.map { it.otherId }
        val onlyProposed = occurrences.filter { it.proposed }.mapTo(HashSet()) { it.elementId } + present.filter { it.proposed }.map { it.id } - confirmed
        val (waiting, elements) = present.partition { it.id in onlyProposed }
        return Journal(
            dreams, notes.filter { !it.proposed }, feelings.filter { !it.proposed }, checkIns.filter { it.stamp.deletedAt == null }, elements,
            occurrences.filter { !it.proposed }, links.filter { !it.proposed },
            Proposals(notes.filter { it.proposed }, feelings.filter { it.proposed }, occurrences.filter { it.proposed }, waiting, links.filter { it.proposed }, insights.filter { it.proposed }, elementLinks.filter { it.proposed }),
            conflicts.filter { it.id in ids }.associate { it.id to dreamOf(it) },
            rituals, synchronicities, ties, photos.filter { it.stamp.deletedAt == null && it.aboutId in abouts }, insights = insights.filter { !it.proposed }, elementLinks = elementLinks.filter { !it.proposed },
        )
    }

    companion object {
        fun of(records: List<Record>) = Everything(
            records.filterIsInstance<Dream>(), records.filterIsInstance<Note>(), records.filterIsInstance<Feeling>(), records.filterIsInstance<CheckIn>(),
            records.filterIsInstance<Element>(), records.filterIsInstance<Occurrence>(), records.filterIsInstance<DreamLink>(),
            records.filterIsInstance<Ritual>(), records.filterIsInstance<Synchronicity>(), records.filterIsInstance<Tie>(), records.filterIsInstance<Photo>(), records.filterIsInstance<Insight>(), records.filterIsInstance<ElementLink>(),
        )
    }
}

@Database(
    entities = [
        Dream::class, Note::class, Feeling::class, CheckIn::class, Element::class, Occurrence::class, DreamLink::class, SyncPoint::class, Conflict::class,
        Ritual::class, Synchronicity::class, Tie::class, Photo::class, PhotoContent::class, Insight::class, ElementLink::class,
    ],
    version = 5,
    autoMigrations = [AutoMigration(1, 2), AutoMigration(2, 3, ReadAgain::class), AutoMigration(3, 4, ReadAgain::class), AutoMigration(4, 5, ReadAgain::class)],
)
@TypeConverters(Converters::class)
abstract class JournalDatabase : RoomDatabase() {
    abstract fun journal(): JournalDao

    /** Tells about every change of the journal, and once at the start. */
    fun changes(): Flow<Any> = invalidationTracker.createFlow("dreams", "notes", "feelings", "check_ins", "elements", "occurrences", "links", "conflicts", "rituals", "synchronicities", "connections", "photos", "photo_contents", "insights", "element_links")
}

/** The server kept from an older app what that couldn't read, so now everything is read once more. */
class ReadAgain : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) = connection.execSQL("UPDATE sync SET cursor = 0")
}

package com.mwalczak.dreams.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import java.time.Instant
import java.time.LocalDate

class Converters {
    @TypeConverter fun day(value: LocalDate?): String? = value?.toString()
    @TypeConverter fun toDay(value: String?): LocalDate? = value?.let(LocalDate::parse)
    @TypeConverter fun instant(value: Instant?): Long? = value?.toEpochMilli()
    @TypeConverter fun toInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)
}

@Dao
interface JournalDao {
    @Query("SELECT * FROM dreams WHERE deleted_at IS NULL") suspend fun dreams(): List<Dream>
    @Query("SELECT * FROM notes WHERE deleted_at IS NULL") suspend fun notes(): List<Note>
    @Query("SELECT * FROM feelings WHERE deleted_at IS NULL") suspend fun feelings(): List<Feeling>
    @Query("SELECT * FROM check_ins WHERE deleted_at IS NULL") suspend fun checkIns(): List<CheckIn>
    @Query("SELECT * FROM elements WHERE deleted_at IS NULL") suspend fun elements(): List<Element>
    @Query("SELECT * FROM occurrences WHERE deleted_at IS NULL") suspend fun occurrences(): List<Occurrence>
    @Query("SELECT * FROM links WHERE deleted_at IS NULL") suspend fun links(): List<DreamLink>

    /** In one transaction, so that no screen sees half of a change. */
    @Transaction
    suspend fun journal() = Journal(dreams(), notes(), feelings(), checkIns(), elements(), occurrences(), links())

    /** Also counts deleted ones: an emptied journal is not a new one. */
    @Query("SELECT count(*) FROM dreams") suspend fun everWritten(): Int

    @Upsert suspend fun saveDreams(all: List<Dream>)
    @Upsert suspend fun saveNotes(all: List<Note>)
    @Upsert suspend fun saveFeelings(all: List<Feeling>)
    @Upsert suspend fun saveCheckIns(all: List<CheckIn>)
    @Upsert suspend fun saveElements(all: List<Element>)
    @Upsert suspend fun saveOccurrences(all: List<Occurrence>)
    @Upsert suspend fun saveLinks(all: List<DreamLink>)

    /** All records of [part] at once or none. */
    @Transaction
    suspend fun save(part: Journal) {
        saveDreams(part.dreams)
        saveNotes(part.notes)
        saveFeelings(part.feelings)
        saveCheckIns(part.checkIns)
        saveElements(part.elements)
        saveOccurrences(part.occurrences)
        saveLinks(part.links)
    }
}

@Database(
    entities = [Dream::class, Note::class, Feeling::class, CheckIn::class, Element::class, Occurrence::class, DreamLink::class],
    version = 1,
)
@TypeConverters(Converters::class)
abstract class JournalDatabase : RoomDatabase() {
    abstract fun journal(): JournalDao

    companion object {
        /** Not encrypted yet: that comes before any real dream is written here (docs/architektura.md). */
        fun open(context: Context): JournalDatabase = Room.databaseBuilder(context, JournalDatabase::class.java, "journal.db").build()
    }
}

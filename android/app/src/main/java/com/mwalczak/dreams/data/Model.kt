package com.mwalczak.dreams.data

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

/**
 * What every record has for synchronization (docs/synchronizacja.md). Ids are made on the phone, and a deleted
 * record stays as a tombstone, so that other devices can learn of it.
 */
data class Stamp(
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "changed_at") val changedAt: Instant = createdAt,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant? = null,
    /** The server's number of the last version known here; 0 for a record that was never sent. */
    val revision: Long = 0,
    /** Changed here since it was last sent. */
    val pending: Boolean = true,
) {
    fun changed(at: Instant) = copy(changedAt = at, pending = true)
    fun deleted(at: Instant) = copy(changedAt = at, deletedAt = at, pending = true)
}

/** One row of any table. */
sealed interface Record {
    val id: String
    val stamp: Stamp
}

/** "I don't remember" is an entry of its own, other than a fragment and other than no entry at all. */
@Keep
enum class EntryKind { Dream, NotRemembered }

enum class Recall(val label: String) { Clear("Wyraźnie"), Fragment("Fragment") }

/**
 * One dream; a day can have many. [day] is when it was dreamt and `stamp.createdAt` when it was written down. [original] is
 * never changed once written: corrections are notes of the kind [NoteKind.Edited].
 */
@Entity(tableName = "dreams", indices = [Index("day")])
data class Dream(
    @PrimaryKey override val id: String,
    val kind: EntryKind,
    val recall: Recall?,
    val day: LocalDate,
    @ColumnInfo(name = "day_certain") val dayCertain: Boolean = true,
    val title: String?,
    val original: String,
    @Embedded override val stamp: Stamp,
) : Record

enum class NoteKind { Edited, Association, Interpretation, Reflection, Meaning }

/** Where an interpretation comes from. All are hypotheses. */
enum class Origin(val label: String) { Own("Własna"), Archive("Archiwalna"), Reading("Z lektury"), Agent("Od agenta AI") }

/**
 * A dated text about a dream, about an element of the atlas ([NoteKind.Meaning]), or about neither: a reflection of the day.
 * A new thought is a new note, so that the older ones stay.
 */
@Entity(tableName = "notes", indices = [Index("dream_id"), Index("element_id")])
data class Note(
    @PrimaryKey override val id: String,
    val kind: NoteKind,
    @ColumnInfo(name = "dream_id") val dreamId: String? = null,
    @ColumnInfo(name = "element_id") val elementId: String? = null,
    val origin: Origin? = null,
    val day: LocalDate,
    val text: String,
    @Embedded override val stamp: Stamp,
    /** Added by the user's agent and waiting for their decision; the same below. */
    @ColumnInfo(defaultValue = "0") val proposed: Boolean = false,
) : Record

enum class Phase(val label: String) { During("We śnie"), After("Po przebudzeniu"), Awake("Na jawie") }

enum class Intensity(val label: String) { Light("lekko"), Clear("wyraźnie"), Strong("mocno") }

/** An emotion that the user named, in a dream, after it, or in a check-in during the day. The app never guesses one. */
@Entity(tableName = "feelings", indices = [Index("dream_id"), Index("check_in_id")])
data class Feeling(
    @PrimaryKey override val id: String,
    @ColumnInfo(name = "dream_id") val dreamId: String? = null,
    @ColumnInfo(name = "check_in_id") val checkInId: String? = null,
    val phase: Phase,
    val name: String,
    val intensity: Intensity? = null,
    val position: Int = 0,
    @Embedded override val stamp: Stamp,
    @ColumnInfo(defaultValue = "0") val proposed: Boolean = false,
) : Record

/** Words, not grades. */
enum class Mood(val label: String) { Heavy("Ciężko"), Uneasy("Niespokojnie"), Neutral("Neutralnie"), Calm("Spokojnie"), Light("Lekko") }

/** How the user feels at a moment of the day; there can be many in a day. */
@Entity(tableName = "check_ins", indices = [Index("day")])
data class CheckIn(@PrimaryKey override val id: String, val day: LocalDate, val mood: Mood?, @Embedded override val stamp: Stamp) : Record

enum class ElementKind(val label: String, val plural: String) {
    Symbol("Symbol", "Symbole"), Person("Osoba", "Osoby"), Place("Miejsce", "Miejsca"), Archetype("Archetyp", "Archetypy")
}

/** Something that comes back in dreams. What it means to the user is in notes of the kind [NoteKind.Meaning]. */
@Entity(tableName = "elements")
data class Element(@PrimaryKey override val id: String, val kind: ElementKind, val name: String, @Embedded override val stamp: Stamp) : Record

/** An element seen in a dream. */
@Entity(tableName = "occurrences", indices = [Index("dream_id"), Index("element_id")])
data class Occurrence(
    @PrimaryKey override val id: String,
    @ColumnInfo(name = "dream_id") val dreamId: String,
    @ColumnInfo(name = "element_id") val elementId: String,
    @Embedded override val stamp: Stamp,
    @ColumnInfo(defaultValue = "0") val proposed: Boolean = false,
) : Record

/** Two dreams that the user connected. */
@Entity(tableName = "links", indices = [Index("dream_id"), Index("other_id")])
data class DreamLink(
    @PrimaryKey override val id: String,
    @ColumnInfo(name = "dream_id") val dreamId: String,
    @ColumnInfo(name = "other_id") val otherId: String,
    @Embedded override val stamp: Stamp,
) : Record

/** Whose journal this is on the server, and how much of it was read. There is one row, or none before the first sign-in. */
@Entity(tableName = "sync")
data class SyncPoint(@PrimaryKey val id: Int = 0, val owner: String, val cursor: Long = 0)

/** A dream changed here and on the server: [other] is the server's version, as it came. It waits until the user picks one. */
@Entity(tableName = "conflicts")
data class Conflict(@PrimaryKey val id: String, val other: String)

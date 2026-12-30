package com.mwalczak.dreams.data

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

// Records as the API has them (backend/src/records.rs). Its words are those of the enums in snake_case.

@OptIn(ExperimentalSerializationApi::class)
val wire = Json { namingStrategy = JsonNamingStrategy.SnakeCase; ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class WireRecord(
    val id: String, val revision: Long, val createdAt: String, val changedAt: String, val deletedAt: String? = null, val kind: String,
    /** Null in a deleted one that comes from the server. */
    val body: JsonElement = JsonNull,
)

@Serializable private class DreamBody(val kind: String, val recall: String?, val day: String, val dayCertain: Boolean, val title: String?, val original: String)
@Serializable private class NoteBody(val kind: String, val dreamId: String?, val elementId: String?, val origin: String?, val day: String, val text: String, val proposed: Boolean)
@Serializable private class FeelingBody(val dreamId: String?, val checkInId: String?, val phase: String, val name: String, val intensity: String?, val position: Int, val proposed: Boolean)
@Serializable private class CheckInBody(val day: String, val mood: String?)
@Serializable private class ElementBody(val kind: String, val name: String)
@Serializable private class OccurrenceBody(val dreamId: String, val elementId: String, val proposed: Boolean)
@Serializable private class LinkBody(val dreamId: String, val otherId: String)

private val Enum<*>.word get() = name.replace(Regex("(?<=.)[A-Z]"), "_$0").lowercase()

/** Fails on a word that only a newer app knows: a record must not be saved without a part of it. */
private inline fun <reified T : Enum<T>> named(word: String): T =
    enumValues<T>().find { it.word == word } ?: throw IllegalArgumentException("unknown ${T::class.simpleName}")

fun Record.toWire(): WireRecord {
    val (kind, body) = when (this) {
        is Dream -> "dream" to wire.encodeToJsonElement(DreamBody(this.kind.word, recall?.word, day.toString(), dayCertain, title, original))
        is Note -> "note" to wire.encodeToJsonElement(NoteBody(this.kind.word, dreamId, elementId, origin?.word, day.toString(), text, proposed))
        is Feeling -> "feeling" to wire.encodeToJsonElement(FeelingBody(dreamId, checkInId, phase.word, name, intensity?.word, position, proposed))
        is CheckIn -> "check_in" to wire.encodeToJsonElement(CheckInBody(day.toString(), mood?.word))
        is Element -> "element" to wire.encodeToJsonElement(ElementBody(this.kind.word, name))
        is Occurrence -> "occurrence" to wire.encodeToJsonElement(OccurrenceBody(dreamId, elementId, proposed))
        is DreamLink -> "link" to wire.encodeToJsonElement(LinkBody(dreamId, otherId))
    }
    return WireRecord(id, stamp.revision, stamp.createdAt.toString(), stamp.changedAt.toString(), stamp.deletedAt?.toString(), kind, body)
}

/** Null when it is deleted. */
fun WireRecord.toRecord(): Record? {
    if (deletedAt != null) return null
    val stamp = Stamp(Instant.parse(createdAt), Instant.parse(changedAt), null, revision, pending = false)
    return when (kind) {
        "dream" -> wire.decodeFromJsonElement<DreamBody>(body).run { Dream(id, named(kind), recall?.let { named<Recall>(it) }, LocalDate.parse(day), dayCertain, title, original, stamp) }
        "note" -> wire.decodeFromJsonElement<NoteBody>(body).run { Note(id, named(kind), dreamId, elementId, origin?.let { named<Origin>(it) }, LocalDate.parse(day), text, stamp, proposed) }
        "feeling" -> wire.decodeFromJsonElement<FeelingBody>(body).run { Feeling(id, dreamId, checkInId, named(phase), name, intensity?.let { named<Intensity>(it) }, position, stamp, proposed) }
        "check_in" -> wire.decodeFromJsonElement<CheckInBody>(body).run { CheckIn(id, LocalDate.parse(day), mood?.let { named<Mood>(it) }, stamp) }
        "element" -> wire.decodeFromJsonElement<ElementBody>(body).run { Element(id, named(kind), name, stamp) }
        "occurrence" -> wire.decodeFromJsonElement<OccurrenceBody>(body).run { Occurrence(id, dreamId, elementId, stamp, proposed) }
        "link" -> wire.decodeFromJsonElement<LinkBody>(body).run { DreamLink(id, dreamId, otherId, stamp) }
        else -> throw IllegalArgumentException("unknown kind of record")
    }
}

fun conflictOf(record: WireRecord) = Conflict(record.id, wire.encodeToString(record))
fun dreamOf(conflict: Conflict) = wire.decodeFromString<WireRecord>(conflict.other).toRecord() as Dream

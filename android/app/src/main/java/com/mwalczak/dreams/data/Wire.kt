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
@Serializable private class NoteBody(val kind: String, val dreamId: String?, val elementId: String?, val origin: String?, val day: String, val text: String, val proposed: Boolean = false, val aboutId: String? = null)
@Serializable private class FeelingBody(val dreamId: String?, val checkInId: String?, val phase: String, val name: String, val intensity: String?, val position: Int, val proposed: Boolean = false, val aboutId: String? = null)
@Serializable private class CheckInBody(val day: String, val mood: String?)
@Serializable private class ElementBody(val kind: String, val name: String, val proposed: Boolean = false)
@Serializable private class ElementLinkBody(val elementId: String, val otherId: String, val why: String? = null, val proposed: Boolean = false)
@Serializable private class OccurrenceBody(val dreamId: String, val elementId: String, val proposed: Boolean)
@Serializable private class LinkBody(val dreamId: String, val otherId: String, val why: String? = null, val proposed: Boolean = false)
@Serializable private class RitualBody(val name: String, val about: String, val intention: String, val status: String, val prepared: String?, val performed: String?)
@Serializable private class SynchronicityBody(val title: String?, val text: String, val foreseen: String?, val happened: String?)
@Serializable private class TieBody(val aboutId: String, val otherId: String)
@Serializable private class PhotoBody(val aboutId: String)
@Serializable private class InsightBody(val text: String, val context: String, val day: String?, val dayCertain: Boolean, val origin: String?, val proposed: Boolean = false)

val Enum<*>.word get() = name.replace(Regex("(?<=.)[A-Z]"), "_$0").lowercase()

/** Fails on a word that only a newer app knows: a record must not be saved without a part of it. */
inline fun <reified T : Enum<T>> named(word: String): T =
    enumValues<T>().find { it.word == word } ?: throw IllegalArgumentException("unknown ${T::class.simpleName}")

fun Record.toWire(): WireRecord {
    val (kind, body) = when (this) {
        is Dream -> "dream" to wire.encodeToJsonElement(DreamBody(this.kind.word, recall?.word, day.toString(), dayCertain, title, original))
        is Note -> "note" to wire.encodeToJsonElement(NoteBody(this.kind.word, dreamId, elementId, origin?.word, day.toString(), text, proposed, aboutId))
        is Feeling -> "feeling" to wire.encodeToJsonElement(FeelingBody(dreamId, checkInId, phase.word, name, intensity?.word, position, proposed, aboutId))
        is CheckIn -> "check_in" to wire.encodeToJsonElement(CheckInBody(day.toString(), mood?.word))
        is Element -> "element" to wire.encodeToJsonElement(ElementBody(this.kind.word, name, proposed))
        is ElementLink -> "element_link" to wire.encodeToJsonElement(ElementLinkBody(elementId, otherId, why, proposed))
        is Occurrence -> "occurrence" to wire.encodeToJsonElement(OccurrenceBody(dreamId, elementId, proposed))
        is DreamLink -> "link" to wire.encodeToJsonElement(LinkBody(dreamId, otherId, why, proposed))
        is Ritual -> "ritual" to wire.encodeToJsonElement(RitualBody(name, about, intention, status.word, prepared?.toString(), performed?.toString()))
        is Synchronicity -> "synchronicity" to wire.encodeToJsonElement(SynchronicityBody(title, text, foreseen?.toString(), happened?.toString()))
        is Tie -> "tie" to wire.encodeToJsonElement(TieBody(aboutId, otherId))
        is Photo -> "photo" to wire.encodeToJsonElement(PhotoBody(aboutId))
        is Insight -> "insight" to wire.encodeToJsonElement(InsightBody(text, context, day?.toString(), dayCertain, origin?.word, proposed))
    }
    return WireRecord(id, stamp.revision, stamp.createdAt.toString(), stamp.changedAt.toString(), stamp.deletedAt?.toString(), kind, body)
}

/** Null when it is deleted. */
fun WireRecord.toRecord(): Record? {
    if (deletedAt != null) return null
    val stamp = Stamp(Instant.parse(createdAt), Instant.parse(changedAt), null, revision, pending = false)
    return when (kind) {
        "dream" -> wire.decodeFromJsonElement<DreamBody>(body).run { Dream(id, named(kind), recall?.let { named<Recall>(it) }, LocalDate.parse(day), dayCertain, title, original, stamp) }
        "note" -> wire.decodeFromJsonElement<NoteBody>(body).run { Note(id, named(kind), dreamId, elementId, origin?.let { named<Origin>(it) }, LocalDate.parse(day), text, stamp, proposed, aboutId) }
        "feeling" -> wire.decodeFromJsonElement<FeelingBody>(body).run { Feeling(id, dreamId, checkInId, named(phase), name, intensity?.let { named<Intensity>(it) }, position, stamp, proposed, aboutId) }
        "check_in" -> wire.decodeFromJsonElement<CheckInBody>(body).run { CheckIn(id, LocalDate.parse(day), mood?.let { named<Mood>(it) }, stamp) }
        "element" -> wire.decodeFromJsonElement<ElementBody>(body).run { Element(id, named(kind), name, stamp, proposed) }
        "element_link" -> wire.decodeFromJsonElement<ElementLinkBody>(body).run { ElementLink(id, elementId, otherId, stamp, why, proposed) }
        "occurrence" -> wire.decodeFromJsonElement<OccurrenceBody>(body).run { Occurrence(id, dreamId, elementId, stamp, proposed) }
        "link" -> wire.decodeFromJsonElement<LinkBody>(body).run { DreamLink(id, dreamId, otherId, stamp, why, proposed) }
        "ritual" -> wire.decodeFromJsonElement<RitualBody>(body).run { Ritual(id, name, about, intention, named(status), prepared?.let(LocalDate::parse), performed?.let(LocalDate::parse), stamp) }
        "synchronicity" -> wire.decodeFromJsonElement<SynchronicityBody>(body).run { Synchronicity(id, title, text, foreseen?.let(LocalDate::parse), happened?.let(LocalDate::parse), stamp) }
        "tie" -> wire.decodeFromJsonElement<TieBody>(body).run { Tie(id, aboutId, otherId, stamp) }
        "photo" -> wire.decodeFromJsonElement<PhotoBody>(body).run { Photo(id, aboutId, stamp) }
        "insight" -> wire.decodeFromJsonElement<InsightBody>(body).run { Insight(id, text, context, day?.let(LocalDate::parse), dayCertain, origin?.let { named<Origin>(it) }, stamp, proposed) }
        else -> throw IllegalArgumentException("unknown kind of record")
    }
}

fun conflictOf(record: WireRecord) = Conflict(record.id, wire.encodeToString(record))
fun dreamOf(conflict: Conflict) = wire.decodeFromString<WireRecord>(conflict.other).toRecord() as Dream

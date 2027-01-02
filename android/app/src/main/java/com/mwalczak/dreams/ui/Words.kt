package com.mwalczak.dreams.ui

import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.Synchronicity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val POLISH: Locale = Locale.forLanguageTag("pl-PL")
private fun pattern(text: String) = DateTimeFormatter.ofPattern(text, POLISH)
private val DAY = pattern("d MMMM")
private val DAY_YEAR = pattern("d MMMM yyyy")
private val WEEKDAY = pattern("EEEE")
private val MONTH = pattern("LLLL yyyy")
private val MONTH_ALONE = pattern("LLLL")
private val SHORT = pattern("d MMM")

fun java.time.Instant.day(): LocalDate = atZone(java.time.ZoneId.systemDefault()).toLocalDate()
fun LocalDate.long(): String = format(DAY_YEAR)
fun LocalDate.dayAndMonth(): String = format(DAY)
fun LocalDate.short(): String = format(SHORT)
fun LocalDate.weekday(): String = format(WEEKDAY)
fun java.time.YearMonth.named(): String = format(MONTH).replaceFirstChar { it.titlecase(POLISH) }
/** Without the year. */
fun java.time.YearMonth.alone(): String = format(MONTH_ALONE)

/** "dziś", "wczoraj" or the date. */
fun LocalDate.near(today: LocalDate): String = when (this) {
    today -> "dziś"
    today.minusDays(1) -> "wczoraj"
    else -> if (year == today.year) dayAndMonth() else long()
}

/** 1 sen, 2 sny, 5 snów, 12 snów, 22 sny. */
fun counted(n: Int, one: String, few: String, many: String): String = "$n " + when {
    n == 1 -> one
    n % 10 in 2..4 && n % 100 !in 12..14 -> few
    else -> many
}
fun dreams(n: Int) = counted(n, "sen", "sny", "snów")
fun nights(n: Int) = counted(n, "noc ze snem", "noce ze snami", "nocy ze snami")
fun proposals(n: Int) = counted(n, "propozycja", "propozycje", "propozycji")

/** "12 dni", with what came first. */
val Synchronicity.between: String? get() = daysBetween?.let {
    when {
        it == 0L -> "tego samego dnia"
        it > 0 -> counted(it.toInt(), "dzień", "dni", "dni") + " między nimi"
        else -> "wydarzenie " + counted((-it).toInt(), "dzień", "dni", "dni") + " wcześniej"
    }
}
val Synchronicity.name: String get() = title ?: beginning(text)

val Insight.name: String get() = beginning(text)
fun Insight.dated(today: LocalDate): String = day?.let { it.near(today) + if (dayCertain) "" else " (data niepewna)" } ?: "bez daty"

/** A dream without a title is called by its first words. */
val Dream.name: String get() = called(original)
/** By those of its edited version, when it has one. */
fun Journal.nameOf(dream: Dream) = dream.called(textOf(dream))
private fun Dream.called(text: String) = title ?: if (kind == EntryKind.NotRemembered) "Nie pamiętam snu" else beginning(text)

private fun beginning(text: String) = if (text.length <= 48) text else text.take(48).substringBeforeLast(' ').trimEnd(',', '.', ':', ';') + "…"

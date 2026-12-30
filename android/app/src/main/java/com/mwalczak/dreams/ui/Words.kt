package com.mwalczak.dreams.ui

import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.EntryKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val POLISH: Locale = Locale.forLanguageTag("pl-PL")
private fun pattern(text: String) = DateTimeFormatter.ofPattern(text, POLISH)
private val DAY = pattern("d MMMM")
private val DAY_YEAR = pattern("d MMMM yyyy")
private val WEEKDAY = pattern("EEEE")
private val MONTH = pattern("LLLL yyyy")
private val SHORT = pattern("d MMM")

fun LocalDate.long(): String = format(DAY_YEAR)
fun LocalDate.dayAndMonth(): String = format(DAY)
fun LocalDate.short(): String = format(SHORT)
fun LocalDate.weekday(): String = format(WEEKDAY)
fun java.time.YearMonth.named(): String = format(MONTH).replaceFirstChar { it.titlecase(POLISH) }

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
fun proposals(n: Int) = counted(n, "propozycja", "propozycje", "propozycji")

/** A dream without a title is called by its first words. */
val Dream.name: String get() = title ?: when {
    kind == EntryKind.NotRemembered -> "Nie pamiętam snu"
    original.length <= 48 -> original
    else -> original.take(48).substringBeforeLast(' ').trimEnd(',', '.', ':', ';') + "…"
}

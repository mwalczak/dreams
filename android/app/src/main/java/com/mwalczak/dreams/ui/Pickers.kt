package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.mwalczak.dreams.data.ElementDraft
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.FeelingDraft
import com.mwalczak.dreams.data.Intensity
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.SUGGESTED_ARCHETYPES
import com.mwalczak.dreams.data.SUGGESTED_EMOTIONS
import com.mwalczak.dreams.data.plain
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Emotions to choose, also in the user's own words, and how strong each was, if they want to say. */
@Composable
fun FeelingPicker(chosen: List<FeelingDraft>, onChange: (List<FeelingDraft>) -> Unit) {
    fun toggle(name: String) = onChange(if (chosen.any { it.name == name }) chosen.filter { it.name != name } else chosen + FeelingDraft(name))
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        Wrapped { (SUGGESTED_EMOTIONS + chosen.map { it.name }).distinct().forEach { name -> Choice(name, chosen.any { it.name == name }) { toggle(name) } } }
        AddWord("Własne słowo", { word -> if (chosen.none { it.name == word.lowercase() }) onChange(chosen + FeelingDraft(word.lowercase())) })
        chosen.forEach { feeling ->
            Column {
                Quiet("Jak silnie: ${feeling.name} (opcjonalnie)")
                Wrapped {
                    Intensity.entries.forEach { one ->
                        Choice(one.label, feeling.intensity == one) { onChange(chosen.map { if (it.name == feeling.name) it.copy(intensity = one.takeIf { feeling.intensity != one }) else it }) }
                    }
                }
            }
        }
    }
}

/** Symbols, people, places and archetypes; those used before are suggested. */
@Composable
fun ElementPicker(journal: Journal, chosen: List<ElementDraft>, onChange: (List<ElementDraft>) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(ElementKind.Symbol) }
    fun has(kind: ElementKind, name: String) = chosen.any { it.kind == kind && plain(it.name) == plain(name) }
    fun add(name: String) { if (!has(kind, name)) onChange(chosen + ElementDraft(kind, name)) }
    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        if (chosen.isNotEmpty()) Wrapped {
            chosen.forEach { one ->
                InputChip(
                    true, { onChange(chosen - one) }, { Text(one.name, style = MaterialTheme.typography.bodyMedium) },
                    Modifier.semantics { contentDescription = "Usuń: ${one.name}" }, trailingIcon = { Icon(Icons.Outlined.Close, null) },
                )
            }
        }
        Wrapped { ElementKind.entries.forEach { Choice(it.label, kind == it) { kind = it } } }
        AddWord("${kind.label}: dopisz", ::add)
        val known = journal.atlas(kind).map { it.first.name } + if (kind == ElementKind.Archetype) SUGGESTED_ARCHETYPES else emptyList()
        val left = known.distinct().filter { !has(kind, it) }.take(8)
        if (left.isNotEmpty()) {
            Quiet(if (kind == ElementKind.Archetype) "Propozycje" else "Z Twojego atlasu")
            Wrapped { left.forEach { Choice(it, false) { add(it) } } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayDialog(day: LocalDate, today: LocalDate, onClose: () -> Unit, onPick: (LocalDate) -> Unit) {
    // The picker counts days in UTC.
    fun millis(day: LocalDate) = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = rememberDatePickerState(millis(day), selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= millis(today)
        override fun isSelectableYear(year: Int) = year <= today.year
    })
    DatePickerDialog(
        onClose,
        { TextButton({ state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()) }; onClose() }) { Text("Wybierz") } },
        dismissButton = { TextButton(onClose) { Text("Anuluj") } },
    ) { DatePicker(state) }
}

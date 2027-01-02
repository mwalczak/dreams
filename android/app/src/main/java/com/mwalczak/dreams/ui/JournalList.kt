package com.mwalczak.dreams.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.DreamFilter
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.MonthNumbers
import com.mwalczak.dreams.data.Period
import com.mwalczak.dreams.data.weeksOf
import java.time.LocalDate
import java.time.YearMonth

private val FilterSaver = listSaver<DreamFilter, Any?>(
    { listOf(it.words, it.kind, it.period, it.elements.toList(), it.emotions.toList()) },
    { @Suppress("UNCHECKED_CAST") DreamFilter(it[0] as String, it[1] as EntryKind?, it[2] as Period, (it[3] as List<String>).toSet(), (it[4] as List<String>).toSet()) },
)

@Composable
fun JournalScreen(journal: Journal, onAdd: (LocalDate?) -> Unit, onMonth: (YearMonth) -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    var calendar by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable(stateSaver = FilterSaver) { mutableStateOf(DreamFilter()) }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var month by rememberSaveable { mutableStateOf(YearMonth.from(today)) }
    var day by rememberSaveable { mutableStateOf(today) }
    val found = remember(journal, filter, today) { journal.find(filter, today) }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 104.dp)) {
            item {
                Column(Modifier.padding(horizontal = EDGE).padding(top = EDGE), Arrangement.spacedBy(BESIDE)) {
                    ScreenTitle("Dziennik")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            filter.words, { filter = filter.copy(words = it) }, Modifier.weight(1f), placeholder = { Text("Szukaj we wpisach") }, singleLine = true, shape = CircleShape,
                            leadingIcon = { Icon(Icons.Outlined.Search, null) },
                            trailingIcon = { if (filter.words.isNotEmpty()) IconButton({ filter = filter.copy(words = "") }) { Icon(Icons.Outlined.Close, "Wyczyść") } },
                        )
                        IconButton({ filtering = true }) {
                            BadgedBox({ if (filter.chosen > 0) Badge { Text("${filter.chosen}") } }) { Icon(Icons.Outlined.Tune, if (filter.chosen > 0) "Filtry, wybrane: ${filter.chosen}" else "Filtry") }
                        }
                    }
                    Wrapped {
                        Choice("Lista", !calendar) { calendar = false }
                        Choice("Kalendarz", calendar) { calendar = true }
                    }
                }
            }
            if (calendar) {
                item { Month(month, day, today, found, { month = it }) { day = it } }
                item {
                    Column(Modifier.padding(horizontal = EDGE).padding(top = GROUPS), Arrangement.spacedBy(NEAR)) {
                        MonthInNumbers(month, found)
                        if (found.size < journal.dreams.size) Quiet("Tylko z wpisów, które pasują do wyszukiwania.")
                        TextLink("Podsumowanie miesiąca") { onMonth(month) }
                    }
                }
                val shown = found.filter { it.day == day }
                item { Text(day.long(), Modifier.padding(horizontal = EDGE).padding(top = GROUPS).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
                if (shown.isEmpty()) item { Quiet("Brak wpisów tego dnia.", Modifier.padding(horizontal = EDGE, vertical = BESIDE)) }
                items(shown, { it.id }) { DreamRow(it, journal, today, { onOpen(it.id) }) }
            } else if (found.isEmpty()) {
                item { Quiet(if (journal.dreams.isEmpty()) "Tu będą Twoje sny. Pierwszy możesz zapisać, kiedy zechcesz." else "Nic nie pasuje do wyszukiwania.", Modifier.padding(EDGE)) }
            } else {
                found.groupBy { YearMonth.from(it.day) }.forEach { (month, dreams) ->
                    item(month.toString()) {
                        Text(month.named(), Modifier.padding(horizontal = EDGE).padding(top = EDGE, bottom = NEAR).semantics { heading() }, MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
                    }
                    items(dreams, { it.id }) { dream ->
                        DreamRow(dream, journal, today, { onOpen(dream.id) })
                        if (dream != dreams.last()) Divider(Modifier.padding(horizontal = EDGE))
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            { onAdd(day.takeIf { calendar && it <= today }) }, Modifier.align(Alignment.BottomEnd).padding(GROUPS), shape = Pebble,
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Icon(Icons.Outlined.Add, null)
            Text("Zapisz sen", Modifier.padding(start = BESIDE))
        }
    }
    if (filtering) FilterSheet(filter, journal, { filtering = false }) { filter = it }
}

private val WEEKDAYS = listOf("pn", "wt", "śr", "cz", "pt", "sb", "nd")

@Composable
private fun Month(month: YearMonth, chosen: LocalDate, today: LocalDate, dreams: List<Dream>, onMonth: (YearMonth) -> Unit, onDay: (LocalDate) -> Unit) {
    val byDay = remember(dreams) { dreams.groupBy { it.day } }
    Column(Modifier.padding(horizontal = GROUPS).padding(top = BESIDE)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onMonth(month.minusMonths(1)) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Poprzedni miesiąc") }
            Text(month.named(), Modifier.weight(1f).semantics { heading() }, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
            IconButton({ onMonth(month.plusMonths(1)) }, enabled = month < YearMonth.from(today)) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Następny miesiąc") }
        }
        Row { WEEKDAYS.forEach { Text(it, Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium) } }
        weeksOf(month).forEach { week -> Row { week.forEach { day -> Box(Modifier.weight(1f)) { if (day != null) Day(day, day == chosen, day == today, day > today, byDay[day].orEmpty()) { onDay(day) } } } } }
    }
}

/**
 * A green frame for a night with a dream, with their number when there are more; a dashed grey one for "I don't remember";
 * a full circle for the chosen day and an amber dot for today.
 */
@Composable
private fun Day(day: LocalDate, chosen: Boolean, today: Boolean, future: Boolean, dreams: List<Dream>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val remembered = dreams.count { it.kind == EntryKind.Dream }
    val about = listOfNotNull(day.dayAndMonth(), "dziś".takeIf { today }, dreams(remembered).takeIf { remembered > 0 }, "nie pamiętam snu".takeIf { dreams.size > remembered })
    val frame = when {
        remembered > 0 -> Modifier.border(2.dp, Sage, MaterialTheme.shapes.small)
        dreams.isNotEmpty() -> Modifier.dashed(colors.outline)
        else -> Modifier
    }
    Box(
        Modifier.fillMaxWidth().padding(3.dp).clip(MaterialTheme.shapes.small).then(frame)
            .clickable(enabled = !future, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = about.joinToString(", "); selected = chosen }
            .heightIn(min = 54.dp),
        Alignment.Center,
    ) {
        Box(Modifier.defaultMinSize(34.dp, 34.dp).then(if (chosen) Modifier.background(colors.primary, CircleShape) else Modifier), Alignment.Center) {
            val ink = when { chosen -> colors.onPrimary; future -> colors.onSurfaceVariant.copy(alpha = .5f); else -> colors.onSurface }
            Text("${day.dayOfMonth}", color = ink, style = MaterialTheme.typography.bodyLarge)
        }
        if (remembered > 1) Text("$remembered", Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 5.dp), colors.primary, style = MaterialTheme.typography.labelSmall)
        if (today) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(6.dp).background(Amber, CircleShape))
    }
}

private fun Modifier.dashed(color: Color) = drawBehind {
    val width = 1.5.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
    drawRoundRect(color, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), CornerRadius(14.dp.toPx()), Stroke(width, pathEffect = dash))
}

/** What was written down in a month. */
@Composable
fun MonthInNumbers(month: YearMonth, dreams: List<Dream>, modifier: Modifier = Modifier) {
    val numbers = remember(month, dreams) { MonthNumbers.of(month, dreams) }
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(GROUPS)) {
        listOf(
            numbers.dreams to dreams(numbers.dreams).substringAfter(' '),
            numbers.nights to counted(numbers.nights, "noc ze snem", "noce ze snami", "nocy ze snami").substringAfter(' '),
            numbers.forgotten to counted(numbers.forgotten, "noc bez zapamiętanego snu", "noce bez zapamiętanego snu", "nocy bez zapamiętanego snu").substringAfter(' '),
        ).forEach { (number, what) ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("$number", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
                Text(what, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FilterSheet(filter: DreamFilter, journal: Journal, onClose: () -> Unit, onChange: (DreamFilter) -> Unit) = Sheet("Filtry", onClose) {
    @Composable
    fun group(title: String, content: @Composable () -> Unit) = Column { Quiet(title); Wrapped { content() } }
    group("Okres") { Period.entries.forEach { Choice(it.label, filter.period == it) { onChange(filter.copy(period = it)) } } }
    group("Rodzaj wpisu") {
        listOf(null to "Wszystkie", EntryKind.Dream to "Sny", EntryKind.NotRemembered to "Nie pamiętam").forEach { (kind, label) -> Choice(label, filter.kind == kind) { onChange(filter.copy(kind = kind)) } }
    }
    fun Set<String>.toggled(one: String) = if (one in this) this - one else this + one
    if (journal.emotions.isNotEmpty()) group("Emocje") {
        journal.emotions.forEach { (name) -> Choice(name, name in filter.emotions) { onChange(filter.copy(emotions = filter.emotions.toggled(name))) } }
    }
    ElementKind.entries.forEach { kind ->
        val all = journal.atlas(kind).map { it.first }
        if (all.isNotEmpty()) group(kind.plural) { all.forEach { Choice(it.name, it.id in filter.elements) { onChange(filter.copy(elements = filter.elements.toggled(it.id))) } } }
    }
    Button(onClose, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Pokaż wpisy") }
    TextButton({ onChange(DreamFilter(filter.words)) }, Modifier.fillMaxWidth(), enabled = filter.chosen > 0) { Text("Wyczyść filtry") }
}

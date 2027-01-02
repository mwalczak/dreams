package com.mwalczak.dreams.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Moment
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Phase
import java.time.LocalDate
import kotlinx.coroutines.launch

/** What the atlas shows; the kinds of elements share one view. */
private enum class Page(val label: String, val kind: ElementKind?) {
    Symbols("Symbole", ElementKind.Symbol), Emotions("Emocje", null), Archetypes("Archetypy", ElementKind.Archetype),
    People("Osoby", ElementKind.Person), Places("Miejsca", ElementKind.Place), Links("Powiązania", null),
}

@Composable
fun AtlasScreen(journal: Journal, onElement: (String) -> Unit, onEmotion: (String) -> Unit, onOpen: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.Symbols) }
    val today = rememberToday()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = EDGE)) {
        item {
            Column(Modifier.padding(horizontal = EDGE).padding(top = EDGE, bottom = BESIDE), Arrangement.spacedBy(BESIDE)) {
                ScreenTitle("Atlas")
                Quiet("To, co powraca w Twoich snach. Liczby mówią tylko, w ilu zapisach coś się pojawiło.")
                Wrapped { Page.entries.forEach { Choice(it.label, page == it) { page = it } } }
            }
        }
        when (page) {
            Page.Emotions -> {
                if (journal.emotions.isEmpty()) item { Nothing("Tu będą emocje, które nazwiesz przy snach.") }
                items(journal.emotions) { (name, count) -> Leading(name, null, { onEmotion(name) }, end = counted(count, "zapis", "zapisy", "zapisów")); Divider(Modifier.padding(horizontal = EDGE)) }
            }
            Page.Links -> {
                if (journal.connections.isEmpty()) item { Nothing("Tu będą sny, które ze sobą powiążesz.") }
                items(journal.connections) { (a, b) ->
                    Column {
                        DreamRow(a, journal, today, { onOpen(a.id) })
                        Quiet("powiązany z", Modifier.padding(horizontal = EDGE))
                        DreamRow(b, journal, today, { onOpen(b.id) })
                        Divider(Modifier.padding(horizontal = EDGE))
                    }
                }
            }
            else -> {
                val all = journal.atlas(page.kind!!)
                if (all.isEmpty()) item { Nothing("Tu pojawi się to, co oznaczysz w snach.") }
                items(all, { it.first.id }) { (element, count) ->
                    Leading(element.name, journal.meaningsOf(element.id).firstOrNull()?.text, { onElement(element.id) }, end = dreams(count))
                    Divider(Modifier.padding(horizontal = EDGE))
                }
            }
        }
    }
}

@Composable
private fun Nothing(text: String) = Quiet(text, Modifier.padding(EDGE))

/** A symbol, a person, a place or an archetype: what it means to the user, and the dreams it was in. */
@Composable
fun ElementScreen(id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onHistory: () -> Unit, onOpen: (String) -> Unit) {
    val element = journal.element(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf(false) }
    val dreams = journal.dreamsWith(id)
    Column(Modifier.fillMaxSize()) {
        BackBar(element.kind.label, onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = APART), Arrangement.spacedBy(APART)) {
            Text(element.name, Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Section("Znaczenie dla mnie", Modifier.padding(horizontal = EDGE), { writing = true }, "Dodaj znaczenie") {
                val meanings = journal.meaningsOf(id)
                if (meanings.isEmpty()) Quiet("Co to znaczy dla Ciebie? Znaczenie może się zmieniać, wcześniejsze zostają.")
                Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { meanings.forEach { NoteText(it) } }
            }
            val history = journal.historyOf(id).size
            Leading(
                if (element.kind == ElementKind.Symbol) "Historia symbolu" else "Historia", "Sny, rytuały, jawa i zmiany znaczenia po kolei", onHistory, icon = Icons.Outlined.Timeline,
                end = counted(history, "zapis", "zapisy", "zapisów"),
            )
            val feelings = dreams.flatMap { journal.feelingsOf(it.id, Phase.During) + journal.feelingsOf(it.id, Phase.After) }.map { it.name }.distinct()
            Section("Emocje z tych snów", Modifier.padding(horizontal = EDGE)) { if (feelings.isEmpty()) Quiet("Nieokreślone") else Wrapped { feelings.forEach { Tag(it) } } }
            Section("Tradycja i psychologia", Modifier.padding(horizontal = EDGE)) {
                Quiet("Tu będzie miejsce na notatki o ujęciu jungowskim i kulturowym, zawsze oddzielone od Twojego znaczenia. W przygotowaniu.")
            }
            Column {
                Text("Wystąpienia · ${dreams(dreams.size)}", Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                dreams.forEach { DreamRow(it, journal, today, { onOpen(it.id) }) }
            }
        }
    }
    if (writing) WritingSheet("Znaczenie: ${element.name}", "Co to znaczy dla Ciebie?", { writing = false }) { scope.launch { store.addNote(NoteKind.Meaning, it, elementId = id) } }
}

/** Where the symbol came up and what it meant, from the first time on. */
@Composable
fun HistoryScreen(id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onOpen: (String) -> Unit, onRitual: (String) -> Unit, onSynchronicity: (String) -> Unit) {
    val element = journal.element(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    var writing by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable { mutableStateOf<String?>(null) }
    val history = remember(journal, id) { journal.historyOf(id) }
    Column(Modifier.fillMaxSize()) {
        BackBar("Historia", onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = APART)) {
            item {
                Column(Modifier.padding(horizontal = EDGE).padding(bottom = BESIDE), Arrangement.spacedBy(BESIDE)) {
                    Text(element.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                    Quiet("Od najstarszego zapisu do najnowszego.")
                    OutlinedButton({ day = today.toString(); writing = true }) { Text("Zapisz spotkanie na jawie") }
                    if (history.isEmpty()) Quiet("Nic tu jeszcze nie ma.")
                }
            }
            history.groupBy { it.day.year }.forEach { (year, moments) ->
                item(year) { Text("$year", Modifier.padding(horizontal = EDGE).padding(top = GROUPS).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
                items(moments) { MomentRow(it, journal, onOpen, onRitual, onSynchronicity) }
            }
        }
    }
    if (writing) WritingSheet("Na jawie: ${element.name}", "Gdzie i jak się pojawia?", { writing = false }, extra = { DayField("Kiedy", day, today) { day = it ?: today.toString() } }) {
        scope.launch { store.addNote(NoteKind.Sighting, it, elementId = id, day = day?.let(LocalDate::parse)) }
    }
}

@Composable
private fun MomentRow(moment: Moment, journal: Journal, onOpen: (String) -> Unit, onRitual: (String) -> Unit, onSynchronicity: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    class Shown(val where: String, val text: String, val open: (() -> Unit)?)
    val shown = when (moment) {
        is Moment.InDream -> Shown("Sen", journal.nameOf(moment.dream)) { onOpen(moment.dream.id) }
        is Moment.InRitual -> Shown("Rytuał · ${moment.ritual.status.label.lowercase()}", moment.ritual.name) { onRitual(moment.ritual.id) }
        is Moment.InSynchronicity -> Shown("Synchroniczność", moment.synchronicity.name) { onSynchronicity(moment.synchronicity.id) }
        is Moment.Awake -> Shown("Na jawie", moment.note.text, null)
        is Moment.Meant -> Shown(if (moment.first) "Pierwsze znaczenie" else "Nowe znaczenie", moment.note.text, null)
    }
    // The meaning stands out, so that its changes can be followed at a glance.
    val meant = moment is Moment.Meant
    Row(
        Modifier.fillMaxWidth().then(shown.open?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier).padding(horizontal = EDGE, vertical = 10.dp),
        Arrangement.spacedBy(GROUPS),
    ) {
        Box(Modifier.padding(top = 5.dp).size(10.dp).background(if (meant) colors.tertiary else colors.primary, CircleShape))
        Column(
            Modifier.weight(1f).then(if (meant) Modifier.background(colors.tertiaryContainer, MaterialTheme.shapes.small).padding(12.dp) else Modifier), Arrangement.spacedBy(2.dp),
        ) {
            val ink = if (meant) colors.onTertiaryContainer else colors.onSurface
            Text("${shown.where} · " + (if (moment.dated) "" else "zapisano ") + moment.day.dayAndMonth(), color = if (meant) ink else colors.tertiary, style = MaterialTheme.typography.bodySmall)
            Text(shown.text, color = ink, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** One emotion, with when it was felt kept apart: in the dream, after waking up and during the day. */
@Composable
fun EmotionScreen(name: String, journal: Journal, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    val feelings = journal.feelingsNamed(name)
    Column(Modifier.fillMaxSize()) {
        BackBar("Emocja", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = APART), Arrangement.spacedBy(EDGE)) {
            Text(name, Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Phase.entries.forEach { phase ->
                val some = feelings.filter { it.phase == phase }
                if (some.isEmpty()) return@forEach
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    Text(phase.label, Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (phase == Phase.Awake) {
                        val days = journal.checkIns.filter { checkIn -> some.any { it.checkInId == checkIn.id } }.map { it.day }.distinct().sortedDescending()
                        if (days.isNotEmpty()) Quiet(days.joinToString(", ") { it.near(today) }, Modifier.padding(horizontal = EDGE, vertical = BESIDE))
                        val rituals = journal.rituals.filter { ritual -> some.any { it.aboutId == ritual.id } }
                        if (rituals.isNotEmpty()) Quiet("Przy rytuałach: " + rituals.joinToString(", ") { it.name }, Modifier.padding(horizontal = EDGE, vertical = BESIDE))
                    } else {
                        journal.chronicle.filter { dream -> some.any { it.dreamId == dream.id } }.forEach { DreamRow(it, journal, today, { onOpen(it.id) }) }
                    }
                }
            }
        }
    }
}

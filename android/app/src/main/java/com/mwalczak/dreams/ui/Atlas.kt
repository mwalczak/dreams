package com.mwalczak.dreams.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Moment
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.ProposalSort
import java.time.LocalDate
import kotlinx.coroutines.launch

/** What the atlas shows; the kinds of elements share one view. */
private enum class Page(val label: String, val kind: ElementKind?) {
    Symbols("Symbole", ElementKind.Symbol), Motifs("Motywy", ElementKind.Motif), Emotions("Emocje", null), Archetypes("Archetypy", ElementKind.Archetype),
    People("Osoby", ElementKind.Person), Places("Miejsca", ElementKind.Place), Links("Powiązania", null),
}

@Composable
fun AtlasScreen(journal: Journal, store: JournalStore, onInbox: () -> Unit, onElement: (String) -> Unit, onEmotion: (String) -> Unit, onOpen: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.Symbols) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    val waiting = journal.offers.count { it.sort == ProposalSort.Atlas }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = EDGE)) {
        item {
            Column(Modifier.padding(horizontal = EDGE).padding(top = EDGE, bottom = BESIDE), Arrangement.spacedBy(BESIDE)) {
                ScreenTitle("Atlas")
                Quiet("To, co powraca w Twoich snach. Liczby mówią tylko, w ilu zapisach coś się pojawiło.")
                Wrapped { Page.entries.forEach { Choice(it.label, page == it) { page = it } } }
                if (page == Page.Motifs) Quiet("Motyw to powracająca sytuacja lub temat, który przychodzi pod różnymi postaciami.")
                if (page.kind != null) TextLink("Dodaj hasło") { adding = true }
            }
            if (waiting > 0) Leading("Propozycje do słownika", "${proposals(waiting)} od agenta", onInbox)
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
                    Leading(element.name, journal.mottosOf(element.id).lastOrNull()?.text ?: journal.meaningsOf(element.id).firstOrNull()?.text, { onElement(element.id) }, end = dreams(count))
                    Divider(Modifier.padding(horizontal = EDGE))
                }
            }
        }
    }
    if (adding) EntrySheet(page.kind ?: ElementKind.Symbol, { adding = false }) { kind, name, meaning -> scope.launch { onElement(store.addEntry(kind, name, meaning)) } }
}

/** A new entry of the user's own dictionary. */
@Composable
private fun EntrySheet(start: ElementKind, onClose: () -> Unit, onSave: (ElementKind, String, String) -> Unit) = Sheet("Nowe hasło", onClose) {
    var kind by rememberSaveable { mutableStateOf(start) }
    var name by rememberSaveable { mutableStateOf("") }
    var meaning by rememberSaveable { mutableStateOf("") }
    Wrapped { ElementKind.entries.forEach { Choice(it.label, kind == it) { kind = it } } }
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Nazwa") }, singleLine = true)
    LongField("Co to znaczy dla Ciebie?", meaning) { meaning = it }
    Button({ onSave(kind, name, meaning); onClose() }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = name.isNotBlank() && meaning.isNotBlank()) { Text("Zapisz") }
}

@Composable
private fun Nothing(text: String) = Quiet(text, Modifier.padding(EDGE))

private enum class Writing(val title: String, val hint: String, val kind: NoteKind) {
    Meaning("Znaczenie", "Co to znaczy dla Ciebie?", NoteKind.Meaning), Association("Skojarzenie", "Co Ci to przypomina?", NoteKind.Association),
    Motto("Zdanie przewodnie", "Jedno zdanie, które to dla Ciebie streszcza", NoteKind.Motto), Sighting("Na jawie", "Gdzie i jak się pojawia?", NoteKind.Sighting),
}

/** A card of the user's own dictionary: what an element means to them, what it belongs with, and where it came up from the first time on. */
@Composable
fun ElementScreen(
    id: String, journal: Journal, store: JournalStore, onBack: () -> Unit, onOpen: (String) -> Unit, onElement: (String) -> Unit, onRitual: (String) -> Unit, onSynchronicity: (String) -> Unit, onInsight: (String) -> Unit,
) {
    val element = journal.anyElement(id) ?: return Column(Modifier.fillMaxSize()) { BackBar("", onBack) }
    // One that is only proposed has nothing of the user's yet.
    val own = journal.element(id) != null
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf<Writing?>(null) }
    var day by rememberSaveable { mutableStateOf<String?>(null) }
    val history = remember(journal, id) { journal.historyOf(id) }
    val waiting = remember(journal, id) { journal.proposals.ofElement(id) }
    Column(Modifier.fillMaxSize()) {
        BackBar(element.kind.label, onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = APART + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
            item("card") {
                Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(EDGE)) {
                    Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
                        Text(element.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                        if (!own) Quiet("To hasło czeka na Twoją decyzję.")
                        journal.mottosOf(id).lastOrNull()?.let { Text(it.text, color = MaterialTheme.colorScheme.tertiary, style = DreamText) }
                        if (own) TextLink(if (journal.mottosOf(id).isEmpty()) "Dodaj zdanie przewodnie" else "Zmień zdanie przewodnie") { writing = Writing.Motto }
                    }
                    val entry = element.takeIf { !own && it.proposed }
                    if (entry != null || waiting.notes.isNotEmpty() || waiting.occurrences.isNotEmpty() || waiting.elementLinks.isNotEmpty()) {
                        ProposalList(waiting, journal, entry, { one, edited -> scope.launch { store.accept(setOf(one), if (edited == null) emptyMap() else mapOf(one to edited)) } }, { scope.launch { store.reject(it) } })
                    }
                    if (own) Card(element, journal, store, { writing = it }, onElement)
                }
            }
            if (own) {
                item("history") {
                    Column(Modifier.padding(horizontal = EDGE).padding(top = APART), Arrangement.spacedBy(BESIDE)) {
                        Text(if (element.kind == ElementKind.Symbol) "Historia symbolu" else "Historia", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Quiet("${dreams(journal.dreamsWith(id).size)}. Od najstarszego zapisu do najnowszego, ze zmianami znaczenia.")
                        OutlinedButton({ day = today.toString(); writing = Writing.Sighting }) { Text("Zapisz spotkanie na jawie") }
                        if (history.isEmpty()) Quiet("Nic tu jeszcze nie ma.")
                    }
                }
                history.groupBy { it.day.year }.forEach { (year, moments) ->
                    item(year) { Text("$year", Modifier.padding(horizontal = EDGE).padding(top = GROUPS).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
                    items(moments) { MomentRow(it, journal, onOpen, onRitual, onSynchronicity, onInsight) }
                }
            }
        }
    }
    writing?.let { what ->
        val dated = what == Writing.Sighting
        WritingSheet("${what.title}: ${element.name}", what.hint, { writing = null }, extra = { if (dated) DayField("Kiedy", day, today) { day = it ?: today.toString() } }) {
            scope.launch { store.addNote(what.kind, it, elementId = id, day = day?.takeIf { dated }?.let(LocalDate::parse)) }
        }
    }
}

@Composable
private fun Card(element: Element, journal: Journal, store: JournalStore, onWrite: (Writing) -> Unit, onElement: (String) -> Unit) {
    val id = element.id
    val scope = rememberCoroutineScope()
    var earlier by rememberSaveable { mutableStateOf(false) }
    Section("Znaczenie dla mnie", onAdd = { onWrite(Writing.Meaning) }, addLabel = "Dodaj znaczenie") {
        val meanings = journal.meaningsOf(id)
        if (meanings.isEmpty()) Quiet("Co to znaczy dla Ciebie? Znaczenie może się zmieniać, wcześniejsze zostają.")
        Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { meanings.take(if (earlier) meanings.size else 1).forEach { NoteText(it) } }
        if (meanings.size > 1) TextLink(if (earlier) "Ukryj wcześniejsze znaczenia" else "Pokaż wcześniejsze znaczenia (${meanings.size - 1})") { earlier = !earlier }
    }
    Section("Własne skojarzenia", onAdd = { onWrite(Writing.Association) }, addLabel = "Dodaj skojarzenie") {
        val associations = journal.associationsOf(id)
        if (associations.isEmpty()) Quiet("Co Ci to przypomina?")
        Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { associations.forEach { NoteText(it) } }
    }
    Section("Powiązane symbole i motywy") {
        val related = journal.relatedTo(id)
        related.forEach { (other, link) ->
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onElement(other.id) }.heightIn(min = 48.dp).padding(vertical = BESIDE)) {
                Column {
                    Text(other.name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                    Quiet(listOfNotNull(other.kind.label, link.why).joinToString(" · "))
                }
            }
        }
        val others = remember(journal, id) { ElementKind.entries.flatMap { kind -> journal.atlas(kind).map { it.first } }.filter { it.id != id }.map { Tieable(it.id, it.name, it.kind.label) } }
        if (others.isEmpty()) Quiet("Tu połączysz to hasło z innymi.")
        else Choosing("Wybierz powiązane hasła", others, related.mapTo(LinkedHashSet()) { it.first.id }) { scope.launch { store.relate(id, it) } }
    }
    val hypotheses = journal.hypothesesOf(id)
    if (hypotheses.isNotEmpty()) Section("Hipotezy agenta") {
        Quiet("To przypuszczenia czatu, a nie Twoje słowa.", Modifier.padding(bottom = BESIDE))
        Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) { hypotheses.forEach { NoteText(it) } }
    }
    val feelings = journal.dreamsWith(id).flatMap { feelingsIn(it, journal) }.distinct()
    Section("Emocje z tych snów") { if (feelings.isEmpty()) Quiet("Nieokreślone") else Wrapped { feelings.forEach { Tag(it) } } }
    Section("Tradycja i psychologia") { Quiet("Tu będzie miejsce na notatki o ujęciu jungowskim i kulturowym, zawsze oddzielone od Twojego znaczenia. W przygotowaniu.") }
}

private fun feelingsIn(dream: Dream, journal: Journal) = (journal.feelingsOf(dream.id, Phase.During) + journal.feelingsOf(dream.id, Phase.After)).map { it.name }.distinct()

@Composable
private fun MomentRow(moment: Moment, journal: Journal, onOpen: (String) -> Unit, onRitual: (String) -> Unit, onSynchronicity: (String) -> Unit, onInsight: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    class Shown(val where: String, val text: String, val open: (() -> Unit)?)
    val shown = when (moment) {
        is Moment.InDream -> Shown("Sen", journal.nameOf(moment.dream)) { onOpen(moment.dream.id) }
        is Moment.InRitual -> Shown("Rytuał · ${moment.ritual.status.label.lowercase()}", moment.ritual.name) { onRitual(moment.ritual.id) }
        is Moment.InSynchronicity -> Shown("Synchroniczność", moment.synchronicity.name) { onSynchronicity(moment.synchronicity.id) }
        is Moment.Awake -> Shown("Na jawie", moment.note.text, null)
        is Moment.Meant -> Shown(
            if (moment.note.kind == NoteKind.Motto) (if (moment.first) "Zdanie przewodnie" else "Nowe zdanie przewodnie") else if (moment.first) "Pierwsze znaczenie" else "Nowe znaczenie", moment.note.text, null,
        )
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
            if (moment is Moment.InDream) AroundDream(moment.dream, journal, onInsight)
        }
    }
}

/** What the user felt in a dream, and what was understood from it, to see beside the history. */
@Composable
private fun AroundDream(dream: Dream, journal: Journal, onInsight: (String) -> Unit) {
    val feelings = feelingsIn(dream, journal)
    if (feelings.isNotEmpty()) Text(feelings.joinToString(", "), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
    val interpretations = journal.notesOf(dream.id, NoteKind.Interpretation)
    val insights = journal.insightsWith(dream.id)
    if (interpretations.isEmpty() && insights.isEmpty()) return
    var shown by rememberSaveable { mutableStateOf(false) }
    val label = listOfNotNull("interpretacje (${interpretations.size})".takeIf { interpretations.isNotEmpty() }, "odkrycia (${insights.size})".takeIf { insights.isNotEmpty() }).joinToString(" i ")
    TextLink((if (shown) "Ukryj " else "Pokaż ") + label) { shown = !shown }
    if (shown) Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
        interpretations.forEach { NoteText(it) }
        insights.forEach { one -> TextLink("Odkrycie: ${one.name}") { onInsight(one.id) } }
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

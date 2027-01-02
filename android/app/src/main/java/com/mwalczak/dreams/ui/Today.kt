package com.mwalczak.dreams.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.FeelingDraft
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Mood
import com.mwalczak.dreams.data.NoteKind
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.launch

/** Today, also after the app was left open for the night. */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { today = LocalDate.now() }
    return today
}

@Composable
fun TodayScreen(journal: Journal, store: JournalStore, proposed: Int, onProposed: () -> Unit, onInsights: () -> Unit, onMonth: (YearMonth) -> Unit, onAdd: (EntryKind) -> Unit, onOpen: (String) -> Unit) {
    val today = rememberToday()
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf(false) }
    var feeling by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth()) {
            Hills(Modifier.matchParentSize())
            Column(Modifier.statusBarsPadding().padding(EDGE).padding(bottom = 40.dp)) {
                Text(today.weekday().replaceFirstChar { it.titlecase(POLISH) }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                Text(today.dayAndMonth(), Modifier.semantics { heading() }, style = MaterialTheme.typography.displayMedium)
                Button({ onAdd(EntryKind.Dream) }, Modifier.padding(top = EDGE).fillMaxWidth().heightIn(min = 72.dp), shape = Pebble) {
                    Icon(Icons.Outlined.Edit, null, Modifier.padding(end = 12.dp).size(22.dp))
                    OnButton("Zapisz sen", MaterialTheme.typography.titleLarge)
                }
                TextButton({ onAdd(EntryKind.NotRemembered) }, Modifier.align(Alignment.CenterHorizontally).padding(top = NEAR)) { Text("Nie pamiętam snu") }
            }
        }
        Column(Modifier.padding(horizontal = EDGE).padding(top = BESIDE), Arrangement.spacedBy(APART)) {
            val checkIn = journal.checkInOn(today)
            Section("Jak się teraz czujesz?") {
                if (checkIn == null) {
                    Quiet("Kilka słów o tym, jak jest. Bez ocen.")
                    TextLink("Zapisz samopoczucie") { feeling = true }
                } else {
                    val words = listOfNotNull(checkIn.mood?.label) + journal.feelingsOf(checkIn).map { it.worded }
                    Wrapped { words.forEach { Tag(it) } }
                    TextLink("Zapisz ponownie") { feeling = true }
                }
            }
        }
        val toDecide = journal.toDecide
        val inInsights = journal.proposals.inInsights
        val summaries = journal.proposals.summaries.keys
        if (toDecide.isNotEmpty() || summaries.isNotEmpty() || inInsights > 0 || proposed > 0) {
            Text("Do przejrzenia", Modifier.padding(start = EDGE, end = EDGE, top = APART).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (proposed > 0) Leading("Nowe sny od agenta", "${proposals(proposed)} do przyjęcia lub odrzucenia", onProposed)
            if (inInsights > 0) Leading("Wewnętrzne odkrycia", "${proposals(inInsights)} od agenta", onInsights)
            summaries.forEach { Leading("Podsumowanie: ${it.named()}", "propozycja od agenta", { onMonth(it) }) }
            toDecide.take(3).forEach { DreamRow(it, journal, today, { onOpen(it.id) }, if (it.id in journal.conflicts) "dwie wersje do wyboru" else proposals(journal.proposals.byDream.getValue(it.id)) + " od agenta") }
            if (toDecide.size > 3) Quiet("I jeszcze ${dreams(toDecide.size - 3)}.", Modifier.padding(horizontal = EDGE))
        }
        val latest = journal.latestDream
        Text("Ostatni sen", Modifier.padding(start = EDGE, end = EDGE, top = APART).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (latest == null) Quiet("Tu pojawi się Twój ostatni zapisany sen.", Modifier.padding(horizontal = EDGE, vertical = BESIDE))
        else DreamRow(latest, journal, today, { onOpen(latest.id) })
        Section("Refleksja na dziś", Modifier.padding(horizontal = EDGE).padding(top = GROUPS, bottom = APART), { writing = true }, "Dodaj refleksję") {
            val written = journal.reflectionsOn(today)
            if (written.isEmpty()) {
                Quiet("Co dziś chcesz sobie zostawić?")
                TextLink("Napisz refleksję") { writing = true }
            } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { written.forEach { Text(it.text, style = DreamText) } }
        }
    }
    if (writing) WritingSheet("Refleksja na dziś", "Pisz swobodnie", { writing = false }) { scope.launch { store.addNote(NoteKind.Reflection, it) } }
    if (feeling) MoodSheet({ feeling = false }) { mood, feelings -> scope.launch { store.checkIn(mood, feelings) } }
}

@Composable
private fun MoodSheet(onClose: () -> Unit, onSave: (Mood?, List<FeelingDraft>) -> Unit) {
    var mood by rememberSaveable { mutableStateOf<Mood?>(null) }
    var feelings by remember { mutableStateOf(emptyList<FeelingDraft>()) }
    Sheet("Jak się teraz czujesz?", onClose) {
        Wrapped { Mood.entries.forEach { Choice(it.label, mood == it) { mood = it.takeIf { mood != it } } } }
        Text("Emocje", style = MaterialTheme.typography.titleMedium)
        FeelingPicker(feelings) { feelings = it }
        Button({ onSave(mood, feelings); onClose() }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = mood != null || feelings.isNotEmpty()) { Text("Zapisz") }
    }
}

/** Two soft hills behind the date. */
@Composable
private fun Hills(modifier: Modifier) {
    val far = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
    val near = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
    val ground = MaterialTheme.colorScheme.background
    Canvas(modifier) {
        val (w, h) = size
        drawRect(far)
        drawPath(Path().apply { moveTo(0f, h * .62f); cubicTo(w * .3f, h * .38f, w * .55f, h * .8f, w, h * .42f); lineTo(w, h); lineTo(0f, h); close() }, near)
        drawPath(Path().apply { moveTo(0f, h * .93f); cubicTo(w * .35f, h * 1.02f, w * .6f, h * .82f, w, h * .95f); lineTo(w, h); lineTo(0f, h); close() }, ground)
    }
}

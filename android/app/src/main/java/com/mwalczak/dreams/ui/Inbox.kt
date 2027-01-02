package com.mwalczak.dreams.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwalczak.dreams.data.AcceptedProposal
import com.mwalczak.dreams.data.Decisions
import com.mwalczak.dreams.data.EditedParts
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.ElementLink
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.LeftOut
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Offer
import com.mwalczak.dreams.data.ProposalSort
import com.mwalczak.dreams.data.Record
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.data.Waiting
import com.mwalczak.dreams.data.WholeDream
import com.mwalczak.dreams.data.dreamOf
import com.mwalczak.dreams.inbox.InboxNotice
import java.time.Instant
import java.time.YearMonth
import kotlinx.serialization.json.Json

/** How many wait, by what they are, in the order of the filters. [dreams] are the whole ones. */
fun countedBySort(journal: Journal, dreams: Int): Map<ProposalSort, Int> {
    val offers = journal.offers.groupingBy { it.sort }.eachCount()
    return ProposalSort.entries.associateWith { if (it == ProposalSort.Dreams) dreams else offers[it] ?: 0 }.filterValues { it > 0 }
}

/** On the first screen: how much waits for the user, and the way to it. */
@Composable
fun InboxCard(counts: Map<ProposalSort, Int>, onOpen: () -> Unit) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer) {
    Column(Modifier.padding(GROUPS), Arrangement.spacedBy(BESIDE)) {
        Text("Do akceptacji: ${proposals(counts.values.sum())}", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Text(counts.entries.joinToString(" · ") { (sort, n) -> "${sort.label}: $n" }, style = MaterialTheme.typography.bodyMedium)
        Button(onOpen, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Przejrzyj propozycje") }
    }
}

private inline fun <reified T> jsonSaver() = Saver<T, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })

/** What was asked for and waits for a yes. [others] are another way to do it. */
private class Asked(val title: String, val text: String, val yes: String, val doIt: () -> Unit, val other: Pair<String, () -> Unit>? = null)

/** Everything that the user's agent proposed, in one place. */
@Composable
fun InboxScreen(
    start: ProposalSort?, journal: Journal, store: JournalStore, sync: Sync, notice: InboxNotice, onBack: () -> Unit, onDream: (String) -> Unit, onInsight: (String) -> Unit, onEditInsight: (String) -> Unit, onMonth: (YearMonth) -> Unit, onElement: (String) -> Unit,
) {
    val attempt = rememberAttempt()
    val synced by sync.state.collectAsStateWithLifecycle()
    val queue by sync.queue.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(start) }
    var selected by rememberSaveable(stateSaver = jsonSaver()) { mutableStateOf(emptySet<String>()) }
    var leftOut by rememberSaveable(stateSaver = jsonSaver()) { mutableStateOf(emptyMap<String, LeftOut>()) }
    var edited by rememberSaveable(stateSaver = jsonSaver()) { mutableStateOf(emptyMap<String, EditedParts>()) }
    var done by rememberSaveable { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf<Asked?>(null) }
    val list = rememberLazyListState()

    val signedIn = synced.account != null
    // Also when more came while this is open.
    LaunchedEffect(signedIn, synced.proposed) { if (signedIn && synced.proposed != queue.size) attempt { sync.proposedDreams() } }

    val all = (queue.map(::WholeDream) + journal.offers).sortedWith(compareByDescending<Waiting> { it.at ?: Instant.EPOCH }.thenBy { it.sort })
    val counts = ProposalSort.entries.associateWith { sort -> all.count { it.sort == sort } }
    val visible = all.filter { filter == null || it.sort == filter }
    val chosen = visible.filter { it.id in selected }

    fun decide(some: List<Waiting>, accept: Boolean, texts: Map<String, String> = emptyMap()) = attempt {
        done = null
        val (dreams, offers) = some.partition { it is WholeDream }
        val ids = offers.mapTo(HashSet()) { it.id }
        if (ids.isNotEmpty()) if (accept) store.accept(ids, texts) else store.reject(ids)
        selected = selected - ids
        if (dreams.isNotEmpty()) {
            // Also after a mistake halfway: some may have been decided.
            try {
                sync.decide(if (accept) Decisions(accept = dreams.map { AcceptedProposal(it.id, leftOut[it.id] ?: LeftOut(), edited[it.id] ?: EditedParts()) }) else Decisions(reject = dreams.map { it.id }))
            } finally {
                sync.proposedDreams()
            }
            selected = selected - dreams.mapTo(HashSet()) { it.id }
        }
        done = (if (accept) "Zaakceptowano: " else "Odrzucono: ") + "${proposals(some.size)}."
    }
    fun acceptChosen() {
        val clear = chosen.filter { it !is WholeDream || it.dream.possibleDuplicates.isEmpty() }
        if (clear.size == chosen.size) return decide(chosen, accept = true)
        asked = Asked(
            "Niektóre sny mogą się powtarzać", "Wśród zaznaczonych ${counted(chosen.size - clear.size, "wygląda", "wyglądają", "wygląda")} na wpis, który już jest w dzienniku albo na tej liście.",
            "Akceptuj wszystkie", { decide(chosen, accept = true) }, if (clear.isEmpty()) null else "Akceptuj bez nich (${clear.size})" to { decide(clear, accept = true) },
        )
    }

    Column(Modifier.fillMaxSize()) {
        BackBar("Do akceptacji", onBack)
        LazyColumn(Modifier.weight(1f), list, PaddingValues(start = EDGE, end = EDGE, bottom = APART), verticalArrangement = Arrangement.spacedBy(GROUPS)) {
            item("top") {
                Column(verticalArrangement = Arrangement.spacedBy(BESIDE)) {
                    Quiet("Nic nie trafi do Twojego dziennika, dopóki tego nie zaakceptujesz.")
                    done?.let { Text(it, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyLarge) }
                    Wrong(attempt.problem)
                    if (signedIn && synced.proposed != queue.size) {
                        if (attempt.busy) Quiet("Wczytuję nowe sny…") else TextLink("Wczytaj nowe sny") { attempt { sync.proposedDreams() } }
                    }
                    if (all.isNotEmpty()) Wrapped {
                        Choice("Wszystkie (${all.size})", filter == null) { filter = null }
                        counts.forEach { (sort, n) -> if (n > 0 || filter == sort) Choice("${sort.label} ($n)", filter == sort) { filter = sort.takeIf { filter != sort } } }
                    }
                    if (visible.size > 1) Ticked("Zaznacz wszystkie widoczne (${visible.size})", chosen.size == visible.size) { on ->
                        val ids = visible.mapTo(HashSet()) { it.id }
                        selected = if (on) selected + ids else selected - ids
                    }
                    if (visible.isEmpty() && !attempt.busy) Quiet("Nic nie czeka na Twoją decyzję.")
                }
            }
            items(visible, { it.id }) { one ->
                val select = { on: Boolean -> selected = if (on) selected + one.id else selected - one.id }
                when (one) {
                    is WholeDream -> ProposedDreamCard(
                        one.dream, one.id in selected, select, leftOut[one.id] ?: LeftOut(), { leftOut = leftOut + (one.id to it) }, edited[one.id] ?: EditedParts(), { edited = edited + (one.id to it) },
                        !attempt.busy, onDream, { decide(listOf(one), accept = true) },
                    ) { asked = Asked("Odrzucić ten wpis?", "Jego treść zniknie. Agent nie doda tego samego wpisu ponownie.", "Odrzuć wpis", { decide(listOf(one), accept = false) }) }
                    is Offer -> OfferCard(
                        one, journal, one.id in selected, select, !attempt.busy, onDream, onInsight, onMonth, onElement, { onEditInsight(one.id) },
                        { text -> decide(listOf(one), accept = true, if (text == null) emptyMap() else mapOf(one.id to text)) },
                    ) { decide(listOf(one), accept = false) }
                }
            }
            item("notice") { Column { Divider(Modifier.padding(vertical = BESIDE)); NoticeSwitch(notice) } }
        }
        if (chosen.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = EDGE, vertical = BESIDE), Arrangement.spacedBy(BESIDE), Alignment.CenterVertically) {
                Button(::acceptChosen, Modifier.weight(1f), !attempt.busy) { Text("Akceptuj (${chosen.size})") }
                OutlinedButton({
                    asked = Asked(
                        "Odrzucić ${proposals(chosen.size)}?", "Ich treść zniknie. Tego nie da się cofnąć.", "Odrzuć zaznaczone", { decide(chosen, accept = false) },
                    )
                }, Modifier.weight(1f), !attempt.busy) { Text("Odrzuć (${chosen.size})") }
            }
        }
    }
    asked?.let { question ->
        AlertDialog(
            { asked = null }, { TextButton({ asked = null; question.doIt() }) { Text(question.yes) } },
            dismissButton = {
                question.other?.let { (label, act) -> TextButton({ asked = null; act() }) { Text(label) } }
                TextButton({ asked = null }) { Text("Wróć") }
            },
            title = { Text(question.title) }, text = { Text(question.text) },
        )
    }
}

@Composable
private fun Ticked(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Checkbox(on, null)
    Text(label, style = MaterialTheme.typography.bodyMedium)
}

/** The top of every proposal: what it is and when it came, with a place to select it. */
@Composable
fun OfferHeading(what: String, at: Instant?, selected: Boolean, name: String, onSelect: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox, onValueChange = onSelect).semantics { contentDescription = "Zaznacz: $what, $name" }.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Checkbox(selected, null)
    Column {
        Text(what, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleSmall)
        if (at != null) Text("Zaproponowano ${at.day().long()}", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun OfferCard(
    offer: Offer, journal: Journal, selected: Boolean, onSelect: (Boolean) -> Unit, enabled: Boolean, onDream: (String) -> Unit, onInsight: (String) -> Unit, onMonth: (YearMonth) -> Unit, onElement: (String) -> Unit,
    onEditInsight: () -> Unit, onAccept: (edited: String?) -> Unit, onReject: () -> Unit,
) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
    val record = offer.record
    val worded = worded(record, journal)
    var editing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = GROUPS, vertical = BESIDE), Arrangement.spacedBy(NEAR)) {
        OfferHeading(worded.what, offer.at, selected, worded.text, onSelect)
        if (worded.text.isNotEmpty()) Clipped(worded.text)
        worded.about?.let { Text(it, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall) }
        dreamOf(record)?.let(journal::dream)?.let { dream -> TextLink("Sen: ${journal.nameOf(dream)}, ${dream.day.long()}") { onDream(dream.id) } }
        if (record is Insight) journal.dreamsTied(record.id).forEach { dream -> TextLink("Sen: ${journal.nameOf(dream)}, ${dream.day.long()}") { onDream(dream.id) } }
        if (record is Note) {
            record.aboutId?.let(journal::insight)?.let { TextLink("Odkrycie: ${it.name}") { onInsight(it.id) } }
            if (record.kind == NoteKind.Summary) YearMonth.from(record.day).let { month -> TextLink("Miesiąc: ${month.named()}") { onMonth(month) } }
        }
        elementsOf(record).mapNotNull(journal::anyElement).forEach { one -> TextLink("Hasło: ${one.name}") { onElement(one.id) } }
        DecisionButtons("${worded.what}, ${worded.text}", enabled, { onAccept(null) }, { if (record is Insight) onEditInsight() else editing = true }, onReject)
    }
    if (editing) WritingSheet(worded.what, "", { editing = false }, worded.editable, SAVE_AND_ACCEPT) { onAccept(it) }
}

/** The entries of the atlas that a proposal is about. */
private fun elementsOf(record: Record) = when (record) { is Note -> listOfNotNull(record.elementId); is Element -> listOf(record.id); is ElementLink -> listOf(record.elementId, record.otherId); else -> emptyList() }

/** A long text shows its beginning first. */
@Composable
private fun Clipped(text: String) {
    var whole by rememberSaveable { mutableStateOf(false) }
    var long by remember { mutableStateOf(false) }
    Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = if (whole) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!whole) long = it.hasVisualOverflow })
    if (long) TextLink(if (whole) "Zwiń" else "Pokaż całość") { whole = !whole }
}

/** Whether the phone should tell about new proposals. */
@Composable
fun NoticeSwitch(notice: InboxNotice) {
    val on by notice.on.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var allowed by remember { mutableStateOf(notice.allowed) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = notice.allowed }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = notice.allowed }
    Column(verticalArrangement = Arrangement.spacedBy(NEAR)) {
        Row(
            Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) {
                notice.turn(it)
                if (it && !allowed && Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }.heightIn(min = 48.dp),
            Arrangement.spacedBy(GROUPS), Alignment.CenterVertically,
        ) {
            Text("Powiadamiaj o nowych propozycjach", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(on, null)
        }
        Quiet("Powiadomienie mówi tylko, ile propozycji czeka, a na zablokowanym ekranie nawet tego nie. Może przyjść z opóźnieniem, zwykle do pół godziny.")
        if (on && !allowed) {
            Quiet("Powiadomienia tej aplikacji są wyłączone w telefonie.")
            TextLink("Włącz powiadomienia") { activity?.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)) }
        }
    }
}

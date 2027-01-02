package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Proposals
import java.time.YearMonth
import kotlinx.coroutines.launch

/** What the user, or their agent once accepted, wrote about a whole month. */
@Composable
fun MonthScreen(month: YearMonth, journal: Journal, store: JournalStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var writing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BackBar("Podsumowanie miesiąca", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = EDGE).padding(bottom = APART), Arrangement.spacedBy(APART)) {
            Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) {
                Text(month.named(), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                MonthInNumbers(month, journal.dreams)
            }
            journal.proposals.summaries[month]?.let { waiting ->
                ProposalList(Proposals(notes = waiting), journal, onAccept = { id, edited -> scope.launch { store.accept(setOf(id), if (edited == null) emptyMap() else mapOf(id to edited)) } }) { scope.launch { store.reject(it) } }
            }
            Section("Podsumowania", onAdd = { writing = true }, addLabel = "Dodaj podsumowanie") {
                val written = journal.summariesOf(month)
                if (written.isEmpty()) Quiet("Co wracało w snach w tym miesiącu? Możesz napisać podsumowanie albo poprosić o nie połączony czat.")
                Column(verticalArrangement = Arrangement.spacedBy(GROUPS)) {
                    written.forEach {
                        Column {
                            Text(it.text, style = DreamText)
                            Quiet(listOfNotNull(it.origin?.label, "zapisano " + it.stamp.createdAt.day().long()).joinToString(" · "))
                        }
                    }
                }
            }
        }
    }
    if (writing) WritingSheet("Podsumowanie: ${month.named()}", "Co wracało w snach?", { writing = false }) { scope.launch { store.addNote(NoteKind.Summary, it, day = month.atDay(1)) } }
}

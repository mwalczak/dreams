package com.mwalczak.dreams.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Feeling
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.Recall
import java.time.LocalDate

/** The name of a tab's screen. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)

/** A part of a screen, with what can be added to it. */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, onAdd: (() -> Unit)? = null, addLabel: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (onAdd != null) IconButton(onAdd) { Icon(Icons.Outlined.Add, addLabel, tint = MaterialTheme.colorScheme.primary) }
        }
        content()
    }
}

/** Says less loudly. */
@Composable
fun Quiet(text: String, modifier: Modifier = Modifier) = Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Divider(modifier: Modifier = Modifier) = HorizontalDivider(modifier, color = MaterialTheme.colorScheme.outlineVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Wrapped(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(modifier, Arrangement.spacedBy(BESIDE), Arrangement.spacedBy(0.dp), content = content)

/** A quiet button whose letters start where the text above them does. */
@Composable
fun TextLink(label: String, onClick: () -> Unit) = TextButton(onClick, shape = RectangleShape, contentPadding = PaddingValues(0.dp)) { Text(label) }

/** In the style of a title, but in the colour of the button and not of titles. */
@Composable
fun OnButton(label: String, style: TextStyle) = Text(label, color = LocalContentColor.current, style = style)

/** A chip that is chosen or not. */
@Composable
fun Choice(label: String, chosen: Boolean, onClick: () -> Unit) =
    FilterChip(chosen, onClick, { Text(label, style = MaterialTheme.typography.bodyMedium) }, Modifier.heightIn(min = 40.dp), shape = CircleShape)

/** A word on a soft ground: an emotion, a symbol. */
@Composable
fun Tag(label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.heightIn(min = if (onClick != null) 48.dp else 36.dp), Alignment.Center) {
        Text(
            label,
            Modifier.clip(CircleShape).background(colors.surfaceVariant).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 7.dp),
            colors.onSurface, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

val Feeling.worded get() = name + intensity?.let { " · ${it.label}" }.orEmpty()

/** A row that leads somewhere. */
@Composable
fun Leading(title: String, about: String?, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, end: String? = null) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = EDGE, vertical = 14.dp),
        Arrangement.spacedBy(GROUPS), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(24.dp), MaterialTheme.colorScheme.secondary)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (about != null) Quiet(about)
        }
        if (end != null) Text(end, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A dream on a list. */
@Composable
fun DreamRow(dream: Dream, journal: Journal, today: LocalDate, onClick: () -> Unit, because: String? = null) {
    val colors = MaterialTheme.colorScheme
    val forgotten = dream.kind == EntryKind.NotRemembered
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = EDGE, vertical = 14.dp), Arrangement.spacedBy(NEAR)) {
        val marks = listOfNotNull(
            dream.day.near(today) + if (dream.dayCertain) "" else " (data niepewna)",
            "fragment".takeIf { dream.recall == Recall.Fragment },
        )
        Text(marks.joinToString(" · "), color = colors.tertiary, style = MaterialTheme.typography.bodySmall)
        Text(journal.nameOf(dream), color = if (forgotten) colors.onSurfaceVariant else Color.Unspecified, style = MaterialTheme.typography.titleMedium)
        val text = journal.textOf(dream)
        if (dream.title != null && text.isNotEmpty()) {
            Text(text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val words = because ?: (journal.feelingsOf(dream.id, Phase.During).map { it.name } + journal.elementsOf(dream.id).map { it.name }).distinct().take(4).joinToString(", ")
        if (words.isNotEmpty()) Text(words, color = colors.secondary, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) = TopAppBar(
    { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Wróć") } },
    actions = { actions() },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background),
)

/** A panel at the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = EDGE).imePadding().navigationBarsPadding().padding(bottom = EDGE), Arrangement.spacedBy(GROUPS)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

/** For writing one text. [extra] is shown above the button. */
@Composable
fun WritingSheet(title: String, hint: String, onClose: () -> Unit, start: String = "", save: String = "Zapisz", extra: @Composable ColumnScope.() -> Unit = {}, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start) }
    Sheet(title, onClose) {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 140.dp), placeholder = { Text(hint) }, textStyle = DreamText,
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        extra()
        Button({ onSave(text); onClose() }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = text.isNotBlank()) { Text(save) }
    }
}

/** One line for adding the user's own word. */
@Composable
fun AddWord(label: String, onAdd: (String) -> Unit, modifier: Modifier = Modifier) {
    var word by rememberSaveable { mutableStateOf("") }
    fun add() {
        if (word.isNotBlank()) onAdd(word.trim())
        word = ""
    }
    OutlinedTextField(
        word, { word = it }, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        trailingIcon = { if (word.isNotBlank()) TextButton(::add) { Text("Dodaj") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
    )
}

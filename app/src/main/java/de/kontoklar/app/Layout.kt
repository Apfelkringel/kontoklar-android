package de.kontoklar.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Every distance in the app. The closer two things belong together, the smaller the step. SpacingTest rejects other values. */
internal object Space {
    /** Inside one thing: a text and its explanation. */
    val Tight = 4.dp
    /** Between parts of one thing: icon and label, neighbouring buttons, a row and its line. */
    val Near = 8.dp
    /** Between things: fields, paragraphs, columns. */
    val Block = 12.dp
    /** From the edge of the page. */
    val Page = 20.dp
    /** Before a new section. */
    val Section = 28.dp
}

@Composable
internal fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(icon, null)
    Spacer(Modifier.width(Space.Near))
    Text(text)
}

/** Texts and controls that belong together inside a [FormColumn]. */
@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Space.Tight), content = content)

/** The content of a dialog. It uses the height the screen offers and scrolls beyond that. */
@Composable
internal fun FormColumn(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.Block), content = content)

/**
 * A dialog that manages a list. The button to add an entry stays visible below the list. On a low screen it scrolls
 * with the entries, because the keyboard would leave no room for them.
 */
@Composable
internal fun ListDialog(
    title: String,
    intro: String,
    addLabel: String,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
    emptyText: String?,
    emptyIcon: ImageVector? = null,
    search: @Composable () -> Unit = {},
    entries: LazyListScope.() -> Unit
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title, color = Ink, fontWeight = FontWeight.Bold) },
    text = {
        val lowScreen = LocalConfiguration.current.screenHeightDp < 700
        val addButton = @Composable { OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { ButtonLabel(Icons.Default.Add, addLabel) } }
        Column(verticalArrangement = Arrangement.spacedBy(Space.Block)) {
            search()
            LazyColumn(Modifier.weight(1f, fill = false)) {
                item { Text(intro, Modifier.padding(bottom = Space.Block), color = Muted, fontSize = 12.sp) }
                if (lowScreen) item { Box(Modifier.padding(bottom = Space.Block)) { addButton() } }
                if (emptyText == null) entries()
                else item {
                    Column(Modifier.fillMaxWidth().padding(vertical = Space.Page), Arrangement.spacedBy(Space.Near), Alignment.CenterHorizontally) {
                        if (emptyIcon != null) Icon(emptyIcon, null, Modifier.size(32.dp), tint = Forest)
                        Text(emptyText, color = Ink, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (!lowScreen) addButton()
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } }
)

/** An entry of a [ListDialog], set apart by the same line as the rows of a page. */
@Composable
internal fun ListEntry(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) =
    Column(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)) {
        HorizontalDivider(color = Hairline)
        Column(Modifier.fillMaxWidth().padding(vertical = Space.Near), verticalArrangement = Arrangement.spacedBy(Space.Tight), content = content)
    }

/** Icon buttons on the left and the next step on the right. The step gets its own line before its text would have to break. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryActions(icons: @Composable RowScope.() -> Unit, step: @Composable () -> Unit) = Layout(
    listOf({ Row(content = icons) }, { FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.Near, Alignment.End)) { step() } })
) { (iconRow, stepRow), constraints ->
    val left = iconRow.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
    val right = stepRow.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
    val ownLine = left.width + right.width > constraints.maxWidth
    val height = if (ownLine) left.height + right.height else maxOf(left.height, right.height)
    layout(constraints.maxWidth, height) {
        // An icon button is 12 dp wider than its icon on each side. This puts the first icon below the text.
        left.place(-Space.Block.roundToPx(), 0)
        right.place(constraints.maxWidth - right.width, if (ownLine) left.height else (height - right.height) / 2)
    }
}

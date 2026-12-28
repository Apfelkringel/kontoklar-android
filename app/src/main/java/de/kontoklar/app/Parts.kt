package de.kontoklar.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

/** Keeps the last row above the button that adds an entry. */
private val AddButtonHeight = 96.dp

/** Every page is one column on the canvas: a sentence, then headings and rows. */
internal val PagePadding = PaddingValues(start = Space.Page, end = Space.Page, top = Space.Near, bottom = AddButtonHeight)

@Composable
internal fun toneColor(tone: Tone): Color = when (tone) {
    Tone.Plain -> Ink
    Tone.Good -> Forest
    Tone.Late -> Late
}

@Composable
internal fun Sentence(words: List<Words>, modifier: Modifier = Modifier) {
    val text = buildAnnotatedString {
        words.forEach { word ->
            withStyle(SpanStyle(color = toneColor(word.tone), fontWeight = if (word.tone == Tone.Plain) FontWeight.Medium else FontWeight.Bold)) { append(word.text.replace(" €", "\u00A0€")) }
        }
    }
    Text(text, modifier.padding(top = Space.Block, bottom = Space.Block), fontSize = 26.sp, lineHeight = 34.sp)
}

@Composable
internal fun Heading(title: String, trailing: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = Space.Section, bottom = Space.Near), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.Block)) {
        Text(title, Modifier.weight(1f).semantics { heading() }, color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (trailing.isNotEmpty()) Text(trailing, color = Muted, fontSize = 13.sp)
    }
}

@Composable
internal fun Line(title: String, amount: String, subtitle: String = "", amountTone: Tone = Tone.Plain, subtitleTone: Color = Muted, onClick: (() -> Unit)? = null) {
    Column(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)) {
        HorizontalDivider(color = Hairline)
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = Space.Near), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Block)) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Ink, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, color = subtitleTone, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (amount.isNotEmpty()) Text(amount, color = toneColor(amountTone), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, softWrap = false)
        }
    }
}

@Composable
internal fun Note(text: String) = Text(text, Modifier.padding(vertical = Space.Near), color = Muted, fontSize = 13.sp)

/** A list with a search text for each entry. The texts are only built once somebody searches. */
internal class Searchable<T>(val items: List<T>, text: (T) -> String) {
    private val texts by lazy(LazyThreadSafetyMode.NONE) { items.map { text(it).lowercase() } }

    fun matching(query: String): List<T> {
        val wanted = query.trim().lowercase()
        return if (wanted.isEmpty()) items else items.filterIndexed { index, _ -> wanted in texts[index] }
    }
}

@Composable
internal fun SearchField(query: String, onChange: (String) -> Unit, label: String) = OutlinedTextField(
    value = query,
    onValueChange = onChange,
    modifier = Modifier.fillMaxWidth().padding(top = Space.Page),
    singleLine = true,
    leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, "Suche löschen", tint = Muted) } },
    label = { Text(label) }
)

@Composable
internal fun YearHeading(title: String, year: Int, onYear: (Int) -> Unit) {
    val last = LocalDate.now().year
    Row(Modifier.fillMaxWidth().padding(top = Space.Page), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        IconButton(onClick = { onYear(year - 1) }) { Icon(Icons.Default.ChevronLeft, "Vorjahr", tint = Forest) }
        IconButton(onClick = { onYear(year + 1) }, enabled = year < last) { Icon(Icons.Default.ChevronRight, "Folgejahr", tint = if (year < last) Forest else Hairline) }
    }
}

package de.kontoklar.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val germanText = TextStyle(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph, localeList = LocaleList("de"))

@Composable
internal fun KontoKlarTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val palette = if (dark) NightPalette else DayPalette
    val activity = LocalActivity.current as? ComponentActivity
    LaunchedEffect(dark) { activity?.enableEdgeToEdge() }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.colorScheme(dark),
            typography = Typography(
                bodyLarge = germanText.copy(fontSize = 16.sp),
                bodyMedium = germanText.copy(fontSize = 14.sp),
                headlineSmall = Typography().headlineSmall.copy(fontWeight = FontWeight.Bold) // the title of a dialog
            ),
            content = content
        )
    }
}

private val germanDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")

/** Shows a stored ISO date the German way. Anything unreadable stays as it is. */
internal fun formatDate(isoDate: String): String =
    runCatching { LocalDate.parse(isoDate).format(germanDate) }.getOrDefault(isoDate)

/** Picks a date from a calendar. [isoDate] keeps the stored form (2026-12-23). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(isoDate: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var pickerOpen by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    LaunchedEffect(interactions) {
        interactions.interactions.collect { if (it is PressInteraction.Release) pickerOpen = true }
    }
    OutlinedTextField(
        value = formatDate(isoDate),
        onValueChange = {},
        modifier = modifier,
        readOnly = true,
        singleLine = true,
        label = { Text(label) },
        trailingIcon = { IconButton(onClick = { pickerOpen = true }) { Icon(Icons.Default.CalendarMonth, "$label auswählen", tint = Forest) } },
        interactionSource = interactions
    )
    if (pickerOpen) {
        val selected = runCatching { LocalDate.parse(isoDate) }.getOrNull()?.takeIf { it.year in DatePickerDefaults.YearRange } ?: LocalDate.now()
        val state = rememberDatePickerState(initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickerOpen = false },
            // The dialog measures itself against the whole screen, including the system bars.
            modifier = Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp - 72).dp),
            confirmButton = {
                TextButton(
                    enabled = state.selectedDateMillis != null,
                    onClick = {
                        state.selectedDateMillis?.let { onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                        pickerOpen = false
                    }
                ) { Text("Übernehmen") }
            },
            dismissButton = { TextButton(onClick = { pickerOpen = false }) { Text("Abbrechen") } }
        ) { DatePicker(state, Modifier.verticalScroll(rememberScrollState())) }
    }
}

internal val MoneyKeyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)

/** Entries of a DropdownMenu. The menu measures all its content before it opens, so a long list gets a fixed size and builds only the visible part. */
@Composable
internal fun <T> MenuEntries(entries: List<T>, entry: @Composable (T) -> Unit) {
    if (entries.size <= 20) return entries.forEach { entry(it) }
    // Leaves the menu's margin of 48 dp and padding of 8 dp at both ends. 20 entries of 48 dp always fill the rest.
    val height = (LocalConfiguration.current.screenHeightDp - 112).coerceIn(48, 20 * 48)
    LazyColumn(Modifier.size(280.dp, height.dp)) { items(entries) { entry(it) } }
}

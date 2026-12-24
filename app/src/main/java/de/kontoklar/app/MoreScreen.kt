package de.kontoklar.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlin.coroutines.cancellation.CancellationException

internal enum class MenuTarget { Taxes, Customers, Offers, Products, Projects, RecurringInvoices, RecurringExpenses, Documents, Share, Settings, Help }

private enum class MorePage { Menu, ReleaseNotes, Licenses }

private val libraries = listOf(
    "KontoKlar" to "Apache License 2.0, Copyright 2026 KontoKlar",
    "Jetpack Compose · AndroidX · Material 3" to "Apache License 2.0",
    "PDFBox-Android (com.tom-roush)" to "Apache License 2.0",
    "ML Kit Text Recognition (Google)" to "ML Kit Terms of Service",
    "JUnit (Tests)" to "Eclipse Public License 1.0",
    "kXML 2 (Tests)" to "MIT License / Public Domain"
)

@Composable
internal fun MoreScreen(profile: BusinessProfile, update: AppUpdate, onOpen: (MenuTarget) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(MorePage.Menu) }
    val back = { shown = MorePage.Menu }
    BackHandler(enabled = shown != MorePage.Menu, onBack = back)
    when (shown) {
        MorePage.ReleaseNotes -> ReleaseHistory(back)
        MorePage.Licenses -> LazyColumn(contentPadding = PagePadding) {
            item { SubpageTitle(stringResource(R.string.menu_licenses), back) }
            items(libraries) { (name, license) -> Line(name, "", license) }
        }
        MorePage.Menu -> LazyColumn(contentPadding = PagePadding) {
            item {
                Heading("Arbeiten")
                Line("Steuern", "", "Umsatzsteuer, Zahlungen und Termine") { onOpen(MenuTarget.Taxes) }
                Line("Kunden", "") { onOpen(MenuTarget.Customers) }
                Line("Angebote", "") { onOpen(MenuTarget.Offers) }
                Line("Projekte", "", "Arbeitszeit, Umsatz und Kosten") { onOpen(MenuTarget.Projects) }
                Line("Produkte und Leistungen", "", "Vorlagen für deine Rechnungen") { onOpen(MenuTarget.Products) }
            }
            item {
                Heading("Wiederkehrend")
                Line("Rechnungen", "") { onOpen(MenuTarget.RecurringInvoices) }
                Line("Ausgaben", "") { onOpen(MenuTarget.RecurringExpenses) }
            }
            item {
                Heading("Daten")
                Line("Mit Steuerberater teilen", "", "Rechnungen, Belege und Buchungen als Datei") { onOpen(MenuTarget.Share) }
                Line(stringResource(R.string.menu_documents), "", "Sichern, wiederherstellen oder löschen") { onOpen(MenuTarget.Documents) }
                Line(stringResource(R.string.menu_settings), "", listOf(profile.businessName.ifBlank { profile.contactName }, "Absender, Steuern und Bankverbindung").filter(String::isNotBlank).joinToString(" · ")) { onOpen(MenuTarget.Settings) }
            }
            item {
                Heading("Über KontoKlar")
                AppUpdateCard(update)
                Line(stringResource(R.string.menu_release_notes), "") { shown = MorePage.ReleaseNotes }
                Line(stringResource(R.string.menu_help), "") { onOpen(MenuTarget.Help) }
                Line(stringResource(R.string.menu_licenses), "") { shown = MorePage.Licenses }
            }
        }
    }
}

@Composable
private fun ReleaseHistory(onBack: () -> Unit) {
    val context = LocalContext.current
    val history by produceState<Result<List<ReleaseHistoryEntry>>?>(null) {
        value = runCatching { fetchReleaseHistory(10) }.onFailure { if (it is CancellationException) throw it }
    }
    LazyColumn(contentPadding = PagePadding) {
        item { SubpageTitle(stringResource(R.string.menu_release_notes), onBack) }
        val entries = history?.getOrNull()
        when {
            history == null -> item { Note("Versionshinweise werden geladen …") }
            entries == null -> item { Note(history?.exceptionOrNull()?.message ?: "Versionshinweise konnten nicht geladen werden.") }
            entries.isEmpty() -> item { Note("Es gibt noch keine Versionshinweise.") }
            else -> items(entries, key = { it.version + it.publishedAt }) { entry ->
                Heading("Version ${entry.version}", formatDate(entry.publishedAt.take(10)))
                Text(entry.notes.ifBlank { "Keine Beschreibung vorhanden." }, color = Ink)
                if (entry.apkUrl.isNotBlank()) TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.apkUrl))) } }) { Text("Installationsdatei öffnen") }
            }
        }
    }
}

@Composable
private fun SubpageTitle(title: String, onBack: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.titleMedium)
    TextButton(onClick = onBack) { Text(stringResource(R.string.action_close)) }
}

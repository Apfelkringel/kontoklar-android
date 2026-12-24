package de.kontoklar.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** The provider connection as the screen shows it, or nothing when this build has no provider. */
internal class LiveBankingUi(
    val institutions: List<BankingInstitution>,
    val connections: List<LiveBankConnection>,
    val busy: Boolean,
    val message: String?,
    val onConnect: (BankingInstitution?, List<String>) -> Unit,
    val onRefresh: () -> Unit,
    val onSync: (LiveBankConnection) -> Unit,
    val onDelete: (LiveBankConnection) -> Unit,
    val onDeleteProfile: () -> Unit
)

private enum class BookingFilter(val label: String, val accepts: (BankTransaction) -> Boolean) {
    All("Alle", { true }),
    Income("Eingänge", { it.amountCents > 0 }),
    Spending("Ausgänge", { it.amountCents < 0 }),
    Open("Nicht zugeordnet", { it.matchedInvoiceId == null && it.matchedExpenseId == null && it.userClassification.isBlank() })
}

private const val MATCHES_SHOWN_FIRST = 5

internal fun bankingSentence(transactions: List<BankTransaction>, matches: BankMatches): List<Words> = when {
    transactions.isEmpty() -> listOf(Words("Hol deinen Kontoauszug herein. KontoKlar findet die Rechnungen und Belege dazu."))
    matches.size == 1 -> listOf(Words("Eine Buchung", Tone.Good), Words(" passt zu deinen Einträgen. Ordne sie mit einem Tipp zu."))
    matches.size > 1 -> listOf(Words("${matches.size} Buchungen", Tone.Good), Words(" passen zu deinen Einträgen. Ordne sie mit einem Tipp zu."))
    else -> listOf(Words("Alles zugeordnet,", Tone.Good), Words(" was sich zuordnen lässt."))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BankingScreen(
    transactions: List<BankTransaction>,
    accounts: List<BankAccountSummary>,
    securities: List<BankSecurityPosition>,
    invoices: List<Invoice>,
    expenses: List<Expense>,
    matches: BankMatches,
    live: LiveBankingUi?,
    onImportStatement: () -> Unit,
    onConnectComdirect: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onMatchInvoice: (BankTransaction, Invoice) -> Unit,
    onMatchExpense: (BankTransaction, Expense) -> Unit,
    onClassifyTransaction: (BankTransaction, String) -> Unit,
    onDeleteTransaction: (BankTransaction) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(BookingFilter.All) }
    var allMatchesShown by rememberSaveable { mutableStateOf(false) }
    var guideOpen by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var toMatch by remember { mutableStateOf<BankTransaction?>(null) }

    val searchable = remember(transactions) {
        transactions.sortedByDescending(BankTransaction::date).map {
            it to listOf(it.counterparty, it.description, it.reference, it.accountIban, it.date, formatDate(it.date), formatEuro(it.amountCents), it.userClassification).joinToString("\n").lowercase()
        }
    }
    val months = remember(searchable, query, filter) {
        val wanted = query.trim().lowercase()
        searchable.filter { filter.accepts(it.first) && wanted in it.second }.map { it.first }.groupBy { it.date.take(7) }
    }
    val matching = remember(searchable, matches) { searchable.map { it.first }.filter { it in matches } }
    val invoicesById = remember(invoices) { invoices.associateBy(Invoice::id) }
    val expensesById = remember(expenses) { expenses.associateBy(Expense::id) }

    if (guideOpen) StatementGuide(onDismiss = { guideOpen = false }, onOpenUrl = onOpenUrl)
    toMatch?.let { transaction ->
        val dismiss = { toMatch = null }
        val invoice = matches.invoiceFor(transaction)
        val expense = matches.expenseFor(transaction)
        if (invoice != null) ConfirmMatch(
            "Zahlung zuordnen?",
            "${transaction.counterparty} hat ${formatEuro(transaction.amountCents)} überwiesen. Den Betrag der Rechnung ${invoice.number} zuordnen? Offener Rest danach: ${formatEuro(invoiceOutstandingCents(invoice) - transaction.amountCents)}.",
            onConfirm = { onMatchInvoice(transaction, invoice) }, onDismiss = dismiss
        ) else if (expense != null) ConfirmMatch(
            "Ausgabe zuordnen?",
            "Die Abbuchung von ${transaction.counterparty} über ${formatEuro(-transaction.amountCents)} passt zum Beleg „${expense.merchant}“ vom ${formatDate(expense.date)}. Beträge und Steuerangaben bleiben unverändert.",
            onConfirm = { onMatchExpense(transaction, expense) }, onDismiss = dismiss
        )
    }
    transactions.firstOrNull { it.id == selectedId }?.let { transaction ->
        BookingDialog(
            transaction, bookingState(transaction, invoicesById, expensesById),
            suggestion = matches.invoiceFor(transaction)?.let { "Rechnung ${it.number} zuordnen" } ?: matches.expenseFor(transaction)?.let { "Ausgabe ${it.merchant} zuordnen" },
            onMatch = { selectedId = null; toMatch = transaction },
            onClassify = { onClassifyTransaction(transaction, it) },
            onDelete = { selectedId = null; onDeleteTransaction(transaction) },
            onDismiss = { selectedId = null }
        )
    }

    LazyColumn(contentPadding = PagePadding) {
        item {
            Sentence(bankingSentence(transactions, matches))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onImportStatement) { Text("Kontoauszug importieren") }
                OutlinedButton(onClick = onConnectComdirect) { Text("comdirect direkt abrufen") }
                TextButton(onClick = { guideOpen = true }) { Text("Anleitung") }
            }
        }
        if (matching.isNotEmpty()) {
            item { Heading("Passt zusammen") }
            items(if (allMatchesShown) matching else matching.take(MATCHES_SHOWN_FIRST), key = { "match-${it.id}" }) { transaction ->
                val target = matches.invoiceFor(transaction)?.let { "Rechnung ${it.number}" } ?: matches.expenseFor(transaction)?.let { "Beleg ${it.merchant}, ${formatDate(it.date)}" }.orEmpty()
                Line(transaction.counterparty, signedEuro(transaction.amountCents), "${formatDate(transaction.date)} · $target", if (transaction.amountCents > 0) Tone.Good else Tone.Plain, Forest) { toMatch = transaction }
            }
            if (!allMatchesShown && matching.size > MATCHES_SHOWN_FIRST) item { TextButton(onClick = { allMatchesShown = true }) { Text("Alle ${matching.size} zeigen") } }
        }
        if (accounts.isNotEmpty() || securities.isNotEmpty()) item { Holdings(accounts, securities) }
        if (transactions.isNotEmpty()) {
            item { SearchField(query, { query = it }, "Buchungen durchsuchen") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BookingFilter.entries.forEach { option -> FilterChip(filter == option, { filter = option }, { Text(option.label) }) }
                }
            }
            if (months.isEmpty()) item { Note(if (query.isBlank()) "In dieser Auswahl gibt es keine Buchung." else "Keine Buchung passt zu „${query.trim()}“.") }
        }
        months.forEach { (month, bookings) ->
            item(key = month) {
                Heading(monthTitle("$month-01"), "+${formatEuro(bookings.sumOf { it.amountCents.coerceAtLeast(0) })}   −${formatEuro(-bookings.sumOf { it.amountCents.coerceAtMost(0) })}")
                Note(monthNote(bookings))
            }
            items(bookings, key = BankTransaction::id) { transaction ->
                Line(
                    transaction.counterparty, signedEuro(transaction.amountCents),
                    listOf(formatDate(transaction.date), bookingState(transaction, invoicesById, expensesById) ?: transaction.description).filter(String::isNotBlank).joinToString(" · "),
                    if (transaction.amountCents > 0) Tone.Good else Tone.Plain
                ) { selectedId = transaction.id }
            }
        }
        if (live != null) item { LiveConnections(live) }
        item { Note("KontoKlar liest nur und bewegt kein Geld. Deine Auszüge bleiben auf diesem Gerät.") }
    }
}

/** The balance of a month and how often each own label was used in it. */
internal fun monthNote(bookings: List<BankTransaction>): String {
    val labels = bookings.filter { it.userClassification.isNotBlank() }.groupingBy(BankTransaction::userClassification).eachCount()
    return (listOf("Saldo ${signedEuro(bookings.sumOf(BankTransaction::amountCents))}") + labels.entries.sortedByDescending { it.value }.map { "${it.key}: ${it.value}" }).joinToString("\n")
}

private fun signedEuro(cents: Long) = (if (cents > 0) "+" else "") + formatEuro(cents).replace('-', '−')

private fun bookingState(transaction: BankTransaction, invoices: Map<String, Invoice>, expenses: Map<String, Expense>): String? = when {
    transaction.matchedExpenseId != null -> expenses[transaction.matchedExpenseId]?.let { "Beleg ${it.merchant}" } ?: "Zugeordnete Ausgabe nicht mehr vorhanden"
    transaction.matchedInvoiceId != null -> invoices[transaction.matchedInvoiceId]?.let { "Rechnung ${it.number}" } ?: "Zugeordnete Rechnung nicht mehr vorhanden"
    else -> transaction.userClassification.ifBlank { null }
}

@Composable
private fun ConfirmMatch(title: String, body: String, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(body) },
    confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text("Zuordnen") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookingDialog(
    transaction: BankTransaction, state: String?, suggestion: String?,
    onMatch: () -> Unit, onClassify: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) return AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Buchung löschen?") },
        text = { Text("Die Buchung von ${transaction.counterparty} über ${signedEuro(transaction.amountCents)} wird von diesem Gerät entfernt. Ein erneuter Import holt sie zurück.") },
        confirmButton = { TextButton(onClick = onDelete) { Text("Löschen", color = Late) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
    )
    val undecided = transaction.matchedInvoiceId == null && transaction.matchedExpenseId == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(transaction.counterparty) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(signedEuro(transaction.amountCents), color = if (transaction.amountCents > 0) Forest else Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(listOf(formatDate(transaction.date), transaction.description).filter(String::isNotBlank).joinToString("\n"), color = Ink)
                listOf("Referenz" to transaction.reference, "Konto" to transaction.accountIban).filter { it.second.isNotBlank() }
                    .forEach { (label, value) -> Text("$label: $value", color = Muted, fontSize = 13.sp) }
                if (state != null && !undecided) Text("Zugeordnet: $state", color = Forest, fontWeight = FontWeight.SemiBold)
                if (suggestion != null) Button(onClick = onMatch, Modifier.fillMaxWidth()) { Text(suggestion) }
                if (undecided) {
                    HorizontalDivider(color = Hairline)
                    Text(if (suggestion == null) "Selbst kennzeichnen" else "Oder selbst kennzeichnen", color = Ink, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BANK_TRANSACTION_CLASSIFICATIONS.forEach { label ->
                            val chosen = transaction.userClassification == label
                            FilterChip(chosen, { onClassify(if (chosen) "" else label) }, { Text(label, Modifier.padding(vertical = 6.dp)) })
                        }
                    }
                    Text("Nur eine Sortierhilfe ohne Wirkung auf Steuerwerte.", color = Muted, fontSize = 13.sp)
                    TextButton(onClick = { confirmDelete = true }) { Text("Buchung löschen", color = Late) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fertig") } }
    )
}

@Composable
private fun StatementGuide(onDismiss: () -> Unit, onOpenUrl: (String) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("So bekommst du die Datei") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GuideStep("C24", "Im Webbanking den Kontoauszug als CSV, Excel oder PDF exportieren.", "C24-Hinweise öffnen") { onOpenUrl("https://hilfe.c24.de/hc/de/articles/360017014279-Wie-ist-PSD2-bei-der-C24-Bank-umgesetzt") }
            GuideStep("comdirect", "Umsätze als CSV exportieren oder den Finanzreport als PDF laden. Oder das Konto auf der Bankseite direkt abrufen.", null) {}
            GuideStep("Trade Republic", "In der App den Transaktionsexport oder den Kontoauszug als PDF laden.", "Trade-Republic-Hilfe öffnen") { onOpenUrl("https://support.traderepublic.com/de-de/267") }
            GuideStep("Fehlt der Export bei Trade Republic?", "Das kostenlose Programm pytr erzeugt am Computer eine passende CSV-Datei.", "pytr öffnen") { onOpenUrl("https://github.com/pytr-org/pytr") }
            GuideStep("Andere Banken", "CAMT.053, MT940 und die CSV-Dateien von ING, DKB und N26 funktionieren ebenfalls.", null) {}
            Text("Für den Import braucht KontoKlar weder PIN noch TAN.", color = Muted, fontSize = 13.sp)
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } }
)

@Composable
private fun GuideStep(bank: String, step: String, link: String?, onOpen: () -> Unit) {
    Text(bank, color = Ink, fontWeight = FontWeight.Bold)
    Text(step, color = Muted)
    if (link != null) TextButton(onClick = onOpen) { Text(link) }
}

@Composable
private fun Holdings(accounts: List<BankAccountSummary>, securities: List<BankSecurityPosition>) {
    Heading("Konten und Depot")
    accounts.forEach { account ->
        Line(account.name, account.balanceMinor?.let { bankMoney(it, account.currency) }.orEmpty(), if (account.asOfDate.isBlank()) "" else "Stand ${formatDate(account.asOfDate)}")
        securities.filter { it.accountId == account.id }.forEach { position ->
            Line(
                position.name, position.marketValueMinor?.let { bankMoney(it, position.marketValueCurrency) } ?: "ohne Kurs",
                listOf(position.quantityNominal?.let { String.format(Locale.GERMANY, "%,.4f", it).trimEnd('0').trimEnd(',') + if (position.quantityType in setOf("UNIT", "Stück")) " Stück" else " ${position.quantityType}" }.orEmpty(), position.isin, position.quoteDate.takeIf(String::isNotBlank)?.let { "Kurs vom ${formatDate(it)}" }.orEmpty())
                    .filter(String::isNotBlank).joinToString(" · ")
            )
        }
    }
}

private fun bankMoney(minor: Long, currency: String): String =
    if (currency.isBlank() || currency.equals("EUR", ignoreCase = true)) formatEuro(minor) else "${formatEuro(minor).removeSuffix(" €")} $currency"

@Composable
private fun LiveConnections(live: LiveBankingUi) {
    var extraTypes by rememberSaveable { mutableStateOf(listOf("SECURITY")) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Alle Bankfreigaben löschen?") },
        text = { Text("KontoKlar löscht das Profil beim Anbieter finAPI und trennt alle Verbindungen. Importierte Buchungen bleiben auf diesem Gerät. Das lässt sich nicht rückgängig machen.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; live.onDeleteProfile() }) { Text("Profil löschen", color = Late) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
    )
    Heading("Bank direkt verbinden")
    Note("Die Freigabe läuft über finAPI. PIN und TAN gibst du nur dort oder bei deiner Bank ein.")
    live.connections.forEach { connection ->
        Line(connection.bankName, "", connection.status)
        Row {
            TextButton(enabled = !live.busy, onClick = { live.onSync(connection) }) { Text("Umsätze abrufen") }
            TextButton(enabled = !live.busy, onClick = { live.onDelete(connection) }) { Text("Trennen", color = Late) }
        }
    }
    listOf("SAVINGS" to "Spar- und Tagesgeldkonten", "CREDIT_CARD" to "Kreditkarten", "SECURITY" to "Wertpapierdepots").forEach { (type, label) ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Ink, fontSize = 15.sp)
            Switch(type in extraTypes, { on -> extraTypes = if (on) extraTypes + type else extraTypes - type }, enabled = !live.busy)
        }
    }
    val types = listOf("CHECKING") + extraTypes
    live.institutions.forEach { bank ->
        OutlinedButton(onClick = { live.onConnect(bank, types) }, Modifier.fillMaxWidth(), enabled = !live.busy) { Text("${bank.name} verbinden") }
    }
    Button(onClick = { live.onConnect(null, types) }, Modifier.fillMaxWidth(), enabled = !live.busy) { Text("Bank suchen und verbinden") }
    if (live.busy) Note("Verbindung wird verarbeitet …") else live.message?.let { Note(it) }
    Row {
        TextButton(onClick = live.onRefresh, enabled = !live.busy) { Text("Aktualisieren") }
        TextButton(onClick = { confirmDelete = true }, enabled = !live.busy) { Text("Anbieterprofil löschen", color = Late) }
    }
}

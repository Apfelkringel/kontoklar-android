package de.kontoklar.app

import android.Manifest
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

internal val Ink = Color(0xFF172823)
internal val Forest = Color(0xFF176B52)
internal val Mint = Color(0xFFE7F3EC)
internal val Canvas = Color(0xFFF7F8F5)
internal val Muted = Color(0xFF78827D)

class MainActivity : ComponentActivity() {
    private val comdirect by viewModels<ComdirectSession>()
    var resumeVersion by mutableIntStateOf(0)
        private set
    var sharedBankStatementUri by mutableStateOf<Uri?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedBankStatementUri = intent.bankStatementUri()
        setContent { KontoKlarApp(comdirect) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedBankStatementUri = intent.bankStatementUri()
    }

    fun consumeSharedBankStatement(uri: Uri) {
        if (sharedBankStatementUri == uri) sharedBankStatementUri = null
    }

    override fun onResume() {
        super.onResume()
        resumeVersion++
        InvoiceReminderScheduler.reconcile(this, LocalData(this).invoices())
        TaxDeadlineReminderScheduler.reconcile(this, LocalData(this).taxDeadlines())
    }
}

private enum class Page {
    Home,
    Invoices,
    Expenses,
    Taxes,
    More,
    Banking
}

private data class Entry(val title: String, val subtitle: String, val amount: String, val icon: ImageVector, val tint: Color)
private data class InvoiceLineInput(val description: String, val amount: String)

private fun Intent.bankStatementUri(): Uri? = when (action) {
    Intent.ACTION_SEND, Intent.ACTION_VIEW -> getParcelableExtraCompat(Intent.EXTRA_STREAM)
        ?: clipData?.getItemAt(0)?.uri
        ?: data
    else -> null
}

@Suppress("DEPRECATION")
private fun <T : android.os.Parcelable> Intent.getParcelableExtraCompat(key: String): T? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, android.os.Parcelable::class.java) as? T else getParcelableExtra(key)

@Composable
private fun KontoKlarApp(comdirect: ComdirectSession) {
    val context = LocalContext.current
    val resumeVersion = (context as? MainActivity)?.resumeVersion ?: 0
    val store = remember { LocalData(context) }
    var invoices by remember { mutableStateOf(store.invoices()) }
    var invoicePayments by remember { mutableStateOf(store.invoicePayments()) }
    var expenses by remember { mutableStateOf(store.expenses()) }
    var expensePayments by remember { mutableStateOf(store.expensePayments()) }
    var bankTransactions by remember { mutableStateOf(store.bankTransactions()) }
    var bankAccounts by remember { mutableStateOf(store.bankAccounts()) }
    var bankSecurities by remember { mutableStateOf(store.bankSecurities()) }
    val liveBanking = remember { LiveBankingClient(context.applicationContext) }
    var bankInstitutions by remember { mutableStateOf<List<BankingInstitution>>(emptyList()) }
    var liveBankConnections by remember { mutableStateOf<List<LiveBankConnection>>(emptyList()) }
    var awaitingInitialBankSnapshot by rememberSaveable { mutableStateOf(false) }
    var bankingBusy by remember { mutableStateOf(false) }
    var bankingMessage by remember { mutableStateOf<String?>(null) }
    var customers by remember { mutableStateOf(store.customers()) }
    var offers by remember { mutableStateOf(store.offers()) }
    var products by remember { mutableStateOf(store.products()) }
    var projects by remember { mutableStateOf(store.projects()) }
    var timeEntries by remember { mutableStateOf(store.timeEntries()) }
    var taxDeadlines by remember { mutableStateOf(store.taxDeadlines()) }
    var recurringPlans by remember { mutableStateOf(store.recurringInvoicePlans()) }
    var recurringExpensePlans by remember { mutableStateOf(store.recurringExpensePlans()) }
    var profile by remember { mutableStateOf(store.businessProfile()) }
    var selectedInvoice by remember { mutableStateOf<Invoice?>(null) }
    var invoiceToEdit by remember { mutableStateOf<Invoice?>(null) }
    var invoiceToDelete by remember { mutableStateOf<Invoice?>(null) }
    var selectedExpense by remember { mutableStateOf<Expense?>(null) }
    var expenseToEdit by remember { mutableStateOf<Expense?>(null) }
    var expenseToDelete by remember { mutableStateOf<Expense?>(null) }
    var page by remember { mutableStateOf(Page.Home) }
    val navOverview = stringResource(R.string.nav_overview)
    val navInvoices = stringResource(R.string.nav_invoices)
    val navExpenses = stringResource(R.string.nav_expenses)
    val navTaxes = stringResource(R.string.nav_taxes)
    val navMore = stringResource(R.string.nav_more)
    val navBanking = stringResource(R.string.nav_banking)
    val navTitles = mapOf(Page.Home to navOverview, Page.Invoices to navInvoices, Page.Expenses to navExpenses, Page.Taxes to navTaxes, Page.More to navMore, Page.Banking to navBanking)
    val navIcons = mapOf(Page.Home to Icons.Default.Home, Page.Invoices to Icons.Default.ReceiptLong, Page.Expenses to Icons.Default.Payments, Page.Taxes to Icons.Default.AccountBalance, Page.More to Icons.Default.Menu, Page.Banking to Icons.Default.AccountBalanceWallet)
    var dialog by remember { mutableStateOf<String?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var customersOpen by remember { mutableStateOf(false) }
    var productsOpen by remember { mutableStateOf(false) }
    var projectsOpen by remember { mutableStateOf(false) }
    var recurringInvoicesOpen by remember { mutableStateOf(false) }
    var recurringExpensesOpen by remember { mutableStateOf(false) }
    var productEditorOpen by remember { mutableStateOf(false) }
    var editingProduct by remember { mutableStateOf(Product(name = "", unitPriceCents = 0)) }
    var productToDelete by remember { mutableStateOf<Product?>(null) }
    var documentsOpen by remember { mutableStateOf(false) }
    var deleteDataConfirmationOpen by remember { mutableStateOf(false) }
    var supportOpen by remember { mutableStateOf(false) }
    var restoreBackupUri by remember { mutableStateOf<Uri?>(null) }
    var backupPasswordDialog by remember { mutableStateOf(false) }
    var backupPasswordForRestore by remember { mutableStateOf(false) }
    var backupPassword by remember { mutableStateOf("") }
    val driveFolderUri = remember {
        runCatching { Uri.parse(store.backupDriveFolder()) }.getOrNull()?.takeIf { it.toString().isNotBlank() }
    }
    var customerEditorOpen by remember { mutableStateOf(false) }
    var editingCustomer by remember { mutableStateOf(Customer()) }
    var customerToDelete by remember { mutableStateOf<Customer?>(null) }
    var offersOpen by remember { mutableStateOf(false) }
    var offerEditorOpen by remember { mutableStateOf(false) }
    var editingOffer by remember { mutableStateOf(Offer(customer = "", description = "", amountCents = 0)) }
    var offerToDelete by remember { mutableStateOf<Offer?>(null) }
    var pendingInvoiceXml by remember { mutableStateOf<String?>(null) }
    var incomingInvoice by remember { mutableStateOf<ParsedIncomingInvoice?>(null) }
    var incomingInvoiceUri by remember { mutableStateOf<Uri?>(null) }
    var incomingInvoiceError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sharedBankStatementUri = (context as? MainActivity)?.sharedBankStatementUri
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { store.migrateMatchedInvoicePayments() }
        invoicePayments = store.invoicePayments()
        withContext(Dispatchers.IO) { store.migrateMatchedExpensePayments() }
        expensePayments = store.expensePayments()
        withContext(Dispatchers.IO) { cleanupReceiptWorkingCopies(context) }
        val priorExpenses = expenses
        val migrated = withContext(Dispatchers.IO) {
            priorExpenses.map { expense ->
                val rawUri = expense.receiptUri ?: return@map expense
                runCatching { migrateLegacyReceipt(context, Uri.parse(rawUri)) }
                    .getOrNull()?.toString()?.takeIf { it != rawUri }?.let { expense.copy(receiptUri = it) } ?: expense
            }
        }
        if (migrated != priorExpenses) {
            expenses = migrated
            store.saveExpenses(migrated)
        }
    }
    val backupExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        if (destination != null) scope.launch {
            val password = backupPassword.toCharArray()
            backupPassword = ""
            runCatching { withContext(Dispatchers.IO) { exportBackup(context, destination, store, password) } }
                .onSuccess { toast = "Sicherung mit ${expenses.size} Ausgaben und ${invoices.size} Rechnungen erstellt" }
                .onFailure { toast = it.message ?: "Sicherung konnte nicht erstellt werden." }
                .also { password.fill('\u0000') }
        } else backupPassword = ""
    }
    val backupImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null) restoreBackupUri = source
    }
    val driveBackupExportLauncher = rememberLauncherForActivityResult(
        object : ActivityResultContracts.CreateDocument("application/octet-stream") {
            override fun createIntent(context: android.content.Context, input: String): Intent =
                super.createIntent(context, input).apply {
                    driveFolderUri?.let { folder ->
                        runCatching { putExtra(DocumentsContract.EXTRA_INITIAL_URI, folder) }
                    }
                }
        }
    ) { destination ->
        if (destination != null) scope.launch {
            val password = backupPassword.toCharArray()
            backupPassword = ""
            runCatching { withContext(Dispatchers.IO) { exportBackup(context, destination, store, password) } }
                .onSuccess {
                    store.saveBackupDriveFolder(destination)
                    toast = "Verschlüsselte Sicherung im Drive-Ordner gespeichert"
                }
                .onFailure { toast = it.message ?: "Sicherung konnte nicht erstellt werden." }
                .also { password.fill('\u0000') }
        } else backupPassword = ""
    }
    val comdirectCredentials = remember { ComdirectCredentialStore(context) }
    fun openComdirectApiPage() {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.comdirect.de/cms/kontakt-zugaenge-api.html")))
        }.onFailure { toast = "Die comdirect-API-Seite konnte nicht geöffnet werden." }
    }
    fun importBankStatement(source: Uri) {
        scope.launch {
            runCatching {
                runCatching { context.contentResolver.takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(source)?.use { parseBankStatement(it, context.applicationContext) }
                        ?: error("Der Kontoauszug kann nicht gelesen werden.")
                }
            }.onSuccess { statement ->
                val existingIds = bankTransactions.mapTo(hashSetOf(), BankTransaction::id)
                val newTransactions = statement.transactions.filterNot { it.id in existingIds }
                if (statement.securities.isNotEmpty()) {
                    val localAccount = BankAccountSummary(
                        id = LOCAL_TRADE_REPUBLIC_ACCOUNT_ID,
                        connectionId = LOCAL_TRADE_REPUBLIC_CONNECTION_ID,
                        name = "Trade Republic · CSV-Depot",
                        type = "SECURITY",
                        currency = "EUR",
                        balanceMinor = null,
                        asOfDate = statement.securities.maxOfOrNull { it.quoteDate }.orEmpty()
                    )
                    bankAccounts = bankAccounts.filterNot { it.id == localAccount.id } + localAccount
                    bankSecurities = bankSecurities.filterNot { it.connectionId == localAccount.connectionId } + statement.securities
                    store.saveBankAccounts(bankAccounts)
                    store.saveBankSecurities(bankSecurities)
                }
                if (newTransactions.isNotEmpty()) {
                    bankTransactions = newTransactions + bankTransactions
                    store.saveBankTransactions(bankTransactions)
                }
                toast = importResultText(statement, newTransactions.size)
            }.onFailure { toast = it.message ?: "Der Kontoauszug konnte nicht importiert werden." }
        }
    }
    val bankStatementImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null) importBankStatement(source)
    }
    LaunchedEffect(sharedBankStatementUri) {
        sharedBankStatementUri?.let { source ->
            page = Page.Banking
            importBankStatement(source)
            (context as? MainActivity)?.consumeSharedBankStatement(source)
        }
    }
    val incomingInvoiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null) scope.launch {
            runCatching {
                runCatching { context.contentResolver.takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                withContext(Dispatchers.IO) {
                    val name = context.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                    }?.takeIf(String::isNotBlank) ?: source.lastPathSegment?.substringAfterLast('/')?.ifBlank { "E-Rechnung" } ?: "E-Rechnung"
                    context.contentResolver.openInputStream(source)?.use { parseIncomingInvoice(it, name, context.applicationContext) }
                        ?: error("Die ausgewählte Datei kann nicht gelesen werden.")
                }
            }.onSuccess { parsed ->
                incomingInvoiceError = null
                if (expenses.any { it.receiptUri == source.toString() }) toast = "Diese Datei wurde bereits als Ausgabe übernommen."
                else { incomingInvoiceUri = source; incomingInvoice = parsed }
            }.onFailure { incomingInvoiceError = it.message ?: "E-Rechnung konnte nicht importiert werden." }
        }
    }
    val invoiceXmlExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/xml")) { destination ->
        val xml = pendingInvoiceXml
        pendingInvoiceXml = null
        if (destination != null && xml != null) runCatching {
            context.contentResolver.openOutputStream(destination)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(xml) }
                ?: error("Datei konnte nicht geöffnet werden.")
        }.onSuccess { toast = "XRechnung-XML exportiert. Vor dem Versand bitte mit einem offiziellen Validator prüfen." }
            .onFailure { toast = it.message ?: "XML-Export fehlgeschlagen." }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            InvoiceReminderScheduler.reconcile(context, store.invoices())
            TaxDeadlineReminderScheduler.reconcile(context, store.taxDeadlines())
        } else toast = "Rechnungs- und Fristerinnerungen sind aus. Du kannst Mitteilungen später in den Android-Einstellungen erlauben."
    }
    LaunchedEffect(invoices) { InvoiceReminderScheduler.reconcile(context, invoices) }
    LaunchedEffect(taxDeadlines) { TaxDeadlineReminderScheduler.reconcile(context, taxDeadlines) }

    fun persistBankSnapshot(snapshot: LiveBankSnapshot): Int {
        val known = bankTransactions.mapTo(hashSetOf(), BankTransaction::id)
        val fresh = snapshot.transactions.filterNot { it.id in known }
        val merged = fresh + bankTransactions
        // Saved before shown, so a failed save can be repeated without losing the new bookings.
        if (fresh.isNotEmpty()) store.saveBankTransactions(merged)
        bankTransactions = merged
        val accounts = bankAccounts.filterNot { it.connectionId == snapshot.connection.id } + snapshot.accounts
        store.saveBankAccounts(accounts)
        bankAccounts = accounts
        val securities = bankSecurities.filterNot { it.connectionId == snapshot.connection.id } + snapshot.securities
        store.saveBankSecurities(securities)
        bankSecurities = securities
        liveBankConnections = liveBankConnections.map { if (it.id == snapshot.connection.id) snapshot.connection else it }
        return fresh.size
    }

    suspend fun refreshBankConnections() {
        val previousIds = liveBankConnections.mapTo(hashSetOf(), LiveBankConnection::id)
        val (banks, connections) = withContext(Dispatchers.IO) {
            liveBanking.institutions() to liveBanking.connections()
        }
        val justConnected = if (awaitingInitialBankSnapshot) connections.filterNot { it.id in previousIds } else emptyList()
        val initialSnapshots = withContext(Dispatchers.IO) { justConnected.map(liveBanking::snapshot) }
        bankInstitutions = banks
        liveBankConnections = connections
        if (initialSnapshots.isNotEmpty()) {
            val newTransactions = initialSnapshots.sumOf(::persistBankSnapshot)
            awaitingInitialBankSnapshot = false
            val accountCount = initialSnapshots.sumOf { it.accounts.size }
            val positionCount = initialSnapshots.sumOf { it.securities.size }
            bankingMessage = "Bankverbindung eingerichtet: $accountCount Konten, $positionCount Depotpositionen und $newTransactions neue Umsätze geladen."
        } else if (awaitingInitialBankSnapshot) {
            bankingMessage = "Die Freigabe ist zurückgekehrt. Falls die Verbindung noch verarbeitet wird, tippe auf Aktualisieren."
        } else {
            bankingMessage = null
        }
    }

    suspend fun refreshBankConnectionsUntilReady() {
        val maxAttempts = 12
        val retryDelayMillis = 5_000L
        var attempts = 0
        var lastError: String? = null
        while (awaitingInitialBankSnapshot && attempts < maxAttempts) {
            try {
                refreshBankConnections()
                lastError = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error.message ?: "Die Bankverbindung konnte noch nicht gelesen werden."
            }
            if (!awaitingInitialBankSnapshot) return
            attempts++
            bankingMessage = "Die Bankfreigabe wird verarbeitet – automatische Prüfung $attempts/$maxAttempts."
            if (attempts < maxAttempts) delay(retryDelayMillis)
        }
        if (awaitingInitialBankSnapshot) {
            bankingMessage = lastError?.let { "$it Bitte tippe auf Aktualisieren, sobald die Freigabe abgeschlossen ist." }
                ?: "Die Bankfreigabe dauert länger. Tippe auf Aktualisieren, um es erneut zu versuchen."
        }
    }

    LaunchedEffect(page, liveBanking.isConfigured, resumeVersion) {
        if (page == Page.Banking && liveBanking.isConfigured) {
            bankingBusy = true
            try {
                if (awaitingInitialBankSnapshot) refreshBankConnectionsUntilReady()
                else refreshBankConnections()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                bankingMessage = error.message ?: "Banken konnten nicht geladen werden."
            } finally {
                bankingBusy = false
            }
        }
    }
    if (comdirect.open) ComdirectDialog(
        session = comdirect,
        credentialStore = comdirectCredentials,
        onSnapshot = { snapshot ->
            toast = "${persistBankSnapshot(snapshot)} neue Umsätze von comdirect geladen"
        },
        onOpenApiPage = ::openComdirectApiPage,
        onForget = {
            runCatching { comdirectCredentials.delete() }.onSuccess {
                comdirect.close()
                bankAccounts = bankAccounts.filterNot { it.connectionId == COMDIRECT_CONNECTION_ID }
                bankSecurities = bankSecurities.filterNot { it.connectionId == COMDIRECT_CONNECTION_ID }
                store.saveBankAccounts(bankAccounts)
                store.saveBankSecurities(bankSecurities)
                toast = "comdirect entfernt. Geladene Umsätze bleiben erhalten."
            }.onFailure { toast = it.message }
        }
    )
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(toast) { toast?.let { snackbar.showSnackbar(it); toast = null } }

    Scaffold(
        containerColor = Canvas,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
                Page.entries.filterNot { it == Page.Banking }.forEach { item ->
                    NavigationBarItem(
                        selected = page == item || (page == Page.Banking && item == Page.More),
                        onClick = { page = item },
                        icon = { Icon(navIcons[item] ?: Icons.Default.Home, contentDescription = navTitles[item] ?: "") },
                        label = { Text(navTitles[item] ?: "", fontSize = 10.sp) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Forest, selectedTextColor = Forest, indicatorColor = Mint, unselectedIconColor = Muted)
                    )
                }
            }
        },
        floatingActionButton = {
            if (page == Page.Home || page == Page.Invoices || page == Page.Expenses) {
                FloatingActionButton(onClick = { dialog = when (page) { Page.Expenses -> "Beleg erfassen"; else -> "Neue Rechnung" } }, containerColor = Forest, contentColor = Color.White) {
                    Icon(Icons.Default.Add, contentDescription = "Hinzufügen")
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Header(navTitles[page] ?: "", profile)
            when (page) {
                Page.Home -> Dashboard(
                    invoices, expenses, bankTransactions, bankAccounts, bankSecurities,
                    recurringPlans, recurringExpensePlans,
                    onNavigate = { page = it },
                    onOpenRecurringInvoices = { recurringInvoicesOpen = true },
                    onOpenRecurringExpenses = { recurringExpensesOpen = true }
                )
                Page.Invoices -> InvoiceScreen(invoices, onAction = { dialog = it }, onSelect = { selectedInvoice = it })
                Page.Expenses -> ExpenseScreen(expenses, onAction = { action ->
                    if (action == "E-Rechnung empfangen") incomingInvoiceLauncher.launch(arrayOf("*/*")) else dialog = action
                }, onSelect = { selectedExpense = it })
                Page.Taxes -> TaxScreen(invoices = invoices, invoicePayments = invoicePayments, expenses = expenses, expensePayments = expensePayments, deadlines = taxDeadlines, onSaveDeadlines = { updated ->
                    taxDeadlines = updated
                    store.saveTaxDeadlines(updated)
                    if (updated.any { !it.completed } && Build.VERSION.SDK_INT >= 33 &&
                        androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    toast = "Fristenliste aktualisiert"
                }, onAction = { action ->
                    when (action) {
                        "Steuerberater teilen" -> runCatching { shareBookkeepingCsv(context, invoices, expenses, bankTransactions, invoicePayments, expensePayments, projects, timeEntries) }
                            .onFailure { toast = it.message ?: "Export konnte nicht erstellt werden." }
                        "Steuerprofil" -> dialog = "Unternehmensprofil"
                        else -> dialog = action
                    }
                })
                Page.More -> MoreScreen(profile = profile, onAction = { action ->
                    if (action == "Einstellungen" || action == "Unternehmensprofil") dialog = "Unternehmensprofil"
                    else if (action == "Kontoauszüge & Abgleich") page = Page.Banking
                    else if (action == "Steuerübersicht") page = Page.Taxes
                    else if (action == "Hilfe & Support") supportOpen = true
                    else if (action == "Kunden") customersOpen = true
                    else if (action == "Angebote") offersOpen = true
                    else if (action == "Produkte & Dienstleistungen") productsOpen = true
                    else if (action == "Projekte") projectsOpen = true
                    else if (action == "Wiederkehrende Rechnungen") recurringInvoicesOpen = true
                    else if (action == "Wiederkehrende Ausgaben") recurringExpensesOpen = true
                    else if (action == "Dokumente") documentsOpen = true
                    else if (action == "Mit Buchhalter teilen") runCatching { shareBookkeepingCsv(context, invoices, expenses, bankTransactions, invoicePayments, expensePayments, projects, timeEntries) }
                        .onFailure { toast = it.message ?: "Export konnte nicht erstellt werden." }
                    else toast = "$action – wird eingerichtet"
                })
                    Page.Banking -> BankingScreen(
                    transactions = bankTransactions,
                    accounts = bankAccounts,
                    securities = bankSecurities,
                    invoices = invoices,
                    expenses = expenses,
                    bankingConfigured = liveBanking.isConfigured,
                    institutions = bankInstitutions,
                    connections = liveBankConnections,
                    bankingBusy = bankingBusy,
                    bankingMessage = bankingMessage,
                    onConnectBank = { institution, accountTypes ->
                        scope.launch {
                            bankingBusy = true
                            try {
                                val session = withContext(Dispatchers.IO) { liveBanking.connect(institution?.id, accountTypes) }
                                awaitingInitialBankSnapshot = true
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.authorizationUrl)))
                                } catch (error: Exception) {
                                    awaitingInitialBankSnapshot = false
                                    throw error
                                }
                                bankingMessage = if (institution == null) {
                                    "Bankauswahl geöffnet. Wähle deine Bank im sicheren Freigabeformular und kehre danach hierher zurück – KontoKlar prüft die Verbindung automatisch."
                                } else {
                                    "Freigabe bei ${institution.name} geöffnet. Kehre danach hierher zurück – KontoKlar prüft die Verbindung automatisch."
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                bankingMessage = error.message ?: "Bankverbindung konnte nicht gestartet werden."
                            } finally {
                                bankingBusy = false
                            }
                        }
                    },
                    onRefreshConnections = {
                        scope.launch {
                            bankingBusy = true
                            try {
                                if (awaitingInitialBankSnapshot) refreshBankConnectionsUntilReady()
                                else {
                                    refreshBankConnections()
                                    bankingMessage = "Bankverbindungen aktualisiert."
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                bankingMessage = error.message ?: "Verbindungen konnten nicht aktualisiert werden."
                            } finally {
                                bankingBusy = false
                            }
                        }
                    },
                    onSyncConnection = { connection ->
                        scope.launch {
                            bankingBusy = true
                            runCatching { withContext(Dispatchers.IO) { liveBanking.sync(connection) } }
                                .onSuccess { result ->
                                    if (result.authorizationUrl != null) {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.authorizationUrl)))
                                        bankingMessage = "Bitte bestätige die Aktualisierung bei ${connection.bankName} und kehre anschließend zurück."
                                        bankingBusy = false
                                        return@launch
                                    }
                                    val snapshot = result.snapshot
                                    if (snapshot == null) {
                                        bankingMessage = if (result.status == "WEB_FORM_REQUIRED") "Bitte schließe die bereits geöffnete Bankfreigabe ab." else "Bankaktualisierung läuft. Tippe gleich noch einmal auf Sync."
                                        bankingBusy = false
                                        return@launch
                                    }
                                    val freshCount = persistBankSnapshot(snapshot)
                                    bankingMessage = "${freshCount} neue Umsätze von ${connection.bankName} geladen."
                                }
                                .onFailure { bankingMessage = it.message ?: "Bankumsätze konnten nicht synchronisiert werden." }
                            bankingBusy = false
                        }
                    },
                    onDeleteConnection = { connection ->
                        scope.launch {
                            bankingBusy = true
                            runCatching { withContext(Dispatchers.IO) { liveBanking.delete(connection.id) } }
                                .onSuccess {
                                    liveBankConnections = liveBankConnections.filterNot { it.id == connection.id }
                                    bankAccounts = bankAccounts.filterNot { it.connectionId == connection.id }
                                    bankSecurities = bankSecurities.filterNot { it.connectionId == connection.id }
                                    store.saveBankAccounts(bankAccounts)
                                    store.saveBankSecurities(bankSecurities)
                                    bankingMessage = "Verbindung zu ${connection.bankName} getrennt. Bereits importierte Buchungen bleiben lokal erhalten."
                                }
                                .onFailure { bankingMessage = it.message ?: "Bankverbindung konnte nicht getrennt werden." }
                            bankingBusy = false
                        }
                    },
                    onDeleteBankProfile = {
                        scope.launch {
                            bankingBusy = true
                            runCatching {
                                withContext(Dispatchers.IO) { liveBanking.deleteProviderProfile() }
                            }.onSuccess {
                                liveBankConnections = emptyList()
                                bankAccounts = bankAccounts.filter { it.connectionId in setOf(LOCAL_TRADE_REPUBLIC_CONNECTION_ID, COMDIRECT_CONNECTION_ID) }
                                bankSecurities = bankSecurities.filter { it.connectionId in setOf(LOCAL_TRADE_REPUBLIC_CONNECTION_ID, COMDIRECT_CONNECTION_ID) }
                                store.saveBankAccounts(bankAccounts)
                                store.saveBankSecurities(bankSecurities)
                                bankingMessage = "Anbieterprofil und Bankfreigaben gelöscht. Lokal importierte Umsätze bleiben erhalten."
                            }.onFailure { bankingMessage = it.message ?: "Bankprofil konnte nicht gelöscht werden." }
                            bankingBusy = false
                        }
                    },
                    onImportStatement = { bankStatementImportLauncher.launch(arrayOf("application/pdf", "application/xml", "text/xml", "application/camt.053+xml", "text/csv", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "*/*")) },
                    onOpenCommunityUrl = { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure { toast = "Die Anleitung konnte nicht geöffnet werden." }
                    },
                    onConnectComdirect = { comdirect.open = true },
                    onMatchInvoice = { transaction, invoice ->
                        if (transaction.amountCents > 0 && transaction.amountCents <= invoiceOutstandingCents(invoice) && invoice.status != "Entwurf") {
                            runCatching { store.recordInvoicePayment(invoice.id, transaction.amountCents, LocalDate.parse(transaction.date), "Kontoauszug", transaction.id) }
                                .onSuccess { paidInvoice ->
                                    invoices = store.invoices()
                                    invoicePayments = store.invoicePayments()
                                    bankTransactions = store.bankTransactions()
                                    if (paidInvoice.status == "Bezahlt") InvoiceReminderScheduler.cancel(context, invoice.id)
                                    toast = if (paidInvoice.status == "Bezahlt") "Zahlung ${invoice.number} zugeordnet; Rechnung vollständig bezahlt" else "Teilzahlung ${invoice.number} zugeordnet · Rest ${formatEuro(invoiceOutstandingCents(paidInvoice))}"
                                }
                                .onFailure { toast = it.message ?: "Zahlung konnte nicht zugeordnet werden." }
                        }
                    },
                    onMatchExpense = { transaction, expense ->
                        if (transaction.amountCents < 0 && transaction.amountCents != Long.MIN_VALUE && -transaction.amountCents == expense.amountCents && bankTransactions.none { it.id != transaction.id && it.matchedExpenseId == expense.id }) {
                            runCatching { store.recordExpensePayment(expense.id, -transaction.amountCents, LocalDate.parse(transaction.date), "Kontoauszug", transaction.id) }
                                .onSuccess {
                                    expensePayments = store.expensePayments()
                                    bankTransactions = store.bankTransactions()
                                    toast = "Bankabbuchung mit Ausgabe ${expense.merchant} abgeglichen"
                                }
                                .onFailure { toast = it.message ?: "Ausgabezahlung konnte nicht zugeordnet werden." }
                        }
                    },
                    onClassifyTransaction = { transaction, classification ->
                        runCatching { store.updateBankTransactionClassification(transaction.id, classification) }
                            .onSuccess {
                                bankTransactions = store.bankTransactions()
                                toast = if (classification.isBlank()) "Kennzeichnung entfernt" else "Bankumsatz als „$classification“ markiert"
                            }
                            .onFailure { toast = it.message ?: "Kennzeichnung konnte nicht gespeichert werden." }
                    },
                    onDeleteTransaction = { transaction ->
                        runCatching { store.deleteUnmatchedBankTransaction(transaction.id) }
                            .onSuccess { bankTransactions = store.bankTransactions(); toast = "Lokaler Bankumsatz gelöscht" }
                            .onFailure { toast = it.message ?: "Bankumsatz konnte nicht gelöscht werden." }
                    }
                )
            }
        }
        if (dialog != null) ActionDialog(
            title = dialog!!,
            existingInvoice = invoiceToEdit,
            existingExpense = expenseToEdit,
            onDismiss = { dialog = null; expenseToEdit = null; invoiceToEdit = null },
            onSave = { toast = it; dialog = null },
            onCreateInvoice = { invoice ->
                val editing = invoices.any { it.id == invoice.id }
                val persisted = if (invoice.number.isBlank()) invoice.copy(number = store.nextInvoiceNumber()) else invoice
                invoices = invoices.upsertInvoice(persisted)
                store.saveInvoices(invoices)
                toast = if (editing) "Rechnungsentwurf aktualisiert" else "Rechnungsentwurf gespeichert"
                invoiceToEdit = null
                dialog = null
            },
            onCreateExpense = { expense ->
                val isEditing = expenses.any { it.id == expense.id }
                if (expensePaidCents(expense, expensePayments) > expense.amountCents) {
                    toast = "Der neue Ausgabenbetrag liegt unter den bereits erfassten Zahlungen. Passe zuerst die Zahlungen an."
                } else {
                    expenses = expenses.upsertExpense(expense)
                    store.saveExpenses(expenses)
                    toast = if (isEditing) "Ausgabe aktualisiert" else "Ausgabe gespeichert"
                    expenseToEdit = null
                    dialog = null
                }
            },
            profile = profile,
            customers = customers,
            products = products,
            projects = projects,
            onSaveProfile = { updated -> profile = updated; store.saveBusinessProfile(updated); toast = "Unternehmensprofil gespeichert"; dialog = null }
        )
        if (customersOpen) CustomerManagerDialog(
            customers = customers,
            onDismiss = { customersOpen = false },
            onAdd = { editingCustomer = Customer(); customerEditorOpen = true },
            onEdit = { editingCustomer = it; customerEditorOpen = true },
            onDelete = { customerToDelete = it }
        )
        if (productsOpen) ProductManagerDialog(
            products = products,
            onDismiss = { productsOpen = false },
            onAdd = { editingProduct = Product(name = "", unitPriceCents = 0); productEditorOpen = true },
            onEdit = { editingProduct = it; productEditorOpen = true },
            onDelete = { productToDelete = it }
        )
        if (projectsOpen) ProjectManagerDialog(
            projects = projects,
            customers = customers,
            invoices = invoices,
            expenses = expenses,
            timeEntries = timeEntries,
            onSaveTimeEntry = { entry -> timeEntries = listOf(entry) + timeEntries; store.saveTimeEntries(timeEntries); toast = "Arbeitszeit gespeichert" },
            onDeleteTimeEntry = { entry -> timeEntries = timeEntries.filterNot { it.id == entry.id }; store.saveTimeEntries(timeEntries); toast = "Arbeitszeit gelöscht" },
            onDismiss = { projectsOpen = false },
            onSave = { saved -> projects = projects.upsertProject(saved); store.saveProjects(projects); toast = "Projekt gespeichert" },
            onDelete = { project -> projects = projects.withoutProject(project.id); store.saveProjects(projects); toast = "Projekt gelöscht" }
        )
        if (productEditorOpen) ProductEditorDialog(
            product = editingProduct,
            onDismiss = { productEditorOpen = false },
            onSave = { saved ->
                products = products.upsertProduct(saved)
                store.saveProducts(products)
                productEditorOpen = false
                toast = "${saved.name} im Katalog gespeichert"
            }
        )
        productToDelete?.let { product ->
            AlertDialog(
                onDismissRequest = { productToDelete = null },
                title = { Text("Katalogeintrag löschen?") },
                text = { Text("${product.name} wird aus dem lokalen Produktkatalog entfernt. Bereits erstellte Rechnungen bleiben unverändert.") },
                confirmButton = {
                    TextButton(onClick = {
                        products = products.withoutProduct(product.id)
                        store.saveProducts(products)
                        productToDelete = null
                        toast = "Katalogeintrag gelöscht"
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { productToDelete = null }) { Text("Abbrechen") } }
            )
        }
        if (supportOpen) SupportDialog(onDismiss = { supportOpen = false })
        if (recurringInvoicesOpen) RecurringInvoiceManagerDialog(
            plans = recurringPlans,
            invoices = invoices,
            paymentTermsDays = profile.paymentTermsDays,
            onDismiss = { recurringInvoicesOpen = false },
            onAdd = { plan ->
                recurringPlans = listOf(plan) + recurringPlans
                store.saveRecurringInvoicePlans(recurringPlans)
                toast = "Wiederkehrende Rechnung gespeichert"
            },
            onGenerate = { plan ->
                runCatching { store.generateNextRecurringInvoice(plan.id) }
                    .onSuccess { invoice ->
                        invoices = store.invoices()
                        recurringPlans = store.recurringInvoicePlans()
                        toast = "Entwurf ${invoice.number} erzeugt · nächster Termin ${recurringPlans.firstOrNull { it.id == plan.id }?.nextRunDate.orEmpty()}"
                    }
                    .onFailure { toast = it.message ?: "Rechnungsentwurf konnte nicht erstellt werden." }
            },
            onToggle = { plan ->
                recurringPlans = recurringPlans.map { if (it.id == plan.id) it.copy(active = !it.active) else it }
                store.saveRecurringInvoicePlans(recurringPlans)
            },
            onDelete = { plan ->
                recurringPlans = recurringPlans.filterNot { it.id == plan.id }
                store.saveRecurringInvoicePlans(recurringPlans)
                toast = "Wiederholungsvorlage gelöscht"
            }
        )
        if (recurringExpensesOpen) RecurringExpenseManagerDialog(
            plans = recurringExpensePlans,
            onDismiss = { recurringExpensesOpen = false },
            onAdd = { plan ->
                recurringExpensePlans = listOf(plan) + recurringExpensePlans
                store.saveRecurringExpensePlans(recurringExpensePlans)
                toast = "Wiederkehrende Ausgabe gespeichert"
            },
            onGenerate = { plan ->
                runCatching { store.generateNextRecurringExpense(plan.id) }
                    .onSuccess { expense ->
                        expenses = store.expenses()
                        recurringExpensePlans = store.recurringExpensePlans()
                        toast = "Ausgabe für ${expense.date} erfasst · nächster Termin ${recurringExpensePlans.firstOrNull { it.id == plan.id }?.nextRunDate.orEmpty()}"
                    }
                    .onFailure { toast = it.message ?: "Ausgabe konnte nicht erfasst werden." }
            },
            onToggle = { plan ->
                recurringExpensePlans = recurringExpensePlans.map { if (it.id == plan.id) it.copy(active = !it.active) else it }
                store.saveRecurringExpensePlans(recurringExpensePlans)
            },
            onDelete = { plan ->
                recurringExpensePlans = recurringExpensePlans.filterNot { it.id == plan.id }
                store.saveRecurringExpensePlans(recurringExpensePlans)
                toast = "Ausgabevorlage gelöscht"
            }
        )
        if (documentsOpen) DataManagementDialog(
            onDismiss = { documentsOpen = false },
            onExport = { documentsOpen = false; backupPasswordForRestore = false; backupPassword = ""; backupPasswordDialog = true },
            onImport = { documentsOpen = false; backupImportLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) },
            onDriveExport = {
                documentsOpen = false
                backupPasswordForRestore = false
                backupPassword = ""
                driveBackupExportLauncher.launch("KontoKlar-Sicherung-" + LocalDate.now() + ".kkbackup")
            },
            onDelete = { documentsOpen = false; deleteDataConfirmationOpen = true }
        )
        if (deleteDataConfirmationOpen) AlertDialog(
            onDismissRequest = { deleteDataConfirmationOpen = false },
            title = { Text("Alle lokalen Daten löschen?", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) },
            text = { Text("Damit werden Rechnungen, Ausgaben, Kunden, Angebote, Bankimporte, Profilangaben, Belege und lokale Einstellungen von diesem Gerät gelöscht. Dieser Schritt kann nicht rückgängig gemacht werden. Erstelle vorher eine Sicherung, wenn du die Daten behalten möchtest.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteDataConfirmationOpen = false
                    scope.launch {
                        val remoteResult = if (liveBanking.isConfigured) runCatching {
                            withContext(Dispatchers.IO) { liveBanking.deleteProviderProfile() }
                        } else null
                        runCatching {
                            withContext(Dispatchers.IO) {
                                InvoiceReminderScheduler.reconcile(context, emptyList())
                                TaxDeadlineReminderScheduler.reconcile(context, emptyList())
                                check(store.clearAllLocalData()) { "Lokale Daten konnten nicht vollständig gelöscht werden." }
                                deleteAllLocalReceiptFiles(context)
                            }
                        }.onSuccess {
                            invoices = emptyList()
                            invoicePayments = emptyList()
                            expenses = emptyList()
                            expensePayments = emptyList()
                            bankTransactions = emptyList()
                            bankAccounts = emptyList()
                            bankSecurities = emptyList()
                            liveBankConnections = emptyList()
                            bankInstitutions = emptyList()
                            customers = emptyList()
                            offers = emptyList()
                            products = emptyList()
                            taxDeadlines = emptyList()
                            recurringPlans = emptyList()
                            recurringExpensePlans = emptyList()
                            profile = BusinessProfile()
                            toast = if (remoteResult?.isFailure == true) {
                                "Lokale Daten gelöscht; Live-Bankprofil konnte nicht erreicht werden"
                            } else "Alle lokalen Daten wurden gelöscht"
                        }.onFailure { toast = it.message ?: "Daten konnten nicht vollständig gelöscht werden." }
                    }
                }) { Text("Endgültig löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteDataConfirmationOpen = false }) { Text("Abbrechen") } }
        )
        restoreBackupUri?.let { source ->
            AlertDialog(
                onDismissRequest = { restoreBackupUri = null },
                title = { Text("Sicherung wiederherstellen?") },
                text = { Text("Die Sicherung ersetzt deine lokalen Rechnungen samt Zahlungseingängen, Angebote, wiederkehrenden Rechnungs- und Ausgabevorlagen, Kunden, Ausgaben und das Unternehmensprofil. Verschlüsselte Sicherungen benötigen das Erstellpasswort. Ein angehängter Beleg wird mit übernommen. Erstelle vorher eine aktuelle Sicherung, wenn du vorhandene Daten behalten möchtest.") },
                confirmButton = {
                    TextButton(onClick = {
                        backupPassword = ""
                        backupPasswordForRestore = true
                        backupPasswordDialog = true
                    }) { Text("Weiter", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { restoreBackupUri = null }) { Text("Abbrechen") } }
            )
        }
        if (backupPasswordDialog) AlertDialog(
            onDismissRequest = { backupPasswordDialog = false; backupPassword = "" },
            title = { Text(if (backupPasswordForRestore) "Sicherungspasswort" else "Sicherung verschlüsseln") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (backupPasswordForRestore) "Gib das Passwort ein, mit dem die Sicherung erstellt wurde. Bei einer älteren, unverschlüsselten ZIP-Datei lasse das Feld leer." else "Wähle ein Passwort mit mindestens 12 Zeichen. Ohne dieses Passwort lässt sich die Sicherung nicht wiederherstellen.")
                    OutlinedTextField(backupPassword, { backupPassword = it }, label = { Text("Passwort") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!backupPasswordForRestore && backupPassword.length < 12) {
                        toast = "Das Passwort muss mindestens 12 Zeichen lang sein."
                    } else if (backupPasswordForRestore) {
                        val source = restoreBackupUri
                        if (source == null) {
                            backupPasswordDialog = false
                        } else scope.launch {
                            val password = backupPassword.toCharArray()
                            backupPassword = ""
                            backupPasswordDialog = false
                            restoreBackupUri = null
                            val result = runCatching { withContext(Dispatchers.IO) {
                                restoreBackup(context, source, store, password)
                                store.migrateMatchedInvoicePayments()
                            } }
                            password.fill('\u0000')
                            result.onSuccess {
                                invoices = store.invoices()
                                invoicePayments = store.invoicePayments()
                                expenses = store.expenses()
                                bankTransactions = store.bankTransactions()
                                customers = store.customers()
                                offers = store.offers()
                                products = store.products()
                                taxDeadlines = store.taxDeadlines()
                                recurringPlans = store.recurringInvoicePlans()
                                profile = store.businessProfile()
                                toast = "Sicherung erfolgreich wiederhergestellt"
                            }.onFailure { toast = it.message ?: "Sicherung konnte nicht wiederhergestellt werden." }
                        }
                    } else {
                        backupPasswordDialog = false
                        backupExportLauncher.launch("KontoKlar-Sicherung-${LocalDate.now()}.kkbackup")
                    }
                }) { Text(if (backupPasswordForRestore) "Wiederherstellen" else "Sicherung erstellen", color = if (backupPasswordForRestore) MaterialTheme.colorScheme.error else Forest) }
            },
            dismissButton = { TextButton(onClick = { backupPasswordDialog = false; backupPassword = "" }) { Text("Abbrechen") } }
        )
        if (customerEditorOpen) CustomerEditorDialog(
            customer = editingCustomer,
            onDismiss = { customerEditorOpen = false },
            onSave = { saved ->
                customers = if (customers.any { it.id == saved.id }) customers.map { if (it.id == saved.id) saved else it } else listOf(saved) + customers
                store.saveCustomers(customers)
                customerEditorOpen = false
                toast = "Kunde gespeichert"
            }
        )
        customerToDelete?.let { customer ->
            AlertDialog(
                onDismissRequest = { customerToDelete = null },
                title = { Text("Kunden löschen?") },
                text = { Text("${customer.name} wird aus deiner lokalen Kundenliste entfernt. Bereits erstellte Rechnungen bleiben unverändert.") },
                confirmButton = {
                    TextButton(onClick = {
                        customers = customers.filterNot { it.id == customer.id }
                        store.saveCustomers(customers)
                        customerToDelete = null
                        toast = "Kunde gelöscht"
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { customerToDelete = null }) { Text("Abbrechen") } }
            )
        }
        if (offersOpen) OfferManagerDialog(
            offers = offers,
            onDismiss = { offersOpen = false },
            onAdd = { editingOffer = Offer(customer = "", description = "", amountCents = 0); offerEditorOpen = true },
            onEdit = { editingOffer = it; offerEditorOpen = true },
            onDelete = { offerToDelete = it },
            onMarkSent = { offer -> offers = offers.map { if (it.id == offer.id) it.copy(status = "Versendet") else it }; store.saveOffers(offers); toast = "Angebot als versendet markiert" },
            onAccept = { offer -> offers = offers.map { if (it.id == offer.id) it.copy(status = "Angenommen") else it }; store.saveOffers(offers); toast = "Angebot angenommen" },
            onReject = { offer -> offers = offers.map { if (it.id == offer.id) it.copy(status = "Abgelehnt") else it }; store.saveOffers(offers); toast = "Angebot abgelehnt" },
            onConvert = { offer ->
                if (offer.status == "Angenommen" && offer.convertedInvoiceId == null) {
                    val invoice = offer.toInvoice(store.nextInvoiceNumber(), profile.paymentTermsDays, profile.vatRatePercent)
                    invoices = listOf(invoice) + invoices
                    store.saveInvoices(invoices)
                    offers = offers.map { if (it.id == offer.id) it.copy(status = "Abgerechnet", convertedInvoiceId = invoice.id) else it }
                    store.saveOffers(offers)
                    toast = "Rechnungsentwurf ${invoice.number} erstellt"
                }
            },
            onShare = { offer -> runCatching { shareOfferDraft(context, offer) }.onFailure { toast = "Angebots-PDF konnte nicht erstellt werden: ${it.message}" } }
        )
        if (offerEditorOpen) OfferEditorDialog(
            offer = editingOffer,
            customers = customers,
            products = products,
            onDismiss = { offerEditorOpen = false },
            onSave = { saved ->
                val persisted = if (saved.number.isBlank()) saved.copy(number = store.nextOfferNumber()) else saved
                offers = if (offers.any { it.id == persisted.id }) offers.map { if (it.id == persisted.id) persisted else it } else listOf(persisted) + offers
                store.saveOffers(offers)
                offerEditorOpen = false
                toast = "Angebot ${persisted.number} gespeichert"
            }
        )
        offerToDelete?.let { offer ->
            AlertDialog(
                onDismissRequest = { offerToDelete = null },
                title = { Text("Angebot löschen?") },
                text = { Text("${offer.number} für ${offer.customer} wird entfernt. Bereits erstellte Rechnungen bleiben unberührt.") },
                confirmButton = { TextButton(onClick = { offers = offers.filterNot { it.id == offer.id }; store.saveOffers(offers); offerToDelete = null; toast = "Angebot gelöscht" }) { Text("Löschen", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { offerToDelete = null }) { Text("Abbrechen") } }
            )
        }
        selectedInvoice?.let { invoice ->
            InvoiceDetailsDialog(
                invoice = invoice,
                payments = invoicePayments.filter { it.invoiceId == invoice.id },
                profile = profile,
                onDismiss = { selectedInvoice = null },
                onExportXml = {
                    val errors = XRechnung.validationErrors(invoice, profile)
                    if (errors.isNotEmpty()) toast = "XRechnung noch nicht möglich: ${errors.joinToString(" ")}"
                    else runCatching { XRechnung.create(invoice, profile) }
                        .onSuccess { pendingInvoiceXml = it; invoiceXmlExportLauncher.launch("${invoice.number.ifBlank { "rechnung" }}.xml") }
                        .onFailure { toast = it.message ?: "XRechnung konnte nicht erstellt werden." }
                },
                onSharePdf = { runCatching { shareInvoicePdf(context, invoice, profile) }.onFailure { toast = "PDF konnte nicht erstellt werden: ${it.message}" } },
                onEdit = { invoiceToEdit = invoice; selectedInvoice = null; dialog = "Rechnung bearbeiten" },
                onDuplicate = {
                    val today = LocalDate.now()
                    val copy = invoice.copy(
                        id = java.util.UUID.randomUUID().toString(),
                        number = store.nextInvoiceNumber(),
                        date = today.toString(),
                        serviceDate = today.toString(),
                        dueDate = today.plusDays(profile.paymentTermsDays.coerceIn(1, 90).toLong()).toString(),
                        status = "Entwurf",
                        paidCents = 0L
                    )
                    invoices = invoices.upsertInvoice(copy)
                    store.saveInvoices(invoices)
                    selectedInvoice = null
                    toast = "Rechnung ${copy.number} als Entwurf dupliziert"
                },
                onDelete = { invoiceToDelete = invoice; selectedInvoice = null },
                onRegisterPayment = { cents ->
                    runCatching { store.recordInvoicePayment(invoice.id, cents) }
                        .onSuccess { updated ->
                            invoices = store.invoices()
                            invoicePayments = store.invoicePayments()
                            selectedInvoice = updated
                            if (updated.status == "Bezahlt") InvoiceReminderScheduler.cancel(context, invoice.id)
                            toast = "Zahlung erfasst · Restbetrag ${formatEuro(invoiceOutstandingCents(updated))}"
                        }
                        .onFailure { toast = it.message ?: "Zahlung konnte nicht erfasst werden." }
                },
                onPaymentReminder = {
                    runCatching {
                        val (subject, body) = paymentReminderEmail(invoice, profile)
                        val recipient = invoice.customerEmail.takeIf(String::isNotBlank).orEmpty()
                        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", recipient, null)).apply {
                            putExtra(Intent.EXTRA_SUBJECT, subject)
                            putExtra(Intent.EXTRA_TEXT, body)
                        }
                        context.startActivity(intent)
                    }.onFailure { toast = it.message ?: "E-Mail-Entwurf konnte nicht geöffnet werden." }
                },
                onStatusChange = { status ->
                    if (status == "Bezahlt" && invoiceOutstandingCents(invoice) > 0L) {
                        runCatching { store.recordInvoicePayment(invoice.id, invoiceOutstandingCents(invoice)) }
                            .onFailure { toast = it.message ?: "Zahlung konnte nicht erfasst werden."; return@InvoiceDetailsDialog }
                    } else {
                        invoices = invoices.map { if (it.id == invoice.id) it.copy(status = status) else it }
                        store.saveInvoices(invoices)
                    }
                    invoices = store.invoices()
                    invoicePayments = store.invoicePayments()
                    if (status == "Versendet" && android.os.Build.VERSION.SDK_INT >= 33 &&
                        androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    if (status == "Bezahlt") InvoiceReminderScheduler.cancel(context, invoice.id)
                    selectedInvoice = null
                    toast = "Rechnungsstatus: $status"
                }
            )
        }
        invoiceToDelete?.let { invoice ->
            AlertDialog(
                onDismissRequest = { invoiceToDelete = null },
                title = { Text("Rechnungsentwurf löschen?") },
                text = { Text("${invoice.number} für ${invoice.customer} wird dauerhaft aus den lokalen Rechnungen entfernt.") },
                confirmButton = { TextButton(onClick = { invoices = invoices.withoutInvoice(invoice.id); store.saveInvoices(invoices); invoiceToDelete = null; toast = "Rechnungsentwurf gelöscht" }) { Text("Löschen", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { invoiceToDelete = null }) { Text("Abbrechen") } }
            )
        }
        selectedExpense?.let { expense ->
            ExpenseDetailsDialog(
                expense = expense,
                payments = expensePayments.filter { it.expenseId == expense.id },
                onDismiss = { selectedExpense = null },
                onEdit = { expenseToEdit = expense; selectedExpense = null; dialog = "Ausgabe bearbeiten" },
                onDuplicate = {
                    val copy = expense.copy(
                        id = java.util.UUID.randomUUID().toString(),
                        date = LocalDate.now().toString(),
                        receiptUri = null
                    )
                    expenses = expenses.upsertExpense(copy)
                    store.saveExpenses(expenses)
                    selectedExpense = null
                    toast = "Ausgabe als neuer Eintrag dupliziert"
                },
                onDelete = { expenseToDelete = expense; selectedExpense = null },
                onRegisterPayment = { amountCents, date ->
                    runCatching { store.recordExpensePayment(expense.id, amountCents, date) }
                        .onSuccess {
                            expensePayments = store.expensePayments()
                            selectedExpense = expense
                            toast = "Auszahlung von ${formatEuro(amountCents)} am $date erfasst"
                        }
                        .onFailure { toast = it.message ?: "Auszahlung konnte nicht erfasst werden." }
                },
                onDeletePayment = { paymentId ->
                    runCatching { store.deleteExpensePayment(paymentId) }
                        .onSuccess {
                            expensePayments = store.expensePayments()
                            bankTransactions = store.bankTransactions()
                            toast = "Auszahlung entfernt; ein verknüpfter Bankumsatz ist wieder frei zuzuordnen."
                        }
                        .onFailure { toast = it.message ?: "Auszahlung konnte nicht entfernt werden." }
                },
                onOpenReceipt = {
                    runCatching {
                        val uri = decryptedReceiptForViewing(context, Uri.parse(expense.receiptUri))
                        val mimeType = context.contentResolver.getType(uri) ?: if (uri.lastPathSegment?.endsWith(".pdf", true) == true) "application/pdf" else "image/*"
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }.onFailure { toast = "Beleg kann nicht geöffnet werden. Bitte prüfe, ob die Quelldatei noch vorhanden ist." }
                }
            )
        }
        expenseToDelete?.let { expense ->
            AlertDialog(
                onDismissRequest = { expenseToDelete = null },
                title = { Text("Ausgabe löschen?") },
                text = { Text("${expense.merchant} · ${formatEuro(expense.amountCents)} wird von diesem Gerät entfernt. Der angehängte Originalbeleg bleibt in der Ablage erhalten.") },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching { store.deleteExpense(expense.id) }
                            .onSuccess {
                                expenses = store.expenses()
                                expensePayments = store.expensePayments()
                                bankTransactions = store.bankTransactions()
                                expenseToDelete = null
                                toast = "Ausgabe und ihre Zahlungszuordnungen gelöscht"
                            }
                            .onFailure { toast = it.message ?: "Ausgabe konnte nicht gelöscht werden." }
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { expenseToDelete = null }) { Text("Abbrechen") } }
            )
        }
        incomingInvoice?.let { parsed ->
            IncomingInvoiceReviewDialog(
                invoice = parsed,
                onDismiss = { incomingInvoice = null; incomingInvoiceUri = null },
                onConfirm = {
                    val source = incomingInvoiceUri
                    if (source == null) toast = "Die Originaldatei ist nicht mehr verfügbar. Bitte importiere sie erneut."
                    else scope.launch {
                        runCatching { withContext(Dispatchers.IO) { encryptReceipt(context, source) } }
                            .onFailure { toast = it.message ?: "Die E-Rechnung konnte nicht sicher gespeichert werden." }
                            .onSuccess { secureReceipt ->
                        val imported = Expense(
                            merchant = parsed.supplier,
                            category = "Sonstiges",
                            amountCents = parsed.amountCents,
                            date = parsed.date,
                            inputVatCents = parsed.vatCents,
                            note = buildString {
                                append("E-Rechnung ${parsed.invoiceNumber}")
                                parsed.vatCents?.let { append(" · USt ${formatEuro(it)}") }
                            },
                            receiptUri = secureReceipt.toString()
                        )
                        expenses = expenses.upsertExpense(imported)
                        store.saveExpenses(expenses)
                        incomingInvoice = null
                        incomingInvoiceUri = null
                        page = Page.Expenses
                        selectedExpense = imported
                        toast = "E-Rechnung geprüft und als Ausgabe übernommen"
                            }
                    }
                }
            )
        }
        incomingInvoiceError?.let { message ->
            AlertDialog(
                onDismissRequest = { incomingInvoiceError = null },
                title = { Text("E-Rechnung konnte nicht importiert werden") },
                text = { Text(message) },
                confirmButton = { TextButton(onClick = { incomingInvoiceError = null }) { Text("Schließen") } }
            )
        }
    }
}

@Composable
private fun Header(title: String, profile: BusinessProfile) {
    val displayName = profile.contactName.ifBlank { profile.businessName }.ifBlank { "KontoKlar" }
    Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 20.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Willkommen, $displayName", color = Muted, fontSize = 12.sp, maxLines = 1)
            Text(title, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.size(42.dp).background(Mint, CircleShape).clickable {}, contentAlignment = Alignment.Center) {
            Text(displayName.first().uppercase(), color = Forest, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
}

@Composable
private fun Dashboard(
    invoices: List<Invoice>,
    expenses: List<Expense>,
    bankTransactions: List<BankTransaction>,
    bankAccounts: List<BankAccountSummary>,
    bankSecurities: List<BankSecurityPosition>,
    recurringPlans: List<RecurringInvoicePlan>,
    recurringExpensePlans: List<RecurringExpensePlan>,
    onNavigate: (Page) -> Unit,
    onOpenRecurringInvoices: () -> Unit,
    onOpenRecurringExpenses: () -> Unit
) {
    var selectedYear by remember { mutableIntStateOf(LocalDate.now().year) }
    val report = remember(selectedYear, invoices, expenses) { taxYearReport(selectedYear, invoices, expenses) }
    val monthlyTotals = remember(selectedYear, invoices, expenses) { financialYearTrend(selectedYear, invoices, expenses) }
    val peakMonthCents = monthlyTotals.maxOfOrNull { maxOf(it.issuedInvoiceCents, it.expenseCents) } ?: 0L
    val invoiceTotal = report.issuedInvoiceCents
    val expenseTotal = report.expenseCents
    LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 90.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Forest)) {
                Column(Modifier.fillMaxWidth().padding(22.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("GESTELLTE RECHNUNGEN · $selectedYear", color = Color.White.copy(alpha = .76f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Icon(Icons.Default.ReceiptLong, null, tint = Color.White.copy(alpha = .8f), modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(formatEuro(invoiceTotal), color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text("Bruttosumme ausgestellter Rechnungen · Entwürfe ausgenommen", color = Color.White.copy(alpha = .78f), fontSize = 12.sp)
                    Spacer(Modifier.height(20.dp))
                    HorizontalDivider(color = Color.White.copy(alpha = .2f))
                    Spacer(Modifier.height(15.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Balance("Bankumsätze", "${bankTransactions.size} importiert")
                        Balance("Ausgaben · $selectedYear", formatEuro(expenseTotal))
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Dein Überblick", "Bruttowerte nach Belegdatum")
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { selectedYear-- }) { Icon(Icons.Default.ChevronLeft, "Vorjahr", tint = Forest) }
                Text("$selectedYear", color = Ink, fontWeight = FontWeight.Bold)
                IconButton(onClick = { if (selectedYear < LocalDate.now().year) selectedYear++ }, enabled = selectedYear < LocalDate.now().year) { Icon(Icons.Default.ChevronRight, "Folgejahr", tint = Forest) }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard("Rechnungen", formatEuro(invoiceTotal), "${report.issuedInvoiceCount} ausgestellt", Icons.Default.TrendingUp, Modifier.weight(1f))
                MetricCard("Ausgaben", formatEuro(expenseTotal), "${expenses.count { runCatching { LocalDate.parse(it.date).year == selectedYear }.getOrDefault(false) }} erfasst", Icons.Default.Receipt, Modifier.weight(1f))
            }
        }
        if (bankAccounts.isNotEmpty() || bankSecurities.isNotEmpty()) item {
            val euroTotals = euroBankTotals(bankAccounts, bankSecurities)
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Vermögen", color = Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onNavigate(Page.Banking) }) { Text("Details", color = Forest) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MetricCard("Konten", formatEuro(euroTotals.accountBalanceMinor), "${bankAccounts.size} verbunden", Icons.Default.AccountBalanceWallet, Modifier.weight(1f))
                        MetricCard("Depot", formatEuro(euroTotals.portfolioValueMinor), "${bankSecurities.size} Positionen", Icons.Default.ShowChart, Modifier.weight(1f))
                    }
                    Text("Nur EUR-Werte aus dem letzten Import/Abruf; keine Rendite- oder Steuerberechnung.", color = Muted, fontSize = 10.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("Monatsverlauf", color = Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("■ Rechnungen", color = Forest, fontSize = 11.sp)
                        Text("■ Ausgaben", color = Color(0xFFBC6A33), fontSize = 11.sp)
                    }
                    monthlyTotals.forEachIndexed { index, total ->
                        val invoiceFraction = if (peakMonthCents == 0L) 0f else (total.issuedInvoiceCents.toFloat() / peakMonthCents).coerceIn(0f, 1f)
                        val expenseFraction = if (peakMonthCents == 0L) 0f else (total.expenseCents.toFloat() / peakMonthCents).coerceIn(0f, 1f)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Text(listOf("Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez")[index], color = Muted, fontSize = 11.sp, modifier = Modifier.width(28.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Box(Modifier.fillMaxWidth().height(5.dp).background(Mint, RoundedCornerShape(4.dp))) {
                                    if (invoiceFraction > 0f) Box(Modifier.fillMaxWidth(invoiceFraction).fillMaxHeight().background(Forest, RoundedCornerShape(4.dp)))
                                }
                                Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0xFFFFF1E5), RoundedCornerShape(4.dp))) {
                                    if (expenseFraction > 0f) Box(Modifier.fillMaxWidth(expenseFraction).fillMaxHeight().background(Color(0xFFBC6A33), RoundedCornerShape(4.dp)))
                                }
                            }
                            Column(Modifier.width(68.dp)) {
                                Text(formatEuro(total.issuedInvoiceCents), color = Forest, fontSize = 9.sp, maxLines = 1)
                                Text(formatEuro(total.expenseCents), color = Color(0xFFBC6A33), fontSize = 9.sp, maxLines = 1)
                            }
                        }
                    }
                    Text("Rechnungswerte oben, Ausgaben unten; Balkenanteile beziehen sich auf den höchsten Monatswert. Rechnungen nach Rechnungsdatum (unbezahlte enthalten), Ausgaben nach Belegdatum. Keine Gewinn- oder Steuerberechnung.", color = Muted, fontSize = 10.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Steuerrücklage", fontWeight = FontWeight.Bold, color = Ink); Text("Bankverbindung erforderlich", color = Muted, fontSize = 12.sp) }
                        Icon(Icons.Default.Lock, null, tint = Forest)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Automatische Rücklagen setzen eine autorisierte Banking-Anbindung voraus. Hier wird derzeit kein Geld bewegt.", color = Muted, fontSize = 12.sp)
                    TextButton(onClick = { onNavigate(Page.Taxes) }, contentPadding = PaddingValues(0.dp)) { Text("Steuerübersicht öffnen  →", color = Forest) }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Als Nächstes", "")
                Spacer(Modifier.weight(1f))
                Text("Alle", color = Forest, fontSize = 13.sp, modifier = Modifier.clickable { onNavigate(Page.Taxes) })
            }
        }
        val openInvoices = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
        if (openInvoices.isNotEmpty()) item { TaskRow("Offene Rechnungen", "Unbezahlte Restbeträge", formatEuro(openInvoices.sumOf(::invoiceOutstandingCents)), Icons.Default.Schedule, onClick = { onNavigate(Page.Invoices) }) }
        val today = LocalDate.now()
        val dueInvoicePlans = recurringPlans.filter { it.active && runCatching { !LocalDate.parse(it.nextRunDate).isAfter(today) }.getOrDefault(false) }
        val dueExpensePlans = recurringExpensePlans.filter { it.active && runCatching { !LocalDate.parse(it.nextRunDate).isAfter(today) }.getOrDefault(false) }
        if (dueInvoicePlans.isNotEmpty() || dueExpensePlans.isNotEmpty()) item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF7E8)), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Fällige Vorlagen", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Prüfe die folgenden wiederkehrenden Vorgänge und bestätige sie als neuen Entwurf bzw. Ausgabe.", color = Muted, fontSize = 11.sp)
                    dueInvoicePlans.forEach { plan ->
                        TaskRow("Rechnung für ${plan.customer}", "Wiederkehrende Rechnung · ${plan.nextRunDate}", formatEuro(plan.amountCents), Icons.Default.Repeat, onOpenRecurringInvoices)
                    }
                    dueExpensePlans.forEach { plan ->
                        TaskRow("Ausgabe: ${plan.merchant}", "Wiederkehrende Ausgabe · ${plan.nextRunDate}", formatEuro(plan.amountCents), Icons.Default.Repeat, onOpenRecurringExpenses)
                    }
                }
            }
        }
        item { SectionTitle("Letzte Aktivitäten", "") }
        items((invoices.sortedByDescending { it.date }.take(2).map { Entry(it.customer, "Rechnung · ${it.status}", formatEuro(it.amountCents), Icons.Default.Description, Mint) } + expenses.sortedByDescending { it.date }.take(2).map { Entry(it.merchant, "${it.category} · ${it.date}", "−${formatEuro(it.amountCents)}", Icons.Default.Receipt, Color(0xFFFFF1E5)) }).take(4)) { EntryRow(it) }
        if (invoices.isEmpty() && expenses.isEmpty()) item { EmptyState("Dein Arbeitsbereich ist bereit", "Lege eine Rechnung oder Ausgabe an. Deine Daten bleiben auf diesem Gerät.") }
    }
}

@Composable
private fun InvoiceScreen(invoices: List<Invoice>, onAction: (String) -> Unit, onSelect: (Invoice) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val normalizedQuery = query.trim().lowercase()
    val visibleInvoices = invoices.filter { invoice ->
        normalizedQuery.isBlank() || listOf(invoice.number, invoice.customer, invoice.description, invoice.status, invoice.date, invoice.dueDate)
            .any { it.lowercase().contains(normalizedQuery) }
    }
    LazyColumn(contentPadding = PaddingValues(18.dp, 14.dp, 18.dp, 90.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val openInvoices = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
        item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { MetricCard("Offen", formatEuro(openInvoices.sumOf(::invoiceOutstandingCents)), "${openInvoices.size} Rechnungen", Icons.Default.Schedule, Modifier.weight(1f)); MetricCard("Gesamt", formatEuro(invoices.sumOf { it.amountCents }), "${invoices.size} Rechnungen", Icons.Default.ShowChart, Modifier.weight(1f)) } }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotBlank()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Suche löschen") } },
                label = { Text("Rechnungen durchsuchen") },
                placeholder = { Text("Kunde, Nummer, Status oder Datum") }
            )
        }
        item { SectionTitle("Alle Rechnungen", "2026") }
        if (invoices.isEmpty()) item { EmptyState("Noch keine Rechnungen", "Tippe auf +, um deinen ersten Entwurf anzulegen.") }
        if (invoices.isNotEmpty() && visibleInvoices.isEmpty()) item { EmptyState("Keine Treffer", "Ändere den Suchbegriff oder lösche die Suche.") }
        items(visibleInvoices, key = { it.id }) { invoice ->
            val icon = if (invoiceOutstandingCents(invoice) == 0L && invoice.status != "Entwurf") Icons.Default.CheckCircle else Icons.Default.Description
            EntryRow(Entry(invoice.customer, "${invoice.number} · ${invoice.status} · fällig ${invoice.dueDate}", formatEuro(if (invoice.status == "Entwurf") invoice.amountCents else invoiceOutstandingCents(invoice)), icon, if (icon == Icons.Default.CheckCircle) Mint else Color(0xFFE6F2EB)), onClick = { onSelect(invoice) })
        }
    }
}

@Composable
private fun ExpenseScreen(expenses: List<Expense>, onAction: (String) -> Unit, onSelect: (Expense) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val normalizedQuery = query.trim().lowercase()
    val visibleExpenses = expenses.filter { expense ->
        normalizedQuery.isBlank() || listOf(expense.merchant, expense.category, expense.note, expense.date)
            .any { it.lowercase().contains(normalizedQuery) }
    }
    LazyColumn(contentPadding = PaddingValues(18.dp, 14.dp, 18.dp, 90.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Card(colors = CardDefaults.cardColors(containerColor = Mint), shape = RoundedCornerShape(20.dp)) { Row(Modifier.fillMaxWidth().clickable { onAction("Beleg scannen") }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.DocumentScanner, null, tint = Forest, modifier = Modifier.size(28.dp)); Spacer(Modifier.width(14.dp)); Column { Text("Beleg scannen", color = Ink, fontWeight = FontWeight.Bold); Text("Foto aufnehmen oder Datei auswählen", color = Muted, fontSize = 12.sp) }; Spacer(Modifier.weight(1f)); Icon(Icons.Default.ChevronRight, null, tint = Forest) } } }
        item { OutlinedButton(onClick = { onAction("E-Rechnung empfangen") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.Inbox, null); Spacer(Modifier.width(8.dp)); Text("E-Rechnung importieren") } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { MetricCard("Ausgaben", formatEuro(expenses.sumOf { it.amountCents }), "${expenses.size} erfasst", Icons.Default.Payments, Modifier.weight(1f)); MetricCard("Beleg fehlt", "${expenses.count { it.receiptUri.isNullOrBlank() }}", "Ausgaben", Icons.Default.ErrorOutline, Modifier.weight(1f)) } }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotBlank()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Suche löschen") } },
                label = { Text("Ausgaben durchsuchen") },
                placeholder = { Text("Händler, Kategorie, Notiz oder Datum") }
            )
        }
        item { SectionTitle("Alle Ausgaben", "") }
        if (expenses.isEmpty()) item { EmptyState("Noch keine Ausgaben", "Erfasse einen Beleg oder füge eine Ausgabe hinzu.") }
        if (expenses.isNotEmpty() && visibleExpenses.isEmpty()) item { EmptyState("Keine Treffer", "Ändere den Suchbegriff oder lösche die Suche.") }
        items(visibleExpenses, key = { it.id }) { expense -> EntryRow(Entry(expense.merchant, "${expense.category} · ${expense.date}${expense.inputVatCents?.let { " · USt ${formatEuro(it)}" }.orEmpty()}${if (expense.receiptUri != null) " · Beleg angehängt" else " · Beleg fehlt"}", "−${formatEuro(expense.amountCents)}", Icons.Default.Receipt, Color(0xFFFFF1E5)), onClick = { onSelect(expense) }) }
    }
}

@Composable
private fun TaxScreen(
    invoices: List<Invoice>, invoicePayments: List<InvoicePayment>, expenses: List<Expense>, expensePayments: List<ExpensePayment>,
    deadlines: List<TaxDeadline>, onSaveDeadlines: (List<TaxDeadline>) -> Unit, onAction: (String) -> Unit
) {
    var selectedYear by remember { mutableIntStateOf(LocalDate.now().year) }
    var deadlineDialog by remember { mutableStateOf(false) }
    var deadlineTitle by remember { mutableStateOf("") }
    var deadlineDate by remember { mutableStateOf(LocalDate.now().plusMonths(1).toString()) }
    var deadlineNote by remember { mutableStateOf("") }
    var deadlineError by remember { mutableStateOf<String?>(null) }
    val report = remember(selectedYear, invoices, expenses) { taxYearReport(selectedYear, invoices, expenses) }
    val cashTotals = remember(selectedYear, invoicePayments, expensePayments) { recordedCashYearTotals(selectedYear, invoicePayments, expensePayments) }
    val cashExpensesByCategory = remember(selectedYear, expenses, expensePayments) { cashExpenseYearByCategory(selectedYear, expenses, expensePayments) }
    val legacyInvoicePaymentsWithoutDateCents = invoices.filter { it.status != "Entwurf" }.sumOf { invoice ->
        (invoice.paidCents - invoicePayments.filter { it.invoiceId == invoice.id }.sumOf(InvoicePayment::amountCents)).coerceAtLeast(0L)
    }
    val expensesWithoutPaymentEventCount = expenses.count { expense ->
        runCatching { LocalDate.parse(expense.date).year == selectedYear }.getOrDefault(false) && expensePaidCents(expense, expensePayments) == 0L
    }
    LazyColumn(contentPadding = PaddingValues(18.dp, 14.dp, 18.dp, 90.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Forest), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("JAHRESÜBERSICHT", color = Color.White.copy(alpha = .75f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text("${report.year}", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        }
                        IconButton(onClick = { selectedYear-- }) { Icon(Icons.Default.ChevronLeft, "Vorjahr", tint = Color.White) }
                        IconButton(onClick = { if (selectedYear < LocalDate.now().year) selectedYear++ }, enabled = selectedYear < LocalDate.now().year) { Icon(Icons.Default.ChevronRight, "Folgejahr", tint = Color.White) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Gestellte Rechnungen · ${report.issuedInvoiceCount}", color = Color.White.copy(alpha = .8f), fontSize = 13.sp)
                    Text(formatEuro(report.issuedInvoiceCents), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Text("Abzüglich erfasster Ausgaben: ${formatEuro(report.expenseCents)}", color = Color.White.copy(alpha = .9f), fontSize = 13.sp)
                    Text("Differenz der erfassten Bruttobeträge: ${formatEuro(report.recordedDifferenceCents)}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("USt. laut Rechnungen mit gespeichertem Satz: ${formatEuro(report.documentedOutputVatCents)}", color = Color.White, fontSize = 13.sp)
                    Text("Netto-Rechnungsbetrag mit gespeichertem Satz: ${formatEuro(report.netInvoiceCentsWithVatSnapshot)}", color = Color.White.copy(alpha = .9f), fontSize = 12.sp)
                    Text("Ohne gespeicherten Rechnungssatz: ${report.invoicesWithoutVatRateCount} Rechnungen", color = Color.White.copy(alpha = .9f), fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("Ausgewiesene Vorsteuer laut Belegen: ${formatEuro(report.documentedInputVatCents)}", color = Color.White, fontSize = 13.sp)
                    Text("Nettoausgaben (nur Belege mit Steueraufschlüsselung): ${formatEuro(report.netExpenseCentsWithVatBreakdown)}", color = Color.White.copy(alpha = .9f), fontSize = 12.sp)
                    Text("Ohne erfasste USt.-Aufschlüsselung: ${report.expensesWithoutVatBreakdownCount} Ausgaben", color = Color.White.copy(alpha = .9f), fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    Text("Nur eine Übersicht der manuell erfassten Beträge, keine Umsatzsteuer-Voranmeldung oder Steuerberechnung. Prüfe Vorsteuerabzug, Zahlungszeitpunkt, Abschreibungen und weitere Regeln fachlich.", color = Color.White.copy(alpha = .82f), fontSize = 11.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("Ausgaben nach eigener Kategorie", fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                    Text("Gruppierung nach den Kategorien, die du beim Erfassen gewählt hast – keine steuerliche Zuordnung.", color = Muted, fontSize = 11.sp)
                    if (report.expenseByCategory.isEmpty()) Text("Für ${report.year} sind keine Ausgaben erfasst.", color = Muted, fontSize = 12.sp)
                    report.expenseByCategory.forEach { total ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(total.category, color = Ink, modifier = Modifier.weight(1f))
                            Text("${total.count} · ${formatEuro(total.amountCents)}", color = Ink, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Erfasste Zahlungsdaten · ${report.year}", color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Zahlungseingänge nach tatsächlichem Erfassungsdatum: ${formatEuro(cashTotals.paymentReceiptsCents)} · ${cashTotals.receiptCount} Zahlung(en)", color = Ink, fontSize = 12.sp)
                    Text("Auszahlungen nach erfasstem Zahlungsdatum: ${formatEuro(cashTotals.expensePaymentsCents)} · ${cashTotals.expensePaymentCount} Zahlung(en)", color = Ink, fontSize = 12.sp)
                    if (cashExpensesByCategory.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text("Auszahlungen nach eigener Kategorie (Zahlungsjahr)", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        cashExpensesByCategory.forEach { total ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(total.category, color = Muted, modifier = Modifier.weight(1f), fontSize = 12.sp)
                                Text("${total.paymentCount} · ${formatEuro(total.paidCents)}", color = Ink, fontSize = 12.sp)
                            }
                        }
                    }
                    if (legacyInvoicePaymentsWithoutDateCents > 0) Text("Altbestand ohne Zahlungsdatum (alle Jahre): ${formatEuro(legacyInvoicePaymentsWithoutDateCents)} Zahlungseingang(e)", color = Muted, fontSize = 11.sp)
                    if (expensesWithoutPaymentEventCount > 0) Text("${expensesWithoutPaymentEventCount} Ausgabe(n) aus ${report.year} ohne erfasste Auszahlung (offen oder nicht dokumentiert)", color = Muted, fontSize = 11.sp)
                    Text("Nur dokumentierte Zahlungsereignisse, gruppiert nach eigener Kategorie – keine steuerliche Zuordnung, EÜR oder Steuerberechnung. Nicht eingetragene Zahlungen, Anlagen/AfA, private Anteile, durchlaufende Posten und steuerliche Korrekturen fehlen.", color = Muted, fontSize = 11.sp)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Prüfen", fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                    Text("Offene Rechnungen: ${formatEuro(report.openInvoiceCents)}", color = Ink)
                    Text("Überfällige Rechnungen: ${report.overdueInvoiceCount}", color = if (report.overdueInvoiceCount > 0) Color(0xFF9B3D24) else Muted)
                    Text("Ausgaben ohne Beleg: ${report.missingReceiptCount}", color = if (report.missingReceiptCount > 0) Color(0xFF9B3D24) else Muted)
                }
            }
        }
        item { Text("Weitere Werkzeuge", fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp) }
        item { TaskRow("Absender- und Steuerdaten", "Tätigkeit, Rechtsform, Adresse und Umsatzsteuer", "Profil öffnen", Icons.Default.Tune, onClick = { onAction("Steuerprofil") }) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Eigene Steuertermine", fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                    Text("Deine Fristen · Erinnerung am eingetragenen Fälligkeitstag um 09:00", color = Muted, fontSize = 11.sp)
                }
                IconButton(onClick = { deadlineTitle = ""; deadlineDate = LocalDate.now().plusMonths(1).toString(); deadlineNote = ""; deadlineError = null; deadlineDialog = true }) {
                    Icon(Icons.Default.Add, "Steuertermin hinzufügen", tint = Forest)
                }
            }
        }
        if (deadlines.isEmpty()) item { EmptyState("Noch keine Termine", "Trage selbst eine Frist und das von dir geprüfte Fälligkeitsdatum ein.") }
        items(deadlines.sortedWith(compareBy<TaxDeadline> { it.completed }.thenBy { it.dueDate }), key = TaxDeadline::id) { deadline ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(deadline.title, color = Ink, fontWeight = FontWeight.SemiBold)
                        Text("${deadline.dueDate} · ${taxDeadlineStatus(deadline)}", color = if (taxDeadlineStatus(deadline) == "Überfällig") Color(0xFF9B3D24) else Muted, fontSize = 12.sp)
                        if (deadline.note.isNotBlank()) Text(deadline.note, color = Muted, fontSize = 11.sp)
                    }
                    if (!deadline.completed) IconButton(onClick = { onSaveDeadlines(deadlines.map { if (it.id == deadline.id) it.copy(completed = true) else it }) }) {
                        Icon(Icons.Default.CheckCircleOutline, "Als erledigt markieren", tint = Forest)
                    }
                    IconButton(onClick = { onSaveDeadlines(deadlines.filterNot { it.id == deadline.id }) }) {
                        Icon(Icons.Default.DeleteOutline, "Termin löschen", tint = Muted)
                    }
                }
            }
        }
        item { OutlinedButton(onClick = { onAction("Steuerberater teilen") }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.Share, null); Spacer(Modifier.width(8.dp)); Text("Mit Steuerberater teilen") } }
    }
    if (deadlineDialog) AlertDialog(
        onDismissRequest = { deadlineDialog = false },
        title = { Text("Eigene Steuerfrist eintragen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(deadlineTitle, { deadlineTitle = it; deadlineError = null }, label = { Text("Bezeichnung") }, singleLine = true)
                OutlinedTextField(deadlineDate, { deadlineDate = it; deadlineError = null }, label = { Text("Fälligkeit (JJJJ-MM-TT)") }, singleLine = true)
                OutlinedTextField(deadlineNote, { deadlineNote = it }, label = { Text("Notiz (optional)") }, minLines = 2)
                Text("Bitte Frist und Datum eigenständig prüfen. KontoKlar leitet keine gesetzlichen Termine ab. Mit erlaubten Android-Mitteilungen gibt es am Fälligkeitstag um 09:00 eine Erinnerung.", color = Muted, fontSize = 11.sp)
                deadlineError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    deadlineTitle.isBlank() -> deadlineError = "Bitte gib eine Bezeichnung ein."
                    deadlineTitle.length > 120 || deadlineNote.length > 500 -> deadlineError = "Bezeichnung max. 120 und Notiz max. 500 Zeichen."
                    runCatching { LocalDate.parse(deadlineDate) }.isFailure -> deadlineError = "Bitte gib ein gültiges Datum im Format JJJJ-MM-TT ein."
                    else -> {
                        onSaveDeadlines(deadlines + TaxDeadline(title = deadlineTitle.trim(), dueDate = deadlineDate, note = deadlineNote.trim()))
                        deadlineDialog = false
                    }
                }
            }) { Text("Termin speichern", color = Forest) }
        },
        dismissButton = { TextButton(onClick = { deadlineDialog = false }) { Text("Abbrechen") } }
    )
}

@Composable
private fun SupportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hilfe & Support", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Daten & Synchronisierung", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("Rechnungen, Ausgaben, Kunden und Bankimporte werden lokal auf diesem Gerät gespeichert. Für den Gerätewechsel kannst du unter Mehr → Dokumente eine verschlüsselte Sicherung erstellen. Das Sicherungspasswort ist nicht wiederherstellbar.", color = Muted, fontSize = 13.sp)
                Text("App aktualisieren", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("Öffne Mehr und verwende die Update-Karte. KontoKlar prüft die GitHub-Veröffentlichung, verifiziert die APK und übergibt sie an den Android-Paketinstaller.", color = Muted, fontSize = 13.sp)
                Text("Rechnungen & Steuern", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("PDF- und Steuerfunktionen sind Arbeitswerkzeuge. Prüfe Pflichtangaben, Fristen und E-Rechnungen selbst oder mit fachlicher Unterstützung. Der Fristenplaner leitet keine gesetzlichen Termine ab.", color = Muted, fontSize = 13.sp)
                Text("Wenn du Unterstützung anfragst, teile nur Informationen, die du selbst freigeben möchtest. Die Diagnose unten enthält keine Buchungen, Belege oder Unternehmensdaten.", color = Muted, fontSize = 12.sp)
                Button(onClick = {
                    val diagnostic = "KontoKlar Android ${BuildConfig.VERSION_NAME} · Android API ${Build.VERSION.SDK_INT}\nKeine Buchungs- oder Profildaten enthalten."
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "KontoKlar Support")
                        putExtra(Intent.EXTRA_TEXT, diagnostic)
                    }
                    context.startActivity(Intent.createChooser(share, "Support-Information teilen"))
                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) {
                    Icon(Icons.Default.Share, null); Spacer(Modifier.width(8.dp)); Text("Unpersönliche Diagnose teilen")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = Forest) } },
        containerColor = Color.White
    )
}

@Composable
private fun MoreScreen(profile: BusinessProfile, onAction: (String) -> Unit) {
    var releaseHistoryOpen by remember { mutableStateOf(false) }
    var licensesOpen by remember { mutableStateOf(false) }
    val labelStatements = stringResource(R.string.action_statements)
    val labelDocuments = stringResource(R.string.menu_documents)
    val labelSettings = stringResource(R.string.menu_settings)
    val labelReleaseNotes = stringResource(R.string.menu_release_notes)
    val labelLicenses = stringResource(R.string.menu_licenses)
    val labelHelp = stringResource(R.string.menu_help)
    val links = listOf(
        Triple(labelStatements, Icons.Default.AccountBalanceWallet, "Kontoauszüge & Abgleich"),
        Triple("Kunden", Icons.Default.People, "Kunden"),
        Triple("Angebote", Icons.Default.RequestQuote, "Angebote"),
        Triple("Produkte & Dienstleistungen", Icons.Default.Inventory2, "Produkte & Dienstleistungen"),
        Triple("Projekte", Icons.Default.Folder, "Projekte"),
        Triple("Wiederkehrende Rechnungen", Icons.Default.Repeat, "Wiederkehrende Rechnungen"),
        Triple("Wiederkehrende Ausgaben", Icons.Default.Repeat, "Wiederkehrende Ausgaben"),
        Triple(labelDocuments, Icons.Default.Folder, "Dokumente"),
        Triple("Steuerübersicht", Icons.Default.AutoAwesome, "Steuerübersicht"),
        Triple("Mit Buchhalter teilen", Icons.Default.Share, "Mit Buchhalter teilen"),
        Triple(labelSettings, Icons.Default.Settings, "Einstellungen"),
        Triple(labelReleaseNotes, Icons.Default.History, "RELEASE_HISTORY"),
        Triple(labelLicenses, Icons.Default.Description, "LICENSES"),
        Triple(labelHelp, Icons.Default.HelpOutline, "Hilfe & Support")
    )
    LazyColumn(contentPadding = PaddingValues(18.dp, 14.dp, 18.dp, 90.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) { Column(Modifier.padding(18.dp)) { Text(profile.businessName.ifBlank { profile.contactName }.ifBlank { "Unternehmensprofil" }, fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp); Text(listOf(profile.activity, profile.legalForm, profile.street, listOf(profile.postalCode, profile.city).filter(String::isNotBlank).joinToString(" ")).filter(String::isNotBlank).joinToString(" · ").ifBlank { if (profile.businessName.isBlank() && profile.contactName.isBlank()) "Noch nicht eingerichtet · Daten bleiben lokal" else "Lokale Unternehmensdaten" }, color = Muted, fontSize = 13.sp) } } }
        item { AppUpdateCard() }
        items(links) { (label, icon, action) -> Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(14.dp)).clickable { when (action) { "RELEASE_HISTORY" -> releaseHistoryOpen = true; "LICENSES" -> licensesOpen = true; else -> onAction(action) } }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = Forest); Spacer(Modifier.width(14.dp)); Text(label, color = Ink, modifier = Modifier.weight(1f)); Icon(Icons.Default.ChevronRight, null, tint = Muted) } }
    }
    if (releaseHistoryOpen) {
        ReleaseHistoryScreen(onClose = { releaseHistoryOpen = false })
    }
    if (licensesOpen) {
        LicenseScreen(onClose = { licensesOpen = false })
    }
}

@Composable
private fun ReleaseHistoryScreen(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ReleaseHistoryEntry>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        loading = true
        runCatching { fetchReleaseHistory(10) }
            .onSuccess { entries = it; error = null }
            .onFailure { error = it.message ?: "Versionshinweise konnten nicht geladen werden." }
        loading = false
    }
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().background(Mint).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.History, null, tint = Forest)
            Spacer(Modifier.width(10.dp))
            Text("Versionshinweise", color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Schließen", color = Forest) }
        }
        Text("Alle öffentlichen GitHub-Releases für KontoKlar werden hier lokal aus dem öffentlichen API geladen.", color = Muted, fontSize = 11.sp)
        when {
            loading -> Text("Lade Versionsverlauf …", color = Muted, fontSize = 12.sp)
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            entries.isEmpty() -> Text("Bisher sind keine Releases verfügbar.", color = Muted, fontSize = 12.sp)
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(entries, key = { it.version + it.publishedAt }) { entry ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("v${entry.version}", color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                                if (entry.apkUrl.isNotBlank()) {
                                    TextButton(onClick = {
                                        val view = Intent(Intent.ACTION_VIEW, Uri.parse(entry.apkUrl))
                                        if (view.resolveActivity(ctx.packageManager) != null) ctx.startActivity(view)
                                    }) { Text("APK öffnen", color = Forest) }
                                }
                            }
                            if (entry.publishedAt.isNotBlank()) Text(entry.publishedAt.take(10), color = Muted, fontSize = 11.sp)
                            Text(entry.notes.ifBlank { "Keine Beschreibung vorhanden." }, color = Ink, fontSize = 13.sp)
                        }
                    }
                }
        }
    }
}
}

@Composable
private fun LicenseScreen(onClose: () -> Unit) {
    val labelTitle = stringResource(R.string.menu_licenses)
    val actionClose = stringResource(R.string.action_close)
    Column(Modifier.fillMaxSize().background(Mint).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Description, null, tint = Forest)
            Spacer(Modifier.width(10.dp))
            Text(labelTitle, color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(actionClose, color = Forest) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("KontoKlar", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                        Text("Copyright 2026 KontoKlar", color = Muted, fontSize = 11.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Jetpack Compose · AndroidX · Material 3", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("PDFBox-Android (com.tom-roush)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("ML Kit Text Recognition (Google)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("ML Kit Terms of Service", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("kXML 2 (org.kxml2)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("MIT License / Public Domain", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("JUnit (Tests)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Eclipse Public License 1.0", color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DataManagementDialog(
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onDriveExport: () -> Unit,
    onDelete: () -> Unit
) {
    val actionExport = stringResource(R.string.backup_export)
    val actionRestore = stringResource(R.string.backup_restore)
    val actionDriveBackup = stringResource(R.string.backup_drive)
    val actionDeleteAll = stringResource(R.string.backup_delete_all)
    val actionClose = stringResource(R.string.action_close)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dokumente & Datensicherung", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Erstelle eine passwortgeschützte Sicherung mit Rechnungen und datierten Zahlungseingängen, Angeboten, wiederkehrenden Rechnungs- und Ausgabevorlagen, Kunden, Ausgaben, importierten Bankumsätzen, Profilangaben und Belegen. Die Verschlüsselung schützt die Datei auch außerhalb dieses Geräts. Bewahre das Passwort sicher auf – es kann nicht wiederhergestellt werden. Ältere unverschlüsselte ZIP-Sicherungen lassen sich weiterhin importieren.", color = Muted, fontSize = 13.sp)
                Button(onClick = onExport, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) {
                    Icon(Icons.Default.Backup, null); Spacer(Modifier.width(8.dp)); Text(actionExport)
                }
                OutlinedButton(onClick = onDriveExport, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.CloudUpload, null); Spacer(Modifier.width(8.dp)); Text(actionDriveBackup)
                }
                OutlinedButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Restore, null); Spacer(Modifier.width(8.dp)); Text(actionRestore)
                }
                OutlinedButton(onClick = onDelete, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Default.DeleteForever, null); Spacer(Modifier.width(8.dp)); Text(actionDeleteAll)
                }
                Text("Eine Wiederherstellung ersetzt den aktuellen lokalen Datenbestand erst nach deiner Bestätigung.", color = Muted, fontSize = 11.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(actionClose, color = Forest) } },
        containerColor = Color.White
    )
}

@Composable
private fun AppUpdateCard() {
    val context = LocalContext.current
    var release by remember { mutableStateOf<AppRelease?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var installerOpened by remember { mutableStateOf(false) }
    var openNotesDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val checkForUpdates: () -> Unit = {
        if (!checking && !downloading) {
            checking = true
            error = null
            scope.launch {
                runCatching { fetchLatestRelease() }
                    .onSuccess { release = it }
                    .onFailure { error = it.message ?: "Release konnte nicht geladen werden." }
                checking = false
            }
        }
    }
    val startDownload: (AppRelease) -> Unit = { latest ->
        if (!downloading) {
            downloading = true
            error = null
            installerOpened = false
            scope.launch {
                runCatching {
                    val apk = downloadVerifiedApk(context.cacheDir, latest)
                    verifyUpdateApk(context, apk)
                    val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
                    val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE)
                        .setDataAndType(apkUri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    check(installIntent.resolveActivity(context.packageManager) != null) { "Auf diesem Gerät wurde kein Android-Paketinstaller gefunden." }
                    context.startActivity(installIntent)
                    installerOpened = true
                }.onFailure { failure ->
                    error = failure.message?.takeIf { it.isNotBlank() } ?: "Update konnte nicht vorbereitet werden. Bitte erneut versuchen."
                }
                downloading = false
            }
        }
    }
    val installPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val latest = release
        if (Build.VERSION.SDK_INT >= 26 && context.packageManager.canRequestPackageInstalls() && latest != null) {
            startDownload(latest)
        } else if (latest != null) {
            error = "Bitte erlaube KontoKlar in Android, Apps aus dieser Quelle zu installieren, und tippe danach erneut auf „Update installieren“."
        }
    }
    LaunchedEffect(Unit) {
        checkForUpdates()
    }
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.SystemUpdate, null, tint = Forest)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("App-Updates", color = Ink, fontWeight = FontWeight.Bold)
                    Text("Installiert: ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp)
                }
                if (checking) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Forest)
                else TextButton(onClick = checkForUpdates, enabled = !downloading) { Text("Prüfen") }
            }
            when {
                checking -> Text("Suche nach einer neuen Version …", color = Muted, fontSize = 12.sp)
                release == null -> Text("Kein Release gefunden.", color = Muted, fontSize = 12.sp)
                else -> {
                    val latest = release!!
                    val hasUpdate = isNewerVersion(latest.version, BuildConfig.VERSION_NAME)
                    Text(if (hasUpdate) "Version ${latest.version} ist verfügbar." else "Du verwendest die aktuelle Version (${latest.version}).", color = if (hasUpdate) Forest else Muted, fontSize = 12.sp)
                    if (latest.notes.isNotBlank()) Text(latest.notes, color = Muted, fontSize = 11.sp, maxLines = 5)
                    if (latest.notes.isNotBlank()) TextButton(onClick = { openNotesDialog = true }) { Text("Vollständige Notizen anzeigen", color = Forest, fontSize = 12.sp) }
                    if (latest.apkUrl.isNotBlank()) TextButton(onClick = {
                        val shareText = "KontoKlar v${latest.version} ist verfügbar. APK: ${latest.apkUrl}" + if (latest.notes.isNotBlank()) "\n\n${latest.notes}" else ""
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "KontoKlar v${latest.version}")
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        context.startActivity(Intent.createChooser(intent, "Update teilen"))
                    }) { Text("Update-Link teilen", color = Forest, fontSize = 12.sp) }
                    if (hasUpdate) {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                                    installPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                } else {
                                    startDownload(latest)
                                }
                            },
                            enabled = !downloading && !installerOpened,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Forest),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (downloading) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            Text(when {
                                downloading -> "APK wird geprüft …"
                                installerOpened -> "Im Android-Installer geöffnet"
                                else -> "Update installieren"
                            })
                        }
                        if (downloading) Text("APK wird geladen und auf Echtheit geprüft …", color = Muted, fontSize = 11.sp)
                        if (installerOpened) Text("Bestätige die Installation im Android-Systemdialog.", color = Forest, fontSize = 11.sp)
                        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                            Text("Für die Installation musst du KontoKlar einmalig in den Android-Einstellungen als Installationsquelle erlauben.", color = Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            Text("Downloads kommen signiert aus den öffentlichen GitHub-Releases. Android zeigt vor dem Installieren seine Systembestätigung.", color = Muted, fontSize = 10.sp)
        }
    }
    if (openNotesDialog && release != null) {
        val latest = release!!
        AlertDialog(
            onDismissRequest = { openNotesDialog = false },
            title = { Text("Release v${latest.version}") },
            text = { Text(latest.notes.ifBlank { "Keine Beschreibung vorhanden." }, color = Ink, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { openNotesDialog = false }) { Text("Schließen", color = Forest) } },
            dismissButton = {
                TextButton(onClick = {
                    openNotesDialog = false
                    val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(latest.apkUrl))
                    if (viewIntent.resolveActivity(context.packageManager) != null) context.startActivity(viewIntent)
                }) { Text("Im Browser öffnen", color = Forest) }
            },
            containerColor = Color.White
        )
    }
}

@Composable
private fun Balance(label: String, value: String) { Column { Text(label, color = Color.White.copy(alpha = .72f), fontSize = 11.sp); Text(value, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) } }

@Composable
private fun SectionTitle(title: String, trailing: String) { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f)); if (trailing.isNotBlank()) Text(trailing, color = Muted, fontSize = 12.sp) } }

@Composable
private fun MetricCard(label: String, value: String, note: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(15.dp)) { Icon(icon, null, tint = Forest, modifier = Modifier.size(20.dp)); Spacer(Modifier.height(12.dp)); Text(value, color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp); Text(label, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium); Text(note, color = Muted, fontSize = 11.sp) }
    }
}

@Composable
private fun TaskRow(title: String, subtitle: String, tag: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(Mint, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Forest, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(title, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp); Text(subtitle, color = Muted, fontSize = 11.sp) }
        Text(tag, color = Forest, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
    }
}

@Composable
private fun EntryRow(entry: Entry, onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(entry.tint, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) { Icon(entry.icon, null, tint = Forest, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(entry.title, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp); Text(entry.subtitle, color = Muted, fontSize = 11.sp) }
        Text(entry.amount, color = if (entry.amount.startsWith("+")) Forest else Ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    }
}

@Composable
private fun EmptyState(title: String, body: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Inbox, null, tint = Forest, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(8.dp)); Text(title, color = Ink, fontWeight = FontWeight.Bold)
            Text(body, color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun InvoiceDetailsDialog(
    invoice: Invoice,
    payments: List<InvoicePayment>,
    profile: BusinessProfile,
    onDismiss: () -> Unit,
    onExportXml: () -> Unit,
    onSharePdf: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onRegisterPayment: (Long) -> Unit,
    onPaymentReminder: () -> Unit,
    onStatusChange: (String) -> Unit
) {
    var paymentAmount by remember(invoice.id, invoice.paidCents) { mutableStateOf("") }
    var paymentError by remember(invoice.id, invoice.paidCents) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(invoice.number.ifBlank { "Rechnung" }, color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(invoice.customer, color = Ink, fontWeight = FontWeight.SemiBold)
                invoiceLines(invoice).forEachIndexed { index, line -> Text("${index + 1}. ${line.description} · ${formatEuro(line.amountCents)}", color = Muted) }
                Text("Betrag: ${formatEuro(invoice.amountCents)}", color = Ink)
                if (invoice.status != "Entwurf") Text("Erhalten: ${formatEuro((invoice.amountCents - invoiceOutstandingCents(invoice)).coerceAtLeast(0))} · Restbetrag: ${formatEuro(invoiceOutstandingCents(invoice))}", color = Ink, fontWeight = FontWeight.Medium)
                if (invoice.status != "Entwurf") {
                    val loggedPaymentCents = payments.sumOf(InvoicePayment::amountCents)
                    Text("Zahlungseingänge", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    payments.sortedBy(InvoicePayment::date).forEach { payment ->
                        Text("${payment.date} · ${formatEuro(payment.amountCents)} · ${if (payment.source == "Kontoauszug") "Kontoauszug" else "manuell erfasst"}", color = Muted, fontSize = 12.sp)
                    }
                    val legacyPaidCents = (invoice.paidCents - loggedPaymentCents).coerceAtLeast(0L)
                    if (legacyPaidCents > 0L) Text("Altbestand: ${formatEuro(legacyPaidCents)} bereits als bezahlt gespeichert, aber ohne historisches Zahlungsdatum.", color = Muted, fontSize = 11.sp)
                    else if (payments.isEmpty()) Text("Noch keine Zahlungseingänge erfasst.", color = Muted, fontSize = 11.sp)
                }
                invoice.vatRatePercent?.let { rate ->
                    val amounts = invoiceTaxBreakdown(invoice, rate)
                    Text("USt.-Satz bei Erstellung: $rate % · Netto ${formatEuro(amounts.netCents)} · USt. ${formatEuro(amounts.vatCents)}", color = Muted, fontSize = 12.sp)
                } ?: Text("Kein Steuersatz-Snapshot (Altbestand)", color = Muted, fontSize = 12.sp)
                Text("Datum: ${invoice.date} · fällig: ${invoice.dueDate}", color = Muted, fontSize = 12.sp)
                Text("Status: ${invoice.status}", color = Forest, fontWeight = FontWeight.SemiBold)
                if (paymentReminderEligible(invoice)) {
                    OutlinedButton(onClick = onPaymentReminder, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Email, null); Spacer(Modifier.width(8.dp)); Text("Zahlungserinnerung per E-Mail vorbereiten")
                    }
                    Text("Öffnet eine bearbeitbare Nachricht in deiner E-Mail-App. KontoKlar versendet nichts automatisch.", color = Muted, fontSize = 11.sp)
                }
                Text(if (invoice.status == "Entwurf") "Das PDF wird ausdrücklich als unvollständiger Entwurf gekennzeichnet." else "Für versendete Rechnungen wird ein finaler PDF-Stand mit Rechnungsnummer und gespeicherten Steuerdaten erzeugt.", color = Muted, fontSize = 11.sp)
                val xmlErrors = XRechnung.validationErrors(invoice, profile)
                OutlinedButton(onClick = onExportXml, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Code, null); Spacer(Modifier.width(8.dp)); Text("XRechnung-XML speichern")
                }
                Text(if (xmlErrors.isEmpty()) "${invoiceLines(invoice).size} Position(en) · deutsches Inland · Regelsteuersatz" else "Voraussetzungen: ${xmlErrors.joinToString(" ")}", color = Muted, fontSize = 11.sp)
                OutlinedButton(onClick = onSharePdf, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PictureAsPdf, null); Spacer(Modifier.width(8.dp)); Text(if (invoice.status == "Entwurf") "Entwurfs-PDF teilen" else "Finale Rechnung als PDF teilen")
                }
                OutlinedButton(onClick = onDuplicate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("Als neuen Entwurf duplizieren")
                }
                if (invoice.status == "Entwurf") {
                    OutlinedButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Edit, null); Spacer(Modifier.width(8.dp)); Text("Entwurf bearbeiten")
                    }
                    TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Text("Entwurf löschen", color = MaterialTheme.colorScheme.error)
                    }
                    Text("Nach der Fälligkeit kann KontoKlar einmalig eine lokale Zahlungserinnerung anzeigen. Android-Mitteilungen müssen dafür erlaubt sein.", color = Muted, fontSize = 11.sp)
                    Button(onClick = { onStatusChange("Versendet") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) { Text("Als versendet markieren") }
                } else if (invoice.status == "Versendet" || invoice.status == "Teilbezahlt") {
                    OutlinedTextField(
                        value = paymentAmount,
                        onValueChange = { paymentAmount = it; paymentError = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Zahlungseingang (€)") },
                        supportingText = { Text("Offen: ${formatEuro(invoiceOutstandingCents(invoice))}") },
                        singleLine = true
                    )
                    paymentError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        val cents = parseEuroCents(paymentAmount)
                        if (cents == null || cents <= 0) paymentError = "Bitte einen gültigen positiven Betrag eingeben."
                        else onRegisterPayment(cents)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Zahlung erfassen", color = Forest) }
                    Button(onClick = { onStatusChange("Bezahlt") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) { Text(if (invoice.status == "Teilbezahlt") "Restbetrag manuell als bezahlt markieren" else "Als bezahlt markieren") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = Forest) } },
        containerColor = Color.White
    )
}

@Composable
private fun ExpenseDetailsDialog(
    expense: Expense,
    payments: List<ExpensePayment>,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onRegisterPayment: (Long, LocalDate) -> Unit,
    onDeletePayment: (String) -> Unit,
    onOpenReceipt: () -> Unit
) {
    var paymentAmount by remember(expense.id) { mutableStateOf("") }
    var paymentDate by remember(expense.id) { mutableStateOf(LocalDate.now().toString()) }
    var paymentError by remember(expense.id) { mutableStateOf<String?>(null) }
    var paymentToDelete by remember(expense.id) { mutableStateOf<ExpensePayment?>(null) }
    val paidCents = expensePaidCents(expense, payments)
    val outstandingCents = (expense.amountCents - paidCents).coerceAtLeast(0L)
    paymentToDelete?.let { payment ->
        AlertDialog(
            onDismissRequest = { paymentToDelete = null },
            title = { Text("Auszahlung entfernen?") },
            text = { Text("${formatEuro(payment.amountCents)} vom ${payment.date} wird aus dem Zahlungsnachweis gelöscht. Eine zugeordnete Bankbuchung bleibt erhalten und wird wieder freigegeben.") },
            confirmButton = {
                TextButton(onClick = { paymentToDelete = null; onDeletePayment(payment.id) }) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { paymentToDelete = null }) { Text("Abbrechen") } }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(expense.merchant, color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("${expense.category} · ${expense.date}", color = Muted, fontSize = 12.sp)
                Text(formatEuro(expense.amountCents), color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("Erfasste Auszahlungen: ${formatEuro(paidCents)} · Restbetrag: ${formatEuro(outstandingCents)}", color = Forest, fontSize = 12.sp)
                payments.sortedBy(ExpensePayment::date).forEach { payment ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${payment.date} · ${formatEuro(payment.amountCents)} · ${if (payment.source == "Kontoauszug") "Kontoauszug" else "manuell"}", color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { paymentToDelete = payment }) { Text("Storno", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                    }
                }
                if (outstandingCents > 0) {
                    OutlinedTextField(
                        value = paymentAmount,
                        onValueChange = { paymentAmount = it; paymentError = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Auszahlung (€)") },
                        supportingText = { Text("Noch offen: ${formatEuro(outstandingCents)}") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = paymentDate,
                        onValueChange = { paymentDate = it; paymentError = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Zahlungsdatum (JJJJ-MM-TT)") },
                        singleLine = true
                    )
                    paymentError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        val cents = parseEuroCents(paymentAmount)
                        val date = runCatching { LocalDate.parse(paymentDate) }.getOrNull()
                        when {
                            cents == null || cents <= 0 -> paymentError = "Bitte einen gültigen positiven Betrag eingeben."
                            cents > outstandingCents -> paymentError = "Der Betrag ist höher als der offene Ausgabenbetrag."
                            date == null -> paymentError = "Bitte gib ein gültiges Zahlungsdatum im Format JJJJ-MM-TT ein."
                            else -> {
                                onRegisterPayment(cents, date)
                                paymentAmount = ""
                                paymentDate = LocalDate.now().toString()
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Auszahlung erfassen", color = Forest) }
                }
                expense.inputVatCents?.let { vat ->
                    Text("USt. laut Beleg: ${formatEuro(vat)}", color = Forest, fontSize = 13.sp)
                    Text("Nettoanteil rechnerisch: ${formatEuro(expense.amountCents - vat)}", color = Muted, fontSize = 12.sp)
                }
                if (expense.note.isNotBlank()) Text(expense.note, color = Muted)
                if (!expense.receiptUri.isNullOrBlank()) {
                    OutlinedButton(onClick = onOpenReceipt, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.AttachFile, null); Spacer(Modifier.width(8.dp)); Text("Angehängten Beleg öffnen")
                    }
                } else Text("Zu dieser Ausgabe ist kein Beleg angehängt.", color = Muted, fontSize = 12.sp)
                OutlinedButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Edit, null); Spacer(Modifier.width(8.dp)); Text("Ausgabe bearbeiten")
                }
                OutlinedButton(onClick = onDuplicate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("Als neuen Eintrag duplizieren")
                }
                TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Text("Ausgabe löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = Forest) } },
        containerColor = Color.White
    )
}

@Composable
private fun ActionDialog(
    title: String,
    existingInvoice: Invoice?,
    existingExpense: Expense?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onCreateInvoice: (Invoice) -> Unit,
    onCreateExpense: (Expense) -> Unit,
    profile: BusinessProfile,
    customers: List<Customer>,
    products: List<Product>,
    projects: List<Project>,
    onSaveProfile: (BusinessProfile) -> Unit
) {
    var customer by remember(title, existingInvoice?.id) { mutableStateOf(existingInvoice?.customer.orEmpty()) }
    var selectedCustomer by remember(title, existingInvoice?.id) { mutableStateOf(customers.firstOrNull { it.id == existingInvoice?.customerId }) }
    var customerMenuExpanded by remember { mutableStateOf(false) }
    var productMenuExpanded by remember { mutableStateOf(false) }
    var projectMenuExpanded by remember { mutableStateOf(false) }
    var selectedProjectId by remember(title, existingInvoice?.id, existingExpense?.id) { mutableStateOf(existingInvoice?.projectId ?: existingExpense?.projectId) }
    val invoiceLineInputs = remember(title, existingInvoice?.id) {
        mutableStateListOf<InvoiceLineInput>().apply {
            addAll(existingInvoice?.let(::invoiceLines)?.map { InvoiceLineInput(it.description, formatEuro(it.amountCents)) }
                ?: listOf(InvoiceLineInput("", "")))
        }
    }
    var amount by remember(title, existingExpense?.id, existingInvoice?.id) { mutableStateOf((existingInvoice?.amountCents ?: existingExpense?.amountCents)?.let(::formatEuro).orEmpty()) }
    var inputVat by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.inputVatCents?.let(::formatEuro).orEmpty()) }
    var category by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.category ?: "Sonstiges") }
    var merchant by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.merchant.orEmpty()) }
    var note by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.note.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var categoryExpanded by remember { mutableStateOf(false) }
    var receiptUri by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.receiptUri) }
    var expenseDate by remember(title, existingExpense?.id) { mutableStateOf(existingExpense?.date ?: LocalDate.now().toString()) }
    var invoiceDate by remember(title, existingInvoice?.id) { mutableStateOf(existingInvoice?.date ?: LocalDate.now().toString()) }
    var serviceDate by remember(title, existingInvoice?.id) { mutableStateOf(existingInvoice?.serviceDate ?: LocalDate.now().toString()) }
    var invoiceDueDate by remember(title, existingInvoice?.id) { mutableStateOf(existingInvoice?.dueDate ?: LocalDate.now().plusDays(profile.paymentTermsDays.toLong()).toString()) }
    var scanStatus by remember { mutableStateOf<String?>(null) }
    var cameraOutputUri by remember { mutableStateOf<Uri?>(null) }
    var businessName by remember { mutableStateOf(profile.businessName) }
    var businessActivity by remember { mutableStateOf(profile.activity) }
    var legalForm by remember { mutableStateOf(profile.legalForm) }
    var businessEmail by remember { mutableStateOf(profile.email) }
    var contactName by remember { mutableStateOf(profile.contactName) }
    var contactPhone by remember { mutableStateOf(profile.phone) }
    var businessIban by remember { mutableStateOf(profile.iban) }
    var street by remember { mutableStateOf(profile.street) }
    var postalCode by remember { mutableStateOf(profile.postalCode) }
    var city by remember { mutableStateOf(profile.city) }
    var taxNumber by remember { mutableStateOf(profile.taxNumber) }
    var vatId by remember { mutableStateOf(profile.vatId) }
    var invoicePrefix by remember { mutableStateOf(profile.invoicePrefix) }
    var paymentTermsDays by remember { mutableStateOf(profile.paymentTermsDays.toString()) }
    var vatRatePercent by remember { mutableStateOf(profile.vatRatePercent.toString()) }
    val isInvoice = title.contains("Rechnung", true)
    val isExpense = title.contains("Beleg", true) || title.contains("Ausgabe", true)
    val isProfile = title == "Unternehmensprofil"
    val context = LocalContext.current
    val saveScope = rememberCoroutineScope()
    var isSavingExpense by remember { mutableStateOf(false) }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            receiptUri = uri.toString()
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val imageUri = cameraOutputUri
        if (captured && imageUri != null) {
            receiptUri = imageUri.toString()
            scanStatus = "Beleg wird lokal ausgelesen …"
            scanReceipt(context, imageUri,
                onResult = { result ->
                    result.merchant?.let { merchant = it }
                    result.date?.let { expenseDate = it }
                    result.amountCents?.let { amount = formatEuro(it) }
                    result.suggestedCategory?.let { category = it }
                    scanStatus = if (result.merchant == null && result.date == null && result.amountCents == null && result.suggestedCategory == null)
                        "Kein sicherer Vorschlag erkannt. Bitte Angaben manuell ergänzen."
                    else "Vorschläge für Händler, Datum, Betrag${result.suggestedCategory?.let { " und Kategorie ($it)" }.orEmpty()} übernommen – bitte prüfen."
                },
                onError = { scanStatus = "Texterkennung fehlgeschlagen: $it. Du kannst die Angaben manuell erfassen." }
            )
        } else if (!captured) scanStatus = "Aufnahme abgebrochen."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (isProfile) {
                    Text("Diese Angaben bleiben auf diesem Gerät. Prüfe Pflichtangaben vor dem Versand deiner Rechnungen.", color = Muted, fontSize = 12.sp)
                    OutlinedTextField(businessName, { businessName = it }, label = { Text("Name / Unternehmen") }, singleLine = true)
                    OutlinedTextField(businessActivity, { businessActivity = it.take(120) }, label = { Text("Tätigkeitsbereich (eigene Angabe)") }, singleLine = true)
                    OutlinedTextField(legalForm, { legalForm = it.take(80) }, label = { Text("Rechtsform (eigene Angabe)") }, singleLine = true)
                    OutlinedTextField(businessEmail, { businessEmail = it }, label = { Text("Geschäftliche E-Mail für E-Rechnungen") }, singleLine = true)
                    OutlinedTextField(contactName, { contactName = it }, label = { Text("Ansprechpartner für Rechnungen") }, singleLine = true)
                    OutlinedTextField(contactPhone, { contactPhone = it }, label = { Text("Telefon des Ansprechpartners") }, singleLine = true)
                    OutlinedTextField(street, { street = it }, label = { Text("Straße und Hausnummer") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(postalCode, { postalCode = it }, label = { Text("PLZ") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(city, { city = it }, label = { Text("Ort") }, modifier = Modifier.weight(2f), singleLine = true)
                    }
                    OutlinedTextField(taxNumber, { taxNumber = it }, label = { Text("Steuernummer (optional)") }, singleLine = true)
                    OutlinedTextField(vatId, { vatId = it }, label = { Text("USt-IdNr. (optional)") }, singleLine = true)
                    OutlinedTextField(businessIban, { businessIban = it }, label = { Text("IBAN für Überweisungen") }, singleLine = true)
                    OutlinedTextField(invoicePrefix, { invoicePrefix = it.take(12) }, label = { Text("Rechnungsnummer-Präfix") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(paymentTermsDays, { paymentTermsDays = it.filter(Char::isDigit).take(2) }, label = { Text("Zahlungsziel (Tage)") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(vatRatePercent, { vatRatePercent = it.filter(Char::isDigit).take(2) }, label = { Text("USt.-Satz (%)") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    Text("Der USt.-Satz wird für den eingeschränkten XRechnung-Export verwendet. Steuerfreie Sonderfälle sind nicht unterstützt.", color = Muted, fontSize = 11.sp)
                } else if (isInvoice) {
                    if (projects.any { it.active }) {
                        Box {
                            OutlinedButton(onClick = { projectMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Folder, null); Spacer(Modifier.width(8.dp)); Text(projects.firstOrNull { it.id == selectedProjectId }?.name ?: "Kein Projekt", modifier = Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null)
                            }
                            DropdownMenu(expanded = projectMenuExpanded, onDismissRequest = { projectMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Kein Projekt") }, onClick = { selectedProjectId = null; projectMenuExpanded = false })
                                projects.filter { it.active }.forEach { project -> DropdownMenuItem(text = { Text(project.name) }, onClick = { selectedProjectId = project.id; projectMenuExpanded = false }) }
                            }
                        }
                    }
                    Box {
                        OutlinedTextField(
                            value = customer,
                            onValueChange = { value ->
                                customer = value
                                selectedCustomer = customers.firstOrNull { it.name.equals(value, ignoreCase = true) }
                                error = null
                            },
                            label = { Text("Kunde / Rechnungsempfänger") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                if (customers.isNotEmpty()) IconButton(onClick = { customerMenuExpanded = true }) { Icon(Icons.Default.ArrowDropDown, "Kunden auswählen") }
                            }
                        )
                        DropdownMenu(expanded = customerMenuExpanded, onDismissRequest = { customerMenuExpanded = false }) {
                            customers.filter { customerQuery -> customerQuery.name.contains(customer, ignoreCase = true) || customer.isBlank() }
                                .forEach { savedCustomer ->
                                    DropdownMenuItem(
                                        text = { Column { Text(savedCustomer.name); Text(listOf(savedCustomer.email, savedCustomer.city).filter(String::isNotBlank).joinToString(" · "), color = Muted, fontSize = 11.sp) } },
                                        onClick = {
                                            customer = savedCustomer.name
                                            selectedCustomer = savedCustomer
                                            customerMenuExpanded = false
                                        }
                                    )
                                }
                        }
                    }
                    selectedCustomer?.let { saved ->
                        if (saved.postalAddress.isNotBlank()) Text("Rechnungsanschrift:\n${saved.postalAddress}", color = Muted, fontSize = 11.sp)
                    }
                    if (products.isNotEmpty()) Box {
                        OutlinedButton(onClick = { productMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Inventory2, null); Spacer(Modifier.width(8.dp)); Text("Aus Produktkatalog übernehmen")
                        }
                        DropdownMenu(expanded = productMenuExpanded, onDismissRequest = { productMenuExpanded = false }) {
                            products.forEach { product ->
                                DropdownMenuItem(
                                    text = { Column { Text(product.name); Text(formatEuro(product.unitPriceCents), color = Muted, fontSize = 11.sp) } },
                                    onClick = {
                                        val line = InvoiceLineInput(product.description.ifBlank { product.name }, formatEuro(product.unitPriceCents))
                                        if (invoiceLineInputs.size == 1 && invoiceLineInputs[0].description.isBlank() && invoiceLineInputs[0].amount.isBlank()) invoiceLineInputs[0] = line
                                        else if (invoiceLineInputs.size < 20) invoiceLineInputs.add(line)
                                        productMenuExpanded = false
                                        error = null
                                    }
                                )
                            }
                        }
                    }
                    Text("Rechnungspositionen · Bruttobetrag je Position", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    invoiceLineInputs.forEachIndexed { index, line ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedTextField(line.description, { value -> invoiceLineInputs[index] = line.copy(description = value); error = null }, label = { Text("Position ${index + 1} · Leistung") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(line.amount, { value -> invoiceLineInputs[index] = line.copy(amount = value); error = null }, label = { Text("Betrag inkl. USt. (€)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                            if (invoiceLineInputs.size > 1) IconButton(onClick = { invoiceLineInputs.removeAt(index); error = null }) { Icon(Icons.Default.DeleteOutline, "Position entfernen", tint = Muted) }
                        }
                    }
                    OutlinedButton(onClick = {
                        if (invoiceLineInputs.size < 20) invoiceLineInputs.add(InvoiceLineInput("", ""))
                        error = null
                    }, modifier = Modifier.fillMaxWidth(), enabled = invoiceLineInputs.size < 20) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Position hinzufügen (${invoiceLineInputs.size}/20)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(invoiceDate, { invoiceDate = it; error = null }, label = { Text("Rechnungsdatum") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(invoiceDueDate, { invoiceDueDate = it; error = null }, label = { Text("Fällig am") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    OutlinedTextField(serviceDate, { serviceDate = it; error = null }, label = { Text("Leistungsdatum (JJJJ-MM-TT)") }, singleLine = true)
                    Text("Bitte das tatsächliche Leistungsdatum angeben. Die erzeugte XML-Rechnung muss vor Versand fachlich und mit einem Validator geprüft werden.", color = Muted, fontSize = 11.sp)
                    Text("Zahlungsziel: ${profile.paymentTermsDays} Tage · Nummernpräfix: ${profile.invoicePrefix}", color = Muted, fontSize = 11.sp)
                } else if (isExpense) {
                    if (projects.any { it.active }) {
                        Box {
                            OutlinedButton(onClick = { projectMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Folder, null); Spacer(Modifier.width(8.dp)); Text(projects.firstOrNull { it.id == selectedProjectId }?.name ?: "Kein Projekt", modifier = Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null)
                            }
                            DropdownMenu(expanded = projectMenuExpanded, onDismissRequest = { projectMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Kein Projekt") }, onClick = { selectedProjectId = null; projectMenuExpanded = false })
                                projects.filter { it.active }.forEach { project -> DropdownMenuItem(text = { Text(project.name) }, onClick = { selectedProjectId = project.id; projectMenuExpanded = false }) }
                            }
                        }
                    }
                    OutlinedTextField(merchant, { merchant = it; error = null }, label = { Text("Händler / Lieferant") }, singleLine = true)
                    OutlinedTextField(amount, { amount = it; error = null }, label = { Text("Betrag (€)") }, singleLine = true)
                    OutlinedTextField(inputVat, { inputVat = it; error = null }, label = { Text("Enthaltene Vorsteuer laut Beleg (€), optional") }, singleLine = true)
                    Text("Nur den auf dem Beleg ausgewiesenen Steuerbetrag eintragen. Leer lassen, wenn unbekannt.", color = Muted, fontSize = 11.sp)
                    OutlinedTextField(expenseDate, { expenseDate = it; error = null }, label = { Text("Datum (JJJJ-MM-TT)") }, singleLine = true)
                    Box {
                        OutlinedButton(onClick = { categoryExpanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Kategorie: $category", modifier = Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null) }
                        DropdownMenu(expanded = categoryExpanded, onDismissRequest = { categoryExpanded = false }) {
                            listOf("Sonstiges", "Arbeitsmittel", "Reisekosten", "Software", "Büro", "Telefon & Internet", "Bewirtung").forEach { option ->
                                DropdownMenuItem(text = { Text(option) }, onClick = { category = option; categoryExpanded = false })
                            }
                        }
                    }
                    OutlinedTextField(note, { note = it }, label = { Text("Notiz (optional)") }, singleLine = true)
                    OutlinedButton(onClick = { documentPicker.launch(arrayOf("image/*", "application/pdf")) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(if (receiptUri == null) Icons.Default.AttachFile else Icons.Default.CheckCircle, null); Spacer(Modifier.width(8.dp)); Text(if (receiptUri == null) "Foto oder PDF-Beleg anhängen" else "Beleg angehängt · ändern")
                    }
                    OutlinedButton(onClick = {
                        runCatching {
                            val directory = File(context.cacheDir, "receipt-capture").apply { mkdirs() }
                            val imageFile = File(directory, "receipt-${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", imageFile)
                            cameraOutputUri = uri
                            cameraLauncher.launch(uri)
                        }.onFailure { scanStatus = "Kamera konnte nicht gestartet werden: ${it.localizedMessage}" }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.DocumentScanner, null); Spacer(Modifier.width(8.dp)); Text("Fotografieren & Text auslesen")
                    }
                    scanStatus?.let { Text(it, color = if (it.startsWith("Texterkennung fehlgeschlagen")) MaterialTheme.colorScheme.error else Muted, fontSize = 11.sp) }
                    Text("Texterkennung läuft auf dem Gerät. Händler, Datum, Betrag und eine mögliche Kategorie sind unverbindliche, editierbare Vorschläge. Die Kategorie ist keine steuerliche Einstufung.", color = Muted, fontSize = 11.sp)
                } else {
                    Text("Diese Funktion benötigt noch eine externe Anbieteranbindung. Deine Daten werden bis dahin nicht an Dritte gesendet.", color = Muted, fontSize = 13.sp)
                    OutlinedTextField(note, { note = it }, label = { Text("Notiz (optional)") }, singleLine = true)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cents = parseEuroCents(amount)
                val expenseTotalCents = cents ?: 0L
                val parsedInputVat = parseOptionalEuroCents(inputVat)
                val invoiceLinesToSave = invoiceLineInputs.map { line -> InvoiceLine(line.description.trim(), parseEuroCents(line.amount) ?: 0L) }
                val invoiceTotal = runCatching { invoiceLinesToSave.fold(0L) { total, line -> Math.addExact(total, line.amountCents) } }.getOrNull()
                when {
                    isProfile && invoicePrefix.isBlank() -> error = "Bitte gib ein Rechnungsnummer-Präfix an."
                    isProfile && (paymentTermsDays.toIntOrNull() !in 1..90 || vatRatePercent.toIntOrNull() !in 0..27) -> error = "Zahlungsziel: 1–90 Tage; USt.-Satz: 0–27 %."
                    isProfile -> onSaveProfile(BusinessProfile(businessName.trim(), street.trim(), postalCode.trim(), city.trim(), taxNumber.trim(), vatId.trim(), invoicePrefix.trim(), paymentTermsDays.toInt(), vatRatePercent.toInt(), businessEmail.trim(), contactName.trim(), contactPhone.trim(), businessIban.trim(), businessActivity.trim(), legalForm.trim()))
                    isInvoice && customer.isBlank() -> error = "Bitte gib einen Kunden an."
                    isInvoice && invoiceLinesToSave.any { it.description.isBlank() } -> error = "Bitte beschreibe jede Rechnungsposition."
                    isInvoice && invoiceLinesToSave.any { it.amountCents <= 0 } -> error = "Bitte gib für jede Position einen gültigen positiven Betrag an."
                    isInvoice && (invoiceTotal == null || invoiceTotal <= 0) -> error = "Die Summe der Rechnungspositionen muss positiv und gültig sein."
                    isInvoice && (runCatching { LocalDate.parse(invoiceDate) }.isFailure || runCatching { LocalDate.parse(serviceDate) }.isFailure || runCatching { LocalDate.parse(invoiceDueDate) }.isFailure) -> error = "Bitte gib Rechnungs-, Leistungs- und Fälligkeitsdatum als JJJJ-MM-TT an."
                    isExpense && merchant.isBlank() -> error = "Bitte gib einen Händler an."
                    isExpense && runCatching { LocalDate.parse(expenseDate) }.isFailure -> error = "Bitte gib ein Datum im Format JJJJ-MM-TT an."
                    isExpense && inputVat.isNotBlank() && parsedInputVat == null -> error = "Bitte gib eine gültige Vorsteuer zwischen 0,00 € und dem Bruttobetrag an."
                    !isInvoice && cents == null -> error = "Bitte gib einen gültigen positiven Betrag an (z. B. 125,50)."
                    isExpense && parsedInputVat != null && parsedInputVat > expenseTotalCents -> error = "Die Vorsteuer darf nicht höher als der Bruttobetrag sein."
                    isInvoice -> onCreateInvoice(
                        (existingInvoice ?: Invoice(customer = "", description = "", amountCents = 0)).copy(
                            customer = customer.trim(),
                            customerId = selectedCustomer?.id ?: existingInvoice?.takeIf { it.customer == customer.trim() }?.customerId,
                            customerAddress = selectedCustomer?.postalAddress ?: existingInvoice?.takeIf { it.customer == customer.trim() }?.customerAddress.orEmpty(),
                            customerEmail = selectedCustomer?.email ?: existingInvoice?.takeIf { it.customer == customer.trim() }?.customerEmail.orEmpty(),
                            description = invoiceLinesToSave.joinToString(" · ") { it.description },
                            amountCents = invoiceTotal!!,
                            lines = invoiceLinesToSave,
                            date = invoiceDate,
                            serviceDate = serviceDate,
                            dueDate = invoiceDueDate,
                            vatRatePercent = existingInvoice?.vatRatePercent ?: profile.vatRatePercent
                            ,projectId = selectedProjectId
                        )
                    )
                    isExpense -> {
                        val draft = existingExpense?.copy(merchant = merchant.trim(), category = category, amountCents = expenseTotalCents, date = expenseDate, note = note.trim(), receiptUri = receiptUri, inputVatCents = parsedInputVat, projectId = selectedProjectId)
                            ?: Expense(merchant = merchant.trim(), category = category, amountCents = expenseTotalCents, date = expenseDate, note = note.trim(), receiptUri = receiptUri, inputVatCents = parsedInputVat, projectId = selectedProjectId)
                        val source = receiptUri?.let { Uri.parse(it) }
                        isSavingExpense = true
                        saveScope.launch {
                            runCatching {
                                source?.let { withContext(Dispatchers.IO) { encryptReceipt(context, it) } }?.toString()
                            }.onSuccess { safeUri -> onCreateExpense(draft.copy(receiptUri = safeUri)) }
                                .onFailure { error = it.message ?: "Der Beleg konnte nicht verschlüsselt gespeichert werden." }
                            isSavingExpense = false
                        }
                    }
                    else -> onSave("$title geöffnet")
                }
        }, enabled = !isSavingExpense) { Text(if (isSavingExpense) "Beleg wird sicher gespeichert …" else if (isProfile) "Profil speichern" else if (isInvoice && existingInvoice != null) "Änderungen speichern" else if (isInvoice) "Entwurf speichern" else if (isExpense && existingExpense != null) "Änderungen speichern" else if (isExpense) "Ausgabe speichern" else "Weiter", color = Forest) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen", color = Muted) } },
        containerColor = Color.White
    )
}

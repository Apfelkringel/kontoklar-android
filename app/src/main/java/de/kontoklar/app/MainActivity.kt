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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.draw.clip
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

class MainActivity : ComponentActivity() {
    var resumeVersion by mutableIntStateOf(0)
        private set
    var sharedBankStatementUri by mutableStateOf<Uri?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedBankStatementUri = intent.bankStatementUri()
        setContent { KontoKlarTheme { KontoKlarApp() } }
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
private fun KontoKlarApp() {
    val context = LocalContext.current
    val resumeVersion = (context as? MainActivity)?.resumeVersion ?: 0
    val store = remember { LocalData(context) }
    val data = remember { AppState(store) }
    var invoices by data::invoices
    var invoicePayments by data::invoicePayments
    var expenses by data::expenses
    var expensePayments by data::expensePayments
    var bankTransactions by data::bankTransactions
    var bankAccounts by data::bankAccounts
    var bankSecurities by data::bankSecurities
    val liveBanking = remember { LiveBankingClient(context.applicationContext) }
    var bankInstitutions by remember { mutableStateOf<List<BankingInstitution>>(emptyList()) }
    var liveBankConnections by remember { mutableStateOf<List<LiveBankConnection>>(emptyList()) }
    var awaitingInitialBankSnapshot by rememberSaveable { mutableStateOf(false) }
    var bankingBusy by remember { mutableStateOf(false) }
    var bankingMessage by remember { mutableStateOf<String?>(null) }
    var customers by data::customers
    var offers by data::offers
    var products by data::products
    var projects by data::projects
    var timeEntries by data::timeEntries
    var taxDeadlines by data::taxDeadlines
    var recurringPlans by data::recurringPlans
    var recurringExpensePlans by data::recurringExpensePlans
    var profile by data::profile
    var selectedInvoice by remember { mutableStateOf<Invoice?>(null) }
    var invoiceToEdit by remember { mutableStateOf<Invoice?>(null) }
    var invoiceToDelete by remember { mutableStateOf<Invoice?>(null) }
    var selectedExpense by remember { mutableStateOf<Expense?>(null) }
    var expenseToEdit by remember { mutableStateOf<Expense?>(null) }
    var expenseToDelete by remember { mutableStateOf<Expense?>(null) }
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    BackHandler(enabled = page != Page.Home) { page = if (page == Page.Banking) Page.More else Page.Home }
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
    var backupToDrive by remember { mutableStateOf(false) }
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
    LaunchedEffect(invoices, resumeVersion) { withContext(Dispatchers.Default) { InvoiceReminderScheduler.reconcile(context, invoices) } }
    LaunchedEffect(taxDeadlines, resumeVersion) { withContext(Dispatchers.Default) { TaxDeadlineReminderScheduler.reconcile(context, taxDeadlines) } }

    fun persistBankSnapshot(snapshot: LiveBankSnapshot): Int {
        val known = bankTransactions.mapTo(hashSetOf(), BankTransaction::id)
        val fresh = snapshot.transactions.filterNot { it.id in known }
        bankTransactions = fresh + bankTransactions
        if (fresh.isNotEmpty()) store.saveBankTransactions(bankTransactions)
        bankAccounts = bankAccounts.filterNot { it.connectionId == snapshot.connection.id } + snapshot.accounts
        bankSecurities = bankSecurities.filterNot { it.connectionId == snapshot.connection.id } + snapshot.securities
        store.saveBankAccounts(bankAccounts)
        store.saveBankSecurities(bankSecurities)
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
    val matches = remember(bankTransactions, invoices, expenses, expensePayments) { BankMatches.find(bankTransactions, invoices, expenses, expensePayments) }
    val shareBookkeeping: () -> Unit = {
        runCatching { shareBookkeepingCsv(context, invoices, expenses, bankTransactions, invoicePayments, expensePayments, projects, timeEntries) }
            .onFailure { toast = it.message ?: "Export konnte nicht erstellt werden." }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(toast) { toast?.let { snackbar.showSnackbar(it); toast = null } }

    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val isCurrent = { item: Page -> page == item || (page == Page.Banking && item == Page.More) }
    Scaffold(
        containerColor = Canvas,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!wide) NavigationBar(containerColor = Paper, tonalElevation = 0.dp) {
                Page.entries.filterNot { it == Page.Banking }.forEach { item ->
                    NavigationBarItem(
                        selected = isCurrent(item), onClick = { page = item },
                        icon = { Icon(navIcons.getValue(item), null) },
                        label = { Text(navTitles.getValue(item), fontSize = 12.sp, maxLines = 1, softWrap = false) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Forest, selectedTextColor = Forest, indicatorColor = Mint, unselectedIconColor = Muted, unselectedTextColor = Muted)
                    )
                }
            }
        },
        floatingActionButton = {
            if (page == Page.Home || page == Page.Invoices || page == Page.Expenses) {
                FloatingActionButton(onClick = { dialog = when (page) { Page.Expenses -> "Beleg erfassen"; else -> "Neue Rechnung" } }, containerColor = Forest, contentColor = OnForest) {
                    Icon(Icons.Default.Add, contentDescription = "Hinzufügen")
                }
            }
        }
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding), horizontalArrangement = Arrangement.Center) {
        if (wide) NavigationRail(containerColor = Canvas) {
            Page.entries.filterNot { it == Page.Banking }.forEach { item ->
                NavigationRailItem(
                    selected = isCurrent(item), onClick = { page = item },
                    icon = { Icon(navIcons.getValue(item), null) }, label = { Text(navTitles.getValue(item), fontSize = 12.sp) },
                    colors = NavigationRailItemDefaults.colors(selectedIconColor = Forest, selectedTextColor = Forest, indicatorColor = Mint, unselectedIconColor = Muted, unselectedTextColor = Muted)
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Header(navTitles[page] ?: "", profile, onOpenProfile = { dialog = "Unternehmensprofil" })
            when (page) {
                Page.Home -> OverviewScreen(
                    data, matches,
                    onWriteInvoice = { dialog = "Neue Rechnung" },
                    onOpen = { target ->
                        when (target) {
                            TodoTarget.Banking -> page = Page.Banking
                            TodoTarget.Invoices -> page = Page.Invoices
                            TodoTarget.Expenses -> page = Page.Expenses
                            TodoTarget.Taxes -> page = Page.Taxes
                            TodoTarget.RecurringInvoices -> recurringInvoicesOpen = true
                            TodoTarget.RecurringExpenses -> recurringExpensesOpen = true
                        }
                    },
                    onSelectInvoice = { selectedInvoice = it },
                    onSelectExpense = { selectedExpense = it }
                )
                Page.Invoices -> InvoicesScreen(invoices, onSelect = { selectedInvoice = it })
                Page.Expenses -> ExpensesScreen(
                    expenses,
                    onScan = { dialog = "Beleg scannen" },
                    onImportInvoice = { incomingInvoiceLauncher.launch(arrayOf("*/*")) },
                    onSelect = { selectedExpense = it }
                )
                Page.Taxes -> TaxScreen(
                    data,
                    onSaveDeadlines = { updated ->
                        taxDeadlines = updated
                        store.saveTaxDeadlines(updated)
                        if (updated.any { !it.completed } && Build.VERSION.SDK_INT >= 33 &&
                            androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        toast = "Fristenliste aktualisiert"
                    },
                    onOpenProfile = { dialog = "Unternehmensprofil" },
                    onShare = shareBookkeeping
                )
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
                    else if (action == "Mit Buchhalter teilen") shareBookkeeping()
                    else toast = "$action – wird eingerichtet"
                })
                Page.Banking -> BankingScreen(
                    transactions = bankTransactions,
                    accounts = bankAccounts,
                    securities = bankSecurities,
                    invoices = invoices,
                    expenses = expenses,
                    matches = matches,
                    live = if (!liveBanking.isConfigured) null else LiveBankingUi(
                        institutions = bankInstitutions,
                        connections = liveBankConnections,
                        busy = bankingBusy,
                        message = bankingMessage,
                        onConnect = { institution, accountTypes ->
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
                        onRefresh = {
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
                        onSync = { connection ->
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
                        onDelete = { connection ->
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
                        onDeleteProfile = {
                            scope.launch {
                                bankingBusy = true
                                runCatching {
                                    withContext(Dispatchers.IO) { liveBanking.deleteProviderProfile() }
                                }.onSuccess {
                                    liveBankConnections = emptyList()
                                    bankAccounts = bankAccounts.filter { it.connectionId == LOCAL_TRADE_REPUBLIC_CONNECTION_ID }
                                    bankSecurities = bankSecurities.filter { it.connectionId == LOCAL_TRADE_REPUBLIC_CONNECTION_ID }
                                    store.saveBankAccounts(bankAccounts)
                                    store.saveBankSecurities(bankSecurities)
                                    bankingMessage = "Anbieterprofil und Bankfreigaben gelöscht. Lokal importierte Umsätze bleiben erhalten."
                                }.onFailure { bankingMessage = it.message ?: "Bankprofil konnte nicht gelöscht werden." }
                                bankingBusy = false
                            }
                        }
                    ),
                    onImportStatement = { bankStatementImportLauncher.launch(arrayOf("application/pdf", "application/xml", "text/xml", "application/camt.053+xml", "text/csv", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "*/*")) },
                    onOpenUrl = { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure { toast = "Die Seite konnte nicht geöffnet werden." }
                    },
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
            onDelete = { project ->
                runCatching { store.deleteProject(project.id) }
                    .onSuccess { data.reload(); toast = "Projekt gelöscht" }
                    .onFailure { toast = it.message }
            }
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
                        toast = "Entwurf ${invoice.number} erzeugt · nächster Termin ${recurringPlans.firstOrNull { it.id == plan.id }?.nextRunDate?.let(::formatDate).orEmpty()}"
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
                        toast = "Ausgabe für ${formatDate(expense.date)} erfasst · nächster Termin ${recurringExpensePlans.firstOrNull { it.id == plan.id }?.nextRunDate?.let(::formatDate).orEmpty()}"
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
            onExport = { documentsOpen = false; backupToDrive = false; backupPasswordForRestore = false; backupPassword = ""; backupPasswordDialog = true },
            onImport = { documentsOpen = false; backupImportLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) },
            onDriveExport = {
                documentsOpen = false
                backupPasswordForRestore = false
                backupPassword = ""
                backupToDrive = true
                backupPasswordDialog = true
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
                            data.reload()
                            liveBankConnections = emptyList()
                            bankInstitutions = emptyList()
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
                                store.migrateMatchedExpensePayments()
                            } }
                            password.fill('\u0000')
                            result.onSuccess {
                                data.reload()
                                toast = "Sicherung erfolgreich wiederhergestellt"
                            }.onFailure { toast = it.message ?: "Sicherung konnte nicht wiederhergestellt werden." }
                        }
                    } else {
                        backupPasswordDialog = false
                        (if (backupToDrive) driveBackupExportLauncher else backupExportLauncher).launch("KontoKlar-Sicherung-${LocalDate.now()}.kkbackup")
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
                            toast = "Auszahlung von ${formatEuro(amountCents)} am ${formatDate(date.toString())} erfasst"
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
private fun Header(title: String, profile: BusinessProfile, onOpenProfile: () -> Unit) {
    val displayName = profile.contactName.ifBlank { profile.businessName }.ifBlank { "KontoKlar" }
    Row(Modifier.fillMaxWidth().background(Canvas).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(displayName, color = Muted, fontSize = 12.sp, maxLines = 1)
            Text(title, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.size(48.dp).clip(CircleShape).background(Mint).clickable(onClickLabel = "Unternehmensprofil öffnen", onClick = onOpenProfile), contentAlignment = Alignment.Center) {
            Text(displayName.first().uppercase(), color = Forest, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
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
        containerColor = Paper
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
    if (releaseHistoryOpen || licensesOpen) {
        val close = { releaseHistoryOpen = false; licensesOpen = false }
        BackHandler(onBack = close)
        if (licensesOpen) LicenseScreen(onClose = close) else ReleaseHistoryScreen(onClose = close)
        return
    }
    LazyColumn(contentPadding = PaddingValues(18.dp, 14.dp, 18.dp, 90.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(18.dp)) { Column(Modifier.fillMaxWidth().padding(18.dp)) { Text(profile.businessName.ifBlank { profile.contactName }.ifBlank { "Unternehmensprofil" }, fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp); Text(listOf(profile.activity, profile.legalForm, profile.street, listOf(profile.postalCode, profile.city).filter(String::isNotBlank).joinToString(" ")).filter(String::isNotBlank).joinToString(" · ").ifBlank { if (profile.businessName.isBlank() && profile.contactName.isBlank()) "Noch nicht eingerichtet · Daten bleiben lokal" else "Lokale Unternehmensdaten" }, color = Muted, fontSize = 13.sp) } } }
        item { AppUpdateCard() }
        items(links) { (label, icon, action) -> Row(Modifier.fillMaxWidth().background(Paper, RoundedCornerShape(14.dp)).clickable { when (action) { "RELEASE_HISTORY" -> releaseHistoryOpen = true; "LICENSES" -> licensesOpen = true; else -> onAction(action) } }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = Forest); Spacer(Modifier.width(14.dp)); Text(label, color = Ink, modifier = Modifier.weight(1f)); Icon(Icons.Default.ChevronRight, null, tint = Muted) } }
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
    Column(Modifier.fillMaxSize().background(Canvas).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.History, null, tint = Forest)
            Spacer(Modifier.width(10.dp))
            Text("Versionshinweise", color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Schließen", color = Forest) }
        }
        Text("Alle öffentlichen GitHub-Releases für KontoKlar werden hier lokal aus dem öffentlichen API geladen.", color = Muted, fontSize = 12.sp)
        when {
            loading -> Text("Lade Versionsverlauf …", color = Muted, fontSize = 12.sp)
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            entries.isEmpty() -> Text("Bisher sind keine Releases verfügbar.", color = Muted, fontSize = 12.sp)
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(entries, key = { it.version + it.publishedAt }) { entry ->
                    Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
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
                            if (entry.publishedAt.isNotBlank()) Text(formatDate(entry.publishedAt.take(10)), color = Muted, fontSize = 12.sp)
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
    Column(Modifier.fillMaxSize().background(Canvas).padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Description, null, tint = Forest)
            Spacer(Modifier.width(10.dp))
            Text(labelTitle, color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(actionClose, color = Forest) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("KontoKlar", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                        Text("Copyright 2026 KontoKlar", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Jetpack Compose · AndroidX · Material 3", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("PDFBox-Android (com.tom-roush)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("Apache License 2.0", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("ML Kit Text Recognition (Google)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("ML Kit Terms of Service", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("kXML 2 (org.kxml2)", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("MIT License / Public Domain", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(16.dp)) {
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Text("Eine Wiederherstellung ersetzt den aktuellen lokalen Datenbestand erst nach deiner Bestätigung.", color = Muted, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(actionClose, color = Forest) } },
        containerColor = Paper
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
    Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = RoundedCornerShape(18.dp)) {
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
                    if (latest.notes.isNotBlank()) Text(latest.notes, color = Muted, fontSize = 12.sp, maxLines = 5)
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
                            if (downloading) CircularProgressIndicator(Modifier.size(18.dp), color = OnForest, strokeWidth = 2.dp)
                            Text(when {
                                downloading -> "APK wird geprüft …"
                                installerOpened -> "Im Android-Installer geöffnet"
                                else -> "Update installieren"
                            })
                        }
                        if (downloading) Text("APK wird geladen und auf Echtheit geprüft …", color = Muted, fontSize = 12.sp)
                        if (installerOpened) Text("Bestätige die Installation im Android-Systemdialog.", color = Forest, fontSize = 12.sp)
                        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                            Text("Für die Installation musst du KontoKlar einmalig in den Android-Einstellungen als Installationsquelle erlauben.", color = Muted, fontSize = 12.sp)
                        }
                    }
                }
            }
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            Text("Downloads kommen signiert aus den öffentlichen GitHub-Releases. Android zeigt vor dem Installieren seine Systembestätigung.", color = Muted, fontSize = 12.sp)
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
            containerColor = Paper
        )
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(invoice.customer, color = Ink, fontWeight = FontWeight.SemiBold)
                invoiceLines(invoice).forEachIndexed { index, line -> Text("${index + 1}. ${line.description} · ${formatEuro(line.amountCents)}", color = Muted) }
                Text("Betrag: ${formatEuro(invoice.amountCents)}", color = Ink)
                if (invoice.status != "Entwurf") Text("Erhalten: ${formatEuro((invoice.amountCents - invoiceOutstandingCents(invoice)).coerceAtLeast(0))} · Restbetrag: ${formatEuro(invoiceOutstandingCents(invoice))}", color = Ink, fontWeight = FontWeight.Medium)
                if (invoice.status != "Entwurf") {
                    val loggedPaymentCents = payments.sumOf(InvoicePayment::amountCents)
                    Text("Zahlungseingänge", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    payments.sortedBy(InvoicePayment::date).forEach { payment ->
                        Text("${formatDate(payment.date)} · ${formatEuro(payment.amountCents)} · ${if (payment.source == "Kontoauszug") "Kontoauszug" else "manuell erfasst"}", color = Muted, fontSize = 12.sp)
                    }
                    val legacyPaidCents = (invoice.paidCents - loggedPaymentCents).coerceAtLeast(0L)
                    if (legacyPaidCents > 0L) Text("Altbestand: ${formatEuro(legacyPaidCents)} bereits als bezahlt gespeichert, aber ohne historisches Zahlungsdatum.", color = Muted, fontSize = 12.sp)
                    else if (payments.isEmpty()) Text("Noch keine Zahlungseingänge erfasst.", color = Muted, fontSize = 12.sp)
                }
                invoice.vatRatePercent?.let { rate ->
                    val amounts = invoiceTaxBreakdown(invoice, rate)
                    Text("USt.-Satz bei Erstellung: $rate % · Netto ${formatEuro(amounts.netCents)} · USt. ${formatEuro(amounts.vatCents)}", color = Muted, fontSize = 12.sp)
                } ?: Text("Kein Steuersatz-Snapshot (Altbestand)", color = Muted, fontSize = 12.sp)
                Text("Datum: ${formatDate(invoice.date)} · fällig: ${formatDate(invoice.dueDate)}", color = Muted, fontSize = 12.sp)
                Text("Status: ${invoice.status}", color = Forest, fontWeight = FontWeight.SemiBold)
                if (invoice.status == "Entwurf") {
                    Button(onClick = { onStatusChange("Versendet") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) { Text("Als versendet markieren") }
                    Text("Nach der Fälligkeit kann KontoKlar einmalig eine lokale Zahlungserinnerung anzeigen. Android-Mitteilungen müssen dafür erlaubt sein.", color = Muted, fontSize = 12.sp)
                    OutlinedButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Edit, null); Spacer(Modifier.width(8.dp)); Text("Entwurf bearbeiten")
                    }
                } else if (invoice.status == "Versendet" || invoice.status == "Teilbezahlt") {
                    OutlinedTextField(
                        value = paymentAmount,
                        onValueChange = { paymentAmount = it; paymentError = null },
                        keyboardOptions = MoneyKeyboard,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Zahlungseingang (€)") },
                        supportingText = { Text("Offen: ${formatEuro(invoiceOutstandingCents(invoice))}") },
                        singleLine = true
                    )
                    paymentError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        val cents = parseEuroCents(paymentAmount)
                        if (cents == null || cents <= 0) paymentError = "Bitte einen gültigen positiven Betrag eingeben."
                        else onRegisterPayment(cents)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Zahlung erfassen", color = Forest) }
                    Button(onClick = { onStatusChange("Bezahlt") }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Forest)) { Text(if (invoice.status == "Teilbezahlt") "Restbetrag manuell als bezahlt markieren" else "Als bezahlt markieren") }
                }
                if (paymentReminderEligible(invoice)) {
                    OutlinedButton(onClick = onPaymentReminder, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Email, null); Spacer(Modifier.width(8.dp)); Text("Zahlungserinnerung per E-Mail vorbereiten")
                    }
                    Text("Öffnet eine bearbeitbare Nachricht in deiner E-Mail-App. KontoKlar versendet nichts automatisch.", color = Muted, fontSize = 12.sp)
                }
                HorizontalDivider()
                OutlinedButton(onClick = onSharePdf, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.PictureAsPdf, null); Spacer(Modifier.width(8.dp)); Text(if (invoice.status == "Entwurf") "Entwurfs-PDF teilen" else "Finale Rechnung als PDF teilen")
                }
                Text(if (invoice.status == "Entwurf") "Das PDF wird ausdrücklich als unvollständiger Entwurf gekennzeichnet." else "Für versendete Rechnungen wird ein finaler PDF-Stand mit Rechnungsnummer und gespeicherten Steuerdaten erzeugt.", color = Muted, fontSize = 12.sp)
                val xmlErrors = XRechnung.validationErrors(invoice, profile)
                OutlinedButton(onClick = onExportXml, enabled = xmlErrors.isEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Code, null); Spacer(Modifier.width(8.dp)); Text("XRechnung-XML speichern")
                }
                Text(if (xmlErrors.isEmpty()) "${invoiceLines(invoice).size} Position(en) · deutsches Inland · Regelsteuersatz" else "Noch offen für die XRechnung:\n${xmlErrors.joinToString("\n") { "• $it" }}", color = Muted, fontSize = 12.sp)
                OutlinedButton(onClick = onDuplicate, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("Als neuen Entwurf duplizieren")
                }
                if (invoice.status == "Entwurf") TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Text("Entwurf löschen", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen", color = Forest) } },
        containerColor = Paper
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
            text = { Text("${formatEuro(payment.amountCents)} vom ${formatDate(payment.date)} wird aus dem Zahlungsnachweis gelöscht. Eine zugeordnete Bankbuchung bleibt erhalten und wird wieder freigegeben.") },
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("${expense.category} · ${formatDate(expense.date)}", color = Muted, fontSize = 12.sp)
                Text(formatEuro(expense.amountCents), color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("Erfasste Auszahlungen: ${formatEuro(paidCents)} · Restbetrag: ${formatEuro(outstandingCents)}", color = Forest, fontSize = 12.sp)
                payments.sortedBy(ExpensePayment::date).forEach { payment ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${formatDate(payment.date)} · ${formatEuro(payment.amountCents)} · ${if (payment.source == "Kontoauszug") "Kontoauszug" else "manuell"}", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { paymentToDelete = payment }) { Text("Storno", color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    }
                }
                if (outstandingCents > 0) {
                    OutlinedTextField(
                        value = paymentAmount,
                        onValueChange = { paymentAmount = it; paymentError = null },
                        keyboardOptions = MoneyKeyboard,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Auszahlung (€)") },
                        supportingText = { Text("Noch offen: ${formatEuro(outstandingCents)}") },
                        singleLine = true
                    )
                    DateField(paymentDate, { paymentDate = it; paymentError = null }, "Zahlungsdatum", Modifier.fillMaxWidth())
                    paymentError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        val cents = parseEuroCents(paymentAmount)
                        val date = runCatching { LocalDate.parse(paymentDate) }.getOrNull()
                        when {
                            cents == null || cents <= 0 -> paymentError = "Bitte einen gültigen positiven Betrag eingeben."
                            cents > outstandingCents -> paymentError = "Der Betrag ist höher als der offene Ausgabenbetrag."
                            date == null -> paymentError = "Bitte gib ein gültiges Zahlungsdatum ein."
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
        containerColor = Paper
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
                    Text("Der USt.-Satz wird für den eingeschränkten XRechnung-Export verwendet. Steuerfreie Sonderfälle sind nicht unterstützt.", color = Muted, fontSize = 12.sp)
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
                                        text = { Column { Text(savedCustomer.name); Text(listOf(savedCustomer.email, savedCustomer.city).filter(String::isNotBlank).joinToString(" · "), color = Muted, fontSize = 12.sp) } },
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
                        if (saved.postalAddress.isNotBlank()) Text("Rechnungsanschrift:\n${saved.postalAddress}", color = Muted, fontSize = 12.sp)
                    }
                    if (products.isNotEmpty()) Box {
                        OutlinedButton(onClick = { productMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Inventory2, null); Spacer(Modifier.width(8.dp)); Text("Aus Produktkatalog übernehmen")
                        }
                        DropdownMenu(expanded = productMenuExpanded, onDismissRequest = { productMenuExpanded = false }) {
                            products.forEach { product ->
                                DropdownMenuItem(
                                    text = { Column { Text(product.name); Text(formatEuro(product.unitPriceCents), color = Muted, fontSize = 12.sp) } },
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
                                OutlinedTextField(line.amount, { value -> invoiceLineInputs[index] = line.copy(amount = value); error = null }, label = { Text("Betrag inkl. USt. (€)") }, singleLine = true, keyboardOptions = MoneyKeyboard, modifier = Modifier.fillMaxWidth())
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
                    DateField(invoiceDate, { invoiceDate = it; error = null }, "Rechnungsdatum", Modifier.fillMaxWidth())
                    DateField(invoiceDueDate, { invoiceDueDate = it; error = null }, "Fällig am", Modifier.fillMaxWidth())
                    DateField(serviceDate, { serviceDate = it; error = null }, "Leistungsdatum", Modifier.fillMaxWidth())
                    Text("Bitte das tatsächliche Leistungsdatum angeben. Die erzeugte XML-Rechnung muss vor Versand fachlich und mit einem Validator geprüft werden.", color = Muted, fontSize = 12.sp)
                    Text("Zahlungsziel: ${profile.paymentTermsDays} Tage · Nummernpräfix: ${profile.invoicePrefix}", color = Muted, fontSize = 12.sp)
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
                    OutlinedTextField(amount, { amount = it; error = null }, label = { Text("Betrag (€)") }, singleLine = true, keyboardOptions = MoneyKeyboard)
                    OutlinedTextField(inputVat, { inputVat = it; error = null }, label = { Text("Enthaltene Vorsteuer laut Beleg (€), optional") }, singleLine = true, keyboardOptions = MoneyKeyboard)
                    Text("Nur den auf dem Beleg ausgewiesenen Steuerbetrag eintragen. Leer lassen, wenn unbekannt.", color = Muted, fontSize = 12.sp)
                    DateField(expenseDate, { expenseDate = it; error = null }, "Datum", Modifier.fillMaxWidth())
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
                    scanStatus?.let { Text(it, color = if (it.startsWith("Texterkennung fehlgeschlagen")) MaterialTheme.colorScheme.error else Muted, fontSize = 12.sp) }
                    Text("Texterkennung läuft auf dem Gerät. Händler, Datum, Betrag und eine mögliche Kategorie sind unverbindliche, editierbare Vorschläge. Die Kategorie ist keine steuerliche Einstufung.", color = Muted, fontSize = 12.sp)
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
                    isInvoice && (runCatching { LocalDate.parse(invoiceDate) }.isFailure || runCatching { LocalDate.parse(serviceDate) }.isFailure || runCatching { LocalDate.parse(invoiceDueDate) }.isFailure) -> error = "Bitte gib Rechnungs-, Leistungs- und Fälligkeitsdatum an."
                    isExpense && merchant.isBlank() -> error = "Bitte gib einen Händler an."
                    isExpense && runCatching { LocalDate.parse(expenseDate) }.isFailure -> error = "Bitte gib ein Datum an."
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
        containerColor = Paper
    )
}

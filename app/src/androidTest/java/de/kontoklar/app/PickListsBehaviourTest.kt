package de.kontoklar.app

import android.Manifest
import android.app.UiAutomation
import android.content.res.Configuration
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlin.math.abs

private fun sampleCustomers(count: Int): List<Customer> = List(count) { i ->
    Customer(
        id = "c-${i + 1}",
        name = "Kunde ${i + 1} GmbH",
        email = "k${i + 1}@beispiel.test",
        street = "Beispielweg ${i + 1}",
        postalCode = "10115",
        city = "Berlin"
    )
}

private fun sampleProducts(count: Int): List<Product> = List(count) { i ->
    Product(
        id = "p-${i + 1}",
        name = "Leistung ${i + 1}",
        description = "Beschreibung Leistung ${i + 1}",
        unitPriceCents = 10_000L + i * 100L
    )
}

private fun sampleProjects(count: Int): List<Project> = List(count) { i ->
    Project(
        id = "pr-${i + 1}",
        name = "Projekt ${i + 1}",
        description = "Projektbeschreibung ${i + 1}",
        active = true
    )
}

private fun sampleInvoices(count: Int): List<Invoice> = List(count) { i ->
    Invoice(
        id = "inv-${i + 1}",
        number = "RE-%04d".format(i + 1),
        customer = "Auftraggeber ${i + 1} GmbH",
        description = "Beratung ${i + 1}",
        amountCents = 15_000L + i * 100L,
        vatRatePercent = 19
    )
}

private fun ComposeTestRule.scrollToEntry(entryMatcher: SemanticsMatcher, containerMatcher: SemanticsMatcher) {
    if (onAllNodes(hasScrollToNodeAction() and containerMatcher).fetchSemanticsNodes().isEmpty()) {
        onNode(entryMatcher and containerMatcher).performScrollTo()
        waitForIdle()
        return
    }
    // Jumps from entry to entry. After a scroll by distance, as in performScrollToNode, the list builds entries ahead on the
    // main thread, and the test library crashes when it lays out the same list on the test thread to look at it.
    val list = onAllNodes(hasScrollToNodeAction() and containerMatcher)[0]
    var index = 0
    while (true) {
        list.performSemanticsAction(SemanticsActions.ScrollToIndex) { it(index) }
        waitForIdle()
        val node = list.fetchSemanticsNode()
        val position = node.config[SemanticsProperties.VerticalScrollAxisRange]
        val atEnd = runOnUiThread { position.value() >= position.maxValue() }
        if (atEnd || onAllNodes(entryMatcher and containerMatcher).fetchSemanticsNodes().isNotEmpty()) return
        index += (node.children.size - 1).coerceAtLeast(1)
    }
}

private fun ComposeTestRule.scrollToAndClick(entryMatcher: SemanticsMatcher, containerMatcher: SemanticsMatcher) {
    scrollToEntry(entryMatcher, containerMatcher)
    onNode(entryMatcher and containerMatcher).performClick()
    waitForIdle()
}

@RunWith(AndroidJUnit4::class)
class PickListsBehaviourTest {
    @get:Rule val compose = createComposeRule()

    @Test fun offerMenusCoverZeroOneSevenAndFiveHundredEntries() {
        var customers by mutableStateOf<List<Customer>>(emptyList())
        var products by mutableStateOf<List<Product>>(emptyList())
        var offer by mutableStateOf(Offer(id = "off-0", customer = "", description = "", amountCents = 0))
        var savedOffer: Offer? = null

        compose.setContent {
            KontoKlarTheme {
                OfferEditorDialog(
                    offer = offer,
                    customers = customers,
                    products = products,
                    onDismiss = {},
                    onSave = { savedOffer = it }
                )
            }
        }

        // 0 entries: pickers stay hidden and manual input works.
        compose.onAllNodes(hasText("Aus Produktkatalog übernehmen")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        compose.onNode(hasText("Kunde") and hasSetTextAction()).performTextInput("Direktkunde")
        compose.onNode(hasText("Position 1 · Leistung") and hasSetTextAction()).performTextInput("Beratung")
        compose.onNode(hasText("Betrag (€)") and hasSetTextAction()).performTextInput("100")
        compose.onNodeWithText("Angebot speichern").performClick()
        assertEquals("Direktkunde", savedOffer?.customer)
        assertNull(savedOffer?.customerId)

        // 1, 7 and 500 entries: open and pick first, middle and last.
        for (count in listOf(1, 7, 500)) {
            savedOffer = null
            val currentCustomers = sampleCustomers(count)
            val currentProducts = sampleProducts(count)
            compose.runOnUiThread {
                customers = currentCustomers
                products = currentProducts
                offer = Offer(id = "off-$count", customer = "", description = "", amountCents = 0)
            }
            compose.waitForIdle()

            val picks = listOf(1, (count + 1) / 2, count).distinct()
            for (pick in picks) {
                compose.onNode(hasText("Kunde") and hasSetTextAction()).performScrollTo().performTextClearance()
                compose.onNodeWithContentDescription("Kunden auswählen").performClick()
                compose.waitForIdle()
                compose.scrollToAndClick(hasText("Kunde $pick GmbH") and hasClickAction(), hasAnyAncestor(isPopup()))
                compose.onNode(hasText("Kunde $pick GmbH") and hasSetTextAction()).assertExists()
            }

            for (pick in picks) {
                compose.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performScrollTo().performClick()
                compose.waitForIdle()
                compose.scrollToAndClick(hasText("Leistung $pick") and hasClickAction(), hasAnyAncestor(isPopup()))
            }

            compose.onNodeWithText("Angebot speichern").performClick()
            assertNotNull("Offer with $count entries should save", savedOffer)
            assertEquals("c-$count", savedOffer?.customerId)
            assertEquals("Kunde $count GmbH", savedOffer?.customer)
            assertEquals(picks.size, savedOffer?.lines?.size)
            assertEquals("Beschreibung Leistung $count", savedOffer?.lines?.last()?.description)
        }
    }

    @Test fun offerCustomerFilterPreservesOrderUnmatchedTextAndDuplicates() {
        val customers = listOf(
            Customer(id = "dup", name = "Nordlicht Eins GmbH"),
            Customer(id = "mid", name = "Südwind GmbH"),
            Customer(id = "dup", name = "Nordlicht Zwei GmbH")
        )
        val products = listOf(
            Product(id = "dup-p", name = "Paket Eins", unitPriceCents = 10_000),
            Product(id = "dup-p", name = "Paket Zwei", unitPriceCents = 20_000)
        )
        var savedOffer: Offer? = null
        compose.setContent {
            KontoKlarTheme {
                OfferEditorDialog(
                    offer = Offer(id = "off-filter", customer = "", description = "", amountCents = 0),
                    customers = customers,
                    products = products,
                    onDismiss = {},
                    onSave = { savedOffer = it }
                )
            }
        }

        // Filter keeps order and excludes non-matching rows.
        compose.onNode(hasText("Kunde") and hasSetTextAction()).performTextInput("Nord")
        compose.onNodeWithContentDescription("Kunden auswählen").performClick()
        compose.waitForIdle()
        val firstBounds = compose.onNode(hasText("Nordlicht Eins GmbH") and hasAnyAncestor(isPopup())).fetchSemanticsNode().boundsInRoot
        val secondBounds = compose.onNode(hasText("Nordlicht Zwei GmbH") and hasAnyAncestor(isPopup())).fetchSemanticsNode().boundsInRoot
        assertTrue(firstBounds.top < secondBounds.top)
        assertTrue(compose.onAllNodes(hasText("Südwind GmbH") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
        compose.onNode(hasText("Nordlicht Zwei GmbH") and hasAnyAncestor(isPopup())).performClick()

        // Duplicate product IDs do not crash and select cleanly.
        compose.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Paket Zwei") and hasAnyAncestor(isPopup())).performClick()

        // Unmatched text keeps the field value and opening a 0-match menu does not crash.
        compose.onNode(hasText("Kunde") and hasSetTextAction()).performTextClearance()
        compose.onNode(hasText("Kunde") and hasSetTextAction()).performTextInput("Unbekannt KG")
        compose.onNodeWithContentDescription("Kunden auswählen").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Nordlicht Eins GmbH") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isEmpty())
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()

        compose.onNodeWithText("Angebot speichern").performClick()
        assertEquals("Unbekannt KG", savedOffer?.customer)
        assertNull(savedOffer?.customerId)
    }

    @Test fun projectEditorCoversZeroOneSevenFiveHundredNoneAndMissingCustomer() {
        var customers by mutableStateOf<List<Customer>>(emptyList())
        var projects by mutableStateOf<List<Project>>(emptyList())
        var savedProject: Project? = null

        compose.setContent {
            KontoKlarTheme {
                ProjectManagerDialog(
                    projects = projects,
                    customers = customers,
                    invoices = emptyList(),
                    expenses = emptyList(),
                    timeEntries = emptyList(),
                    onSaveTimeEntry = {},
                    onDeleteTimeEntry = {},
                    onDismiss = {},
                    onSave = { savedProject = it },
                    onDelete = {}
                )
            }
        }

        val editorDialog = isDialog() and hasAnyDescendant(hasText("Speichern"))

        // 0 customers: no customer section.
        compose.onNodeWithText("Projekt anlegen").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("Kunde (optional)")).fetchSemanticsNodes().isEmpty())
        compose.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Ohne Kunden")
        compose.onNodeWithText("Speichern").performClick()
        assertEquals("Ohne Kunden", savedProject?.name)
        assertNull(savedProject?.customerId)

        // 1 customer: select then deselect ("no customer").
        compose.runOnUiThread { customers = sampleCustomers(1) }
        compose.waitForIdle()
        compose.onNodeWithText("Projekt anlegen").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Toggle Kunde")
        compose.scrollToAndClick(hasText("Kunde 1 GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
        assertEquals(1, compose.onAllNodes(isSelected() and hasAnyAncestor(editorDialog)).fetchSemanticsNodes().size)
        compose.scrollToAndClick(hasText("Kunde 1 GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
        assertEquals(0, compose.onAllNodes(isSelected() and hasAnyAncestor(editorDialog)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Speichern").performClick()
        assertNull(savedProject?.customerId)

        // 7 and 500 customers: pick first, middle and last; typed name stays intact after scrolling.
        for (count in listOf(7, 500)) {
            savedProject = null
            compose.runOnUiThread { customers = sampleCustomers(count) }
            compose.waitForIdle()
            compose.onNodeWithText("Projekt anlegen").performClick()
            compose.waitForIdle()
            compose.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Projekt $count")
            for (pick in listOf(1, (count + 1) / 2, count)) {
                compose.scrollToAndClick(hasText("Kunde $pick GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
            }
            compose.onNodeWithText("Speichern").performClick()
            assertEquals("Projekt $count", savedProject?.name)
            assertEquals("c-$count", savedProject?.customerId)
        }

        // Selected customer that no longer exists stays preserved on save if untouched.
        savedProject = null
        compose.runOnUiThread {
            customers = listOf(Customer(id = "dup-id", name = "Erster"), Customer(id = "dup-id", name = "Zweiter"))
            projects = listOf(Project(id = "p-missing", name = "Altprojekt", customerId = "deleted-customer"))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Bearbeiten").performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(isSelected() and hasAnyAncestor(editorDialog)).fetchSemanticsNodes().size)
        compose.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput(" Neu")
        compose.onNodeWithText("Speichern").performClick()
        assertEquals("deleted-customer", savedProject?.customerId)
    }

    @Test fun recurringInvoicePickerCoversZeroOneSevenAndFiveHundredInvoices() {
        var invoices by mutableStateOf<List<Invoice>>(emptyList())
        var savedPlan: RecurringInvoicePlan? = null

        compose.setContent {
            KontoKlarTheme {
                RecurringInvoiceManagerDialog(
                    plans = emptyList(),
                    invoices = invoices,
                    paymentTermsDays = 14,
                    onDismiss = {},
                    onAdd = { savedPlan = it },
                    onGenerate = {},
                    onToggle = {},
                    onDelete = {}
                )
            }
        }

        // 0 invoices: hint shown and no crash.
        compose.onNodeWithText("Vorlage aus Rechnung erstellen").performClick()
        compose.onNodeWithText("Lege zuerst einen Rechnungsentwurf an.").assertIsDisplayed()
        compose.onNodeWithText("Abbrechen").performClick()

        for (count in listOf(1, 7, 500)) {
            savedPlan = null
            val currentInvoices = sampleInvoices(count)
            compose.runOnUiThread { invoices = currentInvoices }
            compose.waitForIdle()
            compose.onNodeWithText("Vorlage aus Rechnung erstellen").performClick()
            compose.waitForIdle()

            val picks = listOf(1, (count + 1) / 2, count).distinct()
            for (pick in picks) {
                compose.onNode(hasText("RE-", substring = true) and hasClickAction()).performClick()
                compose.waitForIdle()
                val label = "Auftraggeber $pick GmbH · ${formatEuro(currentInvoices[pick - 1].amountCents)}"
                compose.scrollToAndClick(hasText(label) and hasClickAction(), hasAnyAncestor(isPopup()))
            }

            compose.onNodeWithText("Vorlage speichern").performClick()
            assertEquals("inv-$count", savedPlan?.templateInvoiceId)
            assertEquals("Auftraggeber $count GmbH", savedPlan?.customer)
        }
    }

    @Test fun longNamesOpenAndSelectInMenusAndProjectEditor() {
        val longCustomer = "Sehr langer Beispielname für eine Beratungsgesellschaft mit vielen Wörtern und Bindestrichen Nord-West GmbH & Co. KG"
        val longProduct = "Umfangreiche Konzeption, Umsetzung, Dokumentation und langfristige Begleitung eines Softwareprojekts Paket A"
        var savedOffer: Offer? = null
        var savedProject: Project? = null
        var showProject by mutableStateOf(false)

        compose.setContent {
            KontoKlarTheme {
                if (!showProject) {
                    OfferEditorDialog(
                        offer = Offer(id = "off-long", customer = "", description = "", amountCents = 0),
                        customers = listOf(Customer(id = "c-long", name = longCustomer)),
                        products = listOf(Product(id = "p-long", name = longProduct, unitPriceCents = 99_900)),
                        onDismiss = {},
                        onSave = { savedOffer = it }
                    )
                } else {
                    ProjectManagerDialog(
                        projects = emptyList(),
                        customers = listOf(Customer(id = "c-long", name = longCustomer)),
                        invoices = emptyList(),
                        expenses = emptyList(),
                        timeEntries = emptyList(),
                        onSaveTimeEntry = {},
                        onDeleteTimeEntry = {},
                        onDismiss = {},
                        onSave = { savedProject = it },
                        onDelete = {}
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("Kunden auswählen").performClick()
        compose.waitForIdle()
        compose.onNode(hasText(longCustomer) and hasAnyAncestor(isPopup())).performClick()
        compose.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(longProduct) and hasAnyAncestor(isPopup())).performClick()
        compose.onNodeWithText("Angebot speichern").performClick()
        assertEquals(longCustomer, savedOffer?.customer)
        assertEquals(longProduct, savedOffer?.lines?.single()?.description)

        compose.runOnUiThread { showProject = true }
        compose.waitForIdle()
        compose.onNodeWithText("Projekt anlegen").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Langes Projekt")
        compose.onNode(hasText(longCustomer) and hasClickAction()).performClick()
        compose.onNodeWithText("Speichern").performClick()
        assertEquals("c-long", savedProject?.customerId)
    }
}

@RunWith(AndroidJUnit4::class)
class PickListsEnvironmentTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule(order = 0) val seed = object : ExternalResource() {
        override fun before() {
            shell("settings put global hide_error_dialogs 1")
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
            }
            val store = LocalData(instrumentation.targetContext)
            store.clearAllLocalData()
            store.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
            store.saveCustomers(sampleCustomers(500))
            store.saveProducts(sampleProducts(500))
            store.saveProjects(sampleProjects(500))
            store.saveInvoices(listOf(
                Invoice(
                    id = "inv-missing-refs",
                    number = "RE-0001",
                    customer = "Ehemalige AG",
                    customerId = "deleted-customer",
                    customerAddress = "Alte Str. 1\n10115 Berlin",
                    customerEmail = "alt@beispiel.test",
                    description = "Altbestand",
                    amountCents = 50_000,
                    status = "Entwurf",
                    vatRatePercent = 19,
                    projectId = "deleted-project",
                    date = LocalDate.now().toString()
                )
            ))
        }

        override fun after() {
            resetDeviceDisplay()
            LocalData(instrumentation.targetContext).clearAllLocalData()
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun invoiceAndExpensePickListsSelectEntriesNoneAndPreserveDeletedRefs() {
        val store = LocalData(instrumentation.targetContext)

        // New invoice: project (first, middle, last, none), customer (first, middle, last), product (first, middle, last).
        app.onNodeWithContentDescription("Neue Rechnung").performClick()
        app.waitForIdle()
        var projectButton = "Kein Projekt"
        for (pick in listOf(1, 250, 500)) {
            app.onNode(hasText(projectButton) and hasClickAction()).performScrollTo().performClick()
            app.waitForIdle()
            app.scrollToAndClick(hasText("Projekt $pick") and hasClickAction(), hasAnyAncestor(isPopup()))
            projectButton = "Projekt $pick"
            app.onNode(hasText(projectButton) and hasClickAction()).assertExists()
        }
        // Reset project back to "Kein Projekt".
        app.onNode(hasText(projectButton) and hasClickAction()).performScrollTo().performClick()
        app.waitForIdle()
        app.scrollToAndClick(hasText("Kein Projekt") and hasClickAction(), hasAnyAncestor(isPopup()))
        app.onNode(hasText("Kein Projekt") and hasClickAction()).assertExists()

        // Customer first, middle, last.
        for (pick in listOf(1, 250, 500)) {
            app.onNode(hasText("Kunde / Rechnungsempfänger") and hasSetTextAction()).performScrollTo().performTextClearance()
            app.onNodeWithContentDescription("Kunden auswählen").performClick()
            app.waitForIdle()
            app.scrollToAndClick(hasText("Kunde $pick GmbH") and hasClickAction(), hasAnyAncestor(isPopup()))
            app.onNode(hasText("Kunde $pick GmbH") and hasSetTextAction()).assertExists()
        }

        // Product first, middle, last.
        for (pick in listOf(1, 250, 500)) {
            app.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performScrollTo().performClick()
            app.waitForIdle()
            app.scrollToAndClick(hasText("Leistung $pick") and hasClickAction(), hasAnyAncestor(isPopup()))
        }
        app.onNodeWithText("Entwurf speichern").performClick()
        app.waitForIdle()

        val createdInvoice = store.invoices().first { it.customer == "Kunde 500 GmbH" }
        assertEquals("c-500", createdInvoice.customerId)
        assertNull(createdInvoice.projectId)
        assertEquals(3, createdInvoice.lines.size)
        assertEquals("Beschreibung Leistung 500", createdInvoice.lines.last().description)

        // Existing draft invoice with deleted customer and deleted project keeps both IDs if untouched.
        openTab(R.string.nav_invoices)
        app.onNodeWithText("Ehemalige AG").performClick()
        app.onNodeWithText("Entwurf bearbeiten").performScrollTo().performClick()
        app.waitForIdle()
        app.onNode(hasText("Ehemalige AG") and hasSetTextAction()).assertExists()
        app.onNode(hasText("Kein Projekt") and hasClickAction()).assertExists()
        app.onNodeWithText("Änderungen speichern").performClick()
        app.waitForIdle()
        val updatedDraft = store.invoices().first { it.id == "inv-missing-refs" }
        assertEquals("deleted-customer", updatedDraft.customerId)
        assertEquals("deleted-project", updatedDraft.projectId)
        assertEquals("Ehemalige AG", updatedDraft.customer)

        // Expense dialog project menu: pick last, then middle, save and verify.
        openTab(R.string.nav_expenses)
        app.onNodeWithContentDescription("Beleg erfassen").performClick()
        app.waitForIdle()
        app.onNode(hasText("Kein Projekt") and hasClickAction()).performScrollTo().performClick()
        app.waitForIdle()
        app.scrollToAndClick(hasText("Projekt 500") and hasClickAction(), hasAnyAncestor(isPopup()))
        app.onNode(hasText("Projekt 500") and hasClickAction()).performScrollTo().performClick()
        app.waitForIdle()
        app.scrollToAndClick(hasText("Projekt 250") and hasClickAction(), hasAnyAncestor(isPopup()))
        app.onNode(hasText("Händler / Lieferant") and hasSetTextAction()).performScrollTo().performTextInput("Papierladen")
        app.onNode(hasText("Betrag (€)") and hasSetTextAction()).performScrollTo().performTextInput("42,50")
        app.onNodeWithText("Ausgabe speichern").performClick()
        app.waitForIdle()
        assertEquals("pr-250", store.expenses().first { it.merchant == "Papierladen" }.projectId)
    }

    @Test fun smallScreenWithOpenKeyboardAllowsPickingLastEntry() {
        try {
            shell("wm size 720x1280")
            shell("wm density 320")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            app.waitUntil(10_000) { app.activity.resources.configuration.screenWidthDp <= 365 }
            app.waitForIdle()

            // Invoice customer dropdown on small screen with IME open.
            app.onNodeWithContentDescription("Neue Rechnung").performClick()
            app.waitForIdle()
            app.onNode(hasText("Kunde / Rechnungsempfänger") and hasSetTextAction()).performScrollTo().performClick()
            app.waitForIdle()
            app.onNodeWithContentDescription("Kunden auswählen").performClick()
            app.waitForIdle()
            app.scrollToAndClick(hasText("Kunde 500 GmbH") and hasClickAction(), hasAnyAncestor(isPopup()))
            app.onNode(hasText("Kunde 500 GmbH") and hasSetTextAction()).assertExists()
            app.onNodeWithText("Abbrechen").performClick()
            app.waitForIdle()

            // ProjectEditorDialog on small screen with IME open.
            openTab(R.string.nav_more)
            app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Projekte"))
            app.onNodeWithText("Projekte").performClick()
            app.waitForIdle()
            app.onNodeWithText("Projekt anlegen").performClick()
            app.waitForIdle()
            val editorDialog = isDialog() and hasAnyDescendant(hasText("Speichern"))
            app.onNode(hasText("Projektname") and hasSetTextAction()).performClick()
            app.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Kleinbild")
            app.scrollToAndClick(hasText("Kunde 500 GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
            app.onNodeWithText("Speichern").performClick()
            app.waitForIdle()
            val saved = LocalData(instrumentation.targetContext).projects().first { it.name == "Kleinbild" }
            assertEquals("c-500", saved.customerId)
        } finally {
            resetDeviceDisplay()
        }
    }

    @Test fun fontScales15And20AllowPickingLastEntry() {
        try {
            for (scale in listOf(1.5f, 2.0f)) {
                shell("settings put system font_scale $scale")
                app.waitUntil(10_000) { abs(app.activity.resources.configuration.fontScale - scale) < 0.05f }
                app.waitForIdle()

                openTab(R.string.nav_overview)
                app.onNodeWithContentDescription("Neue Rechnung").performClick()
                app.waitForIdle()
                app.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performScrollTo().performClick()
                app.waitForIdle()
                app.scrollToAndClick(hasText("Leistung 500") and hasClickAction(), hasAnyAncestor(isPopup()))
                app.onNodeWithText("Abbrechen").performClick()
                app.waitForIdle()

                openTab(R.string.nav_more)
                app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Projekte"))
                app.onNodeWithText("Projekte").performClick()
                app.waitForIdle()
                app.onNodeWithText("Projekt anlegen").performClick()
                app.waitForIdle()
                val editorDialog = isDialog() and hasAnyDescendant(hasText("Speichern"))
                app.scrollToAndClick(hasText("Kunde 500 GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
                app.onNodeWithText("Abbrechen").performClick()
                app.waitForIdle()
                app.onNodeWithText("Schließen").performClick()
                app.waitForIdle()
            }
        } finally {
            resetDeviceDisplay()
        }
    }

    @Test fun landscapeAndRotationWhileOpenKeepPickListsUsable() {
        try {
            // Landscape: pick last product from 500-item menu.
            rotate(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE)
            app.onNodeWithContentDescription("Neue Rechnung").performClick()
            app.waitForIdle()
            app.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performScrollTo().performClick()
            app.waitForIdle()
            app.scrollToAndClick(hasText("Leistung 500") and hasClickAction(), hasAnyAncestor(isPopup()))
            app.onNodeWithText("Abbrechen").performClick()
            app.waitForIdle()

            // Rotation while dropdown menu is open.
            rotate(UiAutomation.ROTATION_FREEZE_0, Configuration.ORIENTATION_PORTRAIT)
            app.onNodeWithContentDescription("Neue Rechnung").performClick()
            app.waitForIdle()
            app.onNode(hasText("Aus Produktkatalog übernehmen") and hasClickAction()).performScrollTo().performClick()
            app.waitForIdle()
            assertTrue(app.onAllNodes(hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty())
            rotate(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE)
            assertTrue("Popup should stay open after rotation", app.onAllNodes(hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty())
            app.scrollToAndClick(hasText("Leistung 250") and hasClickAction(), hasAnyAncestor(isPopup()))
            app.onNodeWithText("Abbrechen").performClick()
            app.waitForIdle()

            // Rotation while ProjectEditorDialog is open.
            rotate(UiAutomation.ROTATION_FREEZE_0, Configuration.ORIENTATION_PORTRAIT)
            openTab(R.string.nav_more)
            app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Projekte"))
            app.onNodeWithText("Projekte").performClick()
            app.waitForIdle()
            app.onNodeWithText("Projekt anlegen").performClick()
            app.waitForIdle()
            app.onNode(hasText("Projektname") and hasSetTextAction()).performTextInput("Gedreht")
            rotate(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE)
            val editorDialog = isDialog() and hasAnyDescendant(hasText("Speichern"))
            app.scrollToAndClick(hasText("Kunde 250 GmbH") and hasClickAction(), hasAnyAncestor(editorDialog))
            app.onNodeWithText("Speichern").performClick()
            app.waitForIdle()
            val saved = LocalData(instrumentation.targetContext).projects().first { it.name == "Gedreht" }
            assertEquals("c-250", saved.customerId)
        } finally {
            resetDeviceDisplay()
        }
    }

    private fun openTab(label: Int) {
        val title = app.activity.getString(label)
        app.onNode(hasText(title) and hasClickAction() and isSelectable()).performClick()
        app.waitForIdle()
    }

    private fun rotate(rotation: Int, orientation: Int) {
        instrumentation.uiAutomation.setRotation(rotation)
        app.waitUntil(10_000) { app.activity.resources.configuration.orientation == orientation }
        app.waitForIdle()
    }

    private fun resetDeviceDisplay() {
        runCatching { shell("settings put system font_scale 1.0") }
        runCatching { shell("settings put secure show_ime_with_hard_keyboard 0") }
        runCatching { shell("wm size reset") }
        runCatching { shell("wm density reset") }
        runCatching {
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
}

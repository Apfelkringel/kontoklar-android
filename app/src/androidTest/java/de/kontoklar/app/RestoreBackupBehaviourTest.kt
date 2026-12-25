package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.util.Random
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class RestoreBackupBehaviourTest {
    private val preferencesName = "kontoklar_restore_behaviour_test"
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var context: Context
    private lateinit var store: LocalData

    private val sentinelInvoice = Invoice(
        id = "sentinel-inv-1", number = "RE-2026-9999", customer = "Bestandsfirma GmbH",
        description = "Bestandsleistung", amountCents = 42_000, date = "2026-06-01",
        serviceDate = "2026-06-01", dueDate = "2026-06-15", status = "Teilbezahlt", paidCents = 12_000
    )
    private val sentinelExpense = Expense(id = "sentinel-exp-1", merchant = "Bestandsladen", category = "Büro", amountCents = 7_500, date = "2026-06-02")
    private val sentinelTx = BankTransaction("sentinel-tx-1", "DE00000000000000000000", "2026-06-03", "Bestandsfirma GmbH", "Zahlung", 12_000, "REF", matchedInvoiceId = "sentinel-inv-1")
    private val sentinelInvoicePayment = InvoicePayment("sentinel-ip-1", "sentinel-inv-1", 12_000, "2026-06-03", "Kontoauszug", "sentinel-tx-1")
    private val sentinelExpensePayment = ExpensePayment("sentinel-ep-1", "sentinel-exp-1", 2_500, "2026-06-04", "Manuell", null)
    private val sentinelProfile = BusinessProfile(businessName = "Bestandsatelier", contactName = "Max Bestand")

    @Before fun setUp() {
        targetContext.deleteSharedPreferences(preferencesName)
        context = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = targetContext.getSharedPreferences(preferencesName, mode)
            override fun getDatabasePath(name: String) = targetContext.getDatabasePath("$preferencesName.db")
        }
        store = LocalData(context)
        seedSentinelState()
    }

    @After fun tearDown() {
        targetContext.deleteSharedPreferences(preferencesName)
    }

    @Test fun duplicateIdsAndPaymentRulesFailInExactOrderWithoutTouchingStoredData() {
        val inv1 = invoiceJson("dup-inv", 10_000, 100)
        val inv2 = invoiceJson("dup-inv", 10_000, 9_000)
        val exp1 = expenseJson("dup-exp", 100)
        val exp2 = expenseJson("dup-exp", 9_000)
        val tx1 = bankTxJson("dup-tx", 500, matchedInvoiceId = "dup-inv", date = "2026-05-01")
        val tx2 = bankTxJson("dup-tx", 999, matchedInvoiceId = "other", date = "2026-05-02")
        val brokenInv = invoicePaymentJson("ip-1", "missing-inv", 500, "2026-05-01", "Kontoauszug", "dup-tx")
        val brokenExp = expensePaymentJson("ep-1", "missing-exp", 500, "2026-05-01", "Kontoauszug", "dup-tx")

        val inv = invoiceJson("inv-1", 10_000, 5_000)
        val exp = expenseJson("exp-1", 4_000)
        val txInv = bankTxJson("tx-inv", 5_000, matchedInvoiceId = "inv-1", date = "2026-04-01")
        val txExp = bankTxJson("tx-exp", -4_000, matchedExpenseId = "exp-1", date = "2026-04-02")
        val txPos = bankTxJson("tx-pos", 4_000, matchedExpenseId = "exp-1", date = "2026-04-02")

        val cases = listOf(
            baseSnapshot(listOf(inv1, inv2), listOf(brokenInv), listOf(exp1, exp2), listOf(brokenExp), listOf(tx1, tx2)) to
                "Die Sicherung enthält doppelte Rechnungen oder ungültige Rechnungsdaten.",
            baseSnapshot(listOf(inv1), listOf(brokenInv), listOf(exp1, exp2), listOf(brokenExp), listOf(tx1, tx2)) to
                "Die Sicherung enthält doppelte Ausgaben oder ungültige Ausgabedaten.",
            baseSnapshot(listOf(inv1), listOf(brokenInv), listOf(exp1), listOf(brokenExp), listOf(tx1, tx2)) to
                "Die Sicherung enthält doppelte Bankumsätze.",
            baseSnapshot(listOf(inv), listOf(invoicePaymentJson("ip-1", "unknown", 6_000, "2026-04-01", "Kontoauszug", "tx-x"), invoicePaymentJson("ip-1", "unknown", 6_000, "2026-04-01", "Kontoauszug", "tx-x")), listOf(exp), listOf(expensePaymentJson("ep-1", "unknown", 9_000, "2026-04-02", "Manuell", "tx-exp")), listOf(txInv, txExp)) to
                "Die Sicherung enthält ungültige Zahlungseingänge.",
            baseSnapshot(listOf(inv), listOf(invoicePaymentJson("ip-1", "inv-1", 4_000, "2026-04-01", "Kontoauszug", "tx-inv"), invoicePaymentJson("ip-2", "inv-1", 4_000, "2026-04-01", "Kontoauszug", "tx-inv")), listOf(exp), emptyList(), listOf(txInv)) to
                "Die Sicherung enthält doppelte Zahlungseingänge oder Kontoauszugszuordnungen.",
            baseSnapshot(listOf(inv), listOf(invoicePaymentJson("ip-1", "inv-1", 5_001, "2026-04-01", "Kontoauszug", "tx-inv")), listOf(exp), emptyList(), listOf(txInv)) to
                "Die Zahlungseingänge der Sicherung überschreiten den gespeicherten Rechnungszahlungsstand.",
            baseSnapshot(listOf(invoiceJson("inv-max", Long.MAX_VALUE, Long.MAX_VALUE)), listOf(invoicePaymentJson("ip-1", "inv-max", Long.MAX_VALUE - 5L, "2026-04-01", "Manuell", null), invoicePaymentJson("ip-2", "inv-max", 10L, "2026-04-01", "Manuell", null))) to
                "Die Zahlungseingänge der Sicherung überschreiten den gespeicherten Rechnungszahlungsstand.",
            baseSnapshot(listOf(inv), listOf(invoicePaymentJson("ip-1", "inv-1", 4_000, "2026-04-01", "Kontoauszug", "tx-inv")), listOf(exp), listOf(expensePaymentJson("ep-1", "missing", 100, "2026-04-02", "Manuell", null)), listOf(txInv)) to
                "Eine Zahlungseingang-Zuordnung passt nicht zum importierten Kontoauszug.",
            baseSnapshot(listOf(inv), emptyList(), listOf(exp), listOf(expensePaymentJson("ep-1", "exp-1", 5_000, "2026-04-02", "Manuell", "tx-exp"), expensePaymentJson("ep-1", "exp-1", 5_000, "2026-04-02", "Manuell", "tx-exp")), listOf(txExp)) to
                "Die Sicherung enthält ungültige Auszahlungsdaten.",
            baseSnapshot(listOf(inv), emptyList(), listOf(exp), listOf(expensePaymentJson("ep-1", "exp-1", 3_000, "2026-04-02", "Kontoauszug", "tx-exp"), expensePaymentJson("ep-2", "exp-1", 3_000, "2026-04-02", "Kontoauszug", "tx-exp")), listOf(txExp)) to
                "Die Sicherung enthält doppelte Auszahlungen oder Kontoauszugszuordnungen.",
            baseSnapshot(listOf(inv), emptyList(), listOf(exp), listOf(expensePaymentJson("ep-1", "exp-1", 4_001, "2026-04-02", "Kontoauszug", "tx-exp")), listOf(txExp)) to
                "Die Auszahlungen der Sicherung überschreiten den gespeicherten Ausgabenbetrag.",
            baseSnapshot(expenses = listOf(expenseJson("exp-max", Long.MAX_VALUE)), expensePayments = listOf(expensePaymentJson("ep-1", "exp-max", Long.MAX_VALUE - 5L, "2026-04-02", "Manuell", null), expensePaymentJson("ep-2", "exp-max", 10L, "2026-04-02", "Manuell", null))) to
                "Die Auszahlungen der Sicherung überschreiten den gespeicherten Ausgabenbetrag.",
            baseSnapshot(listOf(inv), emptyList(), listOf(exp), listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-pos")), listOf(txPos)) to
                "Eine Auszahlung-Zuordnung passt nicht zum importierten Kontoauszug."
        )

        for ((snapshot, expectedMessage) in cases) {
            val legacyError = runCatching { validateSnapshotLegacyReference(JSONObject(snapshot.toString())) }.exceptionOrNull()
            assertEquals(expectedMessage, legacyError?.message)
            val actualError = assertThrows(IllegalArgumentException::class.java) { store.restoreSnapshot(JSONObject(snapshot.toString())) }
            assertEquals(expectedMessage, actualError.message)
            assertSentinelUntouched()
        }
    }

    @Test fun paymentAndBookingValidationCatchesEveryIndividualFault() {
        val inv1 = invoiceJson("inv-1", 10_000, 5_000)
        val inv2 = invoiceJson("inv-2", 10_000, 5_000)
        val exp1 = expenseJson("exp-1", 4_000)
        val exp2 = expenseJson("exp-2", 4_000)
        val txInv = bankTxJson("tx-inv", 5_000, matchedInvoiceId = "inv-1", date = "2026-04-01")
        val txInv2 = bankTxJson("tx-inv-2", 2_000, matchedInvoiceId = "inv-1", date = "2026-04-01")
        val txExp = bankTxJson("tx-exp", -4_000, matchedExpenseId = "exp-1", date = "2026-04-02")
        val txExp2 = bankTxJson("tx-exp-2", -2_000, matchedExpenseId = "exp-1", date = "2026-04-02")

        val invInvalid = "Die Sicherung enthält ungültige Zahlungseingänge."
        val invDup = "Die Sicherung enthält doppelte Zahlungseingänge oder Kontoauszugszuordnungen."
        val invExceed = "Die Zahlungseingänge der Sicherung überschreiten den gespeicherten Rechnungszahlungsstand."
        val invBooking = "Eine Zahlungseingang-Zuordnung passt nicht zum importierten Kontoauszug."
        val expInvalid = "Die Sicherung enthält ungültige Auszahlungsdaten."
        val expDup = "Die Sicherung enthält doppelte Auszahlungen oder Kontoauszugszuordnungen."
        val expExceed = "Die Auszahlungen der Sicherung überschreiten den gespeicherten Ausgabenbetrag."
        val expBooking = "Eine Auszahlung-Zuordnung passt nicht zum importierten Kontoauszug."

        val cases = listOf(
            Triple("inv-unknown", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "missing-inv", 1_000, "2026-04-01", "Manuell", null))), invInvalid),
            Triple("exp-unknown", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "missing-exp", 1_000, "2026-04-02", "Manuell", null))), expInvalid),
            Triple("inv-blank-id", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("   ", "inv-1", 1_000, "2026-04-01", "Manuell", null))), invInvalid),
            Triple("exp-blank-id", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("   ", "exp-1", 1_000, "2026-04-02", "Manuell", null))), expInvalid),
            Triple("tx-blank-id", baseSnapshot(bankTransactions = listOf(bankTxJson("   ", 1_000, date = "2026-04-01"))), "Die Sicherung enthält ungültige Bankumsätze."),
            Triple("inv-booking-id-null", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 1_000, "2026-04-01", "Kontoauszug", null))), invInvalid),
            Triple("inv-booking-id-empty", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 1_000, "2026-04-01", "Kontoauszug", ""))), invInvalid),
            Triple("inv-booking-id-spaces", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 1_000, "2026-04-01", "Kontoauszug", "   "))), invInvalid),
            Triple("inv-manual-with-tx", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 1_000, "2026-04-01", "Manuell", "tx-inv")), bankTransactions = listOf(txInv)), invInvalid),
            Triple("exp-booking-id-null", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 1_000, "2026-04-02", "Kontoauszug", null))), expInvalid),
            Triple("exp-booking-id-empty", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 1_000, "2026-04-02", "Kontoauszug", ""))), expInvalid),
            Triple("exp-booking-id-spaces", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 1_000, "2026-04-02", "Kontoauszug", "   "))), expInvalid),
            Triple("exp-manual-with-tx", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 1_000, "2026-04-02", "Manuell", "tx-exp")), bankTransactions = listOf(txExp)), expInvalid),
            Triple("inv-dup-pay-id", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-dup", "inv-1", 1_000, "2026-04-01", "Manuell", null), invoicePaymentJson("ip-dup", "inv-1", 2_000, "2026-04-01", "Kontoauszug", "tx-inv-2")), bankTransactions = listOf(txInv2)), invDup),
            Triple("exp-dup-pay-id", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-dup", "exp-1", 1_000, "2026-04-02", "Manuell", null), expensePaymentJson("ep-dup", "exp-1", 2_000, "2026-04-02", "Kontoauszug", "tx-exp-2")), bankTransactions = listOf(txExp2)), expDup),
            Triple("inv-multi-exceeds-paid", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 3_000, "2026-04-01", "Manuell", null), invoicePaymentJson("ip-2", "inv-1", 2_500, "2026-04-02", "Manuell", null))), invExceed),
            Triple("exp-multi-exceeds-amount", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 2_500, "2026-04-01", "Manuell", null), expensePaymentJson("ep-2", "exp-1", 2_000, "2026-04-02", "Manuell", null))), expExceed),
            Triple("inv-booking-missing", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 5_000, "2026-04-01", "Kontoauszug", "tx-missing")), bankTransactions = listOf(txInv)), invBooking),
            Triple("exp-booking-missing", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-missing")), bankTransactions = listOf(txExp)), expBooking),
            Triple("inv-booking-other-inv", baseSnapshot(listOf(inv1, inv2), listOf(invoicePaymentJson("ip-1", "inv-1", 5_000, "2026-04-01", "Kontoauszug", "tx-other")), bankTransactions = listOf(bankTxJson("tx-other", 5_000, matchedInvoiceId = "inv-2", date = "2026-04-01"))), invBooking),
            Triple("exp-booking-other-exp", baseSnapshot(expenses = listOf(exp1, exp2), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-other")), bankTransactions = listOf(bankTxJson("tx-other", -4_000, matchedExpenseId = "exp-2", date = "2026-04-02"))), expBooking),
            Triple("inv-booking-wrong-amount", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 5_000, "2026-04-01", "Kontoauszug", "tx-amt")), bankTransactions = listOf(bankTxJson("tx-amt", 4_999, matchedInvoiceId = "inv-1", date = "2026-04-01"))), invBooking),
            Triple("exp-booking-wrong-amount", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-amt")), bankTransactions = listOf(bankTxJson("tx-amt", -3_999, matchedExpenseId = "exp-1", date = "2026-04-02"))), expBooking),
            Triple("inv-booking-wrong-sign", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 5_000, "2026-04-01", "Kontoauszug", "tx-sign")), bankTransactions = listOf(bankTxJson("tx-sign", -5_000, matchedInvoiceId = "inv-1", date = "2026-04-01"))), invBooking),
            Triple("exp-booking-wrong-sign", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-sign")), bankTransactions = listOf(bankTxJson("tx-sign", 4_000, matchedExpenseId = "exp-1", date = "2026-04-02"))), expBooking),
            Triple("inv-booking-wrong-date", baseSnapshot(listOf(inv1), listOf(invoicePaymentJson("ip-1", "inv-1", 5_000, "2026-04-01", "Kontoauszug", "tx-date")), bankTransactions = listOf(bankTxJson("tx-date", 5_000, matchedInvoiceId = "inv-1", date = "2026-04-09"))), invBooking),
            Triple("exp-booking-wrong-date", baseSnapshot(expenses = listOf(exp1), expensePayments = listOf(expensePaymentJson("ep-1", "exp-1", 4_000, "2026-04-02", "Kontoauszug", "tx-date")), bankTransactions = listOf(bankTxJson("tx-date", -4_000, matchedExpenseId = "exp-1", date = "2026-04-09"))), expBooking)
        )

        for ((label, snapshot, expectedMessage) in cases) {
            val legacyError = runCatching { validateSnapshotLegacyReference(JSONObject(snapshot.toString())) }.exceptionOrNull()
            assertEquals(label, expectedMessage, legacyError?.message)
            val actualError = assertThrows(label, IllegalArgumentException::class.java) { store.restoreSnapshot(JSONObject(snapshot.toString())) }
            assertEquals(label, expectedMessage, actualError.message)
            assertSentinelUntouched()
        }
    }

    @Test fun distinctCaseSpaceUnicodeIdsAndMultiPaymentsMatchLegacy() {
        val nfc = "re-\u00e4"
        val nfd = "re-a\u0308"
        val validSnapshot = baseSnapshot(
            invoices = listOf(
                invoiceJson("inv-a", 10_000, 6_000),
                invoiceJson("INV-A", 10_000, 3_000),
                invoiceJson("inv-a ", 10_000, 2_000),
                invoiceJson(nfc, 10_000, 1_500),
                invoiceJson(nfd, 10_000, 1_500)
            ),
            invoicePayments = listOf(
                invoicePaymentJson("ip-1", "inv-a", 2_000, "2026-04-01", "Manuell", null),
                invoicePaymentJson("ip-2", "inv-a", 1_500, "2026-04-02", "Manuell", ""),
                invoicePaymentJson("ip-3", "inv-a", 2_500, "2026-04-03", "Kontoauszug", "tx-a"),
                invoicePaymentJson("ip-4", "INV-A", 3_000, "2026-04-03", "Kontoauszug", "TX-A"),
                invoicePaymentJson("ip-5", "inv-a ", 2_000, "2026-04-03", "Kontoauszug", "tx-a "),
                invoicePaymentJson("ip-6", nfc, 1_500, "2026-04-04", "Kontoauszug", "tx-\u00e4"),
                invoicePaymentJson("ip-7", nfd, 1_500, "2026-04-04", "Kontoauszug", "tx-a\u0308")
            ),
            expenses = listOf(expenseJson("exp-a", 5_000), expenseJson("EXP-A", 5_000), expenseJson("exp-a ", 5_000)),
            expensePayments = listOf(
                expensePaymentJson("ep-1", "exp-a", 2_000, "2026-04-05", "Manuell", "   "),
                expensePaymentJson("ep-2", "exp-a", 3_000, "2026-04-06", "Kontoauszug", "tx-ea"),
                expensePaymentJson("ep-3", "EXP-A", 5_000, "2026-04-06", "Kontoauszug", "TX-EA")
            ),
            bankTransactions = listOf(
                bankTxJson("tx-a", 2_500, matchedInvoiceId = "inv-a", date = "2026-04-03"),
                bankTxJson("TX-A", 3_000, matchedInvoiceId = "INV-A", date = "2026-04-03"),
                bankTxJson("tx-a ", 2_000, matchedInvoiceId = "inv-a ", date = "2026-04-03"),
                bankTxJson("tx-\u00e4", 1_500, matchedInvoiceId = nfc, date = "2026-04-04"),
                bankTxJson("tx-a\u0308", 1_500, matchedInvoiceId = nfd, date = "2026-04-04"),
                bankTxJson("tx-ea", -3_000, matchedExpenseId = "exp-a", date = "2026-04-06"),
                bankTxJson("TX-EA", -5_000, matchedExpenseId = "EXP-A", date = "2026-04-06")
            )
        )
        assertEquals(null, compareWithLegacyReference(validSnapshot, "case-space-unicode-valid"))

        val mismatches = listOf(
            "case-mismatch" to baseSnapshot(listOf(invoiceJson("inv-a", 5_000, 5_000)), listOf(invoicePaymentJson("ip-1", "INV-A", 1_000, "2026-04-01", "Manuell", null))),
            "space-mismatch" to baseSnapshot(listOf(invoiceJson("inv-a", 5_000, 5_000)), listOf(invoicePaymentJson("ip-1", "inv-a ", 1_000, "2026-04-01", "Manuell", null))),
            "unicode-mismatch" to baseSnapshot(listOf(invoiceJson(nfc, 5_000, 5_000)), listOf(invoicePaymentJson("ip-1", nfd, 1_000, "2026-04-01", "Manuell", null))),
            "tx-unicode-mismatch" to baseSnapshot(listOf(invoiceJson(nfc, 5_000, 5_000)), listOf(invoicePaymentJson("ip-1", nfc, 1_000, "2026-04-01", "Kontoauszug", "tx-a\u0308")), bankTransactions = listOf(bankTxJson("tx-\u00e4", 1_000, matchedInvoiceId = nfc, date = "2026-04-01")))
        )
        for ((label, snapshot) in mismatches) {
            assertTrue(label, compareWithLegacyReference(snapshot, label) != null)
        }
    }

    @Test fun seededGeneratedSnapshotsMatchLegacyReferenceExactly() {
        val random = Random(20261225L)
        val seenErrors = linkedSetOf<String>()
        var validCount = 0

        val boundaryCases = listOf(
            "empty" to baseSnapshot(),
            "empty-id" to baseSnapshot(
                invoices = listOf(invoiceJson("", 1_000, 500)),
                invoicePayments = listOf(invoicePaymentJson("ip-empty", "", 500, "2026-05-01", "Manuell", null)),
                expenses = listOf(expenseJson("", 800)),
                expensePayments = listOf(expensePaymentJson("ep-empty", "", 800, "2026-05-01", "Manuell", null))
            )
        )
        for ((label, snapshot) in boundaryCases) {
            assertEquals(label, null, compareWithLegacyReference(snapshot, label))
        }

        for (index in 0 until 120) {
            val message = compareWithLegacyReference(generateSnapshotCase(random, index), "case-$index")
            if (message == null) validCount++ else seenErrors += message
        }
        assertTrue("Expected valid cases, got $validCount", validCount >= 15)
        assertTrue("Expected all payment and duplicate error messages, got $seenErrors", seenErrors.size >= 10)
    }

    @Test fun corruptSnapshotInsideEncryptedBackupRefusesWithExactMessage() {
        val password = "sicheres-test-passwort".toCharArray()
        val file = File(context.cacheDir, "behaviour-corrupt-restore.kkbackup")
        try {
            val badSnapshot = baseSnapshot(
                invoices = listOf(invoiceJson("inv-c", 10_000, 5_000)),
                invoicePayments = listOf(invoicePaymentJson("ip-c", "inv-c", 6_000, "2026-07-01", "Manuell", null))
            )
            FileOutputStream(file).use { out ->
                ZipOutputStream(BufferedOutputStream(encryptedBackupOutput(out, password))).use { zip ->
                    zip.putNextEntry(ZipEntry("data.json"))
                    zip.write(badSnapshot.toString().toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            val err = assertThrows(IllegalArgumentException::class.java) { restoreBackup(context, Uri.fromFile(file), store, password) }
            assertEquals("Die Zahlungseingänge der Sicherung überschreiten den gespeicherten Rechnungszahlungsstand.", err.message)
            assertSentinelUntouched()
        } finally {
            file.delete()
        }
    }

    private fun seedSentinelState() {
        store.clearAllLocalData()
        store.saveBusinessProfile(sentinelProfile)
        store.saveInvoices(listOf(sentinelInvoice))
        store.saveExpenses(listOf(sentinelExpense))
        store.saveBankTransactions(listOf(sentinelTx))
        store.saveInvoicePayments(listOf(sentinelInvoicePayment))
        store.saveExpensePayments(listOf(sentinelExpensePayment))
    }

    private fun assertSentinelUntouched() {
        assertEquals(sentinelProfile, store.businessProfile())
        assertEquals(listOf(sentinelInvoice), store.invoices())
        assertEquals(listOf(sentinelExpense), store.expenses())
        assertEquals(listOf(sentinelTx), store.bankTransactions())
        assertEquals(listOf(sentinelInvoicePayment), store.invoicePayments())
        assertEquals(listOf(sentinelExpensePayment), store.expensePayments())
    }

    private fun compareWithLegacyReference(snapshot: JSONObject, label: String): String? {
        val legacyError = runCatching { validateSnapshotLegacyReference(JSONObject(snapshot.toString())) }.exceptionOrNull()
        val actualError = runCatching { store.restoreSnapshot(JSONObject(snapshot.toString())) }.exceptionOrNull()
        assertEquals("$label: pass/fail mismatch", legacyError == null, actualError == null)
        assertEquals("$label: message mismatch", legacyError?.message, actualError?.message)
        if (actualError != null) {
            assertSentinelUntouched()
            return actualError.message
        }
        seedSentinelState()
        return null
    }

    private fun generateSnapshotCase(random: Random, caseIndex: Int): JSONObject {
        val invoiceCount = if (caseIndex < 44) 2 + random.nextInt(4) else random.nextInt(7)
        val expenseCount = if (caseIndex < 44) 2 + random.nextInt(4) else random.nextInt(7)
        val invoices = mutableListOf<JSONObject>()
        val expenses = mutableListOf<JSONObject>()
        val bankTxs = mutableListOf<JSONObject>()
        val invPayments = mutableListOf<JSONObject>()
        val expPayments = mutableListOf<JSONObject>()

        for (i in 0 until invoiceCount) {
            val amount = 1_000L + random.nextInt(50_000)
            val paid = if (i == 0 || random.nextBoolean()) amount else random.nextInt(amount.toInt() + 1).toLong()
            val id = "inv-$caseIndex-$i"
            val date = "2026-0${1 + (i % 9)}-${10 + (i % 15)}"
            invoices += invoiceJson(id, amount, paid, date)
            var remaining = paid
            val parts = if (paid == 0L) 0 else 1 + random.nextInt(3)
            for (p in 0 until parts) {
                if (remaining <= 0L) break
                val part = if (p == parts - 1) remaining else 1L + random.nextInt(remaining.toInt().coerceAtLeast(1))
                if (part > remaining) continue
                remaining -= part
                val viaBank = (i == 0 && p == 0) || random.nextBoolean()
                val txId = if (viaBank) "tx-i-$caseIndex-$i-$p" else null
                if (viaBank) bankTxs += bankTxJson(txId!!, part, matchedInvoiceId = id, date = date)
                invPayments += invoicePaymentJson("ip-$caseIndex-$i-$p", id, part, date, if (viaBank) "Kontoauszug" else "Manuell", txId)
            }
        }
        for (i in 0 until expenseCount) {
            val amount = 500L + random.nextInt(30_000)
            val id = "exp-$caseIndex-$i"
            val date = "2026-0${1 + (i % 9)}-${10 + (i % 15)}"
            expenses += expenseJson(id, amount, date)
            var remaining = amount
            val parts = if (i == 0) 1 + random.nextInt(2) else random.nextInt(3)
            for (p in 0 until parts) {
                if (remaining <= 0L) break
                val part = if (p == parts - 1) remaining else 1L + random.nextInt(remaining.toInt().coerceAtLeast(1))
                if (part > remaining) continue
                remaining -= part
                val viaBank = (i == 0 && p == 0) || random.nextBoolean()
                val txId = if (viaBank) "tx-e-$caseIndex-$i-$p" else null
                if (viaBank) bankTxs += bankTxJson(txId!!, -part, matchedExpenseId = id, date = date)
                expPayments += expensePaymentJson("ep-$caseIndex-$i-$p", id, part, date, if (viaBank) "Kontoauszug" else "Manuell", txId)
            }
        }
        repeat(random.nextInt(8)) { i ->
            bankTxs += bankTxJson("tx-x-$caseIndex-$i", (if (random.nextBoolean()) 1L else -1L) * (100L + random.nextInt(5_000)), date = "2026-05-12")
        }

        val mutationCount = when {
            caseIndex < 22 -> 1
            caseIndex % 6 == 0 -> 0
            caseIndex % 6 == 5 -> 2
            else -> 1
        }
        repeat(mutationCount) { step ->
            when (if (caseIndex < 22 && step == 0) caseIndex else random.nextInt(22)) {
                0 -> if (invoices.isNotEmpty()) invoices += JSONObject(invoices.first().toString()).put("paidCents", 0)
                1 -> if (expenses.isNotEmpty()) expenses += JSONObject(expenses.first().toString())
                2 -> if (bankTxs.isNotEmpty()) bankTxs += JSONObject(bankTxs.first().toString()).put("amountCents", 777)
                3 -> invPayments += invoicePaymentJson("", invoices.firstOrNull()?.optString("id") ?: "x", 100, "2026-05-01", "Manuell", null)
                4 -> invPayments += invoicePaymentJson("ip-ref-$caseIndex-$step", "missing", 100, "2026-05-01", "Manuell", null)
                5 -> if (invoices.isNotEmpty()) invPayments += invoicePaymentJson("ip-0-$caseIndex-$step", invoices.first().getString("id"), 0, "2026-05-01", "Manuell", null)
                6 -> if (invoices.isNotEmpty()) invPayments += invoicePaymentJson("ip-d-$caseIndex-$step", invoices.first().getString("id"), 100, "2026-99-99", "Manuell", null)
                7 -> if (invoices.isNotEmpty()) invPayments += invoicePaymentJson("ip-s-$caseIndex-$step", invoices.first().getString("id"), 100, "2026-05-01", "Bar", null)
                8 -> if (invoices.isNotEmpty()) invPayments += invoicePaymentJson("ip-n-$caseIndex-$step", invoices.first().getString("id"), 100, "2026-05-01", "Kontoauszug", null)
                9 -> if (invoices.isNotEmpty()) invPayments += invoicePaymentJson("ip-m-$caseIndex-$step", invoices.first().getString("id"), 100, "2026-05-01", "Manuell", "tx-x")
                10 -> if (invPayments.isNotEmpty()) invPayments += JSONObject(invPayments.first().toString()).put("source", "Manuell").put("bankTransactionId", JSONObject.NULL)
                11 -> invPayments.firstOrNull { !it.isNull("bankTransactionId") }?.let { invPayments += JSONObject(it.toString()).put("id", "ip-dt-$caseIndex-$step") }
                12 -> if (invoices.isNotEmpty()) invoices.first().let { invPayments += invoicePaymentJson("ip-ov-$caseIndex-$step", it.getString("id"), it.getLong("paidCents") + 1L, "2026-05-01", "Manuell", null) }
                13 -> invPayments.firstOrNull { it.getString("source") == "Kontoauszug" }?.let { pay ->
                    bankTxs.firstOrNull { it.getString("id") == pay.getString("bankTransactionId") }?.let { tx ->
                        when (random.nextInt(3)) { 0 -> tx.put("amountCents", tx.getLong("amountCents") + 1L); 1 -> tx.put("date", "2026-01-01"); else -> tx.put("matchedInvoiceId", "other") }
                    }
                }
                14 -> expPayments += expensePaymentJson("ep-ref-$caseIndex-$step", "missing", 100, "2026-05-01", "Manuell", null)
                15 -> if (expenses.isNotEmpty()) expPayments += expensePaymentJson("ep-s-$caseIndex-$step", expenses.first().getString("id"), 100, "2026-05-01", "Kontoauszug", null)
                16 -> if (expPayments.isNotEmpty()) expPayments += JSONObject(expPayments.first().toString()).put("source", "Manuell").put("bankTransactionId", JSONObject.NULL)
                17 -> expPayments.firstOrNull { !it.isNull("bankTransactionId") }?.let { expPayments += JSONObject(it.toString()).put("id", "ep-dt-$caseIndex-$step") }
                18 -> if (expenses.isNotEmpty()) expenses.first().let { expPayments += expensePaymentJson("ep-ov-$caseIndex-$step", it.getString("id"), it.getLong("amountCents") + 1L, "2026-05-01", "Manuell", null) }
                19 -> expPayments.firstOrNull { it.getString("source") == "Kontoauszug" }?.let { pay ->
                    bankTxs.firstOrNull { it.getString("id") == pay.getString("bankTransactionId") }?.let { tx ->
                        when (random.nextInt(3)) { 0 -> tx.put("amountCents", -tx.getLong("amountCents")); 1 -> tx.put("date", "2026-01-01"); else -> tx.put("matchedExpenseId", "other") }
                    }
                }
                20 -> {
                    val id = "inv-ov-$caseIndex-$step"
                    invoices += invoiceJson(id, Long.MAX_VALUE, Long.MAX_VALUE)
                    invPayments += listOf(invoicePaymentJson("ip-o1-$caseIndex-$step", id, Long.MAX_VALUE - 1L, "2026-05-01", "Manuell", null), invoicePaymentJson("ip-o2-$caseIndex-$step", id, 5L, "2026-05-01", "Manuell", null))
                }
                21 -> {
                    val id = "exp-ov-$caseIndex-$step"
                    expenses += expenseJson(id, Long.MAX_VALUE)
                    expPayments += listOf(expensePaymentJson("ep-o1-$caseIndex-$step", id, Long.MAX_VALUE - 1L, "2026-05-01", "Manuell", null), expensePaymentJson("ep-o2-$caseIndex-$step", id, 5L, "2026-05-01", "Manuell", null))
                }
            }
        }
        return baseSnapshot(invoices, invPayments, expenses, expPayments, bankTxs)
    }

    private fun baseSnapshot(
        invoices: List<JSONObject> = emptyList(),
        invoicePayments: List<JSONObject> = emptyList(),
        expenses: List<JSONObject> = emptyList(),
        expensePayments: List<JSONObject> = emptyList(),
        bankTransactions: List<JSONObject> = emptyList()
    ): JSONObject = JSONObject()
        .put("schemaVersion", 1).put("businessProfile", JSONObject().put("businessName", "Test GmbH"))
        .put("invoices", JSONArray(invoices)).put("invoicePayments", JSONArray(invoicePayments))
        .put("offers", JSONArray()).put("expenses", JSONArray(expenses))
        .put("expensePayments", JSONArray(expensePayments)).put("bankTransactions", JSONArray(bankTransactions))
        .put("bankAccounts", JSONArray()).put("bankSecurities", JSONArray()).put("customers", JSONArray())
        .put("products", JSONArray()).put("taxDeadlines", JSONArray()).put("recurringInvoices", JSONArray())
        .put("recurringExpenses", JSONArray()).put("projects", JSONArray()).put("timeEntries", JSONArray())

    private fun invoiceJson(id: String, amountCents: Long, paidCents: Long, date: String = "2026-04-01") = JSONObject()
        .put("id", id).put("number", "RE-$id").put("customer", "Muster GmbH").put("description", "Leistung")
        .put("amountCents", amountCents).put("date", date).put("serviceDate", date).put("dueDate", date)
        .put("status", if (paidCents == amountCents) "Bezahlt" else if (paidCents > 0) "Teilbezahlt" else "Versendet")
        .put("paidCents", paidCents).put("lines", JSONArray())

    private fun expenseJson(id: String, amountCents: Long, date: String = "2026-04-01") = JSONObject()
        .put("id", id).put("merchant", "Laden GmbH").put("category", "Büro").put("amountCents", amountCents).put("date", date)

    private fun bankTxJson(id: String, amountCents: Long, matchedInvoiceId: String? = null, matchedExpenseId: String? = null, date: String = "2026-04-01") = JSONObject()
        .put("id", id).put("accountIban", "DE00000000000000000000").put("date", date).put("counterparty", "Muster")
        .put("description", "Buchung").put("amountCents", amountCents).put("reference", "REF")
        .put("matchedInvoiceId", matchedInvoiceId).put("matchedExpenseId", matchedExpenseId).put("userClassification", "")

    private fun invoicePaymentJson(id: String, invoiceId: String, amountCents: Long, date: String, source: String, bankTransactionId: String?) = JSONObject()
        .put("id", id).put("invoiceId", invoiceId).put("amountCents", amountCents).put("date", date)
        .put("source", source).put("bankTransactionId", bankTransactionId ?: JSONObject.NULL)

    private fun expensePaymentJson(id: String, expenseId: String, amountCents: Long, date: String, source: String, bankTransactionId: String?) = JSONObject()
        .put("id", id).put("expenseId", expenseId).put("amountCents", amountCents).put("date", date)
        .put("source", source).put("bankTransactionId", bankTransactionId ?: JSONObject.NULL)

    /** Plain copy of the original validation logic in LocalData.restoreSnapshot (5284d8d). */
    private fun validateSnapshotLegacyReference(snapshot: JSONObject) {
        fun validIsoDate(value: String): Boolean = runCatching { LocalDate.parse(value) }.isSuccess
        fun <T> decode(array: JSONArray, fn: (JSONObject) -> T): List<T> = (0 until array.length()).filterNot(array::isNull).map { fn(array.getJSONObject(it)) }

        require(snapshot.optInt("schemaVersion") == 1) { "Diese Sicherungsversion wird nicht unterstützt." }
        val invoices = decode(snapshot.getJSONArray("invoices")) {
            Invoice(id = it.optString("id", UUID.randomUUID().toString()), customer = it.optString("customer"), description = it.optString("description"),
                amountCents = it.optLong("amountCents"), date = it.optString("date"), serviceDate = it.optString("serviceDate", it.optString("date")),
                dueDate = it.optString("dueDate"), paidCents = it.optLong("paidCents"))
        }
        val invoicePayments = decode(snapshot.optJSONArray("invoicePayments") ?: JSONArray()) {
            InvoicePayment(id = it.optString("id", UUID.randomUUID().toString()), invoiceId = it.optString("invoiceId"), amountCents = it.optLong("amountCents"),
                date = it.optString("date"), source = it.optString("source", "Manuell"), bankTransactionId = it.takeUnless { j -> j.isNull("bankTransactionId") }?.optString("bankTransactionId")?.takeIf(String::isNotBlank))
        }
        val expenses = decode(snapshot.getJSONArray("expenses")) {
            Expense(id = it.optString("id", UUID.randomUUID().toString()), merchant = it.optString("merchant"), category = it.optString("category", "Sonstiges"),
                amountCents = it.optLong("amountCents"), date = it.optString("date"))
        }
        val expensePayments = decode(snapshot.optJSONArray("expensePayments") ?: JSONArray()) {
            ExpensePayment(id = it.optString("id", UUID.randomUUID().toString()), expenseId = it.optString("expenseId"), amountCents = it.optLong("amountCents"),
                date = it.optString("date"), source = it.optString("source", "Manuell"), bankTransactionId = it.takeUnless { j -> j.isNull("bankTransactionId") }?.optString("bankTransactionId")?.takeIf(String::isNotBlank))
        }
        val bankTransactions = decode(snapshot.optJSONArray("bankTransactions") ?: JSONArray()) {
            BankTransaction(id = it.optString("id"), accountIban = it.optString("accountIban"), date = it.optString("date"), counterparty = it.optString("counterparty"),
                description = it.optString("description"), amountCents = it.optLong("amountCents"), reference = it.optString("reference"),
                matchedInvoiceId = it.optString("matchedInvoiceId").takeIf(String::isNotBlank), matchedExpenseId = it.optString("matchedExpenseId").takeIf(String::isNotBlank))
        }

        require(invoices.all { it.amountCents > 0 && it.customer.isNotBlank() && it.description.isNotBlank() && it.paidCents in 0..it.amountCents }) { "Die Sicherung enthält ungültige Rechnungen oder Zahlungsstände." }
        require(expenses.all { it.amountCents > 0 && it.merchant.isNotBlank() }) { "Die Sicherung enthält ungültige Ausgaben oder Umsatzsteuerangaben." }
        require(bankTransactions.all { it.amountCents != 0L && validIsoDate(it.date) && it.id.isNotBlank() }) { "Die Sicherung enthält ungültige Bankumsätze." }
        require(invoices.map { it.id }.distinct().size == invoices.size && invoices.all { validIsoDate(it.date) && validIsoDate(it.serviceDate) && validIsoDate(it.dueDate) }) { "Die Sicherung enthält doppelte Rechnungen oder ungültige Rechnungsdaten." }
        require(expenses.map { it.id }.distinct().size == expenses.size && expenses.all { validIsoDate(it.date) }) { "Die Sicherung enthält doppelte Ausgaben oder ungültige Ausgabedaten." }
        require(bankTransactions.map { it.id }.distinct().size == bankTransactions.size) { "Die Sicherung enthält doppelte Bankumsätze." }
        require(invoicePayments.all { p -> p.id.isNotBlank() && p.invoiceId in invoices.map(Invoice::id).toSet() && p.amountCents > 0 && validIsoDate(p.date) && p.source in setOf("Manuell", "Kontoauszug") && ((p.source == "Kontoauszug") == (p.bankTransactionId != null)) }) { "Die Sicherung enthält ungültige Zahlungseingänge." }
        require(invoicePayments.map { it.id }.distinct().size == invoicePayments.size && invoicePayments.mapNotNull { it.bankTransactionId }.distinct().size == invoicePayments.count { it.bankTransactionId != null }) { "Die Sicherung enthält doppelte Zahlungseingänge oder Kontoauszugszuordnungen." }
        require(invoicePayments.groupBy(InvoicePayment::invoiceId).all { (id, ps) -> val inv = invoices.first { it.id == id }; runCatching { ps.fold(0L) { s, p -> Math.addExact(s, p.amountCents) } <= inv.paidCents }.getOrDefault(false) }) { "Die Zahlungseingänge der Sicherung überschreiten den gespeicherten Rechnungszahlungsstand." }
        require(invoicePayments.filter { it.source == "Kontoauszug" }.all { p -> bankTransactions.any { t -> t.id == p.bankTransactionId && t.matchedInvoiceId == p.invoiceId && t.amountCents == p.amountCents && t.date == p.date } }) { "Eine Zahlungseingang-Zuordnung passt nicht zum importierten Kontoauszug." }
        require(expensePayments.all { p -> p.id.isNotBlank() && p.expenseId in expenses.map(Expense::id).toSet() && p.amountCents > 0 && validIsoDate(p.date) && p.source in setOf("Manuell", "Kontoauszug") && ((p.source == "Kontoauszug") == (p.bankTransactionId != null)) }) { "Die Sicherung enthält ungültige Auszahlungsdaten." }
        require(expensePayments.map { it.id }.distinct().size == expensePayments.size && expensePayments.mapNotNull { it.bankTransactionId }.distinct().size == expensePayments.count { it.bankTransactionId != null }) { "Die Sicherung enthält doppelte Auszahlungen oder Kontoauszugszuordnungen." }
        require(expensePayments.groupBy(ExpensePayment::expenseId).all { (id, ps) -> val exp = expenses.first { it.id == id }; runCatching { ps.fold(0L) { s, p -> Math.addExact(s, p.amountCents) } <= exp.amountCents }.getOrDefault(false) }) { "Die Auszahlungen der Sicherung überschreiten den gespeicherten Ausgabenbetrag." }
        require(expensePayments.filter { it.source == "Kontoauszug" }.all { p -> bankTransactions.any { t -> t.id == p.bankTransactionId && t.matchedExpenseId == p.expenseId && t.amountCents == -p.amountCents && t.date == p.date } }) { "Eine Auszahlung-Zuordnung passt nicht zum importierten Kontoauszug." }
    }
}

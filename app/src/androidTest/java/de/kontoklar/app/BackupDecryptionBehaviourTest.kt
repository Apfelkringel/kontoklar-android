package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BackupDecryptionBehaviourTest {
    private val preferencesName = "kontoklar_backup_decryption_test"
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    private val password = "sehr-sicheres-testpasswort"
    private lateinit var isolatedCacheDir: File
    private lateinit var fixtureDir: File
    private lateinit var context: Context
    private lateinit var store: LocalData

    private val sentinelProfile = BusinessProfile(businessName = "Bestandsatelier", contactName = "Max Bestand")
    private val sentinelInvoice = Invoice(
        id = "sentinel-inv-1", number = "RE-2026-9999", customer = "Bestandsfirma GmbH",
        description = "Bestandsleistung", amountCents = 42_000, date = "2026-06-01",
        serviceDate = "2026-06-01", dueDate = "2026-06-15", status = "Teilbezahlt", paidCents = 12_000
    )
    private val sentinelExpense = Expense(id = "sentinel-exp-1", merchant = "Bestandsladen", category = "Büro", amountCents = 7_500, date = "2026-06-02")
    private val sentinelTx = BankTransaction("sentinel-tx-1", "DE00000000000000000000", "2026-06-03", "Bestandsfirma GmbH", "Zahlung", 12_000, "REF", matchedInvoiceId = "sentinel-inv-1")
    private val sentinelInvoicePayment = InvoicePayment("sentinel-ip-1", "sentinel-inv-1", 12_000, "2026-06-03", "Kontoauszug", "sentinel-tx-1")
    private val sentinelExpensePayment = ExpensePayment("sentinel-ep-1", "sentinel-exp-1", 2_500, "2026-06-04", "Manuell", null)

    @Before fun setUp() {
        targetContext.deleteSharedPreferences(preferencesName)
        isolatedCacheDir = File(targetContext.cacheDir, "backup-decryption-test-cache").apply {
            deleteRecursively()
            mkdirs()
        }
        fixtureDir = File(targetContext.cacheDir, "backup-decryption-test-fixtures").apply {
            deleteRecursively()
            mkdirs()
        }
        context = object : ContextWrapper(isolated(preferencesName)) {
            override fun getCacheDir(): File = isolatedCacheDir
        }
        store = LocalData(context)
        seedSentinelState()
    }

    @After fun tearDown() {
        targetContext.deleteSharedPreferences(preferencesName)
        isolatedCacheDir.deleteRecursively()
        fixtureDir.deleteRecursively()
    }

    @Test fun restoreSuccessReplacesDataAndCleansTempFiles() {
        val backupFile = exportReplacementBackup()

        restoreBackup(context, Uri.fromFile(backupFile), store, password.toCharArray())

        assertEquals("Neues Atelier", store.businessProfile().businessName)
        assertEquals(listOf("new-inv-1", "new-inv-2"), store.invoices().map(Invoice::id))
        assertEquals(listOf("new-ip-1"), store.invoicePayments().map(InvoicePayment::id))
        assertEquals(listOf("new-ep-1"), store.expensePayments().map(ExpensePayment::id))
        assertNoTempFilesLeft("success")
    }

    @Test fun restoreFailuresRefuseKeepSentinelAndCleanTempFiles() {
        val validBytes = exportReplacementBackup().readBytes()
        val corruptJsonBytes = buildEncryptedZipBytes(
            """{"schemaVersion":1,"businessProfile":{"businessName":"Kaputt"},"invoices":[],"invoicePayments":[{"id":"ip-1","invoiceId":"missing","amountCents":100,"date":"2026-04-01","source":"Manuell","bankTransactionId":null}],"offers":[],"expenses":[],"expensePayments":[],"bankTransactions":[],"customers":[],"products":[],"taxDeadlines":[],"recurringInvoices":[],"recurringExpenses":[],"projects":[],"timeEntries":[]}"""
        )

        val cases = mutableListOf<Triple<String, ByteArray, String>>(
            Triple("wrong-password", validBytes, "falsches-langes-passwort"),
            Triple("short-password", validBytes, "kurz"),
            Triple("trailing-byte", validBytes + byteArrayOf(0x42), password),
            Triple("corrupt-data-json", corruptJsonBytes, password)
        )
        for (offset in listOf(0, 8, 12, 25, 30, 38, validBytes.size / 2, validBytes.lastIndex)) {
            val mutated = validBytes.copyOf()
            mutated[offset] = (mutated[offset].toInt() xor 0x01).toByte()
            cases += Triple("altered-$offset", mutated, password)
        }
        for (len in listOf(0, 4, 20, 37, 38, 46, validBytes.size / 2, validBytes.size - 1)) {
            cases += Triple("truncated-$len", validBytes.copyOf(len), password)
        }

        for ((label, bytes, pass) in cases) {
            val file = File(fixtureDir, "$label.kkbackup").apply { writeBytes(bytes) }
            assertThrows(label, Exception::class.java) {
                restoreBackup(context, Uri.fromFile(file), store, pass.toCharArray())
            }
            assertSentinelIntact(label)
            assertNoTempFilesLeft(label)
        }
    }

    /** Android's own AES-GCM would keep the whole file in memory, more than most devices give an app. */
    @Test fun largeBackupIsWrittenAndReadPieceByPiece() {
        val size = 100L * 1024 * 1024
        val chunk = ByteArray(1024 * 1024) { (it * 31).toByte() }
        val file = File(fixtureDir, "large.kkbackup")
        encryptedBackupOutput(BufferedOutputStream(FileOutputStream(file)), password.toCharArray()).use { output ->
            repeat((size / chunk.size).toInt()) { output.write(chunk) }
        }

        file.inputStream().use { source ->
            decryptedBackupInput(source, password.toCharArray(), isolatedCacheDir, size).use { plain ->
                val input = DataInputStream(plain)
                val actual = ByteArray(chunk.size)
                repeat((size / chunk.size).toInt()) {
                    input.readFully(actual)
                    assertArrayEquals(chunk, actual)
                }
                assertEquals(-1, input.read())
            }
        }
        assertNoTempFilesLeft("large")
    }

    private fun isolated(name: String): Context = object : ContextWrapper(targetContext) {
        override fun getSharedPreferences(ignored: String, mode: Int) = targetContext.getSharedPreferences(name, mode)
        override fun getDatabasePath(ignored: String) = targetContext.getDatabasePath("$name.db")
    }

    private fun exportReplacementBackup(): File {
        val exportPrefsName = "${preferencesName}_export"
        targetContext.deleteSharedPreferences(exportPrefsName)
        val exportContext = isolated(exportPrefsName)
        try {
            val exportStore = LocalData(exportContext)
            exportStore.clearAllLocalData()
            exportStore.saveBusinessProfile(BusinessProfile(businessName = "Neues Atelier", contactName = "Alex Neu"))
            exportStore.saveInvoices(listOf(
                Invoice(id = "new-inv-1", number = "RE-2026-0001", customer = "Kunde A", description = "Arbeit A", amountCents = 25_000, date = "2026-04-01", serviceDate = "2026-04-01", dueDate = "2026-04-15", status = "Bezahlt", paidCents = 25_000),
                Invoice(id = "new-inv-2", number = "RE-2026-0002", customer = "Kunde B", description = "Arbeit B", amountCents = 10_000, date = "2026-04-02", serviceDate = "2026-04-02", dueDate = "2026-04-16", status = "Offen", paidCents = 0)
            ))
            exportStore.saveExpenses(listOf(
                Expense(id = "new-exp-1", merchant = "Lieferant", category = "Material", amountCents = 5_000, date = "2026-04-03")
            ))
            exportStore.saveBankTransactions(listOf(
                BankTransaction("new-tx-1", "DE00000000000000000000", "2026-04-05", "Kunde A", "RE-2026-0001", 25_000, "REF-1", matchedInvoiceId = "new-inv-1"),
                BankTransaction("new-tx-2", "DE00000000000000000000", "2026-04-06", "Lieferant", "Material", -5_000, "REF-2", matchedExpenseId = "new-exp-1")
            ))
            exportStore.saveInvoicePayments(listOf(
                InvoicePayment("new-ip-1", "new-inv-1", 25_000, "2026-04-05", "Kontoauszug", "new-tx-1")
            ))
            exportStore.saveExpensePayments(listOf(
                ExpensePayment("new-ep-1", "new-exp-1", 5_000, "2026-04-06", "Kontoauszug", "new-tx-2")
            ))
            val outFile = File(fixtureDir, "valid-replacement.kkbackup")
            exportBackup(exportContext, Uri.fromFile(outFile), exportStore, password.toCharArray())
            return outFile
        } finally {
            targetContext.deleteSharedPreferences(exportPrefsName)
        }
    }

    private fun buildEncryptedZipBytes(dataJson: String): ByteArray {
        val file = File(fixtureDir, "corrupt-json.kkbackup")
        FileOutputStream(file).use { fos ->
            ZipOutputStream(BufferedOutputStream(encryptedBackupOutput(fos, password.toCharArray()))).use { zip ->
                zip.putNextEntry(ZipEntry("data.json"))
                zip.write(dataJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file.readBytes()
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

    private fun assertSentinelIntact(label: String) {
        assertEquals(label, sentinelProfile.businessName, store.businessProfile().businessName)
        assertEquals(label, listOf(sentinelInvoice), store.invoices())
        assertEquals(label, listOf(sentinelExpense), store.expenses())
        assertEquals(label, listOf(sentinelTx), store.bankTransactions())
        assertEquals(label, listOf(sentinelInvoicePayment), store.invoicePayments())
        assertEquals(label, listOf(sentinelExpensePayment), store.expensePayments())
    }

    private fun assertNoTempFilesLeft(label: String) {
        val remaining = isolatedCacheDir.listFiles().orEmpty().map(File::getName)
        assertTrue("$label left temp files: $remaining", remaining.isEmpty())
    }
}

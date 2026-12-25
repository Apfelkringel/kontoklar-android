package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64
import javax.crypto.Cipher

/** Runs against the device's key store, which handles more than 128 KB per call differently up to Android 9. */
@RunWith(AndroidJUnit4::class)
class LargeLocalDataTest {
    private val preferencesName = "kontoklar_large_data_instrumentation_test"
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = targetContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val receipts = mutableListOf<File>()
    private lateinit var context: Context

    private val invoice = Invoice(id = "invoice-1", number = "RE-2026-0001", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")

    @Before fun setUp() {
        context = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = targetContext.getSharedPreferences(preferencesName, mode)
        }
    }

    @After fun tearDown() {
        targetContext.deleteSharedPreferences(preferencesName)
        receipts.forEach(File::delete)
    }

    @Test fun threeYearsOfBookingsAreReadBackUnchanged() {
        val bookings = bookings(3_000)
        LocalData(context).saveBankTransactions(bookings)

        assertEquals(bookings, LocalData(context).bankTransactions())
    }

    @Test fun valuesAroundTheKeyStoreLimitAreReadBackUnchanged() {
        listOf(0, 1, 32_768, 65_536, 131_000, 131_056, 131_072, 131_073, 131_100, 200_000, 3_000_000).forEach { size ->
            val value = text(size)
            assertTrue("$size bytes", value == AesGcmValueCodec.decrypt(AesGcmValueCodec.encrypt(value, key()), key()))
        }
    }

    @Test fun valuesOfTheReleasedVersionStayReadable() {
        val sizes = listOf(1, 65_536, 131_000) + if (Build.VERSION.SDK_INT >= 29) listOf(131_100, 3_000_000) else emptyList()
        sizes.forEach { size ->
            val value = text(size)
            assertTrue("$size bytes", value == AesGcmValueCodec.decrypt(encryptLikeVersion088(value), key()))
        }
    }

    @Test fun damagedListDoesNotStopTheApp() {
        LocalData(context).saveInvoices(listOf(invoice))
        storeDamagedBookings()

        val store = LocalData(context)
        assertEquals(emptyList<BankTransaction>(), store.bankTransactions())
        assertEquals(listOf(invoice), store.invoices())
    }

    @Test fun receiptsAreEncryptedAndReadBackUnchanged() {
        listOf(1, 1_000, 131_072, 200_000, 3_000_000).forEach { size ->
            val clear = ByteArray(size) { (it % 251).toByte() }
            val source = File.createTempFile("receipt", ".jpg", targetContext.cacheDir).also(receipts::add)
            source.writeBytes(clear)

            val uri = encryptReceiptFile(targetContext, source, "jpg")
            val stored = File(targetContext.filesDir, "receipts/${uri.lastPathSegment}").also(receipts::add)

            assertEquals(12L + size + 16, stored.length())
            assertArrayEquals(clear, openReceiptInputStream(targetContext, uri)!!.use { it.readBytes() })
        }
    }

    private fun key() = LocalDataEncryptionKey.key()

    private fun text(size: Int) = buildString(size) { repeat(size) { append('a' + it % 26) } }

    private fun bookings(count: Int) = List(count) {
        BankTransaction(
            id = "booking-$it", accountIban = "DE02120300000000202051", date = "2026-12-01", counterparty = "Müller & Söhne GmbH",
            description = "Rechnung RE-2026-%04d vom Dezember, Beratung und Umsetzung".format(it), amountCents = 1_000L + it, reference = "NOTPROVIDED"
        )
    }

    /** Version 0.88.0 passed the whole value to the key store in one call. */
    private fun encryptLikeVersion088(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + encrypted)
    }

    /** Up to Android 9 the old way damages the value by itself, elsewhere one changed byte stands in for it. */
    private fun storeDamagedBookings(): String {
        val bytes = Base64.getDecoder().decode(encryptLikeVersion088("[${text(200_000)}]"))
        if (Build.VERSION.SDK_INT >= 29) bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        val value = "KKENC1:" + Base64.getEncoder().encodeToString(bytes)
        check(preferences.edit().putString("bank_transactions", value).commit())
        return value
    }
}

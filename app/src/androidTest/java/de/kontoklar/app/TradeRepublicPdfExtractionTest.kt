package de.kontoklar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TradeRepublicPdfExtractionTest {
    @Test fun extractsAndImportsStatementRowsFromAnActualPdf() = assertStatementIsRead(keyLength = null)

    /** Banks lock statements against editing. They open without a password but are encrypted. */
    @Test fun readsAStatementLockedWith128Bit() = assertStatementIsRead(keyLength = 128)

    @Test fun readsAStatementLockedWith256Bit() = assertStatementIsRead(keyLength = 256)

    private fun assertStatementIsRead(keyLength: Int?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializePdfBoxIfNeeded(context)
        val pdf = ByteArrayOutputStream()
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 10f)
                stream.newLineAtOffset(40f, 780f)
                listOf(
                    "TRADE REPUBLIC BANK GMBH",
                    "ACCOUNT TRANSACTIONS",
                    "DATE TYPE DESCRIPTION MONEY IN MONEY OUT BALANCE",
                    "01 Apr 2026 Transfer Incoming main bank €800.00 €800.00",
                    "02 Apr 2026 Card Transaction Market €42.90 €757.10"
                ).forEachIndexed { index, line ->
                    if (index > 0) stream.newLineAtOffset(0f, -14f)
                    stream.showText(line)
                }
                stream.endText()
            }
            keyLength?.let {
                document.protect(StandardProtectionPolicy("owner", "", AccessPermission()).apply {
                    encryptionKeyLength = it
                    isPreferAES = true
                })
            }
            document.save(pdf)
        }

        val parsed = parseBankStatementPdf(ByteArrayInputStream(pdf.toByteArray()), context)

        assertEquals(listOf(80_000L, -4_290L), parsed.transactions.map(BankTransaction::amountCents))
        assertEquals(listOf("2026-04-01", "2026-04-02"), parsed.transactions.map(BankTransaction::date))
    }
}

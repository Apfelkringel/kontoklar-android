package de.kontoklar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNull
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.pagenavigation.PDThreadBead
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.Random
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class StatementPdfTextExtractionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun initPdfBox() {
        initializePdfBoxIfNeeded(context)
    }

    @Test fun ttfSubsetTradeRepublicMatchesPlainStripperAndBookings() {
        val pages = generateTradeRepublicPages(3)
        val bytes = buildEmbeddedTtfPdf(pages)
        assertIdenticalTextAndStatement(bytes, expectedCount = 75)
    }

    @Test fun standardFontsComdirectAndC24MatchPlainStripperAndBookings() {
        val comdirectBytes = buildRawType1Pdf(generateComdirectPages(2))
        assertIdenticalTextAndStatement(comdirectBytes, expectedCount = 24)

        val c24Bytes = buildRawType1Pdf(generateC24Pages(2))
        assertIdenticalTextAndStatement(c24Bytes, expectedCount = 30)

        val mixedStdFonts = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { s ->
                s.beginText()
                s.setFont(PDType1Font.HELVETICA_BOLD, 12f)
                s.newLineAtOffset(40f, 780f)
                s.showText("Header Bold 123,45 EUR")
                s.setFont(PDType1Font.TIMES_ROMAN, 10f)
                s.newLineAtOffset(0f, -18f)
                s.showText("Times Roman line with -50,00 EUR")
                s.setFont(PDType1Font.COURIER, 9f)
                s.newLineAtOffset(0f, -16f)
                s.showText("Courier monospace 01.11.2026 +1.000,00")
                s.endText()
            }
        }
        assertIdenticalText(mixedStdFonts)
    }

    @Test fun compressedObjectStreamsMatchPlainStripperAndBookings() {
        val bytes = buildCompressedObjStmPdf(generateTradeRepublicPages(4))
        assertIdenticalTextAndStatement(bytes, expectedCount = 100)
    }

    @Test fun singleStreamStatementMatchesPlainStripperAndBookings() {
        val pages = generateTradeRepublicPages(4)
        val combined = mutableListOf<String>()
        pages.forEachIndexed { idx, p ->
            if (idx == 0) combined += p.dropLast(2)
            else {
                val stripped = p.drop(1)
                combined += if (idx == pages.lastIndex) stripped else stripped.dropLast(2)
            }
        }
        val bytes = buildEmbeddedTtfPdf(listOf(combined), tallPage = true)
        assertIdenticalTextAndStatement(bytes, expectedCount = 100)
    }

    @Test fun rotatedPagesAndCropBoxDifferentFromMediaBoxMatchPlainStripper() {
        val bytes = saveDocument { doc ->
            val (font, _) = loadEmbeddedTestFont(doc)
            // 1. All 4 rotations with CropBox strictly smaller than MediaBox and non-zero origin
            for (angle in listOf(0, 90, 180, 270)) {
                val page = PDPage(PDRectangle(0f, 0f, 595f, 842f))
                page.rotation = angle
                page.cropBox = PDRectangle(30f, 40f, 535f, 760f)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { s ->
                    s.beginText()
                    s.setFont(font, 10f)
                    s.newLineAtOffset(60f, 720f)
                    s.showText("Rotation $angle Grad: 01.11.2026 Überweisung 150,00 €")
                    s.newLineAtOffset(0f, -16f)
                    s.showText("Zweite Zeile mit CropBox-Versatz und Saldo 1.250,00 €")
                    s.endText()
                }
            }
            // 2. CropBox larger than MediaBox (clipped to MediaBox by PDPage.clipToMediaBox)
            val clippedPage = PDPage(PDRectangle(10f, 20f, 575f, 800f))
            clippedPage.cropBox = PDRectangle(-40f, -30f, 700f, 950f)
            doc.addPage(clippedPage)
            PDPageContentStream(doc, clippedPage).use { s ->
                s.beginText()
                s.setFont(font, 10f)
                s.newLineAtOffset(50f, 700f)
                s.showText("Clipped CropBox 99,99 €")
                s.endText()
            }
            // 3. CropBox inherited from parent /Pages dictionary
            doc.pages.cosObject.setItem(COSName.CROP_BOX, PDRectangle(25f, 35f, 540f, 770f).cosArray)
            val inheritedPage = PDPage(PDRectangle(0f, 0f, 595f, 842f))
            doc.addPage(inheritedPage)
            PDPageContentStream(doc, inheritedPage).use { s ->
                s.beginText()
                s.setFont(font, 10f)
                s.newLineAtOffset(60f, 720f)
                s.showText("Inherited CropBox 12,34 €")
                s.endText()
            }
        }
        assertIdenticalText(bytes)
    }

    @Test fun overlappingDuplicatesAtToleranceEdgeAndBandBorderMatchPlainStripper() {
        val bytes = saveDocument { doc ->
            val page = PDPage(PDRectangle(0f, 0f, 595f, 842f))
            doc.addPage(page)
            val glyphWidth = PDType1Font.HELVETICA.getStringWidth("A") / 1000f * 10f
            val tol = glyphWidth / 3.0f
            PDPageContentStream(doc, page).use { s ->
                fun drawAt(x: Float, y: Float, size: Float, text: String) {
                    s.beginText()
                    s.setFont(PDType1Font.HELVETICA, size)
                    s.newLineAtOffset(x, y)
                    s.showText(text)
                    s.endText()
                }
                // Exact overlap and sub-tolerance overlap (suppressed)
                drawAt(40f, 780f, 10f, "ExactOverlap 100,00")
                drawAt(40f, 780f, 10f, "ExactOverlap 100,00")
                drawAt(40.3f, 780.2f, 10f, "ExactOverlap 100,00")
                // Right at tolerance edge on X and Y: inside, exact, outside
                drawAt(40f, 750f, 10f, "A")
                drawAt(40f + tol - 0.005f, 750f, 10f, "A")
                drawAt(40f + tol, 750f, 10f, "A")
                drawAt(40f + tol + 0.005f, 750f, 10f, "A")
                drawAt(100f, 750f, 10f, "A")
                drawAt(100f, 750f + tol - 0.005f, 10f, "A")
                drawAt(100f, 750f + tol, 10f, "A")
                drawAt(100f, 750f + tol + 0.005f, 10f, "A")
                // Straddle 16-pt and 32-pt Y-band borders (842 - 16 = 826, 842 - 32 = 810)
                drawAt(40f, 826.1f, 10f, "BandBorder16 42,00")
                drawAt(40.2f, 825.9f, 10f, "BandBorder16 42,00")
                drawAt(40f, 810.05f, 10f, "BandBorder32 84,00")
                drawAt(40.1f, 809.95f, 10f, "BandBorder32 84,00")
                // Huge banner font whose tolerance exceeds a single 16-pt band
                drawAt(40f, 500f, 72f, "W")
                drawAt(45f, 504f, 72f, "W")
                // Synthetic bold by 4-pass double printing
                for ((dx, dy) in listOf(0f to 0f, 0.25f to 0f, 0f to 0.25f, 0.25f to 0.25f)) {
                    drawAt(50f + dx, 650f + dy, 11f, "KONTOAUSZUG 11/2026 Endsaldo +4.321,98 EUR")
                }
            }
        }
        assertIdenticalText(bytes)
    }

    @Test fun zeroAndNegativeWidthsMatchPlainStripper() {
        val bytes = saveDocument { doc ->
            val page = PDPage(PDRectangle(0f, 0f, 595f, 842f))
            doc.addPage(page)
            val customWidthsFont = COSDictionary().apply {
                setName(COSName.TYPE, "Font")
                setName(COSName.SUBTYPE, "Type1")
                setName(COSName.BASE_FONT, "Helvetica")
                setName(COSName.ENCODING, "WinAnsiEncoding")
                setInt(COSName.FIRST_CHAR, 65)
                setInt(COSName.LAST_CHAR, 67)
                setItem(COSName.WIDTHS, COSArray().apply {
                    add(COSInteger.get(0))    // 'A' = zero width
                    add(COSInteger.get(-500)) // 'B' = negative width
                    add(COSInteger.get(600))  // 'C' = normal width
                })
            }
            val helvetica = COSDictionary().apply {
                setName(COSName.TYPE, "Font")
                setName(COSName.SUBTYPE, "Type1")
                setName(COSName.BASE_FONT, "Helvetica")
                setName(COSName.ENCODING, "WinAnsiEncoding")
            }
            val fonts = COSDictionary().apply {
                setItem(COSName.getPDFName("F1"), helvetica)
                setItem(COSName.getPDFName("F2"), customWidthsFont)
            }
            page.cosObject.setItem(COSName.RESOURCES, COSDictionary().apply { setItem(COSName.FONT, fonts) })
            setRawPageContent(
                page,
                """
                BT
                /F1 10 Tf 40 780 Td (Normal 10,00) Tj
                0 Tz 0 -16 Td (ZeroScale) Tj 100 Tz
                0 Tf 0 -16 Td (ZeroSize) Tj
                -100 Tz 10 Tf 120 -16 Td (NegScale) Tj 100 Tz
                -10 Tf 0 -16 Td (NegSize) Tj
                /F2 10 Tf 40 -20 Td (ABCAABBCC) Tj
                ET
                """.trimIndent()
            )
        }
        assertIdenticalTextOrSameException(bytes)
    }

    @Test fun nanAndInfinitePositionsMatchPlainStripper() {
        val infPdf = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            setHelveticaResource(page)
            setRawPageContent(
                page,
                """
                q
                1e38 0 0 1e38 1e38 1e38 cm
                BT /F1 10 Tf 10 10 Td (InfPos) Tj ET
                Q
                BT /F1 10 Tf 40 720 Td (AfterInf 12,34) Tj ET
                """.trimIndent()
            )
        }
        assertIdenticalTextOrSameException(infPdf)

        val nanPdf = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            setHelveticaResource(page)
            setRawPageContent(
                page,
                """
                q
                1e38 0 0 1e38 1e38 1e38 cm
                1e10 0 0 1e10 -1e38 -1e38 cm
                BT /F1 10 Tf 0 0 Td (NaNPos) Tj ET
                Q
                BT /F1 10 Tf 40 700 Td (AfterNaN 56,78) Tj ET
                """.trimIndent()
            )
        }
        assertIdenticalTextOrSameException(nanPdf)
    }

    @Test fun multiCharacterUnicodeAndDiacriticsMatchPlainStripper() {
        // 1. Custom /ToUnicode CMap mapping single glyph codes to multi-char strings & empty string
        val cmapPdf = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val cmapData = """
                /CIDInit /ProcSet findresource begin
                12 dict begin
                begincmap
                /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                /CMapName /TestMultiChar def
                /CMapType 2 def
                1 begincodespacerange
                <01> <05>
                endcodespacerange
                5 beginbfchar
                <01> <00660069>
                <02> <006600660069>
                <03> <004500550052>
                <04> <00610308>
                <05> <>
                endbfchar
                endcmap
                CMapName currentdict /CMap defineresource pop
                end
                end
            """.trimIndent().toByteArray(Charsets.US_ASCII)
            val cmapStream = COSStream().apply { createOutputStream().use { it.write(cmapData) } }
            val fontDict = COSDictionary().apply {
                setName(COSName.TYPE, "Font")
                setName(COSName.SUBTYPE, "Type1")
                setName(COSName.BASE_FONT, "Helvetica")
                setInt(COSName.FIRST_CHAR, 1)
                setInt(COSName.LAST_CHAR, 5)
                setItem(COSName.WIDTHS, COSArray().apply { repeat(5) { add(COSInteger.get(600)) } })
                setItem(COSName.TO_UNICODE, cmapStream)
            }
            page.cosObject.setItem(
                COSName.RESOURCES,
                COSDictionary().apply { setItem(COSName.FONT, COSDictionary().apply { setItem(COSName.getPDFName("F1"), fontDict) }) }
            )
            setRawPageContent(
                page,
                """
                BT
                /F1 10 Tf
                40 760 Td <0102030405> Tj
                0.2 0.1 Td <01020304> Tj
                ET
                """.trimIndent()
            )
        }
        assertIdenticalText(cmapPdf)

        // 2. Embedded TTF umlauts, ligatures, NBSP, and separate overlaid diacritic
        val utfPdf = saveDocument { doc ->
            val (font, _) = loadEmbeddedTestFont(doc)
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { s ->
                s.beginText()
                s.setFont(font, 10f)
                s.setLeading(16f)
                s.newLineAtOffset(40f, 780f)
                s.showText("Umlaute: ÄÖÜäöüß Euro € Gedankenstrich – NBSP\u00a0Test")
                s.newLine()
                val ligatures = listOf("\uFB00", "\uFB01", "\uFB02", "\uFB03").filter {
                    runCatching { font.encode(it) }.isSuccess
                }.joinToString(" ")
                if (ligatures.isNotEmpty()) {
                    s.showText("Ligaturen: $ligatures")
                    s.newLine()
                }
                s.endText()

                s.beginText()
                s.setFont(PDType1Font.HELVETICA, 12f)
                s.newLineAtOffset(40f, 720f)
                s.showText("a")
                s.newLineAtOffset(0.5f, 0f)
                s.showText("\u00A8")
                s.endText()
            }
        }
        assertIdenticalText(utfPdf)
    }

    @Test fun missingToUnicodeSimpleAndCompositeFontsMatchPlainStripper() {
        // 1. Simple Type1 font with no /ToUnicode stream
        val simpleBytes = buildRawType1Pdf(listOf(listOf("SimpleFont 01.11.2026 123,45 €")))
        assertIdenticalText(simpleBytes)

        // 2. Embedded Type0 font with /ToUnicode removed
        val compositeBytes = saveDocument { doc ->
            val (font, _) = loadEmbeddedTestFont(doc)
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { s ->
                s.beginText()
                s.setFont(font, 10f)
                s.newLineAtOffset(40f, 760f)
                s.showText("Composite ohne ToUnicode 123,45")
                s.endText()
            }
            font.cosObject.removeItem(COSName.TO_UNICODE)
        }
        assertIdenticalText(compositeBytes)

        // 3. Raw composite Type0 font with Identity-H and no font program / ToUnicode
        val rawNoUnicodePdf = buildRawCompositeMissingToUnicodePdf()
        assertIdenticalText(rawNoUnicodePdf)
    }

    @Test fun encryptedPdfsMatchPlainStripperAndLockedFailsAsBefore() {
        // 1. Owner-password-only AES-256 encrypted statement PDF (empty user password): opens & matches identically
        val ownerOnlyBytes = saveDocument { doc ->
            val (font, _) = loadEmbeddedTestFont(doc)
            for (lines in generateTradeRepublicPages(1)) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { s ->
                    s.beginText()
                    s.setFont(font, 9f)
                    s.setLeading(12f)
                    s.newLineAtOffset(24f, 812f)
                    lines.forEachIndexed { idx, line ->
                        if (idx > 0) s.newLine()
                        val safe = if (font is PDType1Font) line.replace('\u00a0', ' ').replace('–', '-') else line
                        s.showText(safe)
                    }
                    s.endText()
                }
            }
            doc.protect(StandardProtectionPolicy("owner-secret", "", AccessPermission()).apply {
                encryptionKeyLength = 256
                isPreferAES = true
            })
        }
        assertIdenticalTextAndStatement(ownerOnlyBytes, expectedCount = 25)

        // 2. User-password-protected PDF fails with InvalidPasswordException as before
        val userLockedBytes = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { s ->
                s.beginText()
                s.setFont(PDType1Font.HELVETICA, 10f)
                s.newLineAtOffset(40f, 760f)
                s.showText("TRADE REPUBLIC BANK GMBH")
                s.endText()
            }
            doc.protect(StandardProtectionPolicy("owner-pw", "user-pw", AccessPermission()).apply {
                encryptionKeyLength = 256
                isPreferAES = true
            })
        }
        try {
            parseBankStatementPdf(ByteArrayInputStream(userLockedBytes), context)
            fail("Expected user-password protected PDF to fail")
        } catch (_: InvalidPasswordException) {
            // expected
        }
    }

    @Test fun brokenPagesMatchPlainStripperBehavior() {
        // 1. Damaged non-PDF bytes fail as before
        for (bad in listOf("%PDF-1.4\ntruncated garbage", "not a pdf at all", "")) {
            try {
                parseBankStatementPdf(ByteArrayInputStream(bad.toByteArray()), context)
                fail("Expected damaged PDF to fail: $bad")
            } catch (_: Exception) {
                // expected
            }
        }

        // 2. Page with corrupt FlateDecode stream: both strippers fail identically
        val corruptStreamPdf = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            setHelveticaResource(page)
            val badStream = COSStream().apply {
                setItem(COSName.FILTER, COSName.FLATE_DECODE)
                createRawOutputStream().use { it.write(byteArrayOf(0x78, 0x01, 0xFF.toByte(), 0x00, 0x12)) }
            }
            page.cosObject.setItem(COSName.CONTENTS, badStream)
        }
        assertIdenticalTextOrSameException(corruptStreamPdf)

        // 3. Page with unknown operators + malformed /MediaBox + missing /MediaBox + empty /Contents array
        val weirdPagesPdf = saveDocument { doc ->
            // Unknown operators mixed with valid text
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            setHelveticaResource(p1)
            setRawPageContent(p1, "BT /F1 10 Tf 40 760 Td (BeforeUnknown) Tj ET\n1 2 3 BOGUS_OP\nBT /F1 10 Tf 40 740 Td (AfterUnknown) Tj ET\n")

            // Missing /MediaBox (falls back to Letter)
            val p2 = PDPage()
            p2.cosObject.removeItem(COSName.MEDIA_BOX)
            doc.addPage(p2)
            setHelveticaResource(p2)
            setRawPageContent(p2, "BT /F1 10 Tf 40 700 Td (MissingMediaBox) Tj ET\n")

            // Malformed /MediaBox with short / non-numeric array
            val p3 = PDPage()
            p3.cosObject.setItem(COSName.MEDIA_BOX, COSArray().apply {
                add(COSInteger.get(100))
                add(COSName.getPDFName("NotANumber"))
            })
            doc.addPage(p3)
            setHelveticaResource(p3)
            setRawPageContent(p3, "BT /F1 10 Tf 20 50 Td (ShortMediaBox) Tj ET\n")

            // Empty /Contents array and null entry
            val p4 = PDPage(PDRectangle.A4)
            p4.cosObject.setItem(COSName.CONTENTS, COSArray().apply { add(COSNull.NULL) })
            doc.addPage(p4)
        }
        assertIdenticalTextOrSameException(weirdPagesPdf)
    }

    @Test fun threadBeadsMatchPlainStripper() {
        val bytes = saveDocument { doc ->
            for (useShiftedCropBox in listOf(false, true)) {
                val page = PDPage(PDRectangle(0f, 0f, 595f, 842f))
                if (useShiftedCropBox) {
                    page.cropBox = PDRectangle(20f, 30f, 555f, 780f)
                }
                doc.addPage(page)

                // Draw right column first in stream, left column second; thread beads put left column first
                PDPageContentStream(doc, page).use { s ->
                    s.beginText()
                    s.setFont(PDType1Font.HELVETICA, 10f)
                    s.newLineAtOffset(330f, 740f)
                    s.showText("RightColumnLine1 200,00")
                    s.newLineAtOffset(0f, -18f)
                    s.showText("RightColumnLine2 300,00")
                    s.endText()

                    s.beginText()
                    s.setFont(PDType1Font.HELVETICA, 10f)
                    s.newLineAtOffset(50f, 740f)
                    s.showText("LeftColumnLine1 100,00")
                    s.newLineAtOffset(0f, -18f)
                    s.showText("LeftColumnLine2 150,00")
                    s.endText()

                    // Text outside both beads
                    s.beginText()
                    s.setFont(PDType1Font.HELVETICA, 10f)
                    s.newLineAtOffset(50f, 100f)
                    s.showText("FooterOutsideBeads")
                    s.endText()
                }

                val leftBead = PDThreadBead().apply { rectangle = PDRectangle(30f, 650f, 250f, 130f) }
                val rightBead = PDThreadBead().apply { rectangle = PDRectangle(310f, 650f, 250f, 130f) }
                val beadsArray = COSArray().apply {
                    add(leftBead.cosObject)
                    add(rightBead.cosObject)
                    add(COSNull.NULL) // exercises PDFTextStripper's null-bead handling for text outside beads
                }
                page.cosObject.setItem(COSName.B, beadsArray)
            }
        }
        val text = PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            val expected = PDFTextStripper().getText(doc)
            val actual = extractBankStatementPdfText(doc)
            assertEquals(expected, actual)
            actual
        }
        // Verify beads were genuinely exercised (left column ordered before right column)
        assertTrue(text.indexOf("LeftColumnLine1") in 0 until text.indexOf("RightColumnLine1"))
    }

    @Test fun emptyPagesAndEmptyTextBlocksMatchPlainStripper() {
        val allEmpty = saveDocument { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.addPage(PDPage(PDRectangle.A4))
        }
        assertIdenticalText(allEmpty)

        val interleaved = saveDocument { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p2)
            PDPageContentStream(doc, p2).use { s ->
                s.beginText()
                s.endText()
            }
            val p3 = PDPage(PDRectangle.A4)
            doc.addPage(p3)
            PDPageContentStream(doc, p3).use { s ->
                s.beginText()
                s.setFont(PDType1Font.HELVETICA, 10f)
                s.newLineAtOffset(40f, 760f)
                s.showText("Nur Seite 3 hat Text")
                s.endText()
            }
            doc.addPage(PDPage(PDRectangle.A4))
        }
        assertIdenticalText(interleaved)
    }

    @Test fun differentFontSizesAndSuperscriptMatchPlainStripper() {
        val bytes = saveDocument { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { s ->
                s.beginText()
                s.setFont(PDType1Font.HELVETICA_BOLD, 24f)
                s.newLineAtOffset(40f, 780f)
                s.showText("Finanzreport 2026")
                s.setFont(PDType1Font.HELVETICA, 9f)
                s.newLineAtOffset(0f, -26f)
                s.showText("Betrag: ")
                s.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                s.showText("1.234,56")
                s.setFont(PDType1Font.HELVETICA, 6f)
                s.showText(" EUR")
                s.endText()

                s.beginText()
                s.setFont(PDType1Font.HELVETICA, 10f)
                s.newLineAtOffset(40f, 700f)
                s.showText("Endsaldo 987,65 EUR")
                s.setTextRise(3.5f)
                s.setFont(PDType1Font.HELVETICA, 6f)
                s.showText("1")
                s.setTextRise(-2f)
                s.showText("a")
                s.setTextRise(0f)
                s.endText()

                s.beginText()
                s.setFont(PDType1Font.HELVETICA, 10f)
                s.newLineAtOffset(40f, 670f)
                s.showText("Hinweis")
                s.newLineAtOffset(40f, 3f)
                s.setFont(PDType1Font.HELVETICA, 6f)
                s.showText("2")
                s.endText()
            }
        }
        assertIdenticalText(bytes)
    }

    @Test fun fixedSeedRandomizedLayoutsMatchPlainStripper() {
        val rng = Random(20261225L)
        val bytes = saveDocument { doc ->
            val (ttfFont, _) = loadEmbeddedTestFont(doc)
            val stdFonts = listOf(PDType1Font.HELVETICA, PDType1Font.HELVETICA_BOLD, PDType1Font.COURIER)
            val words = listOf("Überweisung", "Kartenzahlung", "150,00", "€", "ÄÖÜäöüß", "Musterfirma", "IBAN", "DE89", "Saldo", "1.234,56")
            repeat(12) { pageIdx ->
                val page = PDPage(PDRectangle(0f, 0f, 595f, 842f))
                page.rotation = listOf(0, 90, 180, 270)[pageIdx % 4]
                if (pageIdx % 3 == 0) page.cropBox = PDRectangle(15f, 20f, 560f, 800f)
                doc.addPage(page)
                if (pageIdx % 5 == 4) return@repeat
                PDPageContentStream(doc, page).use { s ->
                    var y = 780f
                    repeat(18) {
                        val useTtf = rng.nextBoolean()
                        val font: PDFont = if (useTtf) ttfFont else stdFonts[rng.nextInt(stdFonts.size)]
                        val size = floatArrayOf(6.5f, 8f, 9f, 11f, 14f, 18f)[rng.nextInt(6)]
                        val x = 24f + rng.nextInt(40)
                        val line = List(3 + rng.nextInt(5)) { words[rng.nextInt(words.size)] }.joinToString(" ")
                        val safe = if (font is PDType1Font) line.replace("€", "EUR") else line
                        s.beginText()
                        s.setFont(font, size)
                        s.newLineAtOffset(x, y)
                        s.showText(safe)
                        s.endText()
                        if (rng.nextInt(4) == 0) {
                            s.beginText()
                            s.setFont(font, size)
                            s.newLineAtOffset(x + 0.2f, y + 0.15f)
                            s.showText(safe)
                            s.endText()
                        }
                        y -= size * 1.6f + rng.nextFloat() * 4f
                    }
                }
            }
        }
        assertIdenticalText(bytes)
    }

    // ---- Assertions ----

    private fun assertIdenticalText(pdfBytes: ByteArray) {
        val expected = PDDocument.load(ByteArrayInputStream(pdfBytes)).use { doc ->
            PDFTextStripper().getText(doc)
        }
        val actual = PDDocument.load(ByteArrayInputStream(pdfBytes)).use(::extractBankStatementPdfText)
        assertEquals(expected, actual)
    }

    private fun assertIdenticalTextOrSameException(pdfBytes: ByteArray) {
        val expected = runCatching {
            PDDocument.load(ByteArrayInputStream(pdfBytes)).use { doc -> PDFTextStripper().getText(doc) }
        }
        val actual = runCatching {
            PDDocument.load(ByteArrayInputStream(pdfBytes)).use(::extractBankStatementPdfText)
        }
        if (expected.isSuccess) {
            assertTrue("Expected success but threw ${actual.exceptionOrNull()}", actual.isSuccess)
            assertEquals(expected.getOrThrow(), actual.getOrThrow())
        } else {
            assertTrue("Expected exception ${expected.exceptionOrNull()} but succeeded", actual.isFailure)
            assertEquals(expected.exceptionOrNull()!!::class.java, actual.exceptionOrNull()!!::class.java)
        }
    }

    private fun assertIdenticalTextAndStatement(pdfBytes: ByteArray, expectedCount: Int) {
        val expectedText = PDDocument.load(ByteArrayInputStream(pdfBytes)).use { doc ->
            PDFTextStripper().getText(doc)
        }
        val actualText = PDDocument.load(ByteArrayInputStream(pdfBytes)).use(::extractBankStatementPdfText)
        assertEquals(expectedText, actualText)

        val expectedParsed = parseBankStatementText(expectedText)
        val actualParsed = parseBankStatementPdf(ByteArrayInputStream(pdfBytes), context)
        assertEquals(expectedCount, actualParsed.transactions.size)
        assertEquals(expectedParsed.accountIbans, actualParsed.accountIbans)
        assertEquals(expectedParsed.transactions, actualParsed.transactions)
        assertTrue(actualParsed.transactions.all { it.id.length == 64 })
    }

    // ---- PDF Fixture Builders (invented data only) ----

    private fun setHelveticaResource(page: PDPage) {
        val helvetica = COSDictionary().apply {
            setName(COSName.TYPE, "Font")
            setName(COSName.SUBTYPE, "Type1")
            setName(COSName.BASE_FONT, "Helvetica")
            setName(COSName.ENCODING, "WinAnsiEncoding")
        }
        page.cosObject.setItem(
            COSName.RESOURCES,
            COSDictionary().apply { setItem(COSName.FONT, COSDictionary().apply { setItem(COSName.getPDFName("F1"), helvetica) }) }
        )
    }

    private fun setRawPageContent(page: PDPage, commands: String) {
        val stream = COSStream().apply {
            createOutputStream().use { it.write(commands.toByteArray(Charsets.US_ASCII)) }
        }
        page.cosObject.setItem(COSName.CONTENTS, stream)
    }

    private fun saveDocument(build: (PDDocument) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            build(doc)
            doc.save(out)
        }
        return out.toByteArray()
    }

    private fun loadEmbeddedTestFont(doc: PDDocument): Pair<PDFont, String> {
        val dir = File("/system/fonts")
        val preferred = listOf("RobotoStatic-Regular.ttf", "DroidSans.ttf", "NotoSans-Regular.ttf", "Roboto-Regular.ttf")
        val candidates = preferred.map { File(dir, it) }.filter(File::isFile) +
            dir.listFiles().orEmpty().filter { f ->
                f.isFile && f.name.endsWith(".ttf", true) &&
                    !f.name.contains("Emoji", true) && !f.name.contains("Color", true) && f.name !in preferred
            }.sortedBy(File::getName)
        for (f in candidates) {
            val loaded = runCatching {
                val font = PDType0Font.load(doc, f)
                font.encode("€–ÄÖÜäöüß0123456789.,+-/")
                font
            }.getOrNull()
            if (loaded != null) return loaded to f.name
        }
        return PDType1Font.HELVETICA to "Helvetica-fallback"
    }

    private fun buildEmbeddedTtfPdf(pages: List<List<String>>, tallPage: Boolean = false): ByteArray =
        saveDocument { doc ->
            val (font, _) = loadEmbeddedTestFont(doc)
            for (lines in pages) {
                val fontSize = if (tallPage && lines.size > 100) 4f else 9f
                val leading = if (tallPage && lines.size > 100) 5f else 12f
                val height = if (tallPage) minOf(14_000f, maxOf(842f, lines.size * leading + 80f)) else 842f
                val page = PDPage(PDRectangle(595f, height))
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    stream.beginText()
                    stream.setFont(font, fontSize)
                    stream.setLeading(leading)
                    stream.newLineAtOffset(24f, height - 30f)
                    lines.forEachIndexed { idx, line ->
                        if (idx > 0) stream.newLine()
                        val safe = if (font is PDType1Font) line.replace('\u00a0', ' ').replace('–', '-') else line
                        stream.showText(safe)
                    }
                    stream.endText()
                }
            }
        }

    private fun deMoney(cents: Long, signed: Boolean = false): String {
        val sign = when { cents < 0 -> "-"; signed -> "+"; else -> "" }
        val absCents = abs(cents)
        val euros = (absCents / 100).toString().reversed().chunked(3).joinToString(".").reversed()
        val rem = (absCents % 100).toString().padStart(2, '0')
        return "$sign$euros,$rem"
    }

    private fun generateTradeRepublicPages(pageCount: Int): List<List<String>> {
        val opening = 100_000L
        var balance = opening
        var totalIn = 0L
        var totalOut = 0L
        var idx = 0
        val txPerPage = List(pageCount) {
            List(25) {
                idx++
                val incoming = idx % 2 == 1
                val amt = if (incoming) 15_000L + (idx % 9) * 100L else -(12_000L + (idx % 7) * 100L)
                if (amt > 0) totalIn += amt else totalOut += abs(amt)
                balance += amt
                val day = "%02d".format(Locale.US, ((idx - 1) % 28) + 1)
                if (incoming) "$day Nov. 2026 Überweisung Incoming transfer from Musterkunde $idx ${deMoney(amt)}\u00a0€ ${deMoney(balance)}\u00a0€"
                else "$day Nov. 2026 Kartenzahlung Einkauf Markt $idx ${deMoney(abs(amt))}\u00a0€ ${deMoney(balance)}\u00a0€"
            }
        }
        return txPerPage.mapIndexed { pIdx, rows ->
            val p = pIdx + 1
            buildList {
                if (p == 1) {
                    add("TRADE REPUBLIC BANK GMBH   MUSTERSTRASSE 1 10119 BERLIN")
                    add("DATUM 01 Nov. 2026 - 30 Nov. 2026")
                    add("IBAN DE02120300000000202051")
                    add("BIC TESTDEBBXXX")
                    add("KONTOÜBERSICHT")
                    add("PRODUKT ANFANGSSALDO ZAHLUNGSEINGANG ZAHLUNGSAUSGANG ENDSALDO")
                    add("Cashkonto ${deMoney(opening)} € ${deMoney(totalIn)} € ${deMoney(totalOut)} € ${deMoney(balance)} €")
                    add("UMSATZÜBERSICHT")
                }
                add("DATUM TYP BESCHREIBUNG ZAHLUNGSEINGANG ZAHLUNGSAUSGANG SALDO")
                addAll(rows)
                add("TRADE REPUBLIC BANK GMBH  MUSTERSTRASSE 1 10119 BERLIN")
                add("Erstellt am 2026-12-01 Seite $p von $pageCount")
                if (p == pageCount) add("BARMITTELÜBERSICHT")
            }
        }
    }

    private fun generateComdirectPages(pageCount: Int): List<List<String>> {
        var balance = 100_000L
        var idx = 0
        val blocks = List(pageCount) {
            buildList {
                repeat(12) {
                    idx++
                    val incoming = idx % 2 == 1
                    val amt = if (incoming) 15_000L + (idx % 9) * 100L else -(12_000L + (idx % 7) * 100L)
                    balance += amt
                    val day = "%02d".format(Locale.US, ((idx - 1) % 28) + 1)
                    add("$day.11.2026"); add("$day.11.2026")
                    add(if (incoming) "Übertrag / Überweisung" else "Lastschrift / Belastung")
                    add("AB1C23DE4FGH"); add("%04dIJ/%d".format(Locale.US, idx % 10000, idx))
                    add("Musterpartner $idx GmbH"); add("DE75512108001245126199"); add("TESTDEFFXXX")
                    add("Rechnung $idx"); add(deMoney(amt, signed = true))
                }
            }
        }
        val closing = deMoney(balance, signed = true)
        return blocks.mapIndexed { pIdx, pageBlocks ->
            val p = pIdx + 1
            buildList {
                add("Finanzreport Nr. 12 per 30.11.2026 - Seite $p")
                add("Kundennummer 1234567")
                if (p == 1) {
                    add("comdirect – eine Marke der Commerzbank AG")
                    add("25449 Quickborn")
                    add("Girokonto DE89 3704 0044 0532 0130 00 $closing")
                    add("Girokonto Dispositionskredit 0 EUR")
                    add("Buchungstag"); add("Valuta"); add("Vorgang"); add("Referenz")
                    add("Auftraggeber/Empfänger"); add("IBAN/BIC"); add("Buchungstext Ausgang"); add("Eingang")
                    add("Alter Saldo 31.10.2026 +1.000,00")
                }
                addAll(pageBlocks)
                if (p == pageCount) add("Neuer Saldo 30.11.2026 $closing")
            }
        }
    }

    private fun generateC24Pages(pageCount: Int): List<List<String>> {
        val opening = 100_000L
        var balance = opening
        var idx = 0
        val rows = List(pageCount) {
            buildList {
                repeat(15) {
                    idx++
                    val incoming = idx % 2 == 1
                    val amt = if (incoming) 15_000L + (idx % 9) * 100L else -(12_000L + (idx % 7) * 100L)
                    balance += amt
                    val day = "%02d".format(Locale.US, ((idx - 1) % 28) + 1)
                    add("$day.11. $day.11. ${if (incoming) "Überweisung" else "Kartenzahlung"}")
                    add("Musterpartner $idx GmbH")
                    add("${deMoney(amt, signed = true)} €")
                }
            }
        }
        return rows.mapIndexed { pIdx, pageRows ->
            val p = pIdx + 1
            buildList {
                if (p == 1) {
                    add("C24 Bank GmbH"); add("C24 Smartkonto"); add("Girokonto")
                    add("IBAN: DE89 3704 0044 0532 0130 00"); add("BIC: TESTDEFFXXX")
                    add("Kontoauszug 11/2026"); add("Transaktionsübersicht")
                }
                add("Buchung Valuta Transaktionsinformation Betrag")
                addAll(pageRows)
                if (p == pageCount) {
                    add("Zusammenfassung")
                    add("Startsaldo ${deMoney(opening)} €")
                    add("Endsaldo ${deMoney(balance)} €")
                }
                add("C24 Bank GmbH Seite $p von $pageCount")
            }
        }
    }

    private fun toWinAnsiLiteral(text: String): ByteArray {
        val out = ByteArrayOutputStream(text.length + 16)
        out.write('('.code)
        for (ch in text) {
            val b = when (ch) {
                '€' -> 0x80; '–' -> 0x96; '\u00a0' -> 0xA0
                else -> if (ch.code <= 0xFF) ch.code else '?'.code
            }
            if (b == '('.code || b == ')'.code || b == '\\'.code) out.write('\\'.code)
            out.write(b)
        }
        out.write(')'.code)
        return out.toByteArray()
    }

    private fun buildTextStreamBytes(lines: List<String>): ByteArray {
        val raw = ByteArrayOutputStream()
        raw.write("BT\n/F1 9 Tf\n24 800 Td\n14 TL\n".toByteArray(Charsets.US_ASCII))
        lines.forEachIndexed { idx, line ->
            if (idx > 0) raw.write("T*\n".toByteArray(Charsets.US_ASCII))
            raw.write(toWinAnsiLiteral(line))
            raw.write(" Tj\n".toByteArray(Charsets.US_ASCII))
        }
        raw.write("ET\n".toByteArray(Charsets.US_ASCII))
        return ByteArrayOutputStream().also { baos -> DeflaterOutputStream(baos).use { it.write(raw.toByteArray()) } }.toByteArray()
    }

    private fun buildRawType1Pdf(pages: List<List<String>>): ByteArray {
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Long>()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        writeAscii("%PDF-1.4\n")
        val n = pages.size
        val pageStart = 4
        val streamStart = 4 + n
        val totalObjs = 3 + 2 * n
        val kids = (0 until n).joinToString(" ") { "${pageStart + it} 0 R" }
        fun beginObj(id: Int) { offsets += out.size().toLong(); writeAscii("$id 0 obj\n") }
        beginObj(1); writeAscii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        beginObj(2); writeAscii("<< /Type /Pages /Count $n /Kids [ $kids ] >>\nendobj\n")
        beginObj(3); writeAscii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")
        for (i in 0 until n) {
            beginObj(pageStart + i)
            writeAscii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents ${streamStart + i} 0 R >>\nendobj\n")
        }
        for (i in 0 until n) {
            val comp = buildTextStreamBytes(pages[i])
            beginObj(streamStart + i)
            writeAscii("<< /Length ${comp.size} /Filter /FlateDecode >>\nstream\n")
            out.write(comp)
            writeAscii("\nendstream\nendobj\n")
        }
        val xrefPos = out.size()
        writeAscii("xref\n0 ${totalObjs + 1}\n0000000000 65535 f \n")
        for (off in offsets) writeAscii("%010d 00000 n \n".format(Locale.US, off))
        writeAscii("trailer\n<< /Size ${totalObjs + 1} /Root 1 0 R >>\nstartxref\n$xrefPos\n%%EOF\n")
        return out.toByteArray()
    }

    private fun buildCompressedObjStmPdf(pages: List<List<String>>): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf('%'.code.toByte(), 'P'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte(), '-'.code.toByte(), '1'.code.toByte(), '.'.code.toByte(), '5'.code.toByte(), '\n'.code.toByte(), '%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
        val n = pages.size
        val streamStart = 4 + n
        val nonStreamDefs = mutableListOf<Pair<Int, String>>()
        val kids = (0 until n).joinToString(" ") { "${4 + it} 0 R" }
        nonStreamDefs += 1 to "<< /Type /Catalog /Pages 2 0 R >>"
        nonStreamDefs += 2 to "<< /Type /Pages /Count $n /Kids [ $kids ] >>"
        nonStreamDefs += 3 to "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
        for (i in 0 until n) {
            nonStreamDefs += (4 + i) to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents ${streamStart + i} 0 R >>"
        }
        val xref = HashMap<Int, Triple<Int, Int, Int>>()
        for (i in 0 until n) {
            val id = streamStart + i
            xref[id] = Triple(1, out.size(), 0)
            val comp = buildTextStreamBytes(pages[i])
            writeAscii("$id 0 obj\n<< /Length ${comp.size} /Filter /FlateDecode >>\nstream\n")
            out.write(comp)
            writeAscii("\nendstream\nendobj\n")
        }
        var nextObjId = streamStart + n
        for (chunk in nonStreamDefs.chunked(50)) {
            val objStmId = nextObjId++
            val header = StringBuilder()
            val body = ByteArrayOutputStream()
            chunk.forEachIndexed { idxInStm, (id, def) ->
                val relOffset = body.size()
                header.append(id).append(' ').append(relOffset).append(' ')
                body.write(def.toByteArray(Charsets.US_ASCII)); body.write('\n'.code)
                xref[id] = Triple(2, objStmId, idxInStm)
            }
            val headerBytes = header.toString().toByteArray(Charsets.US_ASCII)
            val rawStm = ByteArrayOutputStream(headerBytes.size + body.size()).apply { write(headerBytes); write(body.toByteArray()) }.toByteArray()
            val compStm = ByteArrayOutputStream().also { baos -> DeflaterOutputStream(baos).use { it.write(rawStm) } }.toByteArray()
            xref[objStmId] = Triple(1, out.size(), 0)
            writeAscii("$objStmId 0 obj\n<< /Type /ObjStm /N ${chunk.size} /First ${headerBytes.size} /Filter /FlateDecode /Length ${compStm.size} >>\nstream\n")
            out.write(compStm)
            writeAscii("\nendstream\nendobj\n")
        }
        val xrefObjId = nextObjId++
        val xrefOffset = out.size()
        xref[xrefObjId] = Triple(1, xrefOffset, 0)
        val size = xrefObjId + 1
        val xrefData = ByteArrayOutputStream(size * 7)
        fun writeEntry(type: Int, f2: Int, f3: Int) {
            xrefData.write(type)
            xrefData.write((f2 ushr 24) and 0xFF); xrefData.write((f2 ushr 16) and 0xFF); xrefData.write((f2 ushr 8) and 0xFF); xrefData.write(f2 and 0xFF)
            xrefData.write((f3 ushr 8) and 0xFF); xrefData.write(f3 and 0xFF)
        }
        writeEntry(0, 0, 65535)
        for (id in 1 until size) {
            val (t, f2, f3) = xref.getValue(id)
            writeEntry(t, f2, f3)
        }
        val rawXref = xrefData.toByteArray()
        writeAscii("$xrefObjId 0 obj\n<< /Type /XRef /Size $size /Root 1 0 R /W [1 4 2] /Length ${rawXref.size} >>\nstream\n")
        out.write(rawXref)
        writeAscii("\nendstream\nendobj\nstartxref\n$xrefOffset\n%%EOF\n")
        return out.toByteArray()
    }

    private fun buildRawCompositeMissingToUnicodePdf(): ByteArray = saveDocument { doc ->
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        val cidFont = COSDictionary().apply {
            setName(COSName.TYPE, "Font")
            setName(COSName.SUBTYPE, "CIDFontType0")
            setName(COSName.BASE_FONT, "MissingUniFont")
            setItem(COSName.CIDSYSTEMINFO, COSDictionary().apply {
                setString(COSName.REGISTRY, "Adobe")
                setString(COSName.ORDERING, "Identity")
                setInt(COSName.SUPPLEMENT, 0)
            })
            setInt(COSName.DW, 600)
        }
        val type0 = COSDictionary().apply {
            setName(COSName.TYPE, "Font")
            setName(COSName.SUBTYPE, "Type0")
            setName(COSName.BASE_FONT, "MissingUniFont")
            setName(COSName.ENCODING, "Identity-H")
            setItem(COSName.DESCENDANT_FONTS, COSArray().apply { add(cidFont) })
        }
        val fonts = COSDictionary().apply { setItem(COSName.getPDFName("F0"), type0) }
        page.cosObject.setItem(COSName.RESOURCES, COSDictionary().apply { setItem(COSName.FONT, fonts) })
        setRawPageContent(page, "BT\n/F0 10 Tf\n40 760 Td\n<00410042> Tj\nET\n")
    }
}

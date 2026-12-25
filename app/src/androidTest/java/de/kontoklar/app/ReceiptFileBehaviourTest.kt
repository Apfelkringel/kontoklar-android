package de.kontoklar.app

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Random
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Verifies encrypted receipt behaviour against the device's real AndroidKeyStore across API 26, 29 and 35.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptFileBehaviourTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val createdFiles = mutableListOf<File>()

    @After fun tearDown() {
        createdFiles.forEach(File::delete)
        cleanupReceiptWorkingCopies(context)
    }

    @Test fun roundTripWithRealKeyAcrossBorderSizesAndSeveralMegabytes() {
        val random = Random(20261225L)
        val sizes = listOf(
            0, 1,
            15, 16, 17,
            511, 512, 513,
            32_767, 32_768, 32_769,
            65_535, 65_536, 65_537,
            131_055, 131_056, 131_071, 131_072, 131_073,
            3_000_000
        )
        for (size in sizes) {
            val clear = ByteArray(size).also(random::nextBytes)
            if (clear.isNotEmpty()) clear[0] = 0xFF.toByte()

            val source = File.createTempFile("receipt-beh-", ".jpg", context.cacheDir).also(createdFiles::add)
            source.writeBytes(clear)

            val encUri = if (size == 1 || size == 32_769) {
                encryptReceipt(context, Uri.fromFile(source))
            } else {
                encryptReceiptFile(context, source, "jpg")
            }
            val stored = File(context.filesDir, "receipts/${encUri.lastPathSegment}").also(createdFiles::add)
            assertEquals("stored size for $size", 12L + size + 16L, stored.length())

            // Full read via openReceiptInputStream
            val fromStream = openReceiptInputStream(context, encUri)!!.use { it.readBytes() }
            assertArrayEquals("openReceiptInputStream $size", clear, fromStream)

            // Single-byte and odd-sized buffer reads on smaller files
            if (size <= 1_024) {
                val byteByByte = ByteArrayOutputStream(size)
                openReceiptInputStream(context, encUri)!!.use { stream ->
                    while (true) {
                        val b = stream.read()
                        if (b < 0) break
                        byteByByte.write(b)
                    }
                }
                assertArrayEquals("single-byte read $size", clear, byteByByte.toByteArray())
            }

            // Full open via decryptedReceiptForViewing
            val previewUri = decryptedReceiptForViewing(context, encUri)
            val previewFile = File(File(context.cacheDir, "receipt-previews"), previewUri.lastPathSegment!!).also(createdFiles::add)
            assertArrayEquals("decryptedReceiptForViewing $size", clear, previewFile.readBytes())
            previewFile.delete()

            // Direct ReceiptFileCodec.decrypt
            val directOut = ByteArrayOutputStream(size)
            stored.inputStream().use { ReceiptFileCodec.decrypt(it, directOut, LocalDataEncryptionKey.key()) }
            assertArrayEquals("ReceiptFileCodec.decrypt $size", clear, directOut.toByteArray())

            source.delete()
            stored.delete()
        }
    }

    @Test fun oldAndNewCodeOpenEachOthersFiles() {
        val random = Random(424242L)
        val key = LocalDataEncryptionKey.key()
        val receiptsDir = File(context.filesDir, "receipts").apply { mkdirs() }
        val sizes = listOf(0, 1, 16, 512, 32_768, 131_073, 2_097_152)

        for (size in sizes) {
            val clear = ByteArray(size).also(random::nextBytes)

            // 1) Written by old code -> opened by new code
            val oldFile = File(receiptsDir, "receipt-old-${UUID.randomUUID()}.jpg.enc").also(createdFiles::add)
            oldFile.outputStream().use { out -> encryptOld(ByteArrayInputStream(clear), out, key) }
            val oldUri = FileProvider.getUriForFile(context, "${context.packageName}.files", oldFile)

            assertArrayEquals("old->openStream $size", clear, openReceiptInputStream(context, oldUri)!!.use { it.readBytes() })
            val previewUri = decryptedReceiptForViewing(context, oldUri)
            val previewFile = File(File(context.cacheDir, "receipt-previews"), previewUri.lastPathSegment!!).also(createdFiles::add)
            assertArrayEquals("old->viewing $size", clear, previewFile.readBytes())
            previewFile.delete()
            oldFile.delete()

            // 2) Written by new code -> opened by old code
            val source = File.createTempFile("receipt-new-", ".jpg", context.cacheDir).also(createdFiles::add)
            source.writeBytes(clear)
            val newUri = encryptReceiptFile(context, source, "jpg")
            val newFile = File(receiptsDir, newUri.lastPathSegment!!).also(createdFiles::add)
            val restoredByOld = ByteArrayOutputStream(size)
            newFile.inputStream().use { input -> decryptOld(input, restoredByOld, key) }
            assertArrayEquals("new->old $size", clear, restoredByOld.toByteArray())
            source.delete()
            newFile.delete()
        }
    }

    @Test fun damagedShortenedAndChangedFilesFailAndLeaveNoReadableContent() {
        val random = Random(777L)
        val receiptsDir = File(context.filesDir, "receipts").apply { mkdirs() }
        val previewsDir = File(context.cacheDir, "receipt-previews").apply { mkdirs() }

        for (size in listOf(0, 100_000)) {
            val clear = ByteArray(size).also(random::nextBytes)
            val source = File.createTempFile("receipt-dmg-", ".jpg", context.cacheDir).also(createdFiles::add)
            source.writeBytes(clear)
            val validUri = encryptReceiptFile(context, source, "jpg")
            val validFile = File(receiptsDir, validUri.lastPathSegment!!).also(createdFiles::add)
            val validBytes = validFile.readBytes()
            source.delete()
            validFile.delete()

            val mutations = buildList {
                add("iv-byte" to validBytes.withFlipped(0))
                if (size > 0) {
                    add("first-block" to validBytes.withFlipped(12))
                    add("middle" to validBytes.withFlipped(12 + size / 2))
                }
                add("tag-start" to validBytes.withFlipped(validBytes.size - 16))
                add("tag-end" to validBytes.withFlipped(validBytes.lastIndex))
                add("cut-0" to ByteArray(0))
                add("cut-1" to validBytes.copyOf(1))
                add("cut-11" to validBytes.copyOf(11))
                add("cut-12" to validBytes.copyOf(12))
                add("cut-27" to validBytes.copyOf(minOf(27, validBytes.size - 1)))
                if (size > 0) add("cut-half" to validBytes.copyOf(12 + size / 2))
                add("cut-last" to validBytes.copyOf(validBytes.size - 1))
                add("trailing-byte" to (validBytes + byteArrayOf(0x55)))
            }

            for ((label, mutated) in mutations) {
                val damagedFile = File(receiptsDir, "receipt-dmg-${UUID.randomUUID()}.jpg.enc").also(createdFiles::add)
                damagedFile.writeBytes(mutated)
                val damagedUri = FileProvider.getUriForFile(context, "${context.packageName}.files", damagedFile)
                val expectedError: Class<out Throwable> = if (mutated.size < 12) {
                    IllegalArgumentException::class.java
                } else {
                    IOException::class.java
                }

                // 1) ReceiptFileCodec.decrypt fails and writes 0 bytes.
                val codecOut = ByteArrayOutputStream()
                assertThrows("$size/$label codec", expectedError) {
                    ReceiptFileCodec.decrypt(ByteArrayInputStream(mutated), codecOut, LocalDataEncryptionKey.key())
                }
                assertEquals("$size/$label codec leaked bytes", 0, codecOut.size())

                // 2) openReceiptInputStream fails and yields 0 readable bytes.
                val streamOut = ByteArrayOutputStream()
                assertThrows("$size/$label stream", expectedError) {
                    openReceiptInputStream(context, damagedUri)!!.use { input ->
                        val buf = ByteArray(4096)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            streamOut.write(buf, 0, read)
                        }
                    }
                }
                assertEquals("$size/$label stream leaked bytes", 0, streamOut.size())

                // 3) decryptedReceiptForViewing fails and leaves no preview file behind.
                val beforePreviews = previewsDir.listFiles()?.map(File::getName)?.toSet().orEmpty()
                assertThrows("$size/$label viewing", expectedError) {
                    decryptedReceiptForViewing(context, damagedUri)
                }
                val afterPreviews = previewsDir.listFiles()?.map(File::getName)?.toSet().orEmpty()
                assertEquals("$size/$label left preview file", beforePreviews, afterPreviews)

                damagedFile.delete()
            }
        }
    }

    @Test fun openReceiptInputStreamCanBeClosedEarlyWithoutLeakingKeyStoreSlots() {
        val random = Random(9876L)
        val clear = ByteArray(100_000).also(random::nextBytes)
        clear[0] = 0xFE.toByte()
        clear[1] = 0xFF.toByte()
        val source = File.createTempFile("receipt-early-", ".jpg", context.cacheDir).also(createdFiles::add)
        source.writeBytes(clear)
        val encUri = encryptReceiptFile(context, source, "jpg")
        val stored = File(context.filesDir, "receipts/${encUri.lastPathSegment}").also(createdFiles::add)
        source.delete()

        // Closing immediately before reading many times must not exhaust KeyStore operation slots.
        repeat(40) {
            openReceiptInputStream(context, encUri)!!.close()
        }

        // Zero-length read followed by partial read and early close.
        openReceiptInputStream(context, encUri)!!.use { stream ->
            val zeroBuf = ByteArray(16)
            assertEquals(0, stream.read(zeroBuf, 0, 0))
            assertEquals(0xFE, stream.read())
            assertEquals(0xFF, stream.read())
            val slice = ByteArray(32)
            var got = 0
            while (got < slice.size) {
                val read = stream.read(slice, got, slice.size - got)
                assertTrue(read > 0)
                got += read
            }
            assertArrayEquals(clear.copyOfRange(2, 34), slice)
        }

        // Still fully readable afterwards.
        assertArrayEquals(clear, openReceiptInputStream(context, encUri)!!.use { it.readBytes() })
        stored.delete()
    }

    private fun ByteArray.withFlipped(offset: Int): ByteArray = copyOf().also {
        it[offset] = (it[offset].toInt() xor 0x01).toByte()
    }

    private fun encryptOld(input: InputStream, output: OutputStream, key: SecretKey) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        output.write(cipher.iv)
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            cipher.update(buffer, 0, read)?.let(output::write)
        }
        output.write(cipher.doFinal())
    }

    private fun decryptOld(input: InputStream, output: OutputStream, key: SecretKey) {
        val buffered = BufferedInputStream(input)
        val iv = ByteArray(12)
        var offset = 0
        while (offset < iv.size) {
            val read = buffered.read(iv, offset, iv.size - offset)
            require(read > 0)
            offset += read
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        CipherInputStream(buffered, cipher).use { decrypted ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = decrypted.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
        }
    }
}

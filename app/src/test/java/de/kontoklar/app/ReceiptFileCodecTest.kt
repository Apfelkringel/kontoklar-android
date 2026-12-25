package de.kontoklar.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ReceiptFileCodecTest {
    private val key: SecretKey = SecretKeySpec(ByteArray(32) { (it * 7 + 3).toByte() }, "AES")

    @Test fun encryptAndDecryptMatchOldCodeAcrossBorderAndRandomSizes() {
        val random = Random(20261225L)
        val borderSizes = listOf(
            0, 1, 2, 15, 16, 17, 31, 32, 33,
            511, 512, 513, 1_024, 4_096, 8_191, 8_192, 8_193,
            32_767, 32_768, 32_769, 65_535, 65_536, 65_537,
            131_055, 131_056, 131_071, 131_072, 131_073,
            262_144, 1_048_576, 3_145_728
        )
        val randomSizes = List(30) { random.nextInt(150_000) }

        for (size in borderSizes + randomSizes) {
            val clear = ByteArray(size).also(random::nextBytes)
            // Make sure 0xFF appears near the start when non-empty to catch signed-byte EOF bugs.
            if (clear.isNotEmpty()) clear[0] = 0xFF.toByte()

            val newEncrypted = ByteArrayOutputStream()
            ReceiptFileCodec.encrypt(ByteArrayInputStream(clear), newEncrypted, key)
            val newEncBytes = newEncrypted.toByteArray()
            assertEquals("enc length for $size", 12 + size + 16, newEncBytes.size)

            val newRestored = ByteArrayOutputStream()
            ReceiptFileCodec.decrypt(ByteArrayInputStream(newEncBytes), newRestored, key)
            assertArrayEquals("new->new for $size", clear, newRestored.toByteArray())

            // Old ciphertext must decrypt identically with new code.
            val oldEncrypted = ByteArrayOutputStream()
            encryptOld(ByteArrayInputStream(clear), oldEncrypted, key)
            val oldToNew = ByteArrayOutputStream()
            ReceiptFileCodec.decrypt(ByteArrayInputStream(oldEncrypted.toByteArray()), oldToNew, key)
            assertArrayEquals("old->new for $size", clear, oldToNew.toByteArray())

            // New ciphertext must decrypt identically with old code.
            val newToOld = ByteArrayOutputStream()
            decryptOld(ByteArrayInputStream(newEncBytes), newToOld, key)
            assertArrayEquals("new->old for $size", clear, newToOld.toByteArray())
        }
    }

    @Test fun decryptHandlesShortReadingInputStreams() {
        val random = Random(99L)
        val clear = ByteArray(70_000).also(random::nextBytes)
        val encrypted = ByteArrayOutputStream()
        ReceiptFileCodec.encrypt(ShortReadingInputStream(ByteArrayInputStream(clear), maxStep = 7), encrypted, key)

        val restored = ByteArrayOutputStream()
        ReceiptFileCodec.decrypt(ShortReadingInputStream(ByteArrayInputStream(encrypted.toByteArray()), maxStep = 13), restored, key)
        assertArrayEquals(clear, restored.toByteArray())
    }

    @Test fun damagedShortenedAndChangedFilesFailWithoutLeakingBytes() {
        val random = Random(12345L)
        for (size in listOf(0, 1, 16, 1_000, 65_536)) {
            val clear = ByteArray(size).also(random::nextBytes)
            val encrypted = ByteArrayOutputStream().also {
                ReceiptFileCodec.encrypt(ByteArrayInputStream(clear), it, key)
            }.toByteArray()

            val flipOffsets = buildList {
                add("iv-start" to 0)
                add("iv-end" to 11)
                if (size > 0) {
                    add("first-block" to 12)
                    add("middle" to 12 + size / 2)
                }
                add("tag-start" to encrypted.size - 16)
                add("tag-end" to encrypted.lastIndex)
            }
            for ((label, offset) in flipOffsets) {
                val changed = encrypted.copyOf()
                changed[offset] = (changed[offset].toInt() xor 0x01).toByte()
                val out = ByteArrayOutputStream()
                assertThrows("$size/$label", IOException::class.java) {
                    ReceiptFileCodec.decrypt(ByteArrayInputStream(changed), out, key)
                }
                assertEquals("$size/$label leaked bytes", 0, out.size())
            }

            // Truncated IV must fail with IllegalArgumentException.
            for (cut in listOf(0, 1, 11)) {
                val out = ByteArrayOutputStream()
                assertThrows("$size/short-iv-$cut", IllegalArgumentException::class.java) {
                    ReceiptFileCodec.decrypt(ByteArrayInputStream(encrypted.copyOf(cut)), out, key)
                }
                assertEquals("$size/short-iv-$cut leaked bytes", 0, out.size())
            }

            // Truncated ciphertext or tag must fail with IOException and zero leaked bytes.
            val cutLengths = buildList {
                add(12)
                add(13)
                add(encrypted.size - 1)
                if (size > 16) add(12 + size / 2)
            }.distinct()
            for (cut in cutLengths) {
                val out = ByteArrayOutputStream()
                // Desktop Java reports a file without a whole tag differently. ReceiptFileBehaviourTest checks Android's answer.
                val expected = if (cut < 12 + 16) Exception::class.java else IOException::class.java
                assertThrows("$size/cut-$cut", expected) {
                    ReceiptFileCodec.decrypt(ByteArrayInputStream(encrypted.copyOf(cut)), out, key)
                }
                assertEquals("$size/cut-$cut leaked bytes", 0, out.size())
            }

            // Appended trailing byte must also fail authentication.
            val extended = encrypted + byteArrayOf(0x42)
            val out = ByteArrayOutputStream()
            assertThrows("$size/trailing-byte", IOException::class.java) {
                ReceiptFileCodec.decrypt(ByteArrayInputStream(extended), out, key)
            }
            assertEquals("$size/trailing-byte leaked bytes", 0, out.size())
        }
    }

    @Test fun aFailingReadIsReportedAsItIs() {
        val encrypted = ByteArrayOutputStream().also { ReceiptFileCodec.encrypt(ByteArrayInputStream(ByteArray(100_000)), it, key) }.toByteArray()
        val failure = IOException("Speicherkarte entfernt")
        val input = object : InputStream() {
            private val start = ByteArrayInputStream(encrypted, 0, 50_000)
            override fun read(): Int = start.read().also { if (it < 0) throw failure }
            override fun read(b: ByteArray, off: Int, len: Int): Int = start.read(b, off, len).also { if (it < 0) throw failure }
        }
        assertSame(failure, assertThrows(IOException::class.java) { ReceiptFileCodec.decrypted(input, key) })
    }

    @Test fun rejectsPlaintextLargerThanSixtyMegabytes() {
        val overLimit = 60L * 1024 * 1024 + 1
        val stream = ZeroStream(overLimit)
        assertThrows(IllegalArgumentException::class.java) {
            ReceiptFileCodec.encrypt(stream, NullOutputStream(), key)
        }
    }

    /** Plain copy of the original codec before this change. */
    private fun encryptOld(input: InputStream, output: OutputStream, secretKey: SecretKey) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        output.write(cipher.iv)
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            cipher.update(buffer, 0, read)?.let(output::write)
        }
        output.write(cipher.doFinal())
    }

    /** Plain copy of the original CipherInputStream decryption before this change. */
    private fun decryptOld(input: InputStream, output: OutputStream, secretKey: SecretKey) {
        val buffered = BufferedInputStream(input)
        val iv = ByteArray(12)
        var offset = 0
        while (offset < iv.size) {
            val read = buffered.read(iv, offset, iv.size - offset)
            require(read > 0)
            offset += read
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        CipherInputStream(buffered, cipher).use { decrypted ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = decrypted.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
        }
    }

    private class ShortReadingInputStream(private val delegate: InputStream, private val maxStep: Int) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, minOf(len, maxStep))
        override fun close() = delegate.close()
    }

    private class ZeroStream(private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            remaining--
            return 0
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val count = minOf(len.toLong(), remaining).toInt()
            b.fill(0, off, off + count)
            remaining -= count
            return count
        }
    }

    private class NullOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
}

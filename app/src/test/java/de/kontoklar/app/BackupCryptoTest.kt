package de.kontoklar.app

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupCryptoTest {
    private val password = "a-long-test-password"
    private lateinit var scratchDir: File

    @Before fun setUp() {
        scratchDir = Files.createTempDirectory("kontoklar-backup-crypto-test-").toFile()
    }

    @After fun tearDown() {
        scratchDir.deleteRecursively()
    }

    @Test fun encryptedBackupRoundTripsBoundarySizesWithoutNamedScratchFiles() {
        val chunkSizes = intArrayOf(1, 7, 13, 256, 4096)
        for (size in listOf(1, 15, 16, 17, 511, 512, 513, 65_536, 256 * 1024)) {
            val source = ByteArray(size) { ((it * 31 + size) % 251).toByte() }
            val encrypted = encryptBytes(source)
            assertTrue("size=$size", backupHasEncryptionHeader(encrypted.copyOfRange(0, 8)))

            val actual = decryptedBackupInput(ByteArrayInputStream(encrypted), password.toCharArray(), scratchDir, encrypted.size.toLong()).use { stream ->
                assertScratchEmpty("open-$size")
                val out = ByteArrayOutputStream(size)
                val buf = ByteArray(4096)
                var step = 0
                while (true) {
                    val n = stream.read(buf, 0, chunkSizes[step++ % chunkSizes.size])
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            assertArrayEquals("size=$size", source, actual)
            assertScratchEmpty("closed-$size")
        }
    }

    /** Backups have to stay readable in both directions between this version and those up to 0.88.0. */
    @Test fun backupsMatchTheCipherOfOlderVersions() {
        val plain = ByteArray(200_003) { (it * 7 % 253).toByte() }
        fun oldCipher(mode: Int, backup: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), backup.copyOfRange(9, 25), 310_000, 256))
            init(mode, SecretKeySpec(key.encoded, "AES"), GCMParameterSpec(128, backup.copyOfRange(26, 38)))
            updateAAD(backup.copyOf(8))
        }

        val new = encryptBytes(plain)
        assertArrayEquals(plain, oldCipher(Cipher.DECRYPT_MODE, new).doFinal(new, 38, new.size - 38))

        val header = "KKBKUP01".toByteArray() + byteArrayOf(16) + ByteArray(16) { it.toByte() } + byteArrayOf(12) + ByteArray(12) { (it + 50).toByte() }
        val old = header + oldCipher(Cipher.ENCRYPT_MODE, header).doFinal(plain)
        assertArrayEquals(plain, decryptedBackupInput(ByteArrayInputStream(old), password.toCharArray(), scratchDir, old.size.toLong()).use { it.readBytes() })
    }

    @Test fun writesOfAnySizeAndClosingTwiceGiveACompleteBackup() {
        val plain = ByteArray(300_000) { (it * 11 % 251).toByte() }
        val file = ByteArrayOutputStream()
        val output = encryptedBackupOutput(file, password.toCharArray())
        output.write(plain[0].toInt())
        output.write(plain, 1, 5)
        output.write(plain, 6, 200_000)
        output.write(plain, 200_006, plain.size - 200_006)
        output.close()
        output.close()

        val backup = file.toByteArray()
        assertArrayEquals(plain, decryptedBackupInput(ByteArrayInputStream(backup), password.toCharArray(), scratchDir, plain.size.toLong()).use { it.readBytes() })
    }

    @Test fun aFullDiskAtTheLastBytesIsReportedAndClosesTheFile() {
        var full = false
        var closed = false
        val disk = object : OutputStream() {
            override fun write(value: Int) { if (full) throw IOException("Kein Platz") }
            override fun close() { closed = true }
        }
        val output = encryptedBackupOutput(disk, password.toCharArray())
        output.write(ByteArray(100))
        full = true

        assertEquals("Kein Platz", assertThrows(IOException::class.java) { output.close() }.message)
        assertTrue(closed)
    }

    @Test fun rejectsWrongPasswordAlteredAndTruncatedBackups() {
        val encrypted = encryptBytes(ByteArray(4096) { (it % 251).toByte() })
        val cases = mutableListOf<Triple<String, ByteArray, String>>(
            Triple("wrong-password", encrypted, "another-long-password"),
            Triple("trailing-byte", encrypted + byteArrayOf(0x01), password)
        )
        for (offset in listOf(0, 8, 12, 25, 30, 38, encrypted.size / 2, encrypted.lastIndex)) {
            val mutated = encrypted.copyOf()
            mutated[offset] = (mutated[offset].toInt() xor 1).toByte()
            cases += Triple("altered-$offset", mutated, password)
        }
        for (len in listOf(0, 4, 20, 37, 38, 46, encrypted.size / 2, encrypted.size - 1)) {
            cases += Triple("truncated-$len", encrypted.copyOf(len), password)
        }
        for ((label, bytes, pass) in cases) {
            // Refused before anyone can read a byte of it.
            assertThrows(label, Exception::class.java) {
                decryptedBackupInput(ByteArrayInputStream(bytes), pass.toCharArray(), scratchDir, encrypted.size.toLong())
            }
            assertScratchEmpty(label)
        }
    }

    @Test fun enforcesMaxBytesAndEarlyClose() {
        val encrypted = encryptBytes(ByteArray(4096) { (it % 199).toByte() })

        assertThrows(IllegalArgumentException::class.java) {
            decryptedBackupInput(ByteArrayInputStream(encrypted), password.toCharArray(), scratchDir, 4095L).use {
                it.readBytes()
            }
        }
        assertScratchEmpty("maxBytes")

        decryptedBackupInput(ByteArrayInputStream(encrypted), password.toCharArray(), scratchDir, encrypted.size.toLong()).use { stream ->
            assertEquals(10, stream.read(ByteArray(10)))
            assertScratchEmpty("earlyCloseOpen")
        }
        assertScratchEmpty("earlyCloseDone")
    }

    @Test fun rejectsShortPassphraseAndIdentifiesLegacyZip() {
        assertThrows(IllegalArgumentException::class.java) {
            encryptedBackupOutput(ByteArrayOutputStream(), "short".toCharArray())
        }
        assertFalse(backupHasEncryptionHeader(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0, 0, 0, 0)))
    }

    private fun encryptBytes(plain: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        encryptedBackupOutput(output, password.toCharArray()).use { it.write(plain) }
        return output.toByteArray()
    }

    private fun assertScratchEmpty(label: String) {
        val remaining = scratchDir.listFiles().orEmpty().map(File::getName)
        assertTrue("$label left scratch files: $remaining", remaining.isEmpty())
    }
}

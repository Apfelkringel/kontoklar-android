package de.kontoklar.app

import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.io.CipherInputStream
import org.bouncycastle.crypto.io.InvalidCipherTextIOException
import org.bouncycastle.crypto.modes.AEADBlockCipher
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private val BACKUP_MAGIC = "KKBKUP01".toByteArray(Charsets.US_ASCII)
private const val BACKUP_SALT_BYTES = 16
private const val BACKUP_IV_BYTES = 12
private const val BACKUP_GCM_TAG_BITS = 128
private const val BACKUP_KDF_ITERATIONS = 310_000
private const val BACKUP_STREAM_BUFFER_BYTES = 64 * 1024

internal fun encryptedBackupOutput(output: OutputStream, password: CharArray): OutputStream {
    require(password.size >= 12) { "Das Sicherungspasswort muss mindestens 12 Zeichen lang sein." }
    val random = SecureRandom()
    val salt = ByteArray(BACKUP_SALT_BYTES).also(random::nextBytes)
    val iv = ByteArray(BACKUP_IV_BYTES).also(random::nextBytes)
    val header = DataOutputStream(output)
    header.write(BACKUP_MAGIC)
    header.writeByte(BACKUP_SALT_BYTES)
    header.write(salt)
    header.writeByte(BACKUP_IV_BYTES)
    header.write(iv)
    header.flush()
    return EncryptedOutputStream(output, backupCipher(true, password, salt, iv))
}

internal fun decryptedBackupInput(input: InputStream, password: CharArray, scratchDirectory: File, maxBytes: Long): InputStream {
    val header = DataInputStream(input)
    val magic = ByteArray(BACKUP_MAGIC.size)
    header.readFully(magic)
    require(magic.contentEquals(BACKUP_MAGIC)) { "Die Datei ist keine KontoKlar-Sicherung." }
    val saltLength = header.readUnsignedByte()
    require(saltLength == BACKUP_SALT_BYTES) { "Der Sicherungskopf ist ungültig." }
    val salt = ByteArray(saltLength).also(header::readFully)
    val ivLength = header.readUnsignedByte()
    require(ivLength == BACKUP_IV_BYTES) { "Der Sicherungskopf ist ungültig." }
    val iv = ByteArray(ivLength).also(header::readFully)
    val cipher = backupCipher(false, password, salt, iv)
    val plain = openUnlinkedScratch(scratchDirectory)
    try {
        copyDecrypted(CipherInputStream(input, cipher, BACKUP_STREAM_BUFFER_BYTES), plain, maxBytes)
        plain.seek(0L)
    } catch (error: Throwable) {
        plain.close()
        throw error
    }
    return object : BufferedInputStream(Channels.newInputStream(plain.channel), BACKUP_STREAM_BUFFER_BYTES) {
        override fun close() = plain.use { super.close() }
    }
}

internal fun backupHasEncryptionHeader(prefix: ByteArray): Boolean =
    prefix.size >= BACKUP_MAGIC.size && prefix.copyOfRange(0, BACKUP_MAGIC.size).contentEquals(BACKUP_MAGIC)

/** BouncyCastle's own stream fails when it is closed twice and hides why the last bytes could not be written. */
private class EncryptedOutputStream(output: OutputStream, private val cipher: AEADBlockCipher) : FilterOutputStream(output) {
    // One step can also bring out what the cipher held back before: less than a block, and the tag at the end.
    private val encrypted = ByteArray(BACKUP_STREAM_BUFFER_BYTES + 2 * cipher.underlyingCipher.blockSize)
    private var closed = false

    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val end = offset + length
        for (start in offset until end step BACKUP_STREAM_BUFFER_BYTES) {
            out.write(encrypted, 0, cipher.processBytes(data, start, minOf(BACKUP_STREAM_BUFFER_BYTES, end - start), encrypted, 0))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        out.use { it.write(encrypted, 0, cipher.doFinal(encrypted, 0)) }
    }
}

/** The file has no name any more, so the decrypted data is gone as soon as it is closed, even after a crash. */
private fun openUnlinkedScratch(directory: File): RandomAccessFile {
    val file = File.createTempFile("backup-", ".tmp", directory)
    return try {
        RandomAccessFile(file, "rw")
    } finally {
        file.delete()
    }
}

/** Reaching the end of [source] is what proves that nothing was altered, so nobody may use the copy before. */
private fun copyDecrypted(source: InputStream, destination: RandomAccessFile, maxBytes: Long) {
    val buffer = ByteArray(BACKUP_STREAM_BUFFER_BYTES)
    var total = 0L
    while (true) {
        val read = try {
            source.read(buffer)
        } catch (error: InvalidCipherTextIOException) {
            throw IOException("Das Passwort ist falsch oder die Sicherung ist beschädigt.", error)
        }
        if (read < 0) return
        total += read
        require(total <= maxBytes) { "Die Sicherung überschreitet die zulässige Größe." }
        destination.write(buffer, 0, read)
    }
}

/**
 * Android's own AES-GCM collects the whole file in memory, for writing as well as for reading. Large backups then take
 * minutes or do not fit. BouncyCastle, which the PDF library brings along, works piece by piece.
 */
private fun backupCipher(encrypt: Boolean, password: CharArray, salt: ByteArray, iv: ByteArray): AEADBlockCipher =
    GCMBlockCipher.newInstance(AESEngine.newInstance()).apply {
        init(encrypt, AEADParameters(KeyParameter(deriveBackupKey(password, salt)), BACKUP_GCM_TAG_BITS, iv, BACKUP_MAGIC))
    }

private fun deriveBackupKey(password: CharArray, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(password, salt, BACKUP_KDF_ITERATIONS, 256)
    return try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
}

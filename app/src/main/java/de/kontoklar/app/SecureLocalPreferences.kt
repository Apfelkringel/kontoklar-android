package de.kontoklar.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The stored value does not match its authentication tag, so its content is lost for this app. */
internal class DamagedLocalDataException(val storedValue: String, cause: Throwable) : IllegalStateException("Lokale Daten konnten nicht entschlüsselt werden.", cause)

internal class SecureLocalPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("kontoklar_data_v1", Context.MODE_PRIVATE)

    init {
        migratePlaintext()
    }

    fun getString(key: String, defaultValue: String? = null): String? {
        val value = preferences.getString(key, null) ?: return defaultValue
        return if (value.startsWith(ENCRYPTED_PREFIX)) {
            runCatching { AesGcmValueCodec.decrypt(value.removePrefix(ENCRYPTED_PREFIX), LocalDataEncryptionKey.key()) }
                .getOrElse {
                    throw if (it is AEADBadTagException) DamagedLocalDataException(value, it)
                    else IllegalStateException("Lokale Daten konnten nicht entschlüsselt werden.", it)
                }
        } else value
    }

    fun putString(key: String, value: String, commit: Boolean = false): Boolean {
        val encrypted = ENCRYPTED_PREFIX + AesGcmValueCodec.encrypt(value, LocalDataEncryptionKey.key())
        val editor = preferences.edit().putString(key, encrypted)
        return if (commit) editor.commit() else { editor.apply(); true }
    }

    fun putStrings(values: Map<String, String>): Boolean {
        val key = LocalDataEncryptionKey.key()
        val encrypted = values.mapValues { (_, value) -> ENCRYPTED_PREFIX + AesGcmValueCodec.encrypt(value, key) }
        val editor = preferences.edit()
        encrypted.forEach { (name, value) -> editor.putString(name, value) }
        return editor.commit()
    }

    /** Keeps the unreadable value under a name of its own, so that the next save cannot replace it. */
    fun setAsideDamaged(key: String, storedValue: String) = synchronized(LocalDataEncryptionKey) {
        if (preferences.getString(key, null) != storedValue) return@synchronized
        val copies = preferences.all.keys.count { it.startsWith("$DAMAGED_PREFIX$key:") }
        check(preferences.edit().putString("$DAMAGED_PREFIX$key:$copies", storedValue).remove(key).commit()) {
            "Beschädigte lokale Daten konnten nicht gesichert werden."
        }
    }

    /** One entry `<key>:<copy>` for each value that was set aside. */
    fun damagedCopies(): List<String> = preferences.all.keys.filter { it.startsWith(DAMAGED_PREFIX) }.sorted()
        .map { it.removePrefix(DAMAGED_PREFIX) }

    fun contains(key: String): Boolean = preferences.contains(key)

    fun storedLength(keys: Set<String>): Long = keys.sumOf { preferences.getString(it, null).orEmpty().length.toLong() }

    fun remove(keys: Set<String>) {
        if (keys.none(preferences::contains)) return
        preferences.edit().apply { keys.forEach(::remove) }.commit()
    }

    fun clear(): Boolean = preferences.edit().clear().commit()

    /** The lists stay as they are, because only [LocalStore] checks whether there is space to rewrite them. */
    private fun migratePlaintext() {
        val oldValues = preferences.all.mapNotNull { (key, value) ->
            (value as? String)?.takeUnless { it.startsWith(ENCRYPTED_PREFIX) || key in LocalStore.OLD_KEYS }?.let { key to it }
        }.toMap()
        if (oldValues.isNotEmpty() && !putStrings(oldValues)) {
            throw IllegalStateException("Vorhandene lokale Daten konnten nicht sicher migriert werden.")
        }
    }

    private companion object {
        const val ENCRYPTED_PREFIX = "KKENC1:"
        const val DAMAGED_PREFIX = "damaged:"
    }
}

internal object LocalDataEncryptionKey {
    private const val KEY_ALIAS = "kontoklar_local_data_aes_v1"

    @Synchronized fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

internal object AesGcmValueCodec {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH_BYTES = 12
    private const val TAG_LENGTH_BITS = 128
    /** Up to Android 9 the key store loses data when one call carries more than 128 KB. */
    private const val STEP_BYTES = 32 * 1024

    fun encrypt(plainText: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val plain = plainText.toByteArray(StandardCharsets.UTF_8)
        val output = ByteArrayOutputStream(IV_LENGTH_BYTES + plain.size + TAG_LENGTH_BITS / 8)
        output.write(cipher.iv)
        cipher.updateInSteps(plain, 0, output)
        output.write(cipher.doFinal())
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }

    fun decrypt(encoded: String, key: SecretKey): String {
        val payload = Base64.getDecoder().decode(encoded)
        require(payload.size > IV_LENGTH_BYTES) { "Ungültige verschlüsselte lokale Daten." }
        val iv = payload.copyOfRange(0, IV_LENGTH_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
        // The key store hands out the text only after checking the tag, so nothing is collected before that.
        val early = ByteArrayOutputStream(0)
        cipher.updateInSteps(payload, IV_LENGTH_BYTES, early)
        val last = cipher.doFinal()
        return String(if (early.size() == 0) last else early.toByteArray() + last, StandardCharsets.UTF_8)
    }

    private fun Cipher.updateInSteps(input: ByteArray, start: Int, output: ByteArrayOutputStream) {
        for (offset in start until input.size step STEP_BYTES) {
            update(input, offset, minOf(STEP_BYTES, input.size - offset))?.let { output.write(it) }
        }
    }
}

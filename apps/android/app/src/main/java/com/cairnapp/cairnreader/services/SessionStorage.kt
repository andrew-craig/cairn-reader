package com.cairnapp.cairnreader.services

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import com.cairnapp.cairnreader.models.User
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The signed-in session: the token pair, when the access token expires, and the user. */
@Serializable
data class StoredSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Instant,
    val user: User,
)

/** Persists the session across launches. Calls block on storage. */
interface SessionStorage {
    /** The saved session, or null when there is none or it cannot be read. */
    fun load(): StoredSession?
    fun save(session: StoredSession)
    fun clear()
}

/** The key [KeystoreSessionStorage] encrypts with. Failures are [GeneralSecurityException]s. */
interface SessionKey {
    /** The key, created on first use. */
    fun get(): SecretKey
    fun delete()
}

/**
 * Keeps the session as one encrypted file in the app's private storage, so the token pair, expiry
 * and user are always written together. A file that cannot be read (the key is gone, the content is
 * damaged) means signed out.
 */
class KeystoreSessionStorage(file: File, private val key: SessionKey = AndroidKeystoreKey()) : SessionStorage {
    private val file = AtomicFile(file)

    override fun load(): StoredSession? {
        val data = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        } catch (e: IOException) {
            Log.e(TAG, "Reading the saved session failed", e)
            return null
        }
        return try {
            Json.decodeFromString(StoredSession.serializer(), decrypt(data).decodeToString())
        } catch (e: GeneralSecurityException) {
            Log.e(TAG, "The saved session could not be decrypted", e)
            null
        } catch (_: IllegalArgumentException) {
            // Without the exception: its message can quote the content.
            Log.e(TAG, "The saved session could not be decoded")
            null
        }
    }

    override fun save(session: StoredSession) {
        val text = Json.encodeToString(StoredSession.serializer(), session).toByteArray()
        try {
            val data = try {
                encrypt(text)
            } catch (e: GeneralSecurityException) {
                // A key the Keystore no longer accepts would sign the user out at every launch.
                Log.e(TAG, "Encrypting the session failed, replacing the key", e)
                key.delete()
                encrypt(text)
            }
            val output = file.startWrite()
            try {
                output.write(data)
                file.finishWrite(output)
            } catch (e: IOException) {
                file.failWrite(output)
                throw e
            }
        } catch (e: GeneralSecurityException) {
            Log.e(TAG, "Encrypting the session failed", e)
        } catch (e: IOException) {
            Log.e(TAG, "Saving the session failed", e)
        }
    }

    override fun clear() = file.delete()

    /** The IV followed by the ciphertext and its tag. */
    private fun encrypt(text: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.get())
        return cipher.iv + cipher.doFinal(text)
    }

    private fun decrypt(data: ByteArray): ByteArray {
        if (data.size < IV_BYTES) throw GeneralSecurityException("Too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key.get(), GCMParameterSpec(TAG_BITS, data, 0, IV_BYTES))
        return cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }

    private companion object {
        const val TAG = "auth"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/** An AES key that never leaves the Android Keystore. Usable while the device is locked. */
class AndroidKeystoreKey(private val alias: String = "session") : SessionKey {
    private val store by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

    override fun get(): SecretKey = try {
        store.getKey(alias, null) as SecretKey? ?: generate()
    } catch (e: ProviderException) {
        // Unchecked, and how the Keystore reports that it could not do its work.
        throw KeyStoreException(e)
    }

    private fun generate(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    override fun delete() = store.deleteEntry(alias)

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
    }
}

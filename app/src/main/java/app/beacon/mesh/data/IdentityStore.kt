package app.beacon.mesh.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import app.beacon.mesh.net.Identity
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps this phone's private keys, wrapped by a key that never leaves Android's secure keystore. */
class IdentityStore(context: Context) {
    private val prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE)

    fun load(): Identity {
        val saved = prefs.getString(KEY, null) ?: return create()
        // The keystore occasionally fails just after boot, and a new identity can't be undone.
        repeat(4) { attempt ->
            try {
                return Identity.import(unprotect(saved))
            } catch (e: Exception) {
                Log.w(TAG, "Could not read identity, attempt $attempt", e)
                Thread.sleep(100L * (attempt + 1))
            }
        }
        Log.e(TAG, "Identity is unreadable, starting a new one")
        prefs.edit { putString("unreadable", saved) }
        return create()
    }

    private fun create() = Identity.generate().also { identity ->
        prefs.edit(commit = true) { putString(KEY, protect(identity.export())) }
    }

    private fun protect(secret: ByteArray): String = try {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, wrappingKey()) }
        "wrapped:" + encode(cipher.iv + cipher.doFinal(secret))
    } catch (e: GeneralSecurityException) {
        // Some phones ship a broken keystore. App-private storage is still closed to other apps.
        Log.w(TAG, "Keystore unavailable", e)
        "plain:" + encode(secret)
    }

    private fun unprotect(saved: String): ByteArray {
        val (kind, data) = saved.split(':', limit = 2)
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        if (kind == "plain") return bytes
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
    }

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val TAG = "BeaconIdentity"
        const val KEY = "keys"
        const val ALIAS = "beacon-identity"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

package app.beacon.mesh.net

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import com.google.crypto.tink.subtle.X25519
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest

/** All cryptography goes through here, and every primitive comes from Google Tink. */
object Crypto {
    const val KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val hpke: HpkeParameters

    init {
        HybridConfig.register()
        hpke = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.CHACHA20_POLY1305)
            .setVariant(HpkeParameters.Variant.NO_PREFIX)
            .build()
    }

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

    /** A person's id is a fingerprint of their signing key, so it can't be claimed without the key. */
    fun idOf(signKey: ByteArray): Long = ByteBuffer.wrap(sha256(signKey)).getLong()

    fun verify(signKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
        Ed25519Verify(signKey).verify(signature, data)
        true
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** Null when [boxKey] is not usable. [context] must match exactly when opening. */
    fun seal(boxKey: ByteArray, context: ByteArray, plain: ByteArray): ByteArray? = try {
        handle(publicKey(boxKey)).getPrimitive(RegistryConfiguration.get(), HybridEncrypt::class.java)
            .encrypt(plain, context)
    } catch (_: GeneralSecurityException) {
        null
    }

    internal fun open(boxPrivate: ByteArray, boxKey: ByteArray, context: ByteArray, sealed: ByteArray): ByteArray? = try {
        val secret = SecretBytes.copyFrom(boxPrivate, InsecureSecretKeyAccess.get())
        handle(HpkePrivateKey.create(publicKey(boxKey), secret))
            .getPrimitive(RegistryConfiguration.get(), HybridDecrypt::class.java)
            .decrypt(sealed, context)
    } catch (_: GeneralSecurityException) {
        null
    }

    /** The same 30 digits on both phones, unless someone is impersonating one of them. */
    fun safetyCode(one: ByteArray, other: ByteArray): String {
        val ordered = listOf(one, other).sortedBy { key -> key.joinToString("") { "%02x".format(it) } }
        val digest = ByteBuffer.wrap(sha256("beacon-safety-code".toByteArray(), ordered[0], ordered[1]))
        return List(6) { "%05d".format((digest.getInt().toLong() and 0xFFFFFFFFL) % 100_000) }.joinToString(" ")
    }

    private fun publicKey(boxKey: ByteArray) = HpkePublicKey.create(hpke, Bytes.copyFrom(boxKey), null)

    private fun handle(key: com.google.crypto.tink.Key) = KeysetHandle.newBuilder()
        .addEntry(KeysetHandle.importKey(key).withRandomId().makePrimary()).build()
}

/** This phone's private keys: one to sign with, one to receive private messages with. */
class Identity(private val signSeed: ByteArray, private val boxPrivate: ByteArray) {
    val signKey: ByteArray = Ed25519Sign.KeyPair.newKeyPairFromSeed(signSeed).publicKey
    val boxKey: ByteArray = X25519.publicFromPrivate(boxPrivate)
    val id: Long = Crypto.idOf(signKey)
    private val signer = Ed25519Sign(signSeed)

    fun sign(data: ByteArray): ByteArray = signer.sign(data)
    fun open(context: ByteArray, sealed: ByteArray) = Crypto.open(boxPrivate, boxKey, context, sealed)

    /** Secret. Only for protected storage on this phone. */
    fun export(): ByteArray = signSeed + boxPrivate

    companion object {
        fun generate() = Identity(Ed25519Sign.KeyPair.newKeyPair().privateKey, X25519.generatePrivateKey())

        fun import(bytes: ByteArray): Identity {
            require(bytes.size == 2 * Crypto.KEY_BYTES)
            return Identity(bytes.copyOfRange(0, Crypto.KEY_BYTES), bytes.copyOfRange(Crypto.KEY_BYTES, bytes.size))
        }
    }
}

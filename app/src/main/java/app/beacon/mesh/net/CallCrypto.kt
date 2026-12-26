package app.beacon.mesh.net

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What two phones say to each other to set up a call. Travels sealed, see [Direct]. */
data class CallSignal(val op: Op, val callId: Long, val key: ByteArray = ByteArray(0)) {
    enum class Op(val code: Byte) { OFFER(1), RINGING(2), ANSWER(3), END(4), BUSY(5) }

    fun encode(): ByteArray = ByteBuffer.allocate(9 + key.size).put(op.code).putLong(callId).put(key).array()

    companion object {
        fun decode(bytes: ByteArray): CallSignal? {
            if (bytes.size != 9 && bytes.size != 9 + Crypto.KEY_BYTES) return null
            val buffer = ByteBuffer.wrap(bytes)
            val code = buffer.get()
            val op = Op.entries.firstOrNull { it.code == code } ?: return null
            val signal = CallSignal(op, buffer.getLong(), ByteArray(buffer.remaining()).also(buffer::get))
            val needsKey = op == Op.OFFER || op == Op.ANSWER
            return signal.takeIf { needsKey == signal.key.isNotEmpty() }
        }
    }
}

/**
 * Encrypts the sound of one call with keys made for that call alone. Both halves of the exchange
 * arrive signed and sealed, and are forgotten afterwards, so a recorded call can't be opened
 * later even with a stolen phone.
 */
class CallCrypto private constructor(private val callId: Long, sendKey: ByteArray, receiveKey: ByteArray) {
    private val sendKey = SecretKeySpec(sendKey, "AES")
    private val receiveKey = SecretKeySpec(receiveKey, "AES")
    private var sent = 0L
    private var received = 0L

    /** Any thread: two frames must never share a number. */
    @Synchronized
    fun seal(sound: ByteArray): ByteArray {
        val number = ++sent // Never repeats under one key, which this cipher depends on.
        val cipher = cipher(Cipher.ENCRYPT_MODE, sendKey, number)
        return ByteBuffer.allocate(HEADER + sound.size + TAG).putLong(callId).putLong(number)
            .put(cipher.doFinal(sound)).array()
    }

    /** Call from one thread only. Null for anything altered, repeated or from another call. */
    fun open(frame: ByteArray): ByteArray? {
        if (frame.size < HEADER + TAG) return null
        val buffer = ByteBuffer.wrap(frame)
        if (buffer.getLong() != callId) return null
        val number = buffer.getLong()
        if (number <= received) return null
        return try {
            cipher(Cipher.DECRYPT_MODE, receiveKey, number).doFinal(frame, HEADER, frame.size - HEADER)
                .also { received = number }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun cipher(mode: Int, key: SecretKeySpec, number: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putInt(0).putLong(number).array()))
    }

    companion object {
        private const val HEADER = 16
        private const val TAG = 16

        fun newPrivateKey(): ByteArray = X25519.generatePrivateKey()
        fun publicKey(privateKey: ByteArray): ByteArray = X25519.publicFromPrivate(privateKey)

        /** Null if the other side sent an unusable key. The sign keys tie the result to both people. */
        fun agree(
            callId: Long, myPrivate: ByteArray, theirPublic: ByteArray, iAmCaller: Boolean,
            callerSignKey: ByteArray, calleeSignKey: ByteArray,
        ): CallCrypto? = try {
            val shared = X25519.computeSharedSecret(myPrivate, theirPublic)
            val keys = Hkdf.computeHkdf(
                "HMACSHA256", shared, ByteBuffer.allocate(8).putLong(callId).array(),
                "beacon-call-v1".toByteArray() + callerSignKey + calleeSignKey, 64,
            )
            val fromCaller = keys.copyOfRange(0, 32)
            val fromCallee = keys.copyOfRange(32, 64)
            if (iAmCaller) CallCrypto(callId, fromCaller, fromCallee) else CallCrypto(callId, fromCallee, fromCaller)
        } catch (_: GeneralSecurityException) {
            null
        }
    }
}

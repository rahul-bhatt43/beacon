package app.beacon.mesh.net

import java.nio.ByteBuffer

enum class PacketType(val code: Byte) {
    /** "I am here", sent periodically. The body is the sender's key for private messages. */
    ANNOUNCE(1),

    /** A public chat message. */
    MESSAGE(2),

    /** An emergency status, see [Alert]. */
    SOS(3),

    /** Confirms to the sender that their SOS arrived. */
    SOS_RECEIPT(4),

    /** Encrypted for one person, see [Direct]. Everyone else only passes it on. */
    DIRECT(5),

    /** Sets up a call. Sealed like [DIRECT], but only useful right now, so nobody stores it. */
    SIGNAL(6),

    /** Part of a voice note, sealed like [DIRECT]. */
    VOICE(7),

    /** Between two linked phones only: what the sender already has, see [Inventory]. */
    HAVE(8),

    /** Between two linked phones only: how to reach the sender over Wi-Fi, see [WifiHello]. */
    WIFI(9);

    val sealed get() = this == DIRECT || this == SIGNAL || this == VOICE
    val linkOnly get() = this == HAVE || this == WIFI

    /** Lower goes first when a link is busy. Voice notes are big and must never delay an SOS. */
    val priority get() = when (this) {
        SOS, SIGNAL, ANNOUNCE, HAVE, WIFI -> 0
        MESSAGE, SOS_RECEIPT, DIRECT -> 1
        VOICE -> 2
    }

    companion object {
        fun of(code: Byte) = entries.firstOrNull { it.code == code }
    }
}

/**
 * One signed unit of mesh traffic. Everything except [ttl], which changes at each hop, is covered
 * by the signature. [id] is a fingerprint of the content, so nobody can block a packet by sending
 * a different one with the same id first.
 */
class Packet private constructor(
    val type: PacketType,
    val senderKey: ByteArray,
    val timestamp: Long,
    val name: String,
    val body: ByteArray,
    private val signature: ByteArray,
    val ttl: Int,
) {
    private val signed = signedBytes(type, senderKey, timestamp, name, body)
    val id: Long = ByteBuffer.wrap(Crypto.sha256(signed)).getLong()
    val sender: Long = Crypto.idOf(senderKey)
    val text: String get() = body.decodeToString()

    /** Number of other phones that carried this packet before it reached us. */
    val relays: Int get() = MAX_TTL - ttl

    /** For sealed types: who it is for. */
    val recipient: Long? get() = if (type.sealed && body.size >= 8) ByteBuffer.wrap(body).getLong() else null

    fun isAuthentic() = Crypto.verify(senderKey, signed, signature)

    fun nextHop() = if (ttl > 1) Packet(type, senderKey, timestamp, name, body, signature, ttl - 1) else null

    fun encode(): ByteArray {
        val nameBytes = name.toByteArray()
        return ByteBuffer.allocate(FIXED_BYTES + nameBytes.size + body.size)
            .put(VERSION).put(type.code).put(ttl.toByte())
            .put(senderKey).putLong(timestamp)
            .put(nameBytes.size.toByte()).put(nameBytes)
            .putShort(body.size.toShort()).put(body)
            .put(signature)
            .array()
    }

    companion object {
        const val VERSION: Byte = 2
        const val MAX_TTL = 7
        const val MAX_NAME_CHARS = 24
        const val MAX_TEXT_CHARS = 500
        const val MAX_NAME_BYTES = MAX_NAME_CHARS * 3
        private const val MAX_BODY_BYTES = 1_900
        private const val FIXED_BYTES = 3 + Crypto.KEY_BYTES + 8 + 1 + 2 + Crypto.SIGNATURE_BYTES

        fun create(type: PacketType, from: Identity, timestamp: Long, name: String, body: ByteArray): Packet {
            require(name.toByteArray().size <= MAX_NAME_BYTES && body.size <= MAX_BODY_BYTES)
            val signature = from.sign(signedBytes(type, from.signKey, timestamp, name, body))
            return Packet(type, from.signKey, timestamp, name, body, signature, MAX_TTL)
        }

        private fun signedBytes(type: PacketType, key: ByteArray, timestamp: Long, name: String, body: ByteArray): ByteArray {
            val label = "beacon-packet-v2".toByteArray()
            val nameBytes = name.toByteArray()
            return ByteBuffer.allocate(label.size + 1 + key.size + 8 + 1 + nameBytes.size + body.size)
                .put(label).put(type.code).put(key).putLong(timestamp)
                .put(nameBytes.size.toByte()).put(nameBytes).put(body)
                .array()
        }

        /** Null for anything malformed: these bytes come from strangers. Check [isAuthentic] too. */
        fun decode(bytes: ByteArray): Packet? {
            if (bytes.size < FIXED_BYTES) return null
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.get() != VERSION) return null
            val type = PacketType.of(buffer.get()) ?: return null
            val ttl = buffer.get().toInt()
            if (ttl !in 1..MAX_TTL) return null
            val key = ByteArray(Crypto.KEY_BYTES).also(buffer::get)
            val timestamp = buffer.getLong()
            val nameSize = buffer.get().toInt()
            if (nameSize !in 0..MAX_NAME_BYTES || buffer.remaining() < nameSize + 2) return null
            val name = ByteArray(nameSize).also(buffer::get).decodeToString()
            // Broken text would change size when re-encoded for the next hop.
            if (name.toByteArray().size != nameSize) return null
            val bodySize = buffer.getShort().toInt()
            if (bodySize !in 0..MAX_BODY_BYTES || buffer.remaining() != bodySize + Crypto.SIGNATURE_BYTES) return null
            val body = ByteArray(bodySize).also(buffer::get)
            val signature = ByteArray(Crypto.SIGNATURE_BYTES).also(buffer::get)
            return Packet(type, key, timestamp, name, body, signature, ttl)
        }
    }
}

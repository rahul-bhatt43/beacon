package app.beacon.mesh.net

import java.nio.ByteBuffer

/**
 * What is inside a private message. The outside shows only which phone it is from and for, and
 * when; the sender's name, the text and its exact length are hidden.
 */
class Direct(val kind: Kind, val name: String, val boxKey: ByteArray, val payload: ByteArray) {
    enum class Kind(val code: Byte, val type: PacketType) {
        TEXT(1, PacketType.DIRECT), DELIVERED(2, PacketType.DIRECT),
        CALL(3, PacketType.SIGNAL), VOICE_PART(4, PacketType.VOICE),
    }

    val text: String get() = payload.decodeToString()
    val deliveredId: Long? get() = if (payload.size == 8) ByteBuffer.wrap(payload).getLong() else null

    companion object {
        private const val PAD_TO = 64

        fun text(from: Identity, name: String, to: Long, toBoxKey: ByteArray, time: Long, text: String) =
            seal(from, name, to, toBoxKey, time, Kind.TEXT, text.toByteArray())

        fun delivered(from: Identity, name: String, to: Long, toBoxKey: ByteArray, time: Long, id: Long) =
            seal(from, name, to, toBoxKey, time, Kind.DELIVERED, ByteBuffer.allocate(8).putLong(id).array())

        fun call(from: Identity, name: String, to: Long, toBoxKey: ByteArray, time: Long, signal: CallSignal) =
            seal(from, name, to, toBoxKey, time, Kind.CALL, signal.encode())

        fun voicePart(from: Identity, name: String, to: Long, toBoxKey: ByteArray, time: Long, part: VoicePart) =
            seal(from, name, to, toBoxKey, time, Kind.VOICE_PART, part.encode())

        private fun seal(
            from: Identity, name: String, to: Long, toBoxKey: ByteArray, time: Long, kind: Kind, payload: ByteArray,
        ): Packet? {
            val nameBytes = name.toByteArray()
            val used = 1 + Crypto.KEY_BYTES + 1 + nameBytes.size + 2 + payload.size
            val plain = ByteBuffer.allocate((used + PAD_TO - 1) / PAD_TO * PAD_TO)
                .put(kind.code).put(from.boxKey)
                .put(nameBytes.size.toByte()).put(nameBytes)
                .putShort(payload.size.toShort()).put(payload)
                .array()
            val sealed = Crypto.seal(toBoxKey, context(from.signKey, to, toBoxKey, time), plain) ?: return null
            val body = ByteBuffer.allocate(8 + sealed.size).putLong(to).put(sealed).array()
            return Packet.create(kind.type, from, time, "", body)
        }

        /** Null unless it was meant for [me] and is exactly as the signer sent it. */
        fun open(me: Identity, packet: Packet): Direct? {
            if (packet.recipient != me.id) return null
            val context = context(packet.senderKey, me.id, me.boxKey, packet.timestamp)
            val plain = ByteBuffer.wrap(me.open(context, packet.body.copyOfRange(8, packet.body.size)) ?: return null)
            if (plain.remaining() < 1 + Crypto.KEY_BYTES + 1) return null
            val code = plain.get()
            val kind = Kind.entries.firstOrNull { it.code == code && it.type == packet.type } ?: return null
            val boxKey = ByteArray(Crypto.KEY_BYTES).also(plain::get)
            val nameSize = plain.get().toInt()
            if (nameSize !in 0..Packet.MAX_NAME_BYTES || plain.remaining() < nameSize + 2) return null
            val name = ByteArray(nameSize).also(plain::get).decodeToString()
            val size = plain.getShort().toInt()
            if (size !in 0..plain.remaining()) return null
            return Direct(kind, name, boxKey, ByteArray(size).also(plain::get))
        }

        /**
         * Ties the encryption to this sender, recipient and time. Without it, someone could peel
         * off the signature and pass another person's sealed message off as their own.
         */
        private fun context(senderKey: ByteArray, to: Long, toBoxKey: ByteArray, time: Long): ByteArray {
            val label = "beacon-direct-v2".toByteArray()
            return ByteBuffer.allocate(label.size + senderKey.size + 8 + toBoxKey.size + 8)
                .put(label).put(senderKey).putLong(to).put(toBoxKey).putLong(time).array()
        }
    }
}

/** A voice note is too big for one packet, so it travels in parts that may arrive in any order. */
class VoicePart(val noteId: Long, val index: Int, val count: Int, val durationMs: Int, val data: ByteArray) {
    fun encode(): ByteArray = ByteBuffer.allocate(HEADER + data.size)
        .putLong(noteId).put(index.toByte()).put(count.toByte()).putInt(durationMs).put(data).array()

    companion object {
        private const val HEADER = 14
        const val MAX_DATA = 1_400
        const val MAX_PARTS = 64
        const val MAX_DURATION_MS = 30_000

        fun split(noteId: Long, durationMs: Int, sound: ByteArray): List<VoicePart> {
            val chunks = (0 until sound.size step MAX_DATA).map { sound.copyOfRange(it, minOf(it + MAX_DATA, sound.size)) }
            require(chunks.size in 1..MAX_PARTS)
            return chunks.mapIndexed { index, data -> VoicePart(noteId, index, chunks.size, durationMs, data) }
        }

        fun decode(bytes: ByteArray): VoicePart? {
            if (bytes.size !in HEADER + 1..HEADER + MAX_DATA) return null
            val buffer = ByteBuffer.wrap(bytes)
            val part = VoicePart(
                buffer.getLong(), buffer.get().toInt(), buffer.get().toInt(), buffer.getInt(),
                ByteArray(buffer.remaining()).also(buffer::get),
            )
            val valid = part.count in 1..MAX_PARTS && part.index in 0 until part.count &&
                part.durationMs in 1..MAX_DURATION_MS + 2_000
            return part.takeIf { valid }
        }
    }
}

package app.beacon.mesh.net

import java.nio.ByteBuffer

/**
 * When two phones meet, each first lists what it already has, and the other sends only the rest.
 * Without this, every reconnection would repeat a day's worth of messages and voice notes.
 */
object Inventory {
    private const val IDS_PER_PACKET = 230

    fun pack(me: Identity, time: Long, ids: Collection<Long>): List<Packet> {
        val pages = ids.chunked(IDS_PER_PACKET).ifEmpty { listOf(emptyList()) }
        return pages.mapIndexed { index, page ->
            val body = ByteBuffer.allocate(1 + page.size * 8).put(if (index < pages.lastIndex) 1 else 0)
            page.forEach(body::putLong)
            Packet.create(PacketType.HAVE, me, time, "", body.array())
        }
    }

    /** The ids in [packet], and whether another page follows. */
    fun read(packet: Packet): Pair<List<Long>, Boolean>? {
        if (packet.body.isEmpty() || packet.body.size % 8 != 1) return null
        val body = ByteBuffer.wrap(packet.body)
        val more = body.get() == 1.toByte()
        return List(body.remaining() / 8) { body.getLong() } to more
    }
}

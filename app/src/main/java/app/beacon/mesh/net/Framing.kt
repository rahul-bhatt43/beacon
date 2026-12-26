package app.beacon.mesh.net

/**
 * Bluetooth LE moves only a few hundred bytes at a time (20 on old phones), so packets are cut
 * into chunks. Each chunk starts with: sequence, index, count.
 */
object Framing {
    const val HEADER = 3

    fun split(data: ByteArray, sequence: Int, maxChunk: Int): List<ByteArray> {
        val room = maxChunk - HEADER
        require(room > 0)
        val count = (data.size + room - 1) / room
        require(count in 1..255) { "Packet needs $count chunks" }
        return List(count) { index ->
            val from = index * room
            val body = data.copyOfRange(from, minOf(from + room, data.size))
            byteArrayOf(sequence.toByte(), index.toByte(), count.toByte()) + body
        }
    }
}

/** Rebuilds packets from the ordered chunks of a single link. A gap discards that packet. */
class Reassembler {
    private var sequence = -1
    private var count = 0
    private val parts = ArrayList<ByteArray>()

    fun accept(chunk: ByteArray): ByteArray? {
        if (chunk.size <= Framing.HEADER) return null
        val seq = chunk[0].toInt() and 0xFF
        val index = chunk[1].toInt() and 0xFF
        val total = chunk[2].toInt() and 0xFF
        if (index == 0) {
            parts.clear()
            sequence = seq
            count = total
        } else if (seq != sequence || total != count || index != parts.size) {
            parts.clear()
            sequence = -1
            return null
        }
        parts += chunk.copyOfRange(Framing.HEADER, chunk.size)
        if (parts.size != count) return null
        val whole = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            part.copyInto(whole, at)
            at += part.size
        }
        parts.clear()
        sequence = -1
        return whole
    }
}

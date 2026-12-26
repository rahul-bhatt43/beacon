package app.beacon.mesh.net

import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer

/** Where a phone can be reached on a shared Wi-Fi network. Swapped over Bluetooth, never relayed. */
data class WifiHello(val port: Int, val addresses: List<Inet4Address>) {
    fun toPacket(me: Identity, time: Long): Packet {
        val body = ByteBuffer.allocate(2 + addresses.size * 4).putShort(port.toShort())
        addresses.forEach { body.put(it.address) }
        return Packet.create(PacketType.WIFI, me, time, "", body.array())
    }

    companion object {
        const val MAX_ADDRESSES = 6

        fun from(packet: Packet): WifiHello? {
            val size = packet.body.size
            if (size < 6 || size % 4 != 2 || size > 2 + MAX_ADDRESSES * 4) return null
            val body = ByteBuffer.wrap(packet.body)
            val port = body.getShort().toInt() and 0xFFFF
            if (port < 1024) return null
            return WifiHello(port, List((size - 2) / 4) {
                InetAddress.getByAddress(ByteArray(4).also(body::get)) as Inet4Address
            })
        }
    }
}

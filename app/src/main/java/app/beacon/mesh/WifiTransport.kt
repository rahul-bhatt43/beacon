package app.beacon.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import app.beacon.mesh.net.LanTransport
import app.beacon.mesh.net.WifiHello
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Joins up with phones on the same Wi-Fi network or hotspot, with or without internet. Learns
 * where they are over Bluetooth, and by listening on the network for those beyond Bluetooth.
 */
class WifiTransport(
    context: Context,
    private val selfId: Long,
    private val handler: Handler,
    events: LanTransport.Events,
    private val onAddressChanged: () -> Unit,
) {
    private class Candidate(val hello: WifiHello, val firstSeen: Long, var lastSeen: Long, var nextTry: Long = 0)

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val multicast = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("beacon").apply { setReferenceCounted(false) }
    private val lan = LanTransport(selfId, { handler.post(it) }, events, ::connect)
    private val candidates = HashMap<Long, Candidate>()
    private var addresses = emptyList<InterfaceAddress>()
    private var listener: DatagramSocket? = null
    private var ticks = 0
    private var running = false

    fun start() {
        if (running) return
        running = true
        lan.start(PORT)
        multicast.acquire()
        listen()
        tick.run()
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(tick)
        listener?.close()
        listener = null
        lan.stop()
        multicast.release()
        candidates.clear()
        addresses = emptyList()
    }

    fun sendMedia(key: String, bytes: ByteArray) = lan.sendMedia(key, bytes)

    /** What to tell neighbours, or null while there is no network. */
    fun hello(): WifiHello? {
        val mine = addresses.map { it.address as Inet4Address }.take(WifiHello.MAX_ADDRESSES)
        return if (mine.isEmpty() || lan.port == 0) null else WifiHello(lan.port, mine)
    }

    fun offer(peerId: Long, hello: WifiHello) {
        if (!running || peerId == selfId || (peerId !in candidates && candidates.size >= MAX_CANDIDATES)) return
        val now = SystemClock.elapsedRealtime()
        val known = candidates[peerId]
        if (known?.hello == hello) known.lastSeen = now
        else candidates[peerId] = Candidate(hello, now, now)
        dialWaiting()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = localAddresses()
            if (now.map { it.address } != addresses.map { it.address }) {
                addresses = now
                Log.i(TAG, "On ${now.size} local networks, port ${lan.port}")
                onAddressChanged()
            }
            if (ticks++ % 3 == 0) shout()
            dialWaiting()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun dialWaiting() {
        val now = SystemClock.elapsedRealtime()
        candidates.values.removeAll { now - it.lastSeen > FORGET_MS }
        for ((peerId, candidate) in candidates) {
            if (now < candidate.nextTry || lan.isLinkedTo(peerId)) continue
            // As with Bluetooth: one side calls, and the other steps in if nothing comes of it.
            if (selfId < peerId && now - candidate.firstSeen < STEP_IN_MS) continue
            // Only ever our own network: a stranger must not be able to point us anywhere else.
            val reachable = candidate.hello.addresses.filter { theirs -> addresses.any { it.covers(theirs) } }
            if (reachable.isEmpty()) continue
            candidate.nextTry = now + RETRY_MS
            lan.dial(peerId, reachable.map { InetSocketAddress(it, candidate.hello.port) })
        }
    }

    /** Wi-Fi without internet is not Android's default network, so it has to be asked for by name. */
    private fun connect(target: InetSocketAddress): Socket {
        @Suppress("DEPRECATION")
        val network = connectivity.allNetworks.firstOrNull { network ->
            connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().any { link ->
                val address = link.address
                address is Inet4Address && samePrefix(address, target.address as Inet4Address, link.prefixLength)
            }
        }
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            socket.connect(target, CONNECT_MS)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    private fun shout() {
        val port = lan.port
        val targets = addresses.mapNotNull { it.broadcast }
        if (port == 0 || targets.isEmpty()) return
        val data = ByteBuffer.allocate(SHOUT_BYTES).putInt(MAGIC).putLong(selfId).putShort(port.toShort()).array()
        val socket = listener ?: return
        thread(name = "wifi-shout", isDaemon = true) {
            for (target in targets) {
                try {
                    socket.send(DatagramPacket(data, data.size, target, PORT))
                } catch (_: IOException) {
                    // Some networks forbid this; Bluetooth still introduces us.
                }
            }
        }
    }

    private fun listen() {
        val socket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(PORT))
            }
        } catch (e: IOException) {
            Log.w(TAG, "Can't listen for others", e)
            return
        }
        listener = socket
        thread(name = "wifi-listen", isDaemon = true) {
            val packet = DatagramPacket(ByteArray(64), 64)
            while (!socket.isClosed) {
                try {
                    packet.length = 64
                    socket.receive(packet)
                } catch (_: IOException) {
                    continue
                }
                val from = packet.address as? Inet4Address ?: continue
                if (packet.length != SHOUT_BYTES) continue
                val data = ByteBuffer.wrap(packet.data)
                if (data.getInt() != MAGIC) continue
                val peerId = data.getLong()
                val port = data.getShort().toInt() and 0xFFFF
                // Addresses heard over Bluetooth are signed, so they win over this.
                if (port >= 1024) handler.post { if (peerId !in candidates) offer(peerId, WifiHello(port, listOf(from))) }
            }
        }
    }

    private fun localAddresses(): List<InterfaceAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && MOBILE.none(it.name::startsWith) }
            .flatMap { it.interfaceAddresses }
            .filter { (it.address as? Inet4Address)?.isSiteLocalAddress == true }
    } catch (_: IOException) {
        emptyList()
    }

    private fun InterfaceAddress.covers(other: Inet4Address) =
        address != other && samePrefix(address as Inet4Address, other, networkPrefixLength.toInt())

    private fun samePrefix(a: Inet4Address, b: Inet4Address, length: Int): Boolean {
        if (length !in 8..32) return false
        val differs = ByteBuffer.wrap(a.address).getInt() xor ByteBuffer.wrap(b.address).getInt()
        return differs ushr (32 - length) == 0
    }

    private companion object {
        const val TAG = "BeaconWifi"
        const val PORT = 45710
        const val MAGIC = 0x42434E55 // "BCNU"
        const val SHOUT_BYTES = 14
        const val TICK_MS = 5_000L
        const val STEP_IN_MS = 6_000L
        const val RETRY_MS = 10_000L
        const val FORGET_MS = 90_000L
        const val CONNECT_MS = 3_000
        const val MAX_CANDIDATES = 64
        val MOBILE = listOf("rmnet", "ccmni", "pdp", "tun", "ppp", "clat", "v4-", "dummy")
    }
}

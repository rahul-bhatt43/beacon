package app.beacon.mesh.net

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Fast links over a shared network. Carries mesh packets, which protect themselves, and the
 * already encrypted sound of calls. Pure sockets, so it can be tested without a phone.
 */
class LanTransport(
    private val selfId: Long,
    private val post: (() -> Unit) -> Unit,
    private val events: Events,
    private val connect: (InetSocketAddress) -> Socket = { Socket().apply { connect(it, CONNECT_MS) } },
) {
    interface Events {
        fun onLinkUp(link: MeshLink)
        fun onLinkDown(key: String)
        fun onBytes(key: String, bytes: ByteArray)

        /** Arrives directly on the network thread, so sound isn't held up by other work. */
        fun onMedia(key: String, bytes: ByteArray)
    }

    @Volatile
    private var server: ServerSocket? = null
    private val links = ConcurrentHashMap<String, LanLink>()
    private val dialing = ConcurrentHashMap.newKeySet<Long>()
    private val counter = AtomicLong()

    val port: Int get() = server?.localPort ?: 0

    fun start(preferredPort: Int) {
        if (server != null) return
        val opened = try {
            ServerSocket(preferredPort)
        } catch (_: IOException) {
            ServerSocket(0)
        }
        server = opened
        thread(name = "lan-accept", isDaemon = true) {
            while (server === opened) {
                val socket = try { opened.accept() } catch (_: IOException) { break }
                if (links.size >= MAX_LINKS) socket.close()
                else thread(name = "lan-in", isDaemon = true) { run(socket, opened) }
            }
        }
    }

    fun stop() {
        val old = server
        server = null
        old?.close()
        links.values.forEach { it.close() }
    }

    /** By the id the other side claims; good enough to avoid connecting twice. */
    fun isLinkedTo(peerId: Long) = links.values.any { it.claimedId == peerId }

    fun dial(peerId: Long, addresses: List<InetSocketAddress>) {
        val current = server ?: return
        if (isLinkedTo(peerId) || links.size >= MAX_LINKS || !dialing.add(peerId)) return
        thread(name = "lan-out", isDaemon = true) {
            val socket = addresses.firstNotNullOfOrNull { address ->
                try { connect(address) } catch (_: IOException) { null }
            }
            dialing.remove(peerId)
            if (socket != null) run(socket, current)
        }
    }

    /** Old sound is worthless, so frames are dropped rather than queued when the network is slow. */
    fun sendMedia(key: String, bytes: ByteArray) = links[key]?.sendMedia(bytes) ?: false

    private fun run(socket: Socket, startedWith: ServerSocket) {
        var link: LanLink? = null
        try {
            socket.use {
                socket.tcpNoDelay = true
                socket.soTimeout = SILENCE_MS
                val output = DataOutputStream(socket.getOutputStream().buffered())
                val input = DataInputStream(socket.getInputStream().buffered())
                output.writeInt(MAGIC)
                output.writeLong(selfId)
                output.flush()
                if (input.readInt() != MAGIC) return
                val opened = LanLink("wifi:${counter.incrementAndGet()}", input.readLong(), socket, output)
                if (opened.claimedId == selfId || server !== startedWith) return
                link = opened
                links[opened.key] = opened
                post { events.onLinkUp(opened) }
                thread(name = "lan-write", isDaemon = true) { opened.writeLoop() }
                while (true) {
                    val size = input.readUnsignedShort()
                    val kind = input.readByte()
                    if (size > MAX_FRAME) return
                    val bytes = ByteArray(size).also(input::readFully)
                    when (kind) {
                        PACKET -> post { events.onBytes(opened.key, bytes) }
                        MEDIA -> events.onMedia(opened.key, bytes)
                    }
                }
            }
        } catch (_: IOException) {
            // Gone out of range, switched off, or not a Beacon phone.
        } finally {
            link?.let {
                it.close()
                links.remove(it.key)
                post { events.onLinkDown(it.key) }
            }
        }
    }

    private inner class LanLink(
        override val key: String, val claimedId: Long, private val socket: Socket, private val output: DataOutputStream,
    ) : MeshLink {
        override val fast get() = true

        private inner class Frame(val kind: Byte, val bytes: ByteArray, val priority: Int, val onSent: () -> Unit) :
            Comparable<Frame> {
            val order = counter.incrementAndGet()
            override fun compareTo(other: Frame) = compareValuesBy(this, other, { it.priority }, { it.order })
        }

        private val queue = PriorityBlockingQueue<Frame>()
        private val mediaWaiting = AtomicInteger()

        override fun send(bytes: ByteArray, priority: Int, onSent: () -> Unit) {
            if (queue.size < MAX_QUEUE) queue += Frame(PACKET, bytes, priority, onSent)
        }

        fun sendMedia(bytes: ByteArray): Boolean {
            if (mediaWaiting.get() >= MAX_MEDIA_WAITING) return false
            mediaWaiting.incrementAndGet()
            queue += Frame(MEDIA, bytes, -1) { }
            return true
        }

        fun writeLoop() {
            try {
                while (!socket.isClosed) {
                    val frame = queue.poll(PING_MS, TimeUnit.MILLISECONDS)
                    if (frame?.kind == MEDIA) mediaWaiting.decrementAndGet()
                    output.writeShort(frame?.bytes?.size ?: 0)
                    output.writeByte((frame?.kind ?: PING).toInt())
                    frame?.let { output.write(it.bytes) }
                    if (queue.isEmpty() || frame?.kind == MEDIA) output.flush()
                    if (frame?.kind == PACKET) post(frame.onSent)
                }
            } catch (_: IOException) {
                close()
            }
        }

        fun close() = try { socket.close() } catch (_: IOException) { }
    }

    private companion object {
        const val MAGIC = 0x42434E34 // "BCN4"
        const val PACKET: Byte = 0
        const val MEDIA: Byte = 1
        const val PING: Byte = 2
        const val MAX_FRAME = 4_096
        const val MAX_LINKS = 16
        const val MAX_QUEUE = 2_000
        const val MAX_MEDIA_WAITING = 8
        const val CONNECT_MS = 3_000
        const val PING_MS = 8_000L
        const val SILENCE_MS = 25_000
    }
}

package app.beacon.mesh.net

/** A direct connection to one neighbouring phone, over Bluetooth or Wi-Fi. */
interface MeshLink {
    val key: String

    /** Wi-Fi rather than Bluetooth. */
    val fast: Boolean get() = false

    /** Lower [priority] goes first. */
    fun send(bytes: ByteArray, priority: Int, onSent: () -> Unit = {})
}

/** [announcement] carries the person's keys, already checked against their signature. */
data class Peer(val id: Long, val name: String, val relays: Int, val lastSeen: Long, val announcement: Packet)

/**
 * The mesh itself: remembers what it has seen, delivers new packets, and passes them on to every
 * other neighbour. Knows nothing about Android or Bluetooth. Not thread-safe: use one thread.
 */
class MeshRouter(
    private val selfId: Long,
    private val now: () -> Long,
    private val listener: Listener,
) {
    interface Listener {
        fun onMessage(packet: Packet)
        fun onSos(packet: Packet)
        fun onReceipt(packet: Packet)


        /** An encrypted message or voice note, whether for us or only passing through. */
        fun onDirect(packet: Packet)

        /** Call setup meant for us. */
        fun onSignal(packet: Packet)

        /** A neighbour says how to reach it over Wi-Fi. */
        fun onWifiHello(packet: Packet)

        /** The people directly connected over Wi-Fi changed. */
        fun onWifiPeersChanged(peerIds: Set<Long>)

        /** Our own [Inventory] of what we don't need to be sent. */
        fun inventory(): List<Packet>
        fun onPeersChanged(peers: List<Peer>)
        fun onHandedOver(packetId: Long)
        fun onRelayed()

        /** Recent traffic to give a phone that has just come into range. */
        fun history(): List<Packet>

        /** Our own presence packet. */
        fun announcement(): Packet
    }

    private val links = LinkedHashMap<String, MeshLink>()
    private val linkPeer = HashMap<String, Long>()
    private val theirInventory = HashMap<String, HashSet<Long>>()
    private val synced = HashSet<String>()
    private var wifiPeers = emptySet<Long>()
    private val peers = LinkedHashMap<Long, Peer>()
    private val seen = object : LinkedHashMap<Long, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Unit>) = size > SEEN_LIMIT
    }

    fun markSeen(ids: Iterable<Long>) = ids.forEach { seen[it] = Unit }

    fun isLinkedTo(peerId: Long) = linkPeer.containsValue(peerId)

    fun linkUp(link: MeshLink) {
        links[link.key] = link
        val hello = listener.announcement()
        seen[hello.id] = Unit
        link.send(hello.encode(), hello.type.priority)
        listener.inventory().forEach { link.send(it.encode(), it.type.priority) }
    }

    /** Once per link, after the neighbour has said what it has. */
    private fun sync(link: MeshLink, peerId: Long, has: Set<Long>) {
        for (packet in listener.history()) {
            if (packet.id in has || packet.sender == peerId) continue
            val outgoing = if (packet.sender == selfId) packet else packet.nextHop() ?: continue
            link.send(outgoing.encode(), packet.type.priority) { listener.onHandedOver(packet.id) }
        }
    }

    /** The Wi-Fi link to this person, if there is one. */
    fun wifiLinkTo(peerId: Long): String? = links.values.firstOrNull { it.fast && linkPeer[it.key] == peerId }?.key
    fun peerOn(linkKey: String): Long? = linkPeer[linkKey]

    /** Tells every neighbour something that concerns only them. */
    fun tellNeighbours(packet: Packet) = links.values.forEach { it.send(packet.encode(), packet.type.priority) }

    private fun identify(linkKey: String, peerId: Long) {
        if (linkKey !in links || linkPeer.put(linkKey, peerId) == peerId) return
        publishWifiPeers()
    }

    private fun publishWifiPeers() {
        val now = links.values.filter { it.fast }.mapNotNull { linkPeer[it.key] }.toSet()
        if (now == wifiPeers) return
        wifiPeers = now
        listener.onWifiPeersChanged(now)
    }

    fun linkDown(key: String) {
        links.remove(key)
        theirInventory.remove(key)
        synced.remove(key)
        val peerId = linkPeer.remove(key) ?: return
        publishWifiPeers()
        // Still reachable another way? The next announcement will say so.
        if (!isLinkedTo(peerId) && peers.remove(peerId) != null) publishPeers()
    }

    /** Sends a packet that starts on this phone. */
    fun originate(packet: Packet) {
        seen[packet.id] = Unit
        broadcast(packet, except = null)
    }

    fun receive(linkKey: String, bytes: ByteArray) {
        val packet = Packet.decode(bytes) ?: return
        if (packet.sender == selfId) return
        if (packet.type.linkOnly) return receiveFromNeighbour(linkKey, packet)
        val fresh = packet.id !in seen
        val fromNeighbour = packet.type == PacketType.ANNOUNCE && packet.relays == 0 && linkPeer[linkKey] != packet.sender
        if (!fresh && !fromNeighbour) return
        // Checked before anything is remembered, so forgeries leave no trace.
        if (!packet.isAuthentic()) return
        if (fromNeighbour) identify(linkKey, packet.sender)
        if (!fresh) return
        seen[packet.id] = Unit

        // Pass it on first, so handling it here never delays someone else's call for help.
        // Something sealed for us goes no further.
        if (packet.recipient != selfId) packet.nextHop()?.let { if (broadcast(it, except = linkKey)) listener.onRelayed() }

        when (packet.type) {
            PacketType.ANNOUNCE -> {
                val known = peers[packet.sender]
                if (packet.body.size == Crypto.KEY_BYTES && (known == null || known.announcement.timestamp < packet.timestamp)) {
                    peers[packet.sender] = Peer(packet.sender, packet.name, packet.relays, now(), packet)
                    publishPeers()
                }
            }
            PacketType.MESSAGE -> listener.onMessage(packet)
            PacketType.SOS -> listener.onSos(packet)
            PacketType.SOS_RECEIPT -> listener.onReceipt(packet)
            PacketType.DIRECT, PacketType.VOICE -> listener.onDirect(packet)
            PacketType.SIGNAL -> if (packet.recipient == selfId) listener.onSignal(packet)
            PacketType.HAVE, PacketType.WIFI -> Unit
        }
    }

    private fun receiveFromNeighbour(linkKey: String, packet: Packet) {
        val link = links[linkKey] ?: return
        if (!packet.isAuthentic()) return
        identify(linkKey, packet.sender)
        if (packet.type == PacketType.WIFI) return listener.onWifiHello(packet)
        if (linkKey in synced) return
        val (ids, more) = Inventory.read(packet) ?: return
        val all = theirInventory.getOrPut(linkKey) { HashSet() }
        if (all.size < INVENTORY_LIMIT) all += ids
        if (more) return
        synced += linkKey
        theirInventory.remove(linkKey)
        sync(link, packet.sender, all)
    }

    fun dropStalePeers() {
        val cutoff = now() - PEER_TIMEOUT_MS
        if (peers.values.removeAll { it.lastSeen < cutoff }) publishPeers()
    }

    fun reset() {
        links.clear()
        linkPeer.clear()
        theirInventory.clear()
        synced.clear()
        publishWifiPeers()
        peers.clear()
        publishPeers()
    }

    private fun broadcast(packet: Packet, except: String?): Boolean {
        // Two phones can briefly share two links; never echo a packet to whoever wrote or passed it.
        val from = except?.let(linkPeer::get)
        val targets = links.values.filter {
            val peer = linkPeer[it.key]
            it.key != except && (peer == null || (peer != from && peer != packet.sender))
        }
        if (targets.isEmpty()) return false
        val bytes = packet.encode()
        val onWifi = targets.filter { it.fast }.mapNotNull { linkPeer[it.key] }
        targets.forEach {
            // Anything small goes both ways for certainty; voice notes would clog Bluetooth.
            if (packet.type == PacketType.VOICE && !it.fast && linkPeer[it.key] in onWifi) return@forEach
            it.send(bytes, packet.type.priority) { listener.onHandedOver(packet.id) }
        }
        return true
    }

    private fun publishPeers() =
        listener.onPeersChanged(peers.values.sortedWith(compareBy({ it.relays }, { it.name.lowercase() })))

    companion object {
        const val PEER_TIMEOUT_MS = 75_000L
        private const val SEEN_LIMIT = 5_000
        private const val INVENTORY_LIMIT = 5_000
    }
}

package app.beacon.mesh.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private var tick = 1L

/** A pretend phone. Traffic goes through a shared queue, like real asynchronous radio links. */
private class Phone(val label: String, val air: ArrayDeque<() -> Unit>) : MeshRouter.Listener {
    val me = Identity.generate()
    val id = me.id
    val inbox = mutableListOf<Packet>()
    val alerts = mutableListOf<Alert>()
    val receipts = mutableListOf<Packet>()
    val directs = mutableListOf<Packet>()
    val stored = mutableListOf<Packet>()
    val handedOver = mutableSetOf<Long>()
    var peers = emptyList<Peer>()
    var relayed = 0
    var clock = 0L
    val router = MeshRouter(id, { clock }, this)

    override fun onMessage(packet: Packet) { inbox += packet; stored += packet }
    override fun onPeersChanged(peers: List<Peer>) { this.peers = peers }
    override fun onHandedOver(packetId: Long) { handedOver += packetId }
    override fun onSos(packet: Packet) {
        val alert = Alert.from(packet)!!
        alerts += alert
        stored += packet
        router.originate(alert.receipt(me, tick++, label))
    }
    override fun onReceipt(packet: Packet) { receipts += packet }
    override fun onDirect(packet: Packet) { directs += packet; stored += packet }
    val signals = mutableListOf<Packet>()
    val wifi = mutableListOf<WifiHello>()
    var wifiPeers = emptySet<Long>()
    override fun onSignal(packet: Packet) { signals += packet }
    override fun onWifiHello(packet: Packet) { wifi += WifiHello.from(packet)!! }
    override fun onWifiPeersChanged(peerIds: Set<Long>) { wifiPeers = peerIds }
    override fun inventory() = Inventory.pack(me, tick++, stored.map { it.id })
    /** Everything put on the air towards this phone, by link and type. */
    val arrived = mutableListOf<Pair<Boolean, PacketType>>()
    override fun onRelayed() { relayed++ }
    override fun history() = stored.toList()
    override fun announcement() = Packet.create(PacketType.ANNOUNCE, me, tick++, label, me.boxKey)

    fun publish(packet: Packet) = packet.also { stored += it; router.originate(it) }
    fun say(text: String) = publish(message(me, text))
    fun whisper(to: Phone, text: String) =
        publish(Direct.text(me, label, to.id, to.me.boxKey, tick++, text)!!)
    fun texts() = inbox.map { it.text }

    fun connect(other: Phone, tag: String = "", wifi: Boolean = false) {
        router.linkUp(pipe(other, tag, wifi))
        other.router.linkUp(other.pipe(this, tag, wifi))
    }

    fun disconnect(other: Phone) {
        router.linkDown("${other.id}")
        other.router.linkDown("$id")
    }

    private fun pipe(to: Phone, tag: String, wifi: Boolean) = object : MeshLink {
        override val key = "${to.id}$tag"
        override val fast = wifi
        override fun send(bytes: ByteArray, priority: Int, onSent: () -> Unit) {
            to.arrived += wifi to Packet.decode(bytes)!!.type
            air += { onSent(); to.router.receive("$id$tag", bytes) }
        }
    }
}

private fun message(from: Identity, text: String, name: String = "x") =
    Packet.create(PacketType.MESSAGE, from, tick++, name, text.toByteArray())

class MeshTest {
    private val air = ArrayDeque<() -> Unit>()
    private fun phones(n: Int) = List(n) { Phone("P${it + 1}", air) }
    private fun settle() {
        var steps = 0
        while (air.isNotEmpty()) {
            check(++steps < 100_000) { "Traffic never settles" }
            air.removeFirst()()
        }
    }
    private fun chain(n: Int) = phones(n).also { it.zipWithNext { a, b -> a.connect(b) }; settle() }

    @Test fun `message hops through a phone in the middle`() {
        val (a, b, c) = chain(3)
        a.say("help"); settle()
        assertEquals(listOf("help"), b.texts())
        assertEquals(listOf("help"), c.texts())
        assertEquals(0, b.inbox.single().relays)
        assertEquals(1, c.inbox.single().relays)
    }

    @Test fun `fully connected group gets each message once`() {
        val all = phones(6)
        for (i in all.indices) for (j in i + 1 until all.size) all[i].connect(all[j])
        settle()
        all[0].say("hi"); settle()
        all.drop(1).forEach { assertEquals(1, it.inbox.size) }
        assertTrue(all[0].inbox.isEmpty())
    }

    @Test fun `double link between two phones does not echo`() {
        val (a, b) = phones(2)
        a.connect(b); a.connect(b, tag = "-again"); settle()
        val before = b.relayed
        a.say("once"); settle()
        assertEquals(1, b.inbox.size)
        assertEquals(before, b.relayed)
    }

    @Test fun `messages stop at the hop limit`() {
        val all = chain(10)
        all[0].say("far"); settle()
        assertEquals(1, all[7].inbox.size)
        assertEquals(0, all[8].inbox.size)
    }

    @Test fun `late arrival receives what was said earlier`() {
        val (a, b, c) = phones(3)
        val sent = a.say("before anyone was here")
        assertTrue(sent.id !in a.handedOver)
        a.connect(b); settle()
        assertTrue(sent.id in a.handedOver)
        a.disconnect(b)
        b.connect(c); settle()
        assertEquals(listOf("before anyone was here"), c.texts())
    }

    @Test fun `peers appear with distance, then leave`() {
        val (a, b, c) = chain(3)
        c.router.originate(c.announcement()); settle()
        assertEquals(listOf(b.id to 0, c.id to 1), a.peers.map { it.id to it.relays })
        assertArrayEquals(c.me.boxKey, a.peers.last().announcement.body)
        a.clock += MeshRouter.PEER_TIMEOUT_MS + 1
        a.router.dropStalePeers()
        assertTrue(a.peers.isEmpty())
        b.disconnect(c)
        assertEquals(listOf(a.id), b.peers.map { it.id })
    }

    // SOS

    @Test fun `sos crosses the mesh and receipts come back`() {
        val all = chain(4)
        val sos = Alert(all[0].id, "P1", AlertKind.TRAPPED, since = 5, time = 6, GeoFix(28.6, 77.2, 8f, 4), "2nd floor")
        all[0].publish(sos.toPacket(all[0].me)); settle()
        assertEquals(sos.copy(ttl = Packet.MAX_TTL - 2), all[3].alerts.single())
        val confirmed = all[0].receipts.filter { Alert.isReceiptFor(it, all[0].id, 5) }.map { it.sender }.toSet()
        assertEquals(all.drop(1).map { it.id }.toSet(), confirmed)
        assertTrue(all[0].receipts.none { Alert.isReceiptFor(it, all[0].id, 7) })
    }

    @Test fun `alert survives encoding and tolerates bad fields`() {
        val me = Identity.generate()
        val longest = Alert(
            me.id, "न".repeat(24), AlertKind.DANGER, Long.MAX_VALUE, 4,
            GeoFix(-89.123456789012, -179.123456789012, 1234.567f, Long.MAX_VALUE), "न".repeat(Alert.MAX_NOTE_CHARS),
        )
        assertEquals(longest, Alert.from(Packet.decode(longest.toPacket(me).encode())!!))
        fun parse(text: String) = Alert.from(Packet.create(PacketType.SOS, me, 3, "a", text.toByteArray()))
        assertNull(parse(""))
        assertNull(parse("9\n1\n\n"))
        assertNull(parse("1\nx\n\n"))
        for (place in listOf("91;0;1;1", "NaN;0;1;1", "1;Infinity;1;1", "1;2;-1;1", "1;2", "a;b;c;d")) {
            val alert = parse("1\n5\n$place\nhelp")!!
            assertNull(alert.fix)
            assertEquals("help", alert.note)
        }
    }

    // Private messages

    @Test fun `only the recipient can read a private message`() {
        val (a, b, c) = chain(3)
        val sent = a.whisper(c, "meet at the bridge"); settle()
        val opened = Direct.open(c.me, c.directs.single())!!
        assertEquals("meet at the bridge", opened.text)
        assertEquals("P1", opened.name)
        assertArrayEquals(a.me.boxKey, opened.boxKey)
        // The phone in the middle carried it but learns nothing.
        val carried = b.directs.single()
        assertEquals(sent.id, carried.id)
        assertNull(Direct.open(b.me, carried))
        val wire = carried.encode().toString(Charsets.ISO_8859_1)
        assertFalse(wire.contains("bridge"))
        assertFalse(wire.contains("P1"))
    }

    @Test fun `private message waits with a carrier and confirms delivery`() {
        val (a, b, c) = phones(3)
        a.connect(b); settle()
        val sent = a.whisper(c, "hello later"); settle()
        a.disconnect(b)
        b.connect(c); settle()
        val got = c.directs.single()
        assertEquals("hello later", Direct.open(c.me, got)!!.text)
        c.publish(Direct.delivered(c.me, "P3", a.id, a.me.boxKey, tick++, got.id)!!); settle()
        b.connect(a); settle()
        val confirmation = a.directs.map { Direct.open(a.me, it) }.single { it != null }!!
        assertEquals(Direct.Kind.DELIVERED, confirmation.kind)
        assertEquals(sent.id, confirmation.deliveredId)
    }

    @Test fun `delivered private message is not passed further`() {
        val (a, b, c) = chain(3)
        a.whisper(b, "just you"); settle()
        assertEquals(1, b.directs.size)
        assertTrue(c.directs.isEmpty())
    }

    @Test fun `length is hidden and the longest message fits`() {
        val (a, b) = phones(2)
        fun size(text: String) = Direct.text(a.me, "P1", b.id, b.me.boxKey, 1, text)!!.encode().size
        assertEquals(size("no"), size("yes, now"))
        val longest = Direct.text(a.me, "न".repeat(24), b.id, b.me.boxKey, 1, "न".repeat(500))!!
        assertTrue(Framing.split(longest.encode(), 0, 20).size <= 255)
        assertEquals("न".repeat(500), Direct.open(b.me, Packet.decode(longest.encode())!!)!!.text)
    }

    // Voice, calls and Wi-Fi

    @Test fun `reconnecting sends only what is missing`() {
        val (a, b) = phones(2)
        repeat(300) { a.say("m$it") }
        a.connect(b); settle()
        assertEquals(300, b.inbox.size)
        a.disconnect(b)
        a.say("new")
        b.arrived.clear()
        a.connect(b); settle()
        assertEquals(1, b.arrived.count { it.second == PacketType.MESSAGE })
        assertEquals("new", b.texts().last())
    }

    @Test fun `voice note arrives in parts and only over the faster link`() {
        val (a, b) = phones(2)
        a.connect(b); a.connect(b, tag = "-wifi", wifi = true); settle()
        assertEquals(setOf(b.id), a.wifiPeers)
        val sound = Random(1).nextBytes(33_000)
        val parts = VoicePart.split(77, 29_000, sound)
        for (part in parts) a.publish(Direct.voicePart(a.me, "न".repeat(24), b.id, b.me.boxKey, tick++, part)!!)
        settle()
        val got = b.directs.map { VoicePart.decode(Direct.open(b.me, it)!!.payload)!! }
        assertEquals(parts.size, got.size)
        assertArrayEquals(sound, got.shuffled().sortedBy { it.index }.map { it.data }.reduce(ByteArray::plus))
        assertTrue(b.arrived.filter { it.second == PacketType.VOICE }.all { it.first })
        a.disconnect(b)
        a.router.linkDown("${b.id}-wifi")
        assertTrue(a.wifiPeers.isEmpty())
    }

    @Test fun `wifi address is told to neighbours and no further`() {
        val (a, b, c) = chain(3)
        val address = java.net.InetAddress.getByName("192.168.43.1") as java.net.Inet4Address
        a.router.tellNeighbours(WifiHello(45710, listOf(address)).toPacket(a.me, 1)); settle()
        assertEquals(listOf(WifiHello(45710, listOf(address))), b.wifi)
        assertTrue(c.wifi.isEmpty())
    }

    @Test fun `call setup reaches only the person called and is not stored`() {
        val (a, b, c) = chain(3)
        val offer = CallSignal(CallSignal.Op.OFFER, 5, CallCrypto.publicKey(CallCrypto.newPrivateKey()))
        a.router.originate(Direct.call(a.me, "P1", c.id, c.me.boxKey, tick++, offer)!!); settle()
        assertTrue(b.signals.isEmpty())
        val got = CallSignal.decode(Direct.open(c.me, c.signals.single())!!.payload)!!
        assertEquals(CallSignal.Op.OFFER, got.op)
        assertArrayEquals(offer.key, got.key)
        assertTrue(b.stored.isEmpty())
    }

    @Test fun `call sound opens only once, unaltered, by the other side`() {
        val caller = Identity.generate(); val callee = Identity.generate()
        val one = CallCrypto.newPrivateKey(); val two = CallCrypto.newPrivateKey()
        fun side(mine: ByteArray, theirs: ByteArray, first: Boolean, id: Long = 9, to: Identity = callee) =
            CallCrypto.agree(id, mine, CallCrypto.publicKey(theirs), first, caller.signKey, to.signKey)!!
        val a = side(one, two, true); val b = side(two, one, false)
        val sound = ByteArray(640) { it.toByte() }
        val frame = a.seal(sound)
        assertNull(b.open(frame.copyOf().also { it[30] = (it[30] + 1).toByte() }))
        assertNull(a.open(frame))
        assertArrayEquals(sound, b.open(frame))
        assertNull(b.open(frame))
        assertArrayEquals(sound, a.open(b.seal(sound)))
        // A different call, or someone else in the middle, ends up with different keys.
        assertNull(side(two, one, false, id = 10).open(a.seal(sound)))
        assertNull(side(two, one, false, to = Identity.generate()).open(a.seal(sound)))
        assertNull(CallCrypto.agree(9, one, ByteArray(32), true, caller.signKey, callee.signKey))
    }

    @Test fun `heartbeat and sound sealed at once never share a number`() {
        val me = Identity.generate()
        val key = CallCrypto.newPrivateKey(); val theirs = CallCrypto.publicKey(CallCrypto.newPrivateKey())
        val crypto = CallCrypto.agree(9, key, theirs, true, me.signKey, me.signKey)!!
        val numbers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        List(4) {
            kotlin.concurrent.thread {
                repeat(2_000) { numbers += java.nio.ByteBuffer.wrap(crypto.seal(ByteArray(0))).getLong(8) }
            }
        }.forEach { it.join() }
        assertEquals(8_000, numbers.size)
    }

    @Test fun `wifi links carry packets and sound between real sockets`() {
        class Side(val id: Long) : LanTransport.Events {
            val up = java.util.concurrent.LinkedBlockingQueue<MeshLink>()
            val down = java.util.concurrent.LinkedBlockingQueue<String>()
            val bytes = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
            val media = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
            val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
            val lan = LanTransport(id, { worker.execute(it) }, this)
            override fun onLinkUp(link: MeshLink) { up += link }
            override fun onLinkDown(key: String) { down += key }
            override fun onBytes(key: String, bytes: ByteArray) { this.bytes += bytes }
            override fun onMedia(key: String, bytes: ByteArray) { media += bytes }
        }
        fun <T> java.util.concurrent.LinkedBlockingQueue<T>.next() = poll(5, java.util.concurrent.TimeUnit.SECONDS)
        val a = Side(1); val b = Side(2)
        a.lan.start(0); b.lan.start(0)
        try {
            val dead = java.net.InetSocketAddress("127.0.0.1", 1)
            a.lan.dial(2, listOf(dead, java.net.InetSocketAddress("127.0.0.1", b.lan.port)))
            val link = a.up.next()!!
            val back = b.up.next()!!
            assertTrue(a.lan.isLinkedTo(2) && b.lan.isLinkedTo(1))
            val sent = java.util.concurrent.CountDownLatch(1)
            link.send(ByteArray(2_000) { 7 }, 1) { sent.countDown() }
            assertArrayEquals(ByteArray(2_000) { 7 }, b.bytes.next())
            assertTrue(sent.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(b.lan.sendMedia(back.key, byteArrayOf(1, 2, 3)))
            assertArrayEquals(byteArrayOf(1, 2, 3), a.media.next())
            b.lan.stop()
            assertEquals(link.key, a.down.next())
            assertFalse(a.lan.isLinkedTo(2))
        } finally {
            a.lan.stop(); b.lan.stop()
        }
    }

    // Attacks

    @Test fun `changing any byte except the hop count is detected`() {
        val good = message(Identity.generate(), "send help to block 4", "Asha").encode()
        for (at in good.indices) {
            val bad = good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            val packet = Packet.decode(bad) ?: continue
            assertEquals("byte $at", at == 2, packet.isAuthentic())
        }
    }

    @Test fun `forged packets are ignored and do not block the real one`() {
        val (a, b) = chain(2)
        val real = message(a.me, "real")
        val forged = real.encode().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        b.router.receive("${a.id}", forged)
        assertTrue(b.inbox.isEmpty())
        b.router.receive("${a.id}", real.encode())
        assertEquals(listOf("real"), b.texts())
    }

    @Test fun `someone copying a name gets a different id and safety code`() {
        val (real, me) = phones(2)
        val fake = Identity.generate()
        assertNotEquals(real.id, message(fake, "hi", real.label).sender)
        assertEquals(Crypto.safetyCode(real.me.signKey, me.me.signKey), Crypto.safetyCode(me.me.signKey, real.me.signKey))
        assertNotEquals(Crypto.safetyCode(real.me.signKey, me.me.signKey), Crypto.safetyCode(fake.signKey, me.me.signKey))
        assertTrue(Crypto.safetyCode(real.me.signKey, me.me.signKey).matches(Regex("(\\d{5} ){5}\\d{5}")))
    }

    @Test fun `sealed message can not be re-signed or re-addressed by someone else`() {
        val (a, b) = phones(2)
        val thief = Identity.generate()
        val sent = Direct.text(a.me, "P1", b.id, b.me.boxKey, 7, "secret")!!
        val stolen = Packet.create(PacketType.DIRECT, thief, 7, "", sent.body)
        assertTrue(stolen.isAuthentic())
        assertNull(Direct.open(b.me, stolen))
        val replayedLater = Packet.create(PacketType.DIRECT, a.me, 8, "", sent.body)
        assertNull(Direct.open(b.me, replayedLater))
    }

    @Test fun `identity survives storage`() {
        val before = Identity.generate()
        val after = Identity.import(before.export())
        assertEquals(before.id, after.id)
        val sealed = Crypto.seal(before.boxKey, byteArrayOf(1), byteArrayOf(9))!!
        assertArrayEquals(byteArrayOf(9), after.open(byteArrayOf(1), sealed))
        assertNull(after.open(byteArrayOf(2), sealed))
    }

    // Encoding

    @Test fun `packet and framing survive every chunk size`() {
        val packet = message(Identity.generate(), "नमस्ते ".repeat(60), "Ásha 🙂")
        for (size in listOf(20, 100, 182, 500)) {
            val chunks = Framing.split(packet.encode(), 255, size)
            assertTrue(chunks.all { it.size <= size })
            val reassembler = Reassembler()
            val whole = chunks.mapNotNull(reassembler::accept).single()
            assertArrayEquals(packet.encode(), whole)
            val decoded = Packet.decode(whole)!!
            assertTrue(decoded.isAuthentic())
            assertEquals(packet.id, decoded.id)
            assertEquals(packet.text, decoded.text)
        }
    }

    @Test fun `lost chunk drops only that packet`() {
        val data = ByteArray(100) { it.toByte() }
        val reassembler = Reassembler()
        Framing.split(data, 1, 20).filterIndexed { i, _ -> i != 2 }.forEach { assertNull(reassembler.accept(it)) }
        assertArrayEquals(data, Framing.split(data, 2, 20).mapNotNull(reassembler::accept).single())
    }

    @Test fun `garbage never crashes the decoder`() {
        val random = Random(7)
        repeat(20_000) { Packet.decode(random.nextBytes(random.nextInt(0, 200))) }
        val good = message(Identity.generate(), "hello").encode()
        repeat(20_000) {
            val bad = good.copyOf(random.nextInt(0, good.size + 1))
            if (bad.isNotEmpty()) bad[random.nextInt(bad.size)] = random.nextInt().toByte()
            Packet.decode(bad)?.encode()
        }
    }
}

package app.beacon.mesh

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import app.beacon.mesh.data.ChatMessage
import app.beacon.mesh.data.Contact
import app.beacon.mesh.data.Delivery
import app.beacon.mesh.data.DirectMessage
import app.beacon.mesh.data.IdentityStore
import app.beacon.mesh.data.MessageStore
import app.beacon.mesh.net.Alert
import app.beacon.mesh.net.AlertKind
import app.beacon.mesh.net.BleTransport
import app.beacon.mesh.net.CallSignal
import app.beacon.mesh.net.Crypto
import app.beacon.mesh.net.Direct
import app.beacon.mesh.net.GeoFix
import app.beacon.mesh.net.Inventory
import app.beacon.mesh.net.LanTransport
import app.beacon.mesh.net.MeshLink
import app.beacon.mesh.net.MeshRouter
import app.beacon.mesh.net.Packet
import app.beacon.mesh.net.PacketType
import app.beacon.mesh.net.Peer
import app.beacon.mesh.net.VoicePart
import app.beacon.mesh.net.WifiHello
import app.beacon.mesh.voice.Call
import app.beacon.mesh.voice.Calls
import app.beacon.mesh.voice.VoiceNote
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class MeshStatus { PAUSED, NEEDS_PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, RUNNING }

/** The app's single source of truth: ties identity, storage, routing and Bluetooth together. */
class Mesh(private val context: Context) :
    MeshRouter.Listener, BleTransport.Events, LanTransport.Events, Calls.Host {
    private val prefs = context.getSharedPreferences("beacon", Context.MODE_PRIVATE)
    private val me = IdentityStore(context).load()
    private val store = MessageStore(context, legacyId = prefs.getLong("id", 0), selfId = me.id)
    private val handler = Handler(HandlerThread("mesh").apply { start() }.looper)

    val selfId: Long = me.id

    private val _name = MutableStateFlow(prefs.getString("name", "").orEmpty())
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    private val _status = MutableStateFlow(MeshStatus.PAUSED)
    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val _contacts = MutableStateFlow<Map<Long, Contact>>(emptyMap())
    private val _directs = MutableStateFlow<List<DirectMessage>>(emptyList())
    private val _publicUnread = MutableStateFlow(prefs.getInt("unread", 0))
    private val _wifiPeers = MutableStateFlow<Set<Long>>(emptySet())
    private val _relayed = MutableStateFlow(0)
    private val _loaded = MutableStateFlow(false)
    private val _mySos = MutableStateFlow<Alert?>(null)
    private val _receivedBy = MutableStateFlow<Map<Long, String>>(emptyMap())
    private val _alerts = MutableStateFlow<List<Alert>>(emptyList())
    private val _myFix = MutableStateFlow<GeoFix?>(null)
    private val _locationAllowed = MutableStateFlow(LocationSource.allowed(context))
    private val _locationOn = MutableStateFlow(isLocationOn())

    /** Empty until the person has finished the welcome screen. */
    val name = _name.asStateFlow()
    val enabled = _enabled.asStateFlow()
    val status = _status.asStateFlow()
    val peers = _peers.asStateFlow()
    val messages = _messages.asStateFlow()

    /** People we have a private chat with, by id. */
    val contacts = _contacts.asStateFlow()

    /** All private messages, oldest first. */
    val directs = _directs.asStateFlow()
    val publicUnread = _publicUnread.asStateFlow()

    /** People linked to us over Wi-Fi, who can be called. */
    val wifiPeers = _wifiPeers.asStateFlow()
    val relayed = _relayed.asStateFlow()
    val loaded = _loaded.asStateFlow()

    /** Our own latest status; an SOS is running while it is urgent. */
    val mySos = _mySos.asStateFlow()

    /** Who has confirmed receiving our current SOS, by id. */
    val receivedBy = _receivedBy.asStateFlow()

    /** Other people's latest status, urgent first. */
    val alerts = _alerts.asStateFlow()
    val myFix = _myFix.asStateFlow()
    val locationAllowed = _locationAllowed.asStateFlow()
    val locationOn = _locationOn.asStateFlow()

    /** Called for each new message from someone else. */
    var onIncoming: (ChatMessage) -> Unit = {}

    /** Called for each new private message, unless that chat is on screen. */
    var onIncomingDirect: (Contact, DirectMessage) -> Unit = { _, _ -> }

    /** The chat on screen right now: a person's id, [PUBLIC_CHAT], or null. */
    @Volatile
    private var viewing: Long? = null

    /** Signed packets to hand to phones we meet later, oldest first. Mesh thread only. */
    private val carried = LinkedHashMap<Long, Packet>()

    /** Called when someone starts or changes an SOS, or ends one. Not for repeats. */
    var onAlertChanged: (Alert) -> Unit = {}

    private val router = MeshRouter(selfId, System::currentTimeMillis, this)
    private val transport = BleTransport(context, selfId, handler, this)
    private val wifi = WifiTransport(context, selfId, handler, this) { tellWifiAddress() }
    val calls = Calls(context, handler, me, this)
    private val voiceFolder = File(context.filesDir, "voice").apply { mkdirs() }

    /** Called on every change to the current call, and with null when it is over. */
    var onCall: (Call?) -> Unit = {}
    var onMissed: (Call) -> Unit = {}
    private var serviceUp = false
    private val location = LocationSource(context, handler, ::onFix)
    private var viewingAlerts = false
    private val receiptSent = HashMap<Long, Pair<Long, Long>>()

    /** Call once, after the callbacks are set. Loads saved state and resumes an unfinished SOS. */
    fun start() {
        handler.post {
            val saved = store.recent(SHOWN_LIMIT)
            _messages.value = saved
            _directs.value = store.recentDirect(DIRECT_LIMIT)
            _contacts.value = store.contacts().associateBy { it.id }
            store.carried().sortedBy { it.timestamp }.forEach { carried[it.id] = it }
            pruneCarried()
            store.dropPartsBefore(System.currentTimeMillis() - KEEP_OWN_DIRECT_MS)
            router.markSeen(saved.map { it.id } + carried.keys)
            resendUnsigned(saved)
            val alerts = store.alerts()
            _alerts.value = alerts.filter { it.sender != selfId && it.isCurrent() }.sorted()
            alerts.firstOrNull { it.sender == selfId }?.let { own ->
                // An SOS survives the app being closed or killed.
                if (_mySos.compareAndSet(null, own) && own.urgent) {
                    _receivedBy.value = prefs.getStringSet("receipts", null).orEmpty()
                        .map { it.split(';', limit = 3) }
                        .filter { it.size == 3 && it[0] == "${own.since}" }
                        .associate { it[1].toLong() to it[2] }
                    updateLocation()
                    handler.post(sosBeat)
                }
            }
            _loaded.value = true
        }
        val radioChanges = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = refresh()
        }, radioChanges, ContextCompat.RECEIVER_EXPORTED)
    }

    // region Controls (any thread)

    fun setName(value: String) {
        val clean = value.cleanName()
        if (clean.isEmpty() || clean == _name.value) return
        prefs.edit { putString("name", clean) }
        _name.value = clean
        handler.post { announce() }
    }

    /** Starts, changes or ends our own SOS, or simply says we are safe. */
    fun sendAlert(kind: AlertKind, note: String) {
        val now = System.currentTimeMillis()
        val alert = Alert(
            sender = selfId, name = _name.value, kind = kind, since = now, time = now,
            fix = _myFix.value, note = note.trim().take(Alert.MAX_NOTE_CHARS),
        )
        _receivedBy.value = emptyMap()
        _mySos.value = alert
        if (kind.urgent && !_enabled.value) setEnabled(true)
        handler.post {
            updateLocation()
            handler.removeCallbacks(sosBeat)
            if (kind.urgent) sosBeat.run() else publish(alert)
        }
    }

    /** Location runs only during our own SOS or while the SOS screen is open. */
    fun setViewingAlerts(viewing: Boolean) {
        handler.post {
            viewingAlerts = viewing
            updateLocation()
        }
    }

    fun setEnabled(value: Boolean) {
        if (!value && _mySos.value?.urgent == true) return // Pausing would silence a call for help.
        prefs.edit { putBoolean("enabled", value) }
        _enabled.value = value
        syncService()
        refresh()
    }

    fun hasPermissions() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Starts or stops the background service to match the current settings. Call while visible. */
    fun syncService() {
        val intent = Intent(context, MeshService::class.java)
        if (_enabled.value && _name.value.isNotEmpty() && hasPermissions()) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.stopService(intent)
        }
    }

    fun onServiceRunning(running: Boolean) {
        handler.post {
            serviceUp = running
            apply()
        }
    }

    /** Re-checks permissions and radios, then starts or stops to match. */
    fun refresh() {
        handler.post { apply() }
    }

    fun send(text: String) {
        val clean = text.trim().take(Packet.MAX_TEXT_CHARS)
        if (clean.isEmpty()) return
        val time = System.currentTimeMillis()
        handler.post { sendPublic(clean, time) }
    }

    /** Encrypts for one person. Reaches them through other phones, now or later. */
    fun sendDirect(peerId: Long, text: String) {
        val clean = text.trim().take(Packet.MAX_TEXT_CHARS)
        if (clean.isEmpty()) return
        val time = System.currentTimeMillis()
        handler.post {
            val contact = ensureContact(peerId) ?: return@post
            val packet = Direct.text(me, _name.value, peerId, contact.boxKey, time, clean) ?: return@post
            val message = DirectMessage(packet.id, peerId, clean, time, mine = true, Delivery.WAITING)
            store.save(message)
            show(message)
            carry(packet)
            router.originate(packet)
        }
    }

    fun sendVoice(peerId: Long, note: VoiceNote) {
        val time = System.currentTimeMillis()
        handler.post {
            val contact = ensureContact(peerId) ?: return@post
            val id = SecureRandom().nextLong()
            val packets = VoicePart.split(id, note.durationMs, note.sound).map {
                Direct.voicePart(me, _name.value, peerId, contact.boxKey, time, it) ?: return@post
            }
            voiceFile(id).writeBytes(note.sound)
            val message = DirectMessage(
                id, peerId, VOICE_LABEL, time, mine = true, Delivery.WAITING, note.durationMs, packets.map { it.id },
            )
            store.save(message)
            show(message)
            packets.forEach(::carry)
            packets.forEach(router::originate)
        }
    }

    fun voiceFile(id: Long) = File(voiceFolder, "$id.amr")

    /** Says which chat is on screen, which also marks it as read. */
    fun setViewing(chat: Long?) {
        viewing = chat
        if (chat == null) return
        handler.post {
            if (chat == PUBLIC_CHAT) setPublicUnread(0)
            else ensureContact(chat)?.takeIf { it.unread > 0 }?.let { save(it.with(unread = 0)) }
        }
    }

    fun setVerified(peerId: Long, verified: Boolean) {
        handler.post { ensureContact(peerId)?.let { save(it.with(verified = verified)) } }
    }

    fun deleteChat(peerId: Long) {
        handler.post {
            carried.values.filter { it.sender == selfId && it.recipient == peerId }.forEach { drop(it.id) }
            _directs.value.filter { it.peer == peerId && it.voiceMs > 0 }.forEach { voiceFile(it.id).delete() }
            store.deleteChat(peerId)
            _directs.update { list -> list.filter { it.peer != peerId } }
            _contacts.update { it - peerId }
        }
    }

    /** The code both people compare in person. Null until we know their key. */
    fun safetyCode(peerId: Long): String? {
        val theirs = _contacts.value[peerId]?.signKey
            ?: _peers.value.firstOrNull { it.id == peerId }?.announcement?.senderKey ?: return null
        return Crypto.safetyCode(me.signKey, theirs)
    }

    // endregion
    // region Mesh thread

    private fun isLocationOn() =
        LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))

    private fun updateLocation() {
        _locationAllowed.value = LocationSource.allowed(context)
        _locationOn.value = isLocationOn()
        location.update(viewingAlerts || _mySos.value?.urgent == true)
    }

    private fun onFix(fix: GeoFix) {
        val first = _mySos.value?.fix == null
        _myFix.value = fix
        // Don't make people wait a minute to learn where the SOS is coming from.
        if (first && _mySos.value?.urgent == true) {
            handler.removeCallbacks(sosBeat)
            sosBeat.run()
        }
    }

    private val sosBeat = object : Runnable {
        override fun run() {
            val current = _mySos.value?.takeIf { it.urgent } ?: return
            val fresh = current.copy(
                time = System.currentTimeMillis(), name = _name.value,
                fix = _myFix.value ?: current.fix,
            )
            // Lost only if the person ended the SOS this very moment, which must win.
            if (!_mySos.compareAndSet(current, fresh)) return
            publish(fresh)
            handler.postDelayed(this, SOS_REPEAT_MS)
        }
    }

    private fun publish(alert: Alert) {
        store.save(alert)
        val packet = alert.toPacket(me)
        carry(packet)
        router.originate(packet)
    }

    private fun Alert.isCurrent() = System.currentTimeMillis() - time < CARRY_FOR_MS

    private fun List<Alert>.sorted() = sortedWith(compareBy({ !it.urgent }, { -it.time }))

    private fun apply() {
        updateLocation()
        val next = when {
            !_enabled.value -> MeshStatus.PAUSED
            !hasPermissions() -> MeshStatus.NEEDS_PERMISSION
            context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true ->
                MeshStatus.BLUETOOTH_OFF
            // Android 11 and older return no scan results while location is off.
            Build.VERSION.SDK_INT < 31 && !isLocationOn() -> MeshStatus.LOCATION_OFF
            !serviceUp -> MeshStatus.PAUSED
            else -> MeshStatus.RUNNING
        }
        if (next == _status.value) return
        _status.value = next
        handler.removeCallbacks(heartbeat)
        if (next == MeshStatus.RUNNING) {
            transport.start()
            wifi.start()
            handler.postDelayed(heartbeat, HEARTBEAT_MS)
        } else {
            transport.stop()
            wifi.stop()
            router.reset()
        }
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            router.dropStalePeers()
            announce()
            tellWifiAddress()
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    private fun tellWifiAddress() {
        wifi.hello()?.let { router.tellNeighbours(it.toPacket(me, System.currentTimeMillis())) }
    }

    private fun announce() {
        if (_name.value.isNotEmpty()) router.originate(announcement())
    }

    private fun show(message: ChatMessage) = _messages.update { list ->
        // Usually lands at the end; messages carried in from elsewhere slot into place.
        val at = list.indexOfLast { it.time <= message.time } + 1
        (list.subList(0, at) + message + list.subList(at, list.size)).takeLast(SHOWN_LIMIT)
    }

    private fun sendPublic(text: String, time: Long) {
        val packet = Packet.create(PacketType.MESSAGE, me, time, _name.value, text.toByteArray())
        val message = ChatMessage(
            id = packet.id, sender = selfId, name = _name.value, text = text, time = time,
            ttl = Packet.MAX_TTL, mine = true, handedOver = false,
        )
        store.save(message)
        show(message)
        carry(packet)
        router.originate(packet)
    }

    /** Messages still waiting from a version without signatures need signing before they can go. */
    private fun resendUnsigned(saved: List<ChatMessage>) {
        val cutoff = System.currentTimeMillis() - CARRY_FOR_MS
        for (old in saved) {
            if (!old.mine || old.handedOver || old.id in carried || old.time < cutoff) continue
            store.deleteMessage(old.id)
            _messages.update { list -> list.filter { it.id != old.id } }
            sendPublic(old.text, old.time)
        }
    }

    private fun show(message: DirectMessage) = _directs.update { list ->
        val at = list.indexOfLast { it.time <= message.time } + 1
        (list.subList(0, at) + message + list.subList(at, list.size)).takeLast(DIRECT_LIMIT)
    }

    private fun save(contact: Contact) {
        store.save(contact)
        _contacts.update { it + (contact.id to contact) }
    }

    /** The saved contact, or a new one from a person who is in reach. */
    private fun ensureContact(id: Long): Contact? = _contacts.value[id]
        ?: _peers.value.firstOrNull { it.id == id }?.let { peer ->
            val hello = peer.announcement
            Contact(id, hello.senderKey, hello.body, hello.timestamp, peer.name).also(::save)
        }

    private fun setPublicUnread(count: Int) {
        if (count == _publicUnread.value) return
        _publicUnread.value = count
        prefs.edit { putInt("unread", count) }
    }

    private fun carry(packet: Packet) {
        if (packet.type == PacketType.SOS) {
            // Only someone's latest status is worth carrying.
            carried.values.filter { it.type == PacketType.SOS && it.sender == packet.sender }.forEach { drop(it.id) }
        }
        carried[packet.id] = packet
        store.carry(packet)
        pruneCarried()
    }

    private fun drop(id: Long) {
        carried.remove(id)
        store.drop(id)
    }

    /** Limits age and volume, so a flood from one phone can't push out everyone else's messages. */
    private fun pruneCarried() {
        val now = System.currentTimeMillis()
        val expired = carried.values.filter {
            val own = it.sender == selfId && it.type.sealed
            now - it.timestamp > if (own) KEEP_OWN_DIRECT_MS else CARRY_FOR_MS
        }
        expired.forEach { drop(it.id) }
        val others = carried.values.filter { it.sender != selfId }
        // A voice note takes about 25 packets, so those get more room, separately from texts.
        fun room(type: PacketType, base: Int) = if (type == PacketType.VOICE) base * 2 else base
        val excess = others.groupBy { it.sender to it.type }
            .flatMap { (key, list) -> list.dropLast(room(key.second, CARRY_PER_SENDER)) } +
            others.groupBy { it.type }.flatMap { (type, list) -> list.dropLast(room(type, CARRY_PER_TYPE)) }
        excess.forEach { drop(it.id) }
    }

    override fun onDirect(packet: Packet) {
        if (packet.recipient != selfId) return carry(packet)
        if (store.wasHandled(packet.id)) return
        store.markHandled(packet.id)
        val opened = Direct.open(me, packet) ?: return
        val known = _contacts.value[packet.sender]
        if (known != null && !known.signKey.contentEquals(packet.senderKey)) return

        if (opened.kind == Direct.Kind.DELIVERED) {
            val id = opened.deliveredId ?: return
            // Only the person it was sent to can confirm it.
            if (_directs.value.none { it.id == id && it.peer == packet.sender && it.mine }) return
            setDelivery(id, Delivery.DELIVERED)
            drop(id)
            _directs.value.firstOrNull { it.id == id }?.parts?.forEach(::drop)
            return
        }

        var message = DirectMessage(
            packet.id, packet.sender, opened.text.trim().take(Packet.MAX_TEXT_CHARS),
            packet.timestamp.coerceIn(0, System.currentTimeMillis()), mine = false,
        )
        if (opened.kind == Direct.Kind.VOICE_PART) {
            val part = VoicePart.decode(opened.payload) ?: return
            // The sender picks this number, so it must not be able to replace another message.
            if (_directs.value.any { it.id == part.noteId }) return
            store.savePart(packet.sender, part, limit = 4 * VoicePart.MAX_PARTS)
            val sound = store.assemble(packet.sender, part.noteId, part.count) ?: return
            voiceFile(part.noteId).writeBytes(sound)
            message = message.copy(id = part.noteId, text = VOICE_LABEL, voiceMs = part.durationMs)
        }
        if (message.text.isEmpty()) return
        val name = opened.name.cleanName().ifEmpty { "Someone" }
        var contact = known ?: Contact(packet.sender, packet.senderKey, opened.boxKey, packet.timestamp, name)
        if (packet.timestamp > contact.updated) {
            contact = contact.with(boxKey = opened.boxKey, updated = packet.timestamp, name = name)
        }
        val onScreen = viewing == packet.sender
        save(if (onScreen) contact else contact.with(unread = contact.unread + 1))
        store.save(message)
        show(message)
        if (!onScreen) onIncomingDirect(contact, message)

        val confirmation = Direct.delivered(
            me, _name.value, packet.sender, contact.boxKey, System.currentTimeMillis(), message.id,
        ) ?: return
        carry(confirmation)
        router.originate(confirmation)
    }

    private fun setDelivery(id: Long, delivery: Delivery) {
        val message = _directs.value.firstOrNull { it.id == id && it.mine && it.delivery < delivery } ?: return
        val updated = message.copy(delivery = delivery)
        store.save(updated)
        _directs.update { list -> list.map { if (it.id == id) updated else it } }
    }

    override fun onSignal(packet: Packet) {
        // Remembered even across restarts, so a recorded call request can't make phones ring again.
        if (store.wasHandled(packet.id)) return
        store.markHandled(packet.id)
        val opened = Direct.open(me, packet) ?: return
        val signal = CallSignal.decode(opened.payload) ?: return
        val contact = ensureContact(packet.sender) ?: return
        if (!contact.signKey.contentEquals(packet.senderKey)) return
        calls.onSignal(packet.sender, contact.name, signal)
    }

    override fun onWifiHello(packet: Packet) {
        WifiHello.from(packet)?.let { wifi.offer(packet.sender, it) }
    }

    override fun onWifiPeersChanged(peerIds: Set<Long>) {
        _wifiPeers.value = peerIds
        calls.onWifiPeersChanged()
    }

    override fun onMedia(key: String, bytes: ByteArray) = calls.onMedia(bytes)

    override fun inventory(): List<Packet> {
        pruneCarried()
        val now = System.currentTimeMillis()
        return Inventory.pack(me, now, carried.keys + store.handledSince(now - CARRY_FOR_MS, HANDLED_LISTED))
    }

    override fun signKeyOf(peerId: Long) = _contacts.value[peerId]?.signKey
    override fun wifiLinkTo(peerId: Long) = router.wifiLinkTo(peerId)
    override fun sendMedia(linkKey: String, frame: ByteArray) = wifi.sendMedia(linkKey, frame)
    override fun onCallChanged(call: Call?) = onCall(call)
    override fun onMissedCall(call: Call) = onMissed(call)

    override fun sendSignal(peerId: Long, signal: CallSignal) {
        val contact = ensureContact(peerId) ?: return
        val now = System.currentTimeMillis()
        Direct.call(me, _name.value, peerId, contact.boxKey, now, signal)?.let(router::originate)
    }

    override fun onLinkUp(link: MeshLink) {
        router.linkUp(link)
        if (!link.fast) wifi.hello()?.let { hello ->
            val packet = hello.toPacket(me, System.currentTimeMillis())
            link.send(packet.encode(), packet.type.priority)
        }
    }
    override fun onLinkDown(key: String) = router.linkDown(key)
    override fun onBytes(key: String, bytes: ByteArray) = router.receive(key, bytes)
    override fun isLinkedTo(peerId: Long) = router.isLinkedTo(peerId)

    override fun announcement() =
        Packet.create(PacketType.ANNOUNCE, me, System.currentTimeMillis(), _name.value, me.boxKey)

    override fun history(): List<Packet> {
        pruneCarried()
        // Calls for help go first.
        return carried.values.sortedBy { it.type != PacketType.SOS }
    }

    override fun onMessage(packet: Packet) {
        val text = packet.text.trim()
        if (text.isEmpty()) return
        val message = ChatMessage(
            id = packet.id, sender = packet.sender, name = packet.name.cleanName().ifEmpty { "Someone" }, text = text,
            // A phone with a wrong clock must not pin its messages to the bottom forever.
            time = packet.timestamp.coerceIn(0, System.currentTimeMillis()),
            ttl = packet.ttl, mine = false, handedOver = false,
        )
        store.save(message)
        show(message)
        carry(packet)
        if (viewing != PUBLIC_CHAT) setPublicUnread(_publicUnread.value + 1)
        onIncoming(message)
    }

    override fun onSos(packet: Packet) {
        val received = Alert.from(packet) ?: return
        val now = System.currentTimeMillis()
        // A copy carried from far away may be older than what we already know.
        val known = _alerts.value.firstOrNull { it.sender == received.sender }
        if (known != null && known.time >= received.time) return
        val alert = received.copy(
            name = received.name.cleanName().ifEmpty { "Someone" },
            note = received.note.filterNot { it.isISOControl() },
        )
        if (!alert.isCurrent()) return
        store.save(alert)
        carry(packet)
        _alerts.update { list -> (list.filter { it.sender != alert.sender } + alert).filter { it.isCurrent() }.sorted() }

        val isNews = if (alert.urgent) known?.since != alert.since else known?.urgent == true
        if (isNews) onAlertChanged(alert)

        if (alert.urgent) {
            val (since, at) = receiptSent[alert.sender] ?: (0L to 0L)
            if (since != alert.since || now - at > RECEIPT_REPEAT_MS) {
                receiptSent[alert.sender] = alert.since to now
                router.originate(alert.receipt(me, now, _name.value))
            }
        }
    }

    override fun onReceipt(packet: Packet) {
        val mine = _mySos.value?.takeIf { it.urgent } ?: return
        if (!Alert.isReceiptFor(packet, selfId, mine.since)) return
        _receivedBy.update { it + (packet.sender to packet.name.cleanName().ifEmpty { "Someone" }) }
        val saved = _receivedBy.value.map { (id, name) -> "${mine.since};$id;$name" }.toSet()
        prefs.edit { putStringSet("receipts", saved) }
    }

    override fun onPeersChanged(peers: List<Peer>) {
        val clean = peers.map { it.copy(name = it.name.cleanName().ifEmpty { "Someone" }) }
        _peers.value = clean
        for (peer in clean) {
            val contact = _contacts.value[peer.id] ?: continue
            val hello = peer.announcement
            if (hello.timestamp <= contact.updated || !contact.signKey.contentEquals(hello.senderKey)) continue
            if (peer.name == contact.name && hello.body.contentEquals(contact.boxKey)) continue
            save(contact.with(boxKey = hello.body, updated = hello.timestamp, name = peer.name))
        }
    }

    override fun onHandedOver(packetId: Long) {
        setDelivery(packetId, Delivery.SENT)
        // A voice note counts as sent once its last part is.
        _directs.value.firstOrNull { it.parts.lastOrNull() == packetId }?.let { setDelivery(it.id, Delivery.SENT) }
        val message = _messages.value.firstOrNull { it.id == packetId && it.mine && !it.handedOver } ?: return
        val updated = message.copy(handedOver = true)
        store.save(updated)
        _messages.update { list -> list.map { if (it.id == packetId) updated else it } }
    }

    override fun onRelayed() = _relayed.update { it + 1 }

    // endregion

    companion object {
        private const val HEARTBEAT_MS = 20_000L
        private const val SOS_REPEAT_MS = 60_000L
        private const val RECEIPT_REPEAT_MS = 5 * 60_000L
        private const val SHOWN_LIMIT = 500
        private const val DIRECT_LIMIT = 2_000
        private const val HANDLED_LISTED = 1_000
        private const val VOICE_LABEL = "Voice message"
        private const val CARRY_PER_SENDER = 40
        private const val CARRY_PER_TYPE = 150
        private const val KEEP_OWN_DIRECT_MS = 7 * 24 * 60 * 60_000L

        /** Stands for the "Everyone nearby" chat wherever a person's id is expected. */
        const val PUBLIC_CHAT = 0L
        private const val CARRY_FOR_MS = 24 * 60 * 60_000L

        fun requiredPermissions(): List<String> = if (Build.VERSION.SDK_INT >= 31) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun String.cleanName() = filterNot { it.isISOControl() }.trim().take(Packet.MAX_NAME_CHARS)
    }
}

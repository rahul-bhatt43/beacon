package app.beacon.mesh.net

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.util.UUID

private class Chunk(val bytes: ByteArray, val onSent: (() -> Unit)?)
private class Waiting(val bytes: ByteArray, val onSent: () -> Unit)

/**
 * Finds nearby phones and keeps one Bluetooth LE connection to each.
 *
 * Every phone both advertises and scans. To avoid two phones connecting to each other twice, the
 * one with the higher id makes the call; the other steps in only if nothing happens for a while.
 *
 * All state lives on [handler]'s thread. Bluetooth callbacks arrive elsewhere and are posted to it.
 */
@SuppressLint("MissingPermission") // Mesh only starts this once permissions are granted.
class BleTransport(
    private val context: Context,
    private val selfId: Long,
    private val handler: Handler,
    private val events: Events,
) {
    interface Events {
        fun onLinkUp(link: MeshLink)
        fun onLinkDown(key: String)
        fun onBytes(key: String, bytes: ByteArray)
        fun isLinkedTo(peerId: Long): Boolean
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter = manager?.adapter

    private var running = false
    private var canAdvertise = false
    private var server: BluetoothGattServer? = null
    private var outbox: BluetoothGattCharacteristic? = null
    private val links = HashMap<String, Link>()
    private val serverMtu = HashMap<String, Int>()
    private val dialing = HashMap<String, ClientLink>()
    private val firstSeen = HashMap<Long, Long>()
    private val retryAfter = HashMap<String, Long>()

    fun start() {
        if (running || adapter?.isEnabled != true) return
        running = true
        openServer()
        startScan()
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(restartScan)
        guarded("stop") {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
            adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        }
        (links.values + dialing.values).toSet().forEach { guarded("close") { it.close() } }
        links.clear()
        dialing.clear()
        guarded("close server") { server?.close() }
        server = null
        serverMtu.clear()
        firstSeen.clear()
        retryAfter.clear()
    }

    // region Being found

    private fun openServer() = guarded("open server") {
        val characteristic = BluetoothGattCharacteristic(
            CHANNEL_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        characteristic.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            )
        )
        outbox = characteristic
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(characteristic)
        server = manager?.openGattServer(context, serverCallback)
        server?.addService(service)
    }

    private fun startAdvertising() = guarded("advertise") {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return@guarded
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        // The id goes in the scan response because both together exceed the 31-byte limit.
        val response = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(SERVICE_UUID), ByteBuffer.allocate(8).putLong(selfId).array())
            .build()
        advertiser.startAdvertising(settings, data, response, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) = post { canAdvertise = true }
        override fun onStartFailure(errorCode: Int) = post {
            canAdvertise = false
            Log.w(TAG, "Advertising failed: $errorCode")
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) = post { startAdvertising() }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = post {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                serverMtu.remove(device.address)
                drop("in:${device.address}")
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = post { serverMtu[device.address] = mtu }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor,
        ) = post {
            val on = links.containsKey("in:${device.address}")
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, if (on) ENABLE else DISABLE)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) = post {
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, value)
            if (descriptor.uuid != CCCD_UUID) return@post
            val key = "in:${device.address}"
            drop(key)
            // Subscribing is the caller's signal that it is ready to talk.
            if (value?.firstOrNull() == 1.toByte()) up(ServerLink(key, device))
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) = post {
            val ok = !preparedWrite && offset == 0 && value != null
            if (responseNeeded) {
                respond(device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, null)
            }
            if (ok) links["in:${device.address}"]?.received(value!!)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) = post {
            links["in:${device.address}"]?.written(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    private fun respond(device: BluetoothDevice, requestId: Int, status: Int, value: ByteArray?) =
        guarded("respond") { server?.sendResponse(device, requestId, status, 0, value) }

    // endregion
    // region Finding others

    private val restartScan = Runnable { if (running) startScan() }

    private fun startScan() {
        guarded("scan") {
            val scanner = adapter?.bluetoothLeScanner ?: return@guarded
            scanner.stopScan(scanCallback)
            scanner.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(),
                scanCallback,
            )
        }
        // Android quietly demotes scans that run too long, so start afresh now and then.
        handler.removeCallbacks(restartScan)
        handler.postDelayed(restartScan, SCAN_RESTART_MS)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = post { consider(result) }
        override fun onScanFailed(errorCode: Int) { Log.w(TAG, "Scan failed: $errorCode") }
    }

    private fun consider(result: ScanResult) {
        val address = result.device.address
        val now = SystemClock.elapsedRealtime()
        if (dialing.isNotEmpty() || "out:$address" in links || "in:$address" in links) return
        if (links.values.count { it is ClientLink } >= MAX_OUTGOING) return
        if (now < (retryAfter[address] ?: 0)) return

        val idBytes = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID))
        if (idBytes?.size == 8) {
            val peerId = ByteBuffer.wrap(idBytes).getLong()
            if (peerId == selfId || events.isLinkedTo(peerId)) return
            val since = firstSeen.getOrPut(peerId) { now }
            if (canAdvertise && selfId < peerId && now - since < CALL_ANYWAY_MS) return
        }
        dial(result.device)
    }

    private fun dial(device: BluetoothDevice) {
        val link = ClientLink("out:${device.address}", device)
        dialing[link.key] = link
        guarded("connect") {
            link.gatt = device.connectGatt(context, false, link.callback, BluetoothDevice.TRANSPORT_LE)
        }
        handler.postDelayed({ if (dialing[link.key] === link) link.fail("timed out") }, DIAL_TIMEOUT_MS)
    }

    // endregion
    // region Links

    private fun up(link: Link) {
        links[link.key] = link
        Log.i(TAG, "Link up ${link.key} mtu=${link.mtu}")
        events.onLinkUp(link)
    }

    private fun drop(key: String) {
        val link = links.remove(key) ?: return
        Log.i(TAG, "Link down $key")
        link.shutQueue()
        events.onLinkDown(key)
    }

    /** Android allows one outstanding write per connection, so each link queues its chunks. */
    private abstract inner class Link(final override val key: String) : MeshLink {
        abstract val mtu: Int
        abstract fun writeChunk(chunk: ByteArray): Boolean
        abstract fun close()

        /** Whole packets by priority, and the chunks of the one being sent. */
        private val waiting = java.util.TreeMap<Int, ArrayDeque<Waiting>>()
        private val queue = ArrayDeque<Chunk>()
        private val reassembler = Reassembler()
        private var sequence = 0
        private var inFlight = false
        private var failures = 0
        private var shut = false
        private val retry = Runnable { pump() }
        private val watchdog = Runnable { giveUp() }

        override fun send(bytes: ByteArray, priority: Int, onSent: () -> Unit) {
            val line = waiting.getOrPut(priority) { ArrayDeque() }
            if (shut || line.size >= MAX_WAITING) return
            line += Waiting(bytes, onSent)
            pump()
        }

        private fun loadNext() {
            val next = waiting.values.firstOrNull { it.isNotEmpty() }?.removeFirst() ?: return
            val chunks = Framing.split(next.bytes, sequence++ and 0xFF, minOf(mtu - 3, MAX_ATTRIBUTE))
            chunks.forEachIndexed { i, chunk -> queue += Chunk(chunk, next.onSent.takeIf { i == chunks.lastIndex }) }
        }

        private fun pump() {
            if (inFlight || shut) return
            if (queue.isEmpty()) loadNext()
            val next = queue.firstOrNull() ?: return
            inFlight = true
            if (guarded("write") { writeChunk(next.bytes) } == true) {
                handler.postDelayed(watchdog, WRITE_TIMEOUT_MS)
            } else {
                inFlight = false
                retryOrGiveUp()
            }
        }

        fun written(ok: Boolean) {
            if (!inFlight) return
            inFlight = false
            handler.removeCallbacks(watchdog)
            if (!ok) return retryOrGiveUp()
            failures = 0
            queue.removeFirst().onSent?.invoke()
            pump()
        }

        private fun retryOrGiveUp() {
            if (++failures > 5) giveUp() else handler.postDelayed(retry, 100L * failures)
        }

        private fun giveUp() {
            guarded("close") { close() }
            drop(key)
        }

        fun received(chunk: ByteArray) {
            reassembler.accept(chunk)?.let { events.onBytes(key, it) }
        }

        fun shutQueue() {
            shut = true
            queue.clear()
            waiting.clear()
            handler.removeCallbacks(retry)
            handler.removeCallbacks(watchdog)
        }
    }

    /** They connected to us; we answer with notifications. */
    private inner class ServerLink(key: String, val device: BluetoothDevice) : Link(key) {
        override val mtu get() = serverMtu[device.address] ?: DEFAULT_MTU
        override fun close() { server?.cancelConnection(device) }

        @Suppress("DEPRECATION")
        override fun writeChunk(chunk: ByteArray): Boolean {
            val server = server ?: return false
            val channel = outbox ?: return false
            if (Build.VERSION.SDK_INT >= 33) {
                return server.notifyCharacteristicChanged(device, channel, false, chunk) == BluetoothStatusCodes.SUCCESS
            }
            channel.value = chunk
            return server.notifyCharacteristicChanged(device, channel, false)
        }
    }

    /** We connected to them; we write to their characteristic. */
    private inner class ClientLink(key: String, val device: BluetoothDevice) : Link(key) {
        var gatt: BluetoothGatt? = null
        override var mtu = DEFAULT_MTU
        private var channel: BluetoothGattCharacteristic? = null
        private var closed = false
        private var discovering = false
        private var subscribeAttempts = 0

        override fun close() {
            closed = true
            val old = gatt ?: return
            gatt = null
            old.disconnect()
            // Closing at once can cancel the disconnect and leave the other phone holding a dead link.
            handler.postDelayed({ guarded("close") { old.close() } }, CLOSE_DELAY_MS)
        }

        /** Ignores callbacks that arrive after this link was given up. */
        private fun live(block: () -> Unit) = post { if (!closed) block() }

        private fun discover() {
            if (closed || discovering) return
            discovering = true
            if (guarded("discover") { gatt?.discoverServices() } != true) fail("could not discover")
        }

        fun fail(why: String) {
            if (closed) return
            Log.i(TAG, "$key $why")
            guarded("close") { close() }
            dialing.remove(key)
            retryAfter[device.address] = SystemClock.elapsedRealtime() + RETRY_MS
            drop(key)
        }

        @Suppress("DEPRECATION")
        override fun writeChunk(chunk: ByteArray): Boolean {
            val gatt = gatt ?: return false
            val channel = channel ?: return false
            val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (Build.VERSION.SDK_INT >= 33) {
                return gatt.writeCharacteristic(channel, chunk, type) == BluetoothStatusCodes.SUCCESS
            }
            channel.writeType = type
            channel.value = chunk
            return gatt.writeCharacteristic(channel)
        }

        @Suppress("DEPRECATION")
        private fun subscribe(gatt: BluetoothGatt): Boolean {
            val found = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHANNEL_UUID) ?: return false
            val descriptor = found.getDescriptor(CCCD_UUID) ?: return false
            channel = found
            if (!gatt.setCharacteristicNotification(found, true)) return false
            if (Build.VERSION.SDK_INT >= 33) {
                return gatt.writeDescriptor(descriptor, ENABLE) == BluetoothStatusCodes.SUCCESS
            }
            descriptor.value = ENABLE
            return gatt.writeDescriptor(descriptor)
        }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = live {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    // Android may stay silent if an earlier connection already agreed a size.
                    guarded("mtu") { gatt.requestMtu(517) }
                    handler.postDelayed({ discover() }, MTU_WAIT_MS)
                } else {
                    fail("disconnected, status $status")
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, newMtu: Int, status: Int) = live {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
                discover()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = live {
                if (guarded("subscribe") { subscribe(gatt) } != true) fail("is not a Beacon phone")
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
                live {
                    if (dialing[key] !== this@ClientLink) return@live
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        // Happens when the other app restarted and our cached view of it is stale.
                        if (++subscribeAttempts >= 3) return@live fail("refused subscription, status $status")
                        Log.i(TAG, "$key subscription status $status, looking again")
                        discovering = false
                        return@live discover()
                    }
                    dialing.remove(key)
                    up(this@ClientLink)
                }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
                live { written(status == BluetoothGatt.GATT_SUCCESS) }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
                live { received(value) }

            @Deprecated("Used before Android 13")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT >= 33) return
                val value = c.value?.copyOf() ?: return
                live { received(value) }
            }
        }
    }

    // endregion

    private fun post(block: () -> Unit) {
        handler.post { if (running) block() }
    }

    /** Bluetooth can be switched off or a permission revoked between any two calls. */
    private inline fun <T> guarded(what: String, block: () -> T): T? = try {
        block()
    } catch (e: SecurityException) {
        Log.w(TAG, "$what: permission missing", e); null
    } catch (e: IllegalStateException) {
        Log.w(TAG, "$what: Bluetooth is off", e); null
    }

    companion object {
        private const val TAG = "BeaconBle"
        val SERVICE_UUID: UUID = UUID.fromString("7b1f0a10-5c3e-4d1a-9e57-be4c0a5e0001")
        val CHANNEL_UUID: UUID = UUID.fromString("7b1f0a10-5c3e-4d1a-9e57-be4c0a5e0002")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val ENABLE = byteArrayOf(1, 0)
        private val DISABLE = byteArrayOf(0, 0)
        private const val DEFAULT_MTU = 23
        private const val MAX_ATTRIBUTE = 512
        private const val MAX_OUTGOING = 5
        private const val MAX_WAITING = 1_000
        private const val SCAN_RESTART_MS = 8 * 60_000L
        private const val CALL_ANYWAY_MS = 20_000L
        private const val DIAL_TIMEOUT_MS = 20_000L
        private const val WRITE_TIMEOUT_MS = 10_000L
        private const val RETRY_MS = 8_000L
        private const val MTU_WAIT_MS = 2_500L
        private const val CLOSE_DELAY_MS = 500L
    }
}

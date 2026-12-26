package app.beacon.mesh.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import app.beacon.mesh.net.CallCrypto
import app.beacon.mesh.net.CallSignal
import app.beacon.mesh.net.CallSignal.Op
import app.beacon.mesh.net.Identity
import java.security.SecureRandom
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Call(
    val id: Long,
    val peerId: Long,
    val name: String,
    val incoming: Boolean,
    val phase: Phase = Phase.RINGING,
    /** Outgoing: their phone has confirmed that it is ringing. */
    val reached: Boolean = false,
    /** On [SystemClock.elapsedRealtime]. */
    val connectedAt: Long = 0,
    val muted: Boolean = false,
    val speaker: Boolean = false,
    val outcome: String = "",
) {
    enum class Phase { RINGING, ACTIVE, ENDED }
}

/** One call at a time, between two phones that are directly linked over Wi-Fi. */
class Calls(
    private val context: Context,
    private val handler: Handler,
    private val me: Identity,
    private val host: Host,
) {
    interface Host {
        fun signKeyOf(peerId: Long): ByteArray?
        fun sendSignal(peerId: Long, signal: CallSignal)
        fun wifiLinkTo(peerId: Long): String?
        fun sendMedia(linkKey: String, frame: ByteArray): Boolean
        fun onCallChanged(call: Call?)
        fun onMissedCall(call: Call)
    }

    private val _call = MutableStateFlow<Call?>(null)
    val call = _call.asStateFlow()

    private val random = SecureRandom()
    private var privateKey: ByteArray? = null
    private var theirKey: ByteArray? = null
    private var ringback: ToneGenerator? = null

    @Volatile
    private var crypto: CallCrypto? = null

    @Volatile
    private var audio: CallAudio? = null

    @Volatile
    private var linkKey: String? = null

    /** When the other phone was last heard, by [SystemClock.elapsedRealtime]. */
    @Volatile
    private var heardAt = 0L

    fun start(peerId: Long, name: String) = handler.post {
        if (busy() || host.wifiLinkTo(peerId) == null) return@post
        val key = CallCrypto.newPrivateKey()
        privateKey = key
        val call = Call(random.nextLong(), peerId, name, incoming = false)
        change(call)
        host.sendSignal(peerId, CallSignal(Op.OFFER, call.id, CallCrypto.publicKey(key)))
        handler.postDelayed(ringTimeout, RING_MS)
    }

    fun answer() = handler.post { answerNow() }

    fun hangUp() = handler.post {
        val call = _call.value?.takeIf { it.phase != Call.Phase.ENDED } ?: return@post
        host.sendSignal(call.peerId, CallSignal(Op.END, call.id))
        finish(if (call.phase == Call.Phase.RINGING && call.incoming) "Declined" else "Call ended")
    }

    fun setMuted(muted: Boolean) = handler.post {
        audio?.muted = muted
        _call.value?.let { change(it.copy(muted = muted)) }
    }

    fun setSpeaker(on: Boolean) = handler.post {
        audio?.setSpeaker(on)
        _call.value?.let { change(it.copy(speaker = on)) }
    }

    // Below: mesh thread only, apart from onMedia.

    fun onSignal(peerId: Long, name: String, signal: CallSignal) {
        val current = _call.value?.takeIf { it.phase != Call.Phase.ENDED }
        if (signal.op == Op.OFFER) return onOffer(peerId, name, signal, current)
        if (current == null || current.id != signal.callId || current.peerId != peerId) return
        when (signal.op) {
            Op.OFFER -> Unit
            Op.RINGING -> if (!current.incoming && !current.reached) {
                change(current.copy(reached = true))
                ringback = try {
                    ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) }
                } catch (_: RuntimeException) {
                    null // Every tone slot is taken; the screen says it is ringing.
                }
            }
            Op.ANSWER -> if (!current.incoming && current.phase == Call.Phase.RINGING) {
                theirKey = signal.key
                connect(current)
            }
            Op.BUSY -> finish("${current.name} is on another call")
            Op.END -> {
                val missed = current.incoming && current.phase == Call.Phase.RINGING
                finish(if (!current.incoming && current.phase == Call.Phase.RINGING) "Not available" else "Call ended")
                if (missed) host.onMissedCall(current)
            }
        }
    }

    private fun onOffer(peerId: Long, name: String, signal: CallSignal, current: Call?) {
        if (host.wifiLinkTo(peerId) == null) return host.sendSignal(peerId, CallSignal(Op.END, signal.callId))
        val bothCalling = current != null && !current.incoming && current.peerId == peerId &&
            current.phase == Call.Phase.RINGING
        if (current != null && !bothCalling) return host.sendSignal(peerId, CallSignal(Op.BUSY, signal.callId))
        // Both called each other at the same moment: the higher id's call stands, the other joins it.
        if (bothCalling && me.id > peerId) return
        stopRinging()
        theirKey = signal.key
        change(Call(signal.callId, peerId, name, incoming = true))
        if (bothCalling) return answerNow()
        host.sendSignal(peerId, CallSignal(Op.RINGING, signal.callId))
        handler.postDelayed(ringTimeout, RING_MS)
    }

    private fun answerNow() {
        val call = _call.value?.takeIf { it.incoming && it.phase == Call.Phase.RINGING } ?: return
        val key = CallCrypto.newPrivateKey()
        privateKey = key
        host.sendSignal(call.peerId, CallSignal(Op.ANSWER, call.id, CallCrypto.publicKey(key)))
        connect(call)
    }

    private fun connect(call: Call) {
        stopRinging()
        val theirSignKey = host.signKeyOf(call.peerId)
        val link = host.wifiLinkTo(call.peerId)
        val mine = privateKey
        val theirs = theirKey
        val keys = if (theirSignKey == null || mine == null || theirs == null) null else CallCrypto.agree(
            call.id, mine, theirs, !call.incoming,
            callerSignKey = if (call.incoming) theirSignKey else me.signKey,
            calleeSignKey = if (call.incoming) me.signKey else theirSignKey,
        )
        privateKey = null
        theirKey = null
        if (keys == null || link == null) {
            host.sendSignal(call.peerId, CallSignal(Op.END, call.id))
            return finish("Couldn't connect")
        }
        linkKey = link
        crypto = keys
        // First, so that Android already counts us as a call when the microphone opens.
        change(call.copy(phase = Call.Phase.ACTIVE, connectedAt = SystemClock.elapsedRealtime()))
        heardAt = SystemClock.elapsedRealtime()
        handler.postDelayed(pulse, PULSE_MS)
        audio = CallAudio(context) { sound -> linkKey?.let { host.sendMedia(it, keys.seal(sound)) } }.also { it.start() }
        Log.i(TAG, "Call connected")
    }

    /** On a network thread. */
    fun onMedia(frame: ByteArray) {
        val keys = crypto ?: return
        val sound = synchronized(keys) { keys.open(frame) } ?: return
        heardAt = SystemClock.elapsedRealtime()
        if (sound.isNotEmpty()) audio?.play(sound)
    }

    fun onWifiPeersChanged() {
        val call = _call.value?.takeIf { it.phase != Call.Phase.ENDED } ?: return
        val link = host.wifiLinkTo(call.peerId)
        // Wi-Fi often comes back within seconds, on a new link, and the call carries on.
        if (link != null && linkKey != null) linkKey = link
    }

    /** Proves to the other phone that we are still in the call, even when muted, and expects the same. */
    private val pulse = object : Runnable {
        override fun run() {
            val keys = crypto ?: return
            if (SystemClock.elapsedRealtime() - heardAt > LOST_MS) return lost()
            linkKey?.let { host.sendMedia(it, keys.seal(ByteArray(0))) }
            handler.postDelayed(this, PULSE_MS)
        }
    }

    private fun lost() {
        // Their phone may not have noticed yet, and Bluetooth can still tell it.
        _call.value?.let { host.sendSignal(it.peerId, CallSignal(Op.END, it.id)) }
        finish("Connection lost")
    }

    private val ringTimeout = Runnable {
        val call = _call.value?.takeIf { it.phase == Call.Phase.RINGING } ?: return@Runnable
        host.sendSignal(call.peerId, CallSignal(Op.END, call.id))
        finish("No answer")
        if (call.incoming) host.onMissedCall(call)
    }

    private fun busy() = _call.value.let { it != null && it.phase != Call.Phase.ENDED }

    private fun stopRinging() {
        handler.removeCallbacks(ringTimeout)
        // Android can take seconds to stop a tone, and the call must not wait for that.
        ringback?.let { tone -> thread(name = "ringback-off") { tone.release() } }
        ringback = null
    }

    private fun finish(outcome: String) {
        val call = _call.value?.takeIf { it.phase != Call.Phase.ENDED } ?: return
        stopRinging()
        handler.removeCallbacks(pulse)
        crypto = null
        linkKey = null
        privateKey = null
        theirKey = null
        audio?.stop()
        audio = null
        val ended = call.copy(phase = Call.Phase.ENDED, outcome = outcome)
        change(ended)
        // Leave the outcome readable for a moment before the screen closes.
        handler.postDelayed({ if (_call.value == ended) change(null) }, 1_800)
    }

    private fun change(call: Call?) {
        _call.value = call
        host.onCallChanged(call)
    }

    private companion object {
        const val TAG = "BeaconCall"
        const val RING_MS = 45_000L
        const val LOST_MS = 8_000L
        const val PULSE_MS = 2_000L
    }
}

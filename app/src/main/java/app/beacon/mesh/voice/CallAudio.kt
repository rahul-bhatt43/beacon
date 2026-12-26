package app.beacon.mesh.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Microphone and speaker for one call. Plain 16 kHz sound: Wi-Fi has room, and it adds no delay. */
class CallAudio(private val context: Context, private val send: (ByteArray) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(SPEECH).build()
    private val nearEar = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "beacon:ear").apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION") // The replacement mode is ignored by older versions.
    private val wifiAwake = context.getSystemService(WifiManager::class.java).createWifiLock(
        if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
        "beacon:call",
    ).apply { setReferenceCounted(false) }

    // For the log line after each call, to tell a silent microphone from a bad network.
    private val sent = AtomicInteger()
    private val heard = AtomicInteger()
    private val skipped = AtomicInteger()
    private val gaps = AtomicInteger()
    private val incoming = ConcurrentLinkedQueue<ByteArray>()

    @Volatile
    private var running = false

    @Volatile
    var muted = false

    @SuppressLint("WakelockTimeout") // Held exactly as long as the call.
    fun start() {
        running = true
        audio.requestAudioFocus(focus)
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(false)
        wifiAwake.acquire()
        thread(name = "call-mic") { captureLoop() }
        thread(name = "call-ear") { playLoop() }
    }

    @Suppress("DEPRECATION")
    fun stop() {
        if (!running) return
        running = false
        if (nearEar.isHeld) nearEar.release()
        if (wifiAwake.isHeld) wifiAwake.release()
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else audio.isSpeakerphoneOn = false
        audio.mode = AudioManager.MODE_NORMAL
        audio.abandonAudioFocusRequest(focus)
        Log.i(TAG, "Sound frames: sent $sent, heard $heard, skipped $skipped, gaps $gaps")
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    fun setSpeaker(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 31) {
            val speaker = audio.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            // Clearing returns to the earpiece, or to a headset if one is connected.
            if (on && speaker != null) audio.setCommunicationDevice(speaker) else audio.clearCommunicationDevice()
        } else {
            audio.isSpeakerphoneOn = on
        }
        // Turns the screen off against the cheek, but not while the phone lies on a table.
        if (on) { if (nearEar.isHeld) nearEar.release() } else nearEar.acquire()
    }

    /** One frame of sound from the other side. Any thread. */
    fun play(frame: ByteArray) {
        if (!running || frame.size > FRAME_BYTES * 4 || frame.size % 2 != 0) return
        incoming += frame
        // After a stall, skip ahead instead of talking with a delay for the rest of the call.
        if (incoming.size > MAX_WAITING) while (incoming.size > PREBUFFER) {
            incoming.poll()
            skipped.incrementAndGet()
        }
    }

    @SuppressLint("MissingPermission") // Calls ask for the microphone before they connect.
    private fun captureLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val smallest = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(smallest, FRAME_BYTES * 4),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "No microphone", e)
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) return record.release()
        val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId) else null
        val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId) else null
        echo?.enabled = true
        noise?.enabled = true
        try {
            record.startRecording()
            val frame = ByteArray(FRAME_BYTES)
            while (running) {
                val read = record.read(frame, 0, frame.size)
                if (read < 0) break
                if (read > 0 && !muted) {
                    send(frame.copyOf(read - read % 2))
                    sent.incrementAndGet()
                }
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Microphone stopped", e)
        } finally {
            echo?.release()
            noise?.release()
            record.release()
        }
    }

    private fun playLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val smallest = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(SPEECH)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(smallest, FRAME_BYTES * 2))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        try {
            track.play()
            // Gather a few frames first, so small network hiccups aren't heard.
            var gathering = true
            while (running) {
                if (gathering && incoming.size < PREBUFFER) {
                    Thread.sleep(5)
                    continue
                }
                val frame = incoming.poll()
                gathering = frame == null
                if (frame == null) gaps.incrementAndGet() else {
                    track.write(frame, 0, frame.size)
                    heard.incrementAndGet()
                }
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Speaker stopped", e)
        } finally {
            track.release()
            incoming.clear()
        }
    }

    private companion object {
        const val TAG = "BeaconCall"
        const val RATE = 16_000
        const val FRAME_BYTES = 640 // 20 ms
        const val PREBUFFER = 3
        const val MAX_WAITING = 12
        val SPEECH: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

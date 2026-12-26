package app.beacon.mesh.voice

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.beacon.mesh.net.VoicePart
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class VoiceNote(val sound: ByteArray, val durationMs: Int)

/** Records about 1.1 KB per second: clear speech, small enough to hop over Bluetooth. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var startedAt = 0L
    private val file = File(context.cacheDir, "recording.amr")

    /** False if the microphone is unavailable, for example during a phone call. */
    fun start(): Boolean {
        cancel()
        @Suppress("DEPRECATION")
        val new = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        return try {
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.AMR_WB)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.AMR_WB)
            new.setAudioSamplingRate(16_000)
            new.setAudioEncodingBitRate(8_850)
            new.setMaxDuration(VoicePart.MAX_DURATION_MS)
            new.setOutputFile(file.path)
            new.prepare()
            new.start()
            startedAt = SystemClock.elapsedRealtime()
            recorder = new
            true
        } catch (e: Exception) {
            Log.w(TAG, "Can't record", e)
            new.release()
            false
        }
    }

    /** Null if there was nothing worth keeping. */
    fun finish(): VoiceNote? {
        val current = recorder ?: return null
        recorder = null
        val duration = (SystemClock.elapsedRealtime() - startedAt).toInt().coerceAtMost(VoicePart.MAX_DURATION_MS)
        val ok = try {
            current.stop()
            true
        } catch (_: RuntimeException) {
            false // Android's way of saying that no sound was captured.
        }
        current.release()
        val sound = if (ok && duration >= 500) file.readBytes() else null
        file.delete()
        return sound?.takeIf { it.isNotEmpty() && it.size <= VoicePart.MAX_PARTS * VoicePart.MAX_DATA }
            ?.let { VoiceNote(it, duration) }
    }

    fun cancel() {
        recorder?.release()
        recorder = null
        file.delete()
    }

    private companion object { const val TAG = "BeaconVoice" }
}

/** Plays one voice note at a time. Main thread only. */
object VoicePlayer {
    data class Playing(val id: Long, val progress: Float)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing = _playing.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    fun toggle(id: Long, file: File) {
        val same = _playing.value?.id == id
        stop()
        if (same) return
        val new = MediaPlayer()
        try {
            new.setDataSource(file.path)
            new.setOnCompletionListener { stop() }
            new.setOnErrorListener { _, _, _ -> stop(); true }
            new.prepare()
            new.start()
        } catch (e: IOException) {
            Log.w("BeaconVoice", "Can't play", e)
            return new.release()
        } catch (e: IllegalStateException) {
            return new.release()
        }
        player = new
        _playing.value = Playing(id, 0f)
        main.post(progress)
    }

    fun stop() {
        main.removeCallbacks(progress)
        player?.release()
        player = null
        _playing.value = null
    }

    private val progress = object : Runnable {
        override fun run() {
            val current = player ?: return
            val now = _playing.value ?: return
            _playing.value = now.copy(progress = current.currentPosition / current.duration.coerceAtLeast(1).toFloat())
            main.postDelayed(this, 50)
        }
    }
}

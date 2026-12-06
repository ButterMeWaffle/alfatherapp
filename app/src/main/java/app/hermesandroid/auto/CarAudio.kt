package app.hermesandroid.auto

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.media.CarAudioRecord
import app.hermesandroid.R
import app.hermesandroid.voice.RemoteAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class CarAudioBudget {
    private val bytes = AtomicLong()

    fun acquire(size: Int): Boolean {
        if (size > 1_048_576) return false
        while (true) {
            val current = bytes.get()
            if (current + size > 4_194_304) return false
            if (bytes.compareAndSet(current, current + size)) return true
        }
    }

    fun release(size: Int) { bytes.updateAndGet { maxOf(0, it - size) } }
    fun clear() { bytes.set(0) }
}

/** Car microphone + assistant audio; no communication mode, SCO routing or exclusive focus. */
internal class CarAudio(
    private val context: CarContext,
    private val scope: CoroutineScope,
    private val onProblem: (String) -> Unit,
    private val onEnded: () -> Unit,
) : RemoteAudio {
    override val fromCar = true
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener(::focusChanged).build()
    private var record: CarAudioRecord? = null
    private var mic: Job? = null
    private var speaker: Job? = null
    private var track: AudioTrack? = null
    private var onMic: ((ByteArray) -> Unit)? = null
    private val budget = CarAudioBudget()
    private val playbackGate = CarPlaybackGate()
    override val pendingAudio: Int
        get() {
            val player = track ?: return 0
            return synchronized(player) {
                if (opened && playbackGate.hasPendingAudio(player.playbackHeadPosition)) 1 else 0
            }
        }
    private val speech = Channel<Pair<Int, ByteArray>>(128)
    private val generation = AtomicInteger()
    private val failed = AtomicBoolean()
    @Volatile private var paused = false
    @Volatile private var opened = false
    private val closed = AtomicBoolean()

    override fun open(onMic: (ByteArray) -> Unit) {
        try {
            this.onMic = onMic
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                throw IllegalStateException(context.getString(R.string.car_audio_focus))
            opened = true
            track = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(24_000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(AudioTrack.getMinBufferSize(24_000, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT) * 4)
                .setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play() }
            val player = track!!
            speaker = scope.launch(Dispatchers.IO) {
                try {
                    for ((version, pcm) in speech) {
                        var offset = 0
                        while (isActive && opened && !paused && version == generation.get() && offset < pcm.size) {
                            val n = synchronized(player) {
                                if (opened && !paused && version == generation.get())
                                    player.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING) else 0
                            }
                            if (n < 0) throw IllegalStateException(context.getString(R.string.readaloud_play_failed))
                            if (n == 0) delay(10) else offset += n
                        }
                        release(pcm)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { if (opened) problem(e) }
            }
            startMic()
        } catch (e: Exception) { problem(e) }
    }

    @SuppressLint("MissingPermission")
    private fun startMic() {
        val recorder = CarAudioRecord.create(context)
        record = recorder
        recorder.startRecording()
        mic = scope.launch(Dispatchers.IO) {
            try {
                val buf = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
                while (isActive && opened && !paused) {
                    val couldForward = canForwardMic()
                    val n = recorder.read(buf, 0, buf.size)
                    if (n < 0) {
                        if (opened && !paused && record === recorder) {
                            close()
                            scope.launch { onEnded() }
                        }
                        break
                    }
                    if (n > 0 && isActive && opened && !paused && record === recorder &&
                        couldForward && canForwardMic()) onMic?.invoke(buf.copyOf(n))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { if (opened && !paused) problem(e) }
        }
    }

    private fun canForwardMic(): Boolean {
        val player = track ?: return false
        return synchronized(player) {
            opened && !paused && playbackGate.canForwardMic(player.playbackHeadPosition, SystemClock.elapsedRealtime())
        }
    }

    private fun focusChanged(change: Int) {
        if (!opened) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> problem(IllegalStateException(context.getString(R.string.car_audio_focus)))
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                paused = true
                stopMic()
                flush()
                track?.let { synchronized(it) { it.pause() } }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (!paused) return
                paused = false
                track?.let { synchronized(it) { it.play() } }
                try { startMic() } catch (e: Exception) { problem(e) }
            }
        }
    }

    private fun problem(e: Exception) {
        if (!failed.compareAndSet(false, true)) return
        scope.launch { if (!closed.get()) onProblem(context.getString(R.string.car_audio_failed, e.message.orEmpty())) }
    }

    override fun play(pcm: ByteArray) {
        val player = track ?: return
        synchronized(player) {
            if (!opened || paused) return
            if (!budget.acquire(pcm.size)) {
                problem(IllegalStateException(context.getString(R.string.car_audio_too_large)))
                return
            }
            if (speech.trySend(generation.get() to pcm).isFailure) {
                release(pcm)
                problem(IllegalStateException(context.getString(R.string.readaloud_play_failed)))
            } else {
                playbackGate.enqueue(pcm.size)
            }
        }
    }

    private fun release(pcm: ByteArray) {
        budget.release(pcm.size)
    }

    override fun flush() {
        track?.let {
            synchronized(it) {
                generation.incrementAndGet()
                while (true) release(speech.tryReceive().getOrNull()?.second ?: break)
                it.pause()
                it.flush()
                playbackGate.clear(SystemClock.elapsedRealtime())
                if (opened && !paused) it.play()
            }
        }
    }

    /** Accessed under the AudioTrack lock; playback positions count mono PCM16 frames, not queued chunks. */
    internal class CarPlaybackGate {
        private var submittedFrames = 0L
        private var playedFrames = 0L
        private var previousHead = 0L
        private var wasPlaying = false
        private var quietUntil = 0L

        fun enqueue(bytes: Int) {
            submittedFrames += bytes / 2
            if (bytes > 0) wasPlaying = true
        }

        fun hasPendingAudio(head: Int): Boolean {
            val unsignedHead = head.toLong() and 0xffffffffL
            playedFrames += (unsignedHead - previousHead) and 0xffffffffL
            previousHead = unsignedHead
            return playedFrames < submittedFrames
        }

        fun canForwardMic(head: Int, now: Long): Boolean {
            if (hasPendingAudio(head)) return false
            if (wasPlaying) {
                wasPlaying = false
                quietUntil = now + 200
            }
            return now >= quietUntil
        }

        fun clear(now: Long) {
            submittedFrames = 0
            playedFrames = 0
            previousHead = 0
            wasPlaying = false
            quietUntil = now + 200
        }
    }

    private fun stopMic() {
        mic?.cancel(); mic = null
        record?.stopRecording(); record = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        opened = false
        failed.set(true)
        stopMic()
        speech.close(); speaker?.cancel(); speaker = null; budget.clear()
        track?.let { synchronized(it) { it.pause(); it.flush(); it.release() } }; track = null
        manager.abandonAudioFocusRequest(focus)
    }
}

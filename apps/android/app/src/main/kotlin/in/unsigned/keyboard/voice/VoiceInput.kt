package `in`.unsigned.keyboard.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import `in`.unsigned.keyboard.BuildConfig
import java.util.concurrent.CancellationException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One voice session at a time: microphone → bounded 16 kHz buffer (≤30 s) → whisper.cpp on a
 * single worker thread. Audio lives only in memory and is zeroed after decoding; nothing is
 * written or sent anywhere. Model open, decode and close all run serially on [worker], so a new
 * session can never load a second model while an old one is still decoding, and close never
 * races a decode. Callbacks arrive on the main thread; the caller decides whether a transcript
 * still belongs to the current editor ([VoiceTarget]).
 */
internal class VoiceInput(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onVoiceState(state: State)
        fun onVoiceResult(target: VoiceTarget, text: String)
    }

    enum class Action { NONE, PERMISSION, SETTINGS }

    sealed class State {
        data class Listening(val level: Float, val heardSpeech: Boolean) : State()
        object Transcribing : State()
        object Idle : State()
        data class Failed(val message: String, val action: Action = Action.NONE) : State()
    }

    companion object {
        /**
         * Debug-build test boundary: instrumentation running in this process may set 16 kHz mono
         * PCM that replaces the microphone (permission and every later step stay real). Release
         * builds ignore it. Results obtained this way are not live-microphone acceptance.
         */
        @JvmField @Volatile var debugInjectedPcm: ShortArray? = null
        private const val TAG = "UnsignedVoice"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voice-decoder") }
    @Volatile private var session: Session? = null

    private class Session(val target: VoiceTarget, val model: VoiceModel, val language: String, val silenceMs: Int) {
        val stop = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        @Volatile var engine: NativeWhisper? = null
        lateinit var load: Future<NativeWhisper>
    }

    val active get() = session != null

    fun hasPermission() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(target: VoiceTarget, model: VoiceModel, language: String, silenceMs: Int) {
        cancel()
        if (!hasPermission()) {
            listener.onVoiceState(State.Failed("Allow microphone access to type by voice", Action.PERMISSION))
            return
        }
        val current = Session(target, model, language, silenceMs)
        session = current
        // Verify (every SHA-256) and load while the user speaks; serialized with older sessions.
        current.load = worker.submit(Callable {
            if (current.cancelled.get()) throw CancellationException()
            val loadStart = SystemClock.elapsedRealtime()
            VoiceModels.verify(model.file).also { require(it.sha256 == model.sha256) { "Voice model changed on disk" } }
            NativeWhisper.open(model.file.path, model.offset, model.size).also {
                current.engine = it
                Log.i(TAG, "verify+load ms=${SystemClock.elapsedRealtime() - loadStart} model=${model.id}@${model.version}")
            }
        })
        Thread({ record(current) }, "voice-recorder").start()
        listener.onVoiceState(State.Listening(0f, false))
    }

    /** Stop listening and transcribe what was heard. */
    fun stop() { session?.stop?.set(true) }

    /** Discard the session: no transcript is delivered. Safe from any state. */
    fun cancel() {
        val current = session ?: return
        session = null
        current.cancelled.set(true)
        current.engine?.cancel()
        listener.onVoiceState(State.Idle)
    }

    fun release() {
        cancel()
        worker.shutdown() // queued closes still run
    }

    private fun post(current: Session, action: () -> Unit) = main.post { if (session === current) action() }

    private fun fail(current: Session, message: String, action: Action = Action.NONE) = post(current) {
        session = null
        listener.onVoiceState(State.Failed(message, action))
    }

    @SuppressLint("MissingPermission") // checked in start(); revocation surfaces as SecurityException
    private fun record(current: Session) {
        val samples = ShortArray(VOICE_MAX_SAMPLES)
        var count = 0
        val detector = SilenceDetector(current.silenceMs)
        var decision = SilenceDetector.Decision.CONTINUE
        var recorder: AudioRecord? = null
        val injected = if (BuildConfig.DEBUG) debugInjectedPcm else null
        try {
            if (injected != null) {
                // Debug test boundary only: paced like a microphone, then silence until end-pointing.
                var offset = 0
                while (!current.stop.get() && !current.cancelled.get() && count < samples.size) {
                    val read = minOf(VOICE_FRAME_SAMPLES, samples.size - count)
                    for (i in 0 until read) samples[count + i] = if (offset + i < injected.size) injected[offset + i] else 0
                    offset += read
                    Thread.sleep(100)
                    val level = rms(samples, count, read)
                    count += read
                    decision = detector.frame(level, 100)
                    val heard = detector.heardSpeech
                    post(current) { listener.onVoiceState(State.Listening(level, heard)) }
                    if (decision != SilenceDetector.Decision.CONTINUE) break
                }
                return finishRecording(current, samples, count, detector, decision)
            }
            val minimum = AudioRecord.getMinBufferSize(VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            require(minimum > 0) { "This device cannot record 16 kHz audio" }
            recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VOICE_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, VOICE_FRAME_SAMPLES * 4))
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone is in use by another app" }
            var lastLevel = 0L
            while (!current.stop.get() && !current.cancelled.get() && count < samples.size) {
                val read = recorder.read(samples, count, minOf(VOICE_FRAME_SAMPLES, samples.size - count))
                if (read < 0) throw IllegalStateException("Microphone stopped (error $read)")
                if (read == 0) continue
                val level = rms(samples, count, read)
                count += read
                decision = detector.frame(level, read * 1000 / VOICE_SAMPLE_RATE)
                val now = SystemClock.uptimeMillis()
                if (now - lastLevel > 80) {
                    lastLevel = now
                    val heard = detector.heardSpeech
                    post(current) { listener.onVoiceState(State.Listening(level, heard)) }
                }
                if (decision != SilenceDetector.Decision.CONTINUE) break
            }
        } catch (error: SecurityException) {
            fail(current, "Microphone permission was revoked", Action.PERMISSION)
            current.cancelled.set(true)
        } catch (error: Exception) {
            fail(current, error.message ?: "Microphone unavailable")
            current.cancelled.set(true)
        } finally {
            runCatching { recorder?.stop() }
            recorder?.release()
        }
        finishRecording(current, samples, count, detector, decision)
    }

    private fun finishRecording(current: Session, samples: ShortArray, count: Int, detector: SilenceDetector, decision: SilenceDetector.Decision) {
        if (!current.cancelled.get() && (decision == SilenceDetector.Decision.NO_SPEECH || !detector.heardSpeech)) {
            fail(current, "No speech heard. Tap the microphone to try again.")
            current.cancelled.set(true)
        }
        if (current.cancelled.get()) {
            samples.fill(0)
            val loadFuture = current.load
            if (loadFuture != null && !worker.isShutdown) {
                runCatching { worker.execute { runCatching { loadFuture.get() }.getOrNull()?.close() } }
            }
            return
        }
        post(current) { listener.onVoiceState(State.Transcribing) }
        if (worker.isShutdown) {
            samples.fill(0)
            return
        }
        runCatching { worker.execute { decode(current, samples, count) } }
            .onFailure { samples.fill(0) }
    }

    private fun decode(current: Session, samples: ShortArray, count: Int) {
        var engine: NativeWhisper? = null
        try {
            val loadFuture = current.load ?: return
            engine = loadFuture.get()
            val audio = FloatArray(count) { samples[it] / 32768f }
            samples.fill(0)
            if (current.cancelled.get()) return
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val decodeStart = SystemClock.elapsedRealtime()
            val text = engine.decode(audio, current.language, "", threads)
            // Timing only; never the transcript or audio.
            Log.i(TAG, "decode ms=${SystemClock.elapsedRealtime() - decodeStart} audio_ms=${count * 1000L / VOICE_SAMPLE_RATE} threads=$threads language=${current.language}")
            audio.fill(0f)
            if (current.cancelled.get()) return
            post(current) {
                session = null
                listener.onVoiceState(State.Idle)
                listener.onVoiceResult(current.target, text)
            }
        } catch (error: Throwable) {
            val cause = (error as? java.util.concurrent.ExecutionException)?.cause ?: error
            when {
                current.cancelled.get() || cause is CancellationException -> {}
                cause is OutOfMemoryError -> fail(current, "Not enough memory for this voice model. Close other apps or choose a smaller model.", Action.SETTINGS)
                cause is IllegalArgumentException -> fail(current, "Voice model is missing, damaged or incompatible: ${cause.message}. Reinstall it in Voice typing settings.", Action.SETTINGS)
                else -> fail(current, "Voice transcription failed: ${cause.message ?: cause.javaClass.simpleName}")
            }
        } finally {
            samples.fill(0)
            engine?.close()
        }
    }
}

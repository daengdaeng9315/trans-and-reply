package com.daengdaeng.rokid.plugin.travelcoach

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Why the recorded audio failed. [detail] is the exact cause
 * (`where · ExceptionName: message @ File.kt:line`) so the settings screen can show
 * what actually broke, and [permissionMissing] says the missing grant is the thing
 * to fix first.
 */
data class PhoneAudioFailure(
    val message: String,
    val permissionMissing: Boolean = false,
    val detail: String = "",
)

/**
 * Opens the [AudioRecord] one listen reads from. The default is the phone's
 * microphone ([MicAudioRecordOpener]); v0.2.2 also opens phone *playback*
 * ([PlaybackCaptureOpener]) with the wearer's `MediaProjection` token, so both ears
 * share this whole recorder — the same level gate, the same amplification, the same
 * WAV handed to Gemini.
 */
fun interface AudioRecordOpener {
    fun open(bufferBytes: Int): AudioRecord
}

/** The phone's own microphone: the plain ambient source the Rokid translator uses. */
object MicAudioRecordOpener : AudioRecordOpener {
    override fun open(bufferBytes: Int): AudioRecord = AudioRecord(
        // MIC, not VOICE_RECOGNITION (v0.1.7): on Samsung phones the recognition
        // source runs with automatic gain control off and a low-sensitivity
        // near-field pick-up, so a person a metre away, a speaker or a phone in a
        // pocket was recorded far too quietly for either the level gate or Gemini to
        // make a sentence of it. MIC is the plain ambient capture the Rokid
        // translator app uses.
        MediaRecorder.AudioSource.MIC,
        PhoneAudioRecorder.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferBytes,
    )
}

/**
 * The phone's own microphone — or, since v0.2.2, what the phone itself is playing —
 * recorded as plain PCM with Android's standard [AudioRecord]: no `SpeechRecognizer`,
 * no vendor recognition service.
 *
 * v0.1.5 bounded Android's [android.speech.SpeechRecognizer] from every side and it
 * still stayed on "듣는 중…" on the wearer's Samsung phone without ever delivering a
 * result or an error. This recorder does the one thing that cannot get stuck: it
 * reads samples, watches the level, and hands the whole sentence to Gemini as a WAV
 * ([GeminiClient.translateAudio]) — the translation is Gemini's job, not the
 * recogniser's.
 *
 * The listen ends on its own ([ListenGate]): 6 s of nothing before speech says so,
 * 1.0 s of quiet after speech closes the sentence (0.7 s in v0.2.4, 1.1 s before), 12 s caps it. The wearer can end
 * it sooner from the glasses ([finishNow]), which sends whatever was recorded once
 * it is at least 0.4 s long, or drops a shorter press.
 *
 * v0.2.3 filters the microphone before anything else happens: each frame goes through
 * [highPass] (a 160 Hz high-pass, [HighPassFilter]) the moment it is read, so the level
 * [ListenGate] measures, the samples kept in the buffer and the WAV handed to Gemini
 * are all the same audio with the pocket's cloth rub, the seat and the road noise
 * below a voice taken out. The phone's own playback ([InternalAudioService]) passes
 * `highPass = null` so music keeps its bass.
 *
 * v0.2.3 also refuses to send noise as words: a recording whose level never rose above
 * its own average ([ListenGate.carriesWords]) ends as "아무 말도 들리지 않았어요"
 * instead of being amplified ([WavUtil.normalizePcm]) and sent for Gemini to invent a
 * sentence from.
 *
 * Recording runs on its own daemon thread; every callback is posted to the main
 * looper, and no entry point — [start], [finishNow], [cancel], the read loop, the
 * callback itself — may throw into the caller. A `Throwable` anywhere becomes one
 * [onFailed].
 *
 * [opener], [gate] and the three messages are the only things a different ear
 * changes; the phone microphone passes the defaults, so its behaviour is exactly
 * v0.2.1's.
 */
class PhoneAudioRecorder(
    private val opener: AudioRecordOpener = MicAudioRecordOpener,
    private val gate: ListenGate = ListenGate(),
    /** Cutoff of the high-pass filter every frame passes before it is measured; null for none. */
    private val highPassHz: Double? = WavUtil.DEFAULT_HIGH_PASS_HZ,
    /**
     * v0.2.3: refuse a recording that never rose above its own average
     * ([ListenGate.carriesWords]) instead of sending it as words. Right for a room; for
     * the phone's own playback ([InternalAudioService]) music is one steady level by
     * nature, so that path turns it off.
     */
    private val rejectFlatNoise: Boolean = true,
    private val startMessage: String = MESSAGE_START,
    private val permissionMessage: String = MESSAGE_PERMISSION,
    private val nothingMessage: String = MESSAGE_NOTHING,
    private val onStarted: () -> Unit = {},
    private val onRecorded: (ByteArray) -> Unit,
    private val onNothing: (String) -> Unit,
    private val onFailed: (PhoneAudioFailure) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val pcm = PcmBuffer()

    private val lock = Any()
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @Volatile
    private var stopping = false

    /** Set by [finishNow]: the loop hands over what it has instead of dropping it. */
    @Volatile
    private var deliverOnStop = false

    @Volatile
    private var finished = false

    /** True from [start] until the listen ends one way or another. */
    val recording: Boolean
        get() = thread != null && !finished

    /** How much audio is in hand right now, in milliseconds. */
    val recordedMs: Int
        get() = WavUtil.durationMs(pcm.size)

    /** Opens the audio source and starts listening. A second call while recording is ignored. */
    fun start() {
        synchronized(lock) {
            if (thread != null) return
            stopping = false
            deliverOnStop = false
            finished = false
            pcm.reset()
            val worker = Thread({ runLoop() }, "travelcoach-audio").apply { isDaemon = true }
            thread = worker
            worker.start()
        }
    }

    /**
     * The wearer pressed "멈추기": send what has been recorded if it is at least
     * 0.4 s long, otherwise treat the press as a mis-tap and drop it.
     */
    fun finishNow() {
        if (finished) return
        if (recordedMs < MIN_SEND_MS) {
            cancel()
            return
        }
        deliverOnStop = true
        stopping = true
    }

    /** Ends the listen and reports nothing. Safe to call twice, and before [start]. */
    fun cancel() {
        stopping = true
        deliverOnStop = false
        markFinished()
        releaseRecord()
    }

    // ---- the recording thread ---------------------------------------------

    private fun runLoop() {
        var local: AudioRecord? = null
        try {
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN_MONO, ENCODING_PCM_16BIT)
            if (minBuffer <= 0) {
                finishFailed(
                    startMessage,
                    "getMinBufferSize=$minBuffer",
                )
                return
            }
            val rec = opener.open(maxOf(minBuffer, ListenGate.FRAME_BYTES * 4))
            local = rec
            record = rec
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                finishFailed(startMessage, "state=${rec.state} (다른 앱이 소리를 쓰고 있을 수 있어요)")
                return
            }
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                finishFailed(startMessage, "recordingState=${rec.recordingState}")
                return
            }
            if (stopping) {
                // The wearer cancelled while the source was opening.
                markFinished()
                return
            }
            post { runCatching { onStarted() } }

            val frame = ByteArray(ListenGate.FRAME_BYTES)
            val highPass = highPassHz?.let { HighPassFilter(cutoffHz = it) }
            gate.begin(SystemClock.elapsedRealtime())
            while (!stopping) {
                val read = rec.read(frame, 0, frame.size)
                if (read < 0) {
                    finishFailed(startMessage, "read=$read")
                    return
                }
                if (read == 0) continue
                // v0.2.3: the rumble goes first, so what follows measures and sends only
                // what a voice lives in. State is kept between frames (no 50 ms step).
                runCatching { highPass?.processInPlace(frame, 0, read) }
                pcm.append(frame, read)
                val now = SystemClock.elapsedRealtime()
                when (gate.onLevel(WavUtil.rms(frame, 0, read), now)) {
                    ListenGate.Decision.NOTHING -> {
                        finishNothing()
                        return
                    }
                    ListenGate.Decision.DONE,
                    ListenGate.Decision.MAX,
                    -> {
                        finishRecorded()
                        return
                    }
                    ListenGate.Decision.CONTINUE -> Unit
                }
            }
            if (deliverOnStop) finishRecorded() else markFinished()
        } catch (security: SecurityException) {
            finishFailed(permissionMessage, CrashReport.summary(null, security), permissionMissing = true)
        } catch (state: IllegalStateException) {
            finishFailed(startMessage, CrashReport.summary(null, state))
        } catch (t: Throwable) {
            finishFailed(startMessage, CrashReport.summary(null, t))
        } finally {
            runCatching { local?.stop() }
            runCatching { local?.release() }
            if (record === local) record = null
        }
    }

    /**
     * Ends a listen as a finished sentence. The silence before the other person
     * started talking is trimmed off, and anything shorter than the minimum is
     * reported as "nothing heard" rather than sent to Gemini.
     */
    private fun finishRecorded() {
        if (!markFinished()) return
        val bytes = pcm.snapshot()
        val drop = gate.leadingBytesToDrop(ListenGate.FRAME_BYTES).coerceAtMost(bytes.size)
        if (WavUtil.durationMs(bytes.size - drop) < MIN_SEND_MS) {
            post { runCatching { onNothing(nothingMessage) } }
            return
        }
        // v0.2.3: the background a listen opened on by mistake is one flat level, a
        // sentence is not. Sending it anyway would only be amplified first and read
        // back as words that were never said.
        val mean = WavUtil.rms(bytes, drop, bytes.size - drop)
        if (rejectFlatNoise && !ListenGate.carriesWords(mean, gate.peakLevel)) {
            post { runCatching { onNothing(nothingMessage) } }
            return
        }
        // v0.1.7: lift what came in to a fixed peak before Gemini hears it, so a
        // quiet or distant sentence is as easy to recognise as a loud one.
        val samples = WavUtil.normalizePcm(bytes, drop)
        val wav = WavUtil.wrap(samples)
        post { runCatching { onRecorded(wav) } }
    }

    private fun finishNothing() {
        if (!markFinished()) return
        post { runCatching { onNothing(nothingMessage) } }
    }

    private fun finishFailed(message: String, detail: String, permissionMissing: Boolean = false) {
        if (!markFinished()) return
        Log.e(TAG, "phone audio failed · $detail")
        post {
            runCatching { onFailed(PhoneAudioFailure(message, permissionMissing, detail)) }
        }
    }

    /** The first ending wins; later ones (including [cancel]) change nothing. */
    private fun markFinished(): Boolean = synchronized(lock) {
        if (finished) return false
        finished = true
        true
    }

    private fun releaseRecord() {
        val rec = record ?: return
        record = null
        runCatching { rec.stop() }
        runCatching { rec.release() }
    }

    private fun post(block: () -> Unit) {
        runCatching { main.post(block) }
    }

    companion object {
        private const val TAG = "TravelCoach"

        const val SAMPLE_RATE = WavUtil.DEFAULT_SAMPLE_RATE
        private const val CHANNEL_IN_MONO = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING_PCM_16BIT = AudioFormat.ENCODING_PCM_16BIT

        /** A press shorter than this is a mis-tap, not an utterance. */
        const val MIN_SEND_MS = 400

        const val MESSAGE_PERMISSION = "폰 설정에서 마이크 권한을 먼저 허용해 주세요"
        const val MESSAGE_START = "폰 마이크를 열지 못했어요 · 잠시 뒤 다시 눌러 주세요"
        const val MESSAGE_NOTHING = "아무 말도 들리지 않았어요 · 상대방 쪽으로 폰을 향해 보세요"

        /** True when the app may use the microphone at all. Never throws. */
        fun hasPermission(context: Context): Boolean = try {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }
    }
}

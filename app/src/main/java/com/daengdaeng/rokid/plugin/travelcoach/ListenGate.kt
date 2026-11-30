package com.daengdaeng.rokid.plugin.travelcoach

/**
 * When one listen is over, decided frame by frame — the automatic end-of-speech
 * the wearer expects instead of pressing "멈추기" for every sentence.
 *
 * The phone microphone is opened on a press and closed by itself:
 *
 * - Wait up to [waitForSpeechMs] (6 s) for the other person to start. A listen
 *   that hears nothing says so ([Decision.NOTHING]) instead of leaving "듣는 중…"
 *   on the glasses while the wearer waits for a sentence that never came.
 * - Once speech has been heard, [silenceToStopMs] (1.1 s) of quiet ends the
 *   sentence and the recording is sent ([Decision.DONE]).
 * - [maxRecordMs] (12 s) caps one listen, so a noisy room cannot record forever
 *   ([Decision.MAX] — still sent, the wearer gets the translation of what came in).
 *
 * Levels come in as RMS of 16-bit samples ([WavUtil.rms]): a frame has to reach
 * [speechThreshold] to count as the start of speech, and [silenceThreshold] to
 * count as speech continuing. The two differ so a soft syllable inside a sentence
 * is not mistaken for the end of it.
 *
 * v0.1.7 lowered both from 900/550. Those levels were tuned on the close-up phone
 * microphone and left out everything the wearer actually needs: a person talking a
 * metre away, a phone lying on a table, a phone in a pocket, a speaker playing the
 * other side's reply. The phone's own voice-recognition source also recorded very
 * quietly on Samsung, so a real sentence arrived well under 900 and either never
 * opened the listen or ended it at the first quiet syllable.
 *
 * v0.1.8 raised them halfway back (220/130 → 380/200). 220 was low enough that a
 * rustling sleeve, a chair, traffic through a window or the phone rubbing in a
 * pocket opened a listen by itself; the recording then held no speech, and the
 * audio model filled the silence in. 380 still catches a person a metre away and a
 * phone on a table, while a quiet shop's room tone (tens of RMS) stays below both.
 *
 * Pure Kotlin and time-injected on purpose: the JVM unit tests drive the whole
 * state machine with fake timestamps, no microphone.
 */
class ListenGate(
    val speechThreshold: Double = SPEECH_RMS,
    val silenceThreshold: Double = SILENCE_RMS,
    val waitForSpeechMs: Long = 6000L,
    val silenceToStopMs: Long = 1100L,
    val maxRecordMs: Long = 12000L,
    /** Frames kept before the first speech frame, so the sentence does not start clipped. */
    val prerollFrames: Int = 3,
) {
    enum class Decision {
        /** Keep listening. */
        CONTINUE,

        /** Nothing was said within the wait: end with "아무 말도 들리지 않았어요". */
        NOTHING,

        /** The sentence ended on its own: send what was recorded. */
        DONE,

        /** The 12-second cap was reached: send what was recorded. */
        MAX,
    }

    private var beginMs = 0L
    private var lastVoiceMs = 0L
    private var frames = 0
    private var speechFrame = -1
    private var speechSeen = false

    /** True once the other person has started talking in this listen. */
    val speechStarted: Boolean
        get() = speechSeen

    fun begin(nowMs: Long) {
        beginMs = nowMs
        lastVoiceMs = nowMs
        frames = 0
        speechFrame = -1
        speechSeen = false
    }

    /** Feeds one frame's level and the clock reading taken when it was read. */
    fun onLevel(rms: Double, nowMs: Long): Decision {
        val index = frames
        frames += 1
        if (!speechSeen) {
            if (rms >= speechThreshold) {
                speechSeen = true
                speechFrame = index
                lastVoiceMs = nowMs
            } else if (nowMs - beginMs >= waitForSpeechMs) {
                return Decision.NOTHING
            }
        } else {
            if (rms >= silenceThreshold) lastVoiceMs = nowMs
            if (nowMs - lastVoiceMs >= silenceToStopMs) return Decision.DONE
        }
        if (nowMs - beginMs >= maxRecordMs) return Decision.MAX
        return Decision.CONTINUE
    }

    /**
     * How many whole frames to drop from the front of the recording: the silence
     * before the first speech frame, minus the small pre-roll. 0 when nothing was
     * dropped (also when speech never started).
     */
    fun leadingFramesToDrop(): Int {
        if (speechFrame < 0) return 0
        return (speechFrame - prerollFrames).coerceAtLeast(0)
    }

    /** Bytes to drop from the front for [frameBytes]-sized frames. */
    fun leadingBytesToDrop(frameBytes: Int): Int {
        val frames = leadingFramesToDrop()
        val bytes = frames * frameBytes
        return bytes - (bytes % 2)
    }

    companion object {
        /** RMS a frame must reach to count as the other person talking. */
        const val SPEECH_RMS = 380.0

        /** RMS below which a frame inside a sentence counts as quiet. */
        const val SILENCE_RMS = 200.0

        /** 50 ms of 16 kHz mono 16-bit audio — the frame the recorder reads. */
        const val FRAME_BYTES = 1600
    }
}

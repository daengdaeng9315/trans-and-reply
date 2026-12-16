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
 * - Once speech has been heard, [silenceToStopMs] (1.0 s since v0.2.5) of quiet
 *   ends the sentence and the recording is sent ([Decision.DONE]).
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
 * ## v0.2.3: the thresholds follow the room ([adaptiveNoiseFloor])
 *
 * 380/200 are right for a quiet room and wrong for a car. Moving, with the phone in
 * the wearer's hand, the background alone sits near or above 380: every frame counted
 * as speech, so a listen opened without anyone talking, and after the sentence ended
 * the background never fell under 200 to close it — the gate filled all 12 s and sent
 * the lot. Two changes, both level-only and both pure:
 *
 * 1. **A noise floor** ([noiseFloor]) is estimated from the frames that are too quiet
 *    to be speech, with a floor that rises quickly when the room gets louder and falls
 *    slowly when it gets quieter. From it:
 *    `effectiveSpeech = max(speechThreshold, noiseFloor · 2.2)` and
 *    `effectiveSilence = max(silenceThreshold, noiseFloor · 1.4)`, so in a quiet room
 *    (floor of tens) both are exactly the v0.1.8 values, and in a noisy one they rise
 *    above the background. Both are capped ([MAX_EFFECTIVE_SPEECH],
 *    [MAX_EFFECTIVE_SILENCE]) so a burst cannot make the gate deaf, and the estimate
 *    needs [MIN_NOISE_FRAMES] frames before it is believed, so one quiet frame does not
 *    move anything.
 * 2. **The silence that ends a sentence is also relative to how loud the sentence
 *    was** ([SILENCE_PEAK_RATIO] of [peakLevel], capped by [MAX_PEAK_SILENCE]): a
 *    sentence is over when the level falls to a fraction of its own peaks. That closes
 *    a listen promptly even when the background is louder than [silenceThreshold] and
 *    the floor could not be measured (background louder than the speech threshold has
 *    no quiet frame to learn from).
 *
 * [carriesWords] is the last line of defence, used by [PhoneAudioRecorder] before it
 * sends anything: a recording that never rose above its own average is the background
 * the listen opened on, not a sentence, so it is reported as "아무 말도 들리지 않았어요"
 * instead of being amplified and handed to Gemini as words.
 *
 * ## v0.2.4: the end of a sentence comes sooner
 *
 * The wearer's feedback on v0.2.3 was that the translation works but the wait feels
 * long. [silenceToStopMs] drops from 1.1 s to 0.7 s: after the other person stops,
 * the recording is closed and sent 0.4 s earlier. It is still long enough that a
 * breath or a soft syllable inside a sentence does not end it (the silent gaps
 * inside a Japanese sentence are well under half a second), and the closes that
 * v0.2.3 made relative to the room are unchanged — this only shortens the quiet
 * that has to pass.
 *
 * ## v0.2.5: 0.7 s was too soon
 *
 * 0.7 s fixed the wait but broke the sentence: a person who stops a moment after a
 * first word ("한마디 했는데 인식해버리네") had the rest of the sentence cut off, and
 * what came after was then recorded into the next listen, where it arrived without
 * its beginning. A breath in the middle of a Japanese sentence is 0.5–0.9 s, so
 * 0.7 s sat right inside the range of an ordinary pause. [silenceToStopMs] goes
 * back up to 1.0 s — 0.3 s later than v0.2.4 and still 0.1 s sooner than v0.2.3's
 * 1.1 s — which survives a breath and a thinking pause between clauses while a
 * finished sentence is still sent almost at once. The 1.0 s answering time of 연속
 * 듣기 follows the same number ([ContinuousListen.COOLDOWN_MS]), so the two waits
 * the other person experiences are one length.
 *
 * Pure Kotlin and time-injected on purpose: the JVM unit tests drive the whole
 * state machine with fake timestamps, no microphone.
 */
class ListenGate(
    val speechThreshold: Double = SPEECH_RMS,
    val silenceThreshold: Double = SILENCE_RMS,
    val waitForSpeechMs: Long = 6000L,
    val silenceToStopMs: Long = 1000L,
    val maxRecordMs: Long = 12000L,
    /** Frames kept before the first speech frame, so the sentence does not start clipped. */
    val prerollFrames: Int = 3,
    /** Follow the room's background level (v0.2.3). False restores the fixed 380/200 gate. */
    val adaptiveNoiseFloor: Boolean = true,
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

    /** Loudest frame of this listen, in RMS — what [carriesWords] compares against. */
    private var loudest = 0.0

    /** Frames believed to be background, and their running RMS estimate. */
    private var noiseFrames = 0
    private var floor = 0.0

    /** True once the other person has started talking in this listen. */
    val speechStarted: Boolean
        get() = speechSeen

    /** The loudest frame seen so far, as RMS. */
    val peakLevel: Double
        get() = loudest

    /** The background level estimated from this listen's quiet frames, as RMS. */
    val noiseFloor: Double
        get() = if (adaptiveNoiseFloor && noiseFrames >= MIN_NOISE_FRAMES) floor else 0.0

    /** The level a frame must reach to start speech here — [speechThreshold] in a quiet room. */
    val effectiveSpeechThreshold: Double
        get() = if (!adaptiveNoiseFloor) {
            speechThreshold
        } else {
            maxOf(speechThreshold, (noiseFloor * SPEECH_NOISE_RATIO).coerceAtMost(MAX_EFFECTIVE_SPEECH))
        }

    /**
     * The level a frame keeps a sentence alive at: [silenceThreshold] in a quiet room,
     * raised with the background and with how loud this sentence itself was.
     */
    val effectiveSilenceThreshold: Double
        get() {
            if (!adaptiveNoiseFloor) return silenceThreshold
            val byNoise = maxOf(silenceThreshold, (noiseFloor * SILENCE_NOISE_RATIO).coerceAtMost(MAX_EFFECTIVE_SILENCE))
            val byOwnPeak = maxOf(silenceThreshold, (loudest * SILENCE_PEAK_RATIO).coerceAtMost(MAX_PEAK_SILENCE))
            // Never above 80 % of the start level: a sentence must be closable.
            return maxOf(byNoise, byOwnPeak).coerceAtMost(effectiveSpeechThreshold * 0.8)
        }

    fun begin(nowMs: Long) {
        beginMs = nowMs
        lastVoiceMs = nowMs
        frames = 0
        speechFrame = -1
        speechSeen = false
        loudest = 0.0
        noiseFrames = 0
        floor = 0.0
    }

    /** Feeds one frame's level and the clock reading taken when it was read. */
    fun onLevel(rms: Double, nowMs: Long): Decision {
        val index = frames
        frames += 1
        if (rms > loudest) loudest = rms
        val speechLevel = effectiveSpeechThreshold
        val silenceLevel = effectiveSilenceThreshold
        if (!speechSeen) {
            if (rms >= speechLevel) {
                speechSeen = true
                speechFrame = index
                lastVoiceMs = nowMs
            } else {
                // Too quiet to be speech: this is what the room sounds like here.
                followNoise(rms)
                if (nowMs - beginMs >= waitForSpeechMs) return Decision.NOTHING
            }
        } else {
            if (rms >= silenceLevel) {
                lastVoiceMs = nowMs
            } else {
                followNoise(rms)
                if (nowMs - lastVoiceMs >= silenceToStopMs) return Decision.DONE
            }
        }
        if (nowMs - beginMs >= maxRecordMs) return Decision.MAX
        return Decision.CONTINUE
    }

    /**
     * Moves the background estimate toward [rms]: up quickly when the room turns out to
     * be louder than assumed, down slowly so a single quiet gap does not reset it.
     */
    private fun followNoise(rms: Double) {
        val rate = if (rms > floor) NOISE_RISE else NOISE_FALL
        floor += (rms - floor) * rate
        if (noiseFrames < Int.MAX_VALUE) noiseFrames += 1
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

        /** How far above the background a frame must sit to open a listen. */
        const val SPEECH_NOISE_RATIO = 2.2

        /** How far above the background a frame must sit to keep one alive. */
        const val SILENCE_NOISE_RATIO = 1.4

        /** The far end of a sentence: this share of the loudest frame counts as quiet. */
        const val SILENCE_PEAK_RATIO = 0.4

        /** Quiet frames needed before the background estimate is trusted (150 ms). */
        const val MIN_NOISE_FRAMES = 3

        /** Per-frame step of the estimate when the room turns out louder. */
        const val NOISE_RISE = 0.25

        /** Per-frame step when it turns out quieter. */
        const val NOISE_FALL = 0.10

        /** Ceiling of the start level, so a burst cannot make the gate deaf to a voice. */
        const val MAX_EFFECTIVE_SPEECH = 1400.0

        /** Ceiling of the silence level (a car at speed is around 700). */
        const val MAX_EFFECTIVE_SILENCE = 800.0

        /** Ceiling of the part of the silence level that follows the sentence's own peak. */
        const val MAX_PEAK_SILENCE = 1200.0

        /**
         * A finished recording with words in it rises and falls; the background a listen
         * opened on by mistake is one flat level. False when a recording is all one level
         * and already loud — [PhoneAudioRecorder] then reports "아무 말도 들리지 않았어요"
         * instead of amplifying noise into a sentence for Gemini.
         *
         * [meanRms] is the mean of the whole recording, [peakRms] its loudest frame, and
         * [quietBelow] the level under which a recording is accepted without question (a
         * quiet room: whatever opened the gate there was louder than the room).
         */
        fun carriesWords(
            meanRms: Double,
            peakRms: Double,
            quietBelow: Double = SPEECH_RMS * 1.2,
        ): Boolean {
            if (meanRms < quietBelow) return true
            return peakRms >= meanRms * FLATNESS_RATIO
        }

        /** Peak-to-mean a recording with syllables in it reaches; flat noise stays near 1. */
        const val FLATNESS_RATIO = 1.7
    }
}

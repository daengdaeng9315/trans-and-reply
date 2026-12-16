package com.daengdaeng.rokid.plugin.travelcoach

import kotlin.math.PI

/**
 * A one-pole high-pass filter for 16-bit mono PCM — the fix for a phone in a pocket
 * or in a moving car.
 *
 * A pocket holds the microphone against cloth, and a car's road noise travels through
 * the body; both land almost entirely in the bottom few hundred hertz. Those are the
 * same frequencies the level gate reads, so in v0.2.2 the wearer's sleeve, the seat or
 * the road could keep a frame above [ListenGate.SPEECH_RMS] for the whole listen: the
 * recording opened on nothing, never fell under [ListenGate.SILENCE_RMS] to close the
 * sentence, ran to the 12-second cap and handed Gemini twelve seconds of noise to
 * invent words from. Nothing above the rumble was the problem, so nothing above the
 * rumble is touched: a cut at [WavUtil.DEFAULT_HIGH_PASS_HZ] (160 Hz) leaves a voice
 * (its intelligibility sits well above this) and the consonants intact while taking
 * the cloth rub, the seat, the engine and the wind out before anything is measured.
 *
 * The filter is `y[n] = a · (y[n-1] + x[n] − x[n-1])` with
 * `a = rc / (rc + dt)`, `rc = 1 / (2π·cutoff)`, `dt = 1 / sampleRate` — the cheapest
 * one-pole form, six multiplies per 50 ms frame, no allocation in [processInPlace].
 *
 * State is kept across calls on purpose: the recorder filters frame by frame as the
 * samples arrive (so the level it measures is the filtered one and the WAV it hands to
 * Gemini is the same filtered audio), and a fresh filter per frame would put a step
 * response at every 50 ms boundary.
 *
 * Not used for the phone's own playback (v0.2.2's internal-audio mode): music and video
 * have their bass deliberately and cutting it would make the translation harder, so
 * [InternalAudioService] passes `highPass = false`.
 *
 * Pure Kotlin: the JVM tests feed it sines and check what survives, no phone needed.
 */
class HighPassFilter(
    val cutoffHz: Double = WavUtil.DEFAULT_HIGH_PASS_HZ,
    val sampleRate: Int = WavUtil.DEFAULT_SAMPLE_RATE,
) {
    private val alpha: Double

    /** The last input and output sample, carried between frames. */
    private var previousInput = 0.0
    private var previousOutput = 0.0

    init {
        require(cutoffHz > 0.0 && sampleRate > 0) { "cutoffHz and sampleRate must be positive" }
        val rc = 1.0 / (2.0 * PI * cutoffHz)
        val dt = 1.0 / sampleRate.toDouble()
        alpha = rc / (rc + dt)
    }

    /** Forgets the last samples: call before a new recording so old audio cannot leak in. */
    fun reset() {
        previousInput = 0.0
        previousOutput = 0.0
    }

    /**
     * Filters `pcm[offset until offset + length]` in place, 16-bit little-endian
     * samples, and returns [length]. A trailing odd byte is left untouched.
     */
    fun processInPlace(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size - offset): Int {
        val start = offset.coerceIn(0, pcm.size).let { it - (it % 2) }
        val end = (start + length.coerceAtLeast(0)).coerceAtMost(pcm.size)
        var index = start
        while (index + 1 < end) {
            val input = sampleAt(pcm, index).toDouble()
            val output = alpha * (previousOutput + input - previousInput)
            previousInput = input
            previousOutput = output
            val value = output.toInt().coerceIn(-32_768, 32_767)
            pcm[index] = (value and 0xFF).toByte()
            pcm[index + 1] = ((value shr 8) and 0xFF).toByte()
            index += 2
        }
        return end - start
    }

    /** A filtered copy of `pcm[offset onward]`, leaving the caller's array alone. */
    fun processed(pcm: ByteArray, offset: Int = 0): ByteArray {
        val start = offset.coerceIn(0, pcm.size).let { it - (it % 2) }
        val out = pcm.copyOfRange(start, pcm.size)
        reset()
        processInPlace(out, 0, out.size)
        return out
    }

    /** How much a [hz] tone keeps (1.0 = untouched), for tests and for the doc above. */
    fun gainAt(hz: Double): Double {
        val ratio = hz / cutoffHz
        return ratio / kotlin.math.sqrt(1.0 + ratio * ratio)
    }

    private fun sampleAt(pcm: ByteArray, index: Int): Int {
        val low = pcm[index].toInt() and 0xFF
        val high = pcm[index + 1].toInt()
        return (high shl 8) or low
    }
}

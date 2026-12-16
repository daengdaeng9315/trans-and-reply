package com.daengdaeng.rokid.plugin.travelcoach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The v0.2.3 high-pass: what a pocket and a car put in front of the microphone has to
 * leave, and what a voice lives in has to stay. Driven with generated sines, 16 kHz
 * mono 16-bit, exactly the format the recorder reads.
 */
class HighPassTest {
    private val sampleRate = WavUtil.DEFAULT_SAMPLE_RATE

    /** [ms] of a [hz] sine at [amplitude], as little-endian 16-bit samples. */
    private fun sine(hz: Double, ms: Int, amplitude: Int = 12_000): ByteArray {
        val count = sampleRate * ms / 1000
        val out = ByteArray(count * 2)
        for (index in 0 until count) {
            val value = (amplitude * sin(2.0 * PI * hz * index / sampleRate)).toInt()
            out[index * 2] = (value and 0xFF).toByte()
            out[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** RMS of the second half, past the filter's own start-up. */
    private fun steadyRms(pcm: ByteArray): Double = WavUtil.rms(pcm, pcm.size / 2, pcm.size / 2)

    @Test
    fun `road noise and cloth rub below the cut are taken out`() {
        listOf(50.0, 80.0, 120.0).forEach { hz ->
            val input = sine(hz, 500)
            val filtered = HighPassFilter().processed(input)
            val before = steadyRms(input)
            val after = steadyRms(filtered)
            assertTrue("$hz Hz must drop (was $before, now $after)", after < before * 0.6)
        }
    }

    @Test
    fun `a voice above the cut is left almost as it came`() {
        val input = sine(1_000.0, 500)
        val filtered = HighPassFilter().processed(input)
        val before = steadyRms(input)
        val after = steadyRms(filtered)
        assertTrue("1 kHz must survive (was $before, now $after)", after > before * 0.93)
    }

    @Test
    fun `a constant offset goes to zero`() {
        // A DC step from the microphone's own bias: 2,000 for 200 ms.
        val pcm = ByteArray(3_200 * 2)
        for (index in 0 until 3_200) {
            pcm[index * 2] = (2_000 and 0xFF).toByte()
            pcm[index * 2 + 1] = ((2_000 shr 8) and 0xFF).toByte()
        }
        HighPassFilter().processInPlace(pcm, 0, pcm.size)
        assertEquals(0.0, steadyRms(pcm), 1.0)
    }

    @Test
    fun `frame by frame equals one pass over the whole recording`() {
        // The recorder filters 50 ms frames as they arrive; the sound must not depend on
        // where the frame boundaries fell.
        val input = sine(220.0, 400, amplitude = 9_000)
        val whole = HighPassFilter().processed(input)
        val frame = ListenGate.FRAME_BYTES
        val piecewise = input.copyOf()
        val filter = HighPassFilter()
        var offset = 0
        while (offset < piecewise.size) {
            val length = minOf(frame, piecewise.size - offset)
            filter.processInPlace(piecewise, offset, length)
            offset += length
        }
        assertTrue(whole.contentEquals(piecewise))
    }

    @Test
    fun `silence stays silence`() {
        val pcm = ByteArray(4_000)
        HighPassFilter().processInPlace(pcm, 0, pcm.size)
        assertEquals(0.0, steadyRms(pcm), 0.0)
    }

    @Test
    fun `the cut sits between the rumble and the voice`() {
        val filter = HighPassFilter()
        assertEquals(160.0, filter.cutoffHz, 0.0)
        assertEquals(160.0, WavUtil.DEFAULT_HIGH_PASS_HZ, 0.0)
        assertTrue(filter.gainAt(100.0) < 0.6)
        assertTrue(filter.gainAt(1_000.0) > 0.95)
        // A man's fundamental loses a little, not the sentence.
        assertTrue(filter.gainAt(200.0) > 0.7)
    }
}

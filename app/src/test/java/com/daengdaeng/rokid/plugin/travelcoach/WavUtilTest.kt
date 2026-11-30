package com.daengdaeng.rokid.plugin.travelcoach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The WAV the phone microphone recording travels in. Checked byte by byte, because
 * a header that is off by one makes Gemini answer "invalid audio" with no clue why.
 */
class WavUtilTest {
    private fun intAt(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)

    private fun shortAt(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun ascii(bytes: ByteArray, at: Int, length: Int): String =
        String(bytes, at, length, Charsets.US_ASCII)

    @Test
    fun `header is a 16 kHz mono 16-bit PCM RIFF wave`() {
        val pcm = 32_000
        val header = WavUtil.header(pcm)
        assertEquals(44, header.size)
        assertEquals("RIFF", ascii(header, 0, 4))
        assertEquals(36 + pcm, intAt(header, 4))
        assertEquals("WAVE", ascii(header, 8, 4))
        assertEquals("fmt ", ascii(header, 12, 4))
        assertEquals(16, intAt(header, 16)) // PCM fmt chunk
        assertEquals(1, shortAt(header, 20)) // format 1 = PCM
        assertEquals(1, shortAt(header, 22)) // mono
        assertEquals(16_000, intAt(header, 24))
        assertEquals(32_000, intAt(header, 28)) // byte rate
        assertEquals(2, shortAt(header, 32)) // block align
        assertEquals(16, shortAt(header, 34))
        assertEquals("data", ascii(header, 36, 4))
        assertEquals(pcm, intAt(header, 40))
    }

    @Test
    fun `wrap puts the samples after the header and says how many there are`() {
        val pcm = ByteArray(3_200) { 0x11 }
        val wav = WavUtil.wrap(pcm)
        assertEquals(WavUtil.HEADER_BYTES + pcm.size, wav.size)
        assertTrue(WavUtil.hasHeader(wav))
        assertEquals(pcm.size, intAt(wav, 40))
        assertEquals(0x11.toByte(), wav[WavUtil.HEADER_BYTES])
        assertFalse(WavUtil.hasHeader(pcm))
    }

    @Test
    fun `wrap can drop the silence before the sentence`() {
        val pcm = ByteArray(1_600) { 0x22 }
        val wav = WavUtil.wrap(pcm, from = 1_000)
        assertEquals(WavUtil.HEADER_BYTES + 600, wav.size)
        assertEquals(600, intAt(wav, 40))
    }

    @Test
    fun `an odd trim offset is rounded to a whole sample`() {
        val wav = WavUtil.wrap(ByteArray(1_600), from = 999)
        assertEquals(1_600 - 998, wav.size - WavUtil.HEADER_BYTES)
    }

    @Test
    fun `duration and byte rate describe one second of speech`() {
        assertEquals(32_000, WavUtil.bytesPerSecond())
        assertEquals(1_000, WavUtil.durationMs(32_000))
        assertEquals(0, WavUtil.durationMs(0))
        assertEquals(500, WavUtil.durationMs(WavUtil.HEADER_BYTES + 16_000) - WavUtil.durationMs(WavUtil.HEADER_BYTES))
    }

    @Test
    fun `rms is zero for silence and follows the samples`() {
        val silence = ByteArray(1_600)
        assertEquals(0.0, WavUtil.rms(silence, 0, silence.size), 0.001)

        // 1000 and -1000 alternating: the same RMS as a constant 1000.
        val quiet = ByteArray(1_600)
        var index = 0
        while (index < quiet.size) {
            val sample = if ((index / 2) % 2 == 0) 1_000 else -1_000
            quiet[index] = (sample and 0xFF).toByte()
            quiet[index + 1] = ((sample shr 8) and 0xFF).toByte()
            index += 2
        }
        assertEquals(1_000.0, WavUtil.rms(quiet, 0, quiet.size), 1.0)
        assertTrue(WavUtil.rms(quiet, 0, quiet.size) > ListenGate.SPEECH_RMS)
    }

    @Test
    fun `rms reads only the bytes it was given`() {
        val pcm = ByteArray(3_200)
        pcm[0] = 0xFF.toByte()
        pcm[1] = 0x7F.toByte() // 32767 at the start
        assertEquals(0.0, WavUtil.rms(pcm, 2, 100), 0.001)
        assertTrue(WavUtil.rms(pcm, 0, 2) > 30_000)
    }

    // ---- normalizePcm (v0.1.7) -------------------------------------------

    /** [samples] as 16-bit little-endian PCM. */
    private fun pcmOf(vararg samples: Int): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, sample ->
            bytes[i * 2] = (sample and 0xFF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun sampleAt(bytes: ByteArray, index: Int): Int =
        (bytes[index].toInt() and 0xFF) or (bytes[index + 1].toInt() shl 8)

    private fun peakOf(bytes: ByteArray): Int {
        var peak = 0
        var index = 0
        while (index + 1 < bytes.size) {
            peak = maxOf(peak, kotlin.math.abs(sampleAt(bytes, index)))
            index += 2
        }
        return peak
    }

    @Test
    fun `a quiet recording is lifted to the target peak and keeps its shape`() {
        // A voice a metre away: peak 8 000 — inside the 4x cap — same samples in the
        // same order.
        val original = pcmOf(0, 4_000, -8_000, 6_000)
        val out = WavUtil.normalizePcm(original)
        assertEquals(original.size, out.size)
        assertEquals(WavUtil.DEFAULT_TARGET_PEAK, peakOf(out))
        val gain = WavUtil.DEFAULT_TARGET_PEAK / 8_000.0
        assertEquals(4_000 * gain, sampleAt(out, 2).toDouble(), 1.0)
        assertEquals(-8_000 * gain, sampleAt(out, 4).toDouble(), 1.0)
        assertEquals(0, sampleAt(out, 0))
        assertEquals(6_000 * gain, sampleAt(out, 6).toDouble(), 1.0) // the sign is kept
    }

    @Test
    fun `the gain cap is four times in v0_1_8`() {
        assertEquals(4.0f, WavUtil.DEFAULT_MAX_GAIN, 0.0f)
        // A 4 000-peak rustle would once have been lifted 6x to the target; now only
        // 4x, so it stays background rather than turning into a voice-like signal.
        val out = WavUtil.normalizePcm(pcmOf(0, 2_000, -4_000, 3_000))
        assertEquals(4_000 * 4, peakOf(out))
    }

    @Test
    fun `a loud recording is never amplified into clipping`() {
        // Peak 30 000: already louder than the target, so every sample is untouched.
        val original = pcmOf(30_000, -30_000, 1_000, -32_768)
        val out = WavUtil.normalizePcm(original)
        assertTrue(out.contentEquals(original))
        // −32 768 is the loudest a 16-bit sample can be; nothing may go past it.
        assertEquals(32_768, peakOf(out))
    }

    @Test
    fun `gain is capped so a nearly silent recording stays nearly silent`() {
        val out = WavUtil.normalizePcm(pcmOf(0, 10, -10, 5))
        assertEquals((10 * WavUtil.DEFAULT_MAX_GAIN).toDouble(), peakOf(out).toDouble(), 1.0)
    }

    @Test
    fun `silence stays silence`() {
        val out = WavUtil.normalizePcm(ByteArray(1_600))
        assertEquals(1_600, out.size)
        assertEquals(0, peakOf(out))
    }

    @Test
    fun `normalize drops the leading silence it is given`() {
        // 4 quiet samples, then a 8 000-peak word: the output starts at the word.
        val original = pcmOf(0, 0, 0, 0, 8_000, -8_000, 4_000, -4_000)
        val out = WavUtil.normalizePcm(original, offset = 8)
        assertEquals(original.size - 8, out.size)
        assertEquals(WavUtil.DEFAULT_TARGET_PEAK, peakOf(out))
    }

    @Test
    fun `normalized samples wrap into a playable wav`() {
        val wav = WavUtil.wrap(WavUtil.normalizePcm(pcmOf(8_000, -8_000, 4_000, 0)))
        assertTrue(WavUtil.hasHeader(wav))
        assertEquals(8, intAt(wav, 40))
        assertEquals(WavUtil.DEFAULT_TARGET_PEAK, peakOf(wav.copyOfRange(WavUtil.HEADER_BYTES, wav.size)))
    }
}

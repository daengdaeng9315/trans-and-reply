package com.daengdaeng.rokid.plugin.travelcoach

import java.io.ByteArrayOutputStream

/**
 * The 44-byte RIFF/WAVE header the phone microphone recording travels in.
 *
 * Gemini accepts raw audio as `inline_data` when the bytes look like a real audio
 * file, and the smallest one that every player agrees on is a PCM WAV: a 44-byte
 * header followed by the little-endian samples. The recorder hands the header and
 * the samples over as one `ByteArray`, so nothing downstream has to know about
 * the header at all.
 *
 * Pure Kotlin on purpose: the JVM unit tests check the exact bytes (RIFF size,
 * fmt chunk, data size) without a phone.
 */
object WavUtil {
    /** The fixed size of the header this produces. */
    const val HEADER_BYTES = 44

    const val DEFAULT_SAMPLE_RATE = 16_000
    const val DEFAULT_CHANNELS = 1
    const val DEFAULT_BITS_PER_SAMPLE = 16

    /** Peak [normalizePcm] lifts a quiet recording to (of 32767, so ~3 dB of headroom). */
    const val DEFAULT_TARGET_PEAK = 24_000

    /**
     * Where [HighPassFilter] cuts the phone microphone (v0.2.3): under a voice, over the
     * cloth rub, the seat and the road. Around 160 Hz a man's voice loses about 3 dB and
     * everything a pocket throws at the microphone goes.
     */
    const val DEFAULT_HIGH_PASS_HZ = 160.0

    /** The most [normalizePcm] will amplify by, so a silent room stays quiet. */
    const val DEFAULT_MAX_GAIN = 4.0f

    /** Bytes one second of 16-bit mono audio at [sampleRate] takes. */
    fun bytesPerSecond(
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = DEFAULT_CHANNELS,
        bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE,
    ): Int = sampleRate * channels * bitsPerSample / 8

    /** How long [pcmSize] bytes of audio last, in milliseconds. */
    fun durationMs(
        pcmSize: Int,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = DEFAULT_CHANNELS,
        bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE,
    ): Int {
        val perSecond = bytesPerSecond(sampleRate, channels, bitsPerSample)
        if (perSecond <= 0 || pcmSize <= 0) return 0
        return (pcmSize.toLong() * 1000L / perSecond).toInt()
    }

    /**
     * The header for [pcmSize] bytes of samples. `RIFF` size and `data` size count
     * from the byte after their own field, which is what players and Gemini read.
     */
    fun header(
        pcmSize: Int,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = DEFAULT_CHANNELS,
        bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE,
    ): ByteArray {
        val bytes = ByteArray(HEADER_BYTES)
        val blockAlign = channels * bitsPerSample / 8
        val byteRate = sampleRate * blockAlign
        // "RIFF"
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
        // Chunk size: everything after this field.
        writeIntLe(bytes, 4, 36 + pcmSize)
        // "WAVE"
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(bytes, 8)
        // "fmt "
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(bytes, 12)
        writeIntLe(bytes, 16, 16) // PCM fmt chunk size
        writeShortLe(bytes, 20, 1) // audio format 1 = PCM
        writeShortLe(bytes, 22, channels)
        writeIntLe(bytes, 24, sampleRate)
        writeIntLe(bytes, 28, byteRate)
        writeShortLe(bytes, 32, blockAlign)
        writeShortLe(bytes, 34, bitsPerSample)
        // "data"
        "data".toByteArray(Charsets.US_ASCII).copyInto(bytes, 36)
        writeIntLe(bytes, 40, pcmSize)
        return bytes
    }

    /**
     * The samples from [from] onward, wrapped in a header — one complete WAV file.
     * [from] drops the silence the recorder collected before the other person
     * started talking, without copying the samples twice.
     */
    fun wrap(
        pcm: ByteArray,
        from: Int = 0,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = DEFAULT_CHANNELS,
        bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE,
    ): ByteArray {
        val start = from.coerceIn(0, pcm.size).let { it - (it % 2) }
        val size = pcm.size - start
        val out = ByteArray(HEADER_BYTES + size)
        header(size, sampleRate, channels, bitsPerSample).copyInto(out, 0)
        pcm.copyInto(out, HEADER_BYTES, start, pcm.size)
        return out
    }

    /** True when [bytes] already starts with a RIFF/WAVE header. */
    fun hasHeader(bytes: ByteArray): Boolean =
        bytes.size >= HEADER_BYTES &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"

    /**
     * Root-mean-square level of the 16-bit little-endian samples in
     * `pcm[offset until offset + length]`. 0 for a silent frame, up to 32767 for a
     * frame that is clipped at both ends. A frame of an odd length ignores its
     * trailing byte.
     */
    fun rms(pcm: ByteArray, offset: Int, length: Int): Double {
        val end = (offset + length).coerceAtMost(pcm.size)
        var sum = 0.0
        var count = 0
        var index = offset.coerceAtLeast(0)
        while (index + 1 < end) {
            val sample = sampleAt(pcm, index)
            sum += (sample.toDouble() * sample.toDouble())
            count += 1
            index += 2
        }
        if (count == 0) return 0.0
        return kotlin.math.sqrt(sum / count)
    }

    /**
     * The samples from [offset] to the end, amplified so the loudest one sits at
     * [targetPeak] — no more than [maxGain] times louder (v0.1.7, capped at 4x in
     * v0.1.8).
     *
     * This is what makes a distant voice or a speaker usable: the phone records a
     * sentence from a metre away at a few hundred peak, and Gemini recognises the
     * same sentence far better when it arrives at [DEFAULT_TARGET_PEAK]. Gain is one
     * flat factor for the whole utterance, so the shape of the sound — and with it
     * what was said — is untouched; a peak above [targetPeak] is never scaled: at
     * that level the recording is already loud, and multiplying it would clip.
     *
     * Silence (every sample 0) stays silence, and a recording whose peak is under
     * [DEFAULT_TARGET_PEAK] / [maxGain] is still only lifted [maxGain] times — a
     * silent room must not become a wall of amplified hiss for Gemini to invent
     * words from. v0.1.8 lowered the cap from 8x to 4x for exactly that case: an
     * 8x lift turned a pocket's rustle into something that sounded like speech.
     *
     * Pure Kotlin and allocation-visible on purpose: the JVM tests check the exact
     * gain, the clipping bound and the silence case without a phone.
     */
    fun normalizePcm(
        pcm: ByteArray,
        offset: Int = 0,
        targetPeak: Int = DEFAULT_TARGET_PEAK,
        maxGain: Float = DEFAULT_MAX_GAIN,
    ): ByteArray {
        val start = offset.coerceIn(0, pcm.size).let { it - (it % 2) }
        val size = pcm.size - start
        val out = ByteArray(size)
        if (size < 2) return out
        var peak = 0
        var index = start
        while (index + 1 < pcm.size) {
            val absolute = kotlin.math.abs(sampleAt(pcm, index).toLong())
            if (absolute > peak) peak = absolute.toInt()
            index += 2
        }
        if (peak == 0) return out // all silence: a flat copy, never amplified
        val gain = (targetPeak.toFloat() / peak).coerceAtMost(maxGain)
        if (gain <= 1.0f) { // already at least as loud as the target: leave it alone
            pcm.copyInto(out, 0, start, pcm.size)
            return out
        }
        var write = 0
        index = start
        while (index + 1 < pcm.size) {
            val scaled = (sampleAt(pcm, index) * gain).toInt().coerceIn(-32_768, 32_767)
            out[write] = (scaled and 0xFF).toByte()
            out[write + 1] = ((scaled shr 8) and 0xFF).toByte()
            write += 2
            index += 2
        }
        return out
    }

    /** One 16-bit little-endian sample at [index]. */
    private fun sampleAt(pcm: ByteArray, index: Int): Int {
        val low = pcm[index].toInt() and 0xFF
        val high = pcm[index + 1].toInt() // signed: the high byte carries the sign
        return (high shl 8) or low
    }

    private fun writeIntLe(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value shr 8) and 0xFF).toByte()
        target[at + 2] = ((value shr 16) and 0xFF).toByte()
        target[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value shr 8) and 0xFF).toByte()
    }
}

/** Collects the recorded frames off the audio thread and hands them over once. */
internal class PcmBuffer {
    private val out = ByteArrayOutputStream(WavUtil.bytesPerSecond() * 4)

    val size: Int
        get() = out.size()

    @Synchronized
    fun append(bytes: ByteArray, length: Int) {
        out.write(bytes, 0, length)
    }

    @Synchronized
    fun snapshot(): ByteArray = out.toByteArray()

    @Synchronized
    fun reset() {
        out.reset()
    }
}

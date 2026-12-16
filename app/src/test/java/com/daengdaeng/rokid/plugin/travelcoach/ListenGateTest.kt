package com.daengdaeng.rokid.plugin.travelcoach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The automatic end of a listen, driven with a fake clock: the microphone itself
 * cannot be heard in a JVM test, but every decision the recorder makes about when
 * to stop can be.
 */
class ListenGateTest {
    private val loud = ListenGate.SPEECH_RMS + 500
    private val soft = ListenGate.SILENCE_RMS - 100

    @Test
    fun `v0_1_8 thresholds sit between the old levels and still hear a normal voice`() {
        // v0.1.6 used 900/550 (close-up only), v0.1.7 went to 220/130 (opened on
        // rustling and street noise), v0.1.8 settles at 380/200.
        assertEquals(380.0, ListenGate.SPEECH_RMS, 0.0)
        assertEquals(200.0, ListenGate.SILENCE_RMS, 0.0)
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(400.0, 0))
        assertTrue(gate.speechStarted)
        // A syllable under the silence level still does not end the sentence.
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(190.0, 500))
    }

    @Test
    fun `rustling and street noise no longer count as speech`() {
        val gate = ListenGate().apply { begin(0) }
        // v0.1.7 opened a listen at 220: a sleeve, a chair or a pocket rub landed
        // there, the recording held no words, and the model filled the gap in.
        listOf(230.0, 300.0, 370.0).forEach { level ->
            val fresh = ListenGate().apply { begin(0) }
            assertEquals(ListenGate.Decision.CONTINUE, fresh.onLevel(level, 100))
            assertFalse("RMS $level must not start speech", fresh.speechStarted)
        }
        assertFalse(gate.speechStarted)
    }

    @Test
    fun `a quiet room stays below both levels`() {
        val gate = ListenGate().apply { begin(0) }
        // Room tone of a quiet shop / a phone in a pocket: tens of RMS.
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(60.0, 100))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(180.0, 1_000))
        assertFalse(gate.speechStarted)
    }

    @Test
    fun `six seconds of nothing ends the listen as nothing heard`() {
        val gate = ListenGate().apply { begin(0) }
        var decided: ListenGate.Decision? = null
        for (ms in 0..6_000 step 50) {
            val decision = gate.onLevel(50.0, ms.toLong())
            if (decision != ListenGate.Decision.CONTINUE) {
                decided = decision
                break
            }
        }
        assertEquals(ListenGate.Decision.NOTHING, decided)
        assertFalse(gate.speechStarted)
    }

    @Test
    fun `one second of quiet after speech ends the sentence`() {
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 100))
        assertTrue(gate.speechStarted)
        // v0.2.5: 1.0 s of quiet. v0.2.4's 0.7 s closed the sentence while the other person
        // was only taking a breath ("상대가 한마디했는데 인식해버리네"), and 1.1 s (v0.2.3) felt long.
        assertEquals(1_000L, gate.silenceToStopMs)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 700))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 1_050))
        assertEquals(ListenGate.Decision.DONE, gate.onLevel(soft, 1_100))
    }

    @Test
    fun `a soft syllable inside a sentence does not end it`() {
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 0))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 600))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 1_000))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 1_600))
    }

    @Test
    fun `twelve seconds caps one listen even while the room is loud`() {
        val gate = ListenGate().apply { begin(0) }
        var decided: ListenGate.Decision? = null
        for (ms in 0..12_000 step 50) {
            val decision = gate.onLevel(loud, ms.toLong())
            if (decision != ListenGate.Decision.CONTINUE) {
                decided = decision
                break
            }
        }
        assertEquals(ListenGate.Decision.MAX, decided)
    }

    @Test
    fun `speech right after the wait still opens the listen`() {
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 5_900))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 5_950))
        assertTrue(gate.speechStarted)
    }

    @Test
    fun `the silence before speech is dropped, keeping a small pre-roll`() {
        val gate = ListenGate(prerollFrames = 3).apply { begin(0) }
        // Frames 0..19 quiet, frame 20 is the first word.
        for (frame in 0 until 20) gate.onLevel(soft, frame * 50L)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 20 * 50L))
        assertEquals(17, gate.leadingFramesToDrop())
        assertEquals(17 * ListenGate.FRAME_BYTES, gate.leadingBytesToDrop(ListenGate.FRAME_BYTES))
    }

    @Test
    fun `speech from the very first frame drops nothing`() {
        val gate = ListenGate(prerollFrames = 3).apply { begin(0) }
        gate.onLevel(loud, 0)
        assertEquals(0, gate.leadingFramesToDrop())
    }

    @Test
    fun `a listen that heard nothing trims nothing`() {
        val gate = ListenGate().apply { begin(0) }
        gate.onLevel(soft, 6_100)
        assertEquals(0, gate.leadingFramesToDrop())
        assertEquals(0, gate.leadingBytesToDrop(ListenGate.FRAME_BYTES))
    }

    // ---- v0.2.3: a car, a street, a pocket --------------------------------

    @Test
    fun `a noisy street does not open a listen on its own background`() {
        // A car or a windy street: about 330 RMS of background, still under 380, but a
        // rustle on top of it used to land above the start level again and again.
        val gate = ListenGate().apply { begin(0) }
        for (frame in 0 until 40) {
            assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(330.0, frame * 50L))
        }
        assertFalse(gate.speechStarted)
        // After 150 ms of background the gate starts above it, not at 380.
        assertTrue(gate.effectiveSpeechThreshold > ListenGate.SPEECH_RMS)
        assertTrue(gate.effectiveSpeechThreshold > 330.0 * ListenGate.SPEECH_NOISE_RATIO * 0.9)
    }

    @Test
    fun `a voice over that background still opens the listen`() {
        val gate = ListenGate().apply { begin(0) }
        for (frame in 0 until 20) gate.onLevel(320.0, frame * 50L)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(900.0, 20 * 50L))
        assertTrue(gate.speechStarted)
    }

    @Test
    fun `the sentence closes over a background that never falls under 200`() {
        // The heart of the v0.2.2 complaint: after the other person stopped, the car's
        // background stayed above 200, so the listen ran to the 12-second cap.
        val gate = ListenGate().apply { begin(0) }
        var now = 0L
        for (frame in 0 until 20) {
            gate.onLevel(320.0, now)
            now += 50
        }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(1_400.0, now))
        now += 50
        var decided: ListenGate.Decision? = null
        // The talking ends; the street goes on at 330.
        while (now <= 12_000 && decided == null) {
            val decision = gate.onLevel(330.0, now)
            if (decision != ListenGate.Decision.CONTINUE) decided = decision
            now += 50
        }
        assertEquals(ListenGate.Decision.DONE, decided)
        assertTrue("must close near 1000 ms of quiet, not at the cap: ${gate.effectiveSilenceThreshold}", now < 4_000)
    }

    @Test
    fun `a quiet room keeps exactly the v0_1_8 levels`() {
        val gate = ListenGate().apply { begin(0) }
        for (frame in 0 until 40) gate.onLevel(40.0, frame * 50L)
        assertEquals(ListenGate.SPEECH_RMS, gate.effectiveSpeechThreshold, 0.001)
        assertEquals(ListenGate.SILENCE_RMS, gate.effectiveSilenceThreshold, 0.001)
    }

    @Test
    fun `the noise floor is capped so a burst cannot make the gate deaf`() {
        // A hand over the microphone, a door slamming: the start level may rise with the
        // background but never past what a person a metre away still reaches.
        val gate = ListenGate().apply { begin(0) }
        for (frame in 0 until 40) gate.onLevel(370.0, frame * 50L)
        assertTrue(gate.effectiveSpeechThreshold <= ListenGate.MAX_EFFECTIVE_SPEECH)
        assertTrue(gate.effectiveSilenceThreshold <= ListenGate.MAX_EFFECTIVE_SILENCE)
        assertTrue(gate.effectiveSilenceThreshold < gate.effectiveSpeechThreshold)
    }

    @Test
    fun `two quiet frames are not yet a background`() {
        val gate = ListenGate().apply { begin(0) }
        gate.onLevel(370.0, 0)
        gate.onLevel(370.0, 50)
        assertEquals(0.0, gate.noiseFloor, 0.0)
        assertEquals(ListenGate.SPEECH_RMS, gate.effectiveSpeechThreshold, 0.001)
    }

    @Test
    fun `a sentence is not closed while it keeps rising above its own quiet`() {
        // Peaks 900, syllables at 450: well over the 200 of a quiet room and over the
        // peak-relative level too, so nothing closes early.
        val gate = ListenGate().apply { begin(0) }
        var now = 0L
        repeat(30) {
            gate.onLevel(900.0, now)
            now += 50
            gate.onLevel(450.0, now)
            now += 50
        }
        assertTrue(gate.speechStarted)
    }

    @Test
    fun `the fixed gate is still available for a source that is not a room`() {
        val gate = ListenGate(adaptiveNoiseFloor = false).apply { begin(0) }
        for (frame in 0 until 40) gate.onLevel(330.0, frame * 50L)
        assertEquals(ListenGate.SPEECH_RMS, gate.effectiveSpeechThreshold, 0.0)
        assertEquals(ListenGate.SILENCE_RMS, gate.effectiveSilenceThreshold, 0.0)
    }

    // ---- v0.2.3: words or the background -------------------------------

    @Test
    fun `a recording that never rises above its own average is not words`() {
        // What a listen opened on a car's background looks like: one flat level.
        assertFalse(ListenGate.carriesWords(meanRms = 700.0, peakRms = 760.0))
        assertFalse(ListenGate.carriesWords(meanRms = 500.0, peakRms = 560.0))
    }

    @Test
    fun `a sentence has peaks well over its own average`() {
        assertTrue(ListenGate.carriesWords(meanRms = 700.0, peakRms = 2_400.0))
        assertTrue(ListenGate.carriesWords(meanRms = 900.0, peakRms = 1_600.0))
    }

    @Test
    fun `a quiet recording is taken as it is`() {
        // A distant voice in a quiet room averages well under 456: whatever opened the
        // gate there was louder than the room, so no flatness test applies.
        assertTrue(ListenGate.carriesWords(meanRms = 180.0, peakRms = 200.0))
        assertTrue(ListenGate.carriesWords(meanRms = 0.0, peakRms = 0.0))
    }
}

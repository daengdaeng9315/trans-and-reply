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
    fun `v0_1_7 thresholds hear a distant or quiet voice that the old levels missed`() {
        // The old pair (900/550) is what v0.1.6 used; a person a metre away or a
        // phone on a table came in around 400–600 and was dropped.
        assertEquals(220.0, ListenGate.SPEECH_RMS, 0.0)
        assertEquals(130.0, ListenGate.SILENCE_RMS, 0.0)
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(400.0, 0))
        assertTrue(gate.speechStarted)
        // A syllable under the silence level still does not end the sentence.
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(100.0, 500))
    }

    @Test
    fun `a quiet room stays below both levels`() {
        val gate = ListenGate().apply { begin(0) }
        // Room tone of a quiet shop / a phone in a pocket: tens of RMS.
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(60.0, 100))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(120.0, 1_000))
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
    fun `one point one seconds of quiet after speech ends the sentence`() {
        val gate = ListenGate().apply { begin(0) }
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(loud, 100))
        assertTrue(gate.speechStarted)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 900))
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(soft, 1_050))
        assertEquals(ListenGate.Decision.DONE, gate.onLevel(soft, 1_200))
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
}

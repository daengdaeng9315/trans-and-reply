package com.daengdaeng.rokid.plugin.travelcoach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.0 연속 듣기: the state machine that turns one translation into the next listen
 * without a press, and the two ways out of it — the wearer's stop and an error only
 * they can fix. No Android, no clock: every step is driven with fake timestamps.
 *
 * v0.2.1 shortens every wait so the closed microphone does not lose the other
 * person's next sentence: a translation holds 1.5 s of answering time (was 3.5 s),
 * and an ignored or wordless recording returns to listening in 0.3 s (was 1.2 s).
 *
 * v0.2.4 takes the answering time down to 1.0 s: the card stays on the glasses while
 * the next listen runs, so a shorter hold costs nothing and the next turn starts
 * half a second sooner.
 */
class ContinuousListenTest {
    private fun armed(): ContinuousListen = ContinuousListen().also { it.arm(nowMs = 0L) }

    @Test
    fun `off is not a loop`() {
        val loop = ContinuousListen()
        assertFalse(loop.armed)
        assertEquals(ContinuousListen.Phase.OFF, loop.phase)
        // A result arriving while it is off schedules nothing.
        assertEquals(0L, loop.onResult(1_000L))
        assertFalse(loop.due(60_000L))
    }

    @Test
    fun `arming listens at once and refuses a second arm`() {
        val loop = ContinuousListen()
        assertTrue(loop.arm(nowMs = 0L))
        assertTrue(loop.armed)
        assertEquals(ContinuousListen.Phase.LISTENING, loop.phase)
        // A second press on the glasses must not start a second recording.
        assertFalse(loop.arm(nowMs = 10L))
        assertEquals(ContinuousListen.Phase.LISTENING, loop.phase)
    }

    @Test
    fun `a sentence walks listening to translating to the cooldown`() {
        val loop = armed()
        loop.onListenStarted()
        assertEquals(ContinuousListen.Phase.LISTENING, loop.phase)
        loop.onRecorded()
        assertEquals(ContinuousListen.Phase.TRANSLATING, loop.phase)
        assertFalse(loop.waiting)

        val delay = loop.onResult(nowMs = 10_000L)
        assertEquals(ContinuousListen.COOLDOWN_MS, delay)
        // v0.2.4: 1.0 s, past the 1.5 s that kept the microphone shut while the other
        // person had already started their next line.
        assertEquals(ContinuousListen.COOLDOWN_MS, 1_000L)
        assertEquals(ContinuousListen.Phase.WAITING, loop.phase)
        assertTrue(loop.waiting)
        // Still the wearer's answering time.
        assertFalse(loop.due(10_000L + 999L))
        assertEquals(1L, loop.remainingMs(10_000L + 999L))
        // And then the next listen is due by itself.
        assertTrue(loop.due(10_000L + 1_000L))
        assertEquals(0L, loop.remainingMs(10_000L + 1_000L))
    }

    @Test
    fun `the wearer's own voice is ignored and listening resumes at once`() {
        val loop = armed()
        loop.onRecorded()
        val delay = loop.onIgnored(nowMs = 1_000L)
        // v0.2.1: nothing to read, so the fast retry instead of the answering cooldown.
        assertEquals(ContinuousListen.RETRY_MS, delay)
        assertEquals(ContinuousListen.RETRY_MS, 300L)
        assertTrue(delay < ContinuousListen.COOLDOWN_MS)
        assertEquals(ContinuousListen.Phase.WAITING, loop.phase)
        assertFalse(loop.due(1_000L + 299L))
        assertTrue(loop.due(1_000L + 300L))
    }

    @Test
    fun `a recording of noise comes back sooner than a real answer`() {
        val loop = armed()
        loop.onRecorded()
        val delay = loop.onNoSpeech(nowMs = 5_000L)
        assertEquals(ContinuousListen.RETRY_MS, delay)
        assertEquals(ContinuousListen.RETRY_MS, 300L)
        assertTrue(delay < ContinuousListen.COOLDOWN_MS)
        assertTrue(loop.due(5_000L + 300L))
    }

    @Test
    fun `an unfixable error ends the loop and says why`() {
        val loop = armed()
        loop.onRecorded()
        loop.onStop(nowMs = 2_000L, reason = "무료 한도를 넘었어요")
        assertFalse(loop.armed)
        assertEquals(ContinuousListen.Phase.STOPPED, loop.phase)
        assertEquals("무료 한도를 넘었어요", loop.stopReason)
        // A stopped loop never wakes by itself, whatever the clock does.
        assertFalse(loop.due(999_999L))
        assertEquals(0L, loop.remainingMs(999_999L))
    }

    @Test
    fun `turning it off cancels the wait and forgets the reason`() {
        val loop = armed()
        loop.onRecorded()
        loop.onResult(nowMs = 0L)
        loop.disarm(nowMs = 100L)
        assertEquals(ContinuousListen.Phase.OFF, loop.phase)
        assertFalse(loop.armed)
        assertFalse(loop.due(10_000L))
        assertEquals(0L, loop.remainingMs(10_000L))
        // And it can be armed again afterwards.
        assertTrue(loop.arm(nowMs = 200L))
    }

    @Test
    fun `every wait restarts from the moment it was taken`() {
        val loop = armed()
        loop.onRecorded()
        loop.onResult(nowMs = 1_000L)
        loop.onNoSpeech(nowMs = 1_500L)
        assertEquals(1_500L + ContinuousListen.RETRY_MS, loop.waitUntilMs)
        assertNotEquals(ContinuousListen.Phase.TRANSLATING, loop.phase)
    }

    @Test
    fun `the status line of the cooldown is the one the glasses show`() {
        assertEquals("대답 시간… 잠시 후 다시 듣습니다", ContinuousListen.MESSAGE_COOLDOWN)
    }

    // ---- v0.2.5: a wake-up that arrives early must not end the loop ---------

    @Test
    fun `a wake-up at the end of the wait listens at once`() {
        val loop = armed()
        loop.onRecorded()
        loop.onResult(nowMs = 1_000L)
        assertEquals(ContinuousListen.Wake.Listen, loop.wake(1_000L + ContinuousListen.COOLDOWN_MS))
        assertEquals(ContinuousListen.Wake.Listen, loop.wake(1_000L + ContinuousListen.COOLDOWN_MS + 40L))
    }

    @Test
    fun `a wake-up one millisecond early is asked again, not dropped`() {
        // The v0.2.4 bug: postDelayed counts uptime milliseconds while due() counted
        // elapsedRealtime, so a runnable that fired 1 ms early returned and the loop died.
        val loop = armed()
        loop.onRecorded()
        loop.onResult(nowMs = 10_000L)
        val early = loop.wake(10_000L + ContinuousListen.COOLDOWN_MS - 1L)
        assertEquals(ContinuousListen.Wake.Again(1L), early)
        assertEquals(1L, (early as ContinuousListen.Wake.Again).afterMs)
        // And the re-post that follows it finds the wait over.
        assertEquals(ContinuousListen.Wake.Listen, loop.wake(10_000L + ContinuousListen.COOLDOWN_MS))
    }

    @Test
    fun `a wake-up that arrives late still listens once`() {
        val loop = armed()
        loop.onRecorded()
        loop.onNoSpeech(nowMs = 5_000L)
        assertEquals(ContinuousListen.Wake.Listen, loop.wake(60_000L))
    }

    @Test
    fun `a wake-up has nothing to do when the loop is off, stopped or already listening`() {
        assertEquals(ContinuousListen.Wake.Idle, ContinuousListen().wake(0L))
        val stopped = armed()
        stopped.onRecorded()
        stopped.onStop(nowMs = 0L, reason = "무료 한도를 넘었어요")
        assertEquals(ContinuousListen.Wake.Idle, stopped.wake(999_999L))
        // A press opened a listen first: the pending wake-up must not open a second one.
        val listening = armed()
        listening.onRecorded()
        listening.onResult(nowMs = 0L)
        listening.onListenStarted()
        assertEquals(ContinuousListen.Wake.Idle, listening.wake(10_000L))
        // Turning it off inside the wait does the same.
        val off = armed()
        off.onRecorded()
        off.onResult(nowMs = 0L)
        off.disarm(nowMs = 10L)
        assertEquals(ContinuousListen.Wake.Idle, off.wake(10_000L))
    }

    @Test
    fun `a wait extended while the runnable was posted is waited out again`() {
        val loop = armed()
        loop.onRecorded()
        loop.onResult(nowMs = 0L)
        // A second answer moved the wait to a later moment before the first runnable fired.
        loop.onResult(nowMs = 500L)
        assertEquals(ContinuousListen.Wake.Again(500L), loop.wake(1_000L))
        assertEquals(ContinuousListen.Wake.Listen, loop.wake(1_500L))
    }
}

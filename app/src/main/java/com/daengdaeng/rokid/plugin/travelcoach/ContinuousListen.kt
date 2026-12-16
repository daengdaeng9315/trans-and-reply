package com.daengdaeng.rokid.plugin.travelcoach

/**
 * v0.2.0 연속 듣기 — one listen follows the previous one without a press.
 *
 * The wearer's complaint was that the other person does not wait: after every
 * sentence there was a new button press. The loop therefore is
 *
 *   listen → the sentence ends → translate → **cooldown so the wearer can answer** →
 *   listen again → …
 *
 * and this class is only the decision part of it: which phase the loop is in, how
 * long until the next listen, and whether it must end instead. It holds no handler,
 * no clock and no microphone, so the whole state machine is driven by the JVM tests
 * with fake timestamps ([arm], [onResult], [due] …), and [CoachRuntime] is the thin
 * layer that turns each step into a posted runnable or a recording.
 *
 * Ending is deliberately not the same for every failure:
 *
 * - a sentence arrived ([onResult]) → [cooldownMs] (1.0 s since v0.2.4) of quiet, which is the
 *   wearer's time to read the replies and start saying one — v0.2.1 shortens it from
 *   3.5 s because the other person does not wait, and a closed microphone loses
 *   their next sentence;
 * - the model said this was the wearer's own voice ([onIgnored]) → no answer is
 *   needed, so back to listening at [retryMs] with the screen left exactly as it was
 *   (v0.2.1: previously the full cooldown, which left the microphone deaf while the
 *   wearer was still speaking);
 * - nothing but noise ([onNoSpeech]) → back to listening sooner ([retryMs]), since
 *   there is no reply to read;
 * - something the wearer has to fix — no API key, no microphone grant, quota 429
 *   ([onStop]) → the loop ends and the error is what the glasses show, because a
 *   retry every few seconds would only repeat the same error.
 */
class ContinuousListen(
    val cooldownMs: Long = COOLDOWN_MS,
    val retryMs: Long = RETRY_MS,
) {
    enum class Phase {
        /** Not running; a press listens once as before. */
        OFF,

        /** A listen is open or opening. */
        LISTENING,

        /** The recording is with Gemini. */
        TRANSLATING,

        /** The next listen is scheduled at [waitUntilMs]. */
        WAITING,

        /** The loop ended because of something only the wearer can fix. */
        STOPPED,
    }

    /**
     * What a scheduled wake-up has to do when it fires ([wake]). v0.2.5: the three
     * answers are explicit so a wake-up that arrives a millisecond early can be put
     * back in the handler instead of being thrown away.
     */
    sealed interface Wake {
        /** The wait is over: listen now (or, from [Phase.LISTENING], keep the loop alive). */
        data object Listen : Wake

        /** Fired early (a clock tick of 1 ms, a clock pair that disagrees): wait this much more. */
        data class Again(val afterMs: Long) : Wake

        /** Nothing to do: the loop is off, stopped, or already listening. */
        data object Idle : Wake
    }

    var phase: Phase = Phase.OFF
        private set

    /** When the next listen is due, in the caller's clock. */
    var waitUntilMs: Long = 0L
        private set

    /** Why the loop ended, for the status line. Empty while it runs. */
    var stopReason: String = ""
        private set

    /** True while the loop is on, in any phase except [Phase.STOPPED]/[Phase.OFF]. */
    val armed: Boolean
        get() = phase == Phase.LISTENING || phase == Phase.TRANSLATING || phase == Phase.WAITING

    /** True while the wearer is being given time to answer. */
    val waiting: Boolean
        get() = phase == Phase.WAITING

    /**
     * Turns the loop on and asks for the first listen. False when it was already on,
     * so a double press on the glasses cannot start two recordings.
     */
    fun arm(nowMs: Long): Boolean {
        if (armed) return false
        phase = Phase.LISTENING
        stopReason = ""
        waitUntilMs = nowMs
        return true
    }

    /** The microphone is open (or has just been asked to open). */
    fun onListenStarted() {
        if (armed) phase = Phase.LISTENING
    }

    /** The recorded sentence is on its way to Gemini. */
    fun onRecorded() {
        if (armed) phase = Phase.TRANSLATING
    }

    /**
     * A new translation is on screen: hold the cooldown so the wearer can read the
     * replies and answer. Returns the delay in milliseconds (0 when not armed).
     */
    fun onResult(nowMs: Long): Long = wait(nowMs, cooldownMs)

    /**
     * The model judged the input to be the wearer's own voice: nothing new to show and
     * nothing to read, so the microphone opens again almost at once (v0.2.1).
     */
    fun onIgnored(nowMs: Long): Long = wait(nowMs, retryMs)

    /**
     * Only noise or silence was recorded: say so, then come back to listening sooner
     * because there is no reply to read.
     */
    fun onNoSpeech(nowMs: Long): Long = wait(nowMs, retryMs)

    /** Something the wearer must fix: end the loop instead of retrying forever. */
    fun onStop(nowMs: Long, reason: String) {
        phase = Phase.STOPPED
        stopReason = reason
        waitUntilMs = nowMs
    }

    /** The wearer turned the loop off (or the microphone owner went away). */
    fun disarm(nowMs: Long = 0L) {
        phase = Phase.OFF
        stopReason = ""
        waitUntilMs = nowMs
    }

    /** True when the cooldown is over and the next listen should start now. */
    fun due(nowMs: Long): Boolean = armed && phase == Phase.WAITING && nowMs >= waitUntilMs

    /**
     * What a scheduled wake-up must do at [nowMs] — the one place a posted runnable
     * asks the state machine, so it can never drop the loop.
     *
     * v0.2.5: before this, the runnable asked [due] and returned when it was false. The
     * wait was posted with `Handler.postDelayed` (uptime milliseconds) and [due] was
     * measured with `SystemClock.elapsedRealtime()`. Those two clocks are not the same
     * number — they drift apart while the phone sleeps — so a wake-up that arrived one
     * millisecond early found `due` false and the loop ended there, silently, exactly
     * when the screen was off in a pocket. [Wake.Again] turns that case back into a
     * short re-post instead of the end of the conversation.
     */
    fun wake(nowMs: Long): Wake {
        if (!armed) return Wake.Idle
        return when (phase) {
            Phase.WAITING -> {
                val left = waitUntilMs - nowMs
                if (left > 0L) Wake.Again(left) else Wake.Listen
            }
            // Already listening (a press opened it first): the wake-up has nothing to do,
            // and must not open a second recording.
            Phase.LISTENING -> Wake.Idle
            else -> Wake.Idle
        }
    }

    /** Milliseconds left in the cooldown, 0 when not waiting. */
    fun remainingMs(nowMs: Long): Long =
        if (phase == Phase.WAITING) (waitUntilMs - nowMs).coerceAtLeast(0L) else 0L

    private fun wait(nowMs: Long, delayMs: Long): Long {
        if (!armed) return 0L
        phase = Phase.WAITING
        waitUntilMs = nowMs + delayMs
        return delayMs
    }

    companion object {
        /**
         * The wearer's time to answer. v0.2.1: 1.5 s instead of 3.5 s, because a longer
         * closed microphone lost the other person's next sentence during 연속 듣기.
         *
         * v0.2.4: 1.0 s. Nearly all of the old wait was spent after the wearer had
         * already read the card, with the microphone still closed to the other person,
         * so the next turn started half a second late on top of the model's own time.
         * The card stays on the glasses while the next listen runs, so nothing is lost
         * by answering a beat sooner.
         */
        const val COOLDOWN_MS = 1_000L

        /** Back to listening almost at once after an ignored or wordless recording. */
        const val RETRY_MS = 300L

        /** Status line while the cooldown runs. */
        const val MESSAGE_COOLDOWN = "대답 시간… 잠시 후 다시 듣습니다"
    }
}

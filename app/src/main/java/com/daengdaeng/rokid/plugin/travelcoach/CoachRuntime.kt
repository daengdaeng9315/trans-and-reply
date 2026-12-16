package com.daengdaeng.rokid.plugin.travelcoach

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * The one conversation state of the process. The settings screen and the plugin
 * service both read it and both listen for changes, so whatever the wearer does —
 * type on the phone, listen on the phone, or listen on the glasses — the page and
 * the HUD catch up without polling.
 *
 * v0.2.0 makes it the owner of two more things:
 *
 * - **연속 듣기** ([setContinuous]): after each translation it waits
 *   [ContinuousListen.COOLDOWN_MS] (1.0 s since v0.2.4) so the wearer can answer, then
 *   asks the same microphone owner for the next listen — by itself, with no press. The
 *   owners ([CoachSettingsActivity], [PocketMicService]) never know about the loop; they
 *   only report what happened ([nothingHeard], [listenFailed], [noteListenCancelled],
 *   and the outcome of [submitAudio]), and every report decides whether the loop
 *   waits, listens again, or ends.
 * - **the last few exchanges** ([recentTurns]) and the replies on screen, which ride
 *   along with the next Gemini request so a continuation is understood as one
 *   ([CoachStore.recentTurns] keeps them across a process restart).
 *
 * Everything that touches listeners runs on the main thread.
 */
object CoachRuntime {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "travelcoach-gemini").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArraySet<(CoachState) -> Unit>()

    private var ready = false
    private lateinit var store: CoachStore

    private var result: CoachResult? = null
    private var listening = false
    private var busy = false
    private var status = ""
    private var micPermissionNeeded = false
    private var phoneMicBlocked = false

    /** The last finished exchanges, oldest first, at most [CoachTurn.MAX_TURNS]. */
    private var recentTurns: List<CoachTurn> = emptyList()

    /** The 연속 듣기 state machine; the handlers below turn its steps into work. */
    private val continuous = ContinuousListen()
    private var nextListen: Runnable? = null
    private var watchdog: Runnable? = null

    /**
     * True while [CoachSettingsActivity] is on screen (set in onResume, cleared in
     * onPause). The phone microphone may only be opened from there, so this is the
     * one fact that decides whether a press on the glasses can use it.
     */
    private var phoneUiActive = false
    private var phoneListen: (() -> Unit)? = null
    private var phoneStop: (() -> Unit)? = null

    /**
     * The pocket listener ([PocketMicService]) while it runs: it owns the phone
     * microphone with the screen off, so a press on the glasses is handed to it
     * exactly the way a press is handed to the settings screen above.
     */
    private var pocketActive = false
    private var pocketListen: (() -> Unit)? = null
    private var pocketStop: (() -> Unit)? = null

    /**
     * The playback listener ([InternalAudioService], v0.2.2) while it runs: it owns the
     * `MediaProjection` and records what the phone itself plays, so a press on the
     * glasses is handed to it the same way as to the two microphone owners above.
     */
    private var internalServiceUp = false
    private var internalListen: (() -> Unit)? = null
    private var internalStop: (() -> Unit)? = null

    fun init(context: Context) {
        if (ready) return
        store = CoachStore(context.applicationContext)
        result = store.lastResult
        recentTurns = store.recentTurns
        ready = true
    }

    val settings: CoachStore
        get() = store

    fun state(): CoachState {
        ensureReady()
        return CoachState(
            result = result,
            language = store.language,
            micSource = store.micSource,
            listening = listening,
            busy = busy,
            status = status,
            micPermissionNeeded = micPermissionNeeded,
            phoneMicBlocked = phoneMicBlocked,
            phoneScreenActive = phoneScreenActive(),
            pocketActive = pocketServiceActive(),
            internalActive = internalServiceActive(),
            continuous = continuous.armed,
            continuousWaiting = continuous.waiting,
            conversationTurns = recentTurns.size,
        )
    }

    fun addListener(listener: (CoachState) -> Unit) {
        ensureReady()
        listeners += listener
        listener(state())
    }

    fun removeListener(listener: (CoachState) -> Unit) {
        listeners -= listener
    }

    fun lastResult(): CoachResult? {
        ensureReady()
        return result
    }

    /** The exchanges that will travel with the next request, oldest first. */
    fun conversation(): List<CoachTurn> {
        ensureReady()
        return recentTurns
    }

    /**
     * \"대화 초기화\": forgets the context and the card on the glasses, so a new
     * conversation (another shop, another day) starts clean.
     */
    fun clearConversation() {
        ensureReady()
        recentTurns = emptyList()
        store.recentTurns = emptyList()
        result = null
        store.lastResult = null
        status = "대화를 초기화했어요"
        emit()
    }

    fun setListening(value: Boolean, message: String = "") {
        ensureReady()
        listening = value
        if (message.isNotEmpty()) status = message
        emit()
    }

    fun setStatus(message: String) {
        ensureReady()
        status = message
        emit()
    }

    /**
     * Remembers that a listen attempt found no phone-microphone grant, so the
     * settings screen can put the permission button first instead of leaving the
     * wearer to find it.
     */
    fun setMicPermissionNeeded(value: Boolean) {
        ensureReady()
        if (micPermissionNeeded == value) return
        micPermissionNeeded = value
        emit()
    }

    /**
     * Remembers that a phone-microphone listen could not run — the coach screen is
     * not on — so the glasses can offer the glasses mic as one press instead of
     * repeating a listen that has nowhere to open.
     */
    fun setPhoneMicBlocked(value: Boolean) {
        ensureReady()
        if (phoneMicBlocked == value) return
        phoneMicBlocked = value
        emit()
    }

    // ---- 연속 듣기 -----------------------------------------------------------

    /** True while the loop is on. */
    fun continuousEnabled(): Boolean = ready && continuous.armed

    /**
     * Turns 연속 듣기 on or off from the glasses page, the HUD or the phone screen.
     *
     * On needs a microphone owner that can actually open: the pocket listener or the
     * phone screen. Without one nothing would ever be recorded, so the switch stays
     * off and the reason is what the glasses show. Off stops the recording it owns and
     * cancels the next listen immediately.
     */
    fun setContinuous(on: Boolean): Boolean {
        ensureReady()
        if (!on) {
            stopContinuous("연속 듣기를 껐어요")
            return false
        }
        if (continuous.armed) return true
        if (store.micSource == CoachMicSource.GLASSES) {
            status = "연속 듣기는 폰 마이크나 폰 내부 오디오로만 됩니다 · 설정에서 마이크를 바꿔 주세요"
            emit()
            return false
        }
        if (!hasMicrophoneOwner()) {
            status = if (store.micSource == CoachMicSource.INTERNAL) {
                InternalAudioSupport.MESSAGE_NEEDS_CONSENT
            } else {
                PhoneListenPolicy.MESSAGE_SCREEN_OFF
            }
            emit()
            return false
        }
        continuous.arm(now())
        status = MESSAGE_CONTINUOUS_ON
        emit()
        listenAgain()
        return true
    }

    fun toggleContinuous(): Boolean = setContinuous(!continuous.armed)

    /**
     * Ends the loop: the pending listen is cancelled at once, and the recording that
     * is open is closed the same way \"멈추기\" closes it (the sentence already spoken is
     * still translated). Called by the wearer's own stop, by a failure only they can
     * fix, and when the microphone owner goes away.
     */
    fun stopContinuous(reason: String = "", stopRecording: Boolean = true) {
        ensureReady()
        val wasArmed = continuous.armed
        continuous.disarm(now())
        cancelNext()
        cancelWatchdog()
        if (wasArmed && stopRecording) {
            requestPocketStop()
            requestPhoneStop()
            requestInternalStop()
        }
        if (reason.isNotBlank()) status = reason
        if (wasArmed || reason.isNotBlank()) emit()
    }

    /** Asks for the next listen now — the first one after the switch, or after a cooldown. */
    private fun listenAgain() {
        cancelNext()
        cancelWatchdog()
        if (!continuous.armed) return
        val started = when {
            store.micSource == CoachMicSource.INTERNAL -> requestInternalListen()
            pocketServiceActive() -> requestPocketListen()
            phoneScreenActive() -> requestPhoneListen()
            else -> false
        }
        if (!started) {
            stopContinuous(
                if (store.micSource == CoachMicSource.INTERNAL) {
                    InternalAudioSupport.MESSAGE_NEEDS_CONSENT
                } else {
                    PhoneListenPolicy.MESSAGE_SCREEN_OFF
                },
            )
            return
        }
        continuous.onListenStarted()
        armWatchdog()
    }

    private fun scheduleNext(delayMs: Long) {
        cancelNext()
        cancelWatchdog()
        if (!continuous.armed) return
        val runnable = Runnable {
            nextListen = null
            // v0.2.5: ask the state machine instead of a bare `due` check. A wake-up that
            // arrives before the wait is up (postDelayed counts uptime milliseconds, the
            // wait counts elapsedRealtime, and the two drift while the phone sleeps) is
            // re-posted for the little that is left rather than dropping the loop.
            when (val wake = continuous.wake(now())) {
                ContinuousListen.Wake.Listen -> listenAgain()
                is ContinuousListen.Wake.Again -> scheduleNext(wake.afterMs)
                ContinuousListen.Wake.Idle -> Unit
            }
        }
        nextListen = runnable
        main.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    /**
     * A listen that never opened (a press swallowed between the two main-loop hops)
     * would otherwise leave the loop silent for good: one check, well after any real
     * recording could still be running, asks again.
     */
    private fun armWatchdog() {
        cancelWatchdog()
        val runnable = Runnable {
            watchdog = null
            if (!continuous.armed) return@Runnable
            if (listening || busy) return@Runnable
            if (continuous.phase != ContinuousListen.Phase.LISTENING) return@Runnable
            listenAgain()
        }
        watchdog = runnable
        main.postDelayed(runnable, WATCHDOG_MS)
    }

    private fun cancelNext() {
        nextListen?.let(main::removeCallbacks)
        nextListen = null
    }

    private fun cancelWatchdog() {
        watchdog?.let(main::removeCallbacks)
        watchdog = null
    }

    private fun hasMicrophoneOwner(): Boolean = when (store.micSource) {
        CoachMicSource.INTERNAL -> internalServiceActive()
        CoachMicSource.GLASSES -> false
        CoachMicSource.PHONE -> pocketServiceActive() || phoneScreenActive()
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    // ---- the phone screen as the owner of the phone microphone -------------

    /**
     * Called by [CoachSettingsActivity] from onResume/onPause, with the two calls
     * the glasses' press is handed to while the screen is up.
     */
    fun setPhoneUi(
        active: Boolean,
        onListen: (() -> Unit)? = null,
        onStop: (() -> Unit)? = null,
    ) {
        ensureReady()
        phoneUiActive = active
        phoneListen = if (active) onListen else null
        phoneStop = if (active) onStop else null
        // A screen that is up can open the microphone again: the earlier refusal no
        // longer applies, and the glasses should stop offering the way around it.
        if (active && phoneMicBlocked) {
            phoneMicBlocked = false
        }
        // The screen was the ear the loop was using. Without pocket mode or the
        // playback listener there is nothing left that may open the phone, so the
        // loop ends instead of waking into silence.
        if (!active && continuous.armed && !pocketServiceActive() && !internalServiceActive()) {
            stopContinuous(STOP_SCREEN_AWAY, stopRecording = false)
        }
        emit()
    }

    /** True when the press may be handed to a coach screen that is actually up. */
    fun phoneScreenActive(): Boolean {
        if (!ready) return false
        return phoneUiActive && phoneListen != null
    }

    /**
     * Hands one listen to the phone screen. False when there is no screen to run it,
     * in which case nothing may open the microphone at all.
     */
    fun requestPhoneListen(): Boolean {
        ensureReady()
        val handler = phoneListen
        if (!phoneUiActive || handler == null) return false
        if (continuous.armed) {
            // A press (or the loop) starting a listen now makes any pending one moot.
            cancelNext()
            continuous.onListenStarted()
            armWatchdog()
        }
        // The request crosses one main-loop hop, so the screen may have paused in the
        // meantime: only the screen that asked may open the microphone.
        main.post { if (phoneUiActive && phoneListen === handler) runCatching { handler() } }
        return true
    }

    /** Asks the phone screen to end the listen it owns. False when it is not on screen. */
    fun requestPhoneStop(): Boolean {
        ensureReady()
        val handler = phoneStop
        if (!phoneUiActive || handler == null) return false
        main.post { runCatching { handler() } }
        return true
    }

    // ---- the pocket listener as the second owner of the phone microphone ----

    /**
     * Called by [PocketMicService] when it starts and stops, with the two calls a
     * press on the glasses is handed to. While this is set the phone microphone
     * needs no screen at all: the wearer can put the phone in a pocket, screen off,
     * and still press \"듣기\" on the glasses.
     */
    fun setPocketService(
        active: Boolean,
        onListen: (() -> Unit)? = null,
        onStop: (() -> Unit)? = null,
    ) {
        ensureReady()
        pocketActive = active
        pocketListen = if (active) onListen else null
        pocketStop = if (active) onStop else null
        if (active) {
            // The screen no longer has to be the one holding the microphone.
            phoneMicBlocked = false
            micPermissionNeeded = false
        } else if (continuous.armed && !phoneScreenActive() && !internalServiceActive()) {
            // Pocket mode was the ear the loop was using; with it gone there is none.
            stopContinuous(STOP_POCKET_AWAY, stopRecording = false)
        }
        emit()
    }

    /** True while the pocket listener is running, whatever the screen is doing. */
    fun pocketServiceActive(): Boolean {
        if (!ready) return false
        return pocketActive && pocketListen != null
    }

    /** Hands one listen to the pocket listener. False when it is not running. */
    fun requestPocketListen(): Boolean {
        ensureReady()
        val handler = pocketListen
        if (!pocketActive || handler == null) return false
        if (continuous.armed) {
            cancelNext()
            continuous.onListenStarted()
            armWatchdog()
        }
        main.post { if (pocketActive && pocketListen === handler) runCatching { handler() } }
        return true
    }

    /** Asks the pocket listener to end the recording it owns. */
    fun requestPocketStop(): Boolean {
        ensureReady()
        val handler = pocketStop
        if (!pocketActive || handler == null) return false
        main.post { runCatching { handler() } }
        return true
    }

    // ---- the playback listener as the third ear (v0.2.2) --------------------

    /**
     * Called by [InternalAudioService] once its `MediaProjection` is open and it can
     * capture what the phone plays, and again (with `active = false`) when it ends.
     * While it is set, a press of "듣기" — on the glasses, on the phone, or from the
     * 연속 듣기 loop — records phone playback instead of a microphone.
     *
     * Ending it also ends the loop: the source it was listening to is gone, and only
     * the wearer's next consent can bring it back.
     */
    fun setInternalService(
        active: Boolean,
        onListen: (() -> Unit)? = null,
        onStop: (() -> Unit)? = null,
    ) {
        ensureReady()
        internalServiceUp = active
        internalListen = if (active) onListen else null
        internalStop = if (active) onStop else null
        if (active) {
            // Neither a missing microphone grant nor a missing screen matters now: the
            // playback listener owns its own capture and runs with the screen off.
            phoneMicBlocked = false
            micPermissionNeeded = false
        } else if (store.micSource == CoachMicSource.INTERNAL && continuous.armed) {
            stopContinuous(STOP_INTERNAL_AWAY, stopRecording = false)
        }
        emit()
    }

    /** True while the playback listener is running, whatever the screen is doing. */
    fun internalServiceActive(): Boolean {
        if (!ready) return false
        return internalServiceUp && internalListen != null
    }

    /** Hands one listen to the playback listener. False when it is not running. */
    fun requestInternalListen(): Boolean {
        ensureReady()
        val handler = internalListen
        if (!internalServiceUp || handler == null) return false
        if (continuous.armed) {
            cancelNext()
            continuous.onListenStarted()
            armWatchdog()
        }
        main.post { if (internalServiceUp && internalListen === handler) runCatching { handler() } }
        return true
    }

    /** Asks the playback listener to end the recording it owns. */
    fun requestInternalStop(): Boolean {
        ensureReady()
        val handler = internalStop
        if (!internalServiceUp || handler == null) return false
        main.post { runCatching { handler() } }
        return true
    }

    // ---- asking Gemini -------------------------------------------------------

    /** Asks Gemini for a translation and replies to [utterance]. */
    fun submit(utterance: String) {
        ensureReady()
        val spoken = utterance.trim()
        if (spoken.isEmpty()) {
            setStatus("들은 말이 비어 있어요")
            return
        }
        if (!canAsk()) {
            stopIfKeyMissing()
            return
        }
        val key = store.apiKey
        val language = store.language
        val model = store.model
        val hint = store.hint
        val replies = result?.replies.orEmpty()
        val turns = recentTurns
        if (continuous.armed) continuous.onRecorded()
        beginTranslation()
        worker.execute {
            val outcome = GeminiClient.translate(key, model, language, spoken, hint, replies, turns)
            finishTranslation(outcome)
        }
    }

    /**
     * Asks Gemini for a translation and replies to the recording [wavBytes] — the
     * phone microphone's own WAV from [PhoneAudioRecorder], with no recogniser in
     * between. Everything the wearer sees (\"번역 중…\", the result, an error) is the
     * same as [submit], on the glasses page, the HUD and the phone at once.
     */
    fun submitAudio(wavBytes: ByteArray) {
        ensureReady()
        if (wavBytes.size <= WavUtil.HEADER_BYTES) {
            nothingHeard(PhoneAudioRecorder.MESSAGE_NOTHING)
            return
        }
        if (!canAsk()) {
            stopIfKeyMissing()
            return
        }
        val key = store.apiKey
        val language = store.language
        val model = store.model
        val hint = store.hint
        val replies = result?.replies.orEmpty()
        val turns = recentTurns
        if (continuous.armed) continuous.onRecorded()
        beginTranslation()
        worker.execute {
            val outcome = GeminiClient.translateAudio(key, model, language, wavBytes, hint, replies, turns)
            finishTranslation(outcome)
        }
    }

    /** A listen that ended without a sentence says so wherever the wearer is looking. */
    fun nothingHeard(message: String = PhoneAudioRecorder.MESSAGE_NOTHING) {
        ensureReady()
        listening = false
        status = message
        if (continuous.armed) {
            // Not a reason to end: the room was quiet. Show it, then listen again soon.
            status = message + " · 다시 듣습니다"
            scheduleNext(continuous.onNoSpeech(now()))
        }
        emit()
    }

    /**
     * A listen that failed. While the loop runs this ends it — no API key, no
     * microphone grant, a microphone another app holds: retrying every few seconds
     * would just repeat the same message.
     */
    fun listenFailed(permissionMissing: Boolean, message: String) {
        ensureReady()
        if (permissionMissing) micPermissionNeeded = true
        listening = false
        if (continuous.armed) {
            stopContinuous(message, stopRecording = false)
        } else {
            status = message
            emit()
        }
    }

    /**
     * A recording was dropped without a result (the screen went away, the wearer left
     * the app). The loop would otherwise wait for a translation that will never come.
     */
    fun noteListenCancelled() {
        ensureReady()
        listening = false
        if (!continuous.armed) return
        if (continuous.phase == ContinuousListen.Phase.TRANSLATING) return
        scheduleNext(continuous.onNoSpeech(now()))
        emit()
    }

    private fun stopIfKeyMissing() {
        if (continuous.armed && store.apiKey.isBlank()) {
            stopContinuous(KEY_MISSING, stopRecording = false)
        }
    }

    private fun canAsk(): Boolean {
        if (busy) {
            setStatus("아직 계산 중이에요")
            return false
        }
        if (store.apiKey.isBlank()) {
            setStatus(KEY_MISSING)
            return false
        }
        return true
    }

    private fun beginTranslation() {
        busy = true
        listening = false
        status = "번역 중…"
        emit()
    }

    private fun finishTranslation(outcome: GeminiClient.Outcome) {
        main.post {
            busy = false
            val fresh = outcome.result
            when {
                fresh != null -> {
                    result = fresh
                    store.lastResult = fresh
                    remember(fresh)
                    status = ""
                    if (continuous.armed) {
                        // The card is up: hold the wearer's answering time, then listen again.
                        status = ContinuousListen.MESSAGE_COOLDOWN
                        scheduleNext(continuous.onResult(now()))
                    }
                }
                outcome.ignored -> {
                    // The wearer's own voice: leave the card alone and listen again almost
                    // at once (v0.2.1) — there is no reply to read, and the other person
                    // may already be speaking.
                    status = outcome.error ?: GeminiClient.MESSAGE_IGNORED
                    if (continuous.armed) {
                        status = GeminiClient.MESSAGE_IGNORED + " · 다시 듣습니다"
                        scheduleNext(continuous.onIgnored(now()))
                    }
                }
                else -> {
                    val error = outcome.error ?: "번역하지 못했어요"
                    status = error
                    if (continuous.armed && GeminiClient.requiresUserFix(error)) {
                        stopContinuous(error, stopRecording = false)
                    } else if (continuous.armed) {
                        // Just noise: nothing to read, come back to listening quickly.
                        status = error + " · 다시 듣습니다"
                        scheduleNext(continuous.onNoSpeech(now()))
                    }
                }
            }
            emit()
        }
    }

    /** Adds the finished exchange to the context the next request carries. */
    private fun remember(fresh: CoachResult) {
        if (fresh.original.isBlank() && fresh.translation.isBlank()) return
        val turns = CoachTurn.trimmed(
            recentTurns + CoachTurn(
                other = fresh.original.trim(),
                translation = fresh.translation.trim(),
                at = System.currentTimeMillis(),
            ),
        )
        recentTurns = turns
        store.recentTurns = turns
    }

    private fun ensureReady() {
        check(ready) { "CoachRuntime.init() must run before use" }
    }

    private fun emit() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            broadcast()
        } else {
            main.post { broadcast() }
        }
    }

    private fun broadcast() {
        val snapshot = state()
        listeners.forEach { listener -> runCatching { listener(snapshot) } }
    }

    /** Status line the moment the switch goes on. */
    const val MESSAGE_CONTINUOUS_ON =
        "연속 듣기 켜짐 · 말이 끝나면 대답할 시간을 주고 다시 듣습니다"

    /** The ear the loop was using went away (phone screen paused). */
    const val STOP_SCREEN_AWAY =
        "폰 화면이 꺼져 연속 듣기를 멈췄어요 · 주머니 대기를 켜면 화면 없이도 계속 듣습니다"

    /** The ear the loop was using went away (pocket mode ended). */
    const val STOP_POCKET_AWAY = "주머니 대기를 껐어요 · 연속 듣기도 멈췄어요"

    /** v0.2.2: the playback listener ended, so its loop cannot listen any more. */
    const val STOP_INTERNAL_AWAY = "폰 내부 오디오를 껐어요 · 연속 듣기도 멈췄어요"

    private const val KEY_MISSING = "폰 설정에서 Gemini API 키를 먼저 저장해 주세요"

    /** Longest a listen may sit with nothing recorded before the loop asks again. */
    private const val WATCHDOG_MS = 20_000L
}

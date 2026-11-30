package com.daengdaeng.rokid.plugin.travelcoach

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * The one conversation state of the process. The settings screen and the plugin
 * service both read it and both listen for changes, so whatever the wearer does —
 * type on the phone, listen on the phone, or listen on the glasses — the page and
 * the HUD catch up without polling.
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

    /**
     * True while [CoachSettingsActivity] is on screen (set in onResume, cleared in
     * onPause). The phone microphone may only be opened from there, so this is the
     * one fact that decides whether a press on the glasses can use it.
     */
    private var phoneUiActive = false
    private var phoneListen: (() -> Unit)? = null
    private var phoneStop: (() -> Unit)? = null

    fun init(context: Context) {
        if (ready) return
        store = CoachStore(context.applicationContext)
        result = store.lastResult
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

    /** Asks Gemini for a translation and replies to [utterance]. */
    fun submit(utterance: String) {
        ensureReady()
        val spoken = utterance.trim()
        if (spoken.isEmpty()) {
            setStatus("들은 말이 비어 있어요")
            return
        }
        if (busy) {
            setStatus("아직 계산 중이에요")
            return
        }
        val key = store.apiKey
        if (key.isBlank()) {
            setStatus("폰 설정에서 Gemini API 키를 먼저 저장해 주세요")
            return
        }
        val language = store.language
        val model = store.model
        val hint = store.hint
        busy = true
        status = "번역 중…"
        emit()
        worker.execute {
            val outcome = GeminiClient.translate(key, model, language, spoken, hint)
            main.post {
                busy = false
                val fresh = outcome.result
                if (fresh != null) {
                    result = fresh
                    store.lastResult = fresh
                    status = ""
                } else {
                    status = outcome.error ?: "번역하지 못했어요"
                }
                emit()
            }
        }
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
}

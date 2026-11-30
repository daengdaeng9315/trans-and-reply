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
     * Remembers that the OS refused the phone microphone because the app was not
     * on screen, so the glasses can offer the glasses mic as one press instead of
     * repeating a listen that will be refused again.
     */
    fun setPhoneMicBlocked(value: Boolean) {
        ensureReady()
        if (phoneMicBlocked == value) return
        phoneMicBlocked = value
        emit()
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

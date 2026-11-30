package com.daengdaeng.rokid.plugin.travelcoach

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Why one listen ended without a sentence.
 *
 * [blockedByBackground] is the case that matters on Android 14+: the microphone
 * grant is there, but the OS will not let an app that is not on screen open the
 * microphone. That is not a setting the wearer can fix once and forget, so the
 * glasses have to say what to do next instead of leaving "듣는 중" on screen.
 *
 * [useSystemUi] marks the failures where this phone's in-app recogniser could not
 * be used at all — no recognition service, a binder error, an exception from the
 * service on start. The screen then opens the phone's own speech screen
 * (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`) instead of giving up.
 *
 * [detail] is the exact cause, `where · ExceptionName: message @ File.kt:line`, so
 * the settings screen can show what actually broke rather than a generic sentence.
 */
data class PhoneSpeechFailure(
    val message: String,
    val blockedByBackground: Boolean = false,
    val permissionMissing: Boolean = false,
    val useSystemUi: Boolean = false,
    val detail: String = "",
)

/**
 * The phone's own microphone, heard through Android's [SpeechRecognizer].
 *
 * The glasses mic is aimed at the wearer's mouth, so it only picks up the
 * wearer; when the point is to hear the other person, the phone in the pocket or
 * on the table is the better ear. One instance listens once: [start], then
 * exactly one of [onFinal] or [onFailed] (or [cancel] from the wearer).
 *
 * From v0.1.4 only [CoachSettingsActivity] creates one of these, with its own
 * Activity context, while the screen is up — Android 14+ hands the microphone to
 * no other caller. The plugin service must never construct one: a recognizer
 * opened from a headless service is what took [TravelCoachService] down and left
 * "The plugin cannot show this page now" on the glasses.
 *
 * From v0.1.5 nothing that happens in here may end the process. The recogniser is
 * platform code and, on some Samsung builds, its service fails in ways that are
 * not `Exception` at all (binder death, `LinkageError`, an exception thrown on the
 * service's own thread). So every entry point — [start], [cancel], [destroy],
 * creation, and all nine [RecognitionListener] callbacks — runs through [guard],
 * which turns any [Throwable] into one [onFailed] carrying its exact name. The
 * callbacks are also re-posted onto the main looper, because the settings screen
 * they drive may only be touched from there and a recogniser that delivers on
 * another thread would otherwise close the app from under the wearer.
 *
 * SpeechRecognizer may only be created, started and stopped from the main
 * thread, and its callbacks arrive there; every entry point re-posts itself onto
 * the main looper so the caller can call it from wherever it stands.
 */
class PhoneSpeechSession(
    private val context: Context,
    private val language: CoachLanguage,
    private val onReady: () -> Unit,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onFailed: (PhoneSpeechFailure) -> Unit,
    private val onEndOfSpeech: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext

    /**
     * The context the recognizer is created with. From v0.1.4 this is always an
     * Activity's own context, because the microphone only opens for an app on screen;
     * the application context survives only for the cheap package and permission checks
     * and as the second creation attempt (the microphone grant is the app's, not the
     * context's).
     */
    private val hostContext = context

    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var softRetries = 0
    private var destroyed = false

    /** The last creation or start error, kept so a failed creation can still say why. */
    private var lastError = ""

    /** Where the recognizer is right now; the service keeps its listening state in step with it. */
    val listening: Boolean
        get() = active

    fun start() = onMain { startNow() }

    /**
     * The wearer stopped listening: nothing is reported back. Ends this one-shot
     * session for good, including a soft-error retry that is still waiting to
     * start — otherwise the microphone would reopen after the wearer stopped.
     */
    fun cancel() = onMain {
        destroyed = true
        active = false
        runCatching { main.removeCallbacksAndMessages(null) }
        runCatching { recognizer?.cancel() }
        destroyRecognizer()
    }

    /** Releases the recognizer and the microphone. Idempotent. */
    fun destroy() = onMain {
        destroyed = true
        active = false
        runCatching { main.removeCallbacksAndMessages(null) }
        destroyRecognizer()
    }

    /** Runs [block] on the main thread, and never lets it throw into the caller. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            guard("session", block)
        } else {
            main.post { guard("session", block) }
        }
    }

    /**
     * The one place a [Throwable] is allowed to go: it becomes [onFailed] with its
     * exact name instead of an uncaught exception on the main thread.
     */
    private fun guard(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            failWith(where, t)
        }
    }

    private fun failWith(where: String, t: Throwable) {
        val detail = where + " · " + CrashReport.summary(null, t)
        lastError = detail
        active = false
        runCatching { main.removeCallbacksAndMessages(null) }
        destroyRecognizer()
        notifyFailed(
            if (t is SecurityException) {
                PhoneSpeechFailure(MESSAGE_BLOCKED, blockedByBackground = true, detail = detail)
            } else {
                PhoneSpeechFailure(MESSAGE_FAILED, useSystemUi = true, detail = detail)
            },
        )
    }

    /** [onFailed] itself is the screen's code: it must not be able to end the process either. */
    private fun notifyFailed(failure: PhoneSpeechFailure) {
        try {
            onFailed(failure)
        } catch (t: Throwable) {
            Log.e(TAG, "phone speech failure handler threw", t)
        }
    }

    /**
     * Delivers one recogniser callback on the main thread, with the same guard as the
     * entry points: a callback that throws (typically a view touched from a thread
     * that may not touch it) reports a failure instead of closing the app.
     */
    private fun deliver(where: String, block: () -> Unit) {
        val run = { guard(where, block) }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else main.post(run)
    }

    private fun startNow() {
        if (destroyed || active) return
        // Soft retries and the first start share one guard: a session that was
        // stopped or destroyed never listens again.
        if (!hasPermission(appContext)) {
            active = false
            notifyFailed(PhoneSpeechFailure(MESSAGE_PERMISSION, permissionMissing = true))
            return
        }
        if (!available(hostContext)) {
            active = false
            notifyFailed(
                PhoneSpeechFailure(
                    MESSAGE_UNAVAILABLE,
                    useSystemUi = true,
                    detail = "isRecognitionAvailable=false · 이 폰에 음성 인식 서비스가 없습니다",
                ),
            )
            return
        }
        val engine = recognizer ?: createRecognizer()
        if (engine == null) {
            active = false
            notifyFailed(
                PhoneSpeechFailure(
                    MESSAGE_UNAVAILABLE,
                    useSystemUi = true,
                    detail = lastError.ifBlank { "createSpeechRecognizer=null" },
                ),
            )
            return
        }
        val intent = intentFor(language)
        active = true
        try {
            engine.startListening(intent)
        } catch (t: Throwable) {
            // The recognizer refuses with a SecurityException when the OS holds the
            // microphone back from a background app; that is the screen-on case,
            // not a missing grant, so do not send the wearer to the permission page.
            val detail = "startListening · " + CrashReport.summary(null, t)
            active = false
            destroyRecognizer()
            notifyFailed(
                if (t is SecurityException) {
                    PhoneSpeechFailure(MESSAGE_BLOCKED, blockedByBackground = true, detail = detail)
                } else {
                    PhoneSpeechFailure(MESSAGE_FAILED, useSystemUi = true, detail = detail)
                },
            )
        }
    }

    /**
     * Creates the recogniser with this screen's context, and — if the phone refuses
     * that particular context — once more with the application context. Neither
     * attempt is allowed to throw; a null answer carries its reason in [lastError].
     */
    private fun createRecognizer(): SpeechRecognizer? {
        val created = tryCreate(hostContext) ?: tryCreate(appContext)
        recognizer = created
        return created
    }

    private fun tryCreate(source: Context): SpeechRecognizer? = try {
        SpeechRecognizer.createSpeechRecognizer(source).also { it.setRecognitionListener(listener) }
    } catch (t: Throwable) {
        lastError = "createSpeechRecognizer(" + (if (source === hostContext) "activity" else "app") + ") · " +
            CrashReport.summary(null, t)
        Log.e(TAG, "createSpeechRecognizer failed · $lastError", t)
        null
    }

    private fun destroyRecognizer() {
        val engine = recognizer ?: return
        recognizer = null
        runCatching { engine.destroy() }
    }

    /**
     * Endpointing is left a little longer than the platform default so a pause in
     * the middle of the other person's sentence does not cut the utterance short;
     * the recognizer still finishes on its own for a quiet room. The extras must
     * be Int — the recognizer silently drops a Long.
     *
     * No `EXTRA_CALLING_PACKAGE`: `createSpeechRecognizer` already binds the
     * recognizer to this package, and some vendor recognisers reject an intent that
     * names a package they cannot verify.
     */
    private fun intentFor(language: CoachLanguage): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, POSSIBLY_COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, MINIMUM_LENGTH_MS)
        }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?): Unit =
            deliver("onReadyForSpeech") { if (active) onReady() }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech(): Unit =
            deliver("onEndOfSpeech") { if (active) onEndOfSpeech() }

        override fun onError(error: Int): Unit =
            deliver("onError") { handleError(error) }

        override fun onResults(results: Bundle?): Unit =
            deliver("onResults") { handleResults(results) }

        override fun onPartialResults(partialResults: Bundle?): Unit =
            deliver("onPartialResults") { handlePartial(partialResults) }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun handleError(error: Int) {
        if (!active) return
        // A quiet or noisy room ends a listen as NO_MATCH / SPEECH_TIMEOUT,
        // and the online recognizer occasionally drops its connection mid
        // sentence (11). All three are worth another try on the same press;
        // anything else is reported to the wearer right away.
        if (error in SOFT_ERRORS && softRetries < MAX_SOFT_RETRIES) {
            softRetries += 1
            active = false
            destroyRecognizer()
            main.postDelayed({ guard("retry") { if (!destroyed) startNow() } }, RETRY_DELAY_MS)
            return
        }
        active = false
        destroyRecognizer()
        notifyFailed(failureFor(error))
    }

    private fun handleResults(results: Bundle?) {
        if (!active) return
        active = false
        val text = bestText(results)
        destroyRecognizer()
        if (text.isBlank()) {
            notifyFailed(PhoneSpeechFailure(MESSAGE_NOTHING))
        } else {
            onFinal(text)
        }
    }

    private fun handlePartial(partialResults: Bundle?) {
        if (!active) return
        val text = bestText(partialResults)
        if (text.isNotBlank()) onPartial(text)
    }

    private fun bestText(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.map(String::trim)
            ?.firstOrNull { it.isNotEmpty() }
            .orEmpty()

    /**
     * Android reports a background microphone block and a refused grant the same
     * way, so the current grant decides which of the two the wearer is actually
     * looking at.
     */
    private fun failureFor(error: Int): PhoneSpeechFailure = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        -> PhoneSpeechFailure(MESSAGE_NOTHING)
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            if (hasPermission(appContext)) {
                PhoneSpeechFailure(MESSAGE_BLOCKED, blockedByBackground = true)
            } else {
                PhoneSpeechFailure(MESSAGE_PERMISSION, permissionMissing = true)
            }
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> PhoneSpeechFailure("다른 앱이 마이크를 쓰고 있어요")
        SpeechRecognizer.ERROR_AUDIO ->
            PhoneSpeechFailure(MESSAGE_BLOCKED, blockedByBackground = true)
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER,
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        -> PhoneSpeechFailure("음성 인식 서버에 연결하지 못했어요 · 인터넷을 확인해 주세요")
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> PhoneSpeechFailure("잠깐 뒤에 다시 눌러 주세요")
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        -> PhoneSpeechFailure("이 폰에 ${language.sayWord} 음성 인식이 없어요 · 폰 설정에서 음성 인식 언어를 추가해 주세요")
        SpeechRecognizer.ERROR_CLIENT -> PhoneSpeechFailure("음성 인식을 다시 시작해 주세요", detail = "onError($error)")
        else -> PhoneSpeechFailure("음성 인식 오류($error)", detail = "onError($error)")
    }

    companion object {
        private const val TAG = "TravelCoach"

        const val MESSAGE_PERMISSION = "폰 설정에서 마이크 권한을 먼저 허용해 주세요"
        const val MESSAGE_NOTHING = "아무 말도 들리지 않았어요"

        /** Android 14+ while-in-use rule: the microphone needs the app on screen. */
        const val MESSAGE_BLOCKED =
            "폰 화면을 켜 둔 채로 다시 눌러 주세요 · 안경 마이크로 듣기로도 들을 수 있어요"

        /** The in-app recogniser could not be used; the screen has a way around it. */
        const val MESSAGE_FAILED = "폰 음성 인식을 열지 못했어요"

        private const val MESSAGE_UNAVAILABLE = "이 폰에서 음성 인식을 시작하지 못했어요"

        private val SOFT_ERRORS = setOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        )
        private const val MAX_SOFT_RETRIES = 2
        private const val RETRY_DELAY_MS = 250L

        private const val COMPLETE_SILENCE_MS = 1200
        private const val POSSIBLY_COMPLETE_SILENCE_MS = 800
        private const val MINIMUM_LENGTH_MS = 1000

        fun hasPermission(context: Context): Boolean = try {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            false
        }

        /** True when this phone has a speech recognition service at all. Never throws. */
        fun available(context: Context): Boolean = try {
            SpeechRecognizer.isRecognitionAvailable(context)
        } catch (t: Throwable) {
            Log.e(TAG, "isRecognitionAvailable threw", t)
            false
        }
    }
}

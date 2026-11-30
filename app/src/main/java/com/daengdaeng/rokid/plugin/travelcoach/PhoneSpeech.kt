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

/**
 * Why one listen ended without a sentence.
 *
 * [blockedByBackground] is the case that matters on Android 14+: the microphone
 * grant is there, but the OS will not let an app that is not on screen open the
 * microphone. That is not a setting the wearer can fix once and forget, so the
 * glasses have to say what to do next instead of leaving "듣는 중" on screen.
 */
data class PhoneSpeechFailure(
    val message: String,
    val blockedByBackground: Boolean = false,
    val permissionMissing: Boolean = false,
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
     * the application context survives only for the cheap package and permission checks.
     */
    private val hostContext = context

    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var softRetries = 0
    private var destroyed = false

    /** Where the recognizer is right now; the service keeps its listening state in step with it. */
    val listening: Boolean
        get() = active

    fun start() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { start() }
            return
        }
        if (destroyed || active) return
        // Soft retries and the first start share one guard: a session that was
        // stopped or destroyed never listens again.
        if (!hasPermission(appContext)) {
            active = false
            onFailed(PhoneSpeechFailure(MESSAGE_PERMISSION, permissionMissing = true))
            return
        }
        val engine = recognizer ?: createRecognizer()
        if (engine == null) {
            active = false
            onFailed(PhoneSpeechFailure(MESSAGE_UNAVAILABLE))
            return
        }
        val intent = intentFor(language, appContext.packageName)
        active = true
        runCatching { engine.startListening(intent) }.onFailure { error ->
            // The recognizer refuses with a SecurityException when the OS holds the
            // microphone back from a background app; that is the screen-on case,
            // not a missing grant, so do not send the wearer to the permission page.
            active = false
            destroyRecognizer()
            onFailed(
                if (error is SecurityException) {
                    PhoneSpeechFailure(MESSAGE_BLOCKED, blockedByBackground = true)
                } else {
                    PhoneSpeechFailure(MESSAGE_UNAVAILABLE)
                },
            )
        }
    }

    /**
     * The wearer stopped listening: nothing is reported back. Ends this one-shot
     * session for good, including a soft-error retry that is still waiting to
     * start — otherwise the microphone would reopen after the wearer stopped.
     */
    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { cancel() }
            return
        }
        destroyed = true
        active = false
        main.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel() }
        destroyRecognizer()
    }

    /** Releases the recognizer and the microphone. Idempotent. */
    fun destroy() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { destroy() }
            return
        }
        destroyed = true
        active = false
        main.removeCallbacksAndMessages(null)
        destroyRecognizer()
    }

    private fun createRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(hostContext)) return null
        val created = runCatching {
            SpeechRecognizer.createSpeechRecognizer(hostContext).also { it.setRecognitionListener(listener) }
        }.getOrNull() ?: return null
        recognizer = created
        return created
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
     */
    private fun intentFor(language: CoachLanguage, packageName: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, POSSIBLY_COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, MINIMUM_LENGTH_MS)
        }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (active) onReady()
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (active) onEndOfSpeech()
        }

        override fun onError(error: Int) {
            if (!active) return
            // A quiet or noisy room ends a listen as NO_MATCH / SPEECH_TIMEOUT,
            // and the online recognizer occasionally drops its connection mid
            // sentence (11). All three are worth another try on the same press;
            // anything else is reported to the wearer right away.
            if (error in SOFT_ERRORS && softRetries < MAX_SOFT_RETRIES) {
                softRetries += 1
                active = false
                destroyRecognizer()
                main.postDelayed({ if (!destroyed) start() }, RETRY_DELAY_MS)
                return
            }
            active = false
            destroyRecognizer()
            onFailed(failureFor(error))
        }

        override fun onResults(results: Bundle?) {
            if (!active) return
            active = false
            val text = bestText(results)
            destroyRecognizer()
            if (text.isBlank()) {
                onFailed(PhoneSpeechFailure(MESSAGE_NOTHING))
            } else {
                onFinal(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!active) return
            val text = bestText(partialResults)
            if (text.isNotBlank()) onPartial(text)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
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
        SpeechRecognizer.ERROR_CLIENT -> PhoneSpeechFailure("음성 인식을 다시 시작해 주세요")
        else -> PhoneSpeechFailure("음성 인식 오류($error)")
    }

    companion object {
        const val MESSAGE_PERMISSION = "폰 설정에서 마이크 권한을 먼저 허용해 주세요"
        const val MESSAGE_NOTHING = "아무 말도 들리지 않았어요"

        /** Android 14+ while-in-use rule: the microphone needs the app on screen. */
        const val MESSAGE_BLOCKED =
            "폰 화면을 켜 둔 채로 다시 눌러 주세요 · 안경 마이크로 듣기로도 들을 수 있어요"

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

        fun hasPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

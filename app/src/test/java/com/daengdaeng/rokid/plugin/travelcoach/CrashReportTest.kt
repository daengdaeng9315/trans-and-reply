package com.daengdaeng.rokid.plugin.travelcoach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.1.5's crash evidence: the one line the settings screen shows after the app has
 * died, and the line that decides whether to listen through the phone's own speech
 * screen instead of the in-app recogniser.
 */
class CrashReportTest {
    @Test
    fun `a summary names the thread, the exception and where in this plugin it came from`() {
        val line = CrashReport.summary("main", IllegalStateException("not on the main thread"))
        assertTrue(line.startsWith("main · IllegalStateException: not on the main thread"))
        assertTrue(line.contains("@ CrashReportTest."))
    }

    @Test
    fun `the exception name alone is enough when it carries no message`() {
        val line = CrashReport.summary(null, SecurityException())
        assertTrue(line.startsWith("SecurityException"))
        assertFalse(line.contains("SecurityException: "))
    }

    @Test
    fun `a multi-line platform message is flattened into one line`() {
        val line = CrashReport.summary("main", RuntimeException("first line\n  second line"))
        assertTrue(line.contains("first line second line"))
        assertFalse(line.contains("\n"))
    }

    @Test
    fun `a very long message is cut so the status line stays readable`() {
        val line = CrashReport.summary("main", RuntimeException("가".repeat(400)))
        assertTrue(line.length <= 300)
        assertTrue(line.endsWith("…") || line.contains("…"))
    }

    @Test
    fun `a crash inside the phone speech path is recognised as speech related`() {
        assertTrue(CrashReport.isSpeechRelated("main · DeadObjectException: binder died @ PhoneSpeech.kt:210"))
        assertTrue(CrashReport.isSpeechRelated("main · RuntimeException: SpeechRecognizer is not available"))
        assertTrue(CrashReport.isSpeechRelated("main · IllegalStateException: 음성 인식 서비스가 응답하지 않음"))
    }

    @Test
    fun `an unrelated crash does not move listening to the phone speech screen`() {
        assertFalse(CrashReport.isSpeechRelated("main · NullPointerException: null @ CoachStore.kt:31"))
        assertFalse(CrashReport.isSpeechRelated(null))
        assertFalse(CrashReport.isSpeechRelated(""))
    }

    @Test
    fun `a failed phone recording says what happened and why`() {
        val failure = PhoneAudioFailure(
            PhoneAudioRecorder.MESSAGE_START,
            detail = "runLoop · IllegalStateException: startRecording @ PhoneAudioRecorder.kt:141",
        )
        assertTrue(failure.message.contains("마이크"))
        assertTrue(failure.detail.contains("PhoneAudioRecorder"))
        assertFalse(failure.permissionMissing)
        // A missing grant is the one case the settings screen leads with.
        val denied = PhoneAudioFailure(PhoneAudioRecorder.MESSAGE_PERMISSION, permissionMissing = true)
        assertTrue(denied.permissionMissing)
        assertTrue(denied.message.contains("마이크 권한"))
    }
}

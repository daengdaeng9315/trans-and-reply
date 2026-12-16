package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * What actually goes over the wire in v0.1.6: the recording beside a one-line
 * instruction, in the same request that asks for the translation and the replies.
 * The response shape is shared with the typed path and is covered by
 * [CoachLogicTest].
 */
class GeminiAudioRequestTest {
    private fun wav(ms: Int): ByteArray {
        val pcm = ByteArray(WavUtil.bytesPerSecond() * ms / 1_000) { (it % 251).toByte() }
        return WavUtil.wrap(pcm)
    }

    @Test
    fun `the audio request carries the recording as inline wav data`() {
        val bytes = wav(900)
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, bytes, hint = "")
        val parts = body.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
        assertEquals(2, parts.length())

        val instruction = parts.getJSONObject(0).optString("text")
        assertTrue(instruction.contains("Listen to the audio of what the other person just said"))

        val inline = parts.getJSONObject(1).getJSONObject("inline_data")
        assertEquals("audio/wav", inline.getString("mime_type"))
        val decoded = Base64.getDecoder().decode(inline.getString("data"))
        assertTrue(decoded.contentEquals(bytes))
        assertEquals(WavUtil.HEADER_BYTES + WavUtil.bytesPerSecond() * 900 / 1_000, decoded.size)
    }

    @Test
    fun `the scene hint rides along with the audio instruction`() {
        val body = GeminiClient.audioBody(CoachLanguage.ENGLISH, wav(600), hint = "호텔 체크인")
        val instruction = body.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(instruction.contains("호텔 체크인"))
    }

    @Test
    fun `the request still asks for JSON from the model`() {
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = "")
        assertEquals("application/json", body.getJSONObject("generationConfig").getString("responseMimeType"))
        val system = body.getJSONObject("system_instruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(system.contains("\"translation\""))
        assertTrue(system.contains("\"replies\""))
        assertTrue(system.contains("Japanese"))
    }

    @Test
    fun `the request is capped at 1024 output tokens`() {
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = "")
        assertEquals(1024, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
        assertEquals(GeminiClient.MAX_OUTPUT_TOKENS, 1024)
    }

    @Test
    fun `only a 2_5 model is told to skip its reasoning pass`() {
        // v0.2.4: the thinking pass of the 2.5 family is pure delay for a translation.
        val body = GeminiClient.textBody(
            CoachLanguage.JAPANESE,
            "いくらですか",
            hint = "",
            model = "gemini-2.5-flash",
        )
        val thinking = body.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals(0, thinking.getInt("thinkingBudget"))
        assertTrue(GeminiClient.wantsNoThinking("gemini-2.5-flash-lite"))
    }

    @Test
    fun `the other models never receive thinkingConfig, which they refuse with 400`() {
        CoachStore.MODELS.forEach { model ->
            assertFalse(model, GeminiClient.wantsNoThinking(model))
            listOf(
                GeminiClient.textBody(CoachLanguage.JAPANESE, "いくらですか", hint = "", model = model),
                GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(300), hint = "", model = model),
            ).forEach { body ->
                val config = body.getJSONObject("generationConfig")
                assertEquals("application/json", config.getString("responseMimeType"))
                assertEquals(1024, config.getInt("maxOutputTokens"))
                assertFalse("$model must not carry thinkingConfig", config.has("thinkingConfig"))
            }
        }
    }

    @Test
    fun `only a socket that died before the answer is worth one more try`() {
        // A pooled connection the server had already closed: the write fails before any
        // status, so one fresh attempt is safe and saves the sentence.
        assertTrue(GeminiClient.shouldRetryOnFreshSocket(java.io.IOException("unexpected end of stream"), answered = false))
        // After a status the request was already handled — never send it twice.
        assertFalse(GeminiClient.shouldRetryOnFreshSocket(java.io.IOException("read failed"), answered = true))
        // A timeout may mean the model is still working: retrying would pay twice.
        assertFalse(GeminiClient.shouldRetryOnFreshSocket(java.net.SocketTimeoutException("timeout"), answered = false))
        // Anything that is not a connection failure is not retried.
        assertFalse(GeminiClient.shouldRetryOnFreshSocket(IllegalStateException("boom"), answered = false))
    }

    @Test
    fun `an empty recording is refused before any request is made`() {
        val outcome = GeminiClient.translateAudio(
            apiKey = "test-key",
            model = "gemini-3.5-flash-lite",
            language = CoachLanguage.JAPANESE,
            wavBytes = ByteArray(WavUtil.HEADER_BYTES),
            hint = "",
        )
        assertEquals("들은 소리가 비어 있어요", outcome.error)
    }

    @Test
    fun `a missing key says so before any request is made`() {
        val outcome = GeminiClient.translateAudio(
            apiKey = " ",
            model = "gemini-3.5-flash-lite",
            language = CoachLanguage.JAPANESE,
            wavBytes = wav(500),
            hint = "",
        )
        assertEquals("Gemini API 키를 먼저 저장해 주세요", outcome.error)
    }

    @Test
    fun `the audio instruction forbids inventing words over noise`() {
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = "")
        val instruction = body.getJSONArray("contents")
            .getJSONObject(0)
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(instruction.contains("Do not invent or hallucinate words"))
        assertTrue(instruction.contains("background noise"))
    }

    @Test
    fun `the system prompt asks for an empty answer rather than a made-up sentence`() {
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = "")
        val system = body.getJSONObject("system_instruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(system.contains("only noise, rustling or silence"))
        assertTrue(system.contains("instead of inventing an utterance"))
    }

    @Test
    fun `an audio answer that heard nothing is reported as nothing, not a translation`() {
        val empty = JSONObject().put("original", "").put("translation", "")
        assertTrue(GeminiClient.noSpeechHeard(empty, fallbackOriginal = ""))
        assertEquals("아무 말도 들리지 않았어요 · 주변 잡음만 녹음된 것 같아요", GeminiClient.MESSAGE_NO_SPEECH)
        // A typed sentence is never "nothing": the wearer really typed it.
        assertFalse(GeminiClient.noSpeechHeard(empty, fallbackOriginal = "これ、いくらですか？"))
        // And anything actually heard goes through the normal parse.
        assertFalse(
            GeminiClient.noSpeechHeard(
                JSONObject().put("original", "いくらですか").put("translation", "얼마예요?"),
                fallbackOriginal = "",
            ),
        )
    }

    @Test
    fun `the text request keeps its single utterance part`() {
        val body = GeminiClient.textBody(CoachLanguage.JAPANESE, "これ、いくらですか？", hint = "편의점 계산")
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(1, parts.length())
        val text = parts.getJSONObject(0).getString("text")
        assertTrue(text.contains("これ、いくらですか？"))
        assertTrue(text.contains("편의점 계산"))
        assertNotNull(JSONObject(body.toString()))
    }
}

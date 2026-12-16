package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.0's two additions to the Gemini request: the conversation context plus the
 * replies already on screen, and the `ignored` answer that tells the app the wearer
 * is hearing their own voice. Everything here is the real request body and a real
 * response body — no network.
 */
class GeminiContextTest {
    private fun turn(other: String, translation: String) = CoachTurn(other = other, translation = translation)

    private fun reply(text: String, pron: String = "하이", ko: String = "네") =
        CoachReply(text = text, pronunciation = pron, korean = ko)

    private fun wav(ms: Int): ByteArray {
        val pcm = ByteArray(WavUtil.bytesPerSecond() * ms / 1_000) { (it % 251).toByte() }
        return WavUtil.wrap(pcm)
    }

    /** A Gemini body as the endpoint really returns it: the JSON answer inside a text part. */
    private fun geminiBody(answer: JSONObject): String = JSONObject()
        .put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", answer.toString())),
                    ),
                ),
            ),
        )
        .toString()

    private fun audioInstruction(body: JSONObject): String = body.getJSONArray("contents")
        .getJSONObject(0)
        .getJSONArray("parts")
        .getJSONObject(0)
        .getString("text")

    private fun systemPrompt(body: JSONObject): String = body.getJSONObject("system_instruction")
        .getJSONArray("parts")
        .getJSONObject(0)
        .getString("text")

    // ---- the context that travels with the request -------------------------

    @Test
    fun `the past exchanges ride along with the audio request`() {
        val body = GeminiClient.audioBody(
            language = CoachLanguage.JAPANESE,
            wavBytes = wav(600),
            hint = "",
            turns = listOf(turn("これ、いくらですか？", "이거 얼마예요?"), turn("500円です", "500엔입니다")),
        )
        val instruction = audioInstruction(body)
        assertTrue(instruction.contains("Recent conversation"))
        assertTrue(instruction.contains("これ、いくらですか？ → 이거 얼마예요?"))
        assertTrue(instruction.contains("500円です → 500엔입니다"))
    }

    @Test
    fun `the replies on screen ride along as context, never as a reason to ignore`() {
        val body = GeminiClient.textBody(
            language = CoachLanguage.JAPANESE,
            utterance = "はい、お願いします",
            hint = "",
            replies = listOf(reply("はい、お願いします", pron = "하이, 오네가이시마스", ko = "네, 부탁합니다")),
        )
        val text = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            .getJSONObject(0).getString("text")
        assertTrue(text.contains("\"はい、お願いします\" [하이, 오네가이시마스] = 네, 부탁합니다"))
        // v0.2.1: a phrase that resembles a reply is still the other person, so it is
        // listed as context only and never as a reason to drop the utterance.
        assertTrue(text.contains("resembles a suggested reply"))
        assertFalse(text.contains("being read aloud"))
        assertTrue(text.contains("Only a clearly Korean utterance is the traveller speaking"))
        // The utterance itself is still there, after the context.
        assertTrue(text.indexOf("Recent conversation") < text.indexOf("Utterance:"))
    }

    @Test
    fun `a first sentence travels without any context block`() {
        val body = GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = "")
        val instruction = audioInstruction(body)
        assertFalse(instruction.contains("Recent conversation"))
        assertFalse(instruction.contains("Replies already shown"))
        assertNull(GeminiClient.contextBlock(emptyList(), emptyList()))
    }

    @Test
    fun `the scene hint and the context coexist`() {
        val body = GeminiClient.audioBody(
            language = CoachLanguage.JAPANESE,
            wavBytes = wav(500),
            hint = "편의점 계산",
            turns = listOf(turn("いらっしゃいませ", "어서 오세요")),
        )
        val instruction = audioInstruction(body)
        assertTrue(instruction.contains("편의점 계산"))
        assertTrue(instruction.contains("いらっしゃいませ → 어서 오세요"))
    }

    @Test
    fun `the system prompt ignores one case only - clearly Korean - and translates everything else`() {
        val system = systemPrompt(GeminiClient.audioBody(CoachLanguage.JAPANESE, wav(500), hint = ""))
        assertTrue(system.contains("\"ignored\": true"))
        assertTrue(system.contains("clearly and confidently Korean"))
        assertTrue(system.contains("Never translate the traveller's own words"))
        assertTrue(system.contains("treat the new utterance as the next line of the same conversation"))
        // v0.2.1: short or routine target-language phrases must be translated, not dropped.
        assertTrue(system.contains("short and routine phrases"))
        assertTrue(system.contains("ignore an utterance only because"))
        assertTrue(system.contains("treat it as "))
        // The hallucination guard from v0.1.8 is untouched.
        assertTrue(system.contains("only noise, rustling or silence"))
        assertTrue(system.contains("instead of inventing an utterance"))
        // The best-guess rule is stated before the ignore case, so the ignore case cannot
        // swallow an unclear recording.
        assertTrue(
            system.indexOf("still give your best guess instead of refusing") <
                system.indexOf("clearly and confidently Korean"),
        )
        // And nothing tells the model to drop the wearer's reading of a suggested reply.
        assertFalse(system.contains("being read aloud"))
        assertFalse(system.contains("Ignore rules"))
    }

    // ---- the answer that says "that was you" -------------------------------

    @Test
    fun `an ignored answer is reported as ignored and produces no card`() {
        val answer = JSONObject()
            .put("ignored", true)
            .put("original", "")
            .put("translation", "")
            .put("replies", JSONArray())
        val outcome = GeminiClient.parseAnswer(geminiBody(answer), CoachLanguage.JAPANESE, fallbackOriginal = "")
        assertNull(outcome.result)
        assertTrue(outcome.ignored)
        assertEquals(GeminiClient.MESSAGE_IGNORED, outcome.error)
        assertFalse(GeminiClient.requiresUserFix(outcome.error))
    }

    @Test
    fun `an ignored answer that still carries words is still ignored, not shown`() {
        val answer = JSONObject()
            .put("ignored", true)
            .put("original", "はい")
            .put("translation", "네")
            .put(
                "replies",
                JSONArray().put(JSONObject().put("text", "はい").put("pron", "하이").put("ko", "네")),
            )
        val outcome = GeminiClient.parseAnswer(geminiBody(answer), CoachLanguage.JAPANESE, fallbackOriginal = "")
        assertNull(outcome.result)
        assertTrue(outcome.ignored)
    }

    @Test
    fun `a normal answer is parsed as before`() {
        val answer = JSONObject()
            .put("ignored", false)
            .put("original", "いくらですか")
            .put("translation", "얼마예요?")
            .put("context", "가격을 묻고 있어요")
            .put(
                "replies",
                JSONArray().put(
                    JSONObject().put("text", "500円です").put("pron", "고햐쿠엔데스").put("ko", "500엔입니다"),
                ),
            )
        val outcome = GeminiClient.parseAnswer(geminiBody(answer), CoachLanguage.JAPANESE, fallbackOriginal = "")
        assertFalse(outcome.ignored)
        assertNotNull(outcome.result)
        assertEquals("얼마예요?", outcome.result!!.translation)
        assertEquals(CoachLanguage.JAPANESE, outcome.result!!.language)
        assertEquals(1, outcome.result!!.replies.size)
    }

    @Test
    fun `a recording with no words is nothing heard, not an ignore`() {
        val answer = JSONObject().put("original", "").put("translation", "")
        val outcome = GeminiClient.parseAnswer(geminiBody(answer), CoachLanguage.JAPANESE, fallbackOriginal = "")
        assertNull(outcome.result)
        assertFalse(outcome.ignored)
        assertEquals(GeminiClient.MESSAGE_NO_SPEECH, outcome.error)
    }

    @Test
    fun `only errors the wearer must fix end the loop`() {
        assertTrue(GeminiClient.requiresUserFix("폰 설정에서 Gemini API 키를 먼저 저장해 주세요"))
        assertTrue(GeminiClient.requiresUserFix("무료 한도를 넘었어요. 잠시 뒤 다시 시도해 주세요"))
        assertTrue(GeminiClient.requiresUserFix("API 키가 승인되지 않았어요 (키·프로젝트 확인)"))
        assertTrue(GeminiClient.requiresUserFix("요청이 거부됐어요 (모델 이름·키 확인) · API key not valid"))
        assertTrue(GeminiClient.requiresUserFix("모델 이름을 찾을 수 없어요. 모델 칸을 확인해 주세요"))
        assertFalse(GeminiClient.requiresUserFix(GeminiClient.MESSAGE_NO_SPEECH))
        assertFalse(GeminiClient.requiresUserFix("아무 말도 들리지 않았어요"))
        assertFalse(GeminiClient.requiresUserFix(GeminiClient.MESSAGE_IGNORED))
        assertFalse(GeminiClient.requiresUserFix(null))
        assertFalse(GeminiClient.requiresUserFix(" "))
    }

    @Test
    fun `a temporary failure keeps the loop listening`() {
        // v0.2.5: a tunnel, a hotel's Wi-Fi, one 500, one answer that did not parse — all
        // of them ended 연속 듣기 in v0.2.4. Each is worth the next listen instead.
        assertFalse(GeminiClient.requiresUserFix("Gemini 연결 실패: UnknownHostException"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 연결 실패: SocketTimeoutException"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 서버 오류(500). 잠시 뒤 다시 시도해 주세요"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 서버 오류(503). 잠시 뒤 다시 시도해 주세요"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 응답을 읽지 못했어요. 모델 이름을 확인해 주세요"))
        assertFalse(GeminiClient.requiresUserFix("Gemini가 JSON이 아닌 답을 보냈어요. 다시 시도해 주세요"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 응답을 해석하지 못했어요"))
        assertFalse(GeminiClient.requiresUserFix("Gemini 응답에 번역이 없었어요"))
    }

    // ---- the context store -------------------------------------------------

    @Test
    fun `the conversation keeps only the last few turns, oldest dropped first`() {
        val turns = (1..6).map { index -> CoachTurn("상대 $index", "번역 $index", index.toLong()) }
        val trimmed = CoachTurn.trimmed(turns)
        assertEquals(CoachTurn.MAX_TURNS, trimmed.size)
        assertEquals(CoachTurn.MAX_TURNS, 4)
        assertEquals(listOf("상대 3", "상대 4", "상대 5", "상대 6"), trimmed.map { it.other })
    }

    @Test
    fun `turns round-trip through the stored json`() {
        val turns = listOf(turn("これ、いくらですか？", "이거 얼마예요?"), turn("500円です", "500엔입니다"))
        val parsed = CoachTurn.listFromJson(CoachTurn.listToJson(turns))
        assertEquals(turns.map { it.other }, parsed.map { it.other })
        assertEquals(turns.map { it.translation }, parsed.map { it.translation })
        assertTrue(CoachTurn.listFromJson(null).isEmpty())
        assertTrue(CoachTurn.listFromJson("not json").isEmpty())
        // An empty turn is dropped rather than sent as a blank line.
        assertNull(CoachTurn.fromJson(JSONObject().put("o", " ").put("t", "")))
    }

    // ---- what the page and the HUD offer ------------------------------------

    @Test
    fun `the page offers the continuous switch next to listen`() {
        val state = CoachState(
            result = null,
            language = CoachLanguage.JAPANESE,
            micSource = CoachMicSource.PHONE,
            listening = false,
            busy = false,
            status = "",
            phoneScreenActive = true,
        )
        val page = CoachPages.page(state, revision = 1)
        val body = page.body
        assertTrue(body is com.anezium.rokidbus.shared.PageBody.Summary)
        val rows = (body as com.anezium.rokidbus.shared.PageBody.Summary).items
        assertEquals(listOf("listen", "auto"), rows.map { it.id })
        assertEquals("연속 듣기 켜기", rows[1].label)
        assertTrue(page.actions.any { it.id == CoachPages.ACTION_AUTO })
    }

    @Test
    fun `with the loop on the page says how to stop it and shows the cooldown`() {
        val waiting = CoachState(
            result = null,
            language = CoachLanguage.JAPANESE,
            micSource = CoachMicSource.PHONE,
            listening = false,
            busy = false,
            status = ContinuousListen.MESSAGE_COOLDOWN,
            phoneScreenActive = true,
            continuous = true,
            continuousWaiting = true,
        )
        val rows = (CoachPages.page(waiting, revision = 2).body as com.anezium.rokidbus.shared.PageBody.Summary).items
        assertEquals("연속 듣기 끄기", rows[1].label)
        assertTrue(rows[1].sub.orEmpty().contains("대답 시간"))
        assertTrue(rows[1].sub.orEmpty().contains("누르면 멈춥니다"))
    }

    @Test
    fun `the hud bar carries the continuous switch and its cooldown`() {
        val base = CoachState(
            result = null,
            language = CoachLanguage.JAPANESE,
            micSource = CoachMicSource.PHONE,
            listening = false,
            busy = false,
            status = "",
            phoneScreenActive = true,
        )
        assertEquals("연속 켜기", CoachInk.data(base).getString("auto"))
        val on = base.copy(continuous = true)
        assertEquals("연속 끄기", CoachInk.data(on).getString("auto"))
        val waiting = on.copy(continuousWaiting = true, status = ContinuousListen.MESSAGE_COOLDOWN)
        assertEquals("대답 시간…", CoachInk.data(waiting).getString("auto"))
        assertTrue(CoachInk.data(waiting).getString("st").contains("대답 시간"))
        // The bar really draws it, beside listen and close.
        assertTrue(CoachInk.PAGE.contains("bindtap=\"auto\""))
        assertTrue(CoachInk.PAGE.contains("{{ auto }}"))
    }
}

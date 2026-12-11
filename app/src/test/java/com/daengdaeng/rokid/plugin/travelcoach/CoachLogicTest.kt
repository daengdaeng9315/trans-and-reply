package com.daengdaeng.rokid.plugin.travelcoach

import com.anezium.rokidbus.client.plugin.NexusPage
import com.anezium.rokidbus.shared.PageBody
import com.anezium.rokidbus.shared.PageTarget
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parts of v0.1.4 that can be checked without a phone: the page that the
 * glasses ask for, which ear a listen press may use, the one-press way out when
 * the phone microphone has nowhere to open, and the JSON that goes over the wire.
 */
class CoachLogicTest {
    private fun reply(text: String) = CoachReply(text = text, pronunciation = "발음", korean = "뜻")

    private fun result(replies: List<CoachReply> = listOf(reply("はい"), reply("いいえ"), reply("いくらですか"))): CoachResult =
        CoachResult(
            language = CoachLanguage.JAPANESE,
            original = "これ、いくらですか？",
            translation = "이거 얼마예요?",
            context = "가격을 묻고 있어요",
            replies = replies,
            tip = "손가락으로 가리키면 좋아요",
            createdAt = 0L,
        )

    private fun state(
        micSource: CoachMicSource = CoachMicSource.PHONE,
        listening: Boolean = false,
        phoneMicBlocked: Boolean = false,
        micPermissionNeeded: Boolean = false,
        phoneScreenActive: Boolean = false,
        pocketActive: Boolean = false,
        result: CoachResult? = null,
        continuous: Boolean = false,
        continuousWaiting: Boolean = false,
    ) = CoachState(
        result = result,
        language = CoachLanguage.JAPANESE,
        micSource = micSource,
        listening = listening,
        busy = false,
        status = "",
        micPermissionNeeded = micPermissionNeeded,
        phoneMicBlocked = phoneMicBlocked,
        phoneScreenActive = phoneScreenActive,
        pocketActive = pocketActive,
        continuous = continuous,
        continuousWaiting = continuousWaiting,
    )

    // ---- where a listen press may go ---------------------------------------

    @Test
    fun `the phone mic is only used while the coach screen is up`() {
        assertEquals(PhoneListenRoute.PHONE_SCREEN, PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = true))
        assertEquals(PhoneListenRoute.NEEDS_SCREEN, PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = false))
    }

    @Test
    fun `the glasses mic never needs the phone screen`() {
        assertEquals(PhoneListenRoute.GLASSES, PhoneListenPolicy.route(CoachMicSource.GLASSES, phoneUiActive = true))
        assertEquals(PhoneListenRoute.GLASSES, PhoneListenPolicy.route(CoachMicSource.GLASSES, phoneUiActive = false))
        assertEquals(
            PhoneListenRoute.GLASSES,
            PhoneListenPolicy.route(CoachMicSource.GLASSES, phoneUiActive = false, pocketActive = true),
        )
    }

    @Test
    fun `pocket mode answers the press with the screen off`() {
        assertEquals(
            PhoneListenRoute.POCKET,
            PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = false, pocketActive = true),
        )
        // Pocket mode is the ear even when the screen happens to be up.
        assertEquals(
            PhoneListenRoute.POCKET,
            PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = true, pocketActive = true),
        )
    }

    @Test
    fun `the screen-off sentence says what to do and names the glasses mic`() {
        val message = PhoneListenPolicy.MESSAGE_SCREEN_OFF
        assertEquals(
            "폰에서 여행 코치 화면이나 '주머니 대기'를 켜 주세요 · 안경 마이크로 듣기로도 들을 수 있어요",
            message,
        )
        assertTrue(message.contains("안경 마이크"))
    }

    // ---- settings values ---------------------------------------------------

    @Test
    fun `language falls back to japanese and keeps its speech tag`() {
        assertEquals(CoachLanguage.JAPANESE, CoachLanguage.fromCode(null))
        assertEquals(CoachLanguage.JAPANESE, CoachLanguage.fromCode("ko"))
        assertEquals(CoachLanguage.ENGLISH, CoachLanguage.fromCode("en"))
        assertEquals("ja-JP", CoachLanguage.JAPANESE.speechTag)
        assertEquals("en-US", CoachLanguage.ENGLISH.speechTag)
    }

    @Test
    fun `mic source defaults to the phone and round-trips its id`() {
        assertEquals(CoachMicSource.PHONE, CoachMicSource.fromId(null))
        assertEquals(CoachMicSource.PHONE, CoachMicSource.fromId("phone"))
        assertEquals(CoachMicSource.GLASSES, CoachMicSource.fromId("glasses"))
        assertEquals(CoachMicSource.GLASSES, CoachMicSource.fromId(CoachMicSource.GLASSES.id))
    }

    // ---- page --------------------------------------------------------------

    @Test
    fun `a fresh page offers listen and the continuous switch, nothing else`() {
        val page = CoachPages.page(state(), revision = 7) as NexusPage.Content
        assertEquals(7L, page.revision)
        assertTrue(page.live)
        val rows = (page.body as PageBody.Summary).items
        assertEquals(listOf("listen", "auto"), rows.map { it.id })
        assertEquals(listOf(CoachPages.ACTION_LISTEN, CoachPages.ACTION_AUTO), page.actions.map { it.id })
    }

    @Test
    fun `every row action is one of the page's actions`() {
        // The hub rejects a page whose row points at an action the page does not list
        // (`INVALID_PAGE`), and the glasses then show nothing at all. Check it for the
        // states that build the most rows.
        val states = listOf(
            state(),
            state(phoneMicBlocked = true),
            state(listening = true),
            state(result = result()),
            state(result = result(), continuous = true, continuousWaiting = true),
            state(micSource = CoachMicSource.GLASSES, phoneMicBlocked = true, result = result()),
        )
        states.forEachIndexed { index, snapshot ->
            val page = CoachPages.page(snapshot, revision = index.toLong()) as NexusPage.Content
            val declared = page.actions.map { it.id }.toSet()
            val targets = (page.body as PageBody.Summary).items.mapNotNull { row ->
                val target = row.target
                if (target is PageTarget.Action) target.actionId else null
            }
            assertTrue("state $index points at an undeclared action", declared.containsAll(targets))
            // And the other way round is fine too, but every action must be reachable.
            assertEquals(targets.toSet(), declared)
        }
    }

    @Test
    fun `a refused phone mic adds the glasses-mic row and action`() {
        val page = CoachPages.page(state(phoneMicBlocked = true), revision = 8) as NexusPage.Content
        val rows = (page.body as PageBody.Summary).items
        assertEquals(listOf("listen", "auto", "listen_glasses"), rows.map { it.id })
        assertTrue(page.actions.any { it.id == CoachPages.ACTION_LISTEN_GLASSES })
        // The page says what to do instead of leaving the wearer with a silent listen.
        assertTrue((page.body as PageBody.Summary).text.orEmpty().contains("안경 마이크"))
        assertTrue((page.body as PageBody.Summary).text.orEmpty().contains("폰에서 여행 코치 화면이나 '주머니 대기'를 켜"))
    }

    @Test
    fun `without the phone screen the listen row says where the microphone opens`() {
        val page = CoachPages.page(state(phoneScreenActive = false), revision = 13) as NexusPage.Content
        val body = page.body as PageBody.Summary
        val listen = body.items.first { it.id == "listen" }
        assertTrue(listen.sub.orEmpty().contains("폰에서 여행 코치 화면이나 '주머니 대기'를"))
        // Before a press the page stays short: the glasses-mic row comes with the refusal.
        assertEquals(listOf("listen", "auto"), body.items.map { it.id })
        // v0.2.1: two facts only (마이크·상태), which is what buys the replies their room.
        assertEquals(listOf("mic", "state"), body.facts.map { it.id })
        assertFalse(body.facts.any { it.id == "phone" || it.id == "lang" })
    }

    @Test
    fun `with the phone screen up the listen row promises the phone mic`() {
        val page = CoachPages.page(state(phoneScreenActive = true), revision = 14) as NexusPage.Content
        val body = page.body as PageBody.Summary
        val listen = body.items.first { it.id == "listen" }
        assertTrue(listen.sub.orEmpty().contains("폰 마이크"))
        assertFalse(listen.sub.orEmpty().contains("켜야 열립니다"))
        assertEquals(listOf("mic", "state"), body.facts.map { it.id })
    }

    @Test
    fun `with pocket mode on the page says the screen may stay off`() {
        val page = CoachPages.page(
            state(phoneScreenActive = false, pocketActive = true),
            revision = 15,
        ) as NexusPage.Content
        val body = page.body as PageBody.Summary
        val listen = body.items.first { it.id == "listen" }
        assertTrue(listen.sub.orEmpty().contains("주머니 대기"))
        assertTrue(listen.sub.orEmpty().contains("화면이 꺼져 있어도"))
        assertEquals(listOf("mic", "state"), body.facts.map { it.id })
    }

    @Test
    fun `listening replaces listen with stop`() {
        val page = CoachPages.page(state(listening = true), revision = 9) as NexusPage.Content
        assertEquals(listOf(CoachPages.ACTION_STOP, CoachPages.ACTION_AUTO), page.actions.map { it.id })
        assertFalse(page.actions.any { it.id == CoachPages.ACTION_LISTEN_GLASSES })
    }

    @Test
    fun `glasses mic never shows the phone-mic way out`() {
        val page = CoachPages.page(
            state(micSource = CoachMicSource.GLASSES, phoneMicBlocked = true),
            revision = 10,
        ) as NexusPage.Content
        val rows = (page.body as PageBody.Summary).items
        // The page still offers the continuous switch, but never the phone-mic way out.
        assertEquals(listOf("listen", "auto"), rows.map { it.id })
    }

    @Test
    fun `a result puts the three replies first, then the controls`() {
        val page = CoachPages.page(state(result = result()), revision = 11) as NexusPage.Content
        val rows = (page.body as PageBody.Summary).items
        // v0.2.1: r0~r2 are the first three rows, so all three answers are visible
        // without scrolling; listen/auto follow and the HUD stays last.
        assertEquals(listOf("r0", "r1", "r2", "listen", "auto", "hud"), rows.map { it.id })
        // v0.1.9: the big bold label carries the Korean meaning and its reading;
        // the small line carries only the sentence in the other language.
        assertEquals("뜻 (발음)", rows[0].label)
        assertEquals("はい", rows[0].sub)
        assertEquals("이거 얼마예요?", (page.body as PageBody.Summary).primary)
        assertEquals("これ、いくらですか？", (page.body as PageBody.Summary).secondary)
    }

    @Test
    fun `a reply label drops an empty half instead of empty brackets`() {
        val noReading = CoachReply(text = "はい", pronunciation = " ", korean = "네")
        assertEquals("네", CoachPages.replyLabel(noReading))
        val noMeaning = CoachReply(text = "はい", pronunciation = "하이", korean = "")
        assertEquals("하이", CoachPages.replyLabel(noMeaning))
        val neither = CoachReply(text = "はい", pronunciation = "", korean = " ")
        assertEquals("はい", CoachPages.replyLabel(neither))
    }

    @Test
    fun `a reply sub is the sentence alone, or nothing when it is missing`() {
        assertEquals("はい", CoachPages.replyLine(reply("はい")))
        assertNull(CoachPages.replyLine(CoachReply(text = " ", pronunciation = "하이", korean = "네")))
    }

    @Test
    fun `a reply row leaves sub empty rather than inventing a hint`() {
        val page = CoachPages.page(
            state(result = result(listOf(CoachReply(text = "", pronunciation = "하이", korean = "네")))),
            revision = 12,
        ) as NexusPage.Content
        val rows = (page.body as PageBody.Summary).items
        assertEquals("r0", rows[0].id)
        assertEquals("네 (하이)", rows[0].label)
        assertNull(rows[0].sub)
    }

    @Test
    fun `the reply label is clipped like every other row`() {
        val long = CoachReply(text = "あ".repeat(100), pronunciation = "가".repeat(100), korean = "뜻".repeat(60))
        val label = CoachPages.clip(CoachPages.replyLabel(long), 120)
        assertEquals(120, label.length)
        assertTrue(label.endsWith("…"))
    }

    @Test
    fun `the fallback page never reports the page as unavailable`() {
        val page = CoachPages.fallbackPage(revision = 42, reason = "IllegalStateException")
        assertTrue(page is NexusPage.Content)
        val content = page as NexusPage.Content
        assertEquals(42L, content.revision)
        assertEquals("여행 코치", content.title)
        assertTrue((content.body as PageBody.Summary).text.orEmpty().contains("다시 열"))
        assertFalse(content.live)
    }

    @Test
    fun `say action ids round-trip and reject anything else`() {
        assertEquals(0, CoachPages.sayIndex(CoachPages.sayAction(0)))
        assertEquals(2, CoachPages.sayIndex(CoachPages.sayAction(2)))
        assertNull(CoachPages.sayIndex("listen"))
        assertNull(CoachPages.sayIndex("say:-1"))
        assertNull(CoachPages.sayIndex("say:x"))
    }

    @Test
    fun `clip keeps short text and shortens long text with an ellipsis`() {
        assertEquals("짧은 말", CoachPages.clip("짧은 말", 10))
        val clipped = CoachPages.clip("가".repeat(20), 10)
        assertEquals(10, clipped.length)
        assertTrue(clipped.endsWith("…"))
    }

    // ---- HUD ---------------------------------------------------------------

    @Test
    fun `hud names the glasses mic once the phone mic was refused`() {
        val data = CoachInk.data(state(phoneMicBlocked = true))
        assertEquals("듣기 · 안경 마이크", data.getString("mic"))
        assertTrue(data.getString("st").contains("안경 마이크"))
    }

    @Test
    fun `hud shows the translation and one entry per reply`() {
        val data = CoachInk.data(state(result = result()))
        assertEquals("이거 얼마예요?", data.getString("tr"))
        assertEquals(3, data.getJSONArray("replies").length())
        assertFalse(data.getBoolean("empty"))
    }

    @Test
    fun `hud puts the meaning and reading on top and the sentence underneath`() {
        val first = CoachInk.data(state(result = result())).getJSONArray("replies").getJSONObject(0)
        assertEquals("뜻 (발음)", first.getString("main"))
        assertEquals("はい", first.getString("sub"))
        assertFalse(first.has("t"))
    }

    @Test
    fun `hud shows whichever half of the reading exists without empty brackets`() {
        val noReading = CoachReply(text = "はい", pronunciation = "", korean = "네")
        var reply = CoachInk.data(state(result = result(listOf(noReading)))).getJSONArray("replies").getJSONObject(0)
        assertEquals("네", reply.getString("main"))
        val noMeaning = CoachReply(text = "はい", pronunciation = "하이", korean = "")
        reply = CoachInk.data(state(result = result(listOf(noMeaning)))).getJSONArray("replies").getJSONObject(0)
        assertEquals("하이", reply.getString("main"))
        assertEquals("はい", reply.getString("sub"))
    }

    @Test
    fun `the hud page draws the meaning big and the sentence small`() {
        val page = CoachInk.PAGE
        val block = { selector: String ->
            page.substringAfter("$selector {").substringBefore("}")
        }
        assertTrue(page.contains("class=\"rep-main\">{{ item.main }}"))
        assertTrue(page.contains("class=\"rep-sub\">{{ item.sub }}"))
        val main = block(".rep-main")
        val sub = block(".rep-sub")
        listOf(
            "font-size: 28rpx;",
            "font-weight: 700;",
            "line-height: 36rpx;",
            "color: var(--color-text-primary);",
        ).forEach { rule -> assertTrue("`.rep-main` lost `$rule`", main.contains(rule)) }
        listOf(
            "font-size: 20rpx;",
            "font-weight: 400;",
            "line-height: 26rpx;",
            "color: var(--color-primary);",
        ).forEach { rule -> assertTrue("`.rep-sub` lost `$rule`", sub.contains(rule)) }
        val card = block(".rep")
        assertTrue(card.contains("border-width: 2rpx;"))
        assertTrue(card.contains("border-color: var(--border-color-default);"))
    }

    // ---- stored result -----------------------------------------------------

    @Test
    fun `a result round-trips through json`() {
        val original = result()
        val parsed = CoachResult.fromJsonString(original.toJsonString())
        assertNotNull(parsed)
        assertEquals(original.translation, parsed!!.translation)
        assertEquals(original.replies.map { it.text }, parsed.replies.map { it.text })
        assertEquals(CoachLanguage.JAPANESE, parsed.language)
    }

    @Test
    fun `a result with neither original nor translation is rejected`() {
        assertNull(CoachResult.fromJson(JSONObject().put("translation", "").put("original", "")))
        assertNull(CoachResult.fromJsonString("not json"))
        assertNull(CoachResult.fromJsonString(null))
    }

    @Test
    fun `more than three replies are cut to three`() {
        val replies = JSONArray()
        repeat(5) { index -> replies.put(JSONObject().put("text", "대답 $index")) }
        val parsed = CoachResult.fromJson(
            JSONObject()
                .put("translation", "번역")
                .put("replies", replies),
        )
        assertNotNull(parsed)
        assertEquals(CoachResult.MAX_REPLIES, parsed!!.replies.size)
    }
}

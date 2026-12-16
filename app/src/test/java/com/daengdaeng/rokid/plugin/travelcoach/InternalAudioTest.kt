package com.daengdaeng.rokid.plugin.travelcoach

import com.anezium.rokidbus.client.plugin.NexusPage
import com.anezium.rokidbus.shared.PageBody
import com.anezium.rokidbus.shared.PageTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.2 — 폰 내부 오디오 (phone playback capture). The capture itself needs a phone,
 * a `MediaProjection` and the system's consent dialog, but everything the feature
 * decides can be checked here: which ear a press goes to, what the glasses and the
 * phone say when playback is not started yet, and which audio usages are captured.
 */
class InternalAudioTest {
    private fun state(
        micSource: CoachMicSource = CoachMicSource.INTERNAL,
        listening: Boolean = false,
        internalActive: Boolean = false,
        continuous: Boolean = false,
        phoneScreenActive: Boolean = false,
        pocketActive: Boolean = false,
        status: String = "",
    ) = CoachState(
        result = null,
        language = CoachLanguage.JAPANESE,
        micSource = micSource,
        listening = listening,
        busy = false,
        status = status,
        phoneScreenActive = phoneScreenActive,
        pocketActive = pocketActive,
        internalActive = internalActive,
        continuous = continuous,
    )

    // ---- the third ear -----------------------------------------------------

    @Test
    fun `playback is a third source and keeps the two old ones intact`() {
        assertEquals(CoachMicSource.PHONE, CoachMicSource.fromId(null))
        assertEquals(CoachMicSource.PHONE, CoachMicSource.fromId("phone"))
        assertEquals(CoachMicSource.GLASSES, CoachMicSource.fromId("glasses"))
        assertEquals(CoachMicSource.INTERNAL, CoachMicSource.fromId("internal"))
        assertEquals(CoachMicSource.INTERNAL, CoachMicSource.fromId(CoachMicSource.INTERNAL.id))
        assertEquals("내부 오디오", CoachMicSource.INTERNAL.shortLabel)
        assertEquals(listOf("phone", "glasses", "internal"), CoachMicSource.entries.map { it.id })
    }

    @Test
    fun `a press goes to playback only once the wearer turned it on`() {
        assertEquals(
            PhoneListenRoute.INTERNAL,
            PhoneListenPolicy.route(CoachMicSource.INTERNAL, phoneUiActive = true, internalActive = true),
        )
        assertEquals(
            PhoneListenRoute.INTERNAL,
            PhoneListenPolicy.route(CoachMicSource.INTERNAL, phoneUiActive = false, internalActive = true),
        )
        // Chosen but not started: the consent dialog only exists on the phone, and
        // neither the coach screen nor pocket mode can replace it.
        assertEquals(
            PhoneListenRoute.INTERNAL_NEEDS_START,
            PhoneListenPolicy.route(CoachMicSource.INTERNAL, phoneUiActive = true, pocketActive = true),
        )
        assertEquals(
            PhoneListenRoute.INTERNAL_NEEDS_START,
            PhoneListenPolicy.route(CoachMicSource.INTERNAL, phoneUiActive = false),
        )
    }

    @Test
    fun `the two microphone routes are unchanged by the new source`() {
        assertEquals(PhoneListenRoute.PHONE_SCREEN, PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = true))
        assertEquals(PhoneListenRoute.NEEDS_SCREEN, PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = false))
        assertEquals(
            PhoneListenRoute.POCKET,
            PhoneListenPolicy.route(CoachMicSource.PHONE, phoneUiActive = false, pocketActive = true, internalActive = true),
        )
        assertEquals(PhoneListenRoute.GLASSES, PhoneListenPolicy.route(CoachMicSource.GLASSES, phoneUiActive = true))
    }

    // ---- platform rules ----------------------------------------------------

    @Test
    fun `playback capture exists from Android 10 and says so otherwise`() {
        assertFalse(InternalAudioSupport.isSupported(28))
        assertTrue(InternalAudioSupport.isSupported(29))
        assertTrue(InternalAudioSupport.isSupported(30))
        assertTrue(InternalAudioSupport.isSupported(36))
        assertTrue(InternalAudioSupport.unsupportedMessage(28).contains("Android 10"))
        assertEquals("", InternalAudioSupport.unsupportedMessage(30))
        assertTrue(InternalAudioSupport.describe(28).contains("Android 10"))
        assertEquals(InternalAudioSupport.MESSAGE_RUNNING, InternalAudioSupport.describe(34))
    }

    @Test
    fun `the capture configuration matches media, game and unknown audio`() {
        // The platform's own numbers: USAGE_UNKNOWN 0, USAGE_MEDIA 1, USAGE_GAME 2.
        // Any other usage (a call, an assistant) is never captured.
        assertEquals(listOf(1, 2, 0), InternalAudioSupport.USAGES)
        assertEquals(3, InternalAudioSupport.USAGES.toSet().size)
        assertFalse(InternalAudioSupport.USAGES.contains(4)) // USAGE_ALARM
        assertFalse(InternalAudioSupport.USAGES.contains(6)) // USAGE_ASSISTANT
    }

    @Test
    fun `every playback message says what to do next`() {
        listOf(
            InternalAudioSupport.MESSAGE_UNSUPPORTED,
            InternalAudioSupport.MESSAGE_NEEDS_CONSENT,
            InternalAudioSupport.MESSAGE_DENIED,
            InternalAudioSupport.MESSAGE_CAPTURE_START,
            InternalAudioSupport.MESSAGE_NOTHING,
            InternalAudioSupport.MESSAGE_STOPPED,
            InternalAudioSupport.MESSAGE_RUNNING,
            InternalAudioSupport.MESSAGE_LISTENING,
        ).forEach { message ->
            assertTrue("empty message", message.isNotBlank())
        }
        assertTrue(InternalAudioSupport.MESSAGE_NEEDS_CONSENT.contains("폰 설정"))
        assertTrue(InternalAudioSupport.MESSAGE_NOTHING.contains("소리"))
        // The one thing the system dialog makes people fear: it does not record the screen.
        assertFalse(InternalAudioSupport.MESSAGE_RUNNING.contains("녹화"))
    }

    // ---- the glasses -------------------------------------------------------

    @Test
    fun `before playback is started the page sends the wearer to the phone`() {
        val page = CoachPages.page(state(internalActive = false), revision = 21) as NexusPage.Content
        val body = page.body as PageBody.Summary
        val listen = body.items.first { it.id == "listen" }
        assertEquals("듣기", page.actions.first { it.id == CoachPages.ACTION_LISTEN }.label)
        assertTrue(listen.sub.orEmpty().contains("폰 내부 오디오로 듣기"))
        assertTrue(body.text.orEmpty().contains("폰 내부 오디오로 듣기"))
        // The mic fact names the chosen source, not the phone microphone.
        assertEquals("내부 오디오", body.facts.first { it.id == "mic" }.value)
        // No phone-mic way out: that row belongs to the phone microphone only.
        assertFalse(body.items.any { it.id == "listen_glasses" })
    }

    @Test
    fun `with playback running the page says what it hears`() {
        val page = CoachPages.page(state(internalActive = true), revision = 22) as NexusPage.Content
        val body = page.body as PageBody.Summary
        val listen = body.items.first { it.id == "listen" }
        assertTrue(listen.sub.orEmpty().contains("유튜브·영상"))
        assertTrue(listen.sub.orEmpty().contains("주위 말은 안 들어요"))
        assertFalse(body.text.orEmpty().contains("화면 공유 허용"))
    }

    @Test
    fun `the playback page never points at an action it does not declare`() {
        listOf(
            state(internalActive = false),
            state(internalActive = true),
            state(internalActive = true, continuous = true),
            state(internalActive = true, listening = true),
            state(internalActive = false, listening = true),
        ).forEachIndexed { index, snapshot ->
            val page = CoachPages.page(snapshot, revision = index.toLong()) as NexusPage.Content
            val declared = page.actions.map { it.id }.toSet()
            val targets = (page.body as PageBody.Summary).items.mapNotNull { row ->
                (row.target as? PageTarget.Action)?.actionId
            }
            assertTrue("state $index points at an undeclared action", declared.containsAll(targets))
            assertEquals(targets.toSet(), declared)
        }
    }

    @Test
    fun `the hud names playback and asks for the consent when it is missing`() {
        assertEquals(
            "듣기 · 내부 오디오",
            CoachInk.data(state(internalActive = true)).getString("mic"),
        )
        val off = CoachInk.data(state(internalActive = false))
        assertEquals("듣기 · 폰에서 켜기", off.getString("mic"))
        assertTrue(off.getString("st").contains("폰 내부 오디오로 듣기"))
    }

    // ---- media is not a conversation --------------------------------------

    @Test
    fun `the playback gate waits longer but splits a line on a shorter quiet`() {
        // A paused video should not end the listen as "nothing heard" after 6 s, and a
        // player's near-silence between lines is shorter than a room's.
        val gate = ListenGate(waitForSpeechMs = 10_000L, silenceToStopMs = 900L, maxRecordMs = 15_000L)
        gate.begin(0L)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(50.0, 6_000L))
        assertFalse(gate.speechStarted)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(900.0, 6_050L))
        assertTrue(gate.speechStarted)
        assertEquals(ListenGate.Decision.CONTINUE, gate.onLevel(100.0, 6_500L))
        assertEquals(ListenGate.Decision.DONE, gate.onLevel(100.0, 7_000L))
        // The phone microphone's own gate still stops after 1.0 s of quiet (v0.2.5).
        val phone = ListenGate().apply { begin(0L) }
        assertEquals(ListenGate.Decision.CONTINUE, phone.onLevel(900.0, 50L))
        assertEquals(ListenGate.Decision.CONTINUE, phone.onLevel(100.0, 1_000L))
        assertEquals(ListenGate.Decision.DONE, phone.onLevel(100.0, 1_100L))
    }

    @Test
    fun `the playback gate reports nothing only after its own wait`() {
        val gate = ListenGate(waitForSpeechMs = 10_000L)
        gate.begin(0L)
        var last = ListenGate.Decision.CONTINUE
        for (ms in 0..10_000 step 50) {
            last = gate.onLevel(20.0, ms.toLong())
            if (last != ListenGate.Decision.CONTINUE) break
        }
        assertEquals(ListenGate.Decision.NOTHING, last)
    }
}

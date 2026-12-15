package com.daengdaeng.rokid.plugin.travelcoach

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.anezium.rokidbus.client.PluginRegistrationResult
import com.anezium.rokidbus.client.plugin.NexusInkCloseReason
import com.anezium.rokidbus.client.plugin.NexusInkProblem
import com.anezium.rokidbus.client.plugin.NexusInkSurfaceSession
import com.anezium.rokidbus.client.plugin.NexusPage
import com.anezium.rokidbus.client.plugin.NexusPageAction
import com.anezium.rokidbus.client.plugin.NexusPageClosed
import com.anezium.rokidbus.client.plugin.NexusPageRequest
import com.anezium.rokidbus.client.plugin.NexusPageResult
import com.anezium.rokidbus.client.plugin.NexusPageVisibility
import com.anezium.rokidbus.client.plugin.NexusPluginService
import com.anezium.rokidbus.client.plugin.NexusReader
import com.anezium.rokidbus.client.plugin.NexusReaderAnchor
import com.anezium.rokidbus.client.plugin.NexusReaderSegment
import com.anezium.rokidbus.client.plugin.NexusReaderSegmentKind
import com.anezium.rokidbus.client.plugin.NexusSdkResult
import com.anezium.rokidbus.client.plugin.NexusSpeechCallbacks
import com.anezium.rokidbus.client.plugin.NexusSpeechError
import com.anezium.rokidbus.client.plugin.NexusSpeechSession
import com.anezium.rokidbus.client.plugin.NexusSpeechState
import com.anezium.rokidbus.client.plugin.NexusSpeechStopReason
import com.anezium.rokidbus.client.plugin.NexusSurfaceSession
import com.anezium.rokidbus.client.plugin.NexusTtsCallbacks
import com.anezium.rokidbus.client.plugin.NexusTtsDoneReason
import com.anezium.rokidbus.client.plugin.NexusTtsSession
import com.anezium.rokidbus.shared.plugin.NexusInputEvent
import org.json.JSONObject

/**
 * The headless plugin: launcher page, two-column Ink HUD, glasses speech in and
 * the chosen reply out. All of it is a view over [CoachRuntime], which the phone
 * settings screen writes to as well — so a translation typed on the phone shows
 * up on the glasses the next time the page is opened, and a listen started on
 * the glasses updates both.
 */
class TravelCoachService : NexusPluginService() {
    private val main = Handler(Looper.getMainLooper())
    private var ink: NexusInkSurfaceSession? = null
    private var readerSurface: NexusSurfaceSession? = null
    private var speech: NexusSpeechSession? = null
    private var tts: NexusTtsSession? = null

    private var lastPageRequest: NexusPageRequest? = null
    private var pageRevision = 0L
    private var pageVisible = false
    private var hudActive = false
    private var readerKey = 0

    private var pendingPush: Runnable? = null

    private val stateListener: (CoachState) -> Unit = { schedulePush() }

    override fun onCreate() {
        super.onCreate()
        CoachRuntime.init(this)
        CoachRuntime.addListener(stateListener)
    }

    override fun onDestroy() {
        CoachRuntime.removeListener(stateListener)
        pendingPush?.let(main::removeCallbacks)
        pendingPush = null
        speech?.stop()
        speech = null
        // The phone microphone belongs to the pocket listener or the settings screen,
        // never to this service; both are asked to let go of it, and the playback
        // listener for what the phone plays.
        CoachRuntime.requestPocketStop()
        CoachRuntime.requestPhoneStop()
        CoachRuntime.requestInternalStop()
        // Without this service nothing can show a translation, so a loop that kept
        // listening would only hold the microphone.
        CoachRuntime.stopContinuous()
        tts?.close()
        tts = null
        ink = null
        readerSurface = null
        hudActive = false
        super.onDestroy()
    }

    // ---- pages -------------------------------------------------------------

    override fun onNexusPageRequest(request: NexusPageRequest): NexusPage {
        if (request.pageId != CoachPages.MAIN) return NexusPage.Unavailable
        // Nothing in building our own page may end as `Unavailable`: the glasses
        // draw that as "The plugin cannot show this page now", which tells the
        // wearer nothing and looks like the plugin is broken.
        return runCatching {
            CoachRuntime.init(this)
            lastPageRequest = request
            pageRevision = maxOf(pageRevision, request.minimumRevision ?: 0L) + 1
            CoachPages.page(CoachRuntime.state(), pageRevision)
        }.getOrElse { error ->
            pageRevision = maxOf(pageRevision + 1, (request.minimumRevision ?: 0L) + 1)
            CoachPages.fallbackPage(pageRevision, error.javaClass.simpleName)
        }
    }

    override fun onNexusPageAction(action: NexusPageAction): NexusPageResult {
        if (action.pageId != CoachPages.MAIN) return NexusPageResult.rejected()
        return runCatching {
            when (action.actionId) {
                CoachPages.ACTION_LISTEN -> {
                    startListening()
                    NexusPageResult.done("듣는 중")
                }
                CoachPages.ACTION_LISTEN_GLASSES -> {
                    startGlassesListening("안경 마이크로 듣는 중… · 내 목소리만 들려요")
                    NexusPageResult.done("듣는 중")
                }
                CoachPages.ACTION_STOP -> {
                    stopListening()
                    NexusPageResult.done("멈췄어요")
                }
                CoachPages.ACTION_AUTO -> {
                    // v0.2.0: the wearer's own switch; it answers with what really happened
                    // (it stays off when no phone microphone can open, and says why).
                    val wantOn = !CoachRuntime.continuousEnabled()
                    val on = CoachRuntime.setContinuous(wantOn)
                    NexusPageResult.done(
                        when {
                            on -> "연속 듣기 켜짐"
                            wantOn -> CoachPages.clip(CoachRuntime.state().status, 40)
                            else -> "연속 듣기 꺼짐"
                        },
                    )
                }
                CoachPages.ACTION_HUD -> NexusPageResult.done()
                else -> {
                    val index = CoachPages.sayIndex(action.actionId) ?: return NexusPageResult.rejected()
                    speak(index)
                    NexusPageResult.done()
                }
            }
        }.getOrElse {
            CoachRuntime.setStatus("방금 누른 동작을 하지 못했어요 · 다시 눌러 주세요")
            NexusPageResult.done("다시 시도")
        }
    }

    override fun onNexusPageVisibility(visibility: NexusPageVisibility) {
        if (visibility.pageId != CoachPages.MAIN) return
        pageVisible = visibility.visible
        if (visibility.visible) schedulePush()
    }

    override fun onNexusPageClosed(closed: NexusPageClosed) {
        if (closed.pageId != CoachPages.MAIN) return
        pageVisible = false
        lastPageRequest = null
    }

    override fun onNexusRegistrationState(result: Int) {
        if (result == PluginRegistrationResult.APPROVED) return
        pageVisible = false
        lastPageRequest = null
        ink = null
        readerSurface = null
        hudActive = false
    }

    // ---- immersion ---------------------------------------------------------

    override fun onNexusOpen() {
        CoachRuntime.init(this)
        showHud(CoachRuntime.state())
    }

    override fun onNexusClose() {
        speech?.stop()
        speech = null
        if (CoachRuntime.continuousEnabled()) CoachRuntime.setContinuous(false)
        CoachRuntime.requestPocketStop()
        CoachRuntime.requestPhoneStop()
        CoachRuntime.requestInternalStop()
        CoachRuntime.setListening(false, "")
        tts?.close()
        tts = null
        ink = null
        readerSurface = null
        hudActive = false
    }

    override fun onNexusInput(event: NexusInputEvent) {
        if (event.action != KeyEvent.ACTION_DOWN) return
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> closeSelf()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> toggleListening()
            else -> Unit
        }
    }

    override fun onNexusInkAction(surfaceId: String, actionId: String, dataset: JSONObject) {
        if (surfaceId != HUD_SURFACE) return
        when (actionId) {
            ACTION_SAY -> {
                val index = dataset.optString("i").trim().toIntOrNull() ?: return
                speak(index)
            }
            ACTION_LISTEN -> toggleListening()
            ACTION_AUTO -> CoachRuntime.setContinuous(!CoachRuntime.continuousEnabled())
            ACTION_CLOSE -> closeSelf()
            else -> Unit
        }
    }

    override fun onNexusInkClosed(surfaceId: String, reason: NexusInkCloseReason) {
        if (surfaceId != HUD_SURFACE) return
        ink = null
        hudActive = false
    }

    override fun onNexusInkError(surfaceId: String, problems: List<NexusInkProblem>) {
        if (surfaceId != HUD_SURFACE) return
        ink = null
        hudActive = false
        // Ink could not be compiled or drawn: fall back to the reader surface,
        // which needs only the `surfaces` grant.
        showReader(CoachRuntime.state())
    }

    private fun showHud(state: CoachState) {
        if (nexusClient?.supportsInkSurface == true) {
            val session = nexusInkSurfaceSession(HUD_SURFACE)
            if (session != null) {
                ink = session
                val shown = session.show(
                    page = CoachInk.PAGE,
                    data = CoachInk.data(state),
                    handlesBack = false,
                )
                hudActive = shown == NexusSdkResult.SENT
                if (!hudActive) {
                    ink = null
                    showReader(state)
                }
                return
            }
        }
        showReader(state)
    }

    private fun showReader(state: CoachState) {
        val session = nexusSurfaceSession(HUD_SURFACE) ?: return
        readerSurface = session
        val result = state.result
        val segments = mutableListOf<NexusReaderSegment>()
        segments += NexusReaderSegment(NexusReaderSegmentKind.HEADER, "상대방 말")
        segments += NexusReaderSegment(
            NexusReaderSegmentKind.PROSE,
            result?.translation.orEmpty().ifBlank { "듣기를 눌러 상대방 말을 들어보세요" },
        )
        result?.original?.takeIf { it.isNotBlank() }?.let {
            segments += NexusReaderSegment(NexusReaderSegmentKind.ASIDE, "원문: $it")
        }
        if (result != null) {
            segments += NexusReaderSegment(NexusReaderSegmentKind.HEADER, "이렇게 답하세요")
            result.replies.forEachIndexed { index, reply ->
                segments += NexusReaderSegment(
                    NexusReaderSegmentKind.PROSE,
                    "${index + 1}. ${reply.text}",
                )
                if (reply.pronunciation.isNotBlank()) {
                    segments += NexusReaderSegment(NexusReaderSegmentKind.ASIDE, "발음: ${reply.pronunciation}")
                }
                if (reply.korean.isNotBlank()) {
                    segments += NexusReaderSegment(NexusReaderSegmentKind.ASIDE, "뜻: ${reply.korean}")
                }
            }
        }
        if (state.status.isNotBlank()) {
            segments += NexusReaderSegment(NexusReaderSegmentKind.ASIDE, state.status)
        }
        if (result?.context?.isNotBlank() == true) {
            segments += NexusReaderSegment(NexusReaderSegmentKind.ASIDE, result.context)
        }
        readerKey += 1
        val shown = session.showReader(
            NexusReader(
                title = "여행 코치",
                subtitle = state.language.label,
                footer = "ENTER 듣기 · BACK 닫기",
                contentKey = "travelcoach-hud-$readerKey",
                handlesBack = true,
                segments = segments,
                anchor = NexusReaderAnchor.TOP,
            ),
        )
        hudActive = shown == NexusSdkResult.SENT
    }

    private fun closeSelf() {
        val inkSession = ink
        if (inkSession != null) {
            inkSession.hide()
            ink = null
            hudActive = false
            return
        }
        val reader = readerSurface
        if (reader != null) {
            reader.hide()
            readerSurface = null
            hudActive = false
            return
        }
        if (lastPageRequest != null) CoachRuntime.setStatus("안경 뒤로 가기로 닫아 주세요")
    }

    // ---- pushing state to whatever is on the glasses -----------------------

    private fun schedulePush() {
        if (pendingPush != null) return
        val runnable = Runnable {
            pendingPush = null
            val state = CoachRuntime.state()
            if (hudActive) pushHud(state)
            if (pageVisible) pushPage(state)
        }
        pendingPush = runnable
        main.postDelayed(runnable, PUSH_DELAY_MS)
    }

    private fun pushHud(state: CoachState) {
        val inkSession = ink
        if (inkSession != null) {
            if (nexusClient?.supportsInkSurface == true) inkSession.update(CoachInk.data(state))
            return
        }
        if (readerSurface != null) showReader(state)
    }

    private fun pushPage(state: CoachState) {
        val request = lastPageRequest ?: return
        val client = nexusClient ?: return
        pageRevision += 1
        client.publishPage(request, CoachPages.page(state, pageRevision))
    }

    // ---- speech in ---------------------------------------------------------

    private fun toggleListening() {
        if (CoachRuntime.state().listening) stopListening() else startListening()
    }

    /**
     * "듣기" always means "hear the other person", so the phone microphone answers
     * by default; the glasses microphone stays available for the wearer's own voice.
     *
     * This service never records and never creates a recogniser. The phone microphone
     * has two owners, and a press is handed to whichever is up ([PhoneListenPolicy]):
     * [PocketMicService] when pocket mode is on (screen off, phone in a pocket —
     * v0.1.6), otherwise [CoachSettingsActivity] while its screen is up. With neither,
     * nothing opens the microphone, the page says what to turn on, and it offers the
     * glasses mic as one press. That is what keeps a press from taking the service
     * down with it and leaving "The plugin cannot show this page now" on the glasses.
     */
    private fun startListening() {
        CoachRuntime.setMicPermissionNeeded(false)
        val route = PhoneListenPolicy.route(
            micSource = CoachRuntime.settings.micSource,
            phoneUiActive = CoachRuntime.phoneScreenActive(),
            pocketActive = CoachRuntime.pocketServiceActive(),
            internalActive = CoachRuntime.internalServiceActive(),
        )
        when (route) {
            PhoneListenRoute.GLASSES -> startGlassesListening()
            PhoneListenRoute.NEEDS_SCREEN -> {
                // No screen and no pocket mode, so no microphone: the blocked flag carries
                // the guidance to the page, the HUD and the phone at once.
                CoachRuntime.setPhoneMicBlocked(true)
                CoachRuntime.setListening(false, "")
            }
            PhoneListenRoute.INTERNAL_NEEDS_START -> {
                // v0.2.2: playback capture needs the wearer's consent dialog, which only
                // the phone can show. Say where, and leave nothing open behind.
                CoachRuntime.setListening(false, InternalAudioSupport.MESSAGE_NEEDS_CONSENT)
            }
            PhoneListenRoute.INTERNAL -> {
                CoachRuntime.setStatus("폰 내부 오디오 · 듣는 중…")
                CoachRuntime.requestInternalListen()
            }
            PhoneListenRoute.POCKET -> {
                CoachRuntime.setPhoneMicBlocked(false)
                CoachRuntime.setStatus("주머니 대기 · 폰 마이크를 여는 중…")
                if (!CoachRuntime.requestPocketListen()) {
                    CoachRuntime.setPhoneMicBlocked(true)
                    CoachRuntime.setStatus("")
                }
            }
            PhoneListenRoute.PHONE_SCREEN -> {
                CoachRuntime.setPhoneMicBlocked(false)
                CoachRuntime.setStatus("폰 마이크를 여는 중…")
                if (!CoachRuntime.requestPhoneListen()) {
                    CoachRuntime.setPhoneMicBlocked(true)
                    CoachRuntime.setStatus("")
                }
            }
        }
    }

    private fun startGlassesListening(message: String = "듣는 중… 말이 끝나면 번역합니다") {
        if (speech != null) return
        val language = CoachRuntime.settings.language
        val session = nexusSpeechSession(object : NexusSpeechCallbacks {
            override fun onSpeechStarted(realtime: Boolean) {
                CoachRuntime.setListening(true, message)
            }

            override fun onSpeechState(state: NexusSpeechState) = Unit

            override fun onSpeechPartial(text: String) {
                if (text.isNotBlank()) CoachRuntime.setStatus("듣는 중… " + CoachPages.clip(text, 30))
            }

            override fun onSpeechFinal(text: String) {
                speech = null
                CoachRuntime.setListening(false, "")
                if (text.isNotBlank()) {
                    CoachRuntime.submit(text)
                } else {
                    CoachRuntime.setStatus("아무 말도 들리지 않았어요")
                }
            }

            override fun onSpeechStopped(reason: NexusSpeechStopReason, error: NexusSpeechError?) {
                speech = null
                val message = when (reason) {
                    NexusSpeechStopReason.COMPLETED -> ""
                    NexusSpeechStopReason.CANCELLED -> "듣기를 멈췄어요"
                    NexusSpeechStopReason.NO_SPEECH -> "아무 말도 들리지 않았어요"
                    NexusSpeechStopReason.DENIED_BUSY -> "다른 앱이 안경 마이크를 쓰고 있어요"
                    NexusSpeechStopReason.DENIED_NO_LINK -> "안경 연결을 확인해 주세요"
                    NexusSpeechStopReason.DENIED_NOT_READY -> "음성 인식이 아직 준비되지 않았어요 · 넥서스 설정 → Speech를 확인해 주세요"
                    NexusSpeechStopReason.DENIED_START_FAILED -> "안경 음성 인식을 시작하지 못했어요 · 잠시 뒤 다시 눌러 주세요"
                    NexusSpeechStopReason.LINK_LOST -> "안경 연결이 끊겼어요"
                    else -> ""
                }
                CoachRuntime.setListening(false, message)
            }
        })
        if (session == null) {
            CoachRuntime.setStatus("음성 인식 세션을 열 수 없어요")
            return
        }
        speech = session
        when (session.start(language = language.code)) {
            NexusSdkResult.SENT -> CoachRuntime.setListening(true, message)
            NexusSdkResult.CAPABILITY_NOT_GRANTED -> {
                speech = null
                CoachRuntime.setStatus("넥서스 플러그인 접근에서 음성 인식(stt)을 켜 주세요")
            }
            NexusSdkResult.NOT_REGISTERED -> {
                speech = null
                CoachRuntime.setStatus("넥서스 허브 연결을 기다리는 중이에요")
            }
            else -> {
                speech = null
                CoachRuntime.setStatus("음성 인식을 시작하지 못했어요")
            }
        }
    }

    private fun stopListening() {
        // "멈추기" ends the whole loop, not just the recording it happens to hold.
        if (CoachRuntime.continuousEnabled()) CoachRuntime.setContinuous(false)
        val session = speech
        if (session != null) {
            session.stop()
            speech = null
        }
        // Whichever owner is up ends the listen it holds: the pocket listener first
        // (it may be the only one), then the settings screen, then playback.
        CoachRuntime.requestPocketStop()
        CoachRuntime.requestPhoneStop()
        CoachRuntime.requestInternalStop()
        // Clear the flag even when no session is left: a listen ended by the OS,
        // a closed HUD or a lost link must not leave the page saying "듣는 중".
        CoachRuntime.setListening(false, "듣기를 멈췄어요")
    }

    // ---- speech out --------------------------------------------------------

    private fun speak(index: Int) {
        val result = CoachRuntime.lastResult() ?: return
        val reply = result.replies.getOrNull(index) ?: return
        val session = ensureTts() ?: run {
            CoachRuntime.setStatus("읽어주기 세션을 열 수 없어요")
            return
        }
        when (session.speak(reply.text)) {
            NexusSdkResult.SENT -> CoachRuntime.setStatus("안경에서 읽어 줍니다: " + CoachPages.clip(reply.text, 40))
            NexusSdkResult.CAPABILITY_NOT_GRANTED ->
                CoachRuntime.setStatus("넥서스 플러그인 접근에서 읽어주기(tts)를 켜 주세요")
            NexusSdkResult.CAPABILITY_NOT_AVAILABLE -> CoachRuntime.setStatus("이 안경은 읽어주기를 지원하지 않아요")
            NexusSdkResult.TTS_RATE_LIMITED -> CoachRuntime.setStatus("잠깐 뒤에 다시 눌러 주세요")
            else -> CoachRuntime.setStatus("읽어주지 못했어요")
        }
    }

    private fun ensureTts(): NexusTtsSession? {
        tts?.let { return it }
        val session = nexusTtsSession(object : NexusTtsCallbacks {
            override fun onTtsStarted(utteranceId: String) = Unit
            override fun onTtsDone(utteranceId: String, reason: NexusTtsDoneReason) = Unit
        })
        tts = session
        return session
    }

    private companion object {
        const val HUD_SURFACE = "hud"
        const val ACTION_SAY = "say"
        const val ACTION_LISTEN = "listen"
        const val ACTION_AUTO = "auto"
        const val ACTION_CLOSE = "close"
        const val PUSH_DELAY_MS = 450L
    }
}

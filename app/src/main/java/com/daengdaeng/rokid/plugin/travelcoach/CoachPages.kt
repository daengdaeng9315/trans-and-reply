package com.daengdaeng.rokid.plugin.travelcoach

import com.anezium.rokidbus.client.plugin.NexusPage
import com.anezium.rokidbus.client.plugin.NexusPageActionKind
import com.anezium.rokidbus.client.plugin.NexusPageActionSpec
import com.anezium.rokidbus.shared.PageBody
import com.anezium.rokidbus.shared.PageFact
import com.anezium.rokidbus.shared.PageRow
import com.anezium.rokidbus.shared.PageTarget

/**
 * The launcher page: the translation on top, then the suggested replies (v0.2.1 —
 * they come before the controls so all three are visible without scrolling), then
 * 상대방 말 듣기 / 연속 듣기 and the way into the two-column HUD.
 *
 * Left/right columns only exist in the authored Ink HUD; a launcher page is a
 * single column by contract, so the page keeps the same order — translation,
 * then replies. Only [PageRow.label] is drawn large and bold, so v0.1.9 puts the
 * meaning first with its Korean reading beside it (`네, 부탁합니다 (하이, 오네가이시마스)`)
 * and keeps only the sentence in the lighter `sub` line. The wearer reads what to
 * say in Korean at a glance and still sees the Japanese to show or fall back to.
 */
object CoachPages {
    const val MAIN = "travelcoach:main"

    const val ACTION_LISTEN = "listen"
    const val ACTION_STOP = "stop"
    const val ACTION_HUD = "hud"

    /** v0.2.0: one press turns 연속 듣기 on or off from the glasses. */
    const val ACTION_AUTO = "auto"

    /**
     * The one-press way out when the OS refused the phone microphone: listen with
     * the glasses mic instead, without sending the wearer into the phone's settings.
     */
    const val ACTION_LISTEN_GLASSES = "listen-glasses"

    private const val SAY_PREFIX = "say:"

    fun sayAction(index: Int): String = "$SAY_PREFIX$index"

    fun sayIndex(actionId: String): Int? {
        if (!actionId.startsWith(SAY_PREFIX)) return null
        return actionId.removePrefix(SAY_PREFIX).toIntOrNull()?.takeIf { it >= 0 }
    }

    fun page(state: CoachState, revision: Long): NexusPage.Content {
        val result = state.result
        val language = state.language
        val rows = mutableListOf<PageRow>()

        // v0.2.1: the three suggested replies go first. With the four facts and the two
        // control rows above them they were pushed off the small glasses screen and had
        // to be scrolled to; the translation is already the large primary line, so the
        // replies belong right under it. The controls follow, and the bottom `actions`
        // bar still keeps 듣기/연속 one press away either way.
        if (result != null) {
            result.replies.forEachIndexed { index, reply ->
                rows += PageRow(
                    id = "r$index",
                    label = clip(replyLabel(reply), 120),
                    sub = replyLine(reply)?.let { clip(it, 240) },
                    target = PageTarget.Action(sayAction(index)),
                )
            }
        }

        rows += PageRow(
            id = "listen",
            label = if (state.listening) "듣는 중… 멈추기" else "상대방 말 듣기",
            sub = when {
                state.listening && state.continuous ->
                    "말이 끝나면 번역하고, 대답할 시간을 준 뒤 다시 듣습니다"
                state.listening -> "말이 끝나면 자동으로 번역합니다"
                state.micSource == CoachMicSource.INTERNAL && !state.internalActive ->
                    InternalAudioSupport.MESSAGE_NEEDS_CONSENT
                state.micSource == CoachMicSource.INTERNAL ->
                    "폰에서 재생되는 유튜브·영상 소리를 듣습니다 · 주위 말은 안 들어요"
                state.micSource == CoachMicSource.PHONE && state.micPermissionNeeded ->
                    "폰 설정에서 마이크 권한을 먼저 허용해 주세요"
                state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked ->
                    "폰에서 여행 코치 화면이나 '주머니 대기'를 켠 뒤 다시 누르거나, 아래 '안경 마이크로 듣기'를 눌러 주세요"
                state.micSource == CoachMicSource.PHONE && state.pocketActive ->
                    "주머니 대기 · 폰 화면이 꺼져 있어도 폰 마이크로 듣습니다"
                state.micSource == CoachMicSource.PHONE && !state.phoneScreenActive ->
                    "폰에서 여행 코치 화면이나 '주머니 대기'를 켠 채로 눌러야 열립니다"
                else -> "${state.micSource.shortLabel}로 ${language.sayWord}를 듣습니다 · 한 번 누르고 이야기하세요"
            },
            target = PageTarget.Action(if (state.listening) ACTION_STOP else ACTION_LISTEN),
        )

        // v0.2.0: the switch is always one press away — on the page, in the HUD and on
        // the phone — so the wearer can stop the loop without hunting for settings.
        rows += PageRow(
            id = "auto",
            label = if (state.continuous) "연속 듣기 끄기" else "연속 듣기 켜기",
            sub = when {
                state.continuous && state.continuousWaiting ->
                    ContinuousListen.MESSAGE_COOLDOWN + " · 누르면 멈춥니다"
                state.continuous ->
                    "켜짐 · 말이 끝나면 번역하고 1.5초 뒤 다시 듣습니다 · 내 목소리는 넘어갑니다"
                state.micSource == CoachMicSource.GLASSES ->
                    "폰 마이크에서 동작합니다 · 설정에서 마이크를 폰으로 바꿔 주세요"
                state.micSource == CoachMicSource.INTERNAL && !state.internalActive ->
                    InternalAudioSupport.MESSAGE_NEEDS_CONSENT
                state.micSource == CoachMicSource.INTERNAL ->
                    "한 번 켜 두면 유튜브·영상이 이어질 때 자동으로 다시 듣습니다"
                else -> "한 번 켜 두면 상대 말이 끝날 때마다 자동으로 다시 듣습니다"
            },
            target = PageTarget.Action(ACTION_AUTO),
        )

        if (!state.listening && state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked) {
            rows += PageRow(
                id = "listen_glasses",
                label = "안경 마이크로 듣기",
                sub = "지금 폰 마이크를 쓸 수 없어요 · 안경 마이크는 내 목소리만 들립니다",
                target = PageTarget.Action(ACTION_LISTEN_GLASSES),
            )
        }

        if (result != null) {
            rows += PageRow(
                id = "hud",
                label = "2단 화면 (번역 | 추천)",
                sub = "왼쪽 번역 · 오른쪽 추천 대답, 눌러서 바로 말하기",
                target = PageTarget.Action(ACTION_HUD),
            )
        }

        val actions = mutableListOf(
            NexusPageActionSpec(
                id = if (state.listening) ACTION_STOP else ACTION_LISTEN,
                label = if (state.listening) "멈추기" else "듣기",
                kind = NexusPageActionKind.PLUGIN,
                confirm = false,
            ),
            NexusPageActionSpec(
                id = ACTION_AUTO,
                label = if (state.continuous) "연속 끄기" else "연속 켜기",
                kind = NexusPageActionKind.PLUGIN,
                confirm = false,
            ),
        )
        if (!state.listening && state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked) {
            actions += NexusPageActionSpec(
                id = ACTION_LISTEN_GLASSES,
                label = "안경 마이크로",
                kind = NexusPageActionKind.PLUGIN,
                confirm = false,
            )
        }
        result?.replies?.forEachIndexed { index, reply ->
            actions += NexusPageActionSpec(
                id = sayAction(index),
                label = clip(reply.text, 24),
                kind = NexusPageActionKind.PLUGIN,
                confirm = true,
            )
        }
        if (result != null) {
            actions += NexusPageActionSpec(
                id = ACTION_HUD,
                label = "2단 화면",
                kind = NexusPageActionKind.IMMERSION,
                confirm = false,
            )
        }

        val statusText = buildString {
            if (state.micSource == CoachMicSource.INTERNAL && !state.internalActive) {
                append(InternalAudioSupport.MESSAGE_NEEDS_CONSENT)
            }
            if (state.micSource == CoachMicSource.PHONE && state.micPermissionNeeded) {
                if (isNotEmpty()) append(" · ")
                append("폰 설정에서 마이크 권한을 먼저 허용해 주세요")
            }
            if (state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked) {
                if (isNotEmpty()) append(" · ")
                append(PhoneListenPolicy.MESSAGE_SCREEN_OFF)
            }
            if (state.status.isNotBlank() && !contains(state.status)) {
                if (isNotEmpty()) append(" · ")
                append(state.status)
            }
            if (result != null) {
                if (isNotEmpty()) append(" · ")
                append(result.context.ifBlank { result.tip.ifBlank { "추천 대답을 눌러 안경에서 바로 들려주세요" } })
            }
            if (isEmpty()) append("아래 듣기를 눌러 상대방 말을 들려주세요")
        }

        return NexusPage.Content(
            revision = revision,
            title = clip("여행 코치 · ${language.sayWord}", 48),
            body = PageBody.Summary(
                primary = clip(result?.translation.orEmpty().ifBlank { "아직 들은 말이 없어요" }, 120),
                secondary = result?.original?.takeIf { it.isNotBlank() }?.let { clip(it, 120) },
                text = clip(statusText, 240),
                // v0.2.1: two facts only. Four of them, plus the replies, filled the
                // glasses screen; the language is already in the page title and the
                // phone state is in the listen row's own sub line.
                facts = listOf(
                    PageFact("mic", "마이크", state.micSource.shortLabel),
                    PageFact("state", "상태", when {
                        state.busy -> "번역 중"
                        state.listening -> "듣는 중"
                        state.continuousWaiting -> "대답 시간"
                        else -> "대기"
                    }),
                ),
                items = rows,
            ),
            actions = actions,
            live = true,
        )
    }

    /**
     * The big, bold line of a reply row: what to say in Korean, with its Korean
     * reading of the sentence in parentheses — `네, 부탁합니다 (하이, 오네가이시마스)`.
     * Whichever half is present is shown alone, and a reply with no meaning at all
     * falls back to the sentence so the row is never blank.
     */
    fun replyLabel(reply: CoachReply): String {
        val korean = reply.korean.trim()
        val pronunciation = reply.pronunciation.trim()
        return when {
            korean.isEmpty() && pronunciation.isEmpty() -> reply.text.trim()
            korean.isEmpty() -> pronunciation
            pronunciation.isEmpty() -> korean
            else -> "$korean ($pronunciation)"
        }
    }

    /** The small line under a reply row: the sentence in the other language. */
    fun replyLine(reply: CoachReply): String? =
        reply.text.trim().takeIf { it.isNotEmpty() }

    fun clip(value: String, limit: Int): String =
        if (value.length <= limit) value else value.take(limit - 1).trimEnd() + "…"

    /**
     * The answer used when building the real page threw. Returning
     * [NexusPage.Unavailable] here would put the glasses' "The plugin cannot show
     * this page now" in front of the wearer, so even this says what happened and
     * what to do instead.
     */
    fun fallbackPage(revision: Long, reason: String): NexusPage.Content = NexusPage.Content(
        revision = revision,
        title = "여행 코치",
        body = PageBody.Summary(
            primary = "페이지를 다시 불러오지 못했어요",
            text = clip("안경에서 뒤로 나간 뒤 여행 코치를 다시 열어 주세요 · $reason", 200),
            facts = listOf(PageFact("state", "상태", "다시 열기 필요")),
        ),
        live = false,
    )
}

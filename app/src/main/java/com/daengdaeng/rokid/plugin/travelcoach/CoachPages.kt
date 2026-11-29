package com.daengdaeng.rokid.plugin.travelcoach

import com.anezium.rokidbus.client.plugin.NexusPage
import com.anezium.rokidbus.client.plugin.NexusPageActionKind
import com.anezium.rokidbus.client.plugin.NexusPageActionSpec
import com.anezium.rokidbus.shared.PageBody
import com.anezium.rokidbus.shared.PageFact
import com.anezium.rokidbus.shared.PageRow
import com.anezium.rokidbus.shared.PageTarget

/**
 * The launcher page: the translation on top, then one row per suggested reply
 * (tap speaks it on the glasses), then the way into the two-column HUD.
 *
 * Left/right columns only exist in the authored Ink HUD; a launcher page is a
 * single column by contract, so the page keeps the same order — translation,
 * then replies — and puts each reply's Korean reading under the sentence.
 */
object CoachPages {
    const val MAIN = "travelcoach:main"

    const val ACTION_LISTEN = "listen"
    const val ACTION_STOP = "stop"
    const val ACTION_HUD = "hud"

    private const val SAY_PREFIX = "say:"

    fun sayAction(index: Int): String = "$SAY_PREFIX$index"

    fun sayIndex(actionId: String): Int? {
        if (!actionId.startsWith(SAY_PREFIX)) return null
        return actionId.removePrefix(SAY_PREFIX).toIntOrNull()
    }

    fun page(state: CoachState, revision: Long): NexusPage.Content {
        val result = state.result
        val language = state.language
        val rows = mutableListOf<PageRow>()

        rows += PageRow(
            id = "listen",
            label = if (state.listening) "듣는 중… 멈추기" else "상대방 말 듣기",
            sub = when {
                state.listening -> "말이 끝나면 자동으로 번역합니다"
                state.micSource == CoachMicSource.PHONE && state.micPermissionNeeded ->
                    "폰 설정에서 마이크 권한을 먼저 허용해 주세요"
                else -> "${state.micSource.shortLabel}로 ${language.sayWord}를 듣습니다 · 한 번 누르고 이야기하세요"
            },
            target = PageTarget.Action(if (state.listening) ACTION_STOP else ACTION_LISTEN),
        )

        if (result != null) {
            result.replies.forEachIndexed { index, reply ->
                rows += PageRow(
                    id = "r$index",
                    label = clip(reply.text, 120),
                    sub = clip(replyLine(reply), 240),
                    target = PageTarget.Action(sayAction(index)),
                )
            }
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
        )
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
            if (state.micSource == CoachMicSource.PHONE && state.micPermissionNeeded) {
                append("폰 설정에서 마이크 권한을 먼저 허용해 주세요")
            }
            if (state.status.isNotBlank()) {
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
                facts = listOf(
                    PageFact("lang", "언어", language.label),
                    PageFact("mic", "마이크", state.micSource.shortLabel),
                    PageFact("state", "상태", when {
                        state.busy -> "번역 중"
                        state.listening -> "듣는 중"
                        else -> "대기"
                    }),
                ),
                items = rows,
            ),
            actions = actions,
            live = true,
        )
    }

    fun replyLine(reply: CoachReply): String = buildString {
        if (reply.pronunciation.isNotBlank()) append("발음 ").append(reply.pronunciation)
        if (reply.korean.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append(reply.korean)
        }
        if (isEmpty()) append("눌러서 말하기")
    }

    fun clip(value: String, limit: Int): String =
        if (value.length <= limit) value else value.take(limit - 1).trimEnd() + "…"
}

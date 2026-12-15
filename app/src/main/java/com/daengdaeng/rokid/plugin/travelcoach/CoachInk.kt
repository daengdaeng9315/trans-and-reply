package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONArray
import org.json.JSONObject

/**
 * The two-column HUD the wearer asked for: the other person's line translated on
 * the left, and on the right up to three replies to say back. Each reply card is
 * two lines since v0.1.9: the Korean meaning with its reading on top in the big
 * bold line, the sentence itself smaller underneath.
 *
 * Ink is an inert authored page compiled by the phone hub and drawn by the
 * glasses launcher; the only interactivity is `bindtap` action ids that come back
 * to [TravelCoachService.onNexusInkAction].
 */
object CoachInk {
    const val PAGE = """
<script type="application/json" def>
{"data":{"mic":"듣기 · 폰 마이크","auto":"연속 켜기","st":"","tr":"","src":"","ctx":"","empty":true,"replies":[]}}
</script>
<page>
  <view class="page">
    <view class="top">
      <text class="brand">여행 코치 · 번역 | 대답</text>
      <text class="state" wx:if="{{ st }}">{{ st }}</text>
    </view>
    <view class="cols">
      <view class="col left">
        <text class="tag">상대방 말</text>
        <text class="tr">{{ tr }}</text>
        <text class="src" wx:if="{{ src }}">{{ src }}</text>
        <text class="ctx" wx:if="{{ ctx }}">{{ ctx }}</text>
      </view>
      <view class="col right">
        <text class="tag">이렇게 답하세요</text>
        <view class="rep" wx:for="{{ replies }}" bindtap="say" data-i="{{ index }}">
          <text class="rep-main">{{ item.main }}</text>
          <text class="rep-sub">{{ item.sub }}</text>
        </view>
        <text class="hint" wx:if="{{ empty }}">듣기를 눌러 상대방 말을 들어보세요</text>
      </view>
    </view>
    <view class="bar">
      <view class="btn" bindtap="listen">
        <text class="btn-t">{{ mic }}</text>
      </view>
      <view class="btn" bindtap="auto">
        <text class="btn-t">{{ auto }}</text>
      </view>
      <view class="btn ghost" bindtap="close">
        <text class="btn-ghost">닫기</text>
      </view>
    </view>
  </view>
</page>
<style>
.page {
  display: flex;
  flex-direction: column;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  padding: 14rpx;
  gap: 10rpx;
  color: var(--color-text-primary);
}
.top {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  gap: 10rpx;
}
.brand {
  color: var(--color-primary);
  font-size: 24rpx;
  font-weight: 700;
  line-height: 30rpx;
}
.state {
  color: var(--color-text-primary);
  font-size: 20rpx;
  line-height: 26rpx;
}
.cols {
  display: flex;
  flex-direction: row;
  gap: 10rpx;
  flex-grow: 1;
  min-height: 0rpx;
}
.col {
  display: flex;
  flex-direction: column;
  gap: 8rpx;
  flex-grow: 1;
  flex-basis: 0%;
  min-width: 0rpx;
  box-sizing: border-box;
  padding: 12rpx;
  background-color: var(--color-background);
  border-width: 2rpx;
  border-style: solid;
  border-color: var(--border-color-default);
  border-radius: var(--radius-md, 16rpx);
}
.tag {
  color: var(--color-primary);
  font-size: 22rpx;
  font-weight: 700;
  line-height: 28rpx;
}
.tr {
  color: var(--color-text-primary);
  font-size: 36rpx;
  font-weight: 700;
  line-height: 46rpx;
}
.src {
  color: var(--color-text-primary);
  font-size: 22rpx;
  line-height: 30rpx;
}
.ctx {
  color: var(--color-primary);
  font-size: 20rpx;
  line-height: 28rpx;
}
.rep {
  display: flex;
  flex-direction: column;
  gap: 3rpx;
  padding: 9rpx 10rpx;
  border-width: 2rpx;
  border-style: solid;
  border-color: var(--border-color-default);
  border-radius: var(--radius-sm, 12rpx);
}
.rep-main {
  color: var(--color-text-primary);
  font-size: 28rpx;
  font-weight: 700;
  line-height: 36rpx;
}
.rep-sub {
  color: var(--color-primary);
  font-size: 20rpx;
  font-weight: 400;
  line-height: 26rpx;
}
.hint {
  color: var(--color-text-primary);
  font-size: 22rpx;
  line-height: 30rpx;
}
.bar {
  display: flex;
  flex-direction: row;
  gap: 10rpx;
}
.btn {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: center;
  flex-grow: 1;
  flex-basis: 0%;
  padding: 12rpx;
  border-width: 2rpx;
  border-style: solid;
  border-color: var(--color-primary);
  border-radius: var(--radius-sm, 12rpx);
}
.ghost {
  border-color: var(--border-color-muted);
}
.btn-t {
  color: var(--color-primary);
  font-size: 24rpx;
  font-weight: 700;
  line-height: 30rpx;
}
.btn-ghost {
  color: var(--color-text-primary);
  font-size: 24rpx;
  font-weight: 700;
  line-height: 30rpx;
}
</style>
"""

    fun data(state: CoachState): JSONObject {
        val result = state.result
        val replies = JSONArray()
        result?.replies?.forEach { reply ->
            val korean = reply.korean.trim()
            val pronunciation = reply.pronunciation.trim()
            // Same order as the launcher row: meaning first, reading in parentheses.
            val main = when {
                korean.isEmpty() && pronunciation.isEmpty() -> reply.text.trim()
                korean.isEmpty() -> pronunciation
                pronunciation.isEmpty() -> korean
                else -> "$korean ($pronunciation)"
            }
            replies.put(
                JSONObject()
                    .put("main", main)
                    .put("sub", reply.text.trim()),
            )
        }
        // Once the phone mic cannot open, the button names the ear that still opens:
        // the next press really listens with the glasses mic.
        val mic = when {
            state.listening -> "멈추기 · " + state.micSource.shortLabel
            state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked -> "듣기 · 안경 마이크"
            state.micSource == CoachMicSource.INTERNAL && !state.internalActive -> "듣기 · 폰에서 켜기"
            else -> "듣기 · " + state.micSource.shortLabel
        }
        val status = buildString {
            if (state.micSource == CoachMicSource.PHONE && state.phoneMicBlocked && !state.listening) {
                append(PhoneListenPolicy.MESSAGE_SCREEN_OFF)
            }
            if (state.micSource == CoachMicSource.INTERNAL && !state.internalActive && !state.listening) {
                if (isNotEmpty()) append(" · ")
                append(InternalAudioSupport.MESSAGE_NEEDS_CONSENT)
            }
            if (state.status.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(state.status)
            }
        }
        // v0.2.0: the bar's middle button is the 연속 듣기 switch, so the loop can be
        // stopped from the HUD without leaving it.
        val auto = when {
            state.continuous && state.continuousWaiting -> "대답 시간…"
            state.continuous -> "연속 끄기"
            else -> "연속 켜기"
        }
        return JSONObject()
            .put("mic", mic)
            .put("auto", auto)
            .put("st", clip(status, 60))
            .put("tr", result?.translation.orEmpty().ifBlank { "듣기를 눌러 보세요" })
            .put("src", result?.original.orEmpty())
            .put("ctx", result?.context.orEmpty().ifBlank { result?.tip.orEmpty() })
            .put("empty", replies.length() == 0)
            .put("replies", replies)
    }

    private fun clip(value: String, limit: Int): String =
        if (value.length <= limit) value else value.take(limit - 1).trimEnd() + "…"
}

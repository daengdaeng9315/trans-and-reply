package com.daengdaeng.rokid.plugin.travelcoach

/**
 * Which ear answers a "listen" press.
 *
 * Since v0.1.4 the plugin service never touches `SpeechRecognizer`: Android 14+
 * hands the phone microphone only to an app that is on screen, and a recognizer
 * opened from a headless plugin service either dies with the service or answers
 * "The plugin cannot show this page now" on the glasses. The phone microphone is
 * therefore owned by [CoachSettingsActivity], and a press on the glasses is only
 * ever a request to that screen.
 */
enum class PhoneListenRoute {
    /** The coach screen is up: it opens the phone microphone itself. */
    PHONE_SCREEN,

    /** The coach screen is away: nothing opens the microphone; ask for the screen. */
    NEEDS_SCREEN,

    /** The wearer picked the glasses microphone, which needs no phone screen. */
    GLASSES,
}

object PhoneListenPolicy {
    /**
     * The one sentence the glasses say when the phone microphone cannot be opened:
     * not "the mic is blocked", but what to do — keep this screen on the phone.
     */
    const val MESSAGE_SCREEN_OFF =
        "폰에서 여행 코치 화면을 켜 둔 채로 눌러 주세요 · 안경 마이크로 듣기로도 들을 수 있어요"

    fun route(micSource: CoachMicSource, phoneUiActive: Boolean): PhoneListenRoute = when {
        micSource == CoachMicSource.GLASSES -> PhoneListenRoute.GLASSES
        phoneUiActive -> PhoneListenRoute.PHONE_SCREEN
        else -> PhoneListenRoute.NEEDS_SCREEN
    }
}

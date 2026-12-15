package com.daengdaeng.rokid.plugin.travelcoach

/**
 * Which ear answers a "listen" press.
 *
 * The plugin service itself never opens the phone microphone: Android 14+ hands the
 * microphone only to an app that is in the foreground, and a service that grabs it
 * without one either dies or leaves "The plugin cannot show this page now" on the
 * glasses. The phone microphone therefore has exactly two owners, and a press on the
 * glasses is a request to whichever of them is running:
 *
 * - [PHONE_SCREEN] — [CoachSettingsActivity] is up and records from there.
 * - [POCKET] — [PocketMicService] is up (a microphone foreground service started by
 *   the wearer), so the phone can sit in a pocket with the screen off.
 *
 * v0.2.2 adds a third ear that is not a microphone at all: [INTERNAL], the sound the
 * phone itself plays ([InternalAudioService] with a `mediaProjection` foreground
 * service). Its one-time consent can only be given from the settings screen, so with
 * the source chosen but the service down the press says what to turn on
 * ([INTERNAL_NEEDS_START]) instead of opening silence.
 */
enum class PhoneListenRoute {
    /** The coach screen is up: it opens the phone microphone itself. */
    PHONE_SCREEN,

    /** The pocket listener is running: it records even with the screen off. */
    POCKET,

    /** Neither is up: nothing opens the microphone; ask for the screen or pocket mode. */
    NEEDS_SCREEN,

    /** The wearer picked the glasses microphone, which needs no phone screen. */
    GLASSES,

    /** v0.2.2: the playback listener is up and captures what the phone is playing. */
    INTERNAL,

    /** v0.2.2: playback was chosen but is not started — its consent lives on the phone. */
    INTERNAL_NEEDS_START,
}

object PhoneListenPolicy {
    /**
     * The one sentence the glasses say when no phone microphone can be opened:
     * not "the mic is blocked", but what to turn on.
     */
    const val MESSAGE_SCREEN_OFF =
        "폰에서 여행 코치 화면이나 '주머니 대기'를 켜 주세요 · 안경 마이크로 듣기로도 들을 수 있어요"

    /** The playback listener is the ear that keeps working with the screen off. */
    fun route(
        micSource: CoachMicSource,
        phoneUiActive: Boolean,
        pocketActive: Boolean = false,
        internalActive: Boolean = false,
    ): PhoneListenRoute = when {
        micSource == CoachMicSource.GLASSES -> PhoneListenRoute.GLASSES
        micSource == CoachMicSource.INTERNAL ->
            if (internalActive) PhoneListenRoute.INTERNAL else PhoneListenRoute.INTERNAL_NEEDS_START
        pocketActive -> PhoneListenRoute.POCKET
        phoneUiActive -> PhoneListenRoute.PHONE_SCREEN
        else -> PhoneListenRoute.NEEDS_SCREEN
    }
}

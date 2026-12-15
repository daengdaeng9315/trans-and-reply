package com.daengdaeng.rokid.plugin.travelcoach

/**
 * What the phone-playback mode (v0.2.2) can and cannot do, kept as pure Kotlin so the
 * JVM tests can check the rules without a phone or a screen-sharing consent.
 *
 * The platform rules behind it, from Android's playback-capture documentation:
 *
 * - `AudioPlaybackCapture` exists from Android 10 (API 29); `minSdk` is 30, so every
 *   phone this app installs on has it, but the check stays explicit because a refused
 *   or unsupported capture must say so instead of recording silence.
 * - The app must hold `RECORD_AUDIO` **and** a `MediaProjection` token the wearer
 *   approved through `MediaProjectionManager.createScreenCaptureIntent()`.
 * - Only audio whose usage is [USAGE_MEDIA], [USAGE_GAME] or [USAGE_UNKNOWN] can be
 *   captured, and only from apps that allow being captured. Netflix and other DRM
 *   players set `ALLOW_CAPTURE_BY_NONE`, so they stay silent whatever we do — the
 *   wearer hears that as [MESSAGE_NOTHING], not as a broken app.
 * - One consent covers one projection session; ending it (the wearer stops sharing in
 *   the status bar, or the service is destroyed) means the next attempt needs the
 *   consent dialog again.
 *
 * The three usage numbers are the platform's own values (`AudioAttributes.USAGE_*`);
 * they are repeated here so the tests and the recorder agree without touching
 * `android.jar`.
 */
object InternalAudioSupport {
    /** Android 10 — the first version with `AudioPlaybackCapture`. */
    const val MIN_SDK = 29

    const val USAGE_UNKNOWN = 0
    const val USAGE_MEDIA = 1
    const val USAGE_GAME = 2

    /** The usages the capture configuration matches: everything a player, video or game makes. */
    val USAGES: List<Int> = listOf(USAGE_MEDIA, USAGE_GAME, USAGE_UNKNOWN)

    const val MESSAGE_UNSUPPORTED =
        "폰 내부 오디오는 Android 10 이상에서만 됩니다 · 이 폰에서는 폰 마이크로 들어 주세요"

    const val MESSAGE_NEEDS_CONSENT =
        "폰 설정에서 '폰 내부 오디오로 듣기'를 한 번 켜 주세요 · 화면 공유 허용 창이 한 번 뜹니다"

    const val MESSAGE_DENIED =
        "폰 내부 오디오 허용을 취소했어요 · 다시 누르면 허용 창이 한 번 더 뜹니다"

    const val MESSAGE_CAPTURE_START =
        "폰 내부 오디오를 열지 못했어요 · 폰 설정에서 '폰 내부 오디오'를 다시 켜 주세요"

    const val MESSAGE_NOTHING =
        "재생 중인 소리가 잡히지 않았어요 · 소리를 켜고 화면에 앱이 떠 있는지 확인해 주세요"

    const val MESSAGE_STOPPED =
        "폰 내부 오디오 공유가 꺼졌어요 · 다시 들으려면 폰 설정에서 한 번 더 켜 주세요"

    /** Apps that refuse to be captured stay silent; the phone card says so before it happens. */
    const val NOTE_DRM = "넷플릭스처럼 소리 공유를 막는 앱은 잡히지 않아요"

    const val MESSAGE_RUNNING = "폰 내부 오디오 켜짐 · 유튜브·영상 소리를 번역합니다"

    const val MESSAGE_LISTENING = "듣는 중… 폰에서 재생되는 소리를 번역합니다"

    /** True when this phone's Android has playback capture at all. */
    fun isSupported(sdkInt: Int): Boolean = sdkInt >= MIN_SDK

    /** The sentence for a phone that cannot do it — or an empty string when it can. */
    fun unsupportedMessage(sdkInt: Int): String = if (isSupported(sdkInt)) "" else MESSAGE_UNSUPPORTED

    /**
     * The one line under the button: what the mode does, or why it cannot run here.
     */
    fun describe(sdkInt: Int): String =
        if (isSupported(sdkInt)) {
            MESSAGE_RUNNING
        } else {
            MESSAGE_UNSUPPORTED
        }
}

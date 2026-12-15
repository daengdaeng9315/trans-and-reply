package com.daengdaeng.rokid.plugin.travelcoach

import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection

/**
 * v0.2.2: the phone's own audio output instead of a microphone.
 *
 * `AudioPlaybackCapture` is the only sanctioned way for an app to hear what other apps
 * play (YouTube, a video in a browser, a game). It is a copy of the mixed output —
 * the player's latency is untouched — and it needs two things, both of which the
 * wearer has already given by the time this class runs: `RECORD_AUDIO`, and a
 * `MediaProjection` token approved through the screen-sharing dialog. No virtual
 * display is created: audio projection alone is enough, and the screen is never
 * recorded.
 *
 * What can never be captured, whatever the wearer does:
 *
 * - apps that set `android:allowAudioPlaybackCapture="false"` or an
 *   `ALLOW_CAPTURE_BY_NONE` policy (Netflix, most DRM video),
 * - audio whose usage is not media/game/unknown (a phone call, a voice assistant).
 *
 * Those arrive as digital silence, so the level gate reports "아무 말도 들리지 않았어요"
 * rather than a made-up sentence.
 *
 * The platform can also refuse the configuration itself
 * (`UnsupportedOperationException` when the device has no capture policy), which the
 * recorder turns into one [PhoneAudioFailure] with [InternalAudioSupport.MESSAGE_CAPTURE_START].
 */
class PlaybackCaptureOpener(
    private val projection: MediaProjection,
) : AudioRecordOpener {
    override fun open(bufferBytes: Int): AudioRecord {
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .apply {
                // The three usages playback capture allows at all. Adding them all
                // means a video, a game and a player with an unset usage are equally
                // audible; anything already forbidden by its own app stays silent.
                InternalAudioSupport.USAGES.forEach { addMatchingUsage(it) }
            }
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(PhoneAudioRecorder.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        return AudioRecord.Builder()
            .setAudioFormat(format)
            // Not an audio source: with playback capture the source is the projection,
            // and setting both is an error. The system resamples the mix to 16 kHz mono.
            .setBufferSizeInBytes(bufferBytes)
            .setAudioPlaybackCaptureConfig(capture)
            .build()
    }
}

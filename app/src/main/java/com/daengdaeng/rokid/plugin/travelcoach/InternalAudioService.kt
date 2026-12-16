package com.daengdaeng.rokid.plugin.travelcoach

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * v0.2.2: "폰 내부 오디오" — what the phone itself is playing, with the screen off.
 *
 * From Android 10 an app may copy another app's audio output, but only behind a
 * `MediaProjection` token the wearer approved in the screen-sharing dialog, and from
 * Android 14 only through a foreground service declared `mediaProjection` that is
 * started *after* that approval. This service is that one place:
 *
 * 1. [CoachSettingsActivity] shows the system consent dialog and hands the result here.
 * 2. `onStartCommand` promotes itself to the `mediaProjection` foreground service
 *    first, then calls `getMediaProjection()` — the order Android 14 requires.
 * 3. It registers with [CoachRuntime] as a third ear, exactly the way
 *    [PocketMicService] does, so a press of "듣기" on the glasses (or the phone
 *    button, or the 연속 듣기 loop) records one sentence and sends it to Gemini
 *    through the same `AudioRecord` → level gate → amplification → WAV path the phone
 *    microphone uses. The only difference is the opener
 *    ([PlaybackCaptureOpener]): playback capture instead of the microphone.
 *
 * The screen is never recorded: no virtual display is created, and the notification
 * says so, because the system's own dialog speaks of "recording or casting".
 *
 * One approval covers this service's lifetime. When the wearer stops sharing from the
 * status bar, the projection callback ends the session and says so; the next attempt
 * needs the consent dialog again, which is a platform rule, not a choice here.
 *
 * Kept deliberately small and defensive: nothing in here may take the process down
 * while the wearer is watching a video through the glasses.
 */
class InternalAudioService : Service() {
    private val main = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var recorder: PhoneAudioRecorder? = null
    private var listening = false

    /** True while this service itself is tearing the projection down. */
    @Volatile
    private var stopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (stopping) return
            // The wearer ended sharing in the status bar, or the system did. No token
            // is left, so nothing can be captured until the consent dialog runs again.
            Log.i(TAG, "projection stopped by the system or the wearer")
            reportFailure(InternalAudioSupport.MESSAGE_STOPPED)
            projection = null
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        CoachRuntime.init(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A startForegroundService() call must reach startForeground() within five
        // seconds, and a service that cannot promote itself must end here.
        if (!promote()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_START && intent != null) {
            if (projection == null && !openFrom(intent)) {
                stopSelf()
                return START_NOT_STICKY
            }
        } else if (projection == null) {
            // A start without the wearer's consent result (for example a system restart)
            // has no token to capture with, so there is nothing to keep alive here.
            stopSelf()
            return START_NOT_STICKY
        }
        // A projection token cannot be reused after the process restarts, so there is
        // nothing a sticky restart could continue.
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        running = false
        val current = recorder
        recorder = null
        listening = false
        runCatching { current?.cancel() }
        runCatching { CoachRuntime.setInternalService(active = false) }
        // Only a running loop needs ending here: a loop already stopped by the failure
        // that brought us here (a revoked consent) keeps its own message on the glasses.
        if (CoachRuntime.continuousEnabled()) {
            runCatching { CoachRuntime.stopContinuous(CoachRuntime.STOP_INTERNAL_AWAY, stopRecording = false) }
        }
        runCatching { CoachRuntime.setListening(false, "") }
        val token = projection
        projection = null
        // Ends the screen-sharing indicator; the callback it fires is ours, so guarded.
        runCatching { token?.stop() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    // ---- the projection ----------------------------------------------------

    /**
     * Reads the consent result out of the start intent, promotes the service (already
     * done), opens the token and registers this service as an ear.
     */
    private fun openFrom(intent: Intent): Boolean {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = projectionData(intent)
        if (resultCode != Activity.RESULT_OK || data == null) {
            reportFailure(InternalAudioSupport.MESSAGE_DENIED)
            return false
        }
        if (!InternalAudioSupport.isSupported(Build.VERSION.SDK_INT)) {
            reportFailure(InternalAudioSupport.MESSAGE_UNSUPPORTED)
            return false
        }
        return try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val token = manager?.getMediaProjection(resultCode, data)
            if (token == null) {
                reportFailure(InternalAudioSupport.MESSAGE_DENIED)
                false
            } else {
                token.registerCallback(projectionCallback, main)
                projection = token
                CoachRuntime.setInternalService(
                    active = true,
                    onListen = { startSegment() },
                    onStop = { stopSegment() },
                )
                CoachRuntime.setMicPermissionNeeded(false)
                CoachRuntime.setPhoneMicBlocked(false)
                CoachRuntime.setStatus(InternalAudioSupport.MESSAGE_RUNNING)
                // Media keeps playing: start the same 연속 듣기 loop the phone mic uses,
                // one sentence at a time, so the wearer need not press for every line.
                CoachRuntime.setContinuous(true)
                true
            }
        } catch (t: Throwable) {
            Log.e(TAG, "내부 오디오 열기 실패 · " + CrashReport.summary(null, t), t)
            reportFailure(InternalAudioSupport.MESSAGE_CAPTURE_START)
            false
        }
    }

    // ---- one sentence at a time ------------------------------------------

    /** The runtime's ask for one listen: record the playback until the sentence ends. */
    private fun startSegment() = safely("내부 오디오 녹음 시작") {
        if (recorder?.recording == true) {
            CoachRuntime.setStatus("이미 폰 내부 오디오로 듣고 있어요")
            return@safely
        }
        if (recorder == null && CoachRuntime.state().listening) {
            CoachRuntime.setStatus("이미 듣고 있어요 · 말이 끝나면 번역합니다")
            return@safely
        }
        val token = projection
        if (token == null) {
            // Approval is gone: only the phone's own consent dialog can bring it back.
            CoachRuntime.listenFailed(false, InternalAudioSupport.MESSAGE_NEEDS_CONSENT)
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            CoachRuntime.listenFailed(true, PhoneAudioRecorder.MESSAGE_PERMISSION)
            return@safely
        }
        CoachRuntime.setMicPermissionNeeded(false)
        val session = PhoneAudioRecorder(
            opener = PlaybackCaptureOpener(token),
            // v0.2.3: no high-pass here. The low end of music and video is part of what
            // is being translated, and it is not a pocket's rumble. And no flat-noise
            // refusal: music holds one level by nature, unlike a room.
            highPassHz = null,
            rejectFlatNoise = false,
            // Media is louder and has less room tone than a room: give the sentence a
            // little longer to start (a paused video, a gap between lines), split it on a
            // shorter quiet, and allow a longer single line than a spoken exchange.
            gate = ListenGate(
                waitForSpeechMs = WAIT_FOR_MEDIA_MS,
                silenceToStopMs = MEDIA_SILENCE_MS,
                maxRecordMs = MAX_MEDIA_MS,
            ),
            startMessage = InternalAudioSupport.MESSAGE_CAPTURE_START,
            nothingMessage = InternalAudioSupport.MESSAGE_NOTHING,
            onStarted = {
                listening = true
                CoachRuntime.setListening(true, InternalAudioSupport.MESSAGE_LISTENING)
            },
            onRecorded = { wav ->
                listening = false
                recorder = null
                CoachRuntime.submitAudio(wav)
            },
            onNothing = { message ->
                listening = false
                recorder = null
                CoachRuntime.nothingHeard(message)
            },
            onFailed = { failure ->
                listening = false
                recorder = null
                // Keep the exact cause on the glasses/phone: a device that refuses playback
                // capture is the one thing here that cannot be tested off-device.
                val message = if (failure.detail.isBlank()) {
                    failure.message
                } else {
                    failure.message + " · " + failure.detail
                }
                CoachRuntime.listenFailed(failure.permissionMissing, message)
            },
        )
        recorder = session
        CoachRuntime.setStatus("폰 내부 오디오를 여는 중…")
        session.start()
    }

    /** "멈추기": hand over what was recorded, or drop a mis-tap. */
    private fun stopSegment() = safely("내부 오디오 녹음 멈춤") {
        val session = recorder ?: return@safely
        if (session.recordedMs < PhoneAudioRecorder.MIN_SEND_MS) {
            recorder = null
            session.cancel()
            listening = false
            CoachRuntime.setListening(false, "듣기를 멈췄어요")
        } else {
            session.finishNow()
        }
    }

    private fun reportFailure(message: String) {
        runCatching { CoachRuntime.listenFailed(false, message) }
    }

    private fun safely(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "$where 실패 · " + CrashReport.summary(null, t), t)
            recorder = null
            listening = false
            reportFailure(InternalAudioSupport.MESSAGE_CAPTURE_START)
        }
    }

    // ---- the notification --------------------------------------------------

    private fun promote(): Boolean = try {
        startForeground(
            NOTIFICATION_ID,
            notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        true
    } catch (t: Throwable) {
        Log.e(TAG, "내부 오디오 알림 실패 · " + CrashReport.summary(null, t), t)
        false
    }

    private fun ensureChannel() {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "폰 내부 오디오",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "여행 코치가 폰에서 재생되는 소리를 번역합니다"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** Quiet, ongoing, and with the one action that matters: stop capturing. */
    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            Intent(this, CoachSettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val off = PendingIntent.getForegroundService(
            this,
            REQUEST_STOP,
            Intent(this, InternalAudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("여행 코치 · 폰 내부 오디오")
            .setContentText("유튜브·영상 소리를 번역합니다 · 화면은 녹화하지 않습니다")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "끄기", off).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun projectionData(intent: Intent): Intent? = try {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    } catch (t: Throwable) {
        Log.e(TAG, "화면 공유 결과를 읽지 못함 · " + CrashReport.summary(null, t), t)
        null
    }

    companion object {
        private const val TAG = "TravelCoach"

        const val ACTION_START = "com.daengdaeng.rokid.plugin.travelcoach.internal.START"
        const val ACTION_STOP = "com.daengdaeng.rokid.plugin.travelcoach.internal.STOP"

        const val EXTRA_RESULT_CODE = "com.daengdaeng.rokid.plugin.travelcoach.internal.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "com.daengdaeng.rokid.plugin.travelcoach.internal.RESULT_DATA"

        private const val CHANNEL_ID = "travelcoach_internal_audio"
        private const val NOTIFICATION_ID = 7717
        private const val REQUEST_OPEN = 3
        private const val REQUEST_STOP = 4

        /** A video is not a conversation: wait longer for the next line to start. */
        private const val WAIT_FOR_MEDIA_MS = 10_000L

        /** Players separate lines with almost no room tone, so a shorter quiet ends one. */
        private const val MEDIA_SILENCE_MS = 900L

        /** One line of a video can run longer than one spoken sentence. */
        private const val MAX_MEDIA_MS = 15_000L

        /** True while this process has the playback listener up. */
        @Volatile
        var running: Boolean = false
            private set

        /**
         * Starts the playback listener with the wearer's consent result. Only called
         * from the settings screen, right after the system dialog returned OK: Android
         * 14+ needs `createScreenCaptureIntent()` to have run before the
         * `mediaProjection` foreground service starts.
         */
        fun start(context: Context, resultCode: Int, data: Intent): Boolean = try {
            context.startForegroundService(
                Intent(context, InternalAudioService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_RESULT_CODE, resultCode)
                    .putExtra(EXTRA_RESULT_DATA, data),
            )
            true
        } catch (t: Throwable) {
            Log.e(TAG, "내부 오디오 시작 거부됨 · " + CrashReport.summary(null, t), t)
            false
        }

        /** Ends capture and the screen-sharing session. */
        fun stop(context: Context): Boolean = try {
            context.stopService(Intent(context, InternalAudioService::class.java))
            true
        } catch (t: Throwable) {
            Log.e(TAG, "내부 오디오 정지 실패 · " + CrashReport.summary(null, t), t)
            false
        }
    }
}

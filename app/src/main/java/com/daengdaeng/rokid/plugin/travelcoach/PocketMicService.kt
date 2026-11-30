package com.daengdaeng.rokid.plugin.travelcoach

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/**
 * "주머니 대기" — the phone microphone with the screen off.
 *
 * Android 14+ lets an app use the microphone in the background only through a
 * `microphone` foreground service, and only if that service was started while the
 * app was on screen. That is exactly the trade this service makes, and it is why it
 * is started in one place only: the `주머니 대기 켜기` button on
 * [CoachSettingsActivity], pressed by the wearer. It never starts itself, and the
 * plugin service ([TravelCoachService]) never uses it to sneak the microphone open —
 * it only asks it, through [CoachRuntime], to record when the wearer presses
 * "듣기" on the glasses.
 *
 * What it does while it runs:
 *
 * - A quiet ([NotificationManager.IMPORTANCE_LOW]) notification says
 *   "여행 코치 · 주머니 대기 중" and carries a `끄기` action, so pocket mode is never
 *   invisible and never hard to end.
 * - A press on the glasses records with [PhoneAudioRecorder], sends the WAV to
 *   Gemini ([CoachRuntime.submitAudio]) and the translation appears on the glasses —
 *   phone in a pocket, screen off.
 *
 * Kept deliberately small and defensive: nothing in here may take the process down
 * while the wearer is walking around with the phone in a pocket.
 */
class PocketMicService : Service() {
    private var recorder: PhoneAudioRecorder? = null
    private var listening = false

    override fun onCreate() {
        super.onCreate()
        running = true
        CoachRuntime.init(this)
        ensureChannel()
        // Registered before the notification, so the first press on the glasses
        // already finds an ear.
        CoachRuntime.setPocketService(
            active = true,
            onListen = { startRecording() },
            onStop = { stopRecording() },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A startForegroundService() call must reach startForeground() within five
        // seconds, whatever the action turns out to be — and a service that could not
        // promote itself must end here rather than wait to be killed by the system.
        if (!promote()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> Unit
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        val current = recorder
        recorder = null
        runCatching { current?.cancel() }
        if (listening) {
            listening = false
            runCatching { CoachRuntime.setListening(false, "") }
        }
        runCatching { CoachRuntime.setPocketService(active = false) }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    // ---- the microphone ----------------------------------------------------

    /** One press on the glasses: record until the sentence ends by itself. */
    private fun startRecording() = safely("주머니 녹음 시작") {
        if (recorder?.recording == true) {
            CoachRuntime.setStatus("이미 폰 마이크로 듣고 있어요")
            return@safely
        }
        // A listen already running elsewhere (the glasses mic, or the settings screen
        // holding the microphone) is not opened a second time.
        if (recorder == null && CoachRuntime.state().listening) {
            CoachRuntime.setStatus("이미 듣고 있어요 · 말이 끝나면 번역합니다")
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            CoachRuntime.setMicPermissionNeeded(true)
            CoachRuntime.nothingHeard(PhoneAudioRecorder.MESSAGE_PERMISSION)
            return@safely
        }
        CoachRuntime.setMicPermissionNeeded(false)
        CoachRuntime.setPhoneMicBlocked(false)
        val session = PhoneAudioRecorder(
            onStarted = {
                listening = true
                CoachRuntime.setListening(true, "듣는 중… 말이 끝나면 번역합니다")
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
                CoachRuntime.setMicPermissionNeeded(failure.permissionMissing)
                CoachRuntime.setListening(false, failure.message)
            },
        )
        recorder = session
        CoachRuntime.setStatus("폰 마이크를 여는 중…")
        session.start()
    }

    /** "멈추기" on the glasses: send what was recorded, or drop a mis-tap. */
    private fun stopRecording() = safely("주머니 녹음 멈춤") {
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

    private fun safely(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "$where 실패 · " + CrashReport.summary(null, t), t)
            recorder = null
            listening = false
            runCatching { CoachRuntime.setListening(false, "주머니 대기에서 듣지 못했어요 · 다시 눌러 주세요") }
        }
    }

    // ---- the notification --------------------------------------------------

    private fun promote(): Boolean = try {
        startForeground(
            NOTIFICATION_ID,
            notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        true
    } catch (t: Throwable) {
        Log.e(TAG, "주머니 대기 알림 실패 · " + CrashReport.summary(null, t), t)
        false
    }

    private fun ensureChannel() {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "주머니 대기",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "여행 코치가 폰 화면이 꺼져 있어도 안경 버튼으로 상대방 말을 듣습니다"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** Quiet, ongoing, and with the one action that matters: end pocket mode. */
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
            Intent(this, PocketMicService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("여행 코치 · 주머니 대기 중")
            .setContentText("안경에서 '상대방 말 듣기'를 누르면 폰 마이크로 듣습니다 · 화면이 꺼져 있어도 됩니다")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "끄기", off).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "TravelCoach"

        const val ACTION_START = "com.daengdaeng.rokid.plugin.travelcoach.pocket.START"
        const val ACTION_STOP = "com.daengdaeng.rokid.plugin.travelcoach.pocket.STOP"

        private const val CHANNEL_ID = "travelcoach_pocket"
        private const val NOTIFICATION_ID = 7716
        private const val REQUEST_OPEN = 1
        private const val REQUEST_STOP = 2

        /**
         * True while this process has the pocket listener up. [CoachRuntime] is the
         * authority for where a press goes; this is the cheap check the settings screen
         * uses before it starts or stops the service.
         */
        @Volatile
        var running: Boolean = false
            private set

        /**
         * Starts pocket mode. Only called from the settings screen, from a press:
         * Android 14+ allows a microphone foreground service to start only while the
         * app is visible. False when the system refused to start it.
         */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(
                Intent(context, PocketMicService::class.java).setAction(ACTION_START),
            )
            true
        } catch (t: Throwable) {
            Log.e(TAG, "pocket start refused · " + CrashReport.summary(null, t), t)
            false
        }

        /** Ends pocket mode. The service tears down its notification and microphone itself. */
        fun stop(context: Context): Boolean = try {
            context.stopService(Intent(context, PocketMicService::class.java))
            true
        } catch (t: Throwable) {
            Log.e(TAG, "pocket stop failed · " + CrashReport.summary(null, t), t)
            false
        }
    }
}

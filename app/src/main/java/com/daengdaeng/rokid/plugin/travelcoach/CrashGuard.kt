package com.daengdaeng.rokid.plugin.travelcoach

import android.content.Context
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

/**
 * One line that says what ended the process: which thread, the exact exception
 * type and message, and the innermost frame of this plugin's own code.
 *
 * It is the line the wearer reads at the top of the settings screen after the app
 * has closed itself, so it names the cause instead of "앱이 종료되었습니다".
 * Pure Kotlin on purpose: the JVM unit tests check the shape of the line.
 */
object CrashReport {
    private const val MAX_MESSAGE = 160
    private const val MAX_LINE = 300
    private const val ROOT = "com.daengdaeng.rokid.plugin.travelcoach"

    fun summary(threadName: String?, error: Throwable?): String {
        val type = error?.javaClass?.simpleName ?: "Unknown"
        val message = error?.message?.let(::oneLine).orEmpty()
        val place = place(error)
        return buildString {
            if (!threadName.isNullOrBlank()) append(threadName).append(" · ")
            append(type)
            if (message.isNotEmpty()) append(": ").append(message)
            if (place != null) append(" @ ").append(place)
        }.take(MAX_LINE)
    }

    /** True for a line that points at the phone's speech recogniser, which has its own way around. */
    fun isSpeechRelated(line: String?): Boolean {
        val text = line.orEmpty()
        return SPEECH_MARKERS.any { text.contains(it, ignoreCase = true) }
    }

    private val SPEECH_MARKERS = listOf("Speech", "Recognition", "음성 인식")

    private fun oneLine(raw: String): String {
        val flat = raw.replace(WHITESPACE, " ").trim()
        return if (flat.length <= MAX_MESSAGE) flat else flat.take(MAX_MESSAGE - 1) + "…"
    }

    private val WHITESPACE = Regex("\\s+")

    /**
     * Where in this plugin it happened. An exception thrown by the platform or by
     * Samsung's recogniser service may carry no frame of ours at all, so the
     * innermost frame of any kind is the fallback.
     */
    private fun place(error: Throwable?): String? {
        val frames = error?.stackTrace ?: return null
        val frame = frames.firstOrNull { it.className.startsWith(ROOT) }
            ?: frames.firstOrNull()
            ?: return null
        return frame.className.substringAfterLast('.') + "." + frame.methodName + ":" + frame.lineNumber
    }
}

/**
 * Leaves the reason for an unexpected death on the phone, then lets the crash
 * happen the way it would have without us.
 *
 * The previous handler is kept and called, so the platform still records and
 * reports the crash; all this adds is one line in [CoachStore] that the settings
 * screen shows on its next run. Nothing is swallowed: an exception this plugin
 * can catch is caught at its source (see [PhoneAudioRecorder] and
 * [CoachSettingsActivity]); this is only for what nothing caught.
 */
object CrashGuard {
    private const val TAG = "TravelCoach"
    private const val KEY_REPORT = "last crash"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val app = context.applicationContext
            val store = runCatching { CoachStore(app) }.getOrNull()
            val version = runCatching {
                app.packageManager.getPackageInfo(app.packageName, 0).versionName
            }.getOrNull().orEmpty()
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler(object : Thread.UncaughtExceptionHandler {
                override fun uncaughtException(thread: Thread, error: Throwable) {
                    // Whatever happens here, the crash itself must continue below.
                    runCatching {
                        val line = "v$version · " + CrashReport.summary(thread?.name, error)
                        Log.e(TAG, "$KEY_REPORT · $line", error)
                        store?.lastCrash = line
                    }
                    if (previous != null && previous !== this) {
                        previous.uncaughtException(thread, error)
                    } else {
                        Process.killProcess(Process.myPid())
                        exitProcess(10)
                    }
                }
            })
        }
    }
}

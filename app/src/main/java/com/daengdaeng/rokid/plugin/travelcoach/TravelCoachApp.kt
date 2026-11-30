package com.daengdaeng.rokid.plugin.travelcoach

import android.app.Application

/**
 * The process the plugin shares with its settings screen.
 *
 * Both of the things installed here have to be in place before any screen or page
 * exists: the crash recorder, so that an unexpected death anywhere — the settings
 * screen, the plugin service, a recogniser callback — leaves its reason behind for
 * the next run, and the conversation state, so the service and the screen always
 * read the same store.
 */
class TravelCoachApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
        runCatching { CoachRuntime.init(this) }
    }
}

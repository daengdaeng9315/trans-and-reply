package com.daengdaeng.rokid.plugin.travelcoach

import android.content.Context

/**
 * The plugin's own settings and last result, in its own SharedPreferences file.
 * The API key is never compiled in and never leaves the device except as the
 * `x-goog-api-key` header of the request the wearer made.
 */
class CoachStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        set(value) = prefs.edit().putString(KEY_MODEL, value.trim()).apply()

    var language: CoachLanguage
        get() = CoachLanguage.fromCode(prefs.getString(KEY_LANGUAGE, CoachLanguage.JAPANESE.code))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.code).apply()

    /** Where "듣기" listens from: the phone's microphone unless the wearer changes it. */
    var micSource: CoachMicSource
        get() = CoachMicSource.fromId(prefs.getString(KEY_MIC_SOURCE, CoachMicSource.PHONE.id))
        set(value) = prefs.edit().putString(KEY_MIC_SOURCE, value.id).apply()

    /** Optional scene hint the wearer types once ("편의점", "호텔 체크인"). */
    var hint: String
        get() = prefs.getString(KEY_HINT, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_HINT, value.trim()).apply()

    var lastResult: CoachResult?
        get() = CoachResult.fromJsonString(prefs.getString(KEY_LAST_RESULT, null))
        set(value) = prefs.edit()
            .putString(KEY_LAST_RESULT, value?.toJsonString())
            .apply()

    /**
     * The last few exchanges (v0.2.0), so the context the next request carries
     * survives the process being killed — a phone in a pocket on a trip is exactly
     * where Android reclaims it.
     */
    var recentTurns: List<CoachTurn>
        get() = CoachTurn.listFromJson(prefs.getString(KEY_RECENT_TURNS, null))
        set(value) = prefs.edit()
            .putString(KEY_RECENT_TURNS, CoachTurn.listToJson(CoachTurn.trimmed(value)))
            .apply()

    /**
     * One line saying why the process last died, written by [CrashGuard] and shown at
     * the top of the settings screen. It is cleared when the wearer dismisses it.
     */
    var lastCrash: String?
        get() = prefs.getString(KEY_LAST_CRASH, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_LAST_CRASH, value?.trim()).apply()

    fun clearCrash() {
        prefs.edit().remove(KEY_LAST_CRASH).apply()
    }

    fun hasKey(): Boolean = apiKey.isNotEmpty()

    /** The tail of the saved key, so the screen can say one is stored without showing it. */
    fun keyTail(): String {
        val key = apiKey
        return if (key.length <= 4) "••••" else key.takeLast(4)
    }

    companion object {
        const val PREFS_NAME = "nexus_plugin_travelcoach"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

        /** Free-tier models of the Gemini API, cheapest and most translation-tuned first. */
        val MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-4-hydrogen",
            "gemini-4-neon",
        )

        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_MIC_SOURCE = "mic_source"
        private const val KEY_HINT = "hint"
        private const val KEY_LAST_RESULT = "last_result"
        private const val KEY_RECENT_TURNS = "recent_turns"
        private const val KEY_LAST_CRASH = "last_crash"
    }
}

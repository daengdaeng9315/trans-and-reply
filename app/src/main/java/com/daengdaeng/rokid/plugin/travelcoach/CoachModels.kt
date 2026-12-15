package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONArray
import org.json.JSONObject

/** The language the other person speaks; the wearer always reads Korean. */
enum class CoachLanguage(
    val code: String,
    val label: String,
    val speechTag: String,
    val promptName: String,
    val sayWord: String,
) {
    JAPANESE("ja", "일본어 → 한국어", "ja-JP", "Japanese", "일본어"),
    ENGLISH("en", "영어 → 한국어", "en-US", "English", "영어"),
    ;

    companion object {
        fun fromCode(code: String?): CoachLanguage = entries.firstOrNull { it.code == code } ?: JAPANESE
    }
}

/**
 * Which microphone hears the other person. The glasses mic is aimed at the
 * wearer's mouth, so it only catches the wearer's own voice; the phone mic hears
 * the room and is therefore the default when listening to the other person.
 */
enum class CoachMicSource(
    val id: String,
    val label: String,
    val shortLabel: String,
    val detail: String,
) {
    PHONE(
        "phone",
        "폰 마이크 (상대방·주위 소리)",
        "폰 마이크",
        "폰이 주위 소리를 들어 상대방 말을 알아듣습니다 · 기본",
    ),
    GLASSES(
        "glasses",
        "안경 마이크 (내 목소리)",
        "안경 마이크",
        "안경 마이크는 착용자 입 쪽 소리만 잡습니다 · 내 말 확인용",
    ),

    /**
     * v0.2.2: the sound the phone itself is playing (YouTube, a video, a web player),
     * captured with `AudioPlaybackCapture` instead of the microphone. Nothing is heard
     * from the room in this mode, so the wearer picks one of the other two to talk to
     * a person. It needs Android 10+ and the wearer's one-time screen-sharing consent.
     */
    INTERNAL(
        "internal",
        "폰 내부 오디오 (유튜브·영상·웹)",
        "내부 오디오",
        "폰에서 재생되는 유튜브·영상·웹 소리를 번역합니다 · 주위 말은 안 들어요",
    ),
    ;

    companion object {
        fun fromId(id: String?): CoachMicSource = entries.firstOrNull { it.id == id } ?: PHONE
    }
}

/** One suggested thing the wearer can say back. */
data class CoachReply(
    val text: String,
    val pronunciation: String,
    val korean: String,
    val kind: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("text", text)
        .put("pron", pronunciation)
        .put("ko", korean)
        .put("kind", kind)

    companion object {
        fun fromJson(json: JSONObject): CoachReply = CoachReply(
            text = json.optString("text").trim(),
            pronunciation = json.optString("pron").trim(),
            korean = json.optString("ko").trim(),
            kind = json.optString("kind").trim(),
        )
    }
}

/** What Gemini returned for one utterance: the translation plus replies to pick from. */
data class CoachResult(
    val language: CoachLanguage,
    val original: String,
    val translation: String,
    val context: String,
    val replies: List<CoachReply>,
    val tip: String,
    val createdAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("lang", language.code)
        .put("original", original)
        .put("translation", translation)
        .put("context", context)
        .put("tip", tip)
        .put("createdAt", createdAt)
        .put(
            "replies",
            JSONArray().apply {
                replies.forEach { put(it.toJson()) }
            },
        )

    fun toJsonString(): String = toJson().toString()

    /** The whole card as plain text, used by the phone preview and the reader fallback. */
    fun plainText(): String = buildString {
        if (original.isNotBlank()) appendLine(original)
        appendLine("→ " + translation.ifBlank { "-" })
        if (context.isNotBlank()) appendLine(context)
        replies.forEachIndexed { index, reply ->
            appendLine("${index + 1}. ${reply.text}")
            if (reply.pronunciation.isNotBlank()) appendLine("   발음: ${reply.pronunciation}")
            if (reply.korean.isNotBlank()) appendLine("   뜻: ${reply.korean}")
        }
        if (tip.isNotBlank()) appendLine("Tip: $tip")
    }.trim()

    companion object {
        fun fromJson(json: JSONObject): CoachResult? {
            val translation = json.optString("translation").trim()
            val original = json.optString("original").trim()
            if (translation.isEmpty() && original.isEmpty()) return null
            val replies = mutableListOf<CoachReply>()
            val array = json.optJSONArray("replies")
            if (array != null) {
                for (index in 0 until minOf(array.length(), MAX_REPLIES)) {
                    val item = array.optJSONObject(index) ?: continue
                    val reply = CoachReply.fromJson(item)
                    if (reply.text.isNotEmpty()) replies += reply
                }
            }
            return CoachResult(
                language = CoachLanguage.fromCode(json.optString("lang")),
                original = original,
                translation = translation,
                context = json.optString("context").trim(),
                replies = replies,
                tip = json.optString("tip").trim(),
                createdAt = json.optLong("createdAt", 0L),
            )
        }

        fun fromJsonString(raw: String?): CoachResult? {
            if (raw.isNullOrBlank()) return null
            return runCatching { fromJson(JSONObject(raw)) }.getOrNull()
        }

        const val MAX_REPLIES = 3
    }
}

/**
 * One finished exchange — what the other person said and its Korean translation —
 * kept for the next few turns so "그거 두 개 주세요" after "500円です" is read as a
 * continuation instead of a sentence out of nowhere.
 *
 * Only the two lines the wearer already saw are kept: no audio, no replies, nothing
 * that would grow the request or outlive the conversation.
 */
data class CoachTurn(
    val other: String,
    val translation: String,
    val at: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("o", other)
        .put("t", translation)
        .put("at", at)

    companion object {
        /** How many past exchanges travel with a request (the brief's "3~5턴"): 4. */
        const val MAX_TURNS = 4

        fun fromJson(json: JSONObject): CoachTurn? {
            val other = json.optString("o").trim()
            val translation = json.optString("t").trim()
            if (other.isEmpty() && translation.isEmpty()) return null
            return CoachTurn(other, translation, json.optLong("at", 0L))
        }

        fun listToJson(turns: List<CoachTurn>): String = JSONArray().apply {
            turns.forEach { put(it.toJson()) }
        }.toString()

        fun listFromJson(raw: String?): List<CoachTurn> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                val turns = mutableListOf<CoachTurn>()
                for (index in 0 until minOf(array.length(), MAX_TURNS)) {
                    array.optJSONObject(index)?.let { item -> fromJson(item)?.let(turns::add) }
                }
                turns
            }.getOrDefault(emptyList())
        }

        /** Drops the oldest exchanges so a list never grows past [MAX_TURNS]. */
        fun trimmed(turns: List<CoachTurn>): List<CoachTurn> =
            if (turns.size <= MAX_TURNS) turns else turns.takeLast(MAX_TURNS)
    }
}

/** Everything the glasses and the phone shape their UI from. */
data class CoachState(
    val result: CoachResult?,
    val language: CoachLanguage,
    val micSource: CoachMicSource,
    val listening: Boolean,
    val busy: Boolean,
    val status: String,
    /** True once a listen attempt found no RECORD_AUDIO grant, so the phone screen can lead with it. */
    val micPermissionNeeded: Boolean = false,
    /**
     * True when the last phone-mic listen could not run because the coach screen was
     * not up (Android 14+ hands the microphone only to an app on screen). The glasses
     * then offer the glasses mic in one press instead of repeating a listen that has
     * nowhere to open.
     */
    val phoneMicBlocked: Boolean = false,
    /**
     * True while the phone shows the coach screen, i.e. while a press on the glasses
     * can actually open the phone microphone.
     */
    val phoneScreenActive: Boolean = false,
    /**
     * True while the pocket listener ([PocketMicService]) is running: the phone
     * microphone is open to a press on the glasses even with the screen off in a
     * pocket.
     */
    val pocketActive: Boolean = false,
    /**
     * True while the phone-playback listener ([InternalAudioService], v0.2.2) is up:
     * the wearer allowed screen sharing, so "듣기" can capture what the phone plays.
     */
    val internalActive: Boolean = false,
    /** True while 연속 듣기 (v0.2.0) is on: a listen follows each translation by itself. */
    val continuous: Boolean = false,
    /** True during the 3.5 s after a translation, when the wearer is answering. */
    val continuousWaiting: Boolean = false,
    /** How many past exchanges the next request carries as context. */
    val conversationTurns: Int = 0,
)

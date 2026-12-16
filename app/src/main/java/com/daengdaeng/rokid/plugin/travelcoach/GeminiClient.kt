package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * One Gemini `generateContent` call that turns what the wearer just heard into a
 * Korean translation plus three things they could say back, each with a Korean
 * reading.
 *
 * Two ways in, one way out:
 *
 * - [translate] takes a sentence another part of the phone already recognised.
 * - [translateAudio] takes the recording itself (16 kHz mono PCM WAV) and lets
 *   Gemini both hear and translate it in the same call. That is the v0.1.6 phone
 *   path: the app records with [PhoneAudioRecorder] and never asks the phone's
 *   speech service anything, so a stuck `SpeechRecognizer` cannot leave the
 *   wearer on \"듣는 중…\".
 *
 * v0.2.0 adds two things the continuous loop needs, both inside the same request:
 *
 * - [turns] — the last few finished exchanges, so a continuation is read as one;
 * - [replies] — the replies already on screen, kept as context so the next answer
 *   continues the same conversation.
 *
 * v0.2.1 narrows the one case that may be dropped: with 연속 듣기 the phone is
 * listening again almost at once, so the wearer's own Korean answer still has to be
 * recognised — but only a *clearly Korean* utterance is theirs. Anything in
 * [CoachLanguage.promptName] is the other person and must be translated, even a
 * short, routine phrase, or one that sounds like a suggested reply the wearer was
 * about to read out. That answer is [Outcome.ignored], and the glasses keep the card
 * they already show.
 *
 * Blocking: call it off the main thread.
 *
 * ## v0.2.4: the request gets cheaper and the socket stays open
 *
 * Three things only ever added latency, never accuracy:
 *
 * 1. **The connection is no longer torn down after every answer.** `send` used to
 *    call `disconnect()` in `finally`, which closes the TLS/TCP socket, so every
 *    sentence paid for a new handshake (and, on a Japanese hotel or station Wi-Fi,
 *    sometimes for a new DNS lookup too). Now the response stream is read to its end
 *    and closed ([java.io.InputStream.use]), which is all `HttpURLConnection` needs
 *    to put the socket back in its pool for the next sentence; `disconnect()` runs
 *    only when the request failed (an exception or a non-2xx answer), where the
 *    connection is no good anyway.
 * 2. **[MAX_OUTPUT_TOKENS] is 1024, not 4096.** A card is one short JSON object; the
 *    old cap only let a runaway answer run on.
 * 3. **No thinking where it can be turned off.** A model whose name contains `2.5`
 *    gets `thinkingConfig: {thinkingBudget: 0}`, because its reasoning pass is pure
 *    delay for a translation. The other models of the list refuse that field with a
 *    400, so it is sent to those never ([wantsNoThinking]).
 */
object GeminiClient {
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    /** Enough for one card with three replies; less than this only risks a cut answer. */
    const val MAX_OUTPUT_TOKENS = 1024

    /** What the audio part is labelled as; Gemini decodes it from the header. */
    const val AUDIO_MIME = "audio/wav"

    /** The whole instruction that goes beside the recording. */
    const val AUDIO_INSTRUCTION =
        "Listen to the audio of what the other person just said to the traveller, " +
            "then answer with the JSON described in your instructions. " +
            "Transcribe it yourself: write what you hear in \"original\". " +
            "Do not invent or hallucinate words if the audio is unclear or is only " +
            "background noise, rustling or silence: when you cannot hear a real " +
            "utterance, return empty \"original\" and \"translation\" and no replies " +
            "rather than guessing a sentence."

    /** Shown when the recording held no speech at all, so nothing was invented. */
    const val MESSAGE_NO_SPEECH = "아무 말도 들리지 않았어요 · 주변 잡음만 녹음된 것 같아요"

    /** Shown instead of a card when the recording was the wearer's own voice. */
    const val MESSAGE_IGNORED = "내 목소리라 넘어갑니다"

    data class Outcome(
        val result: CoachResult?,
        val error: String?,
        /**
         * True when the model recognised the wearer's own voice or one of the
         * suggested replies and deliberately answered nothing. The screen stays as
         * it was; the loop just waits and listens again.
         */
        val ignored: Boolean = false,
    )

    fun translate(
        apiKey: String,
        model: String,
        language: CoachLanguage,
        utterance: String,
        hint: String,
        replies: List<CoachReply> = emptyList(),
        turns: List<CoachTurn> = emptyList(),
    ): Outcome {
        val spoken = utterance.trim()
        if (spoken.isEmpty()) return Outcome(null, "들은 말이 비어 있어요")
        return send(
            apiKey = apiKey,
            model = model,
            requestBody = textBody(language, spoken, hint, replies, turns, model),
            language = language,
            fallbackOriginal = spoken,
        )
    }

    /**
     * The same translation, heard instead of read: [wavBytes] is a complete WAV file
     * ([WavUtil.wrap]) sent as one `inline_data` part beside a one-line instruction.
     */
    fun translateAudio(
        apiKey: String,
        model: String,
        language: CoachLanguage,
        wavBytes: ByteArray,
        hint: String,
        replies: List<CoachReply> = emptyList(),
        turns: List<CoachTurn> = emptyList(),
    ): Outcome {
        if (wavBytes.size <= WavUtil.HEADER_BYTES) return Outcome(null, "들은 소리가 비어 있어요")
        return send(
            apiKey = apiKey,
            model = model,
            requestBody = audioBody(language, wavBytes, hint, replies, turns, model),
            language = language,
            fallbackOriginal = "",
        )
    }

    /** The text request: one `text` part carrying the other person's sentence. */
    internal fun textBody(
        language: CoachLanguage,
        utterance: String,
        hint: String,
        replies: List<CoachReply> = emptyList(),
        turns: List<CoachTurn> = emptyList(),
        model: String = CoachStore.DEFAULT_MODEL,
    ): JSONObject {
        val userText = buildString {
            contextBlock(turns, replies)?.let { append(it).append('\n') }
            append("Utterance: \"")
            append(utterance.replace("\"", "'"))
            append("\"")
            if (hint.isNotBlank()) {
                append("\nScene: ")
                append(hint.trim())
            }
            append("\nJSON only.")
        }
        return body(
            parts = JSONArray().put(JSONObject().put("text", userText)),
            language = language,
            model = model,
        )
    }

    /** The audio request: the instruction, then the recording itself as inline data. */
    internal fun audioBody(
        language: CoachLanguage,
        wavBytes: ByteArray,
        hint: String,
        replies: List<CoachReply> = emptyList(),
        turns: List<CoachTurn> = emptyList(),
        model: String = CoachStore.DEFAULT_MODEL,
    ): JSONObject {
        val instruction = buildString {
            append(AUDIO_INSTRUCTION)
            if (hint.isNotBlank()) {
                append(" Scene: ")
                append(hint.trim())
                append(". Write the replies for that scene.")
            }
            contextBlock(turns, replies)?.let { append(' ').append(it) }
        }
        val parts = JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", AUDIO_MIME)
                        .put("data", Base64.getEncoder().encodeToString(wavBytes)),
                ),
            )
        return body(parts = parts, language = language, model = model)
    }

    /**
     * The block both paths carry before the utterance: the last finished exchanges
     * and the replies already on screen. Null when there is nothing to say, so a
     * first sentence travels exactly as it did in v0.1.9.
     */
    internal fun contextBlock(turns: List<CoachTurn>, replies: List<CoachReply>): String? {
        if (turns.isEmpty() && replies.isEmpty()) return null
        return buildString {
            if (turns.isNotEmpty()) {
                append("Recent conversation, oldest first (context only, already translated): ")
                turns.forEachIndexed { index, turn ->
                    if (index > 0) append(" | ")
                    append("${turn.other} → ${turn.translation}")
                }
                append(". ")
            }
            if (replies.isNotEmpty()) {
                append("Suggested replies already on the traveller's screen (context only — they are not the other person's words): ")
                replies.forEachIndexed { index, reply ->
                    if (index > 0) append(" | ")
                    append("\"${reply.text}\"")
                    if (reply.pronunciation.isNotBlank()) append(" [${reply.pronunciation}]")
                    if (reply.korean.isNotBlank()) append(" = ${reply.korean}")
                }
                append(". ")
            }
            append(
                "Only a clearly Korean utterance is the traveller speaking, and only that is answered ignored. " +
                    "Anything else, including a short routine phrase or one that resembles a suggested reply, " +
                    "belongs to the other person: transcribe and translate it.",
            )
        }
    }

    private fun body(parts: JSONArray, language: CoachLanguage, model: String): JSONObject = JSONObject()
        .put(
            "system_instruction",
            JSONObject().put(
                "parts",
                JSONArray().put(JSONObject().put("text", instruction(language))),
            ),
        )
        .put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", parts),
            ),
        )
        .put("generationConfig", generationConfig(model))

    /**
     * What the model is allowed to spend on the answer: JSON, [MAX_OUTPUT_TOKENS], and
     * no reasoning pass on the models that can switch it off (v0.2.4).
     */
    internal fun generationConfig(model: String): JSONObject {
        val config = JSONObject()
            .put("responseMimeType", "application/json")
            .put("maxOutputTokens", MAX_OUTPUT_TOKENS)
        if (wantsNoThinking(model)) {
            config.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        return config
    }

    /**
     * True only for the model family whose reasoning pass can be turned off with
     * `thinkingBudget: 0`. The others answer a `thinkingConfig` with HTTP 400, so the
     * field must not be sent to them; `gemini-2.5-flash` is the case here.
     */
    internal fun wantsNoThinking(model: String): Boolean = model.contains("2.5")

    /** The one system prompt both paths share. */
    internal fun instruction(language: CoachLanguage): String = buildString {
        append("You are a live conversation coach for a Korean traveller. ")
        append("The traveller speaks Korean and does not speak ")
        append(language.promptName)
        append(". You receive one short utterance that the OTHER person just said to them, in ")
        append(language.promptName)
        append(" — either as text or as a short audio recording of that person speaking. ")
        append("Answer with ONE JSON object and nothing else — no markdown, no code fence, no commentary — with these keys:\n")
        append("{\n")
        append("  \"ignored\": true only in the one case described below (clearly Korean), otherwise false,\n")
        append("  \"original\": the utterance as heard, cleaned up, same language, at most 60 characters,\n")
        append("  \"translation\": natural Korean translation of the utterance,\n")
        append("  \"context\": one short Korean sentence guessing what the other person wants or what is happening, at most 40 characters,\n")
        append("  \"replies\": exactly 3 objects, best first, each {\"text\": what the traveller can say back in ")
        append(language.promptName)
        append(", at most 25 characters, polite form,\n")
        append("              \"pron\": that reply written in Hangul the way a Korean reads it aloud,\n")
        append("              \"ko\": its Korean meaning, at most 25 characters,\n")
        append("              \"kind\": one of \"yes\", \"no\", \"answer\", \"ask\", \"thanks\"},\n")
        append("  \"tip\": one short Korean tip about manners or wording, at most 40 characters, or \"\"\n")
        append("}\n")
        // v0.2.1: the order of these three decides the result. The clarity rule comes
        // first, so "best guess" is never overridden by the ignore case; the ignore
        // case is exactly one — clearly Korean — so a Japanese sentence is not thrown
        // away for being short, routine, or similar to a suggested reply.
        append("How to decide, in this order:\n")
        append("1. If the recording is unclear, muffled, noisy or very short, still give your best guess instead of refusing. ")
        append("Only a recording that holds no speech at all — only noise, rustling or silence — is empty: ")
        append("then return empty original and translation with no replies instead of inventing an utterance.\n")
        append("2. Return {\"ignored\": true, \"original\": \"\", \"translation\": \"\", \"replies\": [], \"tip\": \"\"} in exactly one case: ")
        append("the utterance is clearly and confidently Korean — the traveller's mother tongue — because the traveller is answering, not the other person. ")
        append("Never translate the traveller's own words, never answer their question, and never reuse the previous translation in that case.\n")
        append("3. Everything else is the other person speaking ")
        append(language.promptName)
        append(": transcribe it and translate it. This includes short and routine phrases (네, 감사합니다, 어서 오세요, 네 알겠습니다), single words, ")
        append("and a phrase that resembles one of the suggested replies — the other person may say exactly what a reply suggested, and that is still the other person. ")
        append("Never ignore an utterance only because it is short, common or similar to what you suggested before; never ignore one that is in ")
        append(language.promptName)
        append(" or that you are unsure about. When you cannot tell Korean from ")
        append(language.promptName)
        append(", treat it as ")
        append(language.promptName)
        append(" and translate it.\n")
        append("Rules: the first reply must directly answer the utterance if it is a question. ")
        append("Include a simple yes and no reply when the utterance is a yes/no question. ")
        append("If a scene hint is given, fit the replies to it. ")
        append("If a previous exchange is given, treat the new utterance as the next line of the same conversation ")
        append("and keep the replies consistent with what was already said. ")
        append("Write pronunciation in Hangul syllables only, no Roman letters. ")
        append("Never add fields, never nest replies, never use markdown.")
    }

    /**
     * Runs one request and turns the HTTP answer into an [Outcome]. Kept separate from
     * [parseAnswer] so the tests can feed a canned Gemini body (an ignored one
     * included) without a network.
     *
     * A pooled socket can be closed by the server while it sat idle (a hotel Wi-Fi, a
     * minute between sentences). The first write then fails before any answer exists;
     * that one case is retried once on a fresh socket ([shouldRetryOnFreshSocket]), so
     * keeping the connection alive never costs the wearer a sentence.
     */
    private fun send(
        apiKey: String,
        model: String,
        requestBody: JSONObject,
        language: CoachLanguage,
        fallbackOriginal: String,
    ): Outcome {
        val key = apiKey.trim()
        if (key.isEmpty()) return Outcome(null, "Gemini API 키를 먼저 저장해 주세요")
        val url = ENDPOINT + model.trim() + ":generateContent"
        var outcome = exchange(url, key, requestBody, language, fallbackOriginal)
        if (outcome.retry) {
            outcome = exchange(url, key, requestBody, language, fallbackOriginal)
        }
        return outcome.outcome
    }

    /** One attempt, and whether a stale pooled connection is worth another one. */
    private class Attempt(val outcome: Outcome, val retry: Boolean = false)

    private fun exchange(
        url: String,
        key: String,
        requestBody: JSONObject,
        language: CoachLanguage,
        fallbackOriginal: String,
    ): Attempt {
        var connection: HttpURLConnection? = null
        // v0.2.4: a finished answer leaves its socket in the pool for the next sentence.
        var keepAlive = false
        var answered = false
        return try {
            val request = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            connection = request
            request.outputStream.use { it.write(requestBody.toString().toByteArray(Charsets.UTF_8)) }
            val status = request.responseCode
            answered = true
            if (status in 200..299) {
                // Read the body to its end and close only the stream: that is what lets
                // HttpURLConnection hand this socket back for reuse.
                val raw = request.inputStream.use { readAll(it) }
                keepAlive = true
                Attempt(parseAnswer(raw, language, fallbackOriginal))
            } else {
                val raw = request.errorStream?.use { readAll(it) }.orEmpty()
                Attempt(Outcome(null, describeError(status, raw)))
            }
        } catch (error: Exception) {
            Attempt(
                outcome = Outcome(null, "Gemini 연결 실패: ${error.javaClass.simpleName}"),
                retry = shouldRetryOnFreshSocket(error, answered),
            )
        } finally {
            // Only a failed request tears its connection down; after a 200 the socket
            // stays in the pool (saves a TLS handshake on every sentence).
            if (!keepAlive) runCatching { connection?.disconnect() }
        }
    }

    /**
     * True only for a request that failed before the server said anything at all — the
     * signature of a pooled socket the other end had already closed. A timeout is not
     * one (the request may be running at the server), and neither is anything that
     * happened after a status arrived.
     */
    internal fun shouldRetryOnFreshSocket(error: Throwable, answered: Boolean): Boolean {
        if (answered) return false
        if (error is java.net.SocketTimeoutException) return false
        return error is java.io.IOException
    }

    /**
     * The body of a 200 answer: either a new card, an `ignored` answer (the wearer's
     * own voice) or an error in words.
     */
    internal fun parseAnswer(raw: String, language: CoachLanguage, fallbackOriginal: String): Outcome {
        val text = extractText(raw)
            ?: return Outcome(null, "Gemini 응답을 읽지 못했어요. 모델 이름을 확인해 주세요")
        val jsonText = extractJsonObject(text)
            ?: return Outcome(null, "Gemini가 JSON이 아닌 답을 보냈어요. 다시 시도해 주세요")
        val json = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return Outcome(null, "Gemini 응답을 해석하지 못했어요")
        json.put("lang", language.code)
        if (ignoredAnswer(json)) return Outcome(null, MESSAGE_IGNORED, ignored = true)
        if (noSpeechHeard(json, fallbackOriginal)) return Outcome(null, MESSAGE_NO_SPEECH)
        val base = CoachResult.fromJson(json)
            ?: return Outcome(null, "Gemini 응답에 번역이 없었어요")
        return Outcome(
            base.copy(
                language = language,
                original = base.original.ifBlank { fallbackOriginal },
                createdAt = System.currentTimeMillis(),
            ),
            null,
        )
    }

    /** True when the model answered `ignored` (with or without a stray translation). */
    internal fun ignoredAnswer(json: JSONObject): Boolean = json.optBoolean("ignored", false)

    /**
     * True when a request that carried only a recording came back saying it heard no
     * words — the answer the audio prompt asks for over noise or silence. A typed
     * utterance is never \"nothing\": there [fallbackOriginal] is that sentence.
     */
    internal fun noSpeechHeard(json: JSONObject, fallbackOriginal: String): Boolean =
        fallbackOriginal.isBlank() &&
            json.optString("original").isBlank() &&
            json.optString("translation").isBlank()

    /**
     * True when an error is one the wearer has to fix, so 연속 듣기 must end instead of
     * retrying every few seconds: no key, no grant, a refused key, a wrong model name
     * or the free quota. \"아무 말도 들리지 않았어요\" is not one of them — that is just
     * a quiet room, and the loop carries on.
     *
     * v0.2.5: a transient failure no longer counts. Until v0.2.4 everything except no
     * speech and ignored returned true, so a taxi's tunnel or a hotel's flaky Wi-Fi
     * ("Gemini 연결 실패: UnknownHostException"), a 500 from the server, or one answer the
     * parser could not read ended 연속 듣기 for good — the wearer saw the error on the
     * glasses and had to press again. Those are all worth one more listen: the recording
     * of the next sentence replaces the message within a second. Only what the wearer can
     * actually change (key, model, quota) still ends the loop.
     */
    fun requiresUserFix(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        if (error == MESSAGE_NO_SPEECH || error == MESSAGE_IGNORED) return false
        if (error == "아무 말도 들리지 않았어요") return false
        // A temporary failure: the network, the server, or an answer that did not parse.
        // The next listen is the retry, so the loop stays on.
        if (TRANSIENT_ERRORS.any { error.startsWith(it) }) return false
        return true
    }

    /**
     * The first words of every error that is worth another listen (v0.2.5): a dropped
     * connection, a 5xx, and the four ways a response can arrive unreadable. Matched by
     * prefix because each message carries a class name or a status number after it.
     */
    private val TRANSIENT_ERRORS = listOf(
        "Gemini 연결 실패",
        "Gemini 서버 오류",
        "Gemini 응답을 읽지 못했어요",
        "Gemini가 JSON이 아닌 답을 보냈어요",
        "Gemini 응답을 해석하지 못했어요",
        "Gemini 응답에 번역이 없었어요",
    )

    private fun readAll(stream: java.io.InputStream): String =
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }

    /** Joins every text part of the first candidate. */
    private fun extractText(raw: String): String? = runCatching {
        val root = JSONObject(raw)
        val blocked = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
        if (blocked.isNotBlank()) return null
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return null
        val text = StringBuilder()
        for (index in 0 until parts.length()) {
            text.append(parts.optJSONObject(index)?.optString("text").orEmpty())
        }
        text.toString().trim().ifEmpty { null }
    }.getOrNull()

    /** Tolerates a stray code fence or prose around the object. */
    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val char = text[index]
            when {
                escaped -> escaped = false
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                !inString && char == '{' -> depth++
                !inString && char == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, index + 1)
                }
            }
        }
        return null
    }

    private fun describeError(status: Int, raw: String): String {
        val detail = runCatching {
            JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        val short = detail.take(120)
        return when (status) {
            400 -> "요청이 거부됐어요 (모델 이름·키 확인)" + if (short.isNotBlank()) " · $short" else ""
            401, 403 -> "API 키가 승인되지 않았어요 (키·프로젝트 확인)"
            404 -> "모델 이름을 찾을 수 없어요. 모델 칸을 확인해 주세요"
            429 -> "무료 한도를 넘었어요. 잠시 뒤 다시 시도해 주세요"
            in 500..599 -> "Gemini 서버 오류($status). 잠시 뒤 다시 시도해 주세요"
            else -> "Gemini 오류($status)" + if (short.isNotBlank()) " · $short" else ""
        }
    }
}

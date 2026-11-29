package com.daengdaeng.rokid.plugin.travelcoach

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * One Gemini `generateContent` call that turns an utterance the wearer just heard
 * into a Korean translation plus three things they could say back, each with a
 * Korean reading.
 *
 * Blocking: call it off the main thread.
 */
object GeminiClient {
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    data class Outcome(val result: CoachResult?, val error: String?)

    fun translate(
        apiKey: String,
        model: String,
        language: CoachLanguage,
        utterance: String,
        hint: String,
    ): Outcome {
        val key = apiKey.trim()
        if (key.isEmpty()) return Outcome(null, "Gemini API 키를 먼저 저장해 주세요")
        val spoken = utterance.trim()
        if (spoken.isEmpty()) return Outcome(null, "들은 말이 비어 있어요")

        val system = buildString {
            append("You are a live conversation coach for a Korean traveller. ")
            append("The traveller speaks Korean and does not speak ")
            append(language.promptName)
            append(". You receive one short utterance that the OTHER person just said to them, in ")
            append(language.promptName)
            append(". ")
            append("Answer with ONE JSON object and nothing else — no markdown, no code fence, no commentary — with these keys:\n")
            append("{\n")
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
            append("Rules: the first reply must directly answer the utterance if it is a question. ")
            append("Include a simple yes and no reply when the utterance is a yes/no question. ")
            append("If a scene hint is given, fit the replies to it. ")
            append("Write pronunciation in Hangul syllables only, no Roman letters. ")
            append("Never add fields, never nest replies, never use markdown.")
        }

        val userText = buildString {
            append("Utterance: \"")
            append(spoken.replace("\"", "'"))
            append("\"")
            if (hint.isNotBlank()) {
                append("\nScene: ")
                append(hint.trim())
            }
            append("\nJSON only.")
        }

        val body = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", system)),
                ),
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userText))),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("maxOutputTokens", 4096),
            )

        val url = ENDPOINT + model.trim() + ":generateContent"
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.let(::readAll).orEmpty()
            if (status !in 200..299) {
                return Outcome(null, describeError(status, raw))
            }
            val text = extractText(raw)
                ?: return Outcome(null, "Gemini 응답을 읽지 못했어요. 모델 이름을 확인해 주세요")
            val jsonText = extractJsonObject(text)
                ?: return Outcome(null, "Gemini가 JSON이 아닌 답을 보냈어요. 다시 시도해 주세요")
            val json = runCatching { JSONObject(jsonText) }.getOrNull()
                ?: return Outcome(null, "Gemini 응답을 해석하지 못했어요")
            json.put("lang", language.code)
            val base = CoachResult.fromJson(json)
                ?: return Outcome(null, "Gemini 응답에 번역이 없었어요")
            Outcome(
                base.copy(
                    language = language,
                    original = base.original.ifBlank { spoken },
                    createdAt = System.currentTimeMillis(),
                ),
                null,
            )
        } catch (error: Exception) {
            Outcome(null, "Gemini 연결 실패: ${error.javaClass.simpleName}")
        } finally {
            connection?.disconnect()
        }
    }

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

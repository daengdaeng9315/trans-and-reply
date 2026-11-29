package com.daengdaeng.rokid.plugin.travelcoach

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.anezium.rokidbus.client.ui.BusTheme
import com.anezium.rokidbus.client.ui.NexusPluginIcons
import com.anezium.rokidbus.client.ui.NexusUi

/**
 * The plugin's settings screen, opened by the Nexus hub by explicit component.
 * It holds the Gemini API key, the language and the scene hint, and it is also
 * the place to try the whole thing on the phone: type an utterance or speak into
 * the phone's own microphone and see exactly what the glasses would show.
 */
class CoachSettingsActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: CoachStore

    private var keyField: EditText? = null
    private var hintField: EditText? = null
    private var testField: EditText? = null
    private var statusView: TextView? = null
    private var previewView: TextView? = null
    private var languageTitle: TextView? = null
    private var languageSub: TextView? = null
    private var modelTitle: TextView? = null
    private var modelSub: TextView? = null
    private var micButton: Button? = null
    private var keyNote: TextView? = null

    private var recognizer: SpeechRecognizer? = null
    private var phoneListening = false

    private val stateListener: (CoachState) -> Unit = { state -> render(state) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CoachRuntime.init(this)
        store = CoachRuntime.settings
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        CoachRuntime.addListener(stateListener)
    }

    override fun onStop() {
        CoachRuntime.removeListener(stateListener)
        stopPhoneListening()
        super.onStop()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    // ---- UI ----------------------------------------------------------------

    private fun buildUi() {
        window.statusBarColor = NexusUi.BG
        window.navigationBarColor = NexusUi.BG
        val content = NexusUi.contentColumn(this).apply {
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "일본어·영어로 말을 걸어오면 한국어 번역과, 바로 쓸 수 있는 추천 대답 3개를 안경에 띄웁니다. " +
                        "추천 대답을 누르면 안경이 그 문장을 읽어 줍니다.",
                ),
                NexusUi.block(),
            )

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "Gemini API 키"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 10))
            addView(keyCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "언어"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(languageCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(modelCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(hintCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "폰 마이크로 듣기"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "안경 없이 폰 마이크로 먼저 테스트해 보세요. 안경에서는 안경 마이크로 바로 들을 수 있어요.",
                ),
                NexusUi.block(),
            )
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            micButton = NexusUi.pillButton(this@CoachSettingsActivity, "폰 마이크로 듣기").apply {
                setOnClickListener { togglePhoneListening() }
            }
            addView(micButton, NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "직접 입력해서 테스트"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            testField = NexusUi.field(this@CoachSettingsActivity, "예: これ、いくらですか？ / How much is this?").apply {
                setSingleLine(false)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            }
            addView(testField, NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.pillButton(this@CoachSettingsActivity, "번역 + 추천 대답 받기").apply {
                    setOnClickListener {
                        val text = testField?.text?.toString().orEmpty()
                        if (text.isBlank()) {
                            report("먼저 들은 말을 입력해 주세요")
                        } else {
                            CoachRuntime.submit(text)
                        }
                    }
                },
                NexusUi.block(),
            )

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "결과 미리보기 (안경 화면과 같음)"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            previewView = NexusUi.cardBody(this@CoachSettingsActivity, "아직 결과가 없어요.").apply {
                setTextIsSelectable(true)
            }
            addView(previewView, NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 10))
            statusView = NexusUi.statusLine(this@CoachSettingsActivity).apply { text = "대기" }
            addView(statusView, NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "안경에서 쓰기"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "1. Rokid Nexus → 설정 → 플러그인 접근에서 '여행 코치'를 승인 (음성 인식·읽어주기·화면 권한)\n" +
                        "2. 안경을 세 번 탭해 런처 열기 → Applications → 여행 코치\n" +
                        "3. 목록에서 '상대방 말 듣기'를 눌러 이야기, 또는 '2단 화면'으로 번역|대답 화면 열기\n" +
                        "4. 추천 대답을 누르면 안경이 그 문장을 읽어 줍니다",
                ),
                NexusUi.block(),
            )

            addView(BusTheme.gap(this@CoachSettingsActivity, 24))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "Plugin"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 10))
            addView(
                NexusUi.uninstallCard(this@CoachSettingsActivity, "여행 코치") {
                    startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")))
                },
                NexusUi.block(),
            )
        }

        val root = NexusUi.fixedRoot(this).apply {
            addView(
                NexusUi.pluginHeader(
                    this@CoachSettingsActivity,
                    NexusPluginIcons.drawableFor("globe"),
                    "여행 코치",
                    "로키드 안경 번역 · 대답 추천 · v0.1.0",
                ),
                NexusUi.block(),
            )
            addView(
                NexusUi.screen(this@CoachSettingsActivity, content),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
            )
        }
        setContentView(root)
        render(CoachRuntime.state())
    }

    private fun keyCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "API 키는 이 폰에만 저장됩니다"))
        addView(
            NexusUi.metaLabel(
                this@CoachSettingsActivity,
                "aistudio.google.com/apikey 에서 무료로 발급 → 키 복사 → 아래에 붙여넣기",
            ),
        )
        addView(BusTheme.gap(this@CoachSettingsActivity, 10))
        keyField = NexusUi.field(this@CoachSettingsActivity, "AIza...").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        addView(keyField, NexusUi.block())
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        addView(
            NexusUi.pillButton(this@CoachSettingsActivity, "키 저장").apply {
                setOnClickListener {
                    val typed = keyField?.text?.toString().orEmpty().trim()
                    if (typed.isEmpty()) {
                        report("키를 붙여넣어 주세요")
                    } else {
                        store.apiKey = typed
                        keyField?.setText("")
                        report("키를 저장했어요 · 끝 4자 ${store.keyTail()}")
                        render(CoachRuntime.state())
                    }
                }
            },
            NexusUi.block(),
        )
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        keyNote = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }
        keyField?.hint = "AIza... (비워 두면 저장된 키를 그대로 씁니다)"
    }

    private fun languageCard(): LinearLayout = NexusUi.pressableCard(this).apply {
        orientation = LinearLayout.VERTICAL
        languageTitle = NexusUi.rowTitle(this@CoachSettingsActivity, store.language.label)
        languageSub = NexusUi.rowSub(this@CoachSettingsActivity, "누르면 일본어 ↔ 영어로 바뀝니다")
        addView(languageTitle)
        addView(languageSub)
        setOnClickListener {
            val next = if (store.language == CoachLanguage.JAPANESE) CoachLanguage.ENGLISH else CoachLanguage.JAPANESE
            store.language = next
            report("언어: ${next.label}")
            render(CoachRuntime.state())
        }
    }

    private fun modelCard(): LinearLayout = NexusUi.pressableCard(this).apply {
        orientation = LinearLayout.VERTICAL
        modelTitle = NexusUi.rowTitle(this@CoachSettingsActivity, store.model)
        modelSub = NexusUi.rowSub(this@CoachSettingsActivity, "누르면 다음 모델로 (무료 한도 안에서)")
        addView(modelTitle)
        addView(modelSub)
        setOnClickListener {
            val models = CoachStore.MODELS
            val index = models.indexOf(store.model)
            val next = models[(index + 1).mod(models.size)]
            store.model = next
            report("모델: $next")
            render(CoachRuntime.state())
        }
    }

    private fun hintCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "상황 힌트 (선택)"))
        addView(NexusUi.rowSub(this@CoachSettingsActivity, "예: 편의점 계산, 호텔 체크인 — 대답이 더 정확해집니다"))
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        hintField = NexusUi.field(this@CoachSettingsActivity, "편의점 계산").apply {
            setText(store.hint)
        }
        addView(hintField, NexusUi.block())
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        addView(
            NexusUi.outlinePillButton(this@CoachSettingsActivity, "힌트 저장").apply {
                setOnClickListener {
                    store.hint = hintField?.text?.toString().orEmpty()
                    report("힌트를 저장했어요")
                }
            },
            NexusUi.block(),
        )
    }

    // ---- rendering ---------------------------------------------------------

    private fun render(state: CoachState) {
        keyNote?.text = if (store.hasKey()) {
            "저장됨 · 끝 4자 ${store.keyTail()}"
        } else {
            "아직 키가 없습니다"
        }
        languageTitle?.text = state.language.label
        modelTitle?.text = store.model
        modelSub?.text = "누르면 다음 모델로 · 무료 티어: flash-lite 권장"
        micButton?.text = if (phoneListening) "듣기 중지" else "폰 마이크로 듣기"
        statusView?.text = buildString {
            append(
                when {
                    state.busy -> "번역 중…"
                    phoneListening -> "폰 마이크로 듣는 중…"
                    state.listening -> "안경 마이크로 듣는 중…"
                    else -> "대기"
                },
            )
            if (state.status.isNotBlank()) append(" · ").append(state.status)
        }
        previewView?.text = state.result?.let(::previewText) ?: "아직 결과가 없어요. 직접 입력하거나 마이크로 말해 보세요."
    }

    private fun previewText(result: CoachResult): String = buildString {
        appendLine("[상대방 · ${result.language.sayWord}]")
        appendLine(result.original)
        appendLine()
        appendLine("[번역]")
        appendLine(result.translation)
        if (result.context.isNotBlank()) {
            appendLine()
            appendLine("[상황] ${result.context}")
        }
        if (result.replies.isNotEmpty()) {
            appendLine()
            appendLine("[추천 대답]")
            result.replies.forEachIndexed { index, reply ->
                appendLine("${index + 1}. ${reply.text}")
                if (reply.pronunciation.isNotBlank()) appendLine("   발음: ${reply.pronunciation}")
                if (reply.korean.isNotBlank()) appendLine("   뜻: ${reply.korean}")
            }
        }
        if (result.tip.isNotBlank()) {
            appendLine()
            append("Tip: ${result.tip}")
        }
    }.trim()

    private fun report(message: String) {
        statusView?.text = message
    }

    // ---- phone microphone --------------------------------------------------

    private fun togglePhoneListening() {
        if (phoneListening) {
            stopPhoneListening()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            return
        }
        startPhoneListening()
    }

    private fun startPhoneListening() {
        val language = store.language
        val engine = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.speechTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        phoneListening = true
        render(CoachRuntime.state())
        runCatching { engine.startListening(intent) }.onFailure {
            phoneListening = false
            report("이 폰에서 음성 인식을 시작하지 못했어요")
            render(CoachRuntime.state())
        }
    }

    private fun stopPhoneListening() {
        if (!phoneListening) return
        phoneListening = false
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.cancel() }
        render(CoachRuntime.state())
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startPhoneListening()
        } else {
            report("마이크 권한이 없으면 폰에서는 들을 수 없어요. 직접 입력으로 테스트해 보세요.")
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            report("듣는 중…")
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            phoneListening = false
            report("알아듣는 중…")
        }

        override fun onError(error: Int) {
            phoneListening = false
            val message = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "무슨 말인지 알아듣지 못했어요"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리가 들리지 않았어요"
                SpeechRecognizer.ERROR_AUDIO -> "마이크를 열 수 없어요"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한을 확인해 주세요"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식 서버에 연결하지 못했어요"
                else -> "음성 인식 오류($error)"
            }
            report(message)
            render(CoachRuntime.state())
        }

        override fun onResults(results: Bundle?) {
            phoneListening = false
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isBlank()) {
                report("아무 말도 들리지 않았어요")
                render(CoachRuntime.state())
            } else {
                testField?.setText(text)
                CoachRuntime.submit(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (text.isNotBlank()) report("듣는 중… $text")
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val REQUEST_MIC = 4711
    }
}

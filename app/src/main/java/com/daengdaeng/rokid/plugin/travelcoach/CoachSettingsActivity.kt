package com.daengdaeng.rokid.plugin.travelcoach

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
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
    private var japaneseOption: Button? = null
    private var englishOption: Button? = null
    private var modelTitle: TextView? = null
    private var modelSub: TextView? = null
    private var micOptionPhone: Button? = null
    private var micOptionGlasses: Button? = null
    private var micButton: Button? = null
    private var keyNote: TextView? = null
    private var micSub: TextView? = null
    private var micPermTitle: TextView? = null
    private var micPermSub: TextView? = null
    private var micPermButton: Button? = null

    private var phoneSpeech: PhoneSpeechSession? = null
    private var phoneListening = false
    private var askedMicPermission = false

    private val stateListener: (CoachState) -> Unit = { state -> render(state) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone mic lives only while this screen is up (Android 14 while-in-use
        // rule), so keep the screen on while the wearer tests a listen here.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        CoachRuntime.init(this)
        store = CoachRuntime.settings
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        // The wearer is now looking at the phone, so a phone-mic listen can work again.
        CoachRuntime.setPhoneMicBlocked(false)
        CoachRuntime.addListener(stateListener)
    }

    override fun onStop() {
        CoachRuntime.removeListener(stateListener)
        stopPhoneListening()
        super.onStop()
    }

    override fun onDestroy() {
        phoneSpeech?.destroy()
        phoneSpeech = null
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
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "마이크"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(micCard(), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(micPermissionCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "폰 마이크로 미리 듣기"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "안경에서 '듣기'를 눌렀을 때와 같은 방식으로 폰이 주위 소리를 듣습니다. " +
                        "위 마이크 설정이 '폰 마이크'면 안경에서도 폰 마이크로 듣습니다.",
                ),
                NexusUi.block(),
            )
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            micButton = NexusUi.pillButton(this@CoachSettingsActivity, "폰 마이크로 미리 듣기").apply {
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
                    "1. Rokid Nexus → 설정 → 플러그인 접근에서 '여행 코치'를 승인 (화면·음성 인식·읽어주기·Ink)\n" +
                        "2. 안경을 세 번 탭해 런처 열기 → Applications → 여행 코치\n" +
                        "3. 목록에서 '상대방 말 듣기'를 눌러 이야기 — 기본은 폰 마이크로 주위 소리를 듣습니다(폰을 상대방 쪽에 두면 잘 들립니다)\n" +
                        "4. 추천 대답을 누르면 안경이 그 문장을 읽어 줍니다",
                ),
                NexusUi.block(),
            )

            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "폰 마이크로 들을 때는 폰 화면을 켜 두세요. 안드로이드 14 이상은 화면꺼진 폰에서 앱 마이크를 막아서, " +
                        "그때는 안경에 안내가 뜨고 한 번 더 누르면 안경 마이크로 듣습니다(내 목소리만 들림).",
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
                    "로키드 안경 번역 · 대답 추천 · v0.1.3",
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

    /** Two named options rather than a toggle: the wearer always sees which one is on. */
    private fun languageCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "상대방 언어"))
        addView(NexusUi.rowSub(this@CoachSettingsActivity, "누르면 바로 바뀝니다 · 번역은 항상 한국어로"))
        addView(BusTheme.gap(this@CoachSettingsActivity, 10))
        val row = LinearLayout(this@CoachSettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        japaneseOption = NexusUi.outlinePillButton(this@CoachSettingsActivity, "일본어").apply {
            setOnClickListener { pickLanguage(CoachLanguage.JAPANESE) }
        }
        englishOption = NexusUi.outlinePillButton(this@CoachSettingsActivity, "영어").apply {
            setOnClickListener { pickLanguage(CoachLanguage.ENGLISH) }
        }
        row.addView(japaneseOption, optionParams())
        row.addView(optionGap())
        row.addView(englishOption, optionParams())
        addView(row, NexusUi.block())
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

    private fun optionParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun optionGap(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(NexusUi.dp(this@CoachSettingsActivity, 8), 1)
    }

    /** The selected option is a filled pill; the unselected one keeps the outline. */
    private fun renderChoice(button: Button?, selected: Boolean) {
        val target = button ?: return
        target.setTextColor(if (selected) NexusUi.ON_ACCENT else NexusUi.GREEN)
        target.typeface = Typeface.MONOSPACE
        target.background = if (selected) {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    NexusUi.rounded(this@CoachSettingsActivity, NexusUi.GREEN_DIM, 24),
                )
                addState(intArrayOf(), NexusUi.rounded(this@CoachSettingsActivity, NexusUi.GREEN, 24))
            }
        } else {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    NexusUi.bordered(
                        this@CoachSettingsActivity,
                        NexusUi.alpha(NexusUi.GREEN, 0x18),
                        NexusUi.alpha(NexusUi.GREEN, 0x60),
                        14,
                    ),
                )
                addState(
                    intArrayOf(),
                    NexusUi.bordered(
                        this@CoachSettingsActivity,
                        NexusUi.alpha(NexusUi.GREEN, 0x0A),
                        NexusUi.alpha(NexusUi.GREEN, 0x38),
                        14,
                    ),
                )
            }
        }
    }

    private fun pickLanguage(language: CoachLanguage) {
        store.language = language
        report("상대방 언어: ${language.label}")
        render(CoachRuntime.state())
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

    /**
     * "듣기" listens from the phone by default: the glasses mic sits at the
     * wearer's mouth and cannot hear the other person. Two named options, so the
     * wearer never has to guess which microphone is live.
     */
    private fun micCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "들을 마이크"))
        micSub = NexusUi.rowSub(this@CoachSettingsActivity, store.micSource.detail)
        addView(micSub)
        addView(BusTheme.gap(this@CoachSettingsActivity, 10))
        val row = LinearLayout(this@CoachSettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        micOptionPhone = NexusUi.outlinePillButton(this@CoachSettingsActivity, "폰 마이크").apply {
            setOnClickListener { pickMicSource(CoachMicSource.PHONE) }
        }
        micOptionGlasses = NexusUi.outlinePillButton(this@CoachSettingsActivity, "안경 마이크").apply {
            setOnClickListener { pickMicSource(CoachMicSource.GLASSES) }
        }
        row.addView(micOptionPhone, optionParams())
        row.addView(optionGap())
        row.addView(micOptionGlasses, optionParams())
        addView(row, NexusUi.block())
    }

    private fun pickMicSource(source: CoachMicSource) {
        store.micSource = source
        // A source the wearer just chose has not been refused yet.
        CoachRuntime.setPhoneMicBlocked(false)
        report("마이크: ${source.label}")
        render(CoachRuntime.state())
    }

    private fun micPermissionCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        micPermTitle = NexusUi.rowTitle(this@CoachSettingsActivity, "폰 마이크 권한")
        micPermSub = NexusUi.rowSub(this@CoachSettingsActivity, "")
        addView(micPermTitle)
        addView(micPermSub)
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        micPermButton = NexusUi.outlinePillButton(this@CoachSettingsActivity, "마이크 권한 허용").apply {
            setOnClickListener { openMicPermission() }
        }
        addView(micPermButton, NexusUi.block())
    }

    private fun openMicPermission() {
        if (PhoneSpeechSession.hasPermission(this)) {
            openAppSettings()
            return
        }
        if (askedMicPermission && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // The dialog is gone for good; the only way back is the app's own settings page.
            report("폰 설정에서 마이크 권한을 먼저 허용해 주세요")
            openAppSettings()
            return
        }
        askedMicPermission = true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }.onFailure { report("폰 설정을 열지 못했어요") }
    }

    // ---- rendering ---------------------------------------------------------

    private fun render(state: CoachState) {
        keyNote?.text = if (store.hasKey()) {
            "저장됨 · 끝 4자 ${store.keyTail()}"
        } else {
            "아직 키가 없습니다"
        }
        renderChoice(japaneseOption, store.language == CoachLanguage.JAPANESE)
        renderChoice(englishOption, store.language == CoachLanguage.ENGLISH)
        renderChoice(micOptionPhone, state.micSource == CoachMicSource.PHONE)
        renderChoice(micOptionGlasses, state.micSource == CoachMicSource.GLASSES)
        modelTitle?.text = store.model
        modelSub?.text = "누르면 다음 모델로 · 무료 티어: flash-lite 권장"
        micSub?.text = if (state.phoneMicBlocked && state.micSource == CoachMicSource.PHONE) {
            "폰 화면을 끈 상태에서는 폰 마이크가 막힙니다 · 안경 마이크로 바꾸면 바로 인식돼요"
        } else {
            state.micSource.detail
        }
        val micGranted = PhoneSpeechSession.hasPermission(this)
        micPermTitle?.text = if (micGranted) "폰 마이크 권한 · 허용됨" else "폰 마이크 권한 · 아직 없음"
        micPermSub?.text = when {
            !micGranted -> "폰 마이크로 들으려면 마이크 권한이 필요합니다 — 아래 버튼으로 바로 열 수 있어요"
            state.phoneMicBlocked -> "권한은 있지만 폰 화면이 꺼져 있으면 폰 마이크가 열리지 않습니다 · 이 화면을 켜 둔 채로 테스트해 보세요"
            else -> "이 화면에서 '폰 마이크로 미리 듣기'를 눌러 바로 테스트해 보세요"
        }
        micPermButton?.text = if (micGranted) "앱 설정 열기" else "마이크 권한 허용"
        micButton?.text = if (phoneListening) "듣기 중지" else "폰 마이크로 미리 듣기"
        statusView?.text = buildString {
            append(
                when {
                    state.busy -> "번역 중…"
                    phoneListening -> "폰 마이크로 듣는 중…"
                    state.listening -> "${state.micSource.shortLabel}로 듣는 중…"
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
        if (phoneSpeech != null) {
            stopPhoneListening()
            return
        }
        if (!PhoneSpeechSession.hasPermission(this)) {
            openMicPermission()
            return
        }
        startPhoneListening()
    }

    private fun startPhoneListening() {
        CoachRuntime.setMicPermissionNeeded(false)
        val session = PhoneSpeechSession(
            context = this,
            language = store.language,
            onReady = {
                phoneListening = true
                CoachRuntime.setPhoneMicBlocked(false)
                report("듣는 중…")
            },
            onPartial = { text -> report("듣는 중… $text") },
            onFinal = { text ->
                phoneSpeech = null
                phoneListening = false
                testField?.setText(text)
                CoachRuntime.submit(text)
                render(CoachRuntime.state())
            },
            onFailed = { failure ->
                phoneSpeech = null
                phoneListening = false
                CoachRuntime.setMicPermissionNeeded(failure.permissionMissing)
                CoachRuntime.setPhoneMicBlocked(failure.blockedByBackground)
                report(failure.message + if (failure.blockedByBackground) " (이 화면을 켜 둔 채로 다시 누르면 바로 됩니다)" else "")
                render(CoachRuntime.state())
            },
            onEndOfSpeech = { report("알아듣는 중…") },
        )
        phoneSpeech = session
        phoneListening = true
        render(CoachRuntime.state())
        session.start()
    }

    private fun stopPhoneListening() {
        val session = phoneSpeech
        phoneSpeech = null
        phoneListening = false
        session?.cancel()
        render(CoachRuntime.state())
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            CoachRuntime.setMicPermissionNeeded(false)
            report("마이크 권한을 허용했어요")
            render(CoachRuntime.state())
        } else {
            report("마이크 권한이 없으면 폰에서는 들을 수 없어요. 아래 '마이크 권한 허용'을 다시 눌러 앱 설정에서 켜 주세요.")
            render(CoachRuntime.state())
        }
    }

    private companion object {
        const val REQUEST_MIC = 4711
    }
}

package com.daengdaeng.rokid.plugin.travelcoach

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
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
    private var micOptionInternal: Button? = null
    private var internalCard: LinearLayout? = null
    private var internalStateView: TextView? = null
    private var internalButton: Button? = null
    private var micButton: Button? = null
    private var keyNote: TextView? = null
    private var micSub: TextView? = null
    private var phoneStateView: TextView? = null
    private var micPermTitle: TextView? = null
    private var micPermSub: TextView? = null
    private var micPermButton: Button? = null
    private var systemSpeechButton: Button? = null
    private var pocketButton: Button? = null
    private var pocketStateView: TextView? = null
    private var continuousButton: Button? = null
    private var continuousStateView: TextView? = null
    private var contextView: TextView? = null

    private var phoneRecorder: PhoneAudioRecorder? = null
    private var phoneListening = false
    private var askedMicPermission = false
    private var askedNotificationPermission = false

    private val stateListener: (CoachState) -> Unit = { state -> render(state) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The phone mic lives only while this screen is up (Android 14 while-in-use
        // rule), so keep the screen on while the wearer tests a listen here.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        CrashGuard.install(this)
        CoachRuntime.init(this)
        store = CoachRuntime.settings
        // The screen itself is built defensively: a view that fails to build reports
        // the failure in the status line instead of closing the app on the wearer.
        safely("화면 만들기") { buildUi() }
    }

    override fun onStart() {
        super.onStart()
        // The wearer is now looking at the phone, so a phone-mic listen can work again.
        CoachRuntime.setPhoneMicBlocked(false)
        CoachRuntime.addListener(stateListener)
    }

    override fun onResume() {
        super.onResume()
        // This screen owns the phone microphone while it is up: the recorder is only
        // ever opened here, with this Activity's context (v0.1.6: AudioRecord, not a
        // recogniser). A press on the glasses is handed over through CoachRuntime;
        // with pocket mode on, PocketMicService takes that press instead.
        CoachRuntime.setPhoneUi(
            active = true,
            onListen = { listenFromGlasses() },
            onStop = { stopPhoneListening() },
        )
        render(CoachRuntime.state())
    }

    override fun onPause() {
        // Leaving the screen means no one owns the microphone any more: end the listen
        // here, before the OS takes it away, and tell the glasses the screen is away.
        // Pocket mode, if it is on, keeps its own microphone and is not touched.
        CoachRuntime.setPhoneUi(active = false)
        cancelPhoneListening()
        super.onPause()
    }

    override fun onStop() {
        CoachRuntime.removeListener(stateListener)
        super.onStop()
    }

    override fun onDestroy() {
        phoneRecorder?.cancel()
        phoneRecorder = null
        super.onDestroy()
    }

    // ---- UI ----------------------------------------------------------------

    private fun buildUi() {
        window.statusBarColor = NexusUi.BG
        window.navigationBarColor = NexusUi.BG
        val content = NexusUi.contentColumn(this).apply {
            crashCard()?.let { card ->
                addView(card, NexusUi.block())
                addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            }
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
            internalCard = internalAudioCard()
            addView(internalCard, NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(micPermissionCard(), NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 22))
            addView(NexusUi.sectionRow(this@CoachSettingsActivity, "폰 마이크로 듣기"), NexusUi.block())
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "안경에서 '상대방 말 듣기'를 누르면 폰 마이크가 상대방 말을 녹음해 바로 번역합니다. " +
                        "폰 안의 음성인식 앱을 거치지 않고, 녹음한 소리를 Gemini에 그대로 보냅니다. " +
                        "아래 '주머니 대기'를 켜 두면 폰 화면을 끄고 주머니에 넣어도 안경 버튼으로 작동합니다.",
                ),
                NexusUi.block(),
            )
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            micButton = NexusUi.pillButton(this@CoachSettingsActivity, "지금 폰 마이크로 바로 듣기").apply {
                setOnClickListener { togglePhoneListening() }
            }
            addView(micButton, NexusUi.block())

            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            systemSpeechButton = NexusUi.outlinePillButton(this@CoachSettingsActivity, "폰 음성인식 화면으로 듣기 (백업)").apply {
                setOnClickListener {
                    safely("폰 음성인식 화면") { if (!launchSystemSpeech(fromGlasses = false)) render(CoachRuntime.state()) }
                }
            }
            addView(systemSpeechButton, NexusUi.block())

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
            contextView = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }
            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.outlinePillButton(this@CoachSettingsActivity, "대화 초기화 (최근 기억 지우기)").apply {
                    setOnClickListener {
                        safely("대화 초기화") {
                            CoachRuntime.clearConversation()
                            report("대화를 초기화했어요")
                            render(CoachRuntime.state())
                        }
                    }
                },
                NexusUi.block(),
            )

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
                        "3. 목록에서 '상대방 말 듣기'를 눌러 이야기 — 폰을 상대방 쪽에 두면 잘 들립니다\n" +
                        "4. 추천 대답을 누르면 안경이 그 문장을 읽어 줍니다",
                ),
                NexusUi.block(),
            )

            addView(BusTheme.gap(this@CoachSettingsActivity, 8))
            addView(
                NexusUi.cardBody(
                    this@CoachSettingsActivity,
                    "폰 마이크는 이 화면을 켰을 때, 또는 '주머니 대기'를 켰을 때 열립니다. " +
                        "둘 다 꺼져 있으면 안경에 \"폰에서 여행 코치 화면이나 '주머니 대기'를 켜 주세요\"가 뜨고, " +
                        "'안경 마이크로 듣기' 버튼으로 내 목소리만 들을 수도 있습니다. " +
                        "마이크에서 '폰 내부 오디오'를 고르면 폰에서 재생되는 유튜브·영상 소리를 번역합니다 " +
                        "(화면 공유를 한 번 허용해야 하고, 화면은 녹화하지 않습니다).",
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
                    "로키드 안경 번역 · 대답 추천 · v0.2.2",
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

    /**
     * The reason the app died last time, straight at the top, or nothing at all.
     *
     * It is only shown when there is something to show: the wearer reads the exact
     * exception and the file:line it came from, which is what makes the next report
     * actionable. Dismissing it clears the record.
     */
    private fun crashCard(): LinearLayout? {
        val crash = runCatching { store.lastCrash }.getOrNull() ?: return null
        val card = NexusUi.card(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(NexusUi.rowTitle(this, "지난번에 앱이 종료됐어요"))
        card.addView(NexusUi.metaLabel(this, "아래 줄이 원인입니다 · 이 줄을 그대로 보내 주시면 바로 고칠 수 있어요"))
        card.addView(BusTheme.gap(this, 8))
        card.addView(NexusUi.statusLine(this).apply { text = crash })
        card.addView(BusTheme.gap(this, 8))
        card.addView(
            NexusUi.outlinePillButton(this, "기록 지우기").apply {
                setOnClickListener {
                    safely("기록 지우기") {
                        store.clearCrash()
                        card.visibility = View.GONE
                    }
                }
            },
            NexusUi.block(),
        )
        return card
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
        // v0.2.2: the third ear — what the phone itself plays. The same one-of-three
        // choice as before, so the wearer always sees which source is live.
        micOptionInternal = NexusUi.outlinePillButton(this@CoachSettingsActivity, "내부 오디오").apply {
            setOnClickListener { pickMicSource(CoachMicSource.INTERNAL) }
        }
        row.addView(micOptionPhone, optionParams())
        row.addView(optionGap())
        row.addView(micOptionGlasses, optionParams())
        row.addView(optionGap())
        row.addView(micOptionInternal, optionParams())
        addView(row, NexusUi.block())
        addView(BusTheme.gap(this@CoachSettingsActivity, 10))
        // The one line that says which microphone is live right now: the phone screen
        // or pocket mode is where the phone mic opens, so it says so in words.
        phoneStateView = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }

        addView(BusTheme.gap(this@CoachSettingsActivity, 12))
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "주머니 대기"))
        addView(
            NexusUi.rowSub(
                this@CoachSettingsActivity,
                "켜 두면 폰 화면을 끄고 주머니에 넣어도, 안경에서 '상대방 말 듣기'를 누를 때마다 폰 마이크로 듣고 번역합니다",
            ),
        )
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        pocketStateView = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        pocketButton = NexusUi.outlinePillButton(this@CoachSettingsActivity, "주머니 대기 켜기").apply {
            setOnClickListener { togglePocketMode() }
        }
        addView(pocketButton, NexusUi.block())

        // v0.2.0 연속 듣기: the switch the wearer asked for. It lives beside the two
        // microphones because it needs one of them: the loop listens again through
        // whichever of this screen or pocket mode owns the phone microphone.
        addView(BusTheme.gap(this@CoachSettingsActivity, 12))
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "연속 듣기"))
        addView(
            NexusUi.rowSub(
                this@CoachSettingsActivity,
                "켜 두면 상대 말이 끝날 때마다 번역하고, 대답할 시간 1.5초를 준 뒤 자동으로 다시 듣습니다. " +
                    "그 사이에 들린 내 목소리(한국어)는 번역하지 않고 넘기고, 짧은 일본어는 그대로 번역합니다.",
            ),
        )
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        continuousStateView = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        continuousButton = NexusUi.outlinePillButton(this@CoachSettingsActivity, "연속 듣기 켜기").apply {
            setOnClickListener { toggleContinuous() }
        }
        addView(continuousButton, NexusUi.block())
    }

    /**
     * v0.2.2: the card for the playback source, shown only while it is the chosen one.
     * Its button is the single place the screen-sharing consent is asked for, because
     * only an Activity can show that dialog and Android 14 needs it before the
     * `mediaProjection` service starts.
     */
    private fun internalAudioCard(): LinearLayout = NexusUi.card(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(NexusUi.rowTitle(this@CoachSettingsActivity, "폰 내부 오디오 (유튜브·영상·웹)"))
        addView(
            NexusUi.rowSub(
                this@CoachSettingsActivity,
                "폰에서 재생되는 소리를 그대로 받아 번역합니다 · 주위 사람 말은 들리지 않아요. " +
                    "아래 버튼을 누르면 화면 공유 허용 창이 한 번 뜨고, 화면은 녹화하지 않습니다. " +
                    InternalAudioSupport.NOTE_DRM + " · 폰을 잠그거나 화면을 끄면 재생이 멈추는 앱도 있어요.",
            ),
        )
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        internalStateView = NexusUi.statusLine(this@CoachSettingsActivity).also { addView(it) }
        addView(BusTheme.gap(this@CoachSettingsActivity, 8))
        internalButton = NexusUi.outlinePillButton(this@CoachSettingsActivity, "폰 내부 오디오로 듣기 시작").apply {
            setOnClickListener { toggleInternalAudio() }
        }
        addView(internalButton, NexusUi.block())
    }

    private fun pickMicSource(source: CoachMicSource) {
        val previous = store.micSource
        store.micSource = source
        // A source the wearer just chose has not been refused yet.
        CoachRuntime.setPhoneMicBlocked(false)
        // The loop needs the phone: the glasses mic hears one sentence per press.
        if (source == CoachMicSource.GLASSES && CoachRuntime.continuousEnabled()) {
            CoachRuntime.stopContinuous("연속 듣기를 멈췄어요 · 안경 마이크로는 한 번씩 듣습니다")
        }
        if (source == CoachMicSource.INTERNAL && CoachRuntime.continuousEnabled()) {
            CoachRuntime.stopContinuous("연속 듣기를 멈췄어요 · 폰 내부 오디오를 켜면 다시 이어서 들을 수 있어요")
        }
        // Leaving playback mode ends the screen-sharing session it needed: a running
        // projection while the wearer listens with a microphone would be a surprise.
        if (previous == CoachMicSource.INTERNAL && source != CoachMicSource.INTERNAL) {
            InternalAudioService.stop(this)
        }
        report("마이크: ${source.label}")
        render(CoachRuntime.state())
    }

    /**
     * "폰 내부 오디오" on/off. On = the wearer's consent, then the foreground service
     * that captures playback; off = end the capture and the screen-sharing session.
     */
    private fun toggleInternalAudio() = safely("폰 내부 오디오") {
        if (CoachRuntime.state().internalActive) {
            InternalAudioService.stop(this)
            CoachRuntime.setStatus(CoachRuntime.STOP_INTERNAL_AWAY)
            report("폰 내부 오디오를 껐어요 · 화면 공유도 함께 꺼집니다")
            render(CoachRuntime.state())
            return@safely
        }
        if (!InternalAudioSupport.isSupported(Build.VERSION.SDK_INT)) {
            report(InternalAudioSupport.MESSAGE_UNSUPPORTED)
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            // Playback capture also needs RECORD_AUDIO on the platform.
            report(PhoneAudioRecorder.MESSAGE_PERMISSION)
            openMicPermission()
            return@safely
        }
        askScreenCapture()
    }

    /**
     * The system consent dialog. Android 14+ shows it with the default-display option
     * when we ask for it, which keeps capture on the whole phone instead of a single app.
     */
    private fun askScreenCapture() = safely("화면 공유 허용") {
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            report("이 폰에서 화면 공유를 열 수 없어요")
            return@safely
        }
        val intent = try {
            screenCaptureIntent(manager)
        } catch (t: Throwable) {
            report("화면 공유 허용 창을 열지 못했어요 · " + CrashReport.summary(null, t))
            return@safely
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_PROJECTION)
        report("허용 창에서 '지금 시작'을 눌러 주세요 · 화면은 녹화하지 않습니다")
    }

    /**
     * The system dialog. From Android 14 the whole-display option can be asked for
     * explicitly (and on Android 15+ it is what keeps the chooser from offering a
     * single app, which would capture only that app's sound). The API-34 type lives in
     * its own holder so a phone below 34 never has to resolve it.
     */
    private fun screenCaptureIntent(manager: MediaProjectionManager): Intent =
        if (Build.VERSION.SDK_INT >= 34) {
            DefaultDisplayProjection.intent(manager)
        } else {
            @Suppress("DEPRECATION")
            manager.createScreenCaptureIntent()
        }

    private object DefaultDisplayProjection {
        fun intent(manager: MediaProjectionManager): Intent =
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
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

    private fun openMicPermission() = safely("마이크 권한 열기") {
        if (PhoneAudioRecorder.hasPermission(this)) {
            openAppSettings()
            return@safely
        }
        if (askedMicPermission && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // The dialog is gone for good; the only way back is the app's own settings page.
            report("폰 설정에서 마이크 권한을 먼저 허용해 주세요")
            openAppSettings()
            return@safely
        }
        askedMicPermission = true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
    }

    private fun openAppSettings() = safely("앱 설정 열기") {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }.onFailure { report("폰 설정을 열지 못했어요") }
    }

    // ---- rendering ---------------------------------------------------------

    /**
     * Runs one piece of screen work and reports whatever it throws in the status
     * line. Nothing the wearer presses may close the app: a view that fails to
     * update says so in words instead, with the exception's own name.
     *
     * It writes to the view directly and never through [CoachRuntime], because a
     * state change would come back through [render] and could loop.
     */
    private fun safely(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            val line = where + " · " + CrashReport.summary(null, t)
            runCatching { statusView?.text = "오류 · $line" }
        }
    }

    private fun render(state: CoachState) = safely("화면 갱신") { renderNow(state) }

    private fun renderNow(state: CoachState) {
        keyNote?.text = if (store.hasKey()) {
            "저장됨 · 끝 4자 ${store.keyTail()}"
        } else {
            "아직 키가 없습니다"
        }
        renderChoice(japaneseOption, store.language == CoachLanguage.JAPANESE)
        renderChoice(englishOption, store.language == CoachLanguage.ENGLISH)
        renderChoice(micOptionPhone, state.micSource == CoachMicSource.PHONE)
        renderChoice(micOptionGlasses, state.micSource == CoachMicSource.GLASSES)
        renderChoice(micOptionInternal, state.micSource == CoachMicSource.INTERNAL)
        internalCard?.visibility = if (state.micSource == CoachMicSource.INTERNAL) View.VISIBLE else View.GONE
        modelTitle?.text = store.model
        modelSub?.text = "누르면 다음 모델로 · 무료 티어: flash-lite 권장"
        micSub?.text = if (state.phoneMicBlocked && state.micSource == CoachMicSource.PHONE) {
            "폰 화면도 꺼져 있고 주머니 대기도 꺼져 있어 폰 마이크를 열 수 없어요 · 주머니 대기를 켜면 화면 없이도 들립니다"
        } else {
            state.micSource.detail
        }
        val micGranted = PhoneAudioRecorder.hasPermission(this)
        micPermTitle?.text = if (micGranted) "폰 마이크 권한 · 허용됨" else "폰 마이크 권한 · 아직 없음"
        micPermSub?.text = when {
            !micGranted -> "폰 마이크로 들으려면 마이크 권한이 필요합니다 — 아래 버튼으로 바로 열 수 있어요"
            state.pocketActive -> "권한도 있고 주머니 대기도 켜져 있어 화면이 꺼져도 폰 마이크로 들을 수 있습니다"
            state.phoneMicBlocked -> "권한은 있지만 폰 화면이 꺼져 있고 주머니 대기도 꺼져 있습니다 · 주머니 대기를 켜면 화면 없이도 됩니다"
            else -> "이 화면에서 '지금 폰 마이크로 바로 듣기'를 눌러 바로 테스트해 보세요"
        }
        micPermButton?.text = if (micGranted) "앱 설정 열기" else "마이크 권한 허용"
        micButton?.text = when {
            state.continuous -> "연속 듣기 멈추기"
            state.micSource == CoachMicSource.INTERNAL && !state.internalActive -> "폰 내부 오디오로 듣기 시작"
            phoneListening -> "듣기 중지"
            state.micSource == CoachMicSource.INTERNAL -> "지금 폰 내부 오디오로 듣기"
            else -> "지금 폰 마이크로 바로 듣기"
        }
        internalButton?.text = if (state.internalActive) "폰 내부 오디오 끄기" else "폰 내부 오디오로 듣기 시작"
        internalStateView?.text = when {
            !InternalAudioSupport.isSupported(Build.VERSION.SDK_INT) -> InternalAudioSupport.MESSAGE_UNSUPPORTED
            state.internalActive && state.listening -> "켜짐 · 듣는 중… 폰에서 재생되는 소리를 번역합니다"
            state.internalActive && state.continuousWaiting -> "켜짐 · 대답 시간… 곧 다시 듣습니다"
            state.internalActive -> "켜짐 · 유튜브·영상 소리를 번역합니다 · 주위 말은 안 들어요"
            else -> "꺼짐 · 버튼을 누르면 화면 공유 허용 창이 한 번 뜨고, 그 뒤로는 화면을 꺼도 됩니다"
        }
        pocketStateView?.text = if (state.pocketActive) {
            "켜짐 · 폰 화면 끄고 주머니에 넣어도 안경 버튼으로 작동"
        } else {
            "꺼짐 · 폰 화면 켜졌을 때만 폰 마이크 사용"
        }
        pocketButton?.text = if (state.pocketActive) "주머니 대기 끄기" else "주머니 대기 켜기"
        continuousButton?.text = if (state.continuous) "연속 듣기 끄기" else "연속 듣기 켜기"
        continuousStateView?.text = when {
            state.continuous && state.continuousWaiting ->
                "켜짐 · 대답 시간… 잠시 후 다시 듣습니다 (1.5초)"
            state.continuous -> "켜짐 · 말이 끝나면 번역하고 다시 듣습니다"
            state.micSource == CoachMicSource.GLASSES ->
                "꺼짐 · 폰 마이크나 폰 내부 오디오를 골라야 연속 듣기가 됩니다 (지금은 안경 마이크)"
            state.micSource == CoachMicSource.INTERNAL && !state.internalActive ->
                "꺼짐 · 먼저 '폰 내부 오디오로 듣기 시작'을 한 번 눌러 주세요"
            state.micSource == CoachMicSource.INTERNAL ->
                "꺼짐 · 켜면 유튜브·영상이 이어질 때 자동으로 다시 듣습니다 (지금도 위 버튼으로 한 번씩 들을 수 있어요)"
            else -> if (state.pocketActive) {
                "꺼짐 · 켜면 주머니 대기와 함께 이어서 듣습니다"
            } else {
                "꺼짐 · 켜면 이 화면을 켜 둔 채 이어서 듣습니다"
            }
        }
        contextView?.text = if (state.conversationTurns > 0) {
            "최근 대화 ${state.conversationTurns}턴을 다음 번역에 함께 보냅니다 (최대 ${CoachTurn.MAX_TURNS}턴)"
        } else {
            "아직 기억 중인 대화가 없어요 · 번역할 때마다 최근 ${CoachTurn.MAX_TURNS}턴을 기억합니다"
        }
        phoneStateView?.text = when {
            state.micSource == CoachMicSource.INTERNAL ->
                if (state.internalActive) {
                    "폰 내부 오디오 켜짐 · 유튜브·영상을 재생하고 안경에서 '듣기'를 누르면 번역합니다 · 화면은 녹화하지 않습니다"
                } else {
                    "아래 '폰 내부 오디오' 카드에서 듣기를 한 번 켜 주세요 · 화면 공유 허용 창이 뜨고, 화면은 녹화하지 않습니다"
                }
            state.micSource != CoachMicSource.PHONE ->
                "안경 마이크로 듣도록 설정되어 있어요 · 이 화면을 켜 둘 필요 없이 안경에서 바로 듣습니다"
            phoneListening && state.continuous -> "듣는 중… 말이 끝나면 번역하고 1.5초 뒤 다시 듣습니다"
            phoneListening -> "듣는 중… 상대방 말이 끝나면 자동으로 번역합니다"
            state.busy -> "번역 중…"
            state.continuousWaiting -> "대답 시간… 잠시 후 다시 듣습니다"
            !micGranted -> "폰 마이크 대기 중 · 아래 '마이크 권한 허용'을 먼저 눌러 주세요"
            state.pocketActive -> "주머니 대기 켜짐 · 이 화면을 닫아도 안경에서 폰 마이크로 듣습니다"
            else -> "폰 마이크 대기 중 (이 화면을 켜 둔 채 안경에서 듣기를 누르세요)"
        }
        statusView?.text = buildString {
            append(
                when {
                    state.busy -> "번역 중…"
                    state.continuousWaiting -> "연속 듣기 · 대답 시간"
                    phoneListening -> "폰 마이크로 듣는 중…"
                    state.listening && state.micSource == CoachMicSource.INTERNAL ->
                        "폰 내부 오디오로 듣는 중…"
                    state.listening -> "${state.micSource.shortLabel}로 듣는 중…"
                    else -> "대기"
                },
            )
            if (state.continuous) append(" · 연속 듣기 켜짐")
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

    // Every function below runs from a press — the phone's button, the glasses' "듣기",
    // or this screen going away. None of them may end the process: each is wrapped in
    // [safely], and the recorder itself turns anything it catches into one
    // [PhoneAudioFailure].

    private fun togglePhoneListening() = safely("마이크 버튼") {
        if (phoneRecorder != null || CoachRuntime.continuousEnabled()) {
            // One press stops everything: the recording and the loop behind it.
            if (CoachRuntime.continuousEnabled()) CoachRuntime.setContinuous(false)
            if (phoneRecorder != null) stopPhoneListening()
            return@safely
        }
        val state = CoachRuntime.state()
        if (state.micSource == CoachMicSource.INTERNAL) {
            // The playback ear opens from its own card's consent: without it nothing can
            // be captured, so a press there is the same press as its start button.
            if (!state.internalActive) {
                toggleInternalAudio()
                return@safely
            }
            if (state.listening) {
                CoachRuntime.requestInternalStop()
                report("폰 내부 오디오 · 듣기를 멈춥니다")
            } else {
                CoachRuntime.requestInternalListen()
                report("폰 내부 오디오로 듣습니다")
            }
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            report(PhoneAudioRecorder.MESSAGE_PERMISSION)
            openMicPermission()
            return@safely
        }
        // With pocket mode on, the service owns the microphone and this button is just
        // another press: it asks the service instead of opening a second recording.
        if (CoachRuntime.state().pocketActive) {
            if (CoachRuntime.state().listening) {
                CoachRuntime.requestPocketStop()
                report("주머니 대기 · 듣기를 멈춥니다")
            } else {
                CoachRuntime.requestPocketListen()
                report("주머니 대기 · 폰 마이크로 듣습니다")
            }
            return@safely
        }
        startPhoneListening(fromGlasses = false)
    }

    /** The glasses' "듣기" press, handed here through [CoachRuntime]. */
    private fun listenFromGlasses() = safely("안경 듣기") {
        if (phoneRecorder != null) {
            report("이미 폰 마이크로 듣고 있어요")
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            // The wearer is looking at the glasses, so no permission dialog pops up on
            // the phone by itself: the page says what to press, this screen leads with it.
            CoachRuntime.listenFailed(true, PhoneAudioRecorder.MESSAGE_PERMISSION)
            report("안경에서 듣기를 눌렀어요 · " + PhoneAudioRecorder.MESSAGE_PERMISSION)
            render(CoachRuntime.state())
            return@safely
        }
        startPhoneListening(fromGlasses = true)
    }

    /**
     * One listen with the phone's own `AudioRecord` (v0.1.6): no `SpeechRecognizer`,
     * so nothing can sit on "듣는 중…" forever. The recording goes to Gemini as audio
     * and the translation arrives the same way a typed sentence's does.
     */
    private fun startPhoneListening(fromGlasses: Boolean) = safely("폰 마이크 시작") {
        CoachRuntime.setMicPermissionNeeded(false)
        CoachRuntime.setPhoneMicBlocked(false)
        val session = PhoneAudioRecorder(
            onStarted = {
                phoneListening = true
                CoachRuntime.setListening(true, "듣는 중… 말이 끝나면 번역합니다")
                report(if (fromGlasses) "안경에서 시작 · 듣는 중…" else "듣는 중… 말이 끝나면 자동으로 번역합니다")
            },
            onRecorded = { wav ->
                phoneRecorder = null
                phoneListening = false
                CoachRuntime.submitAudio(wav)
                render(CoachRuntime.state())
            },
            onNothing = { message ->
                phoneRecorder = null
                phoneListening = false
                CoachRuntime.nothingHeard(message)
                report(message)
                render(CoachRuntime.state())
            },
            onFailed = { failure -> handleAudioFailure(failure) },
        )
        phoneRecorder = session
        phoneListening = true
        report(if (fromGlasses) "안경에서 시작 · 폰 마이크를 엽니다" else "폰 마이크를 엽니다")
        render(CoachRuntime.state())
        session.start()
    }

    /** One failed listen: what the glasses should say, and the exact cause on the phone. */
    private fun handleAudioFailure(failure: PhoneAudioFailure) = safely("듣기 실패") {
        phoneRecorder = null
        phoneListening = false
        CoachRuntime.listenFailed(failure.permissionMissing, failure.message)
        report(if (failure.detail.isBlank()) failure.message else failure.message + " · " + failure.detail)
        if (failure.permissionMissing) openMicPermission()
        render(CoachRuntime.state())
    }

    /**
     * The phone's own speech screen (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`).
     *
     * It lives in another app, so it cannot close this one, and it is the way around a
     * vendor recogniser that fails when opened from inside a plugin. The recognised
     * sentence comes back through [onActivityResult] and travels the same path a
     * phone-mic sentence does. False when this phone has no such screen to open.
     */
    private fun launchSystemSpeech(fromGlasses: Boolean): Boolean {
        val intent = systemSpeechIntent()
        val resolvable = try {
            intent.resolveActivity(packageManager) != null
        } catch (t: Throwable) {
            false
        }
        if (!resolvable) {
            report("폰 음성인식 화면도 열 수 없어요 · 폰 설정에서 음성 인식 서비스를 켜 주세요")
            return false
        }
        return try {
            // requestCode-addressed result; the Activity API keeps the result even
            // though this screen is briefly paused by the speech screen on top of it.
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_SYSTEM_SPEECH)
            CoachRuntime.setListening(false, "폰 음성인식 화면에서 말해 주세요")
            report(if (fromGlasses) "안경에서 시작 · 폰 음성인식 화면을 엽니다" else "폰 음성인식 화면을 엽니다")
            true
        } catch (t: Throwable) {
            report("폰 음성인식 화면을 열지 못했어요 · " + CrashReport.summary(null, t))
            false
        }
    }

    /** The same language and framing as the recorder's own listen. */
    private fun systemSpeechIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, store.language.speechTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, store.language.speechTag)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "상대방 말을 들려주세요")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

    /**
     * Ends the listen this screen owns because the wearer stopped it (the phone
     * button or the glasses): what was recorded is sent when it is long enough to be
     * a sentence, and a mis-tap is dropped.
     */
    private fun stopPhoneListening() = safely("듣기 중지") {
        val session = phoneRecorder ?: return@safely
        if (session.recordedMs < PhoneAudioRecorder.MIN_SEND_MS) {
            phoneRecorder = null
            phoneListening = false
            session.cancel()
            CoachRuntime.setListening(false, "듣기를 멈췄어요")
            report("듣기를 멈췄어요")
        } else {
            // Long enough to be a sentence: the recorder hands it over and it is sent.
            phoneListening = false
            session.finishNow()
            report("녹음을 마치고 번역합니다")
        }
        render(CoachRuntime.state())
    }

    /**
     * Releases the microphone without sending anything — used when this screen goes
     * away, because the OS is about to take the microphone back anyway.
     */
    private fun cancelPhoneListening() = safely("듣기 취소") {
        val session = phoneRecorder ?: return@safely
        phoneRecorder = null
        phoneListening = false
        session.cancel()
        // The loop was waiting for a translation this recording will never send:
        // with pocket mode on it picks up there instead of stopping.
        CoachRuntime.noteListenCancelled()
    }

    // ---- pocket mode -------------------------------------------------------

    /**
     * v0.2.0 연속 듣기 from the phone. The switch itself, and the permission that has to
     * be there first, are the only two things this screen decides: the loop, the
     * cooldown and the next listen are [CoachRuntime]'s.
     */
    private fun toggleContinuous() = safely("연속 듣기") {
        if (CoachRuntime.continuousEnabled()) {
            CoachRuntime.setContinuous(false)
            report("연속 듣기를 껐어요")
            render(CoachRuntime.state())
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            report(PhoneAudioRecorder.MESSAGE_PERMISSION)
            openMicPermission()
            return@safely
        }
        val on = CoachRuntime.setContinuous(true)
        report(
            if (on) "연속 듣기를 켰어요 · 이 화면이나 주머니 대기가 켜져 있는 동안 이어서 듣습니다"
            else "연속 듣기를 켜지 못했어요 · " + CoachRuntime.state().status,
        )
        render(CoachRuntime.state())
    }

    /**
     * 주머니 대기 — the one place the phone microphone is allowed to work with the
     * screen off, and it is started only from this press.
     */
    private fun togglePocketMode() = safely("주머니 대기") {
        if (CoachRuntime.state().pocketActive) {
            PocketMicService.stop(this)
            report("주머니 대기를 껐어요")
            render(CoachRuntime.state())
            return@safely
        }
        if (!PhoneAudioRecorder.hasPermission(this)) {
            report(PhoneAudioRecorder.MESSAGE_PERMISSION)
            openMicPermission()
            return@safely
        }
        // One microphone, one owner: a recording this screen still holds is dropped
        // before the service takes the microphone over.
        cancelPhoneListening()
        askNotificationPermission()
        val started = PocketMicService.start(this)
        report(
            if (started) "주머니 대기를 켜는 중… · 켜지면 폰 화면을 꺼도 안경에서 폰 마이크로 듣습니다"
            else "주머니 대기를 켜지 못했어요 · 잠시 뒤 다시 눌러 주세요",
        )
        // The service registers itself in CoachRuntime when it comes up; this only
        // refreshes the screen once it is likely there.
        main.postDelayed({ runCatching { render(CoachRuntime.state()) } }, 400)
    }

    /**
     * The quiet pocket notification needs this on Android 13+. Asked once, from the
     * wearer's own press, and pocket mode still works if they say no.
     */
    private fun askNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (askedNotificationPermission) return
        val granted = try {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            true
        }
        if (granted) return
        askedNotificationPermission = true
        runCatching {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            // Pocket mode works either way; the notification just may not be shown.
            return
        }
        if (requestCode != REQUEST_MIC) return
        safely("마이크 권한 결과") {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                CoachRuntime.setMicPermissionNeeded(false)
                report("마이크 권한을 허용했어요")
                render(CoachRuntime.state())
            } else {
                report("마이크 권한이 없으면 폰에서는 들을 수 없어요. 아래 '마이크 권한 허용'을 다시 눌러 앱 설정에서 켜 주세요.")
                render(CoachRuntime.state())
            }
        }
    }

    /** The sentence from the phone's own speech screen, handled like a phone-mic result. */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PROJECTION) {
            safely("폰 내부 오디오 시작") {
                if (resultCode == RESULT_OK && data != null) {
                    val started = InternalAudioService.start(this, resultCode, data)
                    if (started) {
                        // The service registers itself in CoachRuntime once the projection
                        // is open; this only refreshes the screen when it is likely there.
                        report("폰 내부 오디오를 켜는 중… · 유튜브나 영상을 재생해 보세요")
                        main.postDelayed({ runCatching { render(CoachRuntime.state()) } }, 500)
                    } else {
                        CoachRuntime.setStatus(InternalAudioSupport.MESSAGE_CAPTURE_START)
                        report("폰 내부 오디오를 켜지 못했어요 · 잠시 뒤 다시 눌러 주세요")
                    }
                } else {
                    // Declined: nothing is captured and nothing is left running.
                    CoachRuntime.setStatus(InternalAudioSupport.MESSAGE_DENIED)
                    report(InternalAudioSupport.MESSAGE_DENIED)
                }
                render(CoachRuntime.state())
            }
            return
        }
        if (requestCode != REQUEST_SYSTEM_SPEECH) return
        safely("폰 음성인식 결과") {
            if (resultCode != RESULT_OK) {
                report("폰 음성인식이 취소됐어요")
                render(CoachRuntime.state())
                return@safely
            }
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isBlank()) {
                CoachRuntime.setListening(false, PhoneAudioRecorder.MESSAGE_NOTHING)
                report(PhoneAudioRecorder.MESSAGE_NOTHING)
            } else {
                testField?.setText(text)
                CoachRuntime.setListening(false, "")
                CoachRuntime.submit(text)
                report("폰 음성인식으로 들었어요 · $text")
            }
            render(CoachRuntime.state())
        }
    }

    private companion object {
        const val REQUEST_MIC = 4711
        const val REQUEST_SYSTEM_SPEECH = 4712
        const val REQUEST_NOTIFICATIONS = 4713
        const val REQUEST_PROJECTION = 4714
    }
}

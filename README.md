# 여행 코치 (Travel Coach) — 로키드 넥서스 플러그인

로키드 글래스에서 쓰는 **일본어·영어 → 한국어 번역 + 상황별 추천 대답** 플러그인입니다.
상대방 말을 들으면 왼쪽에 한국어 번역, 오른쪽에 바로 쓸 수 있는 대답 3개(한국어 발음 포함)를
띄우고, 대답을 누르면 안경이 그 문장을 읽어 줍니다.

- 플러그인 ID: `travelcoach`
- 패키지: `com.daengdaeng.rokid.plugin.travelcoach`
- 요구 사항: Rokid Nexus **2.6.3**(폰 허브 + 안경 허브), Android 11 이상, Nexus SDK `sdk-v0.28.0`
- Gemini 모델: 기본 `gemini-3.5-flash-lite`(무료 티어), 설정에서 `gemini-3.8-flash`, `gemini-4-hydrogen`, `gemini-4-neon`으로 바꿀 수 있음

## 1. 설치

1. Releases에서 `travelcoach-<버전>.apk`를 폰에 내려받아 설치합니다.
   (설정 → 출처를 알 수 없는 앱 설치 허용 필요)
2. Rokid Nexus 앱 → **설정 → 플러그인 접근**에서 **여행 코치**를 승인합니다.
   요청하는 권한: 화면(페이지·HUD), 음성 인식, 읽어주기, Ink 화면.
3. Nexus → 플러그인 → **여행 코치** → 설정 화면을 열어 **Gemini API 키**를 저장합니다.
   키는 [Google AI Studio](https://aistudio.google.com/apikey)에서 무료로 발급합니다(카드 등록 불필요).
   키는 폰의 플러그인 전용 SharedPreferences에만 저장되고, 앱에 하드코딩되지 않습니다.

## 2. 사용

### 안경

1. 안경 다리를 세 번 탭해 Nexus 런처를 엽니다.
2. **Applications → 여행 코치** — 목록 페이지가 열립니다.
   - **상대방 말 듣기**: 기본은 **폰 마이크**로 주위 소리(상대방 말)를 듣고, 말이 끝나면 자동으로 번역합니다.
     안경 마이크는 착용자 입 쪽 소리만 잡혀서, 설정에서 `안경 마이크 (내 목소리)`를 고른 경우에만 씁니다.
   - **추천 대답 3개**: 문장 + 한국어 발음 + 뜻. 누르면 안경이 그 문장을 읽어 줍니다.
   - **2단 화면 (번역 | 추천)**: 사용자가 요청한 좌우 2단 HUD.
     왼쪽 = 상대방 말의 한국어 번역(+원문), 오른쪽 = 추천 대답 3개(문장 · 발음 · 뜻).
     오른쪽 대답을 누르면 읽어 주고, 아래 **듣기**로 다시 들을 수 있습니다.
3. Ink 화면을 쓸 수 없는 안경/허브 조합에서는 같은 내용을 읽기(리더) 화면으로 대신 띄웁니다.

### 폰 (안경 없이 테스트)

플러그인 설정 화면에서 바로 테스트할 수 있습니다.

- **폰 마이크로 미리 듣기**: 안경에서 '듣기'를 눌렀을 때와 같은 방식으로 폰 마이크가 주위 말을 받아 번역 + 추천 대답을 만듭니다.
- **직접 입력해서 테스트**: 일본어/영어 문장을 타이핑해 같은 결과를 확인합니다.
- **결과 미리보기**: 안경에 뜨는 것과 같은 내용(원문 · 번역 · 상황 · 대답 3개 · 발음 · 팁)을 폰에서 확인합니다.
- 폰에서 만든 결과는 안경 페이지/HUD를 열면 그대로 나타납니다(같은 저장소를 읽음).

## 3. 설정 항목

| 항목 | 설명 |
|---|---|
| Gemini API 키 | 필수. 저장 후에는 끝 4자만 표시됩니다. |
| 언어 | `일본어 → 한국어` / `영어 → 한국어` (두 버튼 중 하나를 눌러 바로 전환) |
| 모델 | `gemini-3.5-flash-lite` → `gemini-3.8-flash` → `gemini-4-hydrogen` → `gemini-4-neon` 순환. 무료 티어에서는 flash-lite/flash/hydrogen 사용 가능, `gemini-4-neon`은 유료 전용입니다. |
| 상황 힌트 | 선택. "편의점 계산", "호텔 체크인"처럼 미리 알려 주면 대답이 더 정확해집니다. |
| 마이크 | `폰 마이크` 기본 / `안경 마이크` — 두 버튼 중 하나를 눌러 바로 전환. 폰 마이크는 `RECORD_AUDIO` 권한이 필요하고, 설정 화면의 **마이크 권한** 카드에서 바로 허용할 수 있습니다. |

## 4. 빌드

```bash
./gradlew :app:assembleRelease
```

APK: `app/build/outputs/apk/release/app-release.apk`

GitHub Actions(`.github/workflows/build-apk.yml`)가 main 푸시마다 APK를 빌드해 artifact로 올리고,
`v*` 태그를 푸시하면 같은 APK를 Releases에 첨부합니다. 빌드 로직은 `scripts/ci-build.sh`에 모델 두었습니다.

> 이 저장소를 관리하는 GitHub 앱에는 `workflows` 권한이 없어, `.github/workflows/build-apk.yml`만은
> 저장소 초기 설정 때 직접 만들었습니다. 그 뒤로는 CI가 알아서 돌아갑니다.
> 붙여 넣을 내용은 `ci/README.md`에 있습니다.

서명은 `signing/travelcoach.p12.b64`(PKCS12, RSA 2048)를 빌드할 때 풀어서 사용합니다.
Nexus의 권한 승인이 **서명 인증서**에 묶이므로, 이 키를 바꾸면 재설치·재승인이 필요합니다.
(개인용 플러그인이라 저장소에 함께 두었습니다. 공개 배포 시에는 저장소 비밀 값으로 옮기세요.)

## 5. 구조

```
app/src/main/java/com/daengdaeng/rokid/plugin/travelcoach/
  TravelCoachService.kt      플러그인 서비스: 페이지 · Ink HUD · 음성 인식 · 읽어주기
  CoachPages.kt              런처 페이지(번역 + 추천 대답 행)
  CoachInk.kt                좌우 2단 Ink HUD 페이지와 데이터
  CoachSettingsActivity.kt   폰 설정·테스트 화면 (NexusUi 디자인 킷)
  CoachRuntime.kt            폰과 안경이 함께 쓰는 대화 상태 + Gemini 호출
  GeminiClient.kt            Gemini generateContent 호출과 JSON 파싱
  CoachStore.kt              SharedPreferences(키·모델·언어·힌트·마지막 결과)
  CoachModels.kt             결과 모델 · 마이크 소스
  PhoneSpeech.kt             폰 마이크 듣기(Android SpeechRecognizer) 한 번 세션
```

## 6. 알아 둘 점

- 무료 티어에는 분당/일일 요청 한도가 있습니다. 한도를 넘으면 화면에 안내가 뜹니다.
- 안경 화면은 단색(녹색) 디스플레이라 밝기로만 위계를 만듭니다. v0.1.2부터 한국어 번역·발음·뜻은
  전부 최대 밝기(opacity 1.0)와 더 큰 굵은 글씨로 그려, 어두운 회색으로 흐리게 보이던 문제를 없앴습니다.
- 폰 마이크로 들을 때는 **폰 화면을 켜 두세요**. 안드로이드 14 이상은 화면이 꺼진 폰에서 앱 마이크를 막습니다.
  막히면 안경에 안내가 뜨고, 한 번 더 누르면 안경 마이크로 듣습니다(내 목소리만 들림).
  v0.1.2까지는 이 제한을 피하려고 서비스를 '마이크' 포그라운드 유형으로 올렸는데, 그 승격이 OS에 거절되면
  서비스가 내려가 안경 페이지가 `The plugin cannot show this page now`로 바뀌었습니다. v0.1.3은 그 승격을 쓰지 않습니다.
- 안경의 읽어주기(TTS)는 안경의 Rokid 음성 설정을 그대로 사용합니다. 일본어 발음이 어색하면
  화면의 한국어 발음을 보고 직접 말하는 편이 낫습니다.
- 녹음·발화 내용은 저장하지 않고 로그로 남기지 않습니다. 마지막 결과만 폰에 남습니다.
- 이 플러그인은 Nexus 플러그인 계약(헤드리스 APK, 런처 아이콘 없음)을 따릅니다.
  실행은 항상 Nexus를 통해 이루어집니다.

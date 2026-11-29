#!/usr/bin/env bash
# Builds the signed release APK, prints its SHA-256 into the run summary, and
# publishes it as a GitHub release when the run is a version tag.
#
# Everything that needs shell logic lives here so the workflow file itself stays
# a few lines (the GitHub app that maintains this repository cannot write files
# under .github/workflows, so that file is created once by the owner).
set -euo pipefail

if [[ -n "${RUNNER_TEMP:-}" ]]; then
  umask 077
  base64 --decode signing/travelcoach.p12.b64 > "$RUNNER_TEMP/travelcoach.p12"
  export TRAVELCOACH_KEYSTORE="$RUNNER_TEMP/travelcoach.p12"
fi
export TRAVELCOACH_KEYSTORE_PASSWORD="${TRAVELCOACH_KEYSTORE_PASSWORD:-travelcoach2026}"
export TRAVELCOACH_KEY_ALIAS="${TRAVELCOACH_KEY_ALIAS:-travelcoach}"
export TRAVELCOACH_KEY_PASSWORD="${TRAVELCOACH_KEY_PASSWORD:-travelcoach2026}"

./gradlew :app:assembleRelease --no-daemon --stacktrace

version="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' app/build.gradle.kts | head -1)"
version="${version:-dev}"
name="travelcoach-${version}.apk"
cp app/build/outputs/apk/release/app-release.apk "./$name"
sha="$(sha256sum "./$name" | cut -d ' ' -f 1)"

summary="${GITHUB_STEP_SUMMARY:-/dev/null}"
{
  echo "### 여행 코치 APK"
  echo ""
  echo "- File: \`$name\`"
  echo "- SHA-256: \`$sha\`"
} >> "$summary"

if [[ "${GITHUB_REF:-}" == refs/tags/v* ]]; then
  notes="$(mktemp)"
  cat > "$notes" <<EOF
로키드 넥서스용 일본어·영어 번역 + 추천 대답 플러그인.

## 설치
1. 폰에서 이 APK를 내려받아 설치합니다.
2. Rokid Nexus → 설정 → 플러그인 접근에서 **여행 코치**를 승인합니다 (화면·음성 인식·읽어주기·Ink).
3. Nexus → 플러그인 → 여행 코치 → 설정에서 **Gemini API 키**를 저장합니다.

## 안경에서
안경 세 번 탭 → Applications → **여행 코치** → *상대방 말 듣기* 또는 *2단 화면*.

- File: \`$name\`
- SHA-256: \`$sha\`
EOF
  gh release create "${GITHUB_REF_NAME}" "./$name" \
    --title "여행 코치 $version" \
    --notes-file "$notes" \
    --latest
  rm -f "$notes"
fi

if [[ -n "${RUNNER_TEMP:-}" ]]; then
  rm -f "$RUNNER_TEMP/travelcoach.p12"
fi

# 붙여 넣을 워크플로 파일 (저장 위치: .github/workflows/build-apk.yml)

이 저장소를 관리하는 GitHub 앱(pickle)에 `workflows` 권한이 없어서, 이 파일만은
저장소 주인이 한 번 만들어 주어야 합니다. 아래 내용을 그대로 붙여 넣으면 됩니다.

```yaml
name: build
on:
  push:
  workflow_dispatch:
permissions:
  contents: write
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
      - uses: actions/setup-java@v6
        with:
          distribution: temurin
          java-version: "17"
      - run: bash scripts/ci-build.sh
        env:
          GH_TOKEN: ${{ github.token }}
      - uses: actions/upload-artifact@v7
        with:
          name: travelcoach-apk
          path: travelcoach-*.apk
```

빌드 로직은 모두 `scripts/ci-build.sh`에 있으므로, 위 파일은 이것으로 끝입니다.

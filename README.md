# Ferry

안드로이드용 SFTP·FTP·FTPS·클라우드 파일 관리자입니다. 이 소스 스냅샷은 Ferry 1.30.5에 해당합니다.

만화 모드 상단의 **화질 보정**을 누를 때마다 **끔 → 약하게 → 강하게 → 끔**으로 바뀝니다. 이미지 윤곽의 명암 대비를 먼저 높인 뒤 작은 이미지를 최대 2배(긴 변 2,048픽셀 이내) 확대합니다. 표시만 바뀌며 원본 파일은 수정하지 않습니다.

## 텍스트 편집

읽기 모드에서 텍스트를 길게 눌러 현재 페이지 또는 텍스트 블록의 내용을 선택하고 복사할 수 있습니다. 상단의 **편집**을 누르면 잘라내기·붙여넣기도 사용할 수 있습니다. **저장**은 원래 위치에 반영하며, 원본이 바뀌었다면 중단합니다. UTF-8·BOM이 있는 UTF-16·한국어 레거시 인코딩과 기존 줄바꿈 형식을 유지합니다. 하나의 편집 화면에서 안정적으로 처리하도록 편집은 최대 2MiB까지 지원합니다. 더 큰 파일, 줄바꿈이 혼합된 파일, 인코딩을 확인할 수 없는 파일은 읽기 전용입니다.

## 압축하기 및 압축 풀기

파일이나 폴더를 선택한 뒤 선택 메뉴에서 **ZIP으로 압축하기**를 누르면 현재 폴더에 ZIP이 만들어집니다. 원본은 그대로 두고 같은 이름이 있으면 숫자를 붙입니다. 링크는 압축하지 않습니다.

로컬 또는 서버 파일의 메뉴에서 **압축 풀기**를 선택하세요. 현재 폴더를 쓰거나 **다른 폴더 선택**으로 같은 기기나 서버의 다른 경로를 고를 수 있습니다. **새 폴더에 풀기**는 지정한 이름의 하위 폴더를 만들고, **이 폴더에 바로 풀기**는 압축에 든 항목을 선택한 경로에 놓습니다. 이름이 겹치는 항목에는 번호를 붙이며 기존 폴더와 합치거나 덮어쓰지 않습니다. ZIP, 7z, TAR, TAR.GZ/TGZ, TAR.BZ2/TBZ2/TBZ, TAR.XZ/TXZ, 단독 GZ·BZ2·XZ를 지원합니다. 암호로 보호된 압축 파일, 분할 압축, RAR는 지원하지 않습니다. TAR·7z의 링크와 특수 항목은 지원하지 않으며, ZIP 항목은 일반 파일이나 폴더로만 추출합니다.

- `src/`: 앱과 네트워크 클라이언트의 Java 소스
- `res/`, `AndroidManifest.xml`: 안드로이드 리소스와 앱 설정
- `tests/`: Robolectric 테스트 소스. 기존 테스트의 `/root/ferry` 경로는 다른 위치에서 실행하기 전에 조정해야 합니다.
- `setup-build.sh`: 버전과 SHA-256이 고정된 빌드 의존성 다운로드; PDFBox 런타임 에셋도 복원합니다.

## Linux에서 APK 빌드

Gradle 프로젝트가 아닙니다. JDK 17, Android SDK Build-Tools 35.0.0 (`aapt`, `aapt2`, `d8`, `zipalign`, `apksigner`), `curl`, `unzip`이 필요합니다. 안드로이드 도구와 `jar`는 `PATH`에 추가하세요. 설치 경로가 다르면 `JAVA17`(JDK의 `bin` 디렉터리)과 `ANDROID_D8`을 환경 변수로 지정할 수 있습니다.

```bash
bash setup-build.sh

# 최초 1회: 프로젝트 외부에 개발용 서명 키 생성
keytool -genkeypair -keystore "$HOME/ferry-dev.p12" -storetype PKCS12 \
  -alias ferry -keyalg RSA -keysize 2048 -validity 10000

read -rsp 'Keystore password: ' FERRY_KS_PASS; echo
export FERRY_KS_PASS
FERRY_KEYSTORE="$HOME/ferry-dev.p12" VERSION_CODE=64 VERSION_NAME=1.30.5 bash build.sh
unset FERRY_KS_PASS
```

결과는 `build/Ferry.apk`입니다. 개발용 키로 빌드한 APK는 기존 배포판 위에 업데이트할 수 없습니다. 기존 배포판을 업데이트하려면 동일한 앱 서명 키가 필요하며, 그 키와 비밀번호는 소스 ZIP에 포함되지 않습니다.

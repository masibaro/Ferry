# Ferry

안드로이드용 SFTP·FTP·FTPS·클라우드 파일 관리자입니다. 이 소스 스냅샷은 Ferry 1.27.1에 해당합니다.

- `src/`: 앱과 네트워크 클라이언트의 Java 소스
- `res/`, `AndroidManifest.xml`: 안드로이드 리소스와 앱 설정
- `tests/`: Robolectric 테스트 소스. 기존 테스트의 `/root/ferry` 경로는 다른 위치에서 실행하기 전에 조정해야 합니다.
- `setup-build.sh`: 버전과 SHA-256이 고정된 빌드 의존성 다운로드; PDFBox 런타임 에셋도 복원합니다.

## Linux에서 APK 빌드

Gradle 프로젝트가 아닙니다. JDK 17, Java 8, `aapt`, `aapt2`, `zipalign`, `apksigner`, API 29를 지원하는 `dx`, `curl`, `unzip`, `python3`이 필요합니다. 안드로이드 도구와 `jar`는 `PATH`에 추가하세요. 설치 경로가 스크립트 기본값과 다르면 `JAVA17`(JDK의 `bin` 디렉터리), `JAVA8_BIN`(Java 8 실행 파일), `ANDROID_DX`를 환경 변수로 지정하세요.

```bash
bash setup-build.sh

# 최초 1회: 프로젝트 외부에 개발용 서명 키 생성
keytool -genkeypair -keystore "$HOME/ferry-dev.p12" -storetype PKCS12 \
  -alias ferry -keyalg RSA -keysize 2048 -validity 10000

read -rsp 'Keystore password: ' FERRY_KS_PASS; echo
export FERRY_KS_PASS
FERRY_KEYSTORE="$HOME/ferry-dev.p12" VERSION_CODE=52 VERSION_NAME=1.27.1 bash build.sh
unset FERRY_KS_PASS
```

결과는 `build/Ferry.apk`입니다. 개발용 키로 빌드한 APK는 기존 배포판 위에 업데이트할 수 없습니다. 기존 배포판을 업데이트하려면 동일한 앱 서명 키가 필요하며, 그 키와 비밀번호는 소스 ZIP에 포함되지 않습니다.

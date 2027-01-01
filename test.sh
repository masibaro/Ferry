#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
JAVA17="${JAVA17:-${JAVA_HOME:+$JAVA_HOME/bin}}"
JAVA17="${JAVA17:-$(dirname "$(command -v javac)")}"
export JAVA_HOME
JAVA_HOME="$(cd "$JAVA17/.." && pwd)"
export PATH="$JAVA17:$PATH"
[[ "$(javac -version 2>&1)" = "javac 17"* ]] || {
  echo "Set JAVA_HOME or JAVA17 to a JDK 17 installation" >&2; exit 1;
}
command -v mvn >/dev/null || { echo "Apache Maven 3.8+ is required" >&2; exit 1; }
app_classes="${FERRY_TEST_APP_JAR:-$PWD/build/app-classes.jar}"
[ -f "$app_classes" ] && [ -f build/app-unsigned.apk ] || {
  echo "Run bash build.sh --unsigned first; tests reuse its classes and linked Android resources" >&2; exit 1;
}
app_classes="$(cd "$(dirname "$app_classes")" && pwd)/$(basename "$app_classes")"
mkdir -p build/test-config/com/android/tools build/tests/java-tmp
export MAVEN_OPTS="${MAVEN_OPTS:-} -Djava.io.tmpdir=build/tests/java-tmp"
cat > build/test-config/com/android/tools/test_config.properties <<EOF
android_merged_manifest=AndroidManifest.xml
android_merged_resources=res
android_merged_assets=build/assets
android_resource_apk=build/app-unsigned.apk
android_custom_package=com.ferry.sftp
EOF
options=("-Dferry.app.classes=$app_classes")
if [ -n "${FERRY_TEST_SOURCE_DIR:-}" ]; then
  options+=("-Dferry.test.sources=$(cd "$FERRY_TEST_SOURCE_DIR" && pwd)")
fi
if [ -n "${FERRY_GOOGLE_MAVEN_URL:-}" ]; then
  options+=("-Dferry.google.maven=$FERRY_GOOGLE_MAVEN_URL")
fi
if [ -n "${FERRY_ROBOLECTRIC_DEPS:-}" ]; then
  options+=("-Drobolectric.offline=true" "-Drobolectric.dependency.dir=$FERRY_ROBOLECTRIC_DEPS")
fi
mvn --batch-mode --no-transfer-progress "${options[@]}" test "$@"

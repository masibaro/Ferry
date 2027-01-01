#!/bin/bash
# Manual Android build (no Gradle): aapt2 -> javac -> d8 -> zipalign; sign by default.
set -euo pipefail
cd "$(dirname "$0")"
unsigned=false
case "$#:$*" in
  0:) ;;
  1:--unsigned) unsigned=true ;;
  *) echo "Usage: bash build.sh [--unsigned]" >&2; exit 1 ;;
esac
JAVA17="${JAVA17:-${JAVA_HOME:+$JAVA_HOME/bin}}"
JAVA17="${JAVA17:-$(dirname "$(command -v javac)")}"
ANDROID_D8="${ANDROID_D8:-d8}"
VERSION_CODE="${VERSION_CODE:-100}"
VERSION_NAME="${VERSION_NAME:-1.40.0}"
TARGET_SDK="${TARGET_SDK:-34}"
[[ "$VERSION_CODE" =~ ^[1-9][0-9]*$ ]] && [ "$VERSION_CODE" -le 2100000000 ] || {
  echo "VERSION_CODE must be an integer between 1 and 2100000000" >&2; exit 1;
}
[ "$TARGET_SDK" = 34 ] || {
  echo "Only target SDK 34 is validated. Android 15/16 migration requires service and edge-to-edge changes." >&2; exit 1;
}
tools=(aapt aapt2 unzip zipalign sha256sum "$ANDROID_D8" "$JAVA17/javac" "$JAVA17/jar")
if [ "$unsigned" = false ]; then
  : "${FERRY_KEYSTORE:?Set FERRY_KEYSTORE to the release keystore path}"
  : "${FERRY_KS_PASS:?Set FERRY_KS_PASS to the release keystore password}"
  FERRY_KEY_ALIAS="${FERRY_KEY_ALIAS:-ferry}"
  export FERRY_KS_PASS
  export FERRY_KEY_PASS="${FERRY_KEY_PASS:-$FERRY_KS_PASS}"
  [ -f "$FERRY_KEYSTORE" ] || { echo "Release keystore not found" >&2; exit 1; }
  tools+=(apksigner)
fi
for tool in "${tools[@]}"; do
  command -v "$tool" >/dev/null || { echo "Required build tool not found: $tool" >&2; exit 1; }
done
[[ "$("$JAVA17/javac" -version 2>&1)" = "javac 17"* ]] || {
  echo "Set JAVA_HOME or JAVA17 to a JDK 17 installation" >&2; exit 1;
}
L=libs
AJAR=$L/android-all-14-robolectric-10818077.jar
DEPS=$L/jsch-0.2.20.jar:$L/commons-net-3.11.1.jar:$L/bcprov-jdk18on-1.87.jar:$L/bcpkix-jdk18on-1.87.jar:$L/bcutil-jdk18on-1.87.jar:$L/pdfbox-android-2.0.27.0.jar
ARCHIVE_DEPS=$L/commons-compress-1.28.0.jar:$L/commons-io-2.20.0.jar:$L/commons-lang3-3.18.0.jar:$L/commons-codec-1.19.0.jar:$L/xz-1.10.jar
DEPS=$DEPS:$ARCHIVE_DEPS
B=build
for j in "$AJAR" ${DEPS//:/ }; do
  [ -f "$j" ] || { echo "Missing $j; run bash setup-build.sh first" >&2; exit 1; }
done
rm -rf "$B" && mkdir -p "$B/classes" "$B/gen" "$B/libs-clean"
cp -r assets "$B/assets"
for j in ${DEPS//:/ }; do
  notice="$B/assets/third-party/$(basename "$j" .jar)"
  mkdir -p "$notice"
  entries=$(unzip -Z -1 "$j")
  while IFS= read -r entry; do
    [[ "${entry,,}" =~ (^|/)(license|licence|notice|copying)[^/]*$ ]] || continue
    [[ "$entry" != *.class ]] || continue
    name="${entry##*/}"
    [ ! -f "$notice/$name" ] || name="other_${entry//\//_}"
    unzip -p "$j" "$entry" > "$notice/$name"
  done <<< "$entries"
done

aapt2 compile --dir res -o "$B/res.zip"
aapt2 link -I "$AJAR" --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version "$TARGET_SDK" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --java "$B/gen" \
  -A "$B/assets" --auto-add-overlay -o "$B/app-unsigned.apk" "$B/res.zip"

mapfile -t sources < <(find src "$B/gen" -name '*.java' -print | LC_ALL=C sort)
"$JAVA17/javac" --release 8 -Xlint:-options -encoding UTF-8 -cp "$AJAR:$DEPS" -d "$B/classes" \
  "${sources[@]}"

# Dependencies without multi-release variants or module descriptors.
for j in ${DEPS//:/ }; do
  n=$(basename "$j")
  directory="$B/extracted/$n"
  mkdir -p "$directory"
  unzip -q "$j" -d "$directory"
  rm -rf "$directory/META-INF/versions"
  find "$directory" -name module-info.class -delete
  if [ -d "$directory/META-INF" ]; then
    find "$directory/META-INF" -maxdepth 1 -type f \( -name '*.SF' -o -name '*.RSA' -o -name '*.DSA' \) -delete
  fi
  "$JAVA17/jar" --create --file "$B/libs-clean/$n" --date=2020-01-01T00:00:00Z -C "$directory" .
done

# Keep the JVM classes available for the local Robolectric test harness.
mkdir -p $B/merged
cp -r $B/classes/. $B/merged/
for j in "$B"/libs-clean/*.jar; do unzip -qo "$j" -d "$B/merged" -x 'META-INF/*'; done
"$JAVA17/jar" --create --file "$B/app-classes.jar" --date=2020-01-01T00:00:00Z -C "$B/merged" .
mkdir -p $B/dexout
"$ANDROID_D8" --release --min-api 29 --lib "$AJAR" --output "$B/dexout" "$B/app-classes.jar"

cp $B/app-unsigned.apk $B/app-with-dex.apk
(cd $B/dexout && for d in classes*.dex; do aapt add ../app-with-dex.apk $d >/dev/null; done)
zipalign -f -p 4 $B/app-with-dex.apk $B/app-aligned.apk

sha256sum "$AJAR" ${DEPS//:/ } > "$B/dependencies.sha256"
source_commit=$(git rev-parse HEAD 2>/dev/null || printf 'unknown')
source_state=clean
if [ "$source_commit" = unknown ] || ! git diff --quiet HEAD -- src res assets AndroidManifest.xml build.sh setup-build.sh \
    || [ -n "$(git ls-files --others --exclude-standard -- src res assets AndroidManifest.xml build.sh setup-build.sh)" ]; then
  source_state=modified-or-unversioned
fi
{
  printf 'version_name=%s\nversion_code=%s\nmin_sdk=29\ntarget_sdk=%s\n' "$VERSION_NAME" "$VERSION_CODE" "$TARGET_SDK"
  printf 'compile_sdk=android-all-14-robolectric-10818077\nsource_commit=%s\nsource_state=%s\n' "$source_commit" "$source_state"
  printf 'java=%s\n' "$("$JAVA17/javac" -version 2>&1)"
  printf 'aapt2=%s\n' "$(aapt2 version)"
} > "$B/provenance.txt"
if [ "$unsigned" = true ]; then
  ls -lh "$B/app-aligned.apk"
else
  apksigner sign --ks "$FERRY_KEYSTORE" --ks-key-alias "$FERRY_KEY_ALIAS" --ks-pass env:FERRY_KS_PASS --key-pass env:FERRY_KEY_PASS \
    --out "$B/Ferry.apk" "$B/app-aligned.apk"
  apksigner verify --verbose --print-certs "$B/Ferry.apk" > "$B/signing-certificate.txt"
  printf 'apksigner=%s\n' "$(apksigner version)" >> "$B/provenance.txt"
  (cd "$B" && sha256sum Ferry.apk > Ferry.apk.sha256)
  ls -lh "$B/Ferry.apk"
fi

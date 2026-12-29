#!/bin/bash
# Manual Android build (no Gradle): aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"
JAVA17="${JAVA17:-/usr/lib/jvm/java-17-openjdk-amd64/bin}"
ANDROID_D8="${ANDROID_D8:-d8}"
L=libs
AJAR=$L/android-all-14-robolectric-10818077.jar
DEPS=$L/jsch-0.2.20.jar:$L/commons-net-3.11.1.jar:$L/bcprov-jdk18on-1.78.1.jar:$L/pdfbox-android-2.0.27.0.jar
ARCHIVE_DEPS=$L/commons-compress-1.28.0.jar:$L/commons-io-2.20.0.jar:$L/commons-lang3-3.18.0.jar:$L/commons-codec-1.19.0.jar:$L/xz-1.10.jar
DEPS=$DEPS:$ARCHIVE_DEPS
B=build
: "${FERRY_KEYSTORE:?Set FERRY_KEYSTORE to the release keystore path}"
: "${FERRY_KS_PASS:?Set FERRY_KS_PASS to the release keystore password}"
FERRY_KEY_ALIAS="${FERRY_KEY_ALIAS:-ferry}"
export FERRY_KS_PASS
export FERRY_KEY_PASS="${FERRY_KEY_PASS:-$FERRY_KS_PASS}"
[ -f "$FERRY_KEYSTORE" ] || { echo "Release keystore not found" >&2; exit 1; }
[ -f "$AJAR" ] || { echo "Run bash setup-build.sh first" >&2; exit 1; }
rm -rf $B && mkdir -p $B/classes $B/gen $B/libs-clean
cp -r assets "$B/assets"
ocr="$B/assets/manga-ocr"
notices="$B/assets/third-party/tesseract"
mkdir -p "$notices"
for file in tesseract.min.js worker.min.js; do
  tar -xOzf "$L/tesseract.js-7.0.0.tgz" "package/dist/$file" > "$ocr/$file"
  tar -xOzf "$L/tesseract.js-7.0.0.tgz" "package/dist/$file.LICENSE.txt" > "$notices/$file.LICENSE.txt"
done
tar -xOzf "$L/tesseract.js-7.0.0.tgz" package/LICENSE.md > "$notices/LICENSE-tesseract.js.md"
tar -xOzf "$L/tesseract.js-core-7.0.0.tgz" package/LICENSE > "$notices/LICENSE-core-and-models"
tar -xOzf "$L/tesseract.js-core-7.0.0.tgz" package/tesseract-core-lstm.wasm.js > "$ocr/tesseract-core-lstm.wasm.js"
for lang in kor eng; do
  tar -xOzf "$L/tesseract-$lang-1.0.0.tgz" "package/4.0.0_best_int/$lang.traineddata.gz" > "$ocr/$lang.traineddata.gz"
done
for j in ${ARCHIVE_DEPS//:/ }; do
  notice="$B/assets/third-party/$(basename "$j" .jar)"
  mkdir -p "$notice"
  if unzip -Z -1 "$j" 'META-INF/LICENSE*' >/dev/null 2>&1; then
    unzip -j -q "$j" 'META-INF/LICENSE*' -d "$notice"
  fi
  if unzip -Z -1 "$j" 'META-INF/NOTICE*' >/dev/null 2>&1; then
    unzip -j -q "$j" 'META-INF/NOTICE*' -d "$notice"
  fi
done

aapt2 compile --dir res -o $B/res.zip
aapt2 link -I $AJAR --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 34 \
  --version-code ${VERSION_CODE:-1} --version-name ${VERSION_NAME:-1.0} --java $B/gen \
  -A $B/assets --auto-add-overlay -o $B/app-unsigned.apk $B/res.zip

$JAVA17/javac --release 8 -Xlint:-options -encoding UTF-8 -cp $AJAR:$DEPS -d $B/classes \
  $(find src $B/gen -name '*.java')

# Dependencies without multi-release variants or module descriptors.
for j in ${DEPS//:/ }; do
  n=$(basename $j); mkdir -p $B/x_$n; (cd $B/x_$n && unzip -q ../../$j -x 'META-INF/versions/*' 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' 'module-info.class' || true)
  (cd $B/x_$n && jar cf ../libs-clean/$n .)
done

# Keep the JVM classes available for the local Robolectric test harness.
mkdir -p $B/merged
cp -r $B/classes/. $B/merged/
for j in $B/libs-clean/*.jar; do (cd $B/merged && unzip -qo ../../$j -x 'META-INF/*' || true); done
jar cf "$B/app-classes.jar" -C "$B/merged" .
mkdir -p $B/dexout
"$ANDROID_D8" --release --min-api 29 --lib "$AJAR" --output "$B/dexout" "$B/app-classes.jar"

cp $B/app-unsigned.apk $B/app-with-dex.apk
(cd $B/dexout && for d in classes*.dex; do aapt add ../app-with-dex.apk $d >/dev/null; done)
zipalign -f -p 4 $B/app-with-dex.apk $B/app-aligned.apk

apksigner sign --ks "$FERRY_KEYSTORE" --ks-key-alias "$FERRY_KEY_ALIAS" --ks-pass env:FERRY_KS_PASS --key-pass env:FERRY_KEY_PASS \
  --out $B/Ferry.apk $B/app-aligned.apk
apksigner verify $B/Ferry.apk && ls -la $B/Ferry.apk

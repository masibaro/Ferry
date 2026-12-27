#!/bin/bash
# Manual Android build (no Gradle): aapt2 -> javac -> dx -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"
JAVA17="${JAVA17:-/usr/lib/jvm/java-17-openjdk-amd64/bin}"
JAVA8_BIN="${JAVA8_BIN:-/usr/lib/jvm/java-8-openjdk-amd64/bin/java}"
ANDROID_BOOT_JAR="${ANDROID_BOOT_JAR:-libs/android-v52.jar}"
ANDROID_DX="${ANDROID_DX:-/usr/lib/android-sdk/build-tools/debian/dx}"
L=libs
AJAR=$L/android-all-14-robolectric-10818077.jar
DEPS=$L/jsch-0.2.20.jar:$L/commons-net-3.11.1.jar:$L/bcprov-jdk18on-1.78.1.jar:$L/pdfbox-android-2.0.27.0.jar
B=build
: "${FERRY_KEYSTORE:?Set FERRY_KEYSTORE to the release keystore path}"
: "${FERRY_KS_PASS:?Set FERRY_KS_PASS to the release keystore password}"
FERRY_KEY_ALIAS="${FERRY_KEY_ALIAS:-ferry}"
export FERRY_KS_PASS
export FERRY_KEY_PASS="${FERRY_KEY_PASS:-$FERRY_KS_PASS}"
[ -f "$FERRY_KEYSTORE" ] || { echo "Release keystore not found" >&2; exit 1; }
[ -f "$ANDROID_BOOT_JAR" ] || { echo "Run bash setup-build.sh first" >&2; exit 1; }
rm -rf $B && mkdir -p $B/classes $B/gen $B/libs-clean

aapt2 compile --dir res -o $B/res.zip
aapt2 link -I $AJAR --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 34 \
  --version-code ${VERSION_CODE:-1} --version-name ${VERSION_NAME:-1.0} --java $B/gen \
  -A assets --auto-add-overlay -o $B/app-unsigned.apk $B/res.zip

$JAVA17/javac --release 8 -Xlint:-options -encoding UTF-8 -cp $AJAR:$DEPS -d $B/classes \
  $(find src $B/gen -name '*.java')

# dependency jars without multi-release / signature entries (dx cannot read them)
for j in ${DEPS//:/ }; do
  n=$(basename $j); mkdir -p $B/x_$n; (cd $B/x_$n && unzip -q ../../$j -x 'META-INF/versions/*' 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.DSA' 'module-info.class' || true)
  (cd $B/x_$n && jar cf ../libs-clean/$n .)
done

# lambdas -> plain classes so the dex has no invoke-custom call sites
mkdir -p $B/merged $B/delambda
cp -r $B/classes/. $B/merged/
for j in $B/libs-clean/*.jar; do (cd $B/merged && unzip -qo ../../$j -x 'META-INF/*' || true); done
"$JAVA8_BIN" -Dretrolambda.inputDir=$B/merged -Dretrolambda.outputDir=$B/delambda \
  -Dretrolambda.classpath=$AJAR -Dretrolambda.defaultMethods=false -Dretrolambda.target=1.8 \
  -javaagent:$L/retrolambda-2.5.7.jar -cp "$L/retrolambda-2.5.7.jar:$B/merged:$ANDROID_BOOT_JAR" net.orfjackal.retrolambda.Main
cp -r $B/delambda/. $B/merged/
mkdir -p $B/dexout
"$ANDROID_DX" --dex --multi-dex --min-sdk-version=29 --output=$B/dexout $B/merged

cp $B/app-unsigned.apk $B/app-with-dex.apk
(cd $B/dexout && for d in classes*.dex; do aapt add ../app-with-dex.apk $d >/dev/null; done)
zipalign -f -p 4 $B/app-with-dex.apk $B/app-aligned.apk

apksigner sign --ks "$FERRY_KEYSTORE" --ks-key-alias "$FERRY_KEY_ALIAS" --ks-pass env:FERRY_KS_PASS --key-pass env:FERRY_KEY_PASS \
  --out $B/Ferry.apk $B/app-aligned.apk
apksigner verify $B/Ferry.apk && ls -la $B/Ferry.apk

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs
tmp=$(mktemp -d)
trap 'rm -f "$tmp/artifact" "$tmp/pdfbox.aar" "$tmp/android-v52.jar"; rmdir "$tmp"' EXIT

fetch() {
    local path=$1 checksum=$2 destination=$3
    if printf '%s  %s\n' "$checksum" "$destination" | sha256sum --check --status; then
        return
    fi
    curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$path" -o "$tmp/artifact"
    printf '%s  %s\n' "$checksum" "$tmp/artifact" | sha256sum --check
    mv "$tmp/artifact" "$destination"
}

fetch org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar \
    6be2218c6a53fe3c57bc22ebdc723edcb7270a8a6f187545708aa5c0ed813977 libs/android-all-14-robolectric-10818077.jar
fetch com/github/mwiede/jsch/0.2.20/jsch-0.2.20.jar \
    81a062be1c5a2eb0487a1c7151ef57716f85ff0de68a0852a4441a54b644a41e libs/jsch-0.2.20.jar
fetch commons-net/commons-net/3.11.1/commons-net-3.11.1.jar \
    3bb861274992dba5487de328303745b7085de72694b63a3300be1e057144311e libs/commons-net-3.11.1.jar
fetch org/bouncycastle/bcprov-jdk18on/1.78.1/bcprov-jdk18on-1.78.1.jar \
    add5915e6acfc6ab5836e1fd8a5e21c6488536a8c1f21f386eeb3bf280b702d7 libs/bcprov-jdk18on-1.78.1.jar
fetch net/orfjackal/retrolambda/retrolambda/2.5.7/retrolambda-2.5.7.jar \
    590ad5ddefd57f47245f5470d24431b5bf2384086f8966c17545289efbe6b12e libs/retrolambda-2.5.7.jar
fetch com/tom-roush/pdfbox-android/2.0.27.0/pdfbox-android-2.0.27.0.aar \
    30277f879cfd571db2a137582c95516a0d4ea6778e945519bc58ca93d57d88c7 "$tmp/pdfbox.aar"
unzip -p "$tmp/pdfbox.aar" classes.jar > libs/pdfbox-android-2.0.27.0.jar
unzip -oq "$tmp/pdfbox.aar" 'assets/*'

# Retrolambda only reads these stub headers for type resolution; this JAR isn't packaged.
python3 - "$tmp/android-v52.jar" <<'PY'
import sys
from zipfile import ZIP_DEFLATED, ZipFile

with ZipFile("libs/android-all-14-robolectric-10818077.jar") as source:
    with ZipFile(sys.argv[1], "w", compression=ZIP_DEFLATED) as target:
        for name in source.namelist():
            if name.endswith(".class"):
                data = source.read(name)
                if int.from_bytes(data[6:8], "big") > 52:
                    data = data[:6] + b"\x00\x34" + data[8:]
                target.writestr(name, data)
PY
mv "$tmp/android-v52.jar" libs/android-v52.jar

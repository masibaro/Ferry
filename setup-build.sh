#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs
tmp=$(mktemp -d)
trap 'rm -f "$tmp/artifact" "$tmp/pdfbox.aar"; rmdir "$tmp"' EXIT

fetch_url() {
    local path=$1 checksum=$2 destination=$3
    if printf '%s  %s\n' "$checksum" "$destination" | sha256sum --check --status; then
        return
    fi
    curl -fsSL --retry 2 "$path" -o "$tmp/artifact"
    printf '%s  %s\n' "$checksum" "$tmp/artifact" | sha256sum --check
    mv "$tmp/artifact" "$destination"
}

fetch() {
    fetch_url "https://repo.maven.apache.org/maven2/$1" "$2" "$3"
}

fetch org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar \
    6be2218c6a53fe3c57bc22ebdc723edcb7270a8a6f187545708aa5c0ed813977 libs/android-all-14-robolectric-10818077.jar
fetch com/github/mwiede/jsch/0.2.20/jsch-0.2.20.jar \
    81a062be1c5a2eb0487a1c7151ef57716f85ff0de68a0852a4441a54b644a41e libs/jsch-0.2.20.jar
fetch commons-net/commons-net/3.11.1/commons-net-3.11.1.jar \
    3bb861274992dba5487de328303745b7085de72694b63a3300be1e057144311e libs/commons-net-3.11.1.jar
fetch org/bouncycastle/bcprov-jdk18on/1.78.1/bcprov-jdk18on-1.78.1.jar \
    add5915e6acfc6ab5836e1fd8a5e21c6488536a8c1f21f386eeb3bf280b702d7 libs/bcprov-jdk18on-1.78.1.jar
fetch org/apache/commons/commons-compress/1.28.0/commons-compress-1.28.0.jar \
    e1522945218456f3649a39bc4afd70ce4bd466221519dba7d378f2141a4642ca libs/commons-compress-1.28.0.jar
fetch commons-io/commons-io/2.20.0/commons-io-2.20.0.jar \
    df90bba0fe3cb586b7f164e78fe8f8f4da3f2dd5c27fa645f888100ccc25dd72 libs/commons-io-2.20.0.jar
fetch org/apache/commons/commons-lang3/3.18.0/commons-lang3-3.18.0.jar \
    4eeeae8d20c078abb64b015ec158add383ac581571cddc45c68f0c9ae0230720 libs/commons-lang3-3.18.0.jar
fetch commons-codec/commons-codec/1.19.0/commons-codec-1.19.0.jar \
    5c3881e4f556855e9c532927ee0c9dfde94cc66760d5805c031a59887070af5f libs/commons-codec-1.19.0.jar
fetch org/tukaani/xz/1.10/xz-1.10.jar \
    95c63c1a55b22dd6453890a419cc1a640f790bbf7d8ae82db1e30aefefb08888 libs/xz-1.10.jar
fetch com/tom-roush/pdfbox-android/2.0.27.0/pdfbox-android-2.0.27.0.aar \
    30277f879cfd571db2a137582c95516a0d4ea6778e945519bc58ca93d57d88c7 "$tmp/pdfbox.aar"
unzip -p "$tmp/pdfbox.aar" classes.jar > libs/pdfbox-android-2.0.27.0.jar
unzip -oq "$tmp/pdfbox.aar" 'assets/*'

fetch_url https://registry.npmjs.org/tesseract.js/-/tesseract.js-7.0.0.tgz \
    9a93bf51c3387f945d10a24bf8b3a4bf2e45c7c7161b8242aafbaf9d3c4b606a libs/tesseract.js-7.0.0.tgz
fetch_url https://registry.npmjs.org/tesseract.js-core/-/tesseract.js-core-7.0.0.tgz \
    ba584355515eaff877552022853c0e71f2cb70466e759d1d6940484929718ee0 libs/tesseract.js-core-7.0.0.tgz
fetch_url https://registry.npmjs.org/@tesseract.js-data/kor/-/kor-1.0.0.tgz \
    406e73a4438bd304e6219d28ed6805388a6f504c41f73daed412311055440317 libs/tesseract-kor-1.0.0.tgz
fetch_url https://registry.npmjs.org/@tesseract.js-data/eng/-/eng-1.0.0.tgz \
    c9bddf2e2f0a214ac7918f3f4a3caf45e09ce8674fe26662ae7787ac8927f7bb libs/tesseract-eng-1.0.0.tgz

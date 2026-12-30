#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs
download_dir="libs/.setup-download-$$"
mkdir "$download_dir"
trap 'rm -rf "$download_dir"' EXIT

fetch() {
    local path=$1 checksum=$2 destination=$3
    if [ -f "$destination" ] && printf '%s  %s\n' "$checksum" "$destination" | sha256sum --check --status; then
        return
    fi
    curl --proto '=https' --tlsv1.2 -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$path" -o "$download_dir/artifact"
    printf '%s  %s\n' "$checksum" "$download_dir/artifact" | sha256sum --check
    mv "$download_dir/artifact" "$destination"
}

fetch org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar \
    6be2218c6a53fe3c57bc22ebdc723edcb7270a8a6f187545708aa5c0ed813977 libs/android-all-14-robolectric-10818077.jar
fetch com/github/mwiede/jsch/0.2.20/jsch-0.2.20.jar \
    81a062be1c5a2eb0487a1c7151ef57716f85ff0de68a0852a4441a54b644a41e libs/jsch-0.2.20.jar
fetch commons-net/commons-net/3.11.1/commons-net-3.11.1.jar \
    3bb861274992dba5487de328303745b7085de72694b63a3300be1e057144311e libs/commons-net-3.11.1.jar
fetch org/bouncycastle/bcprov-jdk18on/1.87/bcprov-jdk18on-1.87.jar \
    12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa libs/bcprov-jdk18on-1.87.jar
fetch org/bouncycastle/bcpkix-jdk18on/1.87/bcpkix-jdk18on-1.87.jar \
    a44be2660d72ed88673372b8cc2d53a25a5aaf27122fb803ed93f07147536aa1 libs/bcpkix-jdk18on-1.87.jar
fetch org/bouncycastle/bcutil-jdk18on/1.87/bcutil-jdk18on-1.87.jar \
    af46dd381553fdc466cd0c18f8bf2144c7dbcb7337eee3e16cab15e96613ddf0 libs/bcutil-jdk18on-1.87.jar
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
    30277f879cfd571db2a137582c95516a0d4ea6778e945519bc58ca93d57d88c7 "$download_dir/pdfbox.aar"
unzip -p "$download_dir/pdfbox.aar" classes.jar > "$download_dir/pdfbox.jar"
mv "$download_dir/pdfbox.jar" libs/pdfbox-android-2.0.27.0.jar
unzip -oq "$download_dir/pdfbox.aar" 'assets/*'


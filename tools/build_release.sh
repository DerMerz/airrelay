#!/bin/bash
# Store build: signed with the upload key, checked before it is handed out.
#
#   tools/build_release.sh [amazon|play]     (default: amazon)
#
# play: builds the release APK and AAB of the Play flavour. The upload key comes from the
# environment only (AIRRELAY_UPLOAD_KEYSTORE, AIRRELAY_UPLOAD_KEYSTORE_PASSWORD,
# AIRRELAY_UPLOAD_KEY_ALIAS, AIRRELAY_UPLOAD_KEY_PASSWORD); a missing value stops the build.
# Fails if either file is signed with the Android debug certificate or anything but the upload key.
# tools/test_build_release.sh checks the failure paths without running Gradle.
#
# amazon:
# Reads the keystore password from the macOS keychain (service airrelay-upload-keystore,
# account kevin). Fails if the upload key is missing instead of falling back to the debug
# key, if the APK is signed with anything else, if a test file for the App Tester ended up
# inside, if Amazon's public key (AppstoreAuthenticationKey.pem) is missing, if the playfair
# helper program is not in the APK for both ABIs, or if the source is not a clean commit
# tagged v<versionName> (the GPL source of a store version is exactly that tag).
set -euo pipefail
cd "$(dirname "$0")/.."

STORE="${1:-amazon}"
if [ "$STORE" != amazon ] && [ "$STORE" != play ]; then
    echo "usage: $0 [amazon|play]" >&2
    exit 2
fi

VERSION_NAME="$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' receiver/build.gradle.kts)"
if [ "${AIRRELAY_ALLOW_UNTAGGED:-0}" != 1 ]; then
    if ! git diff --quiet HEAD -- . ':!receiver/src/main/cpp/third_party'; then
        echo "FAIL: uncommitted changes; a store build comes from a clean, tagged commit" >&2
        exit 1
    fi
    if [ "$(git tag --points-at HEAD | grep -x "v$VERSION_NAME" || true)" != "v$VERSION_NAME" ]; then
        echo "FAIL: HEAD is not tagged v$VERSION_NAME (git tag v$VERSION_NAME && git push origin v$VERSION_NAME)" >&2
        exit 1
    fi
fi

: "${JAVA_HOME:=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
: "${ANDROID_HOME:=/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"

# SHA-256 of the upload certificate (keytool -list -v, apksigner --print-certs)
UPLOAD_CERT_SHA256="9b305bbdfdaba06171cdfb7c8082ff14cfac50a9598f42bd4ea621dec7e449c8"

# Listings are read into a variable before grep looks at them: with pipefail, "unzip | grep -q"
# fails whenever grep stops reading before unzip is done (SIGPIPE), which turned a present file
# into "missing" and an unwanted file into "absent" (30.11.2026).
check_native_libs() {
    local apk="$1" abi listing manifest
    listing="$(unzip -l "$apk")"
    for abi in armeabi-v7a arm64-v8a; do
        if ! grep -q "lib/$abi/libairrelay_playfair.so" <<<"$listing"; then
            echo "FAIL: playfair helper missing for $abi (mirroring would fail at SETUP)" >&2
            exit 1
        fi
    done
    manifest="$("$ANDROID_HOME/build-tools/36.0.0/aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
    if grep -q 'extractNativeLibs.*=false' <<<"$manifest"; then
        echo "FAIL: extractNativeLibs is false, the helper could not be started" >&2
        exit 1
    fi
}

build_play() {
    local var missing=0
    for var in AIRRELAY_UPLOAD_KEYSTORE AIRRELAY_UPLOAD_KEYSTORE_PASSWORD AIRRELAY_UPLOAD_KEY_ALIAS AIRRELAY_UPLOAD_KEY_PASSWORD; do
        if [ -z "${!var:-}" ]; then
            echo "FAIL: $var is not set; a Play build is signed with the upload key only, never the debug key" >&2
            missing=1
        fi
    done
    if [ "$missing" = 1 ]; then
        exit 1
    fi
    if [ ! -f "$AIRRELAY_UPLOAD_KEYSTORE" ]; then
        echo "FAIL: keystore $AIRRELAY_UPLOAD_KEYSTORE does not exist" >&2
        exit 1
    fi
    export AIRRELAY_UPLOAD_KEYSTORE AIRRELAY_UPLOAD_KEYSTORE_PASSWORD AIRRELAY_UPLOAD_KEY_ALIAS AIRRELAY_UPLOAD_KEY_PASSWORD
    export AIRRELAY_REQUIRE_UPLOAD_KEY=1

    local gradlew="${AIRRELAY_GRADLEW:-./gradlew}"
    local expected="${AIRRELAY_UPLOAD_CERT_SHA256:-$UPLOAD_CERT_SHA256}"
    local apk=receiver/build/outputs/apk/play/release/receiver-play-release.apk
    local aab=receiver/build/outputs/bundle/playRelease/receiver-play-release.aab

    "$gradlew" :receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain

    local certs
    certs="$("$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs "$apk")"
    if grep -q "CN=Android Debug" <<<"$certs"; then
        echo "FAIL: $apk is signed with the Android debug certificate" >&2
        exit 1
    fi
    if ! grep -q "certificate SHA-256 digest: $expected" <<<"$certs"; then
        echo "FAIL: $apk is not signed with the upload key" >&2
        echo "$certs" >&2
        exit 1
    fi

    local jar
    jar="$("$JAVA_HOME/bin/jarsigner" -verify -verbose -certs "$aab")"
    if grep -q "CN=Android Debug" <<<"$jar"; then
        echo "FAIL: $aab is signed with the Android debug certificate" >&2
        exit 1
    fi
    if ! grep -q "jar verified" <<<"$jar"; then
        echo "FAIL: $aab has no valid signature" >&2
        exit 1
    fi
    # the bundle is what goes to Play: its certificate must be the upload key, not just "not debug"
    local aabcert
    aabcert="$("$JAVA_HOME/bin/keytool" -printcert -jarfile "$aab" | tr -d ':' | tr '[:upper:]' '[:lower:]')"
    if ! grep -q "sha256 $expected" <<<"$aabcert"; then
        echo "FAIL: $aab is not signed with the upload key" >&2
        exit 1
    fi

    check_native_libs "$apk"

    ls -l "$apk" "$aab"
    echo "OK: Play APK and AAB signed with the upload key ($expected)"
    "$gradlew" --stop >/dev/null
}

if [ "$STORE" = play ]; then
    build_play
    exit 0
fi

# Amazon's public key: dropped into ../store/amazon/ from the developer console, taken over
# into the app's assets here (it is public, it belongs into the repository)
PEM_SRC="${AIRRELAY_PEM_SRC:-../store/amazon/AppstoreAuthenticationKey.pem}"
PEM_DST=receiver/src/amazon/assets/AppstoreAuthenticationKey.pem
if [ -f "$PEM_SRC" ] && ! cmp -s "$PEM_SRC" "$PEM_DST"; then
    mkdir -p "$(dirname "$PEM_DST")"
    cp "$PEM_SRC" "$PEM_DST"
    echo "taken over: $PEM_SRC -> $PEM_DST (commit it)"
fi
if [ ! -f "$PEM_DST" ] && [ "${AIRRELAY_ALLOW_MISSING_PEM:-0}" != 1 ]; then
    echo "FAIL: $PEM_DST is missing. Put the key from the Amazon console into $PEM_SRC." >&2
    echo "      (Test build without it: AIRRELAY_ALLOW_MISSING_PEM=1 $0)" >&2
    exit 1
fi

AIRRELAY_UPLOAD_KEYSTORE_PASSWORD="$(security find-generic-password -s airrelay-upload-keystore -a kevin -w)"
export AIRRELAY_UPLOAD_KEYSTORE_PASSWORD
export AIRRELAY_REQUIRE_UPLOAD_KEY=1

./gradlew :receiver:assembleAmazonRelease --console=plain

APK=receiver/build/outputs/apk/amazon/release/receiver-amazon-release.apk
APKSIGNER="$ANDROID_HOME/build-tools/36.0.0/apksigner"

certs="$("$APKSIGNER" verify --print-certs "$APK")"
if ! grep -q "certificate SHA-256 digest: $UPLOAD_CERT_SHA256" <<<"$certs"; then
    echo "FAIL: $APK is not signed with the upload key" >&2
    echo "$certs" >&2
    exit 1
fi
listing="$(unzip -l "$APK")"
if grep -qi "sdktester" <<<"$listing"; then
    echo "FAIL: an App Tester file is inside the release APK" >&2
    exit 1
fi
if ! grep -q "assets/AppstoreAuthenticationKey.pem" <<<"$listing"; then
    if [ "${AIRRELAY_ALLOW_MISSING_PEM:-0}" = 1 ]; then
        echo "WARNING: no AppstoreAuthenticationKey.pem in the APK. Test build only, not for the store." >&2
    else
        echo "FAIL: AppstoreAuthenticationKey.pem is not inside $APK" >&2
        exit 1
    fi
fi

check_native_libs "$APK"

ls -l "$APK"
echo "OK: signed with the upload key ($UPLOAD_CERT_SHA256)"
./gradlew --stop >/dev/null

#!/bin/bash
# Failure paths of tools/build_release.sh play, without Gradle, network or a real key:
# Gradle, apksigner and jarsigner are replaced by stand-ins in a temporary directory.
#
#   tools/test_build_release.sh
set -euo pipefail
cd "$(dirname "$0")/.."

SCRATCH="$(mktemp -d)"
trap 'rm -rf "$SCRATCH"' EXIT

UPLOAD_SHA="9b305bbdfdaba06171cdfb7c8082ff14cfac50a9598f42bd4ea621dec7e449c8"
GOOD_APK="Signer #1 certificate DN: CN=AirRelay Upload\nSigner #1 certificate SHA-256 digest: $UPLOAD_SHA"
DEBUG_APK="Signer #1 certificate DN: C=US, O=Android, CN=Android Debug\nSigner #1 certificate SHA-256 digest: $UPLOAD_SHA"
GOOD_AAB="X.509, CN=AirRelay Upload\njar verified."
DEBUG_AAB="X.509, CN=Android Debug, O=Android, C=US\njar verified."

failures=0

stub() {
    local path="$1" output="$2"
    mkdir -p "$(dirname "$path")"
    printf '#!/bin/bash\nprintf "%%b\\n" "%s"\n' "$output" > "$path"
    chmod +x "$path"
}

setup() {
    rm -rf "$SCRATCH/fake"
    mkdir -p "$SCRATCH/fake"
    printf '#!/bin/bash\necho "$*" >> "%s"\n' "$SCRATCH/fake/gradle.log" > "$SCRATCH/fake/gradlew"
    chmod +x "$SCRATCH/fake/gradlew"
    touch "$SCRATCH/fake/upload.jks"
    stub "$SCRATCH/fake/sdk/build-tools/36.0.0/apksigner" "$1"
    stub "$SCRATCH/fake/jdk/bin/jarsigner" "$2"
}

run_play() {
    env -u AIRRELAY_UPLOAD_KEYSTORE -u AIRRELAY_UPLOAD_KEYSTORE_PASSWORD -u AIRRELAY_UPLOAD_KEY_ALIAS \
        -u AIRRELAY_UPLOAD_KEY_PASSWORD -u AIRRELAY_UPLOAD_CERT_SHA256 \
        AIRRELAY_ALLOW_UNTAGGED=1 \
        AIRRELAY_GRADLEW="$SCRATCH/fake/gradlew" \
        ANDROID_HOME="$SCRATCH/fake/sdk" \
        JAVA_HOME="$SCRATCH/fake/jdk" \
        "$@" bash tools/build_release.sh play > "$SCRATCH/out.txt" 2>&1
}

all_keys() {
    echo AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/fake/upload.jks" AIRRELAY_UPLOAD_KEYSTORE_PASSWORD=pw \
        AIRRELAY_UPLOAD_KEY_ALIAS=airrelay AIRRELAY_UPLOAD_KEY_PASSWORD=pw
}

expect_fail() {
    local name="$1" message="$2" gradle_ran="$3"
    shift 3
    local rc=0
    run_play "$@" || rc=$?
    if [ "$rc" = 0 ]; then
        echo "FAIL $name: exit code 0" >&2
        failures=$((failures + 1))
        return
    fi
    if ! grep -q "$message" "$SCRATCH/out.txt"; then
        echo "FAIL $name: message '$message' missing:" >&2
        cat "$SCRATCH/out.txt" >&2
        failures=$((failures + 1))
        return
    fi
    if [ "$gradle_ran" = no ] && [ -e "$SCRATCH/fake/gradle.log" ]; then
        echo "FAIL $name: Gradle ran although the build had to stop before it" >&2
        failures=$((failures + 1))
        return
    fi
    echo "ok   $name"
}

rc=0
bash tools/build_release.sh google > "$SCRATCH/out.txt" 2>&1 || rc=$?
if [ "$rc" = 2 ]; then
    echo "ok   unknown store is refused"
else
    echo "FAIL unknown store is refused: exit code $rc" >&2
    failures=$((failures + 1))
fi

for missing in AIRRELAY_UPLOAD_KEYSTORE AIRRELAY_UPLOAD_KEYSTORE_PASSWORD AIRRELAY_UPLOAD_KEY_ALIAS AIRRELAY_UPLOAD_KEY_PASSWORD; do
    setup "$GOOD_APK" "$GOOD_AAB"
    # shellcheck disable=SC2046
    keys=$(all_keys | tr ' ' '\n' | grep -v "^$missing=" | tr '\n' ' ')
    # shellcheck disable=SC2086
    expect_fail "missing $missing" "$missing is not set" no $keys
done

setup "$GOOD_APK" "$GOOD_AAB"
# shellcheck disable=SC2086
expect_fail "empty password" "AIRRELAY_UPLOAD_KEYSTORE_PASSWORD is not set" no $(all_keys) AIRRELAY_UPLOAD_KEYSTORE_PASSWORD=

setup "$GOOD_APK" "$GOOD_AAB"
# shellcheck disable=SC2086
expect_fail "keystore file missing" "does not exist" no $(all_keys) AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/none.jks"

setup "$DEBUG_APK" "$GOOD_AAB"
# shellcheck disable=SC2086
expect_fail "APK with debug certificate" "apk is signed with the Android debug certificate" yes $(all_keys)

setup "Signer #1 certificate DN: CN=Someone Else\nSigner #1 certificate SHA-256 digest: 00" "$GOOD_AAB"
# shellcheck disable=SC2086
expect_fail "APK with a foreign key" "is not signed with the upload key" yes $(all_keys)

setup "$GOOD_APK" "$DEBUG_AAB"
# shellcheck disable=SC2086
expect_fail "AAB with debug certificate" "aab is signed with the Android debug certificate" yes $(all_keys)

setup "$GOOD_APK" "jar is unsigned."
# shellcheck disable=SC2086
expect_fail "unsigned AAB" "has no valid signature" yes $(all_keys)

if [ "$failures" != 0 ]; then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "all checks passed"

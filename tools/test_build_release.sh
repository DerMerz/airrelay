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
# keytool -printcert prints the fingerprint upper case with colons
UPLOAD_FP="$(sed 's/../&:/g; s/:$//' <<<"$UPLOAD_SHA" | tr '[:lower:]' '[:upper:]')"
GOOD_KEYTOOL="Owner: CN=AirRelay Upload\nCertificate fingerprints:\n\t SHA1: 00:11\n\t SHA256: $UPLOAD_FP"
FOREIGN_KEYTOOL="Owner: CN=Someone Else\nCertificate fingerprints:\n\t SHA256: 00:11:22"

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
    stub "$SCRATCH/fake/jdk/bin/keytool" "${3:-$GOOD_KEYTOOL}"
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

setup "$GOOD_APK" "X.509, CN=Someone Else\njar verified." "$FOREIGN_KEYTOOL"
# shellcheck disable=SC2086
expect_fail "AAB with a foreign key" "aab is not signed with the upload key" yes $(all_keys)

# Positive control: with everything in order the Play path ends with 0, builds APK and bundle and
# forbids the debug fallback. Without it the failure cases above could pass for a script that
# always fails. unzip, ls and aapt2 are stand-ins too, the real build outputs are never read.
setup "$GOOD_APK" "$GOOD_AAB"
printf '#!/bin/bash\necho "$* REQUIRE=${AIRRELAY_REQUIRE_UPLOAD_KEY:-}" >> "%s"\n' "$SCRATCH/fake/gradle.log" > "$SCRATCH/fake/gradlew"
mkdir -p "$SCRATCH/fake/bin"
# a real APK listing goes on long after the line grep looks for: grep -q stops reading, unzip dies of
# SIGPIPE, and under pipefail a pipe straight into grep -q reads as "missing" (20:00, 30.11.2026)
printf '#!/bin/bash\necho "lib/armeabi-v7a/libairrelay_playfair.so"\necho "lib/arm64-v8a/libairrelay_playfair.so"\nfor i in $(seq 1 20000); do echo "  1234  01-01-1981 01:01   res/drawable/filler_$i.png"; done\n' > "$SCRATCH/fake/bin/unzip"
chmod +x "$SCRATCH/fake/bin/unzip"
stub "$SCRATCH/fake/bin/ls" "(listing)"
stub "$SCRATCH/fake/sdk/build-tools/36.0.0/aapt2" "A: android:extractNativeLibs=(type 0x12)0xffffffff"
rc=0
# shellcheck disable=SC2046
run_play PATH="$SCRATCH/fake/bin:$PATH" $(all_keys) || rc=$?
if [ "$rc" = 0 ] && grep -q "OK: Play APK and AAB signed with the upload key" "$SCRATCH/out.txt" \
    && grep -q "^:receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1$" "$SCRATCH/fake/gradle.log"; then
    echo "ok   everything in order: APK and bundle built without debug fallback"
else
    echo "FAIL everything in order: exit code $rc" >&2
    cat "$SCRATCH/out.txt" "$SCRATCH/fake/gradle.log" >&2
    failures=$((failures + 1))
fi

if [ "$failures" != 0 ]; then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "all checks passed"

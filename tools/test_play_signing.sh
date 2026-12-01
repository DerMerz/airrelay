#!/bin/bash
# A Play release is never signed with the debug key: receiver/build.gradle.kts stops the build as
# soon as a Play release APK or bundle is to be packaged without the upload key. This checks the
# real Gradle build both ways, as a dry run (-m: the task graph is built, nothing is compiled):
#   Play release without a key       -> stops, with the reason
#   Amazon release without a key     -> goes on (debug fallback for measurements on a stick)
#   Play debug without a key         -> goes on
#   Play release with a key          -> goes on (a throwaway keystore made here, never kept)
#
#   tools/test_play_signing.sh        (heavy: Gradle; run through ~/Company/tools/heavy.sh)
set -euo pipefail
cd "$(dirname "$0")/.."

SCRATCH="$(mktemp -d)"
trap 'rm -rf "$SCRATCH"' EXIT

failures=0
checks=0
pass() { checks=$((checks + 1)); echo "ok   $1"; }
fail() { checks=$((checks + 1)); failures=$((failures + 1)); echo "FAIL $1"; }

# no key from the caller's environment; a store file that does not exist beats the default path
# under ~/Keys and any storeFile in local.properties
nokey=(env -u AIRRELAY_UPLOAD_KEYSTORE_PASSWORD -u AIRRELAY_UPLOAD_KEY_PASSWORD -u AIRRELAY_UPLOAD_KEY_ALIAS
       -u AIRRELAY_REQUIRE_UPLOAD_KEY AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/none.jks")

run() { # name, expected rc (0 or "fail"), grep text or "", command...
    local name=$1 want=$2 text=$3; shift 3
    local out rc=0
    out=$("$@" 2>&1) || rc=$?
    if [ "$want" = 0 ] && [ $rc -ne 0 ]; then
        fail "$name (rc $rc, expected 0)"; printf '%s\n' "$out" | tail -15; return
    fi
    if [ "$want" = fail ] && [ $rc -eq 0 ]; then
        fail "$name (rc 0, expected a stop)"; return
    fi
    if [ -n "$text" ] && ! grep -qF -- "$text" <<<"$out"; then
        fail "$name (text missing: $text)"; printf '%s\n' "$out" | tail -15; return
    fi
    pass "$name (rc $rc)"
}

REASON="Play release without the upload key"
G=(./gradlew -m --console=plain -q)

run "play release apk without key stops"    fail "$REASON" "${nokey[@]}" "${G[@]}" :receiver:assemblePlayRelease
run "play release bundle without key stops" fail "$REASON" "${nokey[@]}" "${G[@]}" :receiver:bundlePlayRelease
run "both releases without key stop"        fail "$REASON" "${nokey[@]}" "${G[@]}" :receiver:assembleRelease
run "password without keystore file stops"  fail "$REASON" "${nokey[@]}" AIRRELAY_UPLOAD_KEYSTORE_PASSWORD=x "${G[@]}" :receiver:bundlePlayRelease
run "amazon release without key goes on"    0    ""        "${nokey[@]}" "${G[@]}" :receiver:assembleAmazonRelease
run "play debug without key goes on"        0    ""        "${nokey[@]}" "${G[@]}" :receiver:assemblePlayDebug

# a throwaway upload key: PKCS12, alias airrelay as the build expects, deleted with $SCRATCH
PW="throwaway-$RANDOM$RANDOM"
keytool -genkeypair -keystore "$SCRATCH/upload.jks" -storetype PKCS12 -storepass "$PW" -alias airrelay \
    -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Throwaway Test Key" >/dev/null 2>&1
run "keystore file without password stops"  fail "$REASON" env -u AIRRELAY_UPLOAD_KEYSTORE_PASSWORD -u AIRRELAY_REQUIRE_UPLOAD_KEY \
    AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/upload.jks" "${G[@]}" :receiver:bundlePlayRelease
run "play release with key goes on"         0    ""        env -u AIRRELAY_REQUIRE_UPLOAD_KEY AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/upload.jks" \
    AIRRELAY_UPLOAD_KEYSTORE_PASSWORD="$PW" "${G[@]}" :receiver:assemblePlayRelease :receiver:bundlePlayRelease

echo "checks $checks, failures $failures"
[ $failures -eq 0 ] && [ $checks -eq 8 ]

#!/bin/bash
# Refusals of tools/build_release.sh (both stores), without Gradle, network or a real key.
# Every case runs a copy of the script in a throwaway git repository with its own bare origin,
# so the source checks (clean tree, tag v<versionName>, tag public on origin) are real git.
# Gradle, apksigner, jarsigner, keytool, aapt2, unzip, ls and the keychain are stand-ins.
#
#   tools/test_build_release.sh
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"

SCRATCH="$(mktemp -d)"
trap 'rm -rf "$SCRATCH"' EXIT

# git in the throwaway repositories must not see the developer's own configuration or hooks
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid

REPO="$SCRATCH/repo"
ORIGIN="$SCRATCH/origin.git"
FAKE="$SCRATCH/fake"

UPLOAD_SHA="9b305bbdfdaba06171cdfb7c8082ff14cfac50a9598f42bd4ea621dec7e449c8"
FOREIGN_SHA="00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
GOOD_APK="Signer #1 certificate DN: CN=AirRelay Upload\nSigner #1 certificate SHA-256 digest: $UPLOAD_SHA"
DEBUG_APK="Signer #1 certificate DN: C=US, O=Android, CN=Android Debug\nSigner #1 certificate SHA-256 digest: $UPLOAD_SHA"
FOREIGN_APK="Signer #1 certificate DN: CN=Someone Else\nSigner #1 certificate SHA-256 digest: $FOREIGN_SHA"
GOOD_AAB="X.509, CN=AirRelay Upload\njar verified."
DEBUG_AAB="X.509, CN=Android Debug, O=Android, C=US\njar verified."
FOREIGN_AAB="X.509, CN=Someone Else\njar verified."
# keytool -printcert prints the fingerprint upper case with colons
fingerprint() { sed 's/../&:/g; s/:$//' <<<"$1" | tr '[:lower:]' '[:upper:]'; }
GOOD_KEYTOOL="Owner: CN=AirRelay Upload\nCertificate fingerprints:\n\t SHA1: 00:11\n\t SHA256: $(fingerprint "$UPLOAD_SHA")"
FOREIGN_KEYTOOL="Owner: CN=Someone Else\nCertificate fingerprints:\n\t SHA256: $(fingerprint "$FOREIGN_SHA")"
BOTH_HELPERS="lib/armeabi-v7a/libairrelay_playfair.so\nlib/arm64-v8a/libairrelay_playfair.so"

failures=0

# A stand-in for UxPlay: commit 1 on main is what the release records, commit 2 on "later" is a
# newer one. The patch rewrites lib/raop.c, like the build's own patches do before a native build.
SUB=receiver/src/main/cpp/third_party/UxPlay
SUBSRC="$SCRATCH/uxplay-src"
git init -q -b main "$SUBSRC"
mkdir -p "$SUBSRC/lib"
echo "int raop = 1;" > "$SUBSRC/lib/raop.c"
echo "UxPlay" > "$SUBSRC/README.md"
git -C "$SUBSRC" add -A
git -C "$SUBSRC" commit -q -m "uxplay 1"
SUB_RECORDED="$(git -C "$SUBSRC" rev-parse HEAD)"
git -C "$SUBSRC" checkout -q -b later
echo "int raop = 3;" > "$SUBSRC/lib/raop.c"
git -C "$SUBSRC" commit -q -am "uxplay 2"
SUB_OTHER="$(git -C "$SUBSRC" rev-parse HEAD)"
git -C "$SUBSRC" checkout -q main
PATCHED_RAOP="int raop = 2;"

# A second submodule without patches of the build (like libplist, oboe or openssl-cmake): the
# check must hold for every submodule the tag records, not only for the one that is patched. Its
# path sorts after UxPlay, so a check that stops at or only looks at UxPlay misses it (C3, 01.12.2026).
SUB2=receiver/src/main/cpp/third_party/libplist
SUB2SRC="$SCRATCH/libplist-src"
git init -q -b main "$SUB2SRC"
mkdir -p "$SUB2SRC/src"
echo "int plist = 1;" > "$SUB2SRC/src/plist.c"
git -C "$SUB2SRC" add -A
git -C "$SUB2SRC" commit -q -m "libplist 1"
SUB2_RECORDED="$(git -C "$SUB2SRC" rev-parse HEAD)"
git -C "$SUB2SRC" checkout -q -b later
echo "int plist = 2;" > "$SUB2SRC/src/plist.c"
git -C "$SUB2SRC" commit -q -am "libplist 2"
SUB2_OTHER="$(git -C "$SUB2SRC" rev-parse HEAD)"
git -C "$SUB2SRC" checkout -q main

stub() {
    local path="$1" output="$2" rc="${3:-0}"
    mkdir -p "$(dirname "$path")"
    printf '#!/bin/bash\nprintf "%%b\\n" "%s"\nexit %s\n' "$output" "$rc" > "$path"
    chmod +x "$path"
}

# A clean commit tagged v0.1.5, tag and branch pushed to origin, UxPlay and libplist as initialised
# submodules at their recorded commits. Gradle is a stand-in that only writes down how it was called
# (outside the repository, so the tree stays clean).
make_repo() {
    rm -rf "$REPO" "$ORIGIN" "$SCRATCH/store" "$FAKE/gradle.log"
    git init -q --bare "$ORIGIN"
    mkdir -p "$REPO/tools" "$REPO/receiver/src/amazon/assets"
    cp "$ROOT/tools/build_release.sh" "$REPO/tools/"
    printf 'android {\n    defaultConfig {\n        versionName = "0.1.5"\n    }\n}\n' > "$REPO/receiver/build.gradle.kts"
    echo "-----BEGIN PUBLIC KEY----- test" > "$REPO/receiver/src/amazon/assets/AppstoreAuthenticationKey.pem"
    printf '#!/bin/bash\necho "$* REQUIRE=${AIRRELAY_REQUIRE_UPLOAD_KEY:-} PW=${AIRRELAY_UPLOAD_KEYSTORE_PASSWORD:+set}" >> "%s"\n' \
        "$FAKE/gradle.log" > "$REPO/gradlew"
    chmod +x "$REPO/gradlew"
    printf 'build/\n' > "$REPO/.gitignore"
    mkdir -p "$REPO/receiver/src/main/cpp/patches/UxPlay"
    printf 'diff --git a/lib/raop.c b/lib/raop.c\n--- a/lib/raop.c\n+++ b/lib/raop.c\n@@ -1 +1 @@\n-int raop = 1;\n+%s\n' \
        "$PATCHED_RAOP" > "$REPO/receiver/src/main/cpp/patches/UxPlay/0001-test.patch"
    git -C "$REPO" init -q
    git -C "$REPO" -c protocol.file.allow=always submodule add -q "$SUBSRC" "$SUB"
    git -C "$REPO" -c protocol.file.allow=always submodule add -q "$SUB2SRC" "$SUB2"
    git -C "$REPO" add -A
    git -C "$REPO" commit -q -m "release 0.1.5"
    git -C "$REPO" tag v0.1.5
    git -C "$REPO" remote add origin "$ORIGIN"
    git -C "$REPO" push -q origin HEAD:refs/heads/main refs/tags/v0.1.5
}

# apksigner, jarsigner, keytool output; unzip lists $4 first and then 20000 more lines, like a
# real APK (grep -q stops reading early: a pipe straight into it reads as "missing" under
# pipefail, 30.11.2026); the keychain answers $5.
setup() {
    rm -rf "$FAKE"
    mkdir -p "$FAKE/bin"
    touch "$SCRATCH/upload.jks"
    stub "$FAKE/sdk/build-tools/36.0.0/apksigner" "$1"
    stub "$FAKE/jdk/bin/jarsigner" "${2:-$GOOD_AAB}"
    stub "$FAKE/jdk/bin/keytool" "${3:-$GOOD_KEYTOOL}"
    stub "$FAKE/sdk/build-tools/36.0.0/aapt2" "A: android:extractNativeLibs=(type 0x12)0xffffffff"
    printf '#!/bin/bash\nprintf "%%b\\n" "%s"\nfor i in $(seq 1 20000); do echo "  1234  01-01-1981 01:01   res/drawable/filler_$i.png"; done\n' \
        "${4:-$BOTH_HELPERS\nassets/AppstoreAuthenticationKey.pem}" > "$FAKE/bin/unzip"
    chmod +x "$FAKE/bin/unzip"
    stub "$FAKE/bin/ls" "(listing)"
    if [ "${5-pw}" = "" ]; then
        stub "$FAKE/bin/security" "security: The specified item could not be found in the keychain." 44
    else
        stub "$FAKE/bin/security" "${5-pw}"
    fi
    make_repo
}

run_store() {
    local store="$1"
    shift
    env -u AIRRELAY_UPLOAD_KEYSTORE -u AIRRELAY_UPLOAD_KEYSTORE_PASSWORD -u AIRRELAY_UPLOAD_KEY_ALIAS \
        -u AIRRELAY_UPLOAD_KEY_PASSWORD -u AIRRELAY_UPLOAD_CERT_SHA256 -u AIRRELAY_REQUIRE_UPLOAD_KEY \
        -u AIRRELAY_ALLOW_UNTAGGED -u AIRRELAY_ALLOW_MISSING_PEM -u AIRRELAY_GRADLEW -u AIRRELAY_PEM_SRC \
        PATH="$FAKE/bin:$PATH" \
        ANDROID_HOME="$FAKE/sdk" \
        JAVA_HOME="$FAKE/jdk" \
        "$@" bash "$REPO/tools/build_release.sh" "$store" > "$SCRATCH/out.txt" 2>&1
}

all_keys() {
    echo AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/upload.jks" AIRRELAY_UPLOAD_KEYSTORE_PASSWORD=pw \
        AIRRELAY_UPLOAD_KEY_ALIAS=airrelay AIRRELAY_UPLOAD_KEY_PASSWORD=pw
}

# expect_fail <name> <store> <message> <gradle ran: yes|no> [VAR=value ...]
expect_fail() {
    local name="$1" store="$2" message="$3" gradle_ran="$4"
    shift 4
    local rc=0
    run_store "$store" "$@" || rc=$?
    if [ "$rc" = 0 ]; then
        echo "FAIL $name: exit code 0" >&2
        cat "$SCRATCH/out.txt" >&2
        failures=$((failures + 1))
        return
    fi
    if ! grep -q -- "$message" "$SCRATCH/out.txt"; then
        echo "FAIL $name: message '$message' missing (exit code $rc):" >&2
        cat "$SCRATCH/out.txt" >&2
        failures=$((failures + 1))
        return
    fi
    if [ "$gradle_ran" = no ] && [ -e "$FAKE/gradle.log" ]; then
        echo "FAIL $name: Gradle ran although the build had to stop before it" >&2
        failures=$((failures + 1))
        return
    fi
    echo "ok   $name"
}

# expect_ok <name> <store> <exact first Gradle call> [VAR=value ...]
expect_ok() {
    local name="$1" store="$2" call="$3"
    shift 3
    local rc=0
    run_store "$store" "$@" || rc=$?
    if [ "$rc" = 0 ] && grep -q "^OK: " "$SCRATCH/out.txt" && [ "$(head -n 1 "$FAKE/gradle.log")" = "$call" ]; then
        echo "ok   $name"
    else
        echo "FAIL $name: exit code $rc" >&2
        cat "$SCRATCH/out.txt" >&2
        cat "$FAKE/gradle.log" >&2 2>/dev/null || true
        failures=$((failures + 1))
    fi
}

# --- any store -------------------------------------------------------------------------------

setup "$GOOD_APK"
rc=0
run_store google || rc=$?
if [ "$rc" = 2 ]; then
    echo "ok   unknown store is refused"
else
    echo "FAIL unknown store is refused: exit code $rc" >&2
    failures=$((failures + 1))
fi

# --- source: clean, tagged, tag public (point 5) ---------------------------------------------

for store in play amazon; do
    setup "$GOOD_APK"
    echo "// changed" >> "$REPO/receiver/build.gradle.kts"
    # shellcheck disable=SC2046
    expect_fail "$store: changed file refused" "$store" "uncommitted changes" no $(all_keys)

    setup "$GOOD_APK"
    echo "notes" > "$REPO/receiver/new-file.txt"
    # shellcheck disable=SC2046
    expect_fail "$store: untracked file refused" "$store" "uncommitted changes" no $(all_keys)

    setup "$GOOD_APK"
    echo "// later" >> "$REPO/receiver/build.gradle.kts"
    git -C "$REPO" commit -q -am "after the release"
    git -C "$REPO" push -q origin HEAD:refs/heads/main
    # shellcheck disable=SC2046
    expect_fail "$store: commit after the tag refused" "$store" "HEAD is not tagged v0.1.5" no $(all_keys)
done

setup "$GOOD_APK"
git -C "$REPO" tag -d v0.1.5 > /dev/null
git -C "$REPO" tag v0.1.4
# shellcheck disable=SC2046
expect_fail "play: tag of another version refused" play "HEAD is not tagged v0.1.5" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO" push -q origin :refs/tags/v0.1.5
# shellcheck disable=SC2046
expect_fail "play: tag only local, not on origin refused" play "tag v0.1.5 is not on origin" no $(all_keys)

# the tag moved locally after it was pushed: origin still shows the old commit as v0.1.5
setup "$GOOD_APK"
echo "// fix" >> "$REPO/receiver/build.gradle.kts"
git -C "$REPO" commit -q -am "fix after tagging"
git -C "$REPO" tag -f v0.1.5 > /dev/null
# shellcheck disable=SC2046
expect_fail "play: tag on origin at another commit refused" play "tag v0.1.5 is not on origin at HEAD" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO" remote set-url origin "$SCRATCH/no-such-origin.git"
# shellcheck disable=SC2046
expect_fail "play: unreachable origin refused" play "origin not reachable" no $(all_keys)

# the old switches around the source check are gone
setup "$GOOD_APK"
echo "// later" >> "$REPO/receiver/build.gradle.kts"
git -C "$REPO" commit -q -am "after the release"
# shellcheck disable=SC2046
expect_fail "no switch skips the source check" play "HEAD is not tagged v0.1.5" no $(all_keys) AIRRELAY_ALLOW_UNTAGGED=1

# --- source: submodules at the commit the tag records (B2, 01.12.2026) -------------------------
# The GPL source of a store version is the tag, the native sources are submodules. On the
# development machine they are clones of their own that were never initialised ("-" in
# git submodule status), and "-" hides a checkout at another commit, so both states are covered.

# the state of the case is what git submodule status shows, checked, not assumed
# shows <state> [submodule path, default UxPlay]
shows() {
    local state
    state="$(git -C "$REPO" submodule status -- "${2:-$SUB}")"
    if [ "${state:0:1}" != "$1" ]; then
        echo "FAIL test setup: git submodule status shows '${state:0:1}' for ${2:-$SUB}, expected '$1'" >&2
        failures=$((failures + 1))
    fi
}
# uninit [submodule path, default UxPlay]
uninit() { git -C "$REPO" config --remove-section "submodule.${1:-$SUB}"; }

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    setup "$GOOD_APK"
    git -C "$REPO/$SUB" checkout -q "$SUB_OTHER"
    shows +
    # shellcheck disable=SC2086
    expect_fail "$store: initialised submodule at another commit (+) refused" "$store" \
        "submodule off its recorded commit" no $keys

    setup "$GOOD_APK"
    uninit
    git -C "$REPO/$SUB" checkout -q "$SUB_OTHER"
    shows -
    # shellcheck disable=SC2086
    expect_fail "$store: uninitialised submodule at another commit (-) refused" "$store" \
        "but the tag records $SUB_RECORDED" no $keys

    setup "$GOOD_APK"
    git -C "$REPO" submodule deinit -q "$SUB"
    # shellcheck disable=SC2086
    expect_fail "$store: submodule not checked out refused" "$store" "submodule $SUB is not checked out" no $keys

    setup "$GOOD_APK"
    echo "changed" >> "$REPO/$SUB/README.md"
    # shellcheck disable=SC2086
    expect_fail "$store: submodule file outside the patches changed refused" "$store" \
        "differs from its recorded commit with the build's patches applied" no $keys

    setup "$GOOD_APK"
    echo "int raop = 4;" > "$REPO/$SUB/lib/raop.c"
    # shellcheck disable=SC2086
    expect_fail "$store: patched file changed beyond its patch refused" "$store" \
        "differs from its recorded commit with the build's patches applied" no $keys

    # The patched file stays exactly as the patch leaves it, so only the untracked file can make
    # the check fail; otherwise this case would be refused for the patch, not for the extra file.
    setup "$GOOD_APK"
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    echo "extra" > "$REPO/$SUB/lib/extra.c"
    # shellcheck disable=SC2086
    expect_fail "$store: untracked file in the submodule refused" "$store" "differs from its recorded commit with the build's patches applied" no $keys

    setup "$GOOD_APK"
    echo "notes" > "$REPO/receiver/src/main/cpp/third_party/notes.txt"
    # shellcheck disable=SC2086
    expect_fail "$store: untracked file in third_party outside a submodule refused" "$store" "uncommitted changes" no $keys

    # C2: the submodule's own index. The native patch step restores the patched files from it
    # (git checkout --), so a foreign change staged there ends up in the build although the
    # working tree is exactly HEAD plus the patches.
    setup "$GOOD_APK"
    echo "int raop = 9; /* foreign */" > "$REPO/$SUB/lib/raop.c"
    git -C "$REPO/$SUB" add lib/raop.c
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    # shellcheck disable=SC2086
    expect_fail "$store: foreign change staged in the submodule, working tree as patched, refused" "$store" \
        "submodule $SUB has staged changes in its own index" no $keys

    setup "$GOOD_APK"
    git -C "$REPO/$SUB" rm -q --cached lib/raop.c
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    # shellcheck disable=SC2086
    expect_fail "$store: patched file taken out of the submodule index (git rm --cached) refused" "$store" \
        "submodule $SUB has staged changes in its own index" no $keys

    setup "$GOOD_APK"
    uninit
    echo "int raop = 9; /* foreign */" > "$REPO/$SUB/lib/raop.c"
    git -C "$REPO/$SUB" add lib/raop.c
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    shows -
    # shellcheck disable=SC2086
    expect_fail "$store: uninitialised submodule (-) with a staged foreign change refused" "$store" \
        "submodule $SUB has staged changes in its own index" no $keys

    # C4: a refusal of the patched submodule names the way out (the tag can bring a patch the last
    # native build has not applied yet), a refusal of one without patches says what to undo.
    setup "$GOOD_APK"
    echo "int raop = 4;" > "$REPO/$SUB/lib/raop.c"
    # shellcheck disable=SC2086
    expect_fail "$store: patched submodule differs, the refusal names the native patch step" "$store" \
        "run the native patch step once (./gradlew :receiver:applyUxplayPatches" no $keys

    # C3: only the second submodule, the one without patches, is off. Every state is refused.
    setup "$GOOD_APK"
    git -C "$REPO/$SUB2" checkout -q "$SUB2_OTHER"
    shows + "$SUB2"
    # shellcheck disable=SC2086
    expect_fail "$store: only the second submodule at another commit (+) refused" "$store" \
        "submodule off its recorded commit" no $keys

    setup "$GOOD_APK"
    uninit "$SUB2"
    git -C "$REPO/$SUB2" checkout -q "$SUB2_OTHER"
    shows - "$SUB2"
    # shellcheck disable=SC2086
    expect_fail "$store: only the second submodule, uninitialised (-), at another commit refused" "$store" \
        "submodule $SUB2 is at $SUB2_OTHER, but the tag records $SUB2_RECORDED" no $keys

    setup "$GOOD_APK"
    git -C "$REPO" submodule deinit -q "$SUB2"
    # shellcheck disable=SC2086
    expect_fail "$store: only the second submodule not checked out refused" "$store" \
        "submodule $SUB2 is not checked out" no $keys

    setup "$GOOD_APK"
    uninit "$SUB2"
    echo "int plist = 5;" > "$REPO/$SUB2/src/plist.c"
    # shellcheck disable=SC2086
    expect_fail "$store: only a file of the second submodule changed refused" "$store" \
        "submodule $SUB2 differs from its recorded commit" no $keys

    setup "$GOOD_APK"
    uninit "$SUB2"
    echo "int plist = 5;" > "$REPO/$SUB2/src/plist.c"
    # shellcheck disable=SC2086
    expect_fail "$store: second submodule changed, the refusal says it has no patches and what to undo" "$store" \
        "this submodule has no patches of the build, undo the change in $SUB2" no $keys

    setup "$GOOD_APK"
    uninit "$SUB2"
    echo "int plist = 5;" > "$REPO/$SUB2/src/plist.c"
    git -C "$REPO/$SUB2" add src/plist.c
    echo "int plist = 1;" > "$REPO/$SUB2/src/plist.c"
    # shellcheck disable=SC2086
    expect_fail "$store: only the second submodule with a staged change, working tree untouched, refused" "$store" \
        "submodule $SUB2 has staged changes in its own index" no $keys
done

# Positive controls: untouched, or exactly as the patches leave it, initialised and (as on the
# development machine) never initialised. Without them the refusals above could pass for a script that refuses
# every submodule.
setup "$GOOD_APK"
echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
# shellcheck disable=SC2046
expect_ok "play: submodule at its commit, only the patched file changed" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

setup "$GOOD_APK"
uninit
echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
shows -
# shellcheck disable=SC2046
expect_ok "play: uninitialised submodule (-) at its commit, only the patched file changed" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

# as on the development machine: every submodule a clone of its own, none registered
setup "$GOOD_APK"
uninit
uninit "$SUB2"
echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
shows -
shows - "$SUB2"
# shellcheck disable=SC2046
expect_ok "play: both submodules uninitialised (-) at their commits, only the patched file changed" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

# the way out the staged refusal names (git -C <path> reset -q) leads to a build
setup "$GOOD_APK"
uninit
uninit "$SUB2"
echo "int raop = 9; /* foreign */" > "$REPO/$SUB/lib/raop.c"
git -C "$REPO/$SUB" add lib/raop.c
echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
git -C "$REPO/$SUB" reset -q
# shellcheck disable=SC2046
expect_ok "play: staged change undone as the refusal says (reset -q), build goes ahead" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

setup "$GOOD_APK"
uninit
shows -
expect_ok "amazon: uninitialised submodule (-) at its commit, untouched" amazon \
    ":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"

setup "$GOOD_APK"
uninit
uninit "$SUB2"
shows -
shows - "$SUB2"
expect_ok "amazon: both submodules uninitialised (-) at their commits, untouched" amazon \
    ":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"

setup "$GOOD_APK"
uninit
echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
shows -
expect_ok "amazon: uninitialised submodule (-) at its commit, only the patched file changed" amazon \
    ":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"

# --- play ------------------------------------------------------------------------------------

for missing in AIRRELAY_UPLOAD_KEYSTORE AIRRELAY_UPLOAD_KEYSTORE_PASSWORD AIRRELAY_UPLOAD_KEY_ALIAS AIRRELAY_UPLOAD_KEY_PASSWORD; do
    setup "$GOOD_APK"
    keys=$(all_keys | tr ' ' '\n' | grep -v "^$missing=" | tr '\n' ' ')
    # shellcheck disable=SC2086
    expect_fail "play: missing $missing" play "$missing is not set" no $keys
done

setup "$GOOD_APK"
# shellcheck disable=SC2046
expect_fail "play: empty password" play "AIRRELAY_UPLOAD_KEYSTORE_PASSWORD is not set" no $(all_keys) AIRRELAY_UPLOAD_KEYSTORE_PASSWORD=

setup "$GOOD_APK"
# shellcheck disable=SC2046
expect_fail "play: keystore file missing" play "does not exist" no $(all_keys) AIRRELAY_UPLOAD_KEYSTORE="$SCRATCH/none.jks"

setup "$DEBUG_APK"
# shellcheck disable=SC2046
expect_fail "APK with debug certificate" play "apk is signed with the Android debug certificate" yes $(all_keys)

setup "$FOREIGN_APK"
# shellcheck disable=SC2046
expect_fail "APK with a foreign key" play "apk is not signed with the upload key" yes $(all_keys)

setup "$GOOD_APK" "$DEBUG_AAB"
# shellcheck disable=SC2046
expect_fail "AAB with debug certificate" play "aab is signed with the Android debug certificate" yes $(all_keys)

setup "$GOOD_APK" "jar is unsigned."
# shellcheck disable=SC2046
expect_fail "unsigned AAB" play "has no valid signature" yes $(all_keys)

setup "$GOOD_APK" "$FOREIGN_AAB" "$FOREIGN_KEYTOOL"
# shellcheck disable=SC2046
expect_fail "AAB with a foreign key" play "aab is not signed with the upload key" yes $(all_keys)

# point 4: the expected certificate is fixed in the script. APK and bundle both carry a foreign
# key and the environment names exactly that key: still refused.
setup "$FOREIGN_APK" "$FOREIGN_AAB" "$FOREIGN_KEYTOOL"
# shellcheck disable=SC2046
expect_fail "play: certificate from the environment ignored" play "is not signed with the upload key" yes \
    $(all_keys) AIRRELAY_UPLOAD_CERT_SHA256="$FOREIGN_SHA"

setup "$GOOD_APK" "$GOOD_AAB" "$GOOD_KEYTOOL" "lib/armeabi-v7a/libairrelay_playfair.so"
# shellcheck disable=SC2046
expect_fail "play: helper missing for arm64-v8a" play "playfair helper missing for arm64-v8a" yes $(all_keys)

# Positive control: with everything in order the Play path ends with 0, builds APK and bundle and
# forbids the debug fallback. Without it the failure cases above could pass for a script that
# always fails.
setup "$GOOD_APK"
# shellcheck disable=SC2046
expect_ok "everything in order: APK and bundle built without debug fallback" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

# --- amazon (point 1) ------------------------------------------------------------------------

setup "$GOOD_APK" "" "" "$BOTH_HELPERS\nassets/amazon.sdktester.json\nassets/AppstoreAuthenticationKey.pem"
expect_fail "amazon: App Tester file in the APK" amazon "an App Tester file is inside the release APK" yes

setup "$GOOD_APK" "" "" "$BOTH_HELPERS"
expect_fail "amazon: Amazon key missing in the APK" amazon "AppstoreAuthenticationKey.pem is not inside" yes

setup "$FOREIGN_APK"
expect_fail "amazon: APK with a foreign key" amazon "apk is not signed with the upload key" yes

setup "$GOOD_APK" "" "" "lib/arm64-v8a/libairrelay_playfair.so\nassets/AppstoreAuthenticationKey.pem"
expect_fail "amazon: helper missing for armeabi-v7a" amazon "playfair helper missing for armeabi-v7a" yes

setup "$GOOD_APK" "" "" "" ""
expect_fail "amazon: no password in the keychain" amazon "no keystore password in the keychain" no

setup "$GOOD_APK"
git -C "$REPO" rm -q receiver/src/amazon/assets/AppstoreAuthenticationKey.pem
git -C "$REPO" commit -q -m "without the key"
git -C "$REPO" tag -f v0.1.5 > /dev/null
git -C "$REPO" push -q -f origin HEAD:refs/heads/main refs/tags/v0.1.5
expect_fail "amazon: Amazon key missing in the source" amazon "AppstoreAuthenticationKey.pem is missing" no \
    AIRRELAY_ALLOW_MISSING_PEM=1

# a new key from the console is taken over into the tree, and the build stops until it is
# committed and tagged: the store build never contains a key the tag does not
setup "$GOOD_APK"
mkdir -p "$SCRATCH/store/amazon"
echo "-----BEGIN PUBLIC KEY----- new" > "$SCRATCH/store/amazon/AppstoreAuthenticationKey.pem"
expect_fail "amazon: new key taken over, build stops until committed" amazon "uncommitted changes" no
if ! cmp -s "$SCRATCH/store/amazon/AppstoreAuthenticationKey.pem" "$REPO/receiver/src/amazon/assets/AppstoreAuthenticationKey.pem"; then
    echo "FAIL amazon: the new key was not taken over" >&2
    failures=$((failures + 1))
fi

setup "$GOOD_APK"
expect_ok "amazon: everything in order" amazon ":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"

if [ "$failures" != 0 ]; then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "all checks passed"

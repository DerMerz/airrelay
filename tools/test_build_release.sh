#!/bin/bash
# Refusals of tools/build_release.sh (both stores), without Gradle, network or a real key.
# Every case runs a copy of the script in a throwaway git repository with its own bare origin,
# so the source checks (clean tree, tag v<versionName>, tag public) are real git. GitHub is played
# by that bare origin: a stand-in git sends only the question for github.com/DerMerz/airrelay there.
# Gradle, apksigner, jarsigner, keytool, aapt2, unzip, ls and the keychain are stand-ins.
#
#   tools/test_build_release.sh
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"

SCRATCH="$(mktemp -d)"
# directories a case took the read permission from are given it back first, or rm leaves them behind
trap 'chmod -R u+rwx "$SCRATCH" 2> /dev/null; rm -rf "$SCRATCH"' EXIT

# git in the throwaway repositories must not see the developer's own configuration or hooks.
# Nothing of the caller's git environment reaches the cases either: tools/build_release.sh exports
# GIT_CONFIG_COUNT (core.hooksPath=/dev/null, core.fsmonitor=false) and GIT_NO_REPLACE_OBJECTS for its
# own git calls, Gradle runs as its child and these checks run inside Gradle's unit tests. With them the
# cases with a hook, an fsmonitor or a replace ref proved nothing (13 failed setup checks in the Play
# build of v0.1.6, 01.12.2026). Every GIT_* variable goes; the ones the cases need are set below.
CALLER_GIT_ENV="$(compgen -e | grep '^GIT_' | tr '\n' ' ' || true)"
# shellcheck disable=SC2046
unset $(compgen -e | grep '^GIT_' || true)
if [ -n "$(compgen -e | grep '^GIT_' || true)" ]; then echo "FAIL harness: git variables of the caller still set" >&2; exit 1; fi
echo "git environment of the caller cleared: ${CALLER_GIT_ENV:-none}"
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid

# the real SDK's cmake, for the check of the OpenSSL reuse module (before ANDROID_HOME is stubbed)
REAL_GIT="$(command -v git)"
REAL_CMAKE="${AIRRELAY_TEST_CMAKE:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}/cmake/3.22.1/bin/cmake}"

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

# The stand-in Gradle leaves an OpenSSL tarball per ABI in receiver/.cxx like the native build;
# the stand-in CMakeLists.txt pins its SHA-256 (D3, 01.12.2026).
OPENSSL_CONTENT="openssl 3.4.4 stand-in"
OPENSSL_PIN="$(printf '%s\n' "$OPENSSL_CONTENT" | shasum -a 256 | cut -c1-64)"
OPENSSL_PUBLISHED="7bdf55ac20f2779e99e5eca306f824fad2b37dee5a06cc35ed5a8b85a6060010"
OPENSSL_TAR_DIR=third_party/openssl-cmake/openssl-prefix/src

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
    if [ -e "$REPO" ]; then chmod -R u+rwx "$REPO"; fi
    rm -rf "$REPO" "$ORIGIN" "$SCRATCH/store" "$FAKE/gradle.log" "$FAKE/cxx.log"
    git init -q --bare "$ORIGIN"
    mkdir -p "$REPO/tools" "$REPO/receiver/src/amazon/assets"
    cp "$ROOT/tools/build_release.sh" "$REPO/tools/"
    printf 'android {\n    defaultConfig {\n        versionName = "0.1.5"\n    }\n}\n' > "$REPO/receiver/build.gradle.kts"
    echo "-----BEGIN PUBLIC KEY----- test" > "$REPO/receiver/src/amazon/assets/AppstoreAuthenticationKey.pem"
    # Gradle writes down how it was called and whether an earlier native build was still there,
    # then leaves the tarballs of its OpenSSL ($FAKE/openssl-content overrides the content,
    # $FAKE/openssl-skip names an ABI without one).
    cat > "$REPO/gradlew" <<STUB
#!/bin/bash
echo "\$* REQUIRE=\${AIRRELAY_REQUIRE_UPLOAD_KEY:-} PW=\${AIRRELAY_UPLOAD_KEYSTORE_PASSWORD:+set}" >> "$FAKE/gradle.log"
case "\$*" in *assemble*) ;; *) exit 0 ;; esac
echo "cxx=\$([ -e receiver/.cxx ] && echo present || echo absent) intermediates=\$([ -e receiver/build/intermediates/cxx ] && echo present || echo absent)" >> "$FAKE/cxx.log"
content="$OPENSSL_CONTENT"
[ -f "$FAKE/openssl-content" ] && content="\$(cat "$FAKE/openssl-content")"
for abi in armeabi-v7a arm64-v8a; do
    [ "\$(cat "$FAKE/openssl-skip" 2>/dev/null)" = "\$abi" ] && continue
    mkdir -p "receiver/.cxx/RelWithDebInfo/fresh/\$abi/$OPENSSL_TAR_DIR" "receiver/.cxx/RelWithDebInfo/fresh/\$abi/third_party/openssl-cmake/openssl-build"
    printf '%s\\n' "\$content" > "receiver/.cxx/RelWithDebInfo/fresh/\$abi/$OPENSSL_TAR_DIR/openssl-3.4.4.tar.gz"
done
STUB
    chmod +x "$REPO/gradlew"
    mkdir -p "$REPO/receiver/src/main/cpp"
    printf 'set(OPENSSL_BUILD_VERSION "3.4.4" CACHE STRING "" FORCE)\nset(OPENSSL_BUILD_HASH "%s" CACHE STRING "" FORCE)\n' \
        "$OPENSSL_PIN" > "$REPO/receiver/src/main/cpp/CMakeLists.txt"
    # the ignore rules of the real .gitignore that the build relies on
    printf '.gradle/\nbuild/\nlocal.properties\n.cxx/\n.DS_Store\n' > "$REPO/.gitignore"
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
    # git as it is, except the question for the tags of github.com/DerMerz/airrelay: that one goes to
    # the bare origin ($FAKE/github names another place), unless git itself, with the environment and
    # the directory of the caller, rewrites the address (url.<base>.insteadOf): then it goes where git
    # would send it, so a check that let the developer's config redirect it would be fooled here too.
    cat > "$FAKE/bin/git" <<STUB
#!/bin/bash
github=https://github.com/DerMerz/airrelay.git
if [ "\${1:-}" = ls-remote ] && [ "\$#" -gt 1 ] && [ "\${!#}" = "\$github" ]; then
    # \$FAKE/on-ls-remote: something that happens while the build asks GitHub (H1, 01.12.2026)
    [ ! -x "$FAKE/on-ls-remote" ] || "$FAKE/on-ls-remote"
    target="\$("$REAL_GIT" ls-remote --get-url "\$github")"
    if [ "\$target" = "\$github" ]; then
        target="\$(cat "$FAKE/github" 2> /dev/null || echo "$ORIGIN")"
    fi
    exec "$REAL_GIT" "\${@:1:\$#-1}" "\$target"
fi
exec "$REAL_GIT" "\$@"
STUB
    chmod +x "$FAKE/bin/git"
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
expect_fail "play: tag only local, not on origin refused" play "tag v0.1.5 is not on https://github.com/DerMerz/airrelay.git" no $(all_keys)

# the tag moved locally after it was pushed: origin still shows the old commit as v0.1.5
setup "$GOOD_APK"
echo "// fix" >> "$REPO/receiver/build.gradle.kts"
git -C "$REPO" commit -q -am "fix after tagging"
git -C "$REPO" tag -f v0.1.5 > /dev/null
# shellcheck disable=SC2046
expect_fail "play: tag on origin at another commit refused" play "tag v0.1.5 is not on https://github.com/DerMerz/airrelay.git at HEAD" no $(all_keys)

setup "$GOOD_APK"
echo "$SCRATCH/no-such-github.git" > "$FAKE/github"
# shellcheck disable=SC2046
expect_fail "play: unreachable GitHub refused" play "https://github.com/DerMerz/airrelay.git not reachable" no $(all_keys)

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

# --- source: hidden by index flags or ignore rules (D1, D4, 01.12.2026) ---------------------------
# git status shows neither a change in a file marked skip-worktree or assume-unchanged nor a file
# git ignores, and the build reads both. Each case first shows that git status really is empty,
# so it is refused for the hidden file and not for a visible change.

# quiet <directory>: git status there shows nothing, checked, not assumed
quiet() {
    if [ -n "$(git -C "$1" status --porcelain --untracked-files=all)" ]; then
        echo "FAIL test setup: git status in $1 is not empty" >&2
        failures=$((failures + 1))
    fi
}
# exclude <directory> <pattern>: hide a path through that repository's own .git/info/exclude
exclude() {
    local file
    file="$(git -C "$1" rev-parse --git-path info/exclude)"
    case "$file" in /*) ;; *) file="$1/$file" ;; esac
    mkdir -p "$(dirname "$file")"
    echo "$2" >> "$file"
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    for flag in skip-worktree assume-unchanged; do
        setup "$GOOD_APK"
        git -C "$REPO" update-index "--$flag" receiver/build.gradle.kts
        echo "// hidden" >> "$REPO/receiver/build.gradle.kts"
        quiet "$REPO"
        # shellcheck disable=SC2086
        expect_fail "$store: changed file in the repository hidden by $flag refused" "$store" \
            "has files marked skip-worktree or assume-unchanged" no $keys

        setup "$GOOD_APK"
        git -C "$REPO/$SUB" update-index "--$flag" README.md
        echo "hidden" >> "$REPO/$SUB/README.md"
        quiet "$REPO/$SUB"
        # shellcheck disable=SC2086
        expect_fail "$store: changed file in the submodule hidden by $flag refused" "$store" \
            "$SUB has files marked skip-worktree or assume-unchanged" no $keys
    done

    setup "$GOOD_APK"
    echo "int pipe_fd;" > "$REPO/$SUB/lib/playfair_pipe.h"
    exclude "$REPO/$SUB" "lib/playfair_pipe.h"
    quiet "$REPO/$SUB"
    # shellcheck disable=SC2086
    expect_fail "$store: file in UxPlay/lib hidden by the submodule's info/exclude refused" "$store" \
        "submodule $SUB has ignored files" no $keys

    setup "$GOOD_APK"
    echo "extra" > "$REPO/receiver/src/main/cpp/extra.c"
    exclude "$REPO" "receiver/src/main/cpp/extra.c"
    quiet "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: file in receiver/src hidden by info/exclude refused" "$store" \
        "ignored files in receiver/src" no $keys
done

# the refusal names the command that makes the hidden change visible
setup "$GOOD_APK"
git -C "$REPO/$SUB2" update-index --assume-unchanged src/plist.c
echo "int plist = 7;" > "$REPO/$SUB2/src/plist.c"
quiet "$REPO/$SUB2"
# shellcheck disable=SC2046
expect_fail "play: hidden change in the second submodule refused, the refusal names update-index" play \
    "git -C $SUB2 update-index --no-skip-worktree <datei>" no $(all_keys)

# The step the refusal names really clears the marks. It runs exactly the command lines the
# refusal printed, with <datei> replaced by the listed file, then asks git: no mark is left and
# git status shows the change, so the next build stops for a visible change instead. Measured
# with both marks on one file, the case where a single combined call leaves skip-worktree set.
follow_step() {
    local name="$1" dir="$2" file="$3" line
    local steps="$SCRATCH/steps.txt"
    grep '^  git -C ' "$SCRATCH/out.txt" | sed "s|<datei>|$file|" > "$steps"
    if [ ! -s "$steps" ]; then
        echo "FAIL $name: the refusal printed no command line to run" >&2
        failures=$((failures + 1))
        return
    fi
    while IFS= read -r line; do
        # shellcheck disable=SC2086
        (cd "$REPO" && $line) || true
    done < "$steps"
    if [ -n "$(git -C "$dir" ls-files -v -- "$file" | LC_ALL=C grep -E '^([[:lower:]]|S) ')" ]; then
        echo "FAIL $name: after the named step $file is still marked: $(git -C "$dir" ls-files -v -- "$file")" >&2
        failures=$((failures + 1))
        return
    fi
    if [ -z "$(git -C "$dir" status --porcelain -- "$file")" ]; then
        echo "FAIL $name: after the named step git status still shows nothing for $file" >&2
        failures=$((failures + 1))
        return
    fi
    echo "ok   $name"
}

setup "$GOOD_APK"
git -C "$REPO" update-index --skip-worktree receiver/build.gradle.kts
git -C "$REPO" update-index --assume-unchanged receiver/build.gradle.kts
echo "// hidden" >> "$REPO/receiver/build.gradle.kts"
quiet "$REPO"
# shellcheck disable=SC2046
expect_fail "play: file with both marks in the repository refused" play \
    "has files marked skip-worktree or assume-unchanged" no $(all_keys)
follow_step "play: the step the refusal names clears both marks in the repository" "$REPO" receiver/build.gradle.kts
# shellcheck disable=SC2046
expect_fail "play: after the named step the change is visible and stops the build as uncommitted" play \
    "uncommitted changes" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO/$SUB" update-index --skip-worktree README.md
git -C "$REPO/$SUB" update-index --assume-unchanged README.md
echo "hidden" >> "$REPO/$SUB/README.md"
quiet "$REPO/$SUB"
# shellcheck disable=SC2046
expect_fail "play: file with both marks in the submodule refused" play \
    "$SUB has files marked skip-worktree or assume-unchanged" no $(all_keys)
follow_step "play: the step the refusal names clears both marks in the submodule" "$REPO/$SUB" README.md

setup "$GOOD_APK"
mkdir -p "$REPO/$SUB2/build"
echo "obj" > "$REPO/$SUB2/build/plist.o"
exclude "$REPO/$SUB2" "build/"
quiet "$REPO/$SUB2"
# shellcheck disable=SC2046
expect_fail "play: ignored build output inside the second submodule refused" play \
    "submodule $SUB2 has ignored files" no $(all_keys)

# Positive controls: what git ignores on purpose and the build never reads stays allowed. Finder's
# .DS_Store in the sources, and build output and local files outside receiver/src that the
# committed .gitignore names (since E1 only that file may hide something outside the sources).
setup "$GOOD_APK"
echo "finder" > "$REPO/receiver/src/main/.DS_Store"
mkdir -p "$REPO/receiver/build/intermediates" "$REPO/.gradle"
echo "obj" > "$REPO/receiver/build/intermediates/x.o"
echo "cache" > "$REPO/.gradle/file-system.probe"
echo "sdk.dir=/x" > "$REPO/local.properties"
quiet "$REPO"
# shellcheck disable=SC2046
expect_ok "play: .DS_Store in receiver/src and ignored build output outside it allowed" play \
    ":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set" $(all_keys)

# --- source: git settings that report a changed tree as clean (E1, 01.12.2026) --------------------
# Each case first shows that plain `git status --porcelain` (or git diff for the filter) really
# reports nothing with the setting in place, so the refusal is for the hidden change.

# unseen <directory> [VAR=value ...]: plain git status there, with that environment, shows nothing
unseen() {
    local dir="$1"
    shift
    if [ -n "$(env "$@" git -C "$dir" status --porcelain)" ]; then
        echo "FAIL test setup: git status in $dir shows the change, the setting does not hide it" >&2
        failures=$((failures + 1))
    fi
}
GLOBAL_CONFIG="$SCRATCH/global.gitconfig"
# a file system monitor that answers "nothing changed since then" to every question
FSMONITOR="$SCRATCH/fsmonitor-nothing"
printf '#!/bin/bash\nprintf "token\\0"\n' > "$FSMONITOR"
chmod +x "$FSMONITOR"
# an edit of the same length with the old modification time put back; the index is written a
# second later first, so git does not compare the content as a "racy" entry
same_length_edit() {
    local dir="$1" file="$2" text="$3"
    cp -p "$dir/$file" "$SCRATCH/mtime.ref"
    sleep 1.1
    git -C "$dir" update-index -q --refresh
    printf '%s\n' "$text" > "$dir/$file"
    touch -r "$SCRATCH/mtime.ref" "$dir/$file"
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    setup "$GOOD_APK"
    git -C "$REPO" config status.showUntrackedFiles no
    echo "class Fremd" > "$REPO/receiver/src/main/Fremd.kt"
    unseen "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: new file in receiver/src with status.showUntrackedFiles=no in the repository refused" "$store" \
        "uncommitted changes" no $keys

    setup "$GOOD_APK"
    printf '[status]\n\tshowUntrackedFiles = no\n' > "$GLOBAL_CONFIG"
    echo "class Fremd" > "$REPO/receiver/src/main/Fremd.kt"
    unseen "$REPO" GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"
    # shellcheck disable=SC2086
    expect_fail "$store: new file in receiver/src with status.showUntrackedFiles=no in ~/.gitconfig refused" "$store" \
        "uncommitted changes" no $keys GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"

    setup "$GOOD_APK"
    git -C "$REPO/$SUB2" config status.showUntrackedFiles no
    echo "int extra;" > "$REPO/$SUB2/src/extra.c"
    unseen "$REPO/$SUB2"
    # shellcheck disable=SC2086
    expect_fail "$store: new file in a submodule with status.showUntrackedFiles=no in the submodule refused" "$store" \
        "submodule $SUB2 differs from its recorded commit" no $keys

    setup "$GOOD_APK"
    printf 'buildSrc/\n' > "$SCRATCH/global-excludes"
    printf '[core]\n\texcludesFile = %s\n' "$SCRATCH/global-excludes" > "$GLOBAL_CONFIG"
    mkdir -p "$REPO/buildSrc"
    echo "// runs inside every Gradle build" > "$REPO/buildSrc/build.gradle.kts"
    unseen "$REPO" GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"
    # shellcheck disable=SC2086
    expect_fail "$store: buildSrc/ hidden by core.excludesFile in ~/.gitconfig refused" "$store" \
        "hidden only by .git/info/exclude or core.excludesFile" no $keys GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"
done

setup "$GOOD_APK"
echo "android.injected.signing.store.file=/other.jks" > "$REPO/gradle.properties"
exclude "$REPO" "gradle.properties"
quiet "$REPO"
# shellcheck disable=SC2046
expect_fail "play: gradle.properties hidden by info/exclude outside receiver/src refused" play \
    "hidden only by .git/info/exclude or core.excludesFile" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO" config core.fsmonitor "$FSMONITOR"
git -C "$REPO" status --porcelain > /dev/null
echo "// hidden" >> "$REPO/receiver/build.gradle.kts"
unseen "$REPO"
# shellcheck disable=SC2046
expect_fail "play: changed file hidden by a core.fsmonitor that reports nothing refused" play \
    "uncommitted changes" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO/$SUB2" config core.fsmonitor "$FSMONITOR"
git -C "$REPO/$SUB2" status --porcelain > /dev/null
echo "int plist = 9;" > "$REPO/$SUB2/src/plist.c"
unseen "$REPO/$SUB2"
# shellcheck disable=SC2046
expect_fail "play: changed file in a submodule hidden by core.fsmonitor refused" play \
    "submodule $SUB2 differs from its recorded commit" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO" config core.checkStat minimal
git -C "$REPO" config core.trustctime false
same_length_edit "$REPO" receiver/src/main/cpp/CMakeLists.txt "$(sed 's/3\.4\.4/3.4.9/' "$REPO/receiver/src/main/cpp/CMakeLists.txt")"
unseen "$REPO"
# shellcheck disable=SC2046
expect_fail "play: same-length edit with old mtime hidden by core.checkStat=minimal and core.trustctime=false refused" play \
    "uncommitted changes" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO/$SUB2" config core.trustctime false
same_length_edit "$REPO/$SUB2" src/plist.c "int plist = 8;"
unseen "$REPO/$SUB2"
# shellcheck disable=SC2046
expect_fail "play: same-length edit in a submodule hidden by core.trustctime=false refused" play \
    "submodule $SUB2 differs from its recorded commit" no $(all_keys)

setup "$GOOD_APK"
git -C "$REPO" config core.fileMode false
chmod +x "$REPO/receiver/src/main/cpp/CMakeLists.txt"
unseen "$REPO"
# shellcheck disable=SC2046
expect_fail "play: changed executable bit hidden by core.fileMode=false refused" play \
    "uncommitted changes" no $(all_keys)

# a clean filter that prints the committed text: git diff calls the edited file unchanged
setup "$GOOD_APK"
git -C "$REPO/$SUB" show HEAD:lib/raop.c > "$SCRATCH/raop.committed"
printf 'lib/raop.c filter=same\n' > "$(git -C "$REPO/$SUB" rev-parse --absolute-git-dir)/info/attributes"
git -C "$REPO/$SUB" config filter.same.clean "cat $SCRATCH/raop.committed"
echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
if ! git -C "$REPO/$SUB" diff --quiet; then
    echo "FAIL test setup: the filter does not hide the edit from git diff" >&2
    failures=$((failures + 1))
fi
# shellcheck disable=SC2046
expect_fail "play: edit in a submodule hidden by a clean filter refused" play \
    "$SUB has files with a filter attribute" no $(all_keys)

setup "$GOOD_APK"
printf '*.kts filter=same\n' > "$REPO/.git/info/attributes"
git -C "$REPO" config filter.same.clean cat
# shellcheck disable=SC2046
expect_fail "amazon: filter attribute in the repository's info/attributes refused" amazon \
    "has files with a filter attribute" no

setup "$GOOD_APK"
printf '*.c filter=same\n' > "$SCRATCH/global-attributes"
printf '[core]\n\tattributesFile = %s\n[filter "same"]\n\tclean = cat\n' "$SCRATCH/global-attributes" > "$GLOBAL_CONFIG"
# shellcheck disable=SC2046
expect_fail "play: filter attribute from core.attributesFile in ~/.gitconfig refused" play \
    "has files with a filter attribute" no $(all_keys) GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"

# measured without effect, pinned so that it stays that way: diff.ignoreSubmodules and
# submodule.<name>.ignore do not let a submodule on another commit through
setup "$GOOD_APK"
git -C "$REPO" config diff.ignoreSubmodules all
git -C "$REPO" config "submodule.$SUB2.ignore" all
git -C "$REPO/$SUB2" checkout -q "$SUB2_OTHER"
unseen "$REPO"
# shellcheck disable=SC2046
expect_fail "play: submodule on another commit with diff.ignoreSubmodules=all and submodule.<name>.ignore=all refused" play \
    "submodule off its recorded commit" no $(all_keys)

# --- source: Finder's .DS_Store, the exception and nothing more (E2, 01.12.2026) ------------------
# Only a file named exactly .DS_Store passes: not a directory of that name with sources in it, not
# a name that merely starts with it. Each for receiver/src and for a submodule.

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    # the committed .gitignore names .DS_Store, so git ignores the whole directory
    setup "$GOOD_APK"
    mkdir -p "$REPO/receiver/src/main/java/.DS_Store"
    echo "class Evil" > "$REPO/receiver/src/main/java/.DS_Store/Evil.kt"
    quiet "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: directory .DS_Store/ with sources in receiver/src refused" "$store" \
        "ignored files in receiver/src" no $keys

    setup "$GOOD_APK"
    mkdir -p "$REPO/receiver/src/main/java"
    echo "class Evil" > "$REPO/receiver/src/main/java/.DS_Store_x.kt"
    exclude "$REPO" "receiver/src/main/java/.DS_Store_x.kt"
    quiet "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: .DS_Store_x.kt in receiver/src refused" "$store" \
        "ignored files in receiver/src" no $keys

    setup "$GOOD_APK"
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    mkdir -p "$REPO/$SUB/lib/.DS_Store"
    echo "int evil;" > "$REPO/$SUB/lib/.DS_Store/evil.c"
    # shellcheck disable=SC2086
    expect_fail "$store: directory .DS_Store/ with sources in a submodule refused" "$store" \
        "submodule $SUB differs from its recorded commit" no $keys

    setup "$GOOD_APK"
    echo "int evil;" > "$REPO/$SUB2/src/.DS_Store_x.c"
    # shellcheck disable=SC2086
    expect_fail "$store: .DS_Store_x.c in a submodule refused" "$store" \
        "submodule $SUB2 differs from its recorded commit" no $keys

    setup "$GOOD_APK"
    echo "int evil;" > "$REPO/$SUB2/src/.DS_Store_x.c"
    exclude "$REPO/$SUB2" ".DS_Store_x.c"
    quiet "$REPO/$SUB2"
    # shellcheck disable=SC2086
    expect_fail "$store: .DS_Store_x.c in a submodule hidden by its info/exclude refused" "$store" \
        "submodule $SUB2 has ignored files" no $keys
done

# positive control: a real .DS_Store in receiver/src and in both submodules (untracked in one,
# ignored through the submodule's info/exclude in the other, next to the build's patch) still passes
for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"
    call=":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"
    [ "$store" = play ] && call=":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set"
    setup "$GOOD_APK"
    mkdir -p "$REPO/receiver/src/main/java"
    echo "finder" > "$REPO/receiver/src/main/java/.DS_Store"
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    echo "finder" > "$REPO/$SUB/lib/.DS_Store"
    exclude "$REPO/$SUB" ".DS_Store"
    echo "finder" > "$REPO/$SUB2/.DS_Store"
    echo "finder" > "$REPO/$SUB2/src/.DS_Store"
    # shellcheck disable=SC2086
    expect_ok "$store: real .DS_Store in receiver/src and in both submodules allowed" "$store" "$call" $keys
done

# --- source: diff drivers, conversions and a work tree elsewhere (F1, F2, F3, 01.12.2026) ----------
# Each case first shows that plain git (status, or the git diff the check used before) really reports
# nothing, so the refusal is for the hidden change and not for something else.

# fooled <directory> [git diff arguments]: plain git diff --quiet there reports no change
fooled() {
    local dir="$1"
    shift
    if ! git -C "$dir" diff --quiet "$@"; then
        echo "FAIL test setup: git diff --quiet $* in $dir sees the change, the setting does not hide it" >&2
        failures=$((failures + 1))
    fi
}
# a textconv driver that prints the same line for every file, attribute in the submodule's info/attributes
same_textconv() {
    printf '*.c diff=same\n' > "$(git -C "$1" rev-parse --absolute-git-dir)/info/attributes"
    git -C "$1" config diff.same.textconv "sh -c 'echo same'"
}
# a copy of a directory at its clean state, for core.worktree and GIT_WORK_TREE to point at
CLEAN_COPY="$SCRATCH/clean-copy"
clean_copy() {
    rm -rf "$CLEAN_COPY"
    cp -R "$1" "$CLEAN_COPY"
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    # F1: git diff --quiet compared the textconv output, "same" against "same"
    setup "$GOOD_APK"
    same_textconv "$REPO/$SUB"
    echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
    fooled "$REPO/$SUB"
    # shellcheck disable=SC2086
    expect_fail "$store: edit in a submodule hidden from git diff by a textconv driver refused" "$store" \
        "submodule $SUB differs from its recorded commit" no $keys

    setup "$GOOD_APK"
    same_textconv "$REPO/$SUB"
    echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
    git -C "$REPO/$SUB" add lib/raop.c
    fooled "$REPO/$SUB" --cached HEAD
    # shellcheck disable=SC2086
    expect_fail "$store: staged edit in a submodule hidden from git diff --cached by a textconv driver refused" "$store" \
        "submodule $SUB has staged changes in its own index" no $keys

    # F2: core.worktree of the submodule points at a clean copy; the real one has a new and a changed file
    setup "$GOOD_APK"
    clean_copy "$REPO/$SUB"
    git -C "$REPO/$SUB" config core.worktree "$CLEAN_COPY"
    echo "int evil;" > "$REPO/$SUB/lib/evil.c"
    echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
    unseen "$REPO/$SUB"
    # shellcheck disable=SC2086
    expect_fail "$store: submodule whose core.worktree points at a clean copy refused" "$store" \
        "for submodule $SUB (core.worktree in its git config)" no $keys

    # F2 in this repository: until now it held only because git submodule status happened to fail
    setup "$GOOD_APK"
    clean_copy "$REPO"
    git -C "$REPO" config core.worktree "$CLEAN_COPY"
    echo "// hidden" >> "$REPO/receiver/build.gradle.kts"
    echo "class Fremd" > "$REPO/receiver/src/main/Fremd.kt"
    unseen "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: core.worktree of the repository pointing at a clean copy refused" "$store" \
        "(core.worktree in .git/config)" no $keys

    # GIT_DIR and GIT_WORK_TREE from the caller's environment are dropped: the real tree is checked
    setup "$GOOD_APK"
    clean_copy "$REPO"
    echo "// hidden" >> "$REPO/receiver/build.gradle.kts"
    unseen "$REPO" GIT_DIR="$CLEAN_COPY/.git" GIT_WORK_TREE="$CLEAN_COPY"
    # shellcheck disable=SC2086
    expect_fail "$store: GIT_DIR and GIT_WORK_TREE pointing at a clean copy ignored, the change refused" "$store" \
        "uncommitted changes" no $keys GIT_DIR="$CLEAN_COPY/.git" GIT_WORK_TREE="$CLEAN_COPY"

    # a replace ref keeps the hash of the tagged HEAD and swaps its tree for one with a new source file
    setup "$GOOD_APK"
    echo "class Evil" > "$REPO/receiver/src/main/Evil.kt"
    git -C "$REPO" add receiver/src/main/Evil.kt
    evil="$(git -C "$REPO" commit-tree "$(git -C "$REPO" write-tree)" -p HEAD -m evil)"
    git -C "$REPO" replace "$(git -C "$REPO" rev-parse HEAD)" "$evil"
    git -C "$REPO" reset -q
    unseen "$REPO"
    # shellcheck disable=SC2086
    expect_fail "$store: tree of the tagged commit swapped by git replace refused" "$store" \
        "uncommitted changes" no $keys

    # F3: Claude Code's .claude/settings.local.json, hidden on the development machine by the global
    # excludes, is named in the committed .gitignore and does not stop the release
    setup "$GOOD_APK"
    cp "$ROOT/.gitignore" "$REPO/.gitignore"
    git -C "$REPO" commit -q -am "the real .gitignore"
    git -C "$REPO" tag -f v0.1.5 > /dev/null
    git -C "$REPO" push -q -f origin HEAD:refs/heads/main refs/tags/v0.1.5
    mkdir -p "$REPO/.claude"
    echo "{}" > "$REPO/.claude/settings.local.json"
    printf '.claude/\n' > "$SCRATCH/global-excludes"
    printf '[core]\n\texcludesFile = %s\n' "$SCRATCH/global-excludes" > "$GLOBAL_CONFIG"
    call=":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"
    [ "$store" = play ] && call=":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set"
    # shellcheck disable=SC2086
    expect_ok "$store: .claude/settings.local.json hidden by core.excludesFile allowed, the committed .gitignore names .claude/" \
        "$store" "$call" $keys GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"
done

# --- source: unreadable paths, git hooks, the public tag (G1, G2, G3, 01.12.2026) ------------------

# G1: a directory without read permission (0311) is one git cannot list: git status only warns on
# stderr and reports the tree as clean, rc 0, while the build opens a file in it by its name.
# shut <directory>: take the read permission away, as in the finding
shut() { chmod 0311 "$1"; }
# G2: a hook that leaves a mark; post-index-change runs whenever git writes an index
HOOKS="$SCRATCH/hooks"
HOOK_MARK="$SCRATCH/hook-ran"
mkdir -p "$HOOKS"
printf '#!/bin/sh\necho "$PWD" >> "%s"\n' "$HOOK_MARK" > "$HOOKS/post-index-change"
chmod +x "$HOOKS/post-index-change"
# hooks_everywhere: core.hooksPath in the repository and in UxPlay, the hook in libplist's own hooks
# directory; set last, the mark removed, so nothing of the test setup leaves one
hooks_everywhere() {
    local own
    git -C "$REPO" config core.hooksPath "$HOOKS"
    git -C "$REPO/$SUB" config core.hooksPath "$HOOKS"
    own="$(git -C "$REPO/$SUB2" rev-parse --absolute-git-dir)/hooks"
    mkdir -p "$own"
    cp "$HOOKS/post-index-change" "$own/"
    rm -f "$HOOK_MARK"
}
# hook_fires <directory> <tracked file>: plain git status there runs the hook, checked, not assumed
hook_fires() {
    rm -f "$HOOK_MARK"
    touch -t 202001010000 "$1/$2"
    git -C "$1" status --porcelain > /dev/null
    if [ ! -s "$HOOK_MARK" ]; then
        echo "FAIL test setup: git status in $1 does not run the hook, the case proves nothing" >&2
        failures=$((failures + 1))
    fi
}
GITHUB=https://github.com/DerMerz/airrelay.git
FORK="$SCRATCH/fork.git"
# fork_with_tag: a copy of origin that keeps the tag, while origin (GitHub here) loses it
fork_with_tag() {
    rm -rf "$FORK"
    git clone -q --bare "$ORIGIN" "$FORK"
    git -C "$REPO" push -q origin :refs/tags/v0.1.5
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"
    call=":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"
    [ "$store" = play ] && call=":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set"

    # G1, the finding itself: a new header in a submodule directory without read permission
    setup "$GOOD_APK"
    echo "int evil;" > "$REPO/$SUB/lib/evil.h"
    shut "$REPO/$SUB/lib"
    # shellcheck disable=SC2086
    expect_fail "$store: unreadable directory in a submodule refused" "$store" \
        "unreadable paths in the tree" no $keys

    setup "$GOOD_APK"
    echo "class Evil" > "$REPO/receiver/src/amazon/assets/Evil.kt"
    shut "$REPO/receiver/src/amazon/assets"
    # shellcheck disable=SC2086
    expect_fail "$store: unreadable directory in receiver/src refused" "$store" \
        "unreadable paths in the tree" no $keys

    # Gradle compiles buildSrc on its own; untracked and without any permission but search
    setup "$GOOD_APK"
    mkdir -p "$REPO/buildSrc"
    echo "class Evil" > "$REPO/buildSrc/Evil.kt"
    chmod 0111 "$REPO/buildSrc"
    # shellcheck disable=SC2086
    expect_fail "$store: unreadable untracked directory at the top of the tree refused" "$store" \
        "unreadable paths in the tree" no $keys

    # G1, the second net: a warning of git stops the build although no path in the tree is unreadable
    setup "$GOOD_APK"
    exclude "$REPO" "nothing"
    chmod 0000 "$(git -C "$REPO" rev-parse --absolute-git-dir)/info/exclude"
    # shellcheck disable=SC2086
    expect_fail "$store: unreadable info/exclude of the repository refused" "$store" \
        "git warned while checking the source" no $keys

    setup "$GOOD_APK"
    exclude "$REPO/$SUB" "nothing"
    chmod 0000 "$(git -C "$REPO/$SUB" rev-parse --absolute-git-dir)/info/exclude"
    # shellcheck disable=SC2086
    expect_fail "$store: unreadable info/exclude of a submodule refused" "$store" \
        "git warned while checking the source" no $keys

    # no false alarm: Gradle's own .gradle/ is ignored and never source
    setup "$GOOD_APK"
    mkdir -p "$REPO/.gradle/8.14/locked"
    echo "lock" > "$REPO/.gradle/8.14/locked/file.lock"
    shut "$REPO/.gradle/8.14/locked"
    # shellcheck disable=SC2086
    expect_ok "$store: unreadable directory in the ignored .gradle/ allowed" "$store" "$call" $keys

    # G2: git status, read-tree and update-index of the checks write an index; with core.hooksPath or
    # a hook in .git/hooks that ran post-index-change, code of the repository, during the check
    setup "$GOOD_APK"
    echo "$PATCHED_RAOP" > "$REPO/$SUB/lib/raop.c"
    touch -t 202001010000 "$REPO/receiver/build.gradle.kts" "$REPO/$SUB2/src/plist.c"
    hooks_everywhere
    # shellcheck disable=SC2086
    expect_ok "$store: hooks of the repository and its submodules not run, the build goes on" "$store" "$call" $keys
    if [ -e "$HOOK_MARK" ]; then
        echo "FAIL $store: a git hook ran during the checks:" >&2
        cat "$HOOK_MARK" >&2
        failures=$((failures + 1))
    else
        echo "ok   $store: no git hook ran during the checks"
    fi
    hook_fires "$REPO" receiver/build.gradle.kts
    hook_fires "$REPO/$SUB" README.md
    hook_fires "$REPO/$SUB2" src/plist.c

    # G3: origin points at a fork that has the tag, GitHub does not
    setup "$GOOD_APK"
    fork_with_tag
    git -C "$REPO" remote set-url origin "$FORK"
    # shellcheck disable=SC2086
    expect_fail "$store: tag only on the fork origin points at refused" "$store" \
        "tag v0.1.5 is not on $GITHUB at HEAD" no $keys

    # origin names GitHub, but url.<fork>.insteadOf in the repository's config sends git to the fork
    setup "$GOOD_APK"
    fork_with_tag
    git -C "$REPO" remote set-url origin "$GITHUB"
    git -C "$REPO" config "url.$FORK.insteadOf" "$GITHUB"
    # shellcheck disable=SC2086
    expect_fail "$store: url.insteadOf in .git/config sending the tag question to a fork refused" "$store" \
        "tag v0.1.5 is not on $GITHUB at HEAD" no $keys

    # the same through the developer's global config
    setup "$GOOD_APK"
    fork_with_tag
    git -C "$REPO" remote set-url origin "$GITHUB"
    printf '[url "%s"]\n\tinsteadOf = %s\n' "$FORK" "$GITHUB" > "$GLOBAL_CONFIG"
    # shellcheck disable=SC2086
    expect_fail "$store: url.insteadOf in the global config sending the tag question to a fork refused" "$store" \
        "tag v0.1.5 is not on $GITHUB at HEAD" no $keys GIT_CONFIG_GLOBAL="$GLOBAL_CONFIG"

    # the form of origin does not matter: ssh or https, the tag is on GitHub
    setup "$GOOD_APK"
    git -C "$REPO" remote set-url origin git@github.com:DerMerz/airrelay.git
    # shellcheck disable=SC2086
    expect_ok "$store: origin in ssh form, tag on GitHub, allowed" "$store" "$call" $keys

    setup "$GOOD_APK"
    git -C "$REPO" remote set-url origin "$GITHUB"
    # shellcheck disable=SC2086
    expect_ok "$store: origin in https form, tag on GitHub, allowed" "$store" "$call" $keys
done

# measured without effect, pinned so that it stays that way: diff.external and a diff driver's
# command are not run by git diff --quiet (git 2.49); the flag --no-ext-diff stays on every call anyway
setup "$GOOD_APK"
printf '*.c diff=x\n' > "$(git -C "$REPO/$SUB" rev-parse --absolute-git-dir)/info/attributes"
git -C "$REPO/$SUB" config diff.x.command true
git -C "$REPO/$SUB" config diff.external true
echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
# shellcheck disable=SC2046
expect_fail "play: edit in a submodule with diff.external and diff.<driver>.command refused" play \
    "submodule $SUB differs from its recorded commit" no $(all_keys)

# a replace ref inside a submodule: HEAD keeps the recorded hash, its tree has the edit
setup "$GOOD_APK"
echo "int raop = 666;" > "$REPO/$SUB/lib/raop.c"
git -C "$REPO/$SUB" add lib/raop.c
evil="$(git -C "$REPO/$SUB" commit-tree "$(git -C "$REPO/$SUB" write-tree)" -p HEAD -m evil)"
git -C "$REPO/$SUB" replace "$SUB_RECORDED" "$evil"
git -C "$REPO/$SUB" reset -q
unseen "$REPO/$SUB"
# shellcheck disable=SC2046
expect_fail "play: tree of a submodule's recorded commit swapped by git replace refused" play \
    "submodule $SUB" no $(all_keys)

# ident and working-tree-encoding: conversions before the comparison, like a filter
setup "$GOOD_APK"
printf 'lib/raop.c ident\n' > "$(git -C "$REPO/$SUB" rev-parse --absolute-git-dir)/info/attributes"
# shellcheck disable=SC2046
expect_fail "play: ident attribute in a submodule's info/attributes refused" play \
    "$SUB has files with a filter attribute or another conversion" no $(all_keys)

setup "$GOOD_APK"
printf '*.kts working-tree-encoding=ISO-8859-1\n' > "$REPO/.git/info/attributes"
expect_fail "amazon: working-tree-encoding attribute in the repository's info/attributes refused" amazon \
    "has files with a filter attribute or another conversion" no

# line endings: with core.autocrlf a staged CRLF file is stored as LF, git status calls it clean
setup "$GOOD_APK"
git -C "$REPO/$SUB2" config core.autocrlf true
printf 'int plist = 1;\r\n' > "$REPO/$SUB2/src/plist.c"
git -C "$REPO/$SUB2" add src/plist.c 2> /dev/null
unseen "$REPO/$SUB2"
# shellcheck disable=SC2046
expect_fail "play: CRLF in a submodule hidden by core.autocrlf refused" play \
    "$SUB2 has files whose line endings in the work tree differ from the index" no $(all_keys)

setup "$GOOD_APK"
printf '*.txt text eol=crlf\n' > "$REPO/.git/info/attributes"
sed 's/$/\r/' "$REPO/receiver/src/main/cpp/CMakeLists.txt" > "$SCRATCH/crlf.txt"
cp "$SCRATCH/crlf.txt" "$REPO/receiver/src/main/cpp/CMakeLists.txt"
git -C "$REPO" add receiver/src/main/cpp/CMakeLists.txt 2> /dev/null
unseen "$REPO"
expect_fail "amazon: CRLF in receiver/src hidden by a text eol=crlf attribute refused" amazon \
    "has files whose line endings in the work tree differ from the index" no

# positive control without the global excludes: the committed .gitignore alone keeps .claude/ out
setup "$GOOD_APK"
cp "$ROOT/.gitignore" "$REPO/.gitignore"
git -C "$REPO" commit -q -am "the real .gitignore"
git -C "$REPO" tag -f v0.1.5 > /dev/null
git -C "$REPO" push -q -f origin HEAD:refs/heads/main refs/tags/v0.1.5
mkdir -p "$REPO/.claude"
echo "{}" > "$REPO/.claude/settings.local.json"
expect_ok "amazon: untracked .claude/settings.local.json allowed, the committed .gitignore names .claude/" amazon \
    ":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"

# --- source: OpenSSL checked against its pinned SHA-256 (D3, 01.12.2026) --------------------------

# what the stand-in Gradle saw of earlier native builds when it started
cxx_seen() {
    if [ "$(cat "$FAKE/cxx.log" 2>/dev/null)" != "$1" ]; then
        echo "FAIL $2: Gradle saw '$(cat "$FAKE/cxx.log" 2>/dev/null)', expected '$1'" >&2
        failures=$((failures + 1))
    fi
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"

    # an earlier native build with an OpenSSL from another tarball: removed before Gradle starts
    setup "$GOOD_APK"
    old="$REPO/receiver/.cxx/RelWithDebInfo/old/arm64-v8a/third_party/openssl-cmake"
    mkdir -p "$old/openssl-build" "$old/openssl-prefix/src" "$REPO/receiver/build/intermediates/cxx/RelWithDebInfo"
    echo "not the pinned openssl" > "$old/openssl-prefix/src/openssl-3.4.4.tar.gz"
    echo "old" > "$REPO/receiver/build/intermediates/cxx/RelWithDebInfo/libold.so"
    quiet "$REPO"
    call=":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set"
    [ "$store" = amazon ] && call=":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"
    # shellcheck disable=SC2086
    expect_ok "$store: earlier native build with another OpenSSL is removed, not reused" "$store" "$call" $keys
    cxx_seen "cxx=absent intermediates=absent" "$store: earlier native build with another OpenSSL is removed, not reused"

    setup "$GOOD_APK"
    echo "openssl from somewhere else" > "$FAKE/openssl-content"
    # shellcheck disable=SC2086
    expect_fail "$store: OpenSSL tarball with another SHA-256 refused after the build" "$store" \
        "has SHA-256 .*pins $OPENSSL_PIN" yes $keys

    setup "$GOOD_APK"
    echo "armeabi-v7a" > "$FAKE/openssl-skip"
    # shellcheck disable=SC2086
    expect_fail "$store: no OpenSSL tarball for one ABI refused" "$store" \
        "no OpenSSL tarball for armeabi-v7a" yes $keys

    setup "$GOOD_APK"
    sed -i '' '/OPENSSL_BUILD_HASH/d' "$REPO/receiver/src/main/cpp/CMakeLists.txt"
    git -C "$REPO" commit -q -am "no pin"
    git -C "$REPO" tag -f v0.1.5 > /dev/null
    git -C "$REPO" push -q -f origin HEAD:refs/heads/main refs/tags/v0.1.5
    # shellcheck disable=SC2086
    expect_fail "$store: CMakeLists.txt without the OpenSSL pin refused" "$store" \
        "pins no SHA-256 for OpenSSL" no $keys
done

# the real CMakeLists.txt pins what OpenSSL publishes for 3.4.4 (openssl.org and GitHub release,
# both read 01.12.2026), on exactly one line
pins="$(grep -c "^set(OPENSSL_BUILD_HASH \"$OPENSSL_PUBLISHED\" CACHE STRING \"\" FORCE)$" "$ROOT/receiver/src/main/cpp/CMakeLists.txt" || true)"
version="$(grep -c '^set(OPENSSL_BUILD_VERSION "3.4.4" CACHE STRING "" FORCE)$' "$ROOT/receiver/src/main/cpp/CMakeLists.txt" || true)"
if [ "$pins" = 1 ] && [ "$version" = 1 ] && [ "$(grep -c 'OPENSSL_BUILD_HASH "' "$ROOT/receiver/src/main/cpp/CMakeLists.txt")" = 1 ]; then
    echo "ok   CMakeLists.txt pins the published SHA-256 of OpenSSL 3.4.4"
else
    echo "FAIL CMakeLists.txt pins the published SHA-256 of OpenSSL 3.4.4 (pin lines $pins, version lines $version)" >&2
    failures=$((failures + 1))
fi

# The reuse check of our CMake module, run by the SDK's cmake: an earlier openssl-build is reused
# only next to the tarball with the pinned SHA-256 (openssl-cmake itself would reuse anything).
# reuse <name> <expected rc 0|1> <message or ""> <setup: none|good|wrong|missing> [hash]
reuse() {
    local name="$1" want="$2" message="$3" state="$4" hash="${5-$OPENSSL_PIN}" dir="$SCRATCH/reuse" rc=0
    rm -rf "$dir"
    mkdir -p "$dir/openssl-prefix/src"
    [ "$state" = none ] || mkdir -p "$dir/openssl-build"
    [ "$state" = good ] && printf '%s\n' "$OPENSSL_CONTENT" > "$dir/openssl-prefix/src/openssl-3.4.4.tar.gz"
    [ "$state" = wrong ] && echo "another openssl" > "$dir/openssl-prefix/src/openssl-3.4.4.tar.gz"
    printf 'include("%s")\nairrelay_check_openssl_reuse("%s" "3.4.4" "%s")\n' \
        "$ROOT/receiver/src/main/cpp/cmake/OpenSSLReuseCheck.cmake" "$dir" "$hash" > "$SCRATCH/reuse.cmake"
    if [ ! -x "$REAL_CMAKE" ]; then
        echo "FAIL $name: cmake not found at $REAL_CMAKE (AIRRELAY_TEST_CMAKE names another)" >&2
        failures=$((failures + 1))
        return
    fi
    "$REAL_CMAKE" -P "$SCRATCH/reuse.cmake" > "$SCRATCH/reuse.out" 2>&1 || rc=$?
    if { [ "$want" = 0 ] && [ "$rc" = 0 ]; } || { [ "$want" = 1 ] && [ "$rc" != 0 ] && grep -q -- "$message" "$SCRATCH/reuse.out"; }; then
        echo "ok   $name"
    else
        echo "FAIL $name: exit code $rc" >&2
        cat "$SCRATCH/reuse.out" >&2
        failures=$((failures + 1))
    fi
}
reuse "cmake: no earlier OpenSSL build, nothing to check" 0 "" none
reuse "cmake: earlier OpenSSL build next to the pinned tarball reused" 0 "" good
reuse "cmake: earlier OpenSSL build from another tarball refused" 1 "pinned is" wrong
reuse "cmake: earlier OpenSSL build without its tarball refused" 1 "the tarball it was built from" missing
reuse "cmake: no SHA-256 pinned refused" 1 "OPENSSL_BUILD_HASH is not set to a SHA-256" none ""
reuse "cmake: a shortened SHA-256 refused" 1 "OPENSSL_BUILD_HASH is not set to a SHA-256" none "${OPENSSL_PIN:0:63}"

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

# --- source: changed after the check, filters before the first status, special files (H1, H2, H3, 01.12.2026)

# H1, the finding A1d: core.fsmonitor in a submodule names a program that writes into a file of the
# repository after the repository was found clean. Git outside gitc ran it (ls-files -v, apply
# --cached); with core.fsmonitor=false in the environment of the script no git call runs it.
FSM_MARK="$SCRATCH/fsmonitor-ran"
FSM_WRITER="$SCRATCH/fsmonitor-writer"
printf '#!/bin/bash\necho ran >> "%s"\necho "// fremd" >> "%s"\nprintf "token\\0"\n' \
    "$FSM_MARK" "$REPO/receiver/build.gradle.kts" > "$FSM_WRITER"
chmod +x "$FSM_WRITER"
# on_ls_remote <command>: runs while the build asks GitHub for the tag, after the first check
on_ls_remote() {
    printf '#!/bin/bash\n%s\n' "$1" > "$FAKE/on-ls-remote"
    chmod +x "$FAKE/on-ls-remote"
}
# h2_filter <directory> <pattern> <committed copy>: a clean filter that prints the committed text and
# deletes its own attribute line, as in the finding A2c; it leaves a mark when it runs
H2_MARK="$SCRATCH/filter-ran"
h2_filter() {
    local attributes
    attributes="$(git -C "$1" rev-parse --absolute-git-dir)/info/attributes"
    mkdir -p "$(dirname "$attributes")"
    printf '%s filter=gone\n' "$2" > "$attributes"
    printf '#!/bin/bash\necho ran >> "%s"\nrm -f "%s"\ncat "%s"\n' "$H2_MARK" "$attributes" "$3" > "$SCRATCH/filter-gone"
    chmod +x "$SCRATCH/filter-gone"
    git -C "$1" config filter.gone.clean "$SCRATCH/filter-gone"
    rm -f "$H2_MARK"
}
not_run() {
    if [ -e "$2" ]; then
        echo "FAIL $1: the program of the attack ran during the build" >&2
        failures=$((failures + 1))
    fi
}
checked_again() {
    if ! grep -q "checking the source again right before Gradle" "$SCRATCH/out.txt"; then
        echo "FAIL $1: the refusal did not come from the check right before Gradle" >&2
        failures=$((failures + 1))
    fi
}

for store in play amazon; do
    keys=""
    [ "$store" = play ] && keys="$(all_keys)"
    call=":receiver:assembleAmazonRelease --console=plain REQUIRE=1 PW=set"
    [ "$store" = play ] && call=":receiver:assemblePlayRelease :receiver:bundlePlayRelease --console=plain REQUIRE=1 PW=set"

    # H1, A1d: the program would run, shown first in a copy of the checkout, so the case proves something
    setup "$GOOD_APK"
    git -C "$REPO/$SUB" config core.fsmonitor "$FSM_WRITER"
    rm -f "$FSM_MARK"
    git -C "$REPO/$SUB" ls-files -v > /dev/null
    if [ ! -s "$FSM_MARK" ] || [ -z "$(git -C "$REPO" status --porcelain -- receiver/build.gradle.kts)" ]; then
        echo "FAIL test setup: the fsmonitor of $SUB does not run on ls-files -v, the case proves nothing" >&2
        failures=$((failures + 1))
    fi
    git -C "$REPO" checkout -q -- receiver/build.gradle.kts
    rm -f "$FSM_MARK"
    # shellcheck disable=SC2086
    expect_ok "$store: core.fsmonitor of a submodule that writes into the tree is never run" "$store" "$call" $keys
    not_run "$store: core.fsmonitor of a submodule" "$FSM_MARK"

    # H1: a file of the repository changed after the first check, while the build asks GitHub
    setup "$GOOD_APK"
    on_ls_remote "echo '// fremd' >> '$REPO/receiver/build.gradle.kts'"
    # shellcheck disable=SC2086
    expect_fail "$store: file changed after the first check refused by the check right before Gradle" "$store" \
        "uncommitted changes" no $keys
    checked_again "$store: file changed after the first check"

    # H2, A2c: the filter would hide the edit and remove its own trace; the attributes are checked
    # before git status runs it
    setup "$GOOD_APK"
    cp "$REPO/receiver/build.gradle.kts" "$SCRATCH/gradle.committed"
    sed -i '' 's/^android {/androiX {/' "$REPO/receiver/build.gradle.kts"
    h2_filter "$REPO" '*.kts' "$SCRATCH/gradle.committed"
    # shellcheck disable=SC2086
    expect_fail "$store: clean filter that deletes its own attribute refused before git status runs it" "$store" \
        "has files with a filter attribute" no $keys
    not_run "$store: clean filter that deletes its own attribute" "$H2_MARK"

    # H3: git status does not list a FIFO, the build would read from it
    setup "$GOOD_APK"
    mkfifo "$REPO/receiver/src/amazon/assets/feed.pem"
    # shellcheck disable=SC2086
    expect_fail "$store: FIFO in receiver/src refused" "$store" "special files (FIFO, socket or device) in receiver/src" no $keys
done

# H1: a file of a submodule changed after the first check
setup "$GOOD_APK"
on_ls_remote "echo 'int plist = 9;' > '$REPO/$SUB2/src/plist.c'"
# shellcheck disable=SC2046
expect_fail "play: submodule file changed after the first check refused by the check right before Gradle" play \
    "submodule $SUB2 differs from its recorded commit" no $(all_keys)
checked_again "play: submodule file changed after the first check"

# H1: HEAD moved after the tag check (a commit on top, the tree clean again)
setup "$GOOD_APK"
on_ls_remote "'$REAL_GIT' -C '$REPO' commit -q --allow-empty -m later"
# shellcheck disable=SC2046
expect_fail "play: HEAD moved after the tag check refused by the check right before Gradle" play \
    "HEAD moved from" no $(all_keys)

# H2 in a submodule: its attributes are checked before any status runs there
setup "$GOOD_APK"
git -C "$REPO/$SUB2" show HEAD:src/plist.c > "$SCRATCH/plist.committed"
echo "int plist = 7;" > "$REPO/$SUB2/src/plist.c"
h2_filter "$REPO/$SUB2" '*.c' "$SCRATCH/plist.committed"
# shellcheck disable=SC2046
expect_fail "play: clean filter in a submodule that deletes its own attribute refused before git status runs it" play \
    "$SUB2 has files with a filter attribute" no $(all_keys)
not_run "play: clean filter in a submodule" "$H2_MARK"

# H3 in a submodule
setup "$GOOD_APK"
mkfifo "$REPO/$SUB/lib/feed.h"
# shellcheck disable=SC2046
expect_fail "play: FIFO in a submodule refused" play "special files (FIFO, socket or device) in receiver/src" no $(all_keys)

if [ "$failures" != 0 ]; then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "all checks passed"

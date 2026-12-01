#!/bin/bash
# Store build: signed with the upload key, checked before it is handed out.
#
#   tools/build_release.sh [amazon|play]     (default: amazon)
#
# Both stores: the source must be a clean commit (no changed or untracked file, every submodule at
# its recorded commit, untouched or exactly as the build's own patches leave it) tagged
# v<versionName>, and that tag must be on github.com/DerMerz/airrelay pointing at the same commit,
# whatever origin points at. The GPL source of a store version is exactly that public tag. There is
# no switch around this check.
#
# play: builds the release APK and AAB of the Play flavour. The upload key comes from the
# environment only (AIRRELAY_UPLOAD_KEYSTORE, AIRRELAY_UPLOAD_KEYSTORE_PASSWORD,
# AIRRELAY_UPLOAD_KEY_ALIAS, AIRRELAY_UPLOAD_KEY_PASSWORD); a missing value stops the build.
# Fails if either file is signed with the Android debug certificate or anything but the upload
# key (the certificate below, fixed in this file, never taken from the environment).
#
# amazon:
# Reads the keystore password from the macOS keychain (service airrelay-upload-keystore,
# account kevin). Fails if the upload key is missing instead of falling back to the debug
# key, if the APK is signed with anything else, if a test file for the App Tester ended up
# inside, if Amazon's public key (AppstoreAuthenticationKey.pem) is missing, or if the playfair
# helper program is not in the APK for both ABIs.
#
# tools/test_build_release.sh checks every refusal in a throwaway repository, without Gradle.
set -euo pipefail
cd "$(dirname "$0")/.."

STORE="${1:-amazon}"
if [ "$STORE" != amazon ] && [ "$STORE" != play ]; then
    echo "usage: $0 [amazon|play]" >&2
    exit 2
fi

# git takes the repository, its index and its objects from the environment before any setting
# applies: with GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE or the rest of git's own list
# (git rev-parse --local-env-vars) exported, every check below, the submodules included, would
# look at another tree than the one Gradle builds. Replace refs (git replace) keep the hash of HEAD,
# so the tag check passes, while status, diff and ls-tree read the tree that replaces it
# (F2, 01.12.2026, both measured with git 2.49).
# shellcheck disable=SC2046
unset $(git rev-parse --local-env-vars)
export GIT_NO_REPLACE_OBJECTS=1
# Hooks are code of the repository, of a submodule or of the developer (core.hooksPath, .git/hooks).
# git status, read-tree and update-index below write an index and so run post-index-change; a check
# must not run code that is not part of it. Set through the environment, after the unset above, so it
# holds for every git call of this script, gitc or not (G2, 01.12.2026, measured with git 2.49: status,
# read-tree and update-index each ran the hook, with this setting none did).
# core.fsmonitor is code of the same kind: a program named there (in the repository, a submodule or
# ~/.gitconfig) runs on git ls-files -v, git apply --cached and every status, and could change a file
# after it was checked. gitc sets it to false as well, this covers the git calls outside gitc too
# (H1, 01.12.2026, measured with git 2.49: ls-files -v in a submodule ran it, with this setting not).
export GIT_CONFIG_COUNT=2 GIT_CONFIG_KEY_0=core.hooksPath GIT_CONFIG_VALUE_0=/dev/null \
    GIT_CONFIG_KEY_1=core.fsmonitor GIT_CONFIG_VALUE_1=false
# Clean and smudge filters are not switched off the same way: their names are free, and
# core.attributesFile=/dev/null would only hide that one file from the filter check while
# .git/info/attributes stays in force. Instead every attribute is read (check-attr, no filter runs)
# before the first git status, and a filter attribute stops the build (H2, check_source).
# core.worktree in .git/config points git at another directory: status then reports that one,
# clean, while Gradle builds this one (F2).
if ! top="$(git rev-parse --show-toplevel 2>/dev/null)" || [ "$top" != "$(pwd -P)" ]; then
    echo "FAIL: git checks ${top:-no work tree}, not $(pwd -P) (core.worktree in .git/config); the checks below would look at another directory than the one the build reads" >&2
    echo "next step: git config --unset core.worktree, then build again" >&2
    exit 1
fi
# A directory git cannot read is a directory git cannot check: with 0311 (no read bit) git status
# and git ls-files only warn on stderr and report the tree as clean, rc 0, while clang and Gradle
# open a file inside it by its name (G1, 01.12.2026, measured with git 2.49). So before any check,
# every path the build may read must be readable: all of receiver/src (the submodules included) and
# the rest of the tree, except .git and the build output the committed .gitignore names (Gradle and
# CMake write them, nothing there is source). A directory needs read and search permission, a file
# read permission; symbolic links are left to what they point at. find's own errors count as well.
# The second net is in gitc below: any warning of git while it checks stops the build.
unreadable_paths() {
    local err list rc=0
    err="$(mktemp)"
    list="$(find . \( -name .git -o \( \( -name build -o -name .gradle -o -name .cxx -o -name .kotlin \
        -o -name .idea -o -name .claude -o -name __pycache__ \) ! -path './receiver/src/*' \) \) -prune \
        -o -print0 2>"$err" \
        | xargs -0 bash -c 'for f; do [ -L "$f" ] || { [ -r "$f" ] && { [ ! -d "$f" ] || [ -x "$f" ]; }; } || printf "%s\n" "$f"; done' _)" \
        || rc=$?
    [ -z "$list" ] || printf '%s\n' "$list"
    cat "$err"
    rm -f "$err"
    [ "$rc" = 0 ] || echo "(find or the check of the paths ended with exit code $rc)"
}
# A FIFO, socket or device file is not listed by git status at all, while the build opens it by its
# name and reads whatever a running process writes into it. None belongs into receiver/src (the
# submodules are inside it), so any of them stops the build (H3, 01.12.2026). Left out is only the
# .git of a submodule, like above: git keeps its own sockets there (fsmonitor--daemon.ipc), the build
# reads nothing in it.
check_readable() {
    local unreadable special
    unreadable="$(unreadable_paths)"
    if [ -n "$unreadable" ]; then
        echo "FAIL: unreadable paths in the tree; git cannot see what is inside them, the build can still read files there:" >&2
        echo "$unreadable" >&2
        echo "next step: give them back read and search permission (chmod u+rwX <pfad>), then build again; git status then shows what is in them" >&2
        exit 1
    fi
    special="$(find receiver/src -name .git -prune -o ! -type f ! -type d ! -type l -print 2>&1 || echo "(find ended with exit code $?)")"
    if [ -n "$special" ]; then
        echo "FAIL: special files (FIFO, socket or device) in receiver/src; git status does not list them, the build would read whatever is written into them:" >&2
        echo "$special" >&2
        echo "next step: remove them (rm <pfad>), then build again" >&2
        exit 1
    fi
}
check_readable

# Amazon's public key: dropped into ../store/amazon/ from the developer console, taken over
# into the app's assets here (it is public, it belongs into the repository). Before the source
# check on purpose: a key taken over changes the tree, so the build stops until it is committed.
PEM_SRC=../store/amazon/AppstoreAuthenticationKey.pem
PEM_DST=receiver/src/amazon/assets/AppstoreAuthenticationKey.pem
if [ "$STORE" = amazon ] && [ -f "$PEM_SRC" ] && ! cmp -s "$PEM_SRC" "$PEM_DST"; then
    mkdir -p "$(dirname "$PEM_DST")"
    cp "$PEM_SRC" "$PEM_DST"
    echo "taken over: $PEM_SRC -> $PEM_DST (commit and tag it, then build again)"
fi

# The source of a store build: a clean commit, tagged v<versionName>, the tag public on github.com/DerMerz/airrelay.
VERSION_NAME="$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' receiver/build.gradle.kts)"
TAG="v$VERSION_NAME"
if [ -z "$VERSION_NAME" ]; then
    echo "FAIL: no versionName in receiver/build.gradle.kts" >&2
    exit 1
fi
# A file marked skip-worktree (S in git ls-files -v) or assume-unchanged (a lower-case letter)
# looks clean to git status whatever is in it, and the build packages what is in it. Neither flag
# has a place in a release checkout, so every one of them stops the build; checked here for this
# repository and below for every submodule (D1, 01.12.2026).
hidden_by_flags() {
    git -C "$1" ls-files -v | LC_ALL=C grep -E '^([[:lower:]]|S) ' | cut -c3- || true
}
refuse_hidden() {
    echo "FAIL: $1 has files marked skip-worktree or assume-unchanged; git status does not show what is changed in them, the build would package it:" >&2
    echo "$2" >&2
    # Two calls, not one: given both options at once, git update-index clears only the
    # assume-unchanged mark and leaves skip-worktree set (measured with git 2.49, 01.12.2026).
    echo "next step: for each file listed, run these two calls, one after the other:" >&2
    echo "  git -C $1 update-index --no-skip-worktree <datei>" >&2
    echo "  git -C $1 update-index --no-assume-unchanged <datei>" >&2
    echo "(not as one call: git update-index --no-skip-worktree --no-assume-unchanged <datei> clears only assume-unchanged), then build again; git status then shows what is in the file" >&2
    exit 1
}
# Every git status, diff and ls-files of these checks runs through gitc: settings of the repository,
# of a submodule or of the developer (~/.gitconfig) that make git report a changed tree as clean are
# set back to git's own defaults for the check (E1, 01.12.2026, each one measured with git 2.49):
#   status.showUntrackedFiles=no   a new file is not listed (the flag --untracked-files=all is set too)
#   core.fsmonitor                 a monitor that reports nothing changed hides an edited file
#   core.untrackedCache            the cache of untracked files is skipped, the directories are read
#   core.checkStat=minimal, core.trustctime=false
#                                  an edit of the same length with the old mtime put back is not seen
#   core.fileMode=false            a changed executable bit is not seen
#   diff.<driver>.textconv         with an attribute diff=<driver>, git diff --quiet compares the
#                                  converted text, so a converter that prints the same for both sides
#                                  hides an edit; every git diff below therefore takes --no-textconv
#                                  --no-ext-diff (also against diff.external and diff.<driver>.command).
#                                  git status does not use either (F1, 01.12.2026)
# Checked and without effect on these checks: diff.ignoreSubmodules and submodule.<name>.ignore
# (every submodule is compared on its own below, `git submodule status` still prints "+"),
# status.showUntrackedFiles inside a submodule (overridden here as well). core.excludesFile and
# .git/info/exclude are handled by the check of ignored files below, filter attributes by their own.
# Anything git writes to stderr during a check stops the build: its warnings ("could not open
# directory", "unable to access '.git/info/exclude'") come with exit code 0 and mean that git did not
# see everything (G1, 01.12.2026). Called in a pipeline or in $(...), exit leaves only that subshell;
# the failing pipeline then stops the script through set -e and pipefail, so gitc is never used
# inside a test like [ -n "$(gitc ...)" ], which would swallow the failure.
gitc() {
    local err rc=0
    err="$(mktemp)"
    git -c status.showUntrackedFiles=all -c core.fsmonitor=false -c core.untrackedCache=false \
        -c core.checkStat=default -c core.trustctime=true -c core.fileMode=true "$@" 2>"$err" || rc=$?
    if [ -s "$err" ]; then
        echo "FAIL: git warned while checking the source (git $*); a warning means git did not see everything the build reads:" >&2
        cat "$err" >&2
        rm -f "$err"
        echo "next step: fix what git names (permissions of a file or directory, a broken setting), then build again" >&2
        exit 1
    fi
    rm -f "$err"
    return "$rc"
}
# Finder's .DS_Store is the one ignored or untracked file allowed in the sources and in a submodule:
# neither the compilers, CMake's globs nor aapt read it. Only a file with exactly that name passes,
# not a directory of that name (git lists the files in it, or the directory with a trailing slash)
# and not a name that merely starts with it (.DS_Store_x.kt). The anchor $ is what decides (E2).
without_ds_store() { LC_ALL=C grep -vE '(^|/)\.DS_Store$' || true; }
# A clean filter (attribute filter=<name> from .gitattributes, .git/info/attributes or
# core.attributesFile) decides what git compares: one that prints the committed text makes git diff
# report an edited file as unchanged, while the build reads the edited file. Neither this repository
# nor a submodule uses one, so any filter attribute stops the build (E1, 01.12.2026).
# The same holds for the two other conversions git applies before it compares (F1, 01.12.2026,
# measured with git 2.49): ident collapses "$Id: <anything> $" to "$Id$", so code written inside
# it is invisible to status and diff once staged; working-tree-encoding compares the re-encoded
# text. Neither is used anywhere in the tree either.
filtered() {
    gitc -C "$1" ls-files -z | gitc -C "$1" check-attr --stdin -z filter ident working-tree-encoding \
        | tr '\0' '\n' | paste - - - | awk -F'\t' '$3 != "unspecified" && $3 != "unset" { print $1 " (" $2 "=" $3 ")" }'
}
refuse_filtered() {
    echo "FAIL: $1 has files with a filter attribute or another conversion git applies before it compares (ident, working-tree-encoding); git compares the converted text, not the file the build reads:" >&2
    echo "$2" >&2
    echo "next step: remove that line from .git/info/attributes (or from the file core.attributesFile names), then build again" >&2
    exit 1
}
# Line endings are the one conversion the tree uses (libplist: * text=auto): with core.autocrlf or a
# text/eol attribute git compares a file after turning CRLF into LF, so a file whose line endings
# were changed, staged or not, looks clean while the build reads other bytes than the tag holds.
# ls-files --eol shows both sides as they are: i/ the index, w/ the work tree. A file missing from
# the work tree (empty w/) is left to the checks of changed files (F1, 01.12.2026).
eol_changed() {
    gitc -C "$1" ls-files --eol | awk '{ i = substr($1, 3); w = substr($2, 3) } i != "" && w != "" && i != w'
}
refuse_eol() {
    echo "FAIL: $1 has files whose line endings in the work tree differ from the index; git compares them after converting the line endings (core.autocrlf, core.eol or a text/eol attribute), the build reads them as they are:" >&2
    echo "$2" >&2
    echo "next step: check core.autocrlf, core.eol and .git/info/attributes in $1, restore each file listed from the index (git -C $1 checkout -- <datei>), then build again" >&2
    exit 1
}
# All checks of the source, in one function: they run once before the tag check and again right
# before Gradle, so a file changed after the first round (by a program git or anything else ran in
# the meantime) is still found before the build reads it (H1, 01.12.2026).
check_source() {
    # local: called from inside build_play as well, whose own variables (expected) must stay as they are
    local hidden with_filter eol type recorded path dirty ignored_src local_only substatus off sub_top \
        actual ignored changed expected same patch extra
    hidden="$(hidden_by_flags .)"
    [ -z "$hidden" ] || refuse_hidden . "$hidden"
    # The attributes come first, for this repository and every submodule, before any git status:
    # status runs the clean filter an attribute names, and a filter that prints the committed text
    # and deletes its own attribute line leaves nothing for a check after it to find. check-attr
    # and ls-files --eol run no filter (H2, 01.12.2026, measured with git 2.49). The submodules are
    # checked out, at their recorded commit and their own work tree, before their attributes count.
    with_filter="$(filtered .)"
    [ -z "$with_filter" ] || refuse_filtered . "$with_filter"
    eol="$(eol_changed .)"
    [ -z "$eol" ] || refuse_eol . "$eol"
    # The native sources (UxPlay and the rest of receiver/src/main/cpp/third_party) are submodules,
    # and the GPL source of a store version is the tag: each one must be checked out at exactly the
    # commit the tag records.
    # "+" (initialised, at another commit) and "U" (conflict) in `git submodule status` stop the build.
    # "-" (never initialised in .git/config) is allowed: on the development machine every submodule is
    # a clone of its own that was never registered, and for those "-" prints the recorded commit, not
    # the one checked out, so it proves nothing either way (a checkout at another commit also shows
    # "-", tested 01.12.2026). What decides is the direct comparison after it, which holds in every
    # state: the directory is a checkout of its own, its HEAD is the recorded commit, and its files are
    # either untouched or exactly what the build's own patches make of them before every native build
    # (receiver/src/main/cpp/patches/<name>/*.patch, task applyUxplayPatches).
    # git submodule status compares only the commit each submodule is at (diff-files with
    # --ignore-submodules=dirty), it runs no status inside a submodule and so none of its filters
    # (measured with git 2.49, 01.12.2026), which is why it may come before their attributes.
    if ! substatus="$(git submodule status)"; then
        echo "FAIL: git submodule status failed; the submodules cannot be checked" >&2
        exit 1
    fi
    if off="$(grep -E '^[+U]' <<<"$substatus")"; then
        echo "FAIL: submodule off its recorded commit (git submodule update):" >&2
        echo "$off" >&2
        exit 1
    fi
    while read -r _ type recorded path; do
        [ "$type" = commit ] || continue
        # without a .git of its own, git -C would answer for this repository instead
        if [ ! -e "$path/.git" ] || [ -n "$(git -C "$path" rev-parse --show-prefix 2>/dev/null || echo none)" ]; then
            echo "FAIL: submodule $path is not checked out (git submodule update --init)" >&2
            exit 1
        fi
        # core.worktree in the submodule's git config points git at another directory: status and diff
        # then report a clean copy while the native build reads $path, and --show-prefix above stays
        # empty. A submodule whose .git is a file has core.worktree set by git itself, to $path (F2).
        sub_top="$(git -C "$path" rev-parse --show-toplevel)"
        if [ "$sub_top" != "$(cd "$path" && pwd -P)" ]; then
            echo "FAIL: git checks $sub_top for submodule $path (core.worktree in its git config); the checks would look at another directory than the one the native build reads" >&2
            echo "next step: set core.worktree in the git config of $path back to that directory (git -C $path config core.worktree \"\$(cd $path && pwd -P)\"), then build again" >&2
            exit 1
        fi
        actual="$(git -C "$path" rev-parse HEAD)"
        if [ "$actual" != "$recorded" ]; then
            echo "FAIL: submodule $path is at $actual, but the tag records $recorded" >&2
            exit 1
        fi
        hidden="$(hidden_by_flags "$path")"
        [ -z "$hidden" ] || refuse_hidden "$path" "$hidden"
        with_filter="$(filtered "$path")"
        [ -z "$with_filter" ] || refuse_filtered "$path" "$with_filter"
        eol="$(eol_changed "$path")"
        [ -z "$eol" ] || refuse_eol "$path" "$eol"
    done < <(git ls-tree -r HEAD)
    # Submodules are left out here and checked below, one rule for every state they can be in.
    dirty="$(gitc status --porcelain --untracked-files=all --ignore-submodules=all -- .)"
    if [ -n "$dirty" ]; then
        echo "FAIL: uncommitted changes; a store build comes from a clean, tagged commit" >&2
        echo "$dirty" >&2
        exit 1
    fi
    # An ignored file in the sources is compiled or packaged like a tracked one (Gradle and CMake read
    # the directories, not git), so one hidden through .git/info/exclude would ship unseen. Only
    # Finder's .DS_Store is allowed: .gitignore names it, and neither the compilers nor aapt read it.
    ignored_src="$(gitc status --porcelain --ignored=matching --untracked-files=all --ignore-submodules=all -- receiver/src \
        | { grep '^!! ' || true; } | cut -c4- | without_ds_store)"
    if [ -n "$ignored_src" ]; then
        echo "FAIL: ignored files in receiver/src; the build would compile or package them although git does not show them:" >&2
        echo "$ignored_src" >&2
        echo "next step: move them out of receiver/src (or commit them if they belong to the app), and check .git/info/exclude, then build again" >&2
        exit 1
    fi
    # Outside receiver/src only the committed .gitignore files may hide an untracked file (build output,
    # .gradle, local.properties). .git/info/exclude and core.excludesFile belong to one machine and not to
    # the tag, and a file they hide is not shown by git status at all; Gradle still reads some of them
    # (buildSrc/, gradle.properties). ls-files with only --exclude-per-directory reads neither (E1).
    local_only="$(gitc ls-files --others --exclude-per-directory=.gitignore)"
    if [ -n "$local_only" ]; then
        echo "FAIL: untracked files hidden only by .git/info/exclude or core.excludesFile; git status does not show them, the build may read them:" >&2
        echo "$local_only" >&2
        echo "next step: remove them (or commit them, or name them in the committed .gitignore if they are build output), then build again" >&2
        exit 1
    fi
    while read -r _ type recorded path; do
        [ "$type" = commit ] || continue
        # An ignored file (.gitignore of the submodule, its info/exclude, the global excludes) is read
        # by the native build like any other: CMakeLists.txt globs UxPlay/lib/*.c and *.h, and an
        # #include finds a header there first. Neither the patches nor the build create files inside a
        # submodule (the patches change existing files only, the build writes to receiver/.cxx and
        # receiver/build), so the only exception is Finder's .DS_Store (D4, E2, 01.12.2026).
        ignored="$(gitc -C "$path" status --porcelain --ignored=matching --untracked-files=all \
            | { grep '^!! ' || true; } | cut -c4- | without_ds_store)"
        if [ -n "$ignored" ]; then
            echo "FAIL: submodule $path has ignored files; the native build reads them although git does not show them:" >&2
            echo "$ignored" >&2
            echo "next step: remove them from $path (and the line in its .git/info/exclude that hides them), then build again" >&2
            exit 1
        fi
        # The submodule's own index must be the recorded commit as well. The native patch step
        # (applyUxplayPatches) restores the files it patches from that index (git checkout --) before
        # it applies the patches, so a staged change, or a file taken out with git rm --cached, would
        # end up in the build while the working tree looks exactly right.
        if ! gitc -C "$path" diff --cached --quiet --no-textconv --no-ext-diff HEAD; then
            echo "FAIL: submodule $path has staged changes in its own index; the native patch step restores files from that index, so they would end up in the build" >&2
            gitc -C "$path" diff --cached --name-status --no-textconv --no-ext-diff HEAD >&2
            echo "next step: git -C $path reset -q   (sets the index back to the recorded commit, leaves the files as they are), then build again" >&2
            exit 1
        fi
        # Either untouched, or exactly the recorded commit with the build's patches applied the way
        # applyUxplayPatches applies them (sorted, --unidiff-zero). Built in a separate index, so
        # neither the submodule nor its own index is changed by the check.
        # A .DS_Store from Finder is left out of both sides, nothing else (E2).
        changed="$(gitc -C "$path" status --porcelain --untracked-files=all | without_ds_store)"
        if [ -n "$changed" ]; then
            expected="$(mktemp -d)"
            export GIT_INDEX_FILE="$expected/index"
            same=no
            if git -C "$path" read-tree HEAD; then
                same=yes
                for patch in "$PWD/receiver/src/main/cpp/patches/$(basename "$path")"/*.patch; do
                    [ -f "$patch" ] || continue
                    git -C "$path" apply --cached --unidiff-zero "$patch" || same=no
                done
                gitc -C "$path" update-index -q --refresh || true
                gitc -C "$path" diff --quiet --no-textconv --no-ext-diff || same=no
                extra="$(gitc -C "$path" ls-files --others --exclude-standard | without_ds_store)"
                [ -z "$extra" ] || same=no
            fi
            unset GIT_INDEX_FILE
            rm -f "$expected/index"
            rmdir "$expected"
            if [ "$same" != yes ]; then
                echo "FAIL: submodule $path differs from its recorded commit with the build's patches applied" >&2
                gitc -C "$path" status --porcelain --untracked-files=all >&2
                if [ -d "$PWD/receiver/src/main/cpp/patches/$(basename "$path")" ]; then
                    echo "next step: if the tag brings a patch the last native build has not applied yet, run the native patch step once (./gradlew :receiver:applyUxplayPatches, it resets the patched files and applies every patch of the tag) and build again; any other change, undo it in $path" >&2
                else
                    echo "next step: this submodule has no patches of the build, undo the change in $path (git -C $path status shows it) and build again" >&2
                fi
                exit 1
            fi
        fi
    done < <(git ls-tree -r HEAD)
}
check_source
head="$(git rev-parse HEAD)"
tags="$(git tag --points-at HEAD)"
if ! grep -qxF "$TAG" <<<"$tags"; then
    echo "FAIL: HEAD is not tagged $TAG (git tag $TAG && git push https://github.com/DerMerz/airrelay.git $TAG)" >&2
    exit 1
fi
# The tag must be on the public repository itself, whatever origin is called or points at (https or
# ssh, a fork, a local mirror). Asked from outside the repository and with neither the global nor
# the system config, so no url.<base>.insteadOf, core.sshCommand or http setting of the repository or
# of the developer can send the question to another server; GIT_SSL_NO_VERIFY is dropped for it as
# well. The address is fixed here, never taken from the environment (G3, 01.12.2026).
PUBLIC_REPO=https://github.com/DerMerz/airrelay.git
origin_url="$(git remote get-url origin 2>/dev/null || echo "(no origin)")"
if ! remote="$(cd / && env -u GIT_SSL_NO_VERIFY -u GIT_SSL_CAINFO -u GIT_SSL_CAPATH GIT_CONFIG_GLOBAL=/dev/null \
    GIT_CONFIG_NOSYSTEM=1 GIT_TERMINAL_PROMPT=0 git ls-remote --tags "$PUBLIC_REPO")"; then
    echo "FAIL: $PUBLIC_REPO not reachable; the tag $TAG must be public before a store build" >&2
    exit 1
fi
if ! awk -v h="$head" -v t="refs/tags/$TAG" '$1 == h && ($2 == t || $2 == t "^{}") { f = 1 } END { exit !f }' <<<"$remote"; then
    echo "FAIL: tag $TAG is not on $PUBLIC_REPO at HEAD $head (origin is $origin_url; push the tag there: git push $PUBLIC_REPO $TAG)" >&2
    exit 1
fi

# OpenSSL comes as a tarball from mirror.viaduck.org and is checked against the SHA-256 pinned in
# CMakeLists.txt. An OpenSSL left in receiver/.cxx by an earlier build is reused by openssl-cmake
# without any check, so a store build starts without one and downloads and checks it anew; after
# the build every tarball it used is compared with the pin (D3, 01.12.2026).
OPENSSL_PIN_FILE=receiver/src/main/cpp/CMakeLists.txt
OPENSSL_PIN="$(sed -n 's/^set(OPENSSL_BUILD_HASH "\([0-9a-f]*\)".*/\1/p' "$OPENSSL_PIN_FILE")"
if ! [[ "$OPENSSL_PIN" =~ ^[0-9a-f]{64}$ ]]; then
    echo "FAIL: $OPENSSL_PIN_FILE pins no SHA-256 for OpenSSL (one line set(OPENSSL_BUILD_HASH \"<sha256>\" ...)); the native build would take an unchecked download" >&2
    echo "next step: put the line back with the hash OpenSSL publishes for the version (openssl-<version>.tar.gz.sha256 on openssl.org and in the GitHub release), commit, tag, build again" >&2
    exit 1
fi
rm -rf receiver/.cxx receiver/build/intermediates/cxx

# Gradle reads the tree some time after it was checked: the tag check talks to GitHub, and anything
# git or another program ran in between can have changed a file (A1d: an fsmonitor of a submodule
# wrote into receiver/build.gradle.kts after the repository was found clean). So the whole check of
# the source runs once more, directly before each Gradle call, and HEAD must still be the commit the
# tag check saw (H1, 01.12.2026).
check_again() {
    echo "checking the source again right before Gradle"
    check_readable
    check_source
    local now
    now="$(git rev-parse HEAD)"
    if [ "$now" != "$head" ]; then
        echo "FAIL: HEAD moved from $head to $now while the build was checking; the tag check no longer holds" >&2
        exit 1
    fi
}

check_openssl_tarballs() {
    local abi tarballs tarball actual
    for abi in armeabi-v7a arm64-v8a; do
        tarballs="$(find receiver/.cxx -path "*/$abi/third_party/openssl-cmake/openssl-prefix/src/openssl-*.tar.gz" 2>/dev/null || true)"
        if [ -z "$tarballs" ]; then
            echo "FAIL: no OpenSSL tarball for $abi in receiver/.cxx; the build cannot show which OpenSSL it compiled" >&2
            exit 1
        fi
        while IFS= read -r tarball; do
            actual="$(shasum -a 256 "$tarball" | cut -d' ' -f1)"
            if [ "$actual" != "$OPENSSL_PIN" ]; then
                echo "FAIL: $tarball has SHA-256 $actual, $OPENSSL_PIN_FILE pins $OPENSSL_PIN; the package contains an OpenSSL that was not checked" >&2
                exit 1
            fi
        done <<<"$tarballs"
    done
}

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

    local gradlew=./gradlew
    local expected="$UPLOAD_CERT_SHA256"
    local apk=receiver/build/outputs/apk/play/release/receiver-play-release.apk
    local aab=receiver/build/outputs/bundle/playRelease/receiver-play-release.aab

    check_again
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
    check_openssl_tarballs

    ls -l "$apk" "$aab"
    echo "OK: Play APK and AAB signed with the upload key ($expected)"
    "$gradlew" --stop >/dev/null
}

if [ "$STORE" = play ]; then
    build_play
    exit 0
fi

if [ ! -f "$PEM_DST" ]; then
    echo "FAIL: $PEM_DST is missing. Put the key from the Amazon console into $PEM_SRC." >&2
    exit 1
fi

if ! AIRRELAY_UPLOAD_KEYSTORE_PASSWORD="$(security find-generic-password -s airrelay-upload-keystore -a kevin -w)" \
    || [ -z "$AIRRELAY_UPLOAD_KEYSTORE_PASSWORD" ]; then
    echo "FAIL: no keystore password in the keychain (service airrelay-upload-keystore, account kevin)" >&2
    exit 1
fi
export AIRRELAY_UPLOAD_KEYSTORE_PASSWORD
export AIRRELAY_REQUIRE_UPLOAD_KEY=1

check_again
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
    echo "FAIL: AppstoreAuthenticationKey.pem is not inside $APK" >&2
    exit 1
fi

check_native_libs "$APK"
check_openssl_tarballs

ls -l "$APK"
echo "OK: signed with the upload key ($UPLOAD_CERT_SHA256)"
./gradlew --stop >/dev/null

#!/usr/bin/env bash
# Tests for release-lib.sh, the checks testflight.sh makes before it builds. Uses short systemd
# units of its own (a few seconds), and its own lock file, never build-slot's.
#   bash ios/scripts/release/test_testflight.sh
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
lib=$here/release-lib.sh
# shellcheck source=release-lib.sh
source "$lib"
work=$(mktemp -d)
tag=octo-tf-test-$$
trap 'systemctl stop "other-$tag-hold.service" 2>/dev/null || true; rm -rf "$work"' EXIT
passed=0
ok() { echo "ok: $*"; passed=$((passed + 1)); }
fail() { echo "FAIL: $*" >&2; exit 1; }
lock=$work/lanes.lock
touch "$lock"
unit() { # NAME COMMAND...: runs COMMAND in a systemd unit of that name, returns its exit code
  local name=$1; shift
  systemd-run --wait --quiet --collect --unit="$name" "$@" > /dev/null 2>&1
}
check="source '$lib'; in_build_slot '$lock'"

# This shell is in no lane unit.
if in_build_slot "$lock"; then fail "a plain shell counted as build-slot"; fi
ok "a process outside a lane unit is refused"

# A lane unit, but nobody holds the lock.
if unit "lane-$tag-free" bash -c "$check"; then fail "a free lock counted as build-slot"; fi
ok "a lane unit without the held lock is refused"

# A lane unit that holds the lock itself: build-slot's own case.
unit "lane-$tag-own" flock "$lock" bash -c "$check" || fail "a real build-slot job was refused"
ok "a lane unit holding the lock passes"

# Another kind of unit holding the lock.
if unit "other-$tag-own" flock "$lock" bash -c "$check"; then fail "a non-lane unit counted as build-slot"; fi
ok "a unit that is not a lane is refused"

# Someone else's unit holds the lock while a lane unit asks.
systemd-run --quiet --collect --unit="other-$tag-hold" flock "$lock" sleep 5 > /dev/null 2>&1
for _ in 1 2 3 4 5 6 7 8 9 10; do grep -q FLOCK /proc/locks && [ -n "$(awk -v i="$(stat -c %i "$lock")" '$2=="FLOCK"{n=split($6,f,":"); if (f[n]==i) print $5}' /proc/locks)" ] && break; sleep 0.2; done
if unit "lane-$tag-asks" bash -c "$check"; then fail "another unit's lock counted for this lane"; fi
systemctl stop "other-$tag-hold.service" 2>/dev/null || true
ok "a lock held by another unit is not this job's"

# The reservation and the kept build are read back.
mkdir -p "$work/home" "$work/w"
echo '{"commit": "abc", "build": 3, "state": "uploading", "nonce": "n1"}' > "$work/home/reserved.json"
[ "$(reservation_field "$work/home" commit)" = abc ] || fail "commit"
[ "$(reservation_field "$work/home" state)" = uploading ] || fail "state"
[ "$(reservation_field "$work/home" nonce)" = n1 ] || fail "nonce"
[ -z "$(reservation_field "$work/nowhere" commit)" ] || fail "no reservation"
echo "def 1234" > "$work/w/unsigned.from"
[ "$(unsigned_commit "$work/w")" = def ] || fail "unsigned_commit"
ok "the reservation and the kept build are read back"

# Carriage returns are found in text files, never in the store assets.
mkdir -p "$work/t/ios/Sources" "$work/t/ios/Resources/StoreAssets/Intents"
printf 'let a = 1\r\n' > "$work/t/ios/Sources/A.swift"
printf 'let b = 2\n' > "$work/t/ios/Sources/B.swift"
printf '{}\r\n' > "$work/t/ios/Resources/StoreAssets/Intents/inputs.json"
found=$(cr_files "$work/t")
[ "$found" = "$work/t/ios/Sources/A.swift" ] || fail "cr_files found: $found"
ok "carriage returns are found, outside the store assets only"

# The export takes ios and the workflow file, with Linux line endings.
git init -q "$work/repo"
mkdir -p "$work/repo/ios" "$work/repo/.github/workflows" "$work/repo/desktop"
printf 'line\n' > "$work/repo/ios/a.swift"
printf 'name: iOS store assets\n' > "$work/repo/.github/workflows/ios-store-assets.yml"
printf 'other\n' > "$work/repo/desktop/b.kt"
git -C "$work/repo" add -A
git -C "$work/repo" -c user.name=t -c user.email=t@t commit -q -m t
sha=$(git -C "$work/repo" rev-parse HEAD)
export_tree "$work/repo" "$sha" "$work/out"
[ -f "$work/out/ios/a.swift" ] && [ -f "$work/out/.github/workflows/ios-store-assets.yml" ] || fail "export missed a file"
[ ! -e "$work/out/desktop" ] || fail "export took more than ios and the workflow"
[ -z "$(cr_files "$work/out")" ] || fail "export wrote carriage returns"
ok "the export takes ios and the workflow file, with Linux line endings"

# The release check runs the English-text guard, so the export carries it, its baseline and the catalogs, and nothing
# else from scripts or fixtures.
mkdir -p "$work/repo/scripts" "$work/repo/fixtures/i18n" "$work/repo/fixtures/other"
printf 'print("guard")\n' > "$work/repo/scripts/i18n_guard.py"
printf '{}\n' > "$work/repo/scripts/i18n-baseline.json"
printf 'other\n' > "$work/repo/scripts/other.py"
printf '{}\n' > "$work/repo/fixtures/i18n/en.json"
printf '{}\n' > "$work/repo/fixtures/other/x.json"
git -C "$work/repo" add -A
git -C "$work/repo" -c user.name=t -c user.email=t@t commit -q -m guard
export_tree "$work/repo" "$(git -C "$work/repo" rev-parse HEAD)" "$work/out2"
[ -f "$work/out2/scripts/i18n_guard.py" ] && [ -f "$work/out2/scripts/i18n-baseline.json" ] \
  && [ -f "$work/out2/fixtures/i18n/en.json" ] || fail "export missed the guard, its baseline or the catalogs"
[ ! -e "$work/out2/scripts/other.py" ] && [ ! -e "$work/out2/fixtures/other" ] || fail "export took more of scripts or fixtures"
ok "the export carries the English-text guard, its baseline and the catalogs"

# The symbol check, with stub tools that print what llvm-nm and swift-demangle print.
stubs=$work/stubs
mkdir -p "$stubs"
many() { awk -v n="$1" 'BEGIN { for (i = 0; i < n; i++) printf "%016x t _sym%d\n", i, i }'; }
printf '%s\n' '#!/usr/bin/env bash' 'cat "$STUB_SYMBOLS"' > "$stubs/nm"
printf '%s\n' '#!/usr/bin/env bash' 'cat' > "$stubs/demangle"
chmod +x "$stubs/nm" "$stubs/demangle"
touch "$work/Octo"
check_symbols() { STUB_SYMBOLS=$1 LLVM_NM=$stubs/nm SWIFT_DEMANGLE=$stubs/demangle release_symbol_check "$work/Octo" stub 2> "$work/err"; }

{ many 12000; echo '0000000000100000 t Octo.MetricKitInbox.didReceive(_: [MXDiagnosticPayload]) -> ()'; } > "$work/good.txt"
check_symbols "$work/good.txt" || fail "a binary with 12000 text symbols and the inbox failed"
ok "a binary with enough text symbols and the MetricKitInbox symbol passes"

many 12000 > "$work/noinbox.txt"
if check_symbols "$work/noinbox.txt"; then fail "a binary without the inbox passed"; fi
rg -q 'no MetricKitInbox didReceive symbol' "$work/err" || fail "the missing-inbox message was not printed"
ok "a binary without the MetricKitInbox symbol fails with its reason"

{ many 500; echo '0000000000100000 t Octo.MetricKitInbox.didReceive(_: [MXDiagnosticPayload]) -> ()'; } > "$work/few.txt"
if check_symbols "$work/few.txt"; then fail "a stripped binary passed"; fi
rg -q 'text symbols' "$work/err" || fail "the stripped-binary message was not printed"
ok "a binary with fewer than 10000 text symbols fails with its reason"

( cd "$work" && mkdir -p Payload/Octo.app && cp Octo Payload/Octo.app/Octo && zip -q -r app.ipa Payload )
if STUB_SYMBOLS="$work/noinbox.txt" LLVM_NM=$stubs/nm SWIFT_DEMANGLE=$stubs/demangle release_symbol_check_ipa "$work/app.ipa" stub 2> "$work/err"; then fail "an ipa without the inbox passed"; fi
STUB_SYMBOLS="$work/good.txt" LLVM_NM=$stubs/nm SWIFT_DEMANGLE=$stubs/demangle release_symbol_check_ipa "$work/app.ipa" stub || fail "a good ipa failed"
ok "an ipa is unzipped and its binary checked the same way"

[ "$passed" = 12 ] || fail "only $passed of 12 checks passed"
echo "release-lib self-test passed (12 checks)"

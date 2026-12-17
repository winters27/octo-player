# The checks testflight.sh makes before it builds, as functions its tests call directly.
# Source it; it defines functions only.

# True only inside a build-slot job: this process sits in a build-slot unit (lane-<id>.service)
# and the process holding the WSL build lock sits in that same unit, so build-slot itself holds
# it for this job (not another session's job).
in_build_slot() { # LOCK_FILE
  local lock=$1 mine inode pid holder
  mine=$(cat /proc/self/cgroup 2>/dev/null) || return 1
  [[ $mine =~ /lane-[A-Za-z0-9-]+\.service$ ]] || return 1
  inode=$(stat -c %i "$lock" 2>/dev/null) || return 1
  pid=$(awk -v ino="$inode" '$2 == "FLOCK" { n = split($6, f, ":"); if (f[n] == ino) { print $5; exit } }' /proc/locks)
  [ -n "$pid" ] || return 1
  holder=$(cat "/proc/$pid/cgroup" 2>/dev/null) || return 1
  [ "$holder" = "$mine" ]
}

# One field of the open reservation, or nothing.
reservation_field() { # ASC_HOME FIELD
  python3 -I -c 'import json, sys; print(json.load(open(sys.argv[1])).get(sys.argv[2], ""))' "$1/reserved.json" "$2" 2>/dev/null || true
}

# The commit the kept unsigned build was made from, or nothing.
unsigned_commit() { # WORK
  [ -f "$1/unsigned.from" ] && awk '{print $1}' "$1/unsigned.from" || true
}

# The ios folder, the store assets workflow and the English-text guard with its baseline and catalogs (which
# release_table_check runs) of one commit, with Linux line endings. A path the commit does not have is left out.
release_paths=(ios .github/workflows/ios-store-assets.yml scripts/i18n_guard.py scripts/i18n-baseline.json fixtures/i18n)
export_tree() { # REPO SHA DEST
  mkdir -p "$3"
  local present
  mapfile -t present < <(git -c safe.directory='*' -C "$1" ls-tree --name-only "$2" -- "${release_paths[@]}")
  git -c safe.directory='*' -C "$1" archive "$2" "${present[@]}" | tar -x -C "$3"
}

# Text files with carriage returns, outside the store assets (whose bytes are the Mac's).
cr_files() { # DIR
  grep -rlI $'\r' --include='*.swift' --include='*.plist' --include='*.yml' --include='*.json' \
    --include='*.entitlements' "$1" 2>/dev/null | grep -v '/Resources/StoreAssets/' || true
}

# release_symbol_check BINARY LABEL: fails (return 1, a line on stderr) when the Mach-O at BINARY has fewer than 10000 text symbols or
# no MetricKitInbox didReceive symbol. The tools are llvm-nm and swift-demangle by full path (WSL root's PATH lacks them); both can be
# replaced by LLVM_NM and SWIFT_DEMANGLE (the stub-tool test does).
release_symbol_check() {
  local bin=$1 label=$2
  local nm=${LLVM_NM:-/root/.local/share/swiftly/bin/llvm-nm}
  local dem=${SWIFT_DEMANGLE:-/root/.local/share/swiftly/bin/swift-demangle}
  [ -f "$bin" ] || { echo "release check: $label has no binary at $bin" >&2; return 1; }
  local symbols text hit
  symbols=$("$nm" --defined-only "$bin") || { echo "release check: llvm-nm failed on $label" >&2; return 1; }
  text=$(printf '%s\n' "$symbols" | awk '$2 == "t" || $2 == "T"' | wc -l)
  if [ "$text" -lt 10000 ]; then
    echo "release check: $label has $text text symbols (at least 10000 wanted); its symbols were stripped" >&2
    return 1
  fi
  hit=$(printf '%s\n' "$symbols" | rg 'MetricKitInbox' | "$dem" | rg -c 'MetricKitInbox.*didReceive' || true)
  if [ "${hit:-0}" -lt 1 ]; then
    echo "release check: $label has no MetricKitInbox didReceive symbol" >&2
    return 1
  fi
}

# release_symbol_check_ipa IPA LABEL: the same for the app binary inside an ipa.
release_symbol_check_ipa() {
  local ipa=$1 label=$2 scratch rc
  [ -f "$ipa" ] || { echo "release check: $label is not at $ipa" >&2; return 1; }
  scratch=$(mktemp -d)
  unzip -q -o -j "$ipa" 'Payload/Octo.app/Octo' -d "$scratch" || { rm -rf "$scratch"; echo "release check: $label has no Payload/Octo.app/Octo" >&2; return 1; }
  rc=0
  release_symbol_check "$scratch/Octo" "$label" || rc=$?
  rm -rf "$scratch"
  return $rc
}

# release_table_check BINARY IOS_TREE: the Linux-built table build over BINARY. Runs the env-gated ReleaseBinaryTests, which parses the
# Mach-O, builds the name table with the runtime demangler and fails unless a MetricKitInbox.didReceive name comes out.
release_table_check() {
  local bin=$1 tree=$2
  [ -f "$bin" ] || { echo "release check: no binary at $bin for the table build" >&2; return 1; }
  [ -f "$tree/../scripts/i18n_guard.py" ] || { echo "release check: the exported tree has no scripts/i18n_guard.py" >&2; return 1; }
  python3 -I "$tree/../scripts/i18n_guard.py" --ios-only || { echo "release check: new English text outside the catalog" >&2; return 1; }
  ( cd "$tree" && export PATH=/root/.local/share/swiftly/bin:$PATH && OCTO_KIT_ONLY=1 OCTO_RELEASE_BINARY="$bin" swift test --filter ReleaseBinaryTests ) \
    || { echo "release check: the table build over $bin failed" >&2; return 1; }
}

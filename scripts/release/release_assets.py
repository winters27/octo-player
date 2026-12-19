"""Prepares a player release for the public Octo repository: names the
built files, writes the release notes from the commits, and writes the
signed manifest (update.json) and SHA256SUMS the apps and people check.

Used by .github/workflows/desktop-installers.yml and android-release.yml;
it runs locally too (Python 3.11 or newer, nothing to install).

  release_assets.py stage-desktop --version 1.2.0 --artifacts DIR --out DIR [--require-platform macos-arm64 ...]
  release_assets.py stage-android --version 1.2.0 --apk FILE --out DIR
  release_assets.py stage-ios --version 1.11.0 --ipa FILE --out DIR
  release_assets.py verify-carrier --tag ios-v1.11.0 --ipa FILE
  release_assets.py verify-release --tag ios-v1.11.0 --dir DIR --swift-keys FILE --sha256 HEX
  release_assets.py notes --app desktop --tag desktop-v1.2.0 --out FILE
  release_assets.py mirror-notes --version 1.2.0 --in-dir DIR [--tag-message FILE] [--out FILE]
  release_assets.py manifest --app desktop --tag desktop-v1.2.0 --notes FILE --dir DIR
  release_assets.py public-keys --keys FILE --out DIR
  release_assets.py retry --what "the DEB" [--tries 2] [--wait 20] -- COMMAND...
  release_assets.py self-test

A rehearsal version (1.1.0-rehearsal.1) is refused: its build trusts a
throwaway key, so it is never published. --rehearsal, given before the
command, stages only rehearsal versions, for scripts/rehearse-update.ps1
on one PC; it refuses to run on GitHub.

  release_assets.py --rehearsal stage-desktop --version 1.1.0-rehearsal.2 ...
"""
import argparse
import base64
import contextlib
import hashlib
import io
import json
import os
import plistlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

APPS = {
    "desktop": {
        "prefix": "desktop-v",
        "title": "Octo for Windows, macOS and Linux",
        # The parts of the repository the desktop app is built from.
        "paths": ["desktop", "desktop-design", "design", "shared", "subsonic", "audio-engine"],
    },
    "android": {
        "prefix": "android-v",
        "title": "Octo for Android",
        "paths": ["app", "design", "shared", "subsonic"],
    },
    "ios": {
        "prefix": "ios-v",
        "title": "Octo for iPhone",
        "paths": ["ios"],
    },
}
VERSION = re.compile(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?")
# Commits about the build and its tools are not news for listeners.
QUIET = re.compile(r"^(ci|tools|build|scripts|test|tests|docs)(\([^)]*\))?:", re.IGNORECASE)
# "desktop: ", "player and nav: ", "audio-engine: ": the part of the app a
# commit touched, which release notes leave out.
AREA = re.compile(r"^[a-z][a-z0-9 /-]{0,30}: ")
# Files the manifest describes, by name: Octo-<version>-<system>-<chip>[-portable].<type>
DESKTOP_NAME = re.compile(r"^Octo-(?P<version>.+)-(?P<os>windows|macos|linux)-(?P<arch>x64|arm64)(?P<portable>-portable)?\.(?P<kind>msi|dmg|deb|rpm|flatpak|AppImage|pkg\.tar\.zst|zip)$")
# The files each system's build holds, as their names end. The manifest
# gives each kind in lowercase (appimage), as the apps look for it.
DESKTOP_KINDS = {"windows": ["msi", "zip"], "macos": ["dmg"], "linux": ["deb", "rpm", "flatpak", "AppImage", "pkg.tar.zst", "zip"]}
ANDROID_NAME = re.compile(r"^Octo-(?P<version>.+)-android\.apk$")
IOS_NAME = re.compile(r"^Octo-(?P<version>.+)-iPhone\.ipa$")
# Lines an iPhone release tag carries for the release workflow, never for people to read.
TAG_LINES = re.compile(r"^ipa-(?:sha256|commit): .*$\n?", re.M)
PLATFORM_HEADINGS = {
    "android": "New on Android",
    "desktop": "New on Windows, macOS, and Linux",
    "ios": "New on iPhone",
}
BANNER_LEADING = re.compile(r"\A\s*(<!-->.*?<!-- -->)\s*", re.S)
REPO_ISSUE = re.compile(r"\b([A-Za-z0-9_-]+/[A-Za-z0-9_.-]+)#(\d+)\b")
PAREN_GROUP = re.compile(r"\(([^()]+)\)")
PAREN_ISSUE_PART = re.compile(r"^(?:(?:[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+))?#(\d+)$")
BOLD_LEAD = re.compile(r"^[-*]\s+\*\*(.+?)\*\*(:)?")
THANK_LABEL = re.compile(r"^\*\*(Contributors|Reported[^*]*?):?\*\*:?\s*(.+)$", re.I)
HANDLE_ONLY = re.compile(r"(?<![A-Za-z0-9._-])(@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)")
REF_SORT = re.compile(r"(?:([A-Za-z0-9_-]+/[A-Za-z0-9_.-]+))?#(\d+)")
MANIFEST = "update.json"
SIGNATURE = "update.json.sig"
SUMS = "SHA256SUMS"
# The DER prefix of an Ed25519 public key (SubjectPublicKeyInfo), before its 32 bytes.
ED25519_SPKI = bytes.fromhex("302a300506032b6570032100")
# Set by --rehearsal: only rehearsal versions, never anything publishable.
REHEARSAL = False


def fail(message: str) -> None:
    print(f"release: {message}", file=sys.stderr)
    sys.exit(1)


def check_version(version: str) -> None:
    if not VERSION.fullmatch(version):
        fail(f"{version!r} is not a version like 1.2.0 or 1.3.0-beta.1")
    rehearsal = "rehearsal" in version.lower()
    if rehearsal and not REHEARSAL:
        fail(f"{version} is a rehearsal version: its build trusts a throwaway key, so it is never published")
    if REHEARSAL and not rehearsal:
        fail(f"--rehearsal only stages rehearsal versions (1.1.0-rehearsal.1), not {version}")


def version_of(tag: str, app: str) -> str:
    prefix = APPS[app]["prefix"]
    if not tag.startswith(prefix):
        fail(f"{tag} is not a {app} tag ({prefix}<version>)")
    version = tag[len(prefix):]
    check_version(version)
    return version


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True, encoding="utf-8").stdout


# The built files, under the names the release shows. Each artifact folder
# is named octo-desktop-<runner os>-<runner arch>, as the workflow uploads them.
# Every file its system makes must be there, once; `required` names the
# systems (macos-arm64) a release can't go out without.
def stage_desktop(version: str, artifacts: Path, out: Path, required: list[str] = ()) -> list[Path]:
    check_version(version)
    out.mkdir(parents=True, exist_ok=True)
    systems = {"windows": "windows", "macos": "macos", "linux": "linux"}
    chips = {"x64": "x64", "arm64": "arm64"}
    staged = []
    platforms = set()
    folders = sorted(p for p in artifacts.iterdir() if p.is_dir() and p.name.startswith("octo-desktop-"))
    if not folders:
        fail(f"no octo-desktop-* folders in {artifacts}")
    for folder in folders:
        _, _, os_name, chip = folder.name.lower().split("-", 3)
        system, arch = systems.get(os_name), chips.get(chip)
        if system is None or arch is None:
            fail(f"unexpected artifact folder {folder.name}")
        platform = f"{system}-{arch}"
        if platform in platforms:
            fail(f"more than one artifact folder for {platform}")
        platforms.add(platform)
        for kind in DESKTOP_KINDS[system]:
            # By the name's ending, in its own case: Windows would match
            # .appimage with *.AppImage, Linux would not.
            found = [p for p in folder.rglob("*") if p.is_file() and p.name.endswith(f".{kind}")]
            if len(found) != 1:
                fail(f"{folder.name} should hold one .{kind}, found {len(found)}")
            suffix = "-portable" if kind == "zip" else ""
            target = out / f"Octo-{version}-{system}-{arch}{suffix}.{kind}"
            shutil.copyfile(found[0], target)
            staged.append(target)
    missing = sorted(set(required) - platforms)
    if missing:
        fail(f"the build for {', '.join(missing)} is missing, so this release would leave it out")
    return staged


def stage_android(version: str, apk: Path, out: Path) -> Path:
    check_version(version)
    out.mkdir(parents=True, exist_ok=True)
    target = out / f"Octo-{version}-android.apk"
    shutil.copyfile(apk, target)
    return target


def stage_ios(version: str, ipa: Path, out: Path) -> Path:
    check_version(version)
    out.mkdir(parents=True, exist_ok=True)
    target = out / f"Octo-{version}-iPhone.ipa"
    shutil.copyfile(ipa, target)
    return target


def describe(name: str, app: str, version: str) -> dict:
    if app == "desktop":
        match = DESKTOP_NAME.match(name)
        if not match or match["version"] != version:
            fail(f"{name} is not named like Octo-{version}-<system>-<chip>.<type>")
        if match["kind"] not in DESKTOP_KINDS[match["os"]] or bool(match["portable"]) != (match["kind"] == "zip"):
            fail(f"{name} is not a file Octo makes for {match['os']}")
        return {"os": match["os"], "arch": match["arch"], "kind": match["kind"].lower()}
    if app == "ios":
        match = IOS_NAME.match(name)
        if not match or match["version"] != version:
            fail(f"{name} is not named like Octo-{version}-iPhone.ipa")
        return {"os": "ios", "arch": "arm64", "kind": "ipa"}
    match = ANDROID_NAME.match(name)
    if not match or match["version"] != version:
        fail(f"{name} is not named like Octo-{version}-android.apk")
    return {"os": "android", "arch": "any", "kind": "apk"}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


# The notes as the apps' update windows show them, line by line as they come:
# no pictures, no markdown marks, no issue numbers, and no thanks, which are
# for the release's page.
def plain_notes(notes: str) -> str:
    text = notes.replace("\r\n", "\n")
    text = re.sub(r"<!-->.*?<!-- -->|<!--.*?-->", "", text, flags=re.S)
    text = re.sub(r"^#+ Thank you\s*$.*?(?=^#+ |\Z)", "", text, flags=re.S | re.M)
    text = re.sub(r"!\[[^\]]*\]\([^)]*\)|</?[A-Za-z][^>]*>", "", text)
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"\s*\((?:[\w./-]*#\d+(?:,\s*)?)+\)", "", text)
    text = re.sub(r"^#+ +|^ *-{3,} *$", "", text, flags=re.M)
    text = text.replace("**", "").replace("`", "")
    return re.sub(r"\n{3,}", "\n\n", text).strip()


# update.json: the version, the notes, and each file with its SHA-256 and
# size, as compact JSON with sorted keys. The workflow signs these exact
# bytes, and the apps check the signature before reading a word of it.
def write_manifest(app: str, tag: str, notes: str, folder: Path) -> Path:
    version = version_of(tag, app)
    files = sorted(p for p in folder.iterdir() if p.is_file() and p.name not in (MANIFEST, SIGNATURE, SUMS))
    if not files:
        fail(f"nothing to describe in {folder}")
    assets = []
    for path in files:
        assets.append({"name": path.name, "sha256": sha256(path), "size": path.stat().st_size, **describe(path.name, app, version)})
    manifest = {"format": 1, "product": app, "version": version, "tag": tag, "notes": plain_notes(notes), "assets": assets}
    target = folder / MANIFEST
    target.write_bytes(json.dumps(manifest, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))
    sums = "".join(f"{asset['sha256']}  {asset['name']}\n" for asset in assets)
    (folder / SUMS).write_text(sums, encoding="utf-8", newline="\n")
    return target


def sentence(subject: str) -> str:
    text = AREA.sub("", subject.strip(), count=1).strip()
    if not text:
        return ""
    text = text[0].upper() + text[1:]
    return text if text[-1] in ".!?" else text + "."


# The notes: the tag's own message when it was written with one (an
# annotated tag), or else the commits since this app's last release that
# touched the app, one plain line each.
def release_notes(app: str, tag: str) -> str:
    info = APPS[app]
    kind = git("cat-file", "-t", tag).strip()
    if kind == "tag":
        message = git("tag", "-l", "--format=%(contents)", tag).strip()
        message = re.sub(r"-----BEGIN [A-Z ]*SIGNATURE-----.*", "", message, flags=re.S)
        message = TAG_LINES.sub("", message).strip()
        if message and message != tag:
            return message
    try:
        previous = git("describe", "--tags", "--abbrev=0", "--match", f"{info['prefix']}*", f"{tag}^").strip()
    except subprocess.CalledProcessError:
        previous = ""
    if not previous:
        return f"The first {info['title']} published here."
    subjects = git("log", "--no-merges", "--format=%s", f"{previous}..{tag}", "--", *info["paths"]).splitlines()
    lines = []
    for subject in subjects:
        if QUIET.match(subject):
            continue
        line = sentence(subject)
        if line and line not in lines:
            lines.append(line)
    if not lines:
        return f"Small fixes since {previous.removeprefix(info['prefix'])}."
    return "\n".join(f"- {line}" for line in lines)


def _clean_tag_message(message: str) -> str:
    text = message.replace("\r\n", "\n").replace("\r", "\n")
    text = re.sub(r"-----BEGIN [A-Z ]*SIGNATURE-----.*", "", text, flags=re.S)
    text = TAG_LINES.sub("", text)
    return text.strip()


def _norm_text(text: str) -> str:
    cleaned = re.sub(r"^[-*]\s+", "", text.strip())
    cleaned = cleaned.replace("**", "").replace("`", "")
    cleaned = re.sub(r"[^\w\s]", " ", cleaned.lower())
    return re.sub(r"\s+", " ", cleaned).strip()


def _issue_tokens(text: str) -> frozenset[tuple[str, str]]:
    tokens: set[tuple[str, str]] = set()
    for match in REPO_ISSUE.finditer(text):
        tokens.add((match.group(1).lower(), match.group(2)))
    for group in PAREN_GROUP.finditer(text):
        parts = [part.strip() for part in group.group(1).split(",") if part.strip()]
        if not parts:
            continue
        parsed: list[tuple[str, str]] = []
        all_refs = True
        for part in parts:
            plain = re.sub(r"^\[([^\]]+)\]\([^)]*\)$", r"\1", part).strip()
            ref_match = PAREN_ISSUE_PART.fullmatch(plain)
            if not ref_match:
                all_refs = False
                break
            repo = plain.split("#", 1)[0].lower()
            parsed.append((repo, ref_match.group(1)))
        if all_refs:
            tokens.update(parsed)
    return frozenset(tokens)


def _bold_lead(bullet: str) -> str:
    match = BOLD_LEAD.match(bullet.strip())
    if not match:
        return ""
    raw = match.group(1).strip()
    if raw.endswith(":") or match.group(2) == ":":
        return ""
    norm = _norm_text(raw)
    if len(norm.split()) < 2:
        return ""
    return norm


def _token_overlap(first: str, second: str) -> float:
    words_a = set(_norm_text(first).split())
    words_b = set(_norm_text(second).split())
    if not words_a or not words_b:
        return 0.0
    return len(words_a & words_b) / len(words_a | words_b)


def _tokens_compatible_via_bare(tokens_a: frozenset[tuple[str, str]], tokens_b: frozenset[tuple[str, str]]) -> bool:
    nums_a = {num for _, num in tokens_a}
    nums_b = {num for _, num in tokens_b}
    if nums_a != nums_b:
        return False
    for num in nums_a:
        repos_a = {repo for repo, n in tokens_a if n == num and repo}
        repos_b = {repo for repo, n in tokens_b if n == num and repo}
        if repos_a and repos_b and repos_a != repos_b:
            return False
    return True


def _strip_issue_refs(text: str) -> str:
    cleaned = REPO_ISSUE.sub("", text)
    cleaned = re.sub(r"\(\s*(?:(?:[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+)?#\d+(?:\s*,\s*)?)+\s*\)", "", cleaned)
    return _norm_text(cleaned)


def _bullets_match(first: str, second: str) -> bool:
    tokens_a, tokens_b = _issue_tokens(first), _issue_tokens(second)
    if tokens_a and tokens_b:
        if tokens_a == tokens_b:
            return True
        if _tokens_compatible_via_bare(tokens_a, tokens_b):
            lead_a, lead_b = _bold_lead(first), _bold_lead(second)
            if (lead_a and lead_b and lead_a == lead_b) or _strip_issue_refs(first) == _strip_issue_refs(second):
                return True
            return _token_overlap(_strip_issue_refs(first), _strip_issue_refs(second)) >= 0.7
        return False
    lead_a, lead_b = _bold_lead(first), _bold_lead(second)
    if lead_a and lead_b and lead_a == lead_b:
        return True
    return _norm_text(first) == _norm_text(second)


def _canonical_heading(heading: str) -> tuple[str, str]:
    norm = re.sub(r"\s+", " ", heading.strip()).lower()
    if norm in ("new on every device", "every device"):
        return "every", "New on every device"
    if norm in ("new on android", "android"):
        return "android", "New on Android"
    if norm in (
        "new on windows, macos, and linux",
        "new on windows, macos and linux",
        "windows, macos, and linux",
        "windows, macos and linux",
    ):
        return "desktop", "New on Windows, macOS, and Linux"
    if norm in ("new on iphone", "iphone"):
        return "ios", "New on iPhone"
    if norm in ("license", "license change"):
        return "license", "License change" if norm == "license change" else "License"
    if norm in ("thank you", "thanks"):
        return "thanks", "Thank you"
    return f"other:{norm}", heading.strip()


def _parse_section_items(text: str) -> list[tuple[str, str]]:
    items: list[tuple[str, str]] = []
    lines = text.strip().splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        if not line.strip():
            i += 1
            continue
        if line.strip().startswith("<!-->") and "<!-- -->" not in line:
            buf = [line.rstrip()]
            i += 1
            while i < len(lines):
                buf.append(lines[i].rstrip())
                if "<!-- -->" in lines[i]:
                    i += 1
                    break
                i += 1
            items.append(("para", "\n".join(buf)))
        elif re.match(r"^[-*]\s+", line):
            buf = [line.rstrip()]
            i += 1
            while i < len(lines) and lines[i].strip() and not re.match(r"^[-*]\s+", lines[i]) and lines[i].startswith((" ", "\t")):
                buf.append(lines[i].rstrip())
                i += 1
            items.append(("bullet", "\n".join(buf)))
        else:
            buf = [line.rstrip()]
            i += 1
            while i < len(lines) and lines[i].strip() and not re.match(r"^[-*]\s+", lines[i]):
                buf.append(lines[i].rstrip())
                i += 1
            items.append(("para", "\n".join(buf)))
    return items


def _merge_section_items(existing: list[tuple[str, str]], incoming: list[tuple[str, str]]) -> None:
    # Match only against items from earlier apps so distinct items within one app never collide.
    prior_count = len(existing)
    new_bullets: list[tuple[str, str]] = []
    new_paras: list[tuple[str, str]] = []
    for kind, text in incoming:
        if kind == "bullet":
            matched = next(
                (idx for idx in range(prior_count) if existing[idx][0] == "bullet" and _bullets_match(existing[idx][1], text)),
                None,
            )
            if matched is not None:
                if len(text) > len(existing[matched][1]):
                    existing[matched] = ("bullet", text)
            else:
                new_bullets.append(("bullet", text))
        else:
            norm = _norm_text(text)
            if norm:
                matched = next(
                    (idx for idx in range(prior_count) if existing[idx][0] == "para" and _norm_text(existing[idx][1]) == norm),
                    None,
                )
            else:
                matched = next(
                    (idx for idx in range(prior_count) if existing[idx][0] == "para" and existing[idx][1].strip() == text.strip()),
                    None,
                )
            if matched is not None:
                if len(text) > len(existing[matched][1]):
                    existing[matched] = ("para", text)
            else:
                new_paras.append(("para", text))
    if new_bullets:
        last_bullet = max((idx for idx, (k, _) in enumerate(existing) if k == "bullet"), default=-1)
        if last_bullet >= 0:
            existing[last_bullet + 1:last_bullet + 1] = new_bullets
        else:
            existing.extend(new_bullets)
    existing.extend(new_paras)


def _render_section_items(items: list[tuple[str, str]]) -> str:
    out: list[str] = []
    for idx, (kind, text) in enumerate(items):
        if idx == 0:
            out.append(text)
        elif kind == "bullet" and items[idx - 1][0] == "bullet":
            out.append("\n" + text)
        else:
            out.append("\n\n" + text)
    return "".join(out)


def _ref_sort_key(ref: str) -> tuple[str, int, str]:
    match = REF_SORT.search(ref)
    if match:
        return ((match.group(1) or "").lower(), int(match.group(2)), ref.lower())
    return (ref.lower(), 0, ref.lower())


def _split_top_level_commas(text: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    start = 0
    for idx, ch in enumerate(text):
        if ch == "(":
            depth += 1
        elif ch == ")" and depth > 0:
            depth -= 1
        elif ch == "," and depth == 0:
            part = text[start:idx].strip()
            if part:
                parts.append(part)
            start = idx + 1
    tail = text[start:].strip()
    if tail:
        parts.append(tail)
    return parts


def _extract_handle_refs(text: str) -> list[tuple[str, list[str]]]:
    found: list[tuple[str, list[str]]] = []
    pos = 0
    while pos < len(text):
        match = HANDLE_ONLY.search(text, pos)
        if not match:
            break
        handle = match.group(1)
        end = match.end()
        cursor = end
        while cursor < len(text) and text[cursor] in " \t":
            cursor += 1
        refs: list[str] = []
        if cursor < len(text) and text[cursor] == "(":
            depth = 1
            scan = cursor + 1
            while scan < len(text) and depth > 0:
                if text[scan] == "(":
                    depth += 1
                elif text[scan] == ")":
                    depth -= 1
                scan += 1
            if depth == 0:
                refs = _split_top_level_commas(text[cursor + 1:scan - 1])
                end = scan
        found.append((handle, refs))
        pos = end
    return found


def _format_handle_list(bucket: dict[str, tuple[str, list[str]]]) -> str:
    formatted: list[str] = []
    for key in sorted(bucket):
        handle, refs = bucket[key]
        if refs:
            ordered_refs = sorted(refs, key=_ref_sort_key)
            formatted.append(f"{handle} ({', '.join(ordered_refs)})")
        else:
            formatted.append(handle)
    if len(formatted) == 1:
        return f"{formatted[0]}."
    if len(formatted) == 2:
        return f"{formatted[0]} and {formatted[1]}."
    return f"{', '.join(formatted[:-1])}, and {formatted[-1]}."


def _merge_thank_you(bodies: list[str]) -> str:
    contributors: dict[str, tuple[str, list[str]]] = {}
    reported: dict[str, tuple[str, list[str]]] = {}
    contributors_label = "Contributors:"
    reported_label: str | None = None
    extras: list[str] = []
    extra_norms: set[str] = set()

    for body in bodies:
        for para in re.split(r"\n\s*\n", body.strip()):
            para = para.strip()
            if not para:
                continue
            # Recombine wrapped continuation lines belonging to a labeled credit before parsing.
            logical_lines: list[str] = []
            for raw_line in para.splitlines():
                stripped = raw_line.strip()
                if not stripped:
                    continue
                if logical_lines and not THANK_LABEL.match(stripped) and THANK_LABEL.match(logical_lines[-1]):
                    logical_lines[-1] = f"{logical_lines[-1]} {stripped}"
                else:
                    logical_lines.append(stripped)
            other_lines: list[str] = []
            for line in logical_lines:
                match = THANK_LABEL.match(line)
                if not match:
                    other_lines.append(line)
                    continue
                raw_label = match.group(1).strip().rstrip(":")
                rest = match.group(2).strip()
                handle_refs = _extract_handle_refs(rest)
                if not handle_refs:
                    other_lines.append(line)
                    continue
                if raw_label.lower().startswith("contributors"):
                    bucket = contributors
                    contributors_label = f"{raw_label}:"
                else:
                    bucket = reported
                    if reported_label is None or len(raw_label) > len(reported_label.rstrip(":")):
                        reported_label = f"{raw_label}:"
                for handle, refs in handle_refs:
                    key = handle.lower()
                    if key not in bucket:
                        bucket[key] = (handle, [])
                    seen_refs = {r.lower() for r in bucket[key][1]}
                    for ref in refs:
                        if ref and ref.lower() not in seen_refs:
                            bucket[key][1].append(ref)
                            seen_refs.add(ref.lower())
            if other_lines:
                extra = "\n".join(other_lines).strip()
                norm = _norm_text(extra)
                if extra and norm not in extra_norms:
                    extra_norms.add(norm)
                    extras.append(extra)

    paragraphs: list[str] = []
    if contributors:
        paragraphs.append(f"**{contributors_label}** {_format_handle_list(contributors)}")
    if reported and reported_label:
        paragraphs.append(f"**{reported_label}** {_format_handle_list(reported)}")
    paragraphs.extend(extras)
    return "\n\n".join(paragraphs)


def mirror_notes(version: str, app_bodies: dict[str, str], tag_message: str | None = None) -> str:
    """Builds the unified player release notes from an annotated v<version> tag message or
    by deduplicating the per-app release bodies."""
    check_version(version)
    bare_title = re.compile(
        rf"\A(?:#+\s*)?(?:(?:octo(?:\s+player)?|release)\s+)?v?{re.escape(version)}\s*\Z",
        re.I,
    )
    if tag_message is not None:
        cleaned = _clean_tag_message(tag_message)
        if cleaned and not bare_title.fullmatch(cleaned):
            return cleaned + "\n"

    title_re = re.compile(rf"\A(?:#+\s*)?Octo for [^\n]+ {re.escape(version)}\s*(?:\n+|\Z)", re.I)
    banner: str | None = None
    sections: dict[str, tuple[str, list[tuple[str, str]]]] = {}
    other_order: list[str] = []
    license_heading = "License"
    license_bodies: list[str] = []
    thanks_bodies: list[str] = []
    preambles: list[tuple[str, str]] = []
    per_app_sections: list[tuple[str, list[tuple[str, str]]]] = []

    ordered_apps = [app for app in ("android", "desktop", "ios") if app in app_bodies]
    ordered_apps.extend(app for app in app_bodies if app not in ordered_apps)

    for app in ordered_apps:
        raw = app_bodies.get(app) or ""
        body = raw.replace("\r\n", "\n").replace("\r", "\n")
        body = TAG_LINES.sub("", body).strip()
        body = title_re.sub("", body).lstrip("\n")
        banner_match = BANNER_LEADING.match(body)
        if banner_match:
            if banner is None:
                banner = banner_match.group(1).strip()
            body = body[banner_match.end():].lstrip("\n")
        body = title_re.sub("", body).lstrip("\n").strip()
        if not body:
            continue

        heading_matches = list(re.finditer(r"^## +(.+?)\s*$", body, re.M))
        parsed_sections: list[tuple[str, str]] = []
        if not heading_matches:
            parsed_sections.append((PLATFORM_HEADINGS.get(app, app.title()), body))
        else:
            preamble = body[:heading_matches[0].start()].strip()
            if preamble:
                preambles.append((app, preamble))
            for idx, match in enumerate(heading_matches):
                start = match.end()
                end = heading_matches[idx + 1].start() if idx + 1 < len(heading_matches) else len(body)
                parsed_sections.append((match.group(1).strip(), body[start:end].strip()))
        per_app_sections.append((app, parsed_sections))

    # Promote identical preambles shared across 2+ apps once at the top; keep single-app preambles under their platform.
    preamble_counts: dict[str, int] = {}
    for _, text in preambles:
        norm = _norm_text(text) or text.strip()
        preamble_counts[norm] = preamble_counts.get(norm, 0) + 1
    shared_preambles: list[str] = []
    seen_shared: set[str] = set()
    unique_preambles: dict[str, list[str]] = {}
    for app, text in preambles:
        norm = _norm_text(text) or text.strip()
        if preamble_counts[norm] >= 2:
            if norm not in seen_shared:
                seen_shared.add(norm)
                shared_preambles.append(text)
        else:
            unique_preambles.setdefault(app, []).append(text)

    for app, parsed_sections in per_app_sections:
        for text in unique_preambles.get(app, ()):
            parsed_sections = [(PLATFORM_HEADINGS.get(app, app.title()), text), *parsed_sections]
        for heading, content in parsed_sections:
            if not content:
                continue
            key, canonical = _canonical_heading(heading)
            if key == "license":
                if canonical == "License change":
                    license_heading = "License change"
                license_bodies.append(content)
            elif key == "thanks":
                thanks_bodies.append(content)
            else:
                items = _parse_section_items(content)
                if not items:
                    continue
                if key not in sections:
                    sections[key] = (canonical, [])
                    if key.startswith("other:"):
                        other_order.append(key)
                _merge_section_items(sections[key][1], items)

    parts: list[str] = []
    if banner:
        parts.append(banner)
    parts.append(f"The Octo apps for your Octo server, version {version}. Pick your device's file below; installed apps update themselves.")
    parts.extend(shared_preambles)

    for key in ("every", "android", "desktop", "ios", *other_order):
        if key in sections:
            heading, items = sections[key]
            rendered = _render_section_items(items).strip()
            if rendered:
                parts.append(f"## {heading}\n\n{rendered}")

    if license_bodies:
        best_license = max(license_bodies, key=len).strip()
        if best_license:
            parts.append(f"## {license_heading}\n\n{best_license}")

    if thanks_bodies:
        merged_thanks = _merge_thank_you(thanks_bodies).strip()
        if merged_thanks:
            parts.append(f"## Thank you\n\n{merged_thanks}")

    return "\n\n".join(parts) + "\n"


# The trusted keys, one base64 line each, as PEM files OpenSSL can check
# a signature with.
def public_keys(keys: Path, out: Path) -> list[Path]:
    out.mkdir(parents=True, exist_ok=True)
    written = []
    for line in keys.read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        raw = base64.b64decode(line, validate=True)
        if len(raw) != 32:
            fail(f"not an Ed25519 public key: {line}")
        pem = "-----BEGIN PUBLIC KEY-----\n" + base64.b64encode(ED25519_SPKI + raw).decode() + "\n-----END PUBLIC KEY-----\n"
        target = out / f"key-{len(written) + 1}.pem"
        target.write_text(pem, encoding="ascii", newline="\n")
        written.append(target)
    if not written:
        fail(f"{keys} has no public key: add the release key's public half before publishing")
    return written


# Runs one package's build, and once more if it fails: a mirror or download
# that drops out now and then must not stop a release. A build that fails
# every try still stops it, so the update list never names a file the
# release lacks. Gives the last try's exit code.
def retry(command: list[str], what: str, tries: int = 2, wait: float = 20, run=subprocess.call, sleep=time.sleep) -> int:
    if tries < 1:
        fail("--tries must be 1 or more")
    code = 1
    for attempt in range(1, tries + 1):
        code = run(command)
        if code == 0:
            if attempt > 1:
                print(f"{what} built on try {attempt}.", flush=True)
            return 0
        if attempt < tries:
            print(f"::warning::{what} failed (exit {code}), so it is built once more.", flush=True)
            sleep(wait)
    print(f"::error::{what} failed {tries} times, so the release stops here.", flush=True)
    return code


def tag_lines(message: str) -> dict:
    """The ipa-sha256: and ipa-commit: values an iPhone release tag carries."""
    return {key: value.strip() for key, value in re.findall(r"^ipa-(sha256|commit): (.+)$", message, re.M)}


def ipa_version(ipa: Path) -> str:
    """The version the app in an IPA reads, from Payload/<app>.app/Info.plist."""
    try:
        with zipfile.ZipFile(ipa) as archive:
            names = [n for n in archive.namelist() if re.fullmatch(r"Payload/[^/]+\.app/Info\.plist", n)]
            info = plistlib.loads(archive.read(names[0])) if len(names) == 1 else None
    except Exception:  # a damaged zip, plist or deflate stream: all mean it is no IPA we made
        info = None
    if not isinstance(info, dict):
        fail(f"{ipa.name} is not an IPA with one app")
    return str(info.get("CFBundleShortVersionString", ""))


# The carrier IPA is the one the tag names, built from the commit the tag is on, and reads the
# tag's version, so the updater never offers a release whose app calls itself older.
def verify_carrier(tag: str, ipa: Path) -> None:
    version = version_of(tag, "ios")
    lines = tag_lines(git("tag", "-l", "--format=%(contents)", tag))
    if set(lines) != {"sha256", "commit"}:
        fail(f"{tag} lacks its ipa-sha256: and ipa-commit: lines (an annotated tag carries them)")
    if sha256(ipa) != lines["sha256"]:
        fail(f"the carrier's IPA is not the one {tag} names")
    commit = git("rev-parse", f"{tag}^{{commit}}").strip()
    if commit != lines["commit"]:
        fail(f"{tag} is on {commit}, but its IPA was built from {lines['commit']}")
    if ipa_version(ipa) != version:
        fail(f"the carrier's app reads version {ipa_version(ipa)}, but the tag is {tag}")
    closed = unreadable_files(ipa)
    if closed:
        fail(f"AltStore could not install the carrier's IPA: its zip gives {closed[0]} and {len(closed) - 1} more files "
             "no read permission")


def unreadable_files(ipa: Path) -> list[str]:
    """Files that stay closed once unpacked with the modes the archive names, as AltStore unpacks it."""
    with zipfile.ZipFile(ipa) as archive:
        return [entry.filename for entry in archive.infolist()
                if not entry.is_dir() and not entry.external_attr >> 16 & stat.S_IRUSR]


def swift_keys(path: Path) -> str:
    """The keys the iPhone app trusts, read from its own copy (trustedKeysText in PlayerUpdates.swift)."""
    match = re.search(r'trustedKeysText = """\n(.*?)\n\s*"""', path.read_text(encoding="utf-8"), re.S)
    if not match:
        fail(f"no trustedKeysText in {path}")
    return "\n".join(line.strip() for line in match.group(1).splitlines()) + "\n"


def key_lines(text: str) -> list[str]:
    return [line.split("#", 1)[0].strip() for line in text.splitlines() if line.split("#", 1)[0].strip()]


# A published iPhone release the app will take: signed by a key the app trusts, for ios at
# this tag, and listing the IPA that was uploaded to TestFlight.
def verify_release(tag: str, folder: Path, keys_swift: Path, want_sha256: str) -> None:
    version = version_of(tag, "ios")
    manifest_bytes = (folder / MANIFEST).read_bytes()
    signature = base64.b64decode((folder / SIGNATURE).read_text().strip())
    with tempfile.TemporaryDirectory() as temp:
        keys = Path(temp) / "keys.txt"
        keys.write_text(swift_keys(keys_swift), encoding="utf-8")
        sig = Path(temp) / "sig"
        sig.write_bytes(signature)
        body = Path(temp) / "update.json"
        body.write_bytes(manifest_bytes)
        if not any(subprocess.run(["openssl", "pkeyutl", "-verify", "-pubin", "-inkey", str(pem), "-rawin",
                                   "-in", str(body), "-sigfile", str(sig)], capture_output=True).returncode == 0
                   for pem in public_keys(keys, Path(temp) / "pem")):
            fail(f"{tag}'s update.json is not signed by a key the iPhone app trusts")
    manifest = json.loads(manifest_bytes)
    if (manifest.get("product"), manifest.get("tag"), manifest.get("version")) != ("ios", tag, version):
        fail(f"{tag}'s manifest is for {manifest.get('product')} {manifest.get('tag')}")
    ipas = [a for a in manifest.get("assets", []) if a.get("os") == "ios" and a.get("kind") == "ipa"]
    if len(ipas) != 1 or ipas[0]["sha256"] != want_sha256:
        fail(f"{tag} does not list the uploaded build's IPA")
    path = folder / ipas[0]["name"]
    if not path.exists() or path.stat().st_size != ipas[0]["size"] or sha256(path) != want_sha256:
        fail(f"{tag}'s {ipas[0]['name']} is not the uploaded build's IPA")
    print(f"{tag} verified: signed for the iPhone app, IPA {want_sha256[:12]}")


# Whether a step stops the script (fail), keeping its message quiet.
def refuses(step) -> bool:
    with contextlib.redirect_stderr(io.StringIO()):
        try:
            step()
        except SystemExit:
            return True
    return False


# A build that passes runs once; one that fails once runs again and
# passes; one that fails every try is tried twice and stops the release.
def retry_self_test(root: Path) -> None:
    def runs(codes: list[int]):
        calls = []
        def run(command):
            calls.append(command)
            return codes[len(calls) - 1]
        return calls, run
    quiet = io.StringIO()
    with contextlib.redirect_stdout(quiet):
        calls, run = runs([0])
        assert retry(["build"], "the DEB", run=run, sleep=lambda _: None) == 0 and len(calls) == 1
        calls, run = runs([1, 0])
        assert retry(["build"], "the DEB", run=run, sleep=lambda _: None) == 0 and len(calls) == 2
        calls, run = runs([3, 4])
        assert retry(["build"], "the DEB", run=run, sleep=lambda _: None) == 4 and len(calls) == 2
        calls, run = runs([1])
        assert retry(["build"], "the DMG", tries=1, run=run, sleep=lambda _: None) == 1 and len(calls) == 1
    said = quiet.getvalue()
    assert "::warning::the DEB failed (exit 3), so it is built once more." in said
    assert "::error::the DEB failed 2 times, so the release stops here." in said
    assert refuses(lambda: retry(["build"], "x", tries=0))
    # The command line, with a real program that fails its first run only.
    count = root / "runs.txt"
    flaky = f"import pathlib,sys; p=pathlib.Path({str(count)!r}); n=int(p.read_text()) if p.exists() else 0; p.write_text(str(n+1)); sys.exit(0 if n else 5)"
    script = str(Path(__file__).resolve())
    command = [sys.executable, script, "retry", "--what", "the AppImage", "--wait", "0", "--", sys.executable, "-c", flaky]
    done = subprocess.run(command, capture_output=True, text=True)
    assert done.returncode == 0 and count.read_text() == "2", (done.returncode, done.stdout, done.stderr)
    count.unlink()
    command = [sys.executable, script, "retry", "--what", "the AppImage", "--tries", "1", "--", sys.executable, "-c", flaky]
    assert subprocess.run(command, capture_output=True).returncode == 5 and count.read_text() == "1"


def self_test() -> None:
    assert sentence("desktop: a sheet of the server's 24 lists") == "A sheet of the server's 24 lists."
    assert sentence("player and nav: glowing buttons when on") == "Glowing buttons when on."
    assert sentence("Remove the NOTICE file") == "Remove the NOTICE file."
    assert sentence("core: done!") == "Done!"
    assert QUIET.match("ci: publish releases") and QUIET.match("tools: x") and not QUIET.match("desktop: x")
    for good in ["1.2.0", "1.3.0-beta.1", "10.0.0"]:
        assert VERSION.fullmatch(good), good
    for bad in ["1.2", "01.2.0", "1.2.0-", "v1.2.0", "2026.09.23.1"]:
        assert not VERSION.fullmatch(bad), bad
    global REHEARSAL
    for rehearsal, version, refused in [
        (False, "1.1.0-rehearsal.1", True),
        (False, "1.1.0-Rehearsal.1", True),
        (False, "1.1.0-beta.rehearsal", True),
        (False, "1.1.0-beta.1", False),
        (True, "1.1.0-rehearsal.1", False),
        (True, "1.1.0", True),
    ]:
        REHEARSAL = rehearsal
        assert refuses(lambda: check_version(version)) == refused, (version, rehearsal)
    REHEARSAL = False
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        artifacts = root / "artifacts"
        for folder, names in {
            "octo-desktop-Windows-X64": ["msi/Octo-1.0.0.msi", "zip/Octo-1.0.0-win32-x86-64.zip"],
            "octo-desktop-macOS-ARM64": ["dmg/Octo-1.0.0.dmg"],
            "octo-desktop-macOS-X64": ["dmg/Octo-1.0.0.dmg"],
            "octo-desktop-Linux-X64": ["deb/octo_1.0.0-1_amd64.deb", "rpm/octo-1.0.0-1.x86_64.rpm", "flatpak/Octo-1.0.0-linux-x64.flatpak",
                                       "appimage/Octo-1.0.0-linux-x64.AppImage", "pacman/Octo-1.0.0-linux-x64.pkg.tar.zst",
                                       "zip/Octo-1.0.0-linux-x86-64.zip"],
        }.items():
            for name in names:
                path = artifacts / folder / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(name.encode())
        out = root / "out"
        every = ["windows-x64", "macos-arm64", "macos-x64", "linux-x64"]
        staged = stage_desktop("1.2.0", artifacts, out, every)
        assert sorted(p.name for p in staged) == sorted([
            "Octo-1.2.0-windows-x64.msi", "Octo-1.2.0-windows-x64-portable.zip", "Octo-1.2.0-macos-arm64.dmg", "Octo-1.2.0-macos-x64.dmg",
            "Octo-1.2.0-linux-x64.deb", "Octo-1.2.0-linux-x64.rpm", "Octo-1.2.0-linux-x64.flatpak",
            "Octo-1.2.0-linux-x64.AppImage", "Octo-1.2.0-linux-x64.pkg.tar.zst", "Octo-1.2.0-linux-x64-portable.zip",
        ]), staged
        manifest = json.loads(write_manifest("desktop", "desktop-v1.2.0", "- Hello.", out).read_bytes())
        assert manifest["version"] == "1.2.0" and manifest["product"] == "desktop" and len(manifest["assets"]) == 10
        flatpak = next(a for a in manifest["assets"] if a["kind"] == "flatpak")
        assert (flatpak["os"], flatpak["arch"], flatpak["name"]) == ("linux", "x64", "Octo-1.2.0-linux-x64.flatpak")
        appimage = next(a for a in manifest["assets"] if a["kind"] == "appimage")
        assert (appimage["os"], appimage["arch"], appimage["name"]) == ("linux", "x64", "Octo-1.2.0-linux-x64.AppImage")
        pacman = next(a for a in manifest["assets"] if a["kind"] == "pkg.tar.zst")
        assert (pacman["os"], pacman["arch"], pacman["name"]) == ("linux", "x64", "Octo-1.2.0-linux-x64.pkg.tar.zst")
        dmgs = sorted((a["os"], a["arch"], a["name"]) for a in manifest["assets"] if a["kind"] == "dmg")
        assert dmgs == [("macos", "arm64", "Octo-1.2.0-macos-arm64.dmg"), ("macos", "x64", "Octo-1.2.0-macos-x64.dmg")], dmgs
        msi = next(a for a in manifest["assets"] if a["kind"] == "msi")
        assert msi == {"name": "Octo-1.2.0-windows-x64.msi", "sha256": hashlib.sha256(b"msi/Octo-1.0.0.msi").hexdigest(), "size": 18, "os": "windows", "arch": "x64", "kind": "msi"}
        sums = (out / SUMS).read_text()
        assert sums.count("\n") == 10 and "Octo-1.2.0-macos-x64.dmg" in sums and "Octo-1.2.0-linux-x64.AppImage" in sums
        # A file of the wrong system, or a portable one that isn't the zip, is never described.
        assert refuses(lambda: describe("Octo-1.2.0-windows-x64.AppImage", "desktop", "1.2.0"))
        assert refuses(lambda: describe("Octo-1.2.0-macos-arm64.msi", "desktop", "1.2.0"))
        assert refuses(lambda: describe("Octo-1.2.0-linux-x64-portable.AppImage", "desktop", "1.2.0"))
        assert refuses(lambda: describe("Octo-1.2.0-linux-x64.appimage", "desktop", "1.2.0"))
        # A release missing a system's build, or a Linux build missing one
        # of its files or holding two, stops before anything is named.
        for chip in ["ARM64", "X64"]:
            mac = artifacts / f"octo-desktop-macOS-{chip}"
            shutil.move(mac, root / "mac-aside")
            assert refuses(lambda: stage_desktop("1.2.0", artifacts, root / f"no-mac-{chip}", every)), chip
            assert len(stage_desktop("1.2.0", artifacts, root / f"by-hand-{chip}")) == 9, "a build by hand needs no system"
            shutil.move(root / "mac-aside", mac)
        # The Apple silicon DMG alone is the whole Mac release when only it is required.
        intel = artifacts / "octo-desktop-macOS-X64"
        shutil.move(intel, root / "intel-aside")
        arm_only = stage_desktop("1.2.0", artifacts, root / "arm-only", ["windows-x64", "macos-arm64", "linux-x64"])
        assert sorted(p.name for p in arm_only if p.name.endswith(".dmg")) == ["Octo-1.2.0-macos-arm64.dmg"], arm_only
        assert len(arm_only) == 9, arm_only
        shutil.move(root / "intel-aside", intel)
        linux = artifacts / "octo-desktop-Linux-X64"
        image = linux / "appimage/Octo-1.0.0-linux-x64.AppImage"
        image.rename(root / "aside.AppImage")
        assert refuses(lambda: stage_desktop("1.2.0", artifacts, root / "no-appimage"))
        (root / "aside.AppImage").rename(image)
        (linux / "pacman/second.pkg.tar.zst").write_bytes(b"again")
        assert refuses(lambda: stage_desktop("1.2.0", artifacts, root / "two-packages"))
        (linux / "pacman/second.pkg.tar.zst").unlink()
        twice = artifacts / "octo-desktop-linux-x64"
        # Only where names differ by case alone (Linux): Windows sees one folder.
        if not twice.exists():
            twice.mkdir()
            assert refuses(lambda: stage_desktop("1.2.0", artifacts, root / "twice"))
            twice.rmdir()
        retry_self_test(root)
        # A rehearsal build is never staged or described for a release.
        assert refuses(lambda: stage_desktop("1.1.0-rehearsal.1", artifacts, root / "never"))
        assert refuses(lambda: stage_android("1.1.0-rehearsal.1", root / "app-release.apk", root / "never"))
        assert refuses(lambda: write_manifest("desktop", "desktop-v1.1.0-rehearsal.1", "", out))
        assert refuses(lambda: version_of("desktop-v1.1.0-rehearsal.1", "desktop"))
        assert not (root / "never").exists()
        apk = root / "app-release.apk"
        apk.write_bytes(b"apk")
        phone = root / "phone"
        stage_android("0.3.0", apk, phone)
        assert json.loads(write_manifest("android", "android-v0.3.0", "", phone).read_bytes())["assets"][0]["kind"] == "apk"
        keys = root / "keys.txt"
        keys.write_text("# comment\n" + base64.b64encode(bytes(range(32))).decode() + "  # a key\n")
        pem = public_keys(keys, root / "pem")[0].read_text()
        assert base64.b64decode(pem.splitlines()[1])[-32:] == bytes(range(32))
        mirror_notes_self_test(root)
    print("release_assets self-test passed")


def mirror_notes_self_test(root: Path) -> None:
    # Tier 1: annotated v<version> tag message wins verbatim, with GPG signature and tag lines stripped.
    signed_tag = (
        "<!-->\n\n![Octo](https://example.com/banner.webp)\n\n<!-- -->\n\n"
        "Custom hand-written release notes for 1.17.0.\r\n\r\n"
        "ipa-sha256: deadbeef\r\n"
        "ipa-commit: 01234567\r\n"
        "-----BEGIN PGP SIGNATURE-----\r\n"
        "iQIzBAABCAAdFiEE...\r\n"
        "-----END PGP SIGNATURE-----\r\n"
    )
    tier1 = mirror_notes("1.17.0", {"android": "## New on Android\n\n- Ignored."}, tag_message=signed_tag)
    assert "\r" not in tier1
    assert tier1.endswith("\n")
    assert "Custom hand-written release notes for 1.17.0." in tier1
    assert "BEGIN PGP SIGNATURE" not in tier1
    assert "ipa-sha256" not in tier1
    assert "Ignored." not in tier1

    # Lightweight / bare tag message equal to v<version> falls through to Tier 2.
    banner = "<!-->\n\n![Octo](https://raw.githubusercontent.com/winters27/octo/2026.12.14/docs/images/octo-banner.webp)\n\n<!-- -->"
    android_body = (
        f"Octo for Android 1.17.0\n\n{banner}\n\n"
        "## New on Android\n\n"
        "- **Android Auto album art fixed.** Recover artwork across drops (winters27/octo-player#43).\n"
        "- **Open albums and artists from online tracks** (winters27/octo-player#41).\n\n"
        "## Every device\n\n"
        "- **Streaming format chooser.** Pick Opus, AAC, or MP3 for smaller streams on mobile data or slower connections, and seek cleanly anywhere in the track (winters27/octo-player#26).\n"
        "- **Smarter sign-in for HTTPS and HTTP.** Automatic probe (winters27/octo-player#44).\n"
        "- **Resting player backgrounds.** Pause animation when paused.\n\n"
        "## Issues fixed\n\n"
        "- Shared queue fix (winters27/octo#163).\n\n"
        "## License change\n\n"
        "Starting with **Octo Player 1.17.0**, the Octo apps are licensed under **PolyForm Noncommercial 1.0.0**. Version **1.16.0 and earlier** remain under **GPL-3.0**. Octo Server remains **GPL-3.0**.\n\n"
        "## Thank you\n\n"
        "**Contributors:** @v4d1s (winters27/octo-player#41).\n\n"
        "**Reported the bugs and asked for the features above:** @Doomoocloo, @Jean-PierreJ, and @thonysama.\n"
    )
    desktop_body = (
        f"{banner}\n\n"
        "## New on Windows, macOS and Linux\n\n"
        "- **Maximized Windows fix.** No accidental edge resize (winters27/octo-player#40).\n"
        "- **Open albums and artists from online tracks** (winters27/octo-player#42).\n\n"
        "## New on every device\n\n"
        "- **Streaming format chooser.** Pick Opus, AAC, or MP3 for smaller streams on slower connections (winters27/octo-player#26).\n"
        "- **Smarter sign-in for HTTPS and HTTP.** Type your server address and Octo probes HTTPS or HTTP automatically (winters27/octo-player#44).\n"
        "- **Resting player backgrounds.** Pause animation when paused.\n\n"
        "## Issues fixed\n\n"
        "- Shared queue fix across platforms (winters27/octo#163).\n\n"
        "## License\n\n"
        "Licensed under PolyForm Noncommercial 1.0.0.\n\n"
        "## Thank you\n\n"
        "**Contributors:** @v4d1s (winters27/octo-player#40, winters27/octo-player#42, winters27/octo-player#41).\n\n"
        "**Reported the bugs and asked for the features above:** @Doomoocloo and @makimakiyo.\n\n"
        "Thanks to everyone testing betas.\n"
    )
    ios_body = (
        f"Octo for iPhone 1.17.0\n\n{banner}\n\n"
        "## New on iPhone\n\n"
        "- **Tailscale on cellular works reliably.** Smooth VPN handoff (winters27/octo#215).\n\n"
        "## New on every device\n\n"
        "- **Streaming format chooser.** Short variant (winters27/octo-player#26).\n"
        "- **Smarter sign-in for HTTPS and HTTP.** Automatic probe (winters27/octo-player#44).\n\n"
        "## License change\n\n"
        "Starting with **Octo Player 1.17.0**, the Octo apps are licensed under **PolyForm Noncommercial 1.0.0**.\n\n"
        "## Thank you\n\n"
        "**Reported the bugs and asked for the features above:** @hys17, @jean-pierrej, and @SanketBaraiya.\n\n"
        "Thanks to everyone testing betas.\n"
    )
    merged = mirror_notes(
        "1.17.0",
        {"android": android_body, "desktop": desktop_body, "ios": ios_body},
        tag_message="v1.17.0",
    )
    assert merged.startswith(banner + "\n\nThe Octo apps for your Octo server, version 1.17.0. Pick your device's file below; installed apps update themselves.\n\n")
    assert merged.count("octo-banner.webp") == 1, merged
    assert "Octo for Android 1.17.0" not in merged
    assert "Octo for iPhone 1.17.0" not in merged
    assert merged.count("## New on every device") == 1
    assert merged.count("Streaming format chooser") == 1
    assert "mobile data or slower connections" in merged, "keeps longest variant for #26"
    assert "Type your server address and Octo probes HTTPS or HTTP automatically" in merged, "keeps longest variant for #44"
    assert merged.count("Resting player backgrounds") == 1
    assert merged.count("## New on Android") == 1
    assert merged.count("## New on Windows, macOS, and Linux") == 1
    assert merged.count("## New on iPhone") == 1
    assert merged.count("## Issues fixed") == 1
    assert "Shared queue fix across platforms (winters27/octo#163)." in merged
    assert merged.count("## License change") == 1
    assert "## License\n" not in merged
    assert "Octo Server remains **GPL-3.0**." in merged
    assert merged.count("## Thank you") == 1
    assert "**Contributors:** @v4d1s (winters27/octo-player#40, winters27/octo-player#41, winters27/octo-player#42)." in merged, merged
    assert "**Reported the bugs and asked for the features above:** @Doomoocloo, @hys17, @Jean-PierreJ, @makimakiyo, @SanketBaraiya, and @thonysama." in merged, merged
    assert merged.count("Thanks to everyone testing betas.") == 1
    # Section ordering: every < android < desktop < ios < other < license < thanks
    positions = [
        merged.index("## New on every device"),
        merged.index("## New on Android"),
        merged.index("## New on Windows, macOS, and Linux"),
        merged.index("## New on iPhone"),
        merged.index("## Issues fixed"),
        merged.index("## License change"),
        merged.index("## Thank you"),
    ]
    assert positions == sorted(positions), positions

    # Single-app partial run + commit-log fallback (no H2 headings).
    partial = mirror_notes("1.18.0", {"android": "- Fixed offline download queue.\n- Added sleep timer."})
    assert partial == (
        "The Octo apps for your Octo server, version 1.18.0. Pick your device's file below; installed apps update themselves.\n\n"
        "## New on Android\n\n"
        "- Fixed offline download queue.\n"
        "- Added sleep timer.\n"
    ), partial

    # Section-embedded HTML comment badge stays intact (not stripped or reordered).
    badge_block = "<!-->\n\n<a href=\"https://octoplayer.app/testflight/\"><img src=\"https://example.com/tf.png\"></a>\n\n<!-- -->"
    with_badge = mirror_notes("1.16.0", {"ios": f"{banner}\n\n## TestFlight\n\nJoin now.\n\n{badge_block}\n"})
    assert with_badge.count("octo-banner.webp") == 1
    assert f"## TestFlight\n\nJoin now.\n\n{badge_block}\n" in with_badge, with_badge

    # Bare title/version-only annotated tags fall through to Tier 2 instead of wiping per-app notes.
    for bare in ("Octo Player 1.17.0\n\n", "Release 1.17.0", "Octo 1.17.0", "# Octo Player 1.17.0", "1.17.0"):
        fell_through = mirror_notes("1.17.0", {"android": "## New on Android\n\n- Real changelog item."}, tag_message=bare)
        assert "## New on Android\n\n- Real changelog item.\n" in fell_through, (bare, fell_through)

    # Same-app category bullets, cross-app single-word/colon leads, hex colors, and short vs repo-qualified issue refs.
    edge_merged = mirror_notes(
        "1.19.0",
        {
            "ios": (
                "## New on iPhone\n\n"
                "- **CarPlay:** Fixed queue order.\n"
                "- **CarPlay:** Added album artwork caching.\n\n"
                "## New on every device\n\n"
                "- **Search:** Faster album filtering.\n"
                "- Use `#121214` for dark surface.\n"
                "- **Streaming format chooser.** Pick Opus or AAC (winters27/octo-player#26).\n"
            ),
            "android": (
                "## New on every device\n\n"
                "- **Search:** Fixed empty query crash.\n"
                "- Match `#121214` on splash screen.\n"
                "- **Streaming format chooser.** Pick Opus or AAC (#26).\n"
            ),
        },
    )
    assert "- **CarPlay:** Fixed queue order." in edge_merged and "- **CarPlay:** Added album artwork caching." in edge_merged, edge_merged
    assert "- **Search:** Faster album filtering." in edge_merged and "- **Search:** Fixed empty query crash." in edge_merged, edge_merged
    assert "- Use `#121214` for dark surface." in edge_merged and "- Match `#121214` on splash screen." in edge_merged, edge_merged
    assert edge_merged.count("Streaming format chooser") == 1 and "winters27/octo-player#26" in edge_merged, edge_merged

    # Hard-wrapped Thank you lines, non-@handle credits, emails, markdown-linked refs, and shared preambles.
    thanks_and_preamble = mirror_notes(
        "1.20.0",
        {
            "android": (
                "Works best with Octo server 2026.12.14 or newer.\n\n"
                "## New on Android\n\n- Fix A.\n\n"
                "## Thank you\n\n"
                "**Contributors:** Alice and Bob.\n\n"
                "**Contributors:** @v4d1s ([winters27/octo-player#41](https://github.com/winters27/octo-player/issues/41)).\n\n"
                "**Reported the bugs and asked for the features above:** @Alice,\n@Bob, and foo@bar.com.\n"
            ),
            "desktop": (
                "Works best with Octo server 2026.12.14 or newer.\n\n"
                "## New on Windows, macOS, and Linux\n\n- Fix B.\n\n"
                "## Thank you\n\n"
                "**Contributors:** @v4d1s ([winters27/octo-player#42](https://github.com/winters27/octo-player/issues/42)).\n\n"
                "**Reported the bugs and asked for the features above:** @Bob,\n@Charlie.\n"
            ),
        },
    )
    assert thanks_and_preamble.count("Works best with Octo server 2026.12.14 or newer.") == 1, thanks_and_preamble
    assert thanks_and_preamble.index("Works best with Octo server") < thanks_and_preamble.index("## New on Android")
    assert "**Contributors:** Alice and Bob." in thanks_and_preamble, thanks_and_preamble
    assert "([winters27/octo-player#41](https://github.com/winters27/octo-player/issues/41), [winters27/octo-player#42](https://github.com/winters27/octo-player/issues/42))" in thanks_and_preamble, thanks_and_preamble
    assert "**Reported the bugs and asked for the features above:** @Alice, @Bob, and @Charlie." in thanks_and_preamble, thanks_and_preamble
    assert "@bar" not in thanks_and_preamble, thanks_and_preamble

    # CLI round trip with --in-dir, missing --tag-message, --out, and missing --in-dir error.
    notes_dir = root / "app-notes"
    notes_dir.mkdir()
    (notes_dir / "android.md").write_text("- One fix.\n", encoding="utf-8", newline="\n")
    out_file = root / "mirror-out.md"
    script = str(Path(__file__).resolve())
    done = subprocess.run(
        [sys.executable, script, "mirror-notes", "--version", "1.18.0", "--in-dir", str(notes_dir),
         "--tag-message", str(root / "missing-tag.md"), "--out", str(out_file)],
        capture_output=True, text=True,
    )
    assert done.returncode == 0, (done.returncode, done.stdout, done.stderr)
    assert "## New on Android\n\n- One fix.\n" in out_file.read_text(encoding="utf-8")
    missing_dir = subprocess.run(
        [sys.executable, script, "mirror-notes", "--version", "1.18.0", "--in-dir", str(root / "no-such-dir")],
        capture_output=True, text=True,
    )
    assert missing_dir.returncode != 0 and "is not a directory" in missing_dir.stderr, (missing_dir.returncode, missing_dir.stderr)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--rehearsal", action="store_true", help="stage a rehearsal version, on this PC only")
    commands = parser.add_subparsers(dest="command", required=True)
    desktop = commands.add_parser("stage-desktop")
    desktop.add_argument("--version", required=True)
    desktop.add_argument("--artifacts", type=Path, required=True)
    desktop.add_argument("--out", type=Path, required=True)
    desktop.add_argument("--require-platform", action="append", default=[], metavar="SYSTEM-CHIP",
                         help="stop unless this system's build is there, such as macos-arm64 (repeatable)")
    android = commands.add_parser("stage-android")
    android.add_argument("--version", required=True)
    android.add_argument("--apk", type=Path, required=True)
    android.add_argument("--out", type=Path, required=True)
    ios = commands.add_parser("stage-ios")
    ios.add_argument("--version", required=True)
    ios.add_argument("--ipa", type=Path, required=True)
    ios.add_argument("--out", type=Path, required=True)
    carrier = commands.add_parser("verify-carrier")
    carrier.add_argument("--tag", required=True)
    carrier.add_argument("--ipa", type=Path, required=True)
    published = commands.add_parser("verify-release")
    published.add_argument("--tag", required=True)
    published.add_argument("--dir", type=Path, required=True)
    published.add_argument("--swift-keys", type=Path, required=True)
    published.add_argument("--sha256", required=True)
    notes = commands.add_parser("notes")
    notes.add_argument("--app", choices=APPS, required=True)
    notes.add_argument("--tag", required=True)
    notes.add_argument("--out", type=Path)
    mirror = commands.add_parser("mirror-notes")
    mirror.add_argument("--version", required=True)
    mirror.add_argument("--in-dir", type=Path, required=True)
    mirror.add_argument("--tag-message", type=Path)
    mirror.add_argument("--out", type=Path)
    manifest = commands.add_parser("manifest")
    manifest.add_argument("--app", choices=APPS, required=True)
    manifest.add_argument("--tag", required=True)
    manifest.add_argument("--notes", type=Path, required=True)
    manifest.add_argument("--dir", type=Path, required=True)
    keys = commands.add_parser("public-keys")
    keys.add_argument("--keys", type=Path, required=True)
    keys.add_argument("--out", type=Path, required=True)
    again = commands.add_parser("retry", help="run a package build, and once more if it fails")
    again.add_argument("--what", required=True, help="the package, for the log")
    again.add_argument("--tries", type=int, default=2)
    again.add_argument("--wait", type=float, default=20, help="seconds between tries")
    again.add_argument("build", nargs=argparse.REMAINDER, metavar="-- COMMAND", help="the build to run")
    commands.add_parser("self-test")
    args = parser.parse_args()
    if args.rehearsal:
        if os.environ.get("GITHUB_ACTIONS") == "true":
            fail("--rehearsal is for one PC, never for a release built on GitHub")
        global REHEARSAL
        REHEARSAL = True

    if args.command == "stage-desktop":
        for path in stage_desktop(args.version, args.artifacts, args.out, args.require_platform):
            print(path.name)
    elif args.command == "retry":
        build = args.build[1:] if args.build[:1] == ["--"] else args.build
        if not build:
            fail("retry needs the build to run after --")
        sys.exit(retry(build, args.what, args.tries, args.wait))
    elif args.command == "stage-android":
        print(stage_android(args.version, args.apk, args.out).name)
    elif args.command == "stage-ios":
        print(stage_ios(args.version, args.ipa, args.out).name)
    elif args.command == "verify-carrier":
        verify_carrier(args.tag, args.ipa)
        print(f"{args.tag}: the carrier's IPA is the one the tag names")
    elif args.command == "verify-release":
        verify_release(args.tag, args.dir, args.swift_keys, args.sha256)
    elif args.command == "notes":
        version_of(args.tag, args.app)
        text = release_notes(args.app, args.tag)
        if args.out:
            args.out.write_text(text + "\n", encoding="utf-8", newline="\n")
        else:
            print(text)
    elif args.command == "mirror-notes":
        if not args.in_dir.is_dir():
            fail(f"{args.in_dir} is not a directory")
        app_bodies = {}
        for app in ("android", "desktop", "ios"):
            path = args.in_dir / f"{app}.md"
            if path.is_file():
                app_bodies[app] = path.read_text(encoding="utf-8")
        tag_message = None
        if args.tag_message and args.tag_message.is_file():
            tag_message = args.tag_message.read_text(encoding="utf-8")
        text = mirror_notes(args.version, app_bodies, tag_message=tag_message)
        if args.out:
            args.out.write_text(text, encoding="utf-8", newline="\n")
        else:
            print(text, end="")
    elif args.command == "manifest":
        print(write_manifest(args.app, args.tag, args.notes.read_text(encoding="utf-8").strip(), args.dir))
    elif args.command == "public-keys":
        for path in public_keys(args.keys, args.out):
            print(path)
    else:
        self_test()


if __name__ == "__main__":
    main()

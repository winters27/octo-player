#!/usr/bin/env python3
"""Sync canonical fixtures/i18n/*.json into shared/core and ios/Sources/OctoKit with strict checks."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "fixtures" / "i18n"
DESTS = [
    ROOT / "shared" / "core" / "src" / "commonMain" / "resources" / "app" / "winters" / "octo" / "i18n",
    ROOT / "ios" / "Sources" / "OctoWords" / "Locales",
]
SOURCE_ROOTS = [
    ROOT / "app" / "src" / "main",
    ROOT / "desktop" / "src" / "main",
    ROOT / "shared" / "core" / "src" / "commonMain",
    ROOT / "ios" / "Sources",
]
PLACEHOLDER_RE = re.compile(r"\{[a-zA-Z0-9_]+\}|%[0-9$]*[dsf]")
FORBIDDEN_DASHES = ("\u2014", "\u2013")
STRING_KEY_RES = (
    re.compile(r'\b(?:OctoStrings(?:\.shared)?|language|strings|LocalOctoStrings\.current|OctoStrings\.currentNonReactive\(\))\s*(?:\.\s*(?:t|get)\(\s*|\[\s*)"([a-z][a-z0-9_.]*)"'),
    re.compile(r'\b(?:titleKey|summaryKey|sectionKey|labelKey|detailKey)\s*(?:=|:)\s*"([a-z][a-z0-9_.]*)"'),
)
PLURAL_KEY_RES = (
    re.compile(r'\b(?:OctoStrings(?:\.shared)?|language|strings|LocalOctoStrings\.current|OctoStrings\.currentNonReactive\(\))\s*\.\s*(?:p|pGrouped|plural|pluralGrouped)\(\s*"([a-z][a-z0-9_.]*)"'),
)


def lf(raw: bytes) -> bytes:
    return raw.replace(b"\r\n", b"\n").replace(b"\r", b"\n")


def placeholders(text: str) -> list[str]:
    return sorted(PLACEHOLDER_RE.findall(text))


def scan_source_keys(en_strings: dict[str, str], en_plurals: dict[str, dict]) -> tuple[list[str], int, int]:
    errors: list[str] = []
    string_refs = 0
    plural_refs = 0
    for src_root in SOURCE_ROOTS:
        if not src_root.exists():
            continue
        for ext in ("*.kt", "*.swift"):
            for path in sorted(src_root.rglob(ext)):
                text = path.read_text(encoding="utf-8")
                rel = path.relative_to(ROOT).as_posix()
                for pat in STRING_KEY_RES:
                    for match in pat.finditer(text):
                        string_refs += 1
                        key = match.group(1)
                        if key not in en_strings:
                            lineno = text.count("\n", 0, match.start()) + 1
                            errors.append(f"missing string key {key!r} at {rel}:{lineno}")
                for pat in PLURAL_KEY_RES:
                    for match in pat.finditer(text):
                        plural_refs += 1
                        key = match.group(1)
                        if key not in en_plurals:
                            lineno = text.count("\n", 0, match.start()) + 1
                            errors.append(f"missing plural key {key!r} at {rel}:{lineno}")
    return errors, string_refs, plural_refs


def validate(check_only: bool = False) -> dict[str, bytes]:
    files = sorted(SRC.glob("*.json"))
    if not files:
        raise SystemExit(f"No locale catalogs found in {SRC}")
    raw_by_name: dict[str, bytes] = {}
    parsed: dict[str, dict] = {}
    for path in files:
        raw = path.read_bytes()
        if b"\r" in raw:
            raw = lf(raw)
            if not check_only:
                path.write_bytes(raw)
        data = json.loads(raw.decode("utf-8"))
        raw_by_name[path.name] = raw
        parsed[path.stem] = data

    if "en" not in parsed:
        raise SystemExit("Canonical en.json is missing")
    en_strings = parsed["en"]["strings"]
    en_plurals = parsed["en"]["plurals"]

    errors: list[str] = []
    for locale, data in parsed.items():
        strings = data.get("strings", {})
        plurals = data.get("plurals", {})
        if set(strings.keys()) != set(en_strings.keys()):
            missing = sorted(set(en_strings) - set(strings))
            extra = sorted(set(strings) - set(en_strings))
            errors.append(f"{locale}: strings key mismatch missing={missing} extra={extra}")
        if set(plurals.keys()) != set(en_plurals.keys()):
            missing = sorted(set(en_plurals) - set(plurals))
            extra = sorted(set(plurals) - set(en_plurals))
            errors.append(f"{locale}: plurals key mismatch missing={missing} extra={extra}")
        for key, value in strings.items():
            if not isinstance(value, str) or not value.strip():
                errors.append(f"{locale}: blank string {key}")
                continue
            for dash in FORBIDDEN_DASHES:
                if dash in value:
                    errors.append(f"{locale}: forbidden dash in string {key}: {value!r}")
            if key in en_strings and placeholders(value) != placeholders(en_strings[key]):
                errors.append(f"{locale}: placeholder mismatch in {key}: {placeholders(value)} != {placeholders(en_strings[key])}")
        for key, forms in plurals.items():
            required = ("one", "few", "many", "other") if locale == "ru" else ("one", "other")
            for form in required:
                val = forms.get(form)
                if not isinstance(val, str) or not val.strip():
                    errors.append(f"{locale}: blank plural {key}.{form}")
                    continue
                for dash in FORBIDDEN_DASHES:
                    if dash in val:
                        errors.append(f"{locale}: forbidden dash in plural {key}.{form}: {val!r}")
                if key in en_plurals and placeholders(val) != placeholders(en_plurals[key]["other"]):
                    errors.append(f"{locale}: placeholder mismatch in plural {key}.{form}")

    src_errors, string_refs, plural_refs = scan_source_keys(en_strings, en_plurals)
    errors.extend(src_errors)

    if errors:
        raise SystemExit("\n".join(errors))
    return raw_by_name, string_refs, plural_refs


def main() -> int:
    check_only = "--check" in sys.argv
    raw_by_name, string_refs, plural_refs = validate(check_only)
    for dest in DESTS:
        dest.mkdir(parents=True, exist_ok=True)
        for name, raw in raw_by_name.items():
            target = dest / name
            if check_only:
                if not target.exists() or lf(target.read_bytes()) != raw:
                    raise SystemExit(f"Drift detected: {target} does not match {SRC / name}")
            else:
                target.write_bytes(raw)
    print(
        f"OK: {len(raw_by_name)} locale catalogs validated and synced "
        f"({string_refs} string refs, {plural_refs} plural refs verified)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

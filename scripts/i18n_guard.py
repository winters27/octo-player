#!/usr/bin/env python3
"""English-text guard for the Octo apps.

Fails the build on five ways English slips past the catalog:

1. a user-facing string literal in Kotlin or Swift app code that never became a catalog key,
2. a Russian catalog value identical to its English one (outside a short allowlist of names),
3. a plural built by hand in English (`if (n == 1) "song" else "songs"`, `+ "s"`, `"$n songs"`),
4. in a file listed in STRICT_FILES, any literal holding an English word at all (lowercase
   fragments such as "by $owner" too), any hand plural, whatever the baseline says,
5. a Russian value in the namespaces the Family and Bring your music work owns (RU_RULE_PREFIXES,
   RU_RULE_KEYS) that breaks the house rules: no letter yo, quotes only as guillemets, a person's
   name only at the start, after ": " or inside guillemets and never before a past-tense verb, and
   one agreeing {count} in each plural form.

Rules 1 and 3 ratchet against scripts/i18n-baseline.json: a file may never hold more hits than its
baseline, and a file not in the baseline may hold none, so legacy files never block while new
English cannot land. A file joins STRICT_FILES once all its words come from the catalog, and never
leaves. `--strict FILE...` checks files by rule 4 before they join. `--tighten` lowers baseline
counts to what the tree holds now (it never raises one); `--report` prints totals per platform and
the biggest files. The check itself only reads files.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BASELINE = ROOT / "scripts" / "i18n-baseline.json"
CATALOGS = ROOT / "fixtures" / "i18n"
SOURCE_ROOTS = {
    "android": ROOT / "app" / "src" / "main",
    "desktop": ROOT / "desktop" / "src" / "main",
    "shared": ROOT / "shared" / "core" / "src" / "commonMain",
    "iphone": ROOT / "ios" / "Sources",
}
RU_SAME_AS_EN_ALLOWED = frozenset({
    "accent.octo",
    "family.quality.flac",
    "family.quality.mp3",
    "gateway.label_client_id",
    "gateway.label_client_secret",
    "gateway.name_authelia",
    "gateway.name_authentik",
    "gateway.name_cloudflare_access",
    "imports.origin_spotify",
    "lang.en",
    "scrobbling.as_user",
    "settings.page.discord",
    "siri.settings_group",
    "theme.material",
    "theme.octo",
})
STRICT_FILES = (
    "subsonic/src/main/kotlin/app/winters/octo/subsonic/FamilyWeb.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/connection/GatewayWords.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/connection/ServerSaid.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyJoin.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyModel.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyNotices.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyPopups.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyRemoval.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyRules.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/FamilyWords.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/GettingStarted.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/HandOver.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/family/HandOverSource.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/BrandMarks.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/GetMyMusic.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/ImportGuide.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/ImportModel.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/ImportWords.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/KeepCard.kt",
    "shared/core/src/commonMain/kotlin/app/winters/octo/ui/imports/PlayFromWeb.kt",
    "app/src/main/java/app/winters/octo/data/SessionRepository.kt",
    "app/src/main/java/app/winters/octo/data/SessionStore.kt",
    "app/src/main/java/app/winters/octo/family/FamilyHub.kt",
    "app/src/main/java/app/winters/octo/family/FamilyNotices.kt",
    "app/src/main/java/app/winters/octo/i18n/LanguageStore.kt",
    "app/src/main/java/app/winters/octo/playback/WebWait.kt",
    "app/src/main/java/app/winters/octo/ui/common/BrandMark.kt",
    "app/src/main/java/app/winters/octo/ui/family/FamilyQrViews.kt",
    "app/src/main/java/app/winters/octo/ui/family/FamilyRemoveSheets.kt",
    "app/src/main/java/app/winters/octo/ui/family/FamilyScreen.kt",
    "app/src/main/java/app/winters/octo/ui/family/FamilySheets.kt",
    "app/src/main/java/app/winters/octo/ui/family/GettingStartedCard.kt",
    "app/src/main/java/app/winters/octo/ui/imports/GetMyMusicItems.kt",
    "app/src/main/java/app/winters/octo/ui/imports/ImportCards.kt",
    "app/src/main/java/app/winters/octo/ui/imports/ImportScreen.kt",
    "app/src/main/java/app/winters/octo/ui/nav/MainShell.kt",
    "app/src/main/java/app/winters/octo/ui/nav/Routes.kt",
    "app/src/main/java/app/winters/octo/ui/signin/SignInScreen.kt",
    "app/src/main/java/app/winters/octo/ui/signin/SignInViewModel.kt",
    "design/src/main/java/app/winters/octo/design/AccentButton.kt",
    "design/src/main/java/app/winters/octo/design/Buttons.kt",
    "design/src/main/java/app/winters/octo/design/GlazeButton.kt",
    "design/src/main/java/app/winters/octo/design/LookKit.kt",
    "design/src/main/java/app/winters/octo/design/material/MaterialKit.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/family/DesktopQr.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/family/FamilyDialogs.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/family/FamilySheets.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/family/FamilyWatch.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/imports/ImportFiles.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/FamilyPage.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/GetMyMusicSection.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/HeadsUpSheet.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/ImportPage.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/ImportPlay.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/JoinFlow.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/JoinedFields.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/KeepCopies.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/SignInForm.kt",
    "desktop/src/main/kotlin/app/winters/octo/desktop/pages/SignInPage.kt",
    "ios/Sources/OctoKit/Family/FamilyWords.swift",
    "ios/Sources/OctoKit/Family/FamilyModel.swift",
    "ios/Sources/OctoKit/Family/FamilyModels.swift",
    "ios/Sources/OctoKit/Family/HandOver.swift",
    "ios/Sources/OctoKit/Family/HandOverSource.swift",
    "ios/Sources/OctoKit/Family/GettingStarted.swift",
    "ios/Sources/OctoKit/Imports/ImportGuide.swift",
    "ios/Sources/OctoKit/Imports/ImportCards.swift",
    "ios/Sources/OctoKit/Imports/BrandMarks.swift",
    "ios/Sources/OctoKit/Imports/MarkPath.swift",
    "ios/Sources/OctoKit/Server/SignInWords.swift",
    "ios/Sources/OctoKit/Server/SignInHead.swift",
    "ios/Sources/Octo/Family/FamilyLeaving.swift",
    "ios/Sources/Octo/Family/FamilyNotices.swift",
    "ios/Sources/Octo/Family/FamilySheets.swift",
    "ios/Sources/Octo/Family/QrScanner.swift",
    "ios/Sources/Octo/Import/HeadsUpSheet.swift",
    "ios/Sources/Octo/Import/ImportSupport.swift",
    "ios/Sources/Octo/SignIn/SignInView.swift",
    "ios/Sources/Octo/SignIn/FormGroups.swift",
    "ios/Sources/Octo/SignIn/JoinedFields.swift",
    "ios/Sources/Octo/Design/BrandMarkView.swift",
)
STRICT_NAMES = frozenset({
    "Amperfy", "Feishin", "Navidrome", "Octo", "Substreamer", "Subsonic", "Symfonium", "Tempo", "TuneMyMusic",
})
STRICT_CODE_LINE = re.compile(r"@SerialName|\bheader\(|addHeader|Regex\(|toMediaType|ofPattern\(|override\s+fun\s+toString|var\s+description:")
INNER_TEMPLATE = re.compile(r"\$\{[^{}]*\}")
HEX_COLOR = re.compile(r"^#[0-9A-Fa-f]{3,8}$")
ANDROID_NAME = re.compile(r"^(?:android|androidx|app\.winters\.octo)(?:\.[A-Za-z0-9_]+)+$")
CODE_PREFIX = re.compile(r"^[a-z0-9_]+[.:/-]$")
PATH_SHAPED = re.compile(r"^[/#A-Za-z0-9_.:?=&%-]*/[/#A-Za-z0-9_.:?=&%-]*$")
FORMAT_PATTERN = re.compile(r"^[yMdHhmsSaE:.,/ '-]+$")
RU_RULE_PREFIXES = ("family.", "imports.", "signin.", "join.", "share.", "gateway.")
RU_RULE_KEYS = frozenset({"action.import", "common.by_owner", "nav.bring_music", "nav.family"})
PERSON_PLACEHOLDER = re.compile(r"\{(?:name|approver|owner|ownerName|username)\}")
PAST_TENSE = re.compile(r"^\s+([а-яА-Я]+(?:л|ла|ло|ли))(?![а-яА-Я])")
NOT_PAST_TENSE = frozenset({"или", "Или"})
STATEMENT_START = re.compile(r"^\s*(?:(?:public|private|internal)\s+)?(?:static\s+let|let|val|var)\s")
KEYED_TITLE = re.compile(r"\btitleKey\s*[:=]\s*\"")
KEYED_SUMMARY = re.compile(r"\bsummaryKey\s*[:=]\s*\"")

STRING_LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
KOTLIN_TEMPLATE = re.compile(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*")
SWIFT_TEMPLATE = re.compile(r"\\\([^)]*\)")
WORD = re.compile(r"[A-Za-z]{2,}")
CODE_SHAPED = re.compile(r"^[a-z0-9_]+([.:/-][a-z0-9_]+)+$|^[A-Za-z0-9_]+$|^[a-z]+[A-Z][A-Za-z0-9]*$")
KEY_SHAPED = re.compile(r"^[a-z0-9_]+([.:/-][a-z0-9_]+)*$|^[A-Z0-9_]+$|^[a-z]+[A-Z][A-Za-z0-9]*$")
LEADING_TEMPLATE = re.compile(r"^(?:\$\{[^}]*\}|\$[A-Za-z_]|\\\()")

UI_CALL = re.compile(
    r"(?:\b(?:Text|Button|Label|Toggle|Link|Section|MoreItem|SettingRow|SettingsRow|ChoiceRow|SwitchRow|"
    r"GlassMenuAction|QuietButton|QuietLyrics|EmptyNote|FailedLine|BarButton|PageHeader|SheetBar|"
    r"IntentDialog|IntentDescription|CPListItem|CPListTemplate|CPAlertAction|CPGridButton|LocalizedStringResource|"
    r"item)\s*\(\s*"
    r"|\.(?:navigationTitle|accessibilityLabel|accessibilityHint|alert|confirmationDialog|help|badge|"
    r"configurationDisplayName|description)\s*\(\s*"
    r"|\b(?:text|title|shortTitle|label|contentDescription|placeholder|detail|summary|helper|message|subtitle|caption|"
    r"hint|description|accessibilityLabel|dialog|prompt|header|footer|emptyText|buttonText)\s*[:=]\s*"
    r"|:\s*LocalizedStringResource\s*=\s*)$"
)
PLIST_USAGE = re.compile(r"<key>(NS\w+UsageDescription)</key>\s*<string>([^<]*)</string>")
NOT_UI_LINE = re.compile(
    r"\b(?:Log\.[a-z]|log[A-Z(]|logger|Logger|println|print\(|NSLog|os_log|debugPrint|assert|precondition|"
    r"require\(|check\(|error\(|fatalError|throw\b|Exception\(|Error\(|Regex\(|NSRegularExpression|"
    r"@Query|@SerialName|@Json|CodingKeys|rawQuery|execSQL|SELECT\b|INSERT\b|UPDATE\b|DELETE FROM|CREATE\b|"
    r"UserDefaults|forKey:|putString|getString|Notification\.Name|"
    r"setValue\(|forHTTPHeaderField|header\(|addHeader|MediaType|contentType|mimeType|URL\(string:|Uri\.parse|"
    r"@Test|@DisplayName|testTag|accessibilityIdentifier|semantics\s*\{\s*testTag)"
)
CONST_SENTENCE = re.compile(r"\b(?:const\s+val|let|static\s+let|public\s+let|private\s+let|val)\s+[A-Za-z_][A-Za-z0-9_]*\s*(?::\s*String\s*)?=\s*$")

HAND_PLURALS = (
    re.compile(r"==\s*1\s*\)\s*\"[^\"\n]*\"\s*else\s*\""),
    re.compile(r"==\s*1\s*\?\s*\"[^\"\n]*\"\s*:\s*\""),
    re.compile(r"\+\s*\"s\"(?!\w)"),
    re.compile(r"\"s\"\s*(?:else|:)\s*\"\"|\"\"\s*(?:else|:)\s*\"s\""),
    re.compile(
        r"(?:\$\{?[A-Za-z_][A-Za-z0-9_.()]*\}?|\\\([^)]*\))\s+(?:other\s+)?"
        r"(?:songs|tracks|albums|artists|playlists|genres|folders|stations|days|hours|minutes|seconds|items|"
        r"files|servers|people|plays|results|discs|filters|devices|members|lists)\b"
    ),
)
HAND_PLURAL = re.compile("|".join(f"(?:{p.pattern})" for p in HAND_PLURALS))


def literal_text(raw: str, swift: bool) -> str:
    text = SWIFT_TEMPLATE.sub(" ", raw) if swift else KOTLIN_TEMPLATE.sub(" ", raw)
    return text.replace("\\n", " ").replace("\\t", " ").strip()


def starts_like_words(text: str, after_template: bool) -> bool:
    return bool(text) and (text[0].isupper() or text[0].isdigit() or (after_template and text[0].isalpha()))


def reads_as_ui_text(text: str, after_template: bool) -> bool:
    if not starts_like_words(text, after_template) or KEY_SHAPED.match(text):
        return False
    return bool(WORD.search(text))


def reads_as_sentence(text: str, after_template: bool) -> bool:
    if not starts_like_words(text, after_template) or CODE_SHAPED.match(text):
        return False
    words = WORD.findall(text)
    return len(words) >= 2 and " " in text and not any(c in text for c in "{}<>=;|@#\\")


def is_comment(line: str) -> bool:
    stripped = line.lstrip()
    return stripped.startswith(("//", "*", "/*", "///"))


@dataclass
class Hit:
    rule: str
    path: str
    line: int
    text: str


@dataclass
class Scan:
    literals: dict[str, list[Hit]] = field(default_factory=dict)
    plurals: dict[str, list[Hit]] = field(default_factory=dict)


def keyed_statement_lines(lines: list[str]) -> set[int]:
    """Line numbers of declarations, like a settings index entry, whose title and summary both come
    from catalog keys: their English literals are fallbacks no one sees."""
    keyed: set[int] = set()
    start = None
    for index, line in enumerate(lines + ["val end = 0"], start=1):
        if STATEMENT_START.match(line) or index == len(lines) + 1:
            if start is not None:
                block = "\n".join(lines[start - 1: index - 1])
                if KEYED_TITLE.search(block) and KEYED_SUMMARY.search(block):
                    keyed.update(range(start, index))
            start = index
    return keyed


def scan_file(path: Path, scan: Scan, rel: str | None = None) -> None:
    rel = rel or path.relative_to(ROOT).as_posix()
    swift = path.suffix == ".swift"
    in_block_comment = False
    in_raw = False
    lines = path.read_text(encoding="utf-8").splitlines()
    keyed = keyed_statement_lines(lines)
    for lineno, line in enumerate(lines, start=1):
        if in_block_comment:
            if "*/" in line:
                in_block_comment = False
            continue
        if line.lstrip().startswith("/*") and "*/" not in line:
            in_block_comment = True
            continue
        if line.count('"""') % 2 == 1:
            in_raw = not in_raw
            continue
        if in_raw or '"' not in line or is_comment(line) or '"""' in line:
            continue
        code = line
        for match in HAND_PLURAL.finditer(code):
            scan.plurals.setdefault(rel, []).append(Hit("plural", rel, lineno, match.group(0).strip()))
        if lineno in keyed or NOT_UI_LINE.search(code):
            continue
        for match in STRING_LITERAL.finditer(code):
            text = literal_text(match.group(1), swift)
            after_template = LEADING_TEMPLATE.match(match.group(1)) is not None
            before = code[max(0, match.start() - 60): match.start()]
            if UI_CALL.search(before):
                counts = reads_as_ui_text(text, after_template)
            else:
                counts = reads_as_sentence(text, after_template) or (
                    CONST_SENTENCE.search(before) is not None and reads_as_ui_text(text, after_template) and " " in text
                )
            if counts:
                scan.literals.setdefault(rel, []).append(Hit("literal", rel, lineno, match.group(1)))


def scan_plist(path: Path, scan: Scan, rel: str | None = None) -> None:
    rel = rel or path.relative_to(ROOT).as_posix()
    text = path.read_text(encoding="utf-8", errors="replace")
    for match in PLIST_USAGE.finditer(text):
        if reads_as_ui_text(match.group(2), False):
            lineno = text.count("\n", 0, match.start(2)) + 1
            scan.literals.setdefault(rel, []).append(Hit("literal", rel, lineno, match.group(2)))


def scan_tree() -> Scan:
    scan = Scan()
    for root in SOURCE_ROOTS.values():
        if not root.exists():
            continue
        for ext in ("*.kt", "*.swift"):
            for path in sorted(root.rglob(ext)):
                scan_file(path, scan)
    for path in sorted((ROOT / "ios").glob("*.plist")):
        scan_plist(path, scan)
    return scan


def flatten_templates(line: str) -> str:
    while True:
        flat = INNER_TEMPLATE.sub("$_", line)
        if flat == line:
            return flat
        line = flat


def strict_counts(raw: str, swift: bool) -> bool:
    words = [word for word in WORD.findall(literal_text(raw, swift)) if word not in STRICT_NAMES]
    if not words:
        return False
    shape = (SWIFT_TEMPLATE if swift else KOTLIN_TEMPLATE).sub("x", raw)
    return not any(rule.match(shape) for rule in (KEY_SHAPED, CODE_SHAPED, HEX_COLOR, FORMAT_PATTERN, PATH_SHAPED, ANDROID_NAME, CODE_PREFIX))


def scan_strict(path: Path, rel: str | None = None) -> list[Hit]:
    rel = rel or path.relative_to(ROOT).as_posix()
    swift = path.suffix == ".swift"
    hits: list[Hit] = []
    in_block_comment = False
    in_raw = False
    for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        if in_block_comment:
            if "*/" in line:
                in_block_comment = False
            continue
        if line.lstrip().startswith("/*") and "*/" not in line:
            in_block_comment = True
            continue
        if line.count('"""') % 2 == 1:
            in_raw = not in_raw
            hits.append(Hit("strict", rel, lineno, '"""'))
            continue
        if in_raw:
            hits.append(Hit("strict", rel, lineno, line.strip()))
            continue
        if '"' not in line or is_comment(line):
            continue
        for match in HAND_PLURAL.finditer(line):
            hits.append(Hit("plural", rel, lineno, match.group(0).strip()))
        if STRICT_CODE_LINE.search(line):
            continue
        for match in STRING_LITERAL.finditer(flatten_templates(line)):
            if strict_counts(match.group(1), swift):
                hits.append(Hit("strict", rel, lineno, match.group(1)))
    return hits


def strict_problems(paths: list[str]) -> list[str]:
    problems = []
    for rel in paths:
        path = ROOT / rel
        if not path.exists():
            problems.append(f"{rel}: listed in STRICT_FILES but missing. Fix the path; a file never leaves the list.")
            continue
        hits = scan_strict(path, rel)
        if hits:
            shown = "\n".join(f"    {h.path}:{h.line}  {h.rule}  \"{h.text}\"" for h in hits)
            problems.append(
                f"{rel}: strict file holds English. Move it to fixtures/i18n (en.json and ru.json) and read it "
                f"with OctoStrings, or make it code-shaped if it is not words:\n{shown}"
            )
    return problems


def ru_rule_owned(key: str) -> bool:
    return key.startswith(RU_RULE_PREFIXES) or key in RU_RULE_KEYS


def ru_value_problems(where: str, value: str, plural: bool) -> list[str]:
    problems = []
    if "ё" in value or "Ё" in value:
        problems.append(f"ru.json: {where} uses the letter yo; write е: {value!r}")
    if any(q in value for q in '"“”„'):
        problems.append(f"ru.json: {where} quotes with \" or “”; use «»: {value!r}")
    for match in PERSON_PLACEHOLDER.finditer(value):
        start = match.start()
        before = value[:start]
        placed = start == 0 or before.endswith(": ") or before.count("«") > before.count("»")
        if not placed:
            problems.append(f"ru.json: {where} puts {match.group(0)} mid-sentence; put it first, after \": \" or in «»: {value!r}")
        verb = PAST_TENSE.match(value[match.end():])
        if verb and verb.group(1) not in NOT_PAST_TENSE:
            problems.append(f"ru.json: {where} puts a past-tense verb after {match.group(0)}, which would need its gender: {value!r}")
    if plural and value.count("{count}") != 1:
        problems.append(f"ru.json: {where} needs exactly one {{count}} for its form to agree with: {value!r}")
    return problems


def ru_rules(ru: dict | None = None) -> list[str]:
    ru = ru if ru is not None else json.loads((CATALOGS / "ru.json").read_text(encoding="utf-8"))
    problems = []
    for key, value in ru["strings"].items():
        if ru_rule_owned(key):
            problems += ru_value_problems(repr(key), value, plural=False)
    for key, forms in ru["plurals"].items():
        if ru_rule_owned(key):
            for form, value in forms.items():
                problems += ru_value_problems(f"plural {key}.{form}", value, plural=True)
    return problems


def ru_same_as_en(en: dict | None = None, ru: dict | None = None) -> list[str]:
    en = en if en is not None else json.loads((CATALOGS / "en.json").read_text(encoding="utf-8"))
    ru = ru if ru is not None else json.loads((CATALOGS / "ru.json").read_text(encoding="utf-8"))
    problems = []
    for key, value in en["strings"].items():
        if key in RU_SAME_AS_EN_ALLOWED:
            continue
        if ru["strings"].get(key) == value and re.search(r"[A-Za-z]{2,}", value):
            problems.append(f"ru.json: {key!r} is still English: {value!r}")
    for key, forms in en["plurals"].items():
        if key in RU_SAME_AS_EN_ALLOWED:
            continue
        ru_forms = ru["plurals"].get(key, {})
        for form, value in forms.items():
            if ru_forms.get(form) == value and re.search(r"[A-Za-z]{2,}", value):
                problems.append(f"ru.json: plural {key}.{form} is still English: {value!r}")
    return problems


def load_baseline() -> dict[str, dict[str, int]]:
    if not BASELINE.exists():
        return {"literals": {}, "plurals": {}}
    data = json.loads(BASELINE.read_text(encoding="utf-8"))
    return {"literals": data.get("literals", {}), "plurals": data.get("plurals", {})}


def write_baseline(baseline: dict[str, dict[str, int]]) -> None:
    out = {
        "_about": "Per-file counts scripts/i18n_guard.py allows. Only ever lower these: run "
                  "`python scripts/i18n_guard.py --tighten` after moving text to the catalog.",
        "literals": dict(sorted((k, v) for k, v in baseline["literals"].items() if v > 0)),
        "plurals": dict(sorted((k, v) for k, v in baseline["plurals"].items() if v > 0)),
    }
    BASELINE.write_text(json.dumps(out, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")


def over_baseline(found: dict[str, list[Hit]], allowed: dict[str, int], what: str) -> list[str]:
    problems = []
    for rel, hits in sorted(found.items()):
        limit = allowed.get(rel, 0)
        if len(hits) > limit:
            shown = "\n".join(f"    {h.path}:{h.line}  \"{h.text}\"" for h in hits)
            problems.append(
                f"{rel}: {len(hits)} {what}, the baseline allows {limit}. Move the new text to "
                f"fixtures/i18n (en.json and ru.json) and read it with OctoStrings. Candidates:\n{shown}"
            )
    return problems


def platform_of(rel: str) -> str:
    for name, root in SOURCE_ROOTS.items():
        if rel.startswith(root.relative_to(ROOT).as_posix() + "/"):
            return name
    return "other"


def report(scan: Scan) -> None:
    for title, found in (("Hardcoded user-facing literals", scan.literals), ("Hand-built plurals", scan.plurals)):
        totals: dict[str, int] = {}
        for rel, hits in found.items():
            totals[platform_of(rel)] = totals.get(platform_of(rel), 0) + len(hits)
        print(f"{title}: {sum(totals.values())}")
        for name in SOURCE_ROOTS:
            print(f"  {name:8} {totals.get(name, 0)}")
        for rel, hits in sorted(found.items(), key=lambda kv: -len(kv[1]))[:15]:
            print(f"    {len(hits):4}  {rel}")


SELF_TEST_CASES = (
    ("A.kt", 'Text("Play")', 1, 0),
    ("A.kt", 'Text(OctoStrings.t("action.play"))', 0, 0),
    ("A.kt", 'MoreItem("Keep downloaded", OctoIcons.Download)', 1, 0),
    ("A.kt", 'Log.d(TAG, "Starting the download now")', 0, 0),
    ("A.kt", 'val shown = "All ${counts.total} on this phone"', 1, 0),
    ("A.kt", 'val line = "${counts.onPhone} of ${counts.total} on this phone"', 1, 0),
    ("A.kt", 'val words = if (n == 1) "song" else "songs"', 0, 1),
    ("A.kt", 'val words = "$n songs"', 0, 1),
    ("A.kt", 'val words = count.toString() + " song" + "s"', 0, 1),
    ("A.kt", '// Text("Only a comment")', 0, 0),
    ("A.kt", 'const val KEEP = "Keep downloaded"', 1, 0),
    ("A.kt", 'private const val PREF_KEY = "keep_downloaded"', 0, 0),
    ("B.swift", 'QuietLyrics(text: "Instrumental", ink: ink)', 1, 0),
    ("B.swift", 'Image(systemName: "play.fill")', 0, 0),
    ("B.swift", 'Text(OctoStrings.t("lyrics.none"))', 0, 0),
    ("B.swift", 'let line = "\\(count) songs"', 0, 1),
    ("B.swift", 'let line = count == 1 ? "song" : "songs"', 0, 1),
    ("B.swift", '.navigationTitle("Siri and Shortcuts")', 1, 0),
    ("B.swift", 'return IntentDialog("Nothing is playing right now.")', 1, 0),
    ("B.swift", 'static var title: LocalizedStringResource = "Play a song"', 1, 0),
    ("B.swift", 'static let description = IntentDescription("Plays a song from your library.")', 1, 0),
    ("B.swift", '.configurationDisplayName("Now playing")', 1, 0),
    ("B.swift", 'AppShortcut(intent: PlaySong(), phrases: [], shortTitle: "Play song", systemImageName: "play")', 1, 0),
    ("B.swift", 'static var title: LocalizedStringResource = "siri.play_song"', 0, 0),
    ("C.swift", 'static let a = SettingEntry("a", .playback, "Siri and Shortcuts", "What to say",\n'
                '    titleKey: "siri.t", summaryKey: "siri.s")', 0, 0),
    ("C.swift", 'static let b = SettingEntry("b", .playback, "Skip silence", "Quiet stretches are skipped",\n'
                '    titleKey: "settings.skip")', 2, 0),
)

STRICT_SELF_TEST_CASES = (
    ('val by = "by $owner"', 1),
    ('val by = OctoStrings.t("imports.origin_by", "owner" to owner)', 0),
    ('throw HandOverException("The sign-in from your other device is damaged.")', 1),
    ('header(LANGUAGE_HEADER, "en")', 0),
    ('.header("X-Octo-Family", "1")', 0),
    ('MarkLayer(MarkFill.Brand("#25D1DA"), "M 1 2 L 3 4 Z")', 0),
    ('AppSteps("Symfonium", steps)', 0),
    ('DateTimeFormatter.ofPattern("HH:mm")', 0),
    ('const val NOT_MEMBER = "not_member"', 0),
    ('val words = "$n songs"', 2),
    ('val line = "Tap the ${tile} tile"', 1),
    ('// "Only a comment"', 0),
    ('val unit = "${String.format(locale, "%.0f", gb)} ${OctoStrings.t("unit.gb")}"', 0),
    ('val path = "members/${encodeComponent(name)}/reset"', 0),
    ('val line = "Sent to ${name.ifBlank { "your device" }}."', 1),
    ('override fun toString() = "Sheet(name=$name)"', 0),
    ('const val OPEN_FAMILY = "app.winters.octo.OPEN_FAMILY"', 0),
    ('val outside = id.startsWith("ext-")', 0),
    ('if (url.startsWith("octo:", ignoreCase = true)) open()', 0),
    ('val line = "Open the app."', 1),
    ('val line = "app. winters"', 1),
)
RU_RULE_SELF_TEST = (
    ("family.a", "Удалить: {name}", 0),
    ("family.b", "{name} больше не в семье.", 0),
    ("family.c", "Вы в семье {name}", 1),
    ("family.d", "{name} выбрал пароль.", 1),
    ("family.e", "Ещё раз", 1),
    ("family.f", "Нажмите \"Да\"", 1),
    ("family.g", "Список «{name}» готов", 0),
    ("album.h", "Ещё {name} выбрал", 0),
)


def self_test() -> int:
    import tempfile

    failures = []
    with tempfile.TemporaryDirectory() as tmp:
        for name, line, want_literals, want_plurals in SELF_TEST_CASES:
            path = Path(tmp) / name
            path.write_text(line + "\n", encoding="utf-8")
            scan = Scan()
            scan_file(path, scan, rel=name)
            got = (sum(map(len, scan.literals.values())), sum(map(len, scan.plurals.values())))
            if got != (want_literals, want_plurals):
                failures.append(f"{name}: {line!r} gave literals/plurals {got}, expected {(want_literals, want_plurals)}")
    with tempfile.TemporaryDirectory() as tmp:
        for line, want in STRICT_SELF_TEST_CASES:
            path = Path(tmp) / "S.kt"
            path.write_text(line + "\n", encoding="utf-8")
            got = len(scan_strict(path, "S.kt"))
            if got != want:
                failures.append(f"strict: {line!r} gave {got} hits, expected {want}")
    for key, value, want in RU_RULE_SELF_TEST:
        got = len(ru_rules({"strings": {key: value}, "plurals": {}}))
        if got != want:
            failures.append(f"ru rules: {key}={value!r} gave {got} problems, expected {want}")
    plural = ru_rules({"strings": {}, "plurals": {"imports.p": {"one": "{count} трек из {count}", "few": "{count} трека"}}})
    if len(plural) != 1 or "imports.p.one" not in plural[0]:
        failures.append(f"ru rules: plural case gave {plural}, expected imports.p.one only")
    en = {"strings": {"a.b": "Play", "lang.en": "English", "c.d": "42"}, "plurals": {"p": {"one": "{count} song", "other": "{count} songs"}}}
    ru = {"strings": {"a.b": "Play", "lang.en": "English", "c.d": "42"}, "plurals": {"p": {"one": "{count} песня", "other": "{count} songs"}}}
    same = ru_same_as_en(en, ru)
    if len(same) != 2 or not any("'a.b'" in s for s in same) or not any("p.other" in s for s in same):
        failures.append(f"ru_same_as_en found {same}, expected a.b and p.other only")
    if failures:
        print("i18n guard self-test failed:\n" + "\n".join(failures), file=sys.stderr)
        return 1
    print(
        f"i18n guard self-test OK ({len(SELF_TEST_CASES)} source cases, {len(STRICT_SELF_TEST_CASES)} strict cases, "
        f"{len(RU_RULE_SELF_TEST) + 1} Russian rule cases, catalog case)"
    )
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--report", action="store_true", help="print totals per platform and the biggest files")
    parser.add_argument("--tighten", action="store_true", help="lower baseline counts to the current tree (never raises)")
    parser.add_argument("--init-baseline", action="store_true", help="write the baseline from the current tree (first run only)")
    parser.add_argument("--stamp", type=Path, help="file to touch on success, for build up-to-date checks")
    parser.add_argument("--self-test", action="store_true", help="check the guard's own rules on known cases first")
    parser.add_argument("--strict", nargs="+", metavar="FILE", help="check these files by the strict rule only, before they join STRICT_FILES")
    parser.add_argument("--ios-only", action="store_true", help="check only ios/ files in STRICT_FILES (for an iOS-only release export tree)")
    args = parser.parse_args(argv)

    if args.self_test and self_test() != 0:
        return 1
    if args.strict:
        rels = [Path(f).resolve().relative_to(ROOT).as_posix() for f in args.strict]
        problems = strict_problems(rels)
        if problems:
            print("i18n guard failed:\n" + "\n".join(problems), file=sys.stderr)
            return 1
        print(f"i18n guard OK: {len(rels)} files hold no English")
        return 0
    scan = scan_tree()
    if args.report:
        report(scan)
        return 0
    if args.init_baseline:
        if BASELINE.exists():
            print(f"{BASELINE.relative_to(ROOT)} exists; use --tighten", file=sys.stderr)
            return 2
        write_baseline({
            "literals": {rel: len(h) for rel, h in scan.literals.items()},
            "plurals": {rel: len(h) for rel, h in scan.plurals.items()},
        })
        print(f"Wrote {BASELINE.relative_to(ROOT)}")
        return 0

    baseline = load_baseline()
    if args.tighten:
        tightened = {
            kind: {rel: min(limit, len(getattr(scan, kind).get(rel, []))) for rel, limit in baseline[kind].items()}
            for kind in ("literals", "plurals")
        }
        write_baseline(tightened)
        before = sum(sum(v.values()) for v in baseline.values())
        after = sum(sum(v.values()) for v in tightened.values())
        print(f"Baseline tightened: {before} -> {after}")
        return 0

    strict_list = [f for f in STRICT_FILES if f.startswith("ios/")] if args.ios_only else list(STRICT_FILES)
    problems = ru_same_as_en()
    problems += ru_rules()
    problems += strict_problems(strict_list)
    problems += over_baseline(scan.literals, baseline["literals"], "hardcoded user-facing literals")
    problems += over_baseline(scan.plurals, baseline["plurals"], "hand-built plurals")
    if problems:
        print("i18n guard failed:\n" + "\n".join(problems), file=sys.stderr)
        return 1
    literal_total = sum(len(h) for h in scan.literals.values())
    plural_total = sum(len(h) for h in scan.plurals.values())
    print(
        f"i18n guard OK: no new English ({literal_total} legacy literals, {plural_total} legacy hand plurals left, "
        f"{len(strict_list)} strict files clean)"
    )
    if args.stamp:
        args.stamp.parent.mkdir(parents=True, exist_ok=True)
        args.stamp.write_text(f"{literal_total} {plural_total}\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

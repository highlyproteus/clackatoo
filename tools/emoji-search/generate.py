#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Generates app/src/main/assets/emoji_search/<language>.txt, the names and keywords the emoji search looks in.

The data is Unicode CLDR's emoji annotations (https://github.com/unicode-org/cldr-json, Unicode License V3,
Copyright (c) Unicode, Inc.), read at the pinned commit below. Its licence asks to travel with the data, so the script
also writes it to third_party/cldr/LICENSE and into the app (assets/licenses/cldr-license.txt). For every emoji
of the emoji keyboard (app/src/main/assets/emoji/*.txt, the first entry of each line, in the keyboard's own order)
one line is written:

    <emoji> TAB <name> TAB <keyword>|<keyword>|...

The text is CLDR's, unchanged. How it is split into words and matched is Kotlin: EmojiSearchIndex.kt.

    python3 tools/emoji-search/generate.py            # fetch from GitHub at the pinned commit (needs network)
    python3 tools/emoji-search/generate.py --source ~/src/cldr-json   # a local clone, checked out at the pinned commit
    python3 tools/emoji-search/generate.py --check    # fail if the checked-in files differ from a fresh generation

Needs Python 3.11 or later; standard library only.
"""
import argparse
import json
import subprocess
import sys
import urllib.request
from pathlib import Path

COMMIT = "a4b67247b446fd51b475991017a2481911210c60"  # cldr-json 49.0.0
# the languages of the dictionaries the keyboard ships with (app/src/main/assets/dicts); one list per language
LANGUAGES = ["bg", "bn", "de", "el", "en", "es", "fr", "hu", "it", "nl", "pl", "pt", "ro", "ru", "sv", "tr"]
# the emoji keyboard's categories in its own order (EmojiParser.kt); emoticons are text, not emoji
CATEGORIES = [
    "SMILEYS_AND_EMOTION", "PEOPLE_AND_BODY", "ANIMALS_AND_NATURE", "FOOD_AND_DRINK", "TRAVEL_AND_PLACES",
    "ACTIVITIES", "OBJECTS", "SYMBOLS", "FLAGS",
]
RAW = "https://raw.githubusercontent.com/unicode-org/cldr-json/%s/%s"
ANNOTATIONS = "cldr-json/cldr-annotations-full/annotations/%s/annotations.json"
DERIVED = "cldr-json/cldr-annotations-derived-full/annotationsDerived/%s/annotations.json"
ROOT = Path(__file__).resolve().parents[2]
EMOJI_DIR = ROOT / "app/src/main/assets/emoji"
OUT_DIR = ROOT / "app/src/main/assets/emoji_search"
LICENSES = [ROOT / "third_party/cldr/LICENSE", ROOT / "app/src/main/assets/licenses/cldr-license.txt"]
VARIATION_SELECTOR = "\ufe0f"


def fetch(path: str, source: Path | None) -> bytes:
    if source is not None:
        return (source / path).read_bytes()
    with urllib.request.urlopen(RAW % (COMMIT, path), timeout=60) as response:
        return response.read()


def keyboard_emojis() -> list[str]:
    """The emoji the keyboard shows, without their skin tone and other variants (those are popups of the first)."""
    emojis: list[str] = []
    for category in CATEGORIES:
        for line in (EMOJI_DIR / (category + ".txt")).read_text(encoding="utf-8").splitlines():
            emoji = line.split(" ")[0]
            # the single regional indicator letters at the end of the flags have no name: they are halves of a flag
            if emoji and not (len(emoji) == 1 and 0x1F1E6 <= ord(emoji) <= 0x1F1FF):
                emojis.append(emoji)
    if len(set(emojis)) != len(emojis):
        sys.exit("an emoji is listed twice in %s" % EMOJI_DIR.relative_to(ROOT))
    return emojis


def annotations(language: str, source: Path | None) -> dict[str, dict]:
    """CLDR's entries by emoji, without variation selectors: CLDR leaves them out, the keyboard's lists have them."""
    merged: dict[str, dict] = {}
    for path, key in ((DERIVED, "annotationsDerived"), (ANNOTATIONS, "annotations")):
        data = json.loads(fetch(path % language, source))[key]
        if data["identity"]["language"] != language:
            sys.exit("%s is for %r" % (path % language, data["identity"]))
        for emoji, entry in data["annotations"].items():
            merged[emoji.replace(VARIATION_SELECTOR, "")] = entry
    return merged


def clean(text: str) -> str:
    text = " ".join(text.split())
    if "\t" in text or "|" in text or not text:
        raise ValueError("cannot be written: %r" % text)
    return text


def generate(language: str, emojis: list[str], source: Path | None) -> tuple[str, int]:
    entries = annotations(language, source)
    lines = []
    for emoji in emojis:
        entry = entries.get(emoji.replace(VARIATION_SELECTOR, ""))
        if entry is None or not entry.get("tts"):
            continue  # CLDR has no name for it in this language; English still finds it
        name = clean(entry["tts"][0])
        keywords = []
        for keyword in entry.get("default", []):
            keyword = clean(keyword)
            if keyword not in keywords:
                keywords.append(keyword)
        lines.append("%s\t%s\t%s\n" % (emoji, name, "|".join(keywords)))
    return "".join(lines), len(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--source", type=Path, help="local clone of unicode-org/cldr-json checked out at the pinned commit")
    parser.add_argument("--check", action="store_true", help="compare with the checked-in files instead of writing them")
    args = parser.parse_args()
    if args.source is not None:
        head = subprocess.run(["git", "-C", str(args.source), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
        if head != COMMIT:
            sys.exit("--source is at %s, not at the pinned commit %s" % (head or "?", COMMIT))
    license_text = fetch("LICENSE", args.source)
    for path in LICENSES:
        if args.check:
            if not path.is_file() or path.read_bytes() != license_text:
                sys.exit("%s differs from the licence at the pinned commit" % path.relative_to(ROOT))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(license_text)
    if not args.check:
        OUT_DIR.mkdir(parents=True, exist_ok=True)
    emojis = keyboard_emojis()
    stale = []
    for language in LANGUAGES:
        text, count = generate(language, emojis, args.source)
        if language == "en" and count != len(emojis):
            sys.exit("English names only %d of the keyboard's %d emoji; pin a newer CLDR" % (count, len(emojis)))
        if count < len(emojis) * 0.9:
            sys.exit("%s names only %d of %d emoji" % (language, count, len(emojis)))
        out = OUT_DIR / (language + ".txt")
        if args.check:
            if not out.is_file() or out.read_text(encoding="utf-8") != text:
                stale.append(language)
        else:
            out.write_text(text, encoding="utf-8")
        print("%s: %d of %d emoji" % (language, count, len(emojis)))
    extra = sorted(p.name for p in OUT_DIR.glob("*") if p.stem not in LANGUAGES or p.suffix != ".txt")
    if extra:
        sys.exit("%s holds files that are not generated: %s" % (OUT_DIR.relative_to(ROOT), ", ".join(extra)))
    if stale:
        sys.exit("out of date: %s; run generate.py" % ", ".join(stale))
    print(("up to date" if args.check else "wrote %s" % OUT_DIR.relative_to(ROOT)) + " (CLDR at %s)" % COMMIT[:10])


if __name__ == "__main__":
    main()

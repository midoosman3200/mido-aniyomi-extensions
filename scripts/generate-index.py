#!/usr/bin/env python3
"""Generate the Aniyomi extension repository index (index.json / index.min.json).

Reads the extension identity from app/build.gradle.kts (single source of
truth for versionName/versionCode) and writes the index files next to the
published APK, verifying that the APK file name matches the version.

Usage:
    python3 scripts/generate-index.py [--apk-dir DIR] [--out-dir DIR]

Defaults: --apk-dir repo/apk --out-dir repo
Expected APK name: aniyomi-ar.midowitanime-v<versionName>.apk
Expected icon:     <out-dir>/icon/eu.kanade.tachiyomi.animeextension.ar.midowitanime.png
                   (copied by the workflow; referenced in the index)
"""

import argparse
import hashlib
import json
import os
import re
import struct
import sys

EXT_NAME = "Aniyomi: Mido Wit Anime"
SOURCE_NAME = "Mido Wit Anime"
PKG = "eu.kanade.tachiyomi.animeextension.ar.midowitanime"
LANG = "ar"
VERSION_ID = 1  # AnimeHttpSource.versionId default


def read_versions(build_file):
    text = open(build_file, encoding="utf-8").read()
    name_match = re.search(r'extVersionName\s*=\s*"([^"]+)"', text)
    code_match = re.search(r"extVersionCode\s*=\s*(\d+)", text)
    if not name_match or not code_match:
        sys.exit("Could not find extVersionName/extVersionCode in " + build_file)
    return name_match.group(1), int(code_match.group(1))


def source_id(name, lang, version_id):
    """Same derivation the app uses: first 8 bytes of
    MD5("<lowercase name>/<lang>/<versionId>"), big-endian, masked with
    Long.MAX_VALUE, as a string."""
    key = f"{name.lower()}/{lang}/{version_id}".encode("utf-8")
    digest = hashlib.md5(key).digest()
    value = struct.unpack(">q", digest[:8])[0] & 0x7FFFFFFFFFFFFFFF
    return str(value)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk-dir", default="repo/apk")
    parser.add_argument("--out-dir", default="repo")
    parser.add_argument("--build-file", default="app/build.gradle.kts")
    args = parser.parse_args()

    version_name, version_code = read_versions(args.build_file)
    apk_name = f"aniyomi-ar.midowitanime-v{version_name}.apk"
    apk_path = os.path.join(args.apk_dir, apk_name)
    if not os.path.isfile(apk_path):
        sys.exit(f"APK not found: {apk_path} (expected name for version {version_name})")

    entry = {
        "name": EXT_NAME,
        "pkg": PKG,
        "apk": apk_name,
        "lang": LANG,
        "code": version_code,
        "version": version_name,
        "nsfw": 0,
        "torrent": 0,
        "sources": [
            {
                "name": SOURCE_NAME,
                "lang": LANG,
                "id": source_id(SOURCE_NAME, LANG, VERSION_ID),
                "baseUrl": "https://witanime.site",
            }
        ],
    }

    os.makedirs(args.out_dir, exist_ok=True)
    index = [entry]
    with open(os.path.join(args.out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, indent=2)
        f.write("\n")
    with open(os.path.join(args.out_dir, "index.min.json"), "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, separators=(",", ":"))
        f.write("\n")
    # Newer forks (Animiru/Anikku, Mihon 0.20+) read repo.json next to
    # index.min.json and reject the repo without the signing fingerprint.
    repo_meta = {
        "meta": {
            "name": "Mido Extensions",
            "shortName": "Mido",
            "website": "https://github.com/midoosman3200/mido-aniyomi-extensions",
            "signingKeyFingerprint": "e709b798bf93f5fae67d5693752830b9597a04577066d361071f311fd494752b",
        }
    }
    with open(os.path.join(args.out_dir, "repo.json"), "w", encoding="utf-8") as f:
        json.dump(repo_meta, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print(f"Wrote index for {EXT_NAME} v{version_name} (code {version_code})")
    print(f"APK: {apk_name}")
    print(f"Source id: {entry['sources'][0]['id']}")


if __name__ == "__main__":
    main()

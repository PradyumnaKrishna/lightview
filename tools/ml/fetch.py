# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetches the pinned models into .cache/ml/models, each checked against models.json.

Contract:
- Every file is read from its pinned URL and kept only when its SHA-256 matches models.json.
  A mismatch is an error and leaves nothing behind (downloads go to a .part file first).
- A file already present with the right hash is not downloaded again.
- `--record` fills only *empty* hashes from what it downloads, so the user can review the
  pins before they are committed. It never overwrites a pinned hash.
- Archives (`unpack`) are expanded next to the archive after the check; the hash is the archive's.

Uses the standard library only, so it runs before the environment exists.
"""

import argparse
import hashlib
import json
import shutil
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = Path(__file__).with_name("models.json")
CACHE = ROOT / ".cache" / "ml" / "models"


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def download(url: str, target: Path) -> None:
    part = target.with_name(target.name + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "model-fetch/1"})
    with urllib.request.urlopen(request, timeout=60) as response, part.open("wb") as out:
        shutil.copyfileobj(response, out, 1 << 20)
    part.replace(target)


def unpack(archive: Path, kind: str) -> None:
    """Expands [archive] beside it, so nothing stale survives an update."""
    if kind == "zip":
        with zipfile.ZipFile(archive) as z:
            z.extractall(archive.parent)
    else:
        raise ValueError(f"unknown unpack kind {kind}")


def fetch_file(url: str, target: Path, entry: dict, record: bool) -> tuple[bool, bool]:
    """Makes [target] present and checked; returns (downloaded now, [entry]'s hash recorded)."""
    pinned = entry["sha256"]
    if target.exists() and pinned and sha256_of(target) == pinned:
        print(f"  ok      {target.name}")
        return False, False
    print(f"  fetch   {target.name}", flush=True)
    download(url, target)
    actual = sha256_of(target)
    if pinned and actual != pinned:
        target.unlink()
        sys.exit(f"SHA-256 mismatch for {target.name}: expected {pinned}, got {actual}")
    if not pinned:
        if not record:
            target.unlink()
            sys.exit(f"{target.name} has no pinned hash; run with --record and review it")
        entry["sha256"] = actual
        print(f"  record  {target.name} {actual} ({target.stat().st_size} bytes)")
        return True, True
    return True, False


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--record", action="store_true", help="fill empty hashes from this download")
    parser.add_argument("names", nargs="*", help="only these models (default: all)")
    args = parser.parse_args()

    manifest = json.loads(MANIFEST.read_text())
    recorded = False
    for model in manifest["models"]:
        if args.names and model["name"] not in args.names:
            continue
        print(model["name"])
        folder = CACHE / model["name"]
        folder.mkdir(parents=True, exist_ok=True)
        if "files" in model:
            for entry in model["files"]:
                recorded |= fetch_file(model["url"] + entry["file"], folder / entry["file"], entry, args.record)[1]
        else:
            target = folder / model["file"]
            _, new_hash = fetch_file(model["url"], target, model, args.record)
            recorded |= new_hash
            if "unpack" in model:
                unpack(target, model["unpack"])

    if recorded:
        MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
        print("Hashes recorded in models.json: review them before committing.")


if __name__ == "__main__":
    main()

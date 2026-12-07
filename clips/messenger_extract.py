#!/usr/bin/env python3
"""
Pull ONE group chat's messages out of a Facebook "Export your information" download,
without unzipping the whole thing (exports are often several multi-GB zips full of photos).

  python3 clips/messenger_extract.py ~/Downloads/facebook-*.zip
      → lists your group chats (3+ people), biggest first

  python3 clips/messenger_extract.py ~/Downloads/facebook-*.zip --pick 2
      → copies just that chat's message_*.json files into ./group-chat/

Only the small JSON text files are read; photos and videos are left inside the zips.
Needs Python 3.8+, nothing to install.
"""
import argparse
import json
import re
import sys
import zipfile
from collections import defaultdict
from pathlib import Path

MSG_FILE = re.compile(r"(?:^|/)messages/([^/]+)/([^/]+)/message_(\d+)\.json$")


def fix(s: str) -> str:
    """Facebook writes UTF-8 as if it were Latin-1 ("Ã°ÂŸÂÂº" instead of 🍺). Undo that."""
    try:
        return s.encode("latin-1").decode("utf-8")
    except (UnicodeEncodeError, UnicodeDecodeError):
        return s


def scan(zips):
    threads = defaultdict(list)  # (folder kind, thread dir) -> [(zip, member)]
    for z in zips:
        with zipfile.ZipFile(z) as zf:
            for name in zf.namelist():
                m = MSG_FILE.search(name)
                if m:
                    threads[(m.group(1), m.group(2))].append((z, name))
    return threads


def describe(threads):
    rows = []
    for key, files in threads.items():
        title, people, count, size = None, 0, 0, 0
        for z, name in files:
            with zipfile.ZipFile(z) as zf:
                info = zf.getinfo(name)
                size += info.file_size
                data = json.loads(zf.read(name))
            title = title or fix(data.get("title", ""))
            people = max(people, len(data.get("participants", [])))
            count += len(data.get("messages", []))
        rows.append({"key": key, "files": files, "title": title or key[1], "people": people,
                     "messages": count, "mb": size / 1e6})
    return rows


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("zips", nargs="+", type=Path, help="all the facebook-*.zip parts")
    ap.add_argument("--pick", type=int, help="number from the list to extract")
    ap.add_argument("--all", action="store_true", help="list 1-to-1 chats too, not just groups")
    ap.add_argument("--out", type=Path, default=Path("group-chat"))
    args = ap.parse_args()

    print(f"Scanning {len(args.zips)} zip(s) for chats (only reading the file lists)…", file=sys.stderr)
    threads = scan(args.zips)
    if not threads:
        sys.exit("No Messenger chats found. Was the export made in JSON format, with Messages ticked?")
    rows = [r for r in describe(threads) if args.all or r["people"] >= 3]
    rows.sort(key=lambda r: -r["messages"])

    if args.pick is None:
        print(f"\n{'#':>3}  {'messages':>8}  {'people':>6}  chat")
        for i, r in enumerate(rows, 1):
            print(f"{i:>3}  {r['messages']:>8}  {r['people']:>6}  {r['title']}")
        print("\nRun again with --pick <#> to extract one.")
        return

    r = rows[args.pick - 1]
    args.out.mkdir(parents=True, exist_ok=True)
    for z, name in r["files"]:
        with zipfile.ZipFile(z) as zf:
            (args.out / Path(name).name).write_bytes(zf.read(name))
    print(f"✓ '{r['title']}': {r['messages']} messages, {len(r['files'])} file(s), "
          f"{r['mb']:.1f} MB → {args.out}/")


if __name__ == "__main__":
    main()

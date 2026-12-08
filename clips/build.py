#!/usr/bin/env python3
"""
Build Campapalooza clips from clips.toml.

  ElevenLabs text-to-speech + sound effects  →  ffmpeg assembly  →  loudness-matched .m4a

Usage:
  export ELEVENLABS_API_KEY=...        # elevenlabs.io → Profile → API keys
  python3 clips/build.py               # build everything that's changed
  python3 clips/build.py --only q01    # build clips whose id starts with q01
  python3 clips/build.py --fake        # no API calls: beeps stand in for voices (check timing for free)
  python3 clips/build.py --list        # show clips and estimated credit cost

Needs: Python 3.11+, ffmpeg. No pip installs.
Generated voice lines and sound effects are cached in clips/.cache and clips/sfx, so re-running
only spends credits on lines you've changed.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import tomllib
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
CACHE = HERE / ".cache"
SFX_DIR = HERE / "sfx"
OUT = HERE / "out"
API = "https://api.elevenlabs.io/v1"
RATE = 44100

# Category names must match categories in the phone app; the app files clips by the
# "Category - " prefix of the file name.
CATEGORY = {"quiz": "Lions Quiz", "beer": "Beer Run", "fact": "Chat Facts", "sample": "Grand Final",
            "reveal": "Reveal"}


def category(kind: str, item: dict) -> str:
    return item.get("category") or CATEGORY[kind]


def seconds(t) -> float | None:
    """Accepts 83, 83.5, "1:23", "1:23.5" or "0:01:23"."""
    if t is None:
        return None
    if isinstance(t, (int, float)):
        return float(t)
    total = 0.0
    for part in str(t).split(":"):
        total = total * 60 + float(part)
    return total


# ───────────────────────── helpers ─────────────────────────

def die(msg: str) -> None:
    print(f"✗ {msg}", file=sys.stderr)
    sys.exit(1)


def run(cmd: list[str]) -> None:
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        die("ffmpeg failed:\n  " + " ".join(cmd) + "\n" + r.stderr[-2000:])


def duration(path: Path) -> float:
    r = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(path)],
        capture_output=True, text=True,
    )
    return float(r.stdout.strip() or 0)


def key(*parts: object) -> str:
    return hashlib.sha256(json.dumps(parts, sort_keys=True).encode()).hexdigest()[:16]


def post(path: str, body: dict, api_key: str, attempts: int = 6) -> bytes:
    """POST to ElevenLabs, retrying network hiccups, rate limits (429) and server errors (5xx)."""
    for attempt in range(1, attempts + 1):
        req = urllib.request.Request(
            API + path,
            data=json.dumps(body).encode(),
            headers={"xi-api-key": api_key, "Content-Type": "application/json", "Accept": "audio/mpeg"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            detail = e.read().decode(errors="replace")[:500]
            retryable = e.code == 429 or e.code >= 500
            if not retryable or attempt == attempts:
                die(f"ElevenLabs {e.code} on {path}: {detail}")
            wait = float(e.headers.get("Retry-After") or 0) or min(60, 2 ** attempt)
            print(f"   ⏳ ElevenLabs {e.code}, retrying in {wait:.0f}s ({attempt}/{attempts - 1})")
        except (urllib.error.URLError, ConnectionError, TimeoutError, OSError) as e:
            if attempt == attempts:
                die(f"Couldn't reach ElevenLabs after {attempts} tries: {e}. "
                    "Check your connection and run the same command again; finished clips are kept.")
            wait = min(60, 2 ** attempt)
            print(f"   ⏳ network hiccup ({getattr(e, 'reason', e)}), retrying in {wait}s ({attempt}/{attempts - 1})")
        time.sleep(wait)
    raise AssertionError("unreachable")


# ───────────────────────── audio sources ─────────────────────────

AUDIO_EXTS = (".mp3", ".wav", ".m4a", ".ogg", ".flac", ".aac", ".opus")


def find_audio(stem: Path) -> Path | None:
    """clips/sfx/siren → clips/sfx/siren.mp3 (or .wav, .m4a, …), if any exists."""
    for ext in AUDIO_EXTS:
        if stem.with_suffix(ext).exists():
            return stem.with_suffix(ext)
    return None

class Audio:
    def __init__(self, cfg: dict, fake: bool):
        self.cfg = cfg
        self.fake = fake
        self.api_key = os.environ.get("ELEVENLABS_API_KEY", "")
        self.spent_chars = 0
        CACHE.mkdir(exist_ok=True)
        SFX_DIR.mkdir(exist_ok=True)
        (HERE / "samples" / "beer").mkdir(parents=True, exist_ok=True)

    def need_key(self) -> None:
        if not self.fake and not self.api_key:
            die("Set ELEVENLABS_API_KEY (or use --fake to test without it).")

    def _fake(self, seconds: float, freq: int, out: Path) -> Path:
        # A soft beep then silence, the same length as the real thing would roughly be.
        run(["ffmpeg", "-y", "-f", "lavfi", "-i", f"sine=frequency={freq}:duration={min(0.4, seconds)}",
             "-af", f"apad=whole_dur={seconds},volume=0.3", "-ar", str(RATE), "-ac", "2", str(out)])
        return out

    def voice(self, text: str, voice_name: str) -> Path:
        voice_id = self.cfg["voices"].get(voice_name, "")
        model = self.cfg["settings"].get("model", "eleven_v4")
        out = CACHE / f"tts-{key(text, voice_id, model, self.fake)}.mp3"
        if out.exists():
            return out
        self.need_key()
        if self.fake:
            words = len(text.split())
            return self._fake(max(1.5, words / 2.6), 660, out)
        if not voice_id or voice_id.startswith("PASTE"):
            die(f"Voice '{voice_name}' has no voice ID in clips.toml [voices].")
        audio = post(f"/text-to-speech/{voice_id}?output_format=mp3_44100_128",
                     {"text": text, "model_id": model}, self.api_key)
        out.write_bytes(audio)
        self.spent_chars += len(text)
        print(f"   🗣  {voice_name}: {text[:60]}{'…' if len(text) > 60 else ''}")
        return out

    def sfx(self, name: str, optional: bool = False) -> Path | None:
        found = find_audio(SFX_DIR / name)
        if found:
            return found
        spec = self.cfg["sfx"].get(name)
        if not self.cfg["settings"].get("generate_sfx", False) or not spec:
            if optional:
                return None
            if self.fake:
                return self._fake(2, 330, CACHE / f"fake-sfx-{name}.mp3")
            die(f"Missing sound effect: put a file called '{name}' (.mp3/.wav/.m4a…) in clips/sfx/, "
                f"or set generate_sfx = true in clips.toml to have ElevenLabs make one.")
        self.need_key()
        if self.fake:
            return self._fake(float(spec.get("seconds", 2)), 330, CACHE / f"fake-sfx-{name}.mp3")
        print(f"   🔊 generating sound effect '{name}' (one-off, then cached in clips/sfx/)")
        audio = post("/sound-generation",
                     {"text": spec["prompt"], "duration_seconds": float(spec.get("seconds", 2))}, self.api_key)
        out = SFX_DIR / f"{name}.mp3"
        out.write_bytes(audio)
        return out


# ───────────────────────── clip templates ─────────────────────────
# A clip is a list of parts: ("sfx", name) · ("say", voice, text) · ("gap", seconds) · ("file", path)

# Lines that are the same in every clip are separate parts, so each is generated ONCE and
# reused from the cache (saves ~3,000 credits across the quiz and chat facts).
QUIZ_INTRO = "[excited] Lions quiz time!"
QUIZ_REVEAL = "Time's up! [short pause] The answer is..."
FACT_INTRO = "[happy] Campapalooza fun fact!"


def quiz_parts(item: dict, n: int, cfg: dict) -> list:
    think = float(cfg["settings"].get("quiz_think_seconds", 20))
    return [
        ("sfx", "siren"), ("gap", 0.3),
        ("say", "quizmaster", QUIZ_INTRO), ("gap", 0.35),
        ("say", "quizmaster", item["q"]),
        ("gap", 0.4),
        ("tick", think),
        ("gap", 0.3),
        ("say", "quizmaster", QUIZ_REVEAL), ("gap", 0.25),
        ("say", "quizmaster", item["a"]),
    ]


def beer_parts(item: dict, n: int, cfg: dict) -> list:
    # Your own recording (clips/samples/beer/<id>.m4a etc.), with the air horn in front if you have one.
    # Set beer_source = "ai" in clips.toml to have ElevenLabs read the script instead.
    if cfg["settings"].get("beer_source", "recorded") == "ai":
        voice = [("say", "hype", item["say"])]
    else:
        rec = find_audio(HERE / "samples" / "beer" / item["id"])
        voice = [("file", str(rec.relative_to(HERE)) if rec else f"samples/beer/{item['id']}.m4a", None, None)]
    return [("sfx?", cfg["settings"].get("beer_sfx", "airhorn")), ("gap", 0.15), *voice]


def fact_parts(item: dict, n: int, cfg: dict) -> list:
    return [("sfx?", "chime"), ("gap", 0.2),
            ("say", "narrator", FACT_INTRO), ("gap", 0.3),
            ("say", "narrator", item["say"])]


def sample_parts(item: dict, n: int, cfg: dict) -> list:
    # Straight audio, no voice: just trimmed, faded and loudness-matched.
    return [("file", item["file"], item.get("start"), item.get("end"))]


def reveal_parts(item: dict, n: int, cfg: dict) -> list:
    # One short piece of the after-song "who picked it?" reveal. The phone app strings the
    # pieces together (lead-in + name, or crowd lead-in + name + "and" + name).
    return [("say", item["voice"], item["say"])]


def reveal_items(cfg: dict) -> list[dict]:
    """[reveal] in clips.toml → one item per piece: intro-1.., crowd, and, name-<Mate>."""
    r = cfg.get("reveal")
    if not r:
        return []
    voice = r.get("voice", "narrator")
    items = [{"id": f"intro-{i}", "say": t, "voice": voice} for i, t in enumerate(r.get("intros", []), 1)]
    if r.get("crowd"):
        items.append({"id": "crowd", "say": r["crowd"], "voice": voice})
    if r.get("and"):
        items.append({"id": "and", "say": r["and"], "voice": voice})
    for mate, line in r.get("names", {}).items():
        items.append({"id": f"name-{mate}", "say": line, "voice": voice})
    return items


TEMPLATES = {"quiz": quiz_parts, "beer": beer_parts, "fact": fact_parts, "sample": sample_parts,
             "reveal": reveal_parts}


# ───────────────────────── assembly ─────────────────────────

TRIM_SILENCE = ("silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.05,areverse,"
                "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.08,areverse,")


def render(parts: list, audio: Audio, out: Path, lufs: float, stems: Path | None = None,
           trim: bool = False) -> float:
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        segs: list[Path] = []
        for i, p in enumerate(parts):
            seg = tmp / f"{i:02d}.wav"
            kind = p[0]
            if kind == "sfx?":  # optional effect: left out if you haven't supplied it
                src = audio.sfx(p[1], optional=True)
                if src is None:
                    continue
                kind, p = "sfx", ("sfx", p[1])
            if kind == "gap":
                run(["ffmpeg", "-y", "-f", "lavfi", "-i", f"anullsrc=r={RATE}:cl=stereo", "-t", str(p[1]), str(seg)])
            elif kind == "tick":
                src = audio.sfx("tick")
                # Loop or trim the ticking to exactly the think time, with a short fade out.
                secs = p[1]
                run(["ffmpeg", "-y", "-stream_loop", "-1", "-i", str(src), "-t", str(secs),
                     "-af", f"afade=t=out:st={max(0, secs - 0.5)}:d=0.5", "-ar", str(RATE), "-ac", "2", str(seg)])
            elif kind == "file":
                src = HERE / p[1]
                start, end = seconds(p[2]), seconds(p[3])
                trim = (["-ss", str(start)] if start is not None else []) + (["-to", str(end)] if end is not None else [])
                run(["ffmpeg", "-y", *trim, "-i", str(src), "-ar", str(RATE), "-ac", "2", str(seg)])
                # Short fades so a trimmed cut doesn't click in or out.
                length = duration(seg)
                faded = tmp / f"{i:02d}f.wav"
                run(["ffmpeg", "-y", "-i", str(seg), "-af",
                     f"afade=t=in:d=0.15,afade=t=out:st={max(0, length - 0.4)}:d=0.4", str(faded)])
                seg = faded
            else:
                src = audio.sfx(p[1]) if kind == "sfx" else audio.voice(p[2], p[1])
                run(["ffmpeg", "-y", "-i", str(src), "-ar", str(RATE), "-ac", "2", str(seg)])
            segs.append(seg)
            if stems is not None and kind != "gap":
                stems.mkdir(parents=True, exist_ok=True)
                if kind == "say":  # e.g. 05-say-quizmaster-whats-the-lions-highest.wav
                    words = re.sub(r"\[[^\]]*\]", "", p[2]).lower().split()[:5]
                    label = p[1] + "-" + "-".join(re.sub(r"[^a-z0-9]", "", w) for w in words)
                else:
                    label = p[1] if kind == "sfx" else Path(p[1]).stem if kind == "file" else kind
                shutil.copy(seg, stems / f"{len(segs):02d}-{kind}-{label}.wav")

        listing = tmp / "list.txt"
        listing.write_text("".join(f"file '{s}'\n" for s in segs))
        joined = tmp / "joined.wav"
        run(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", str(listing), "-c", "copy", str(joined)])

        # Match loudness to the music so clips are neither deafening nor lost.
        run(["ffmpeg", "-y", "-i", str(joined),
             "-af", f"{TRIM_SILENCE if trim else ''}loudnorm=I={lufs}:TP=-1.5:LRA=11,aresample={RATE}",
             "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", str(out)])
    return duration(out)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--only", help="only build clips whose id starts with this (comma-separate several: q21,f02)")
    ap.add_argument("--fake", action="store_true", help="no API calls; beeps stand in for voices and effects")
    ap.add_argument("--drafts", action="store_true", help="include clips marked draft = true")
    ap.add_argument("--list", action="store_true", help="list clips and estimated credits, build nothing")
    ap.add_argument("--force", action="store_true", help="rebuild clips even if unchanged")
    ap.add_argument("--stems", action="store_true",
                    help="also save each clip's pieces (voice lines, effects) to clips/out/stems/ for hand editing")
    ap.add_argument("--config", default=str(HERE / "clips.toml"))
    args = ap.parse_args()

    if not shutil.which("ffmpeg"):
        die("ffmpeg not found. Install it: sudo apt install ffmpeg")
    if not Path(args.config).exists():
        die(f"{args.config} not found. Start from the template:  cp clips/clips.example.toml clips/clips.toml")
    cfg = tomllib.loads(Path(args.config).read_text())
    lufs = float(cfg["settings"].get("target_lufs", -14))

    jobs = []
    for kind, template in TEMPLATES.items():
        items = reveal_items(cfg) if kind == "reveal" else cfg.get(kind, [])
        for n, item in enumerate(items, start=1):
            if item.get("draft") and not args.drafts:
                continue
            if args.only and not item["id"].startswith(tuple(x.strip() for x in args.only.split(","))):
                continue
            parts = template(item, n, cfg)
            missing = [p[1] for p in parts if p[0] == "file" and not (HERE / p[1]).exists()]
            if missing:
                print(f"⚠ skipping {item['id']}: {missing[0]} not found")
                continue
            jobs.append((kind, n, item, parts))

    if args.list:
        seen: set[str] = set()
        total = 0
        for kind, n, item, parts in jobs:
            new_lines = [p[2] for p in parts if p[0] == "say" and p[2] not in seen]
            seen.update(new_lines)
            chars = sum(len(t) for t in new_lines)
            total += chars
            src = "recorded" if any(p[0] == "file" for p in parts) else "AI voice"
            print(f"{category(kind, item):<11} {item['id']:<24} {src:<9} ~{chars:>4} chars")
        print(f"\n{len(jobs)} clips, ~{total} characters of new speech "
              f"(≈ that many ElevenLabs credits; repeated lines counted once)")
        return

    audio = Audio(cfg, args.fake)
    OUT.mkdir(exist_ok=True)
    manifest_path = OUT / ".manifest.json"
    manifest = json.loads(manifest_path.read_text()) if manifest_path.exists() else {}

    built = skipped = 0
    for kind, n, item, parts in jobs:
        name = f"{category(kind, item)} - {item['id']}{' (fake)' if args.fake else ''}.m4a"
        out = OUT / name
        mtimes = [(HERE / p[1]).stat().st_mtime for p in parts if p[0] == "file"]
        mtimes += [str(f) + str(f.stat().st_mtime) for f in sorted(SFX_DIR.glob("*")) if f.is_file()]
        sig = key(parts, cfg["voices"], cfg["settings"], args.fake, mtimes)
        if out.exists() and manifest.get(name) == sig and not args.force:
            skipped += 1
            continue
        print(f"▶ {name}")
        secs = render(parts, audio, out, lufs, OUT / "stems" / item["id"] if args.stems else None,
                      trim=(kind == "reveal"))
        manifest[name] = sig
        manifest_path.write_text(json.dumps(manifest, indent=1))
        print(f"   ✓ {secs:.1f}s")
        built += 1

    print(f"\nDone: {built} built, {skipped} unchanged. Files in {OUT.relative_to(HERE.parent)}/")
    if audio.spent_chars:
        print(f"Spent ~{audio.spent_chars} ElevenLabs credits on speech this run.")
    if built:
        print("Copy to the phone:  adb push clips/out/. /sdcard/Download/Campapalooza/   then ＋ Add audio files in the app.")


if __name__ == "__main__":
    main()

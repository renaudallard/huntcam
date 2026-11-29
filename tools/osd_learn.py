#!/usr/bin/env python3
"""Learn the glyphs a Wildlife camera prints on its live picture.

Input: live frames saved as PNG and named f<n>_<epoch ms>.png, where the
time is the phone's when the frame was copied. Each frame's text is
labelled from that time (the camera clock is set from the phone) plus a
fixed suffix, then every glyph is cut and scaled exactly as OsdReader.kt
does, and the mean per character becomes its template. A minus sign is
added by hand, since a warm room never shows one.

    osd_learn.py FRAMES SUFFIX LICENSE OUT.kt

SUFFIX is what follows the time on screen with spaces removed, ℃ written
c and the degree sign o, e.g. 17c62oFWT03 for "17℃ 62℉ WT03".

Times are read in this machine's time zone: set TZ to the phone's when
they differ, e.g. TZ=Europe/Brussels.
"""

import base64
import datetime
import os
import sys
from collections.abc import Callable

from PIL import Image

N = 16
BAND = 0.8
BRIGHT = 120
OFFSETS = (0.5, 1.0, 1.5, 2.0, 2.5)

Feature = list[float]
Frame = list[Feature]


def luminance(p: bytes) -> int:
    return (p[0] * 299 + p[1] * 587 + p[2] * 114) // 1000


def runs(flags: list[bool]) -> list[tuple[int, int]]:
    out: list[tuple[int, int]] = []
    start = -1
    for i, on in enumerate(flags + [False]):
        if on and start < 0:
            start = i
        elif not on and start >= 0:
            out.append((start, i))
            start = -1
    return out


def feature(
    lum: Callable[[int, int], int], a: int, b: int, top: int, bot: int
) -> Feature:
    """The glyph scaled by the line height into an N x N cell, centred."""
    h = bot - top
    w = b - a
    tw = max(1, min(N, (w * N + h // 2) // h))
    left = (N - tw) // 2
    out = [0.0] * (N * N)
    for j in range(N):
        y0 = top + j * h // N
        y1 = max(y0 + 1, top + (j + 1) * h // N)
        for i in range(tw):
            x0 = a + i * w // tw
            x1 = max(x0 + 1, a + (i + 1) * w // tw)
            total = sum(lum(x, y) for y in range(y0, y1) for x in range(x0, x1))
            v = total / ((y1 - y0) * (x1 - x0))
            out[j * N + left + i] = min(1.0, max(0.0, (v - 40) / 140))
    return out


def glyphs(path: str) -> Frame:
    """Cut the text line of a frame into glyph features, as OsdReader does."""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    band = im.crop((0, int(h * BAND), w, h))
    bw, bh = band.size
    rgb = band.tobytes()
    lum = [
        [luminance(rgb[3 * (y * bw + x) : 3 * (y * bw + x) + 3]) for x in range(bw)]
        for y in range(bh)
    ]
    rows = runs([sum(v >= BRIGHT for v in r) > 2 for r in lum])
    if not rows:
        return []
    top, bot = max(rows, key=lambda r: r[1] - r[0])
    line = bot - top
    pieces: list[tuple[int, int]] = []
    for a, b in runs(
        [any(lum[y][x] >= BRIGHT for y in range(top, bot)) for x in range(bw)]
    ):
        if pieces and a - pieces[-1][1] <= 1:
            pieces[-1] = (pieces[-1][0], b)
        else:
            pieces.append((a, b))
    low = top + int(line * 0.45)
    cut: list[tuple[int, int]] = []
    for a, b in pieces:
        if b - a > 0.8 * line:
            for x in range(a + int(0.4 * line), b - 2):
                if not any(lum[y][x] >= BRIGHT for y in range(low, bot)):
                    cut += [(a, x), (x, b)]
                    break
            else:
                cut.append((a, b))
        else:
            cut.append((a, b))
    return [feature(lambda x, y: lum[y][x], a, b, top, bot) for a, b in cut]


def dist(a: Feature, b: Feature) -> float:
    return sum(abs(x - y) for x, y in zip(a, b))


def train(frames: list[Frame], labels: list[str | None]) -> dict[str, Feature]:
    groups: dict[str, list[Feature]] = {}
    for feats, lab in zip(frames, labels):
        if lab is not None:
            for f, ch in zip(feats, lab):
                groups.setdefault(ch, []).append(f)
    return {
        ch: [sum(s[i] for s in fs) / len(fs) for i in range(N * N)]
        for ch, fs in groups.items()
    }


def label(stamp: float, back: float, suffix: str, n: int) -> str | None:
    # The camera shows local time, like the phone that set its clock.
    t = datetime.datetime.fromtimestamp(stamp - back, tz=datetime.UTC).astimezone()
    text = t.strftime("%Y/%m/%d%H:%M:%S") + suffix
    return text if len(text) == n else None


def main() -> int:
    if len(sys.argv) != 5:
        print("usage: osd_learn.py FRAMES SUFFIX LICENSE OUT.kt", file=sys.stderr)
        return 2
    frames_dir, suffix, license_file, out = sys.argv[1:]
    files = sorted(f for f in os.listdir(frames_dir) if f.endswith(".png"))
    frames = [glyphs(os.path.join(frames_dir, f)) for f in files]
    stamps = [int(f.split("_")[1].split(".")[0]) / 1000 for f in files]
    labels = [label(s, 1.5, suffix, len(g)) for s, g in zip(stamps, frames)]
    # The camera lags the phone by a second or two: keep, per frame, the
    # second that fits the templates best, and learn again.
    for _ in range(3):
        t = train(frames, labels)
        for i, (feats, s) in enumerate(zip(frames, stamps)):
            best: tuple[float, str] | None = None
            for back in OFFSETS:
                cand = label(s, back, suffix, len(feats))
                if cand is None:
                    continue
                e = sum(dist(t.get(c, [0.0] * N * N), f) for c, f in zip(cand, feats))
                if best is None or e < best[0]:
                    best = (e, cand)
            labels[i] = best[1] if best else None
    t = train(frames, labels)
    used = sum(lab is not None for lab in labels)
    own = max(
        dist(t[c], f)
        for feats, lab in zip(frames, labels)
        if lab
        for f, c in zip(feats, lab)
    )
    print(
        f"{used} of {len(files)} frames, classes {''.join(sorted(t))}, worst own distance {own:.1f}"
    )
    minus = [0.0] * (N * N)
    for y in (7, 8):
        for x in range(4, 12):
            minus[y * N + x] = 1.0
    t["-"] = minus
    write(t, len(files), license_file, out)
    return 0


def write(t: dict[str, Feature], frames: int, license_file: str, out: str) -> None:
    notes = {
        "c": "℃ (one glyph)",
        "o": "degree sign",
        "-": "minus, drawn by hand: no sample yet",
    }
    with open(license_file) as f:
        lines = [f.read(), "package it.allard.huntcam.wildlife", "", "/*"]
    lines.append(
        " * Glyphs of the text a WT03S prints on its live picture, learnt from"
    )
    lines.append(
        f" * {frames} frames: each is a 16x16 cell, the glyph scaled by the line height"
    )
    lines.append(
        " * and centred, one byte per pixel from 0 (dark) to 255 (text), base64."
    )
    lines.append(" * Generated by tools/osd_learn.py, do not edit.")
    lines.append(" */")
    lines.append("internal val OSD_GLYPHS: Map<Char, String> = mapOf(")
    for ch in sorted(t):
        b64 = base64.b64encode(bytes(round(v * 255) for v in t[ch])).decode()
        if ch in notes:
            lines.append(f"    // {notes[ch]}")
        lines.append(f"    '{ch}' to")
        chunks = [b64[i : i + 80] for i in range(0, len(b64), 80)]
        for i, c in enumerate(chunks):
            lines.append(f'        "{c}"' + (" +" if i < len(chunks) - 1 else ","))
    lines.append(")")
    with open(out, "w") as f:
        f.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    sys.exit(main())

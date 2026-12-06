"""Erzeugt App-Icons, Favicons und Logo-Grafiken aus branding/ora-music-logo.png.

Aufruf (im Repo-Wurzelordner):  python3 branding/make_icons.py
Benötigt Pillow und numpy.
"""
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "branding" / "ora-music-logo.png"
RES = ROOT / "android" / "app" / "src" / "main" / "res"
WEB = ROOT / "server" / "app" / "web"

im = Image.open(SRC).convert("RGB")
arr = np.asarray(im).astype(int)
# Hintergrundfarbe aus dem Rand des Logos (fast schwarz, leicht blau)
border = np.concatenate([arr[:8].reshape(-1, 3), arr[-8:].reshape(-1, 3)])
BG = tuple(int(v) for v in np.median(border, axis=0))
print("Hintergrund", "#%02X%02X%02X" % BG)


def bbox(y0, y1, thr=70):
    lum = arr[y0:y1].max(axis=2)
    cols = np.where((lum > thr).sum(axis=0) > 2)[0]
    rows = np.where((lum > thr).sum(axis=1) > 2)[0]
    return int(cols.min()), int(y0 + rows.min()), int(cols.max()), int(y0 + rows.max())


HEX = bbox(0, 795)         # Sechseck mit Kopfhörern
WORD = bbox(795, 1130)     # ORA MUSIC samt Linie


def square_crop(box, pad):
    x0, y0, x1, y1 = box
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    half = max(x1 - x0, y1 - y0) / 2 * (1 + pad)
    canvas = Image.new("RGB", (int(half * 2), int(half * 2)), BG)
    crop = im.crop((int(cx - half), int(cy - half), int(cx + half), int(cy + half)))
    canvas.paste(crop, (0, 0))
    return canvas


def on_canvas(src, size, frac):
    """src mittig auf ein quadratisches Feld setzen, längste Seite = frac*size."""
    canvas = Image.new("RGB", (size, size), BG)
    scale = size * frac / max(src.size)
    s = src.resize((max(1, round(src.width * scale)), max(1, round(src.height * scale))), Image.LANCZOS)
    canvas.paste(s, ((size - s.width) // 2, (size - s.height) // 2))
    return canvas


hexagon = im.crop((HEX[0] - 12, HEX[1] - 12, HEX[2] + 12, HEX[3] + 12))

# --- Android: Adaptive Icon (108dp, Safe Zone 66dp => ~61 %) ---
nodpi = RES / "drawable-nodpi"
nodpi.mkdir(exist_ok=True)
on_canvas(hexagon, 432, 0.60).save(nodpi / "ic_launcher_foreground.png", optimize=True)
for old in ("ic_launcher_foreground.xml",):
    p = RES / "drawable" / old
    if p.exists():
        p.unlink()

# Legacy-/Rund-Icons (falls ein Launcher keine Adaptive Icons nutzt)
for folder, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
    d = RES / f"mipmap-{folder}"
    d.mkdir(exist_ok=True)
    sq = on_canvas(hexagon, px * 4, 0.80).resize((px, px), Image.LANCZOS)
    sq.save(d / "ic_launcher.png", optimize=True)
    mask = Image.new("L", (px * 4, px * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, px * 4 - 1, px * 4 - 1), fill=255)
    rnd = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    rnd.paste(sq, (0, 0), mask.resize((px, px), Image.LANCZOS))
    rnd.save(d / "ic_launcher_round.png", optimize=True)

# Logo für den Anmeldebildschirm der App
logo_small = im.crop((WORD[0] - 260, HEX[1] - 40, WORD[2] + 260, WORD[3] + 40))
logo_small.thumbnail((640, 640), Image.LANCZOS)
logo_small.save(nodpi / "ora_logo.png", optimize=True)
mark = hexagon.copy()
mark.thumbnail((256, 256), Image.LANCZOS)
mark.save(nodpi / "ora_mark.png", optimize=True)

# --- Web ---
on_canvas(hexagon, 32, 0.92).save(WEB / "favicon-32.png", optimize=True)
on_canvas(hexagon, 180, 0.78).save(WEB / "apple-touch-icon.png", optimize=True)
on_canvas(hexagon, 512, 0.78).save(WEB / "icon-512.png", optimize=True)
mark.save(WEB / "logo-mark.png", optimize=True)
logo_small.save(WEB / "logo.png", optimize=True)
word = im.crop((WORD[0] - 8, WORD[1] - 8, WORD[2] + 8, WORD[3] + 8))
word.thumbnail((480, 480), Image.LANCZOS)
word.save(WEB / "logo-word.png", optimize=True)
print("fertig", HEX, WORD)

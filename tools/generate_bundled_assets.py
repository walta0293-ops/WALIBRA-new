#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate every bundled (offline) WALIBRA asset procedurally.

No downloads, no external media: backgrounds/effects are drawn with PIL,
sounds are synthesised sample-by-sample, examples/templates are JSON/text
written from the data below.  Re-running is deterministic (fixed seeds) and
overwrites only the generated folders + bundled-manifest.json.

Usage:  python3 tools/generate_bundled_assets.py
Needs:  Pillow + numpy (build-time only; the APK needs nothing).
"""
import json, math, os, random, struct, wave, zlib
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..",
                    "app", "src", "main", "assets")
W, H = 1080, 1920
FONTS = os.path.join(ROOT, "fonts")
MANIFEST = {"backgrounds": [], "effects": [], "sounds": [], "scenes": [],
            "quiz": [], "phrases": [], "python": [], "templates": []}

def out(*parts):
    p = os.path.join(ROOT, *parts)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    return p

def hexc(s):
    s = s.lstrip("#"); return tuple(int(s[i:i+2], 16) for i in (0, 2, 4))

# ---------------------------------------------------------------- gradients
def gradient(top, bottom, diagonal=False):
    t, b = np.array(hexc(top), float), np.array(hexc(bottom), float)
    y = np.linspace(0, 1, H)[:, None]
    x = np.linspace(0, 1, W)[None, :]
    f = (0.65 * y + 0.35 * x) if diagonal else np.repeat(y, W, axis=1)
    img = t[None, None, :] * (1 - f[:, :, None]) + b[None, None, :] * f[:, :, None]
    return Image.fromarray(img.astype("uint8"), "RGB").convert("RGBA")

def radial(center, edge, cx=0.5, cy=0.38, radius=0.85):
    c, e = np.array(hexc(center), float), np.array(hexc(edge), float)
    yy, xx = np.mgrid[0:H, 0:W]
    d = np.sqrt(((xx / W - cx) * 0.62) ** 2 + (yy / H - cy) ** 2) / radius
    f = np.clip(d, 0, 1)[:, :, None]
    img = c[None, None, :] * (1 - f) + e[None, None, :] * f
    return Image.fromarray(img.astype("uint8"), "RGB").convert("RGBA")

def finish(img, name, label, grain=7, vignette=0.34, word=None,
           font="Amiri-Bold.ttf", word_color=(255, 255, 255, 26), word_y=0.30):
    if word and not os.path.isfile(os.path.join(FONTS, font)):
        # CI checkouts may have no font pack (fonts are not in git);
        # generate the background without its watermark word instead of
        # crashing, but say so loudly: the result is NOT the full pack
        # and tools/verify_assets.py (full mode) will fail the build.
        print("WARNING INCOMPLETE: font %s absent, skipping watermark "
              "word; full-pack verification will fail" % font)
        word = None
    if word:
        layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        size = 340
        f = ImageFont.truetype(os.path.join(FONTS, font), size)
        while d.textlength(word, font=f) > W * 0.94 and size > 60:
            size -= 20; f = ImageFont.truetype(os.path.join(FONTS, font), size)
        d.text((W / 2, H * word_y), word, font=f, fill=word_color,
               anchor="mm", direction="rtl", language="ar")
        img.alpha_composite(layer)
    if vignette:
        yy, xx = np.mgrid[0:H, 0:W]
        d = np.sqrt(((xx / W - .5) * .62) ** 2 + (yy / H - .5) ** 2)
        mask = np.clip((d - .38) / .62, 0, 1) ** 2 * vignette
        arr = np.asarray(img.convert("RGB")).astype(float)
        arr *= (1 - mask[:, :, None])
        img = Image.fromarray(arr.astype("uint8")).convert("RGBA")
    if grain:
        # Stable seed: Python's hash() is randomised per process
        # (PYTHONHASHSEED), which made the grain -- and thus every
        # background JPG -- differ on each run despite the fixed-seed
        # claim. crc32 of the name is identical on every run/machine.
        rng = np.random.default_rng(zlib.crc32(name.encode("utf-8")) % 99991)
        arr = np.asarray(img.convert("RGB")).astype(int)
        arr += rng.integers(-grain, grain + 1, (H, W, 1))
        img = Image.fromarray(np.clip(arr, 0, 255).astype("uint8"))
    path = out("backgrounds", name + ".jpg")
    img.convert("RGB").save(path, quality=86, subsampling=1)
    MANIFEST["backgrounds"].append(
        {"label": label, "path": "backgrounds/" + name + ".jpg"})

# ------------------------------------------------------------------ patterns
def layer():
    img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    return img, ImageDraw.Draw(img)

def star8(d, cx, cy, r, color, width=3):
    for rot in (0, 45):
        pts = [(cx + r * math.cos(math.radians(rot + k * 90)),
                cy + r * math.sin(math.radians(rot + k * 90))) for k in range(4)]
        d.polygon(pts, outline=color, width=width)
    d.ellipse([cx - r * .16, cy - r * .16, cx + r * .16, cy + r * .16],
              outline=color, width=width)

def pattern_stars(img, color, step=216, r=74):
    lay, d = layer()
    for row, y in enumerate(range(-step // 2, H + step, step)):
        for x in range(-step // 2 + (step // 2 if row % 2 else 0), W + step, step):
            star8(d, x, y, r, color)
            d.ellipse([x + step / 2 - 5, y + step / 2 - 5,
                       x + step / 2 + 5, y + step / 2 + 5], fill=color)
    img.alpha_composite(lay)

def pattern_diamonds(img, color, step=144):
    lay, d = layer()
    for y in range(-step, H + step, step):
        for x in range(-step, W + step, step):
            d.polygon([(x, y - step / 2), (x + step / 2, y), (x, y + step / 2),
                       (x - step / 2, y)], outline=color, width=3)
            d.polygon([(x, y - step / 5), (x + step / 5, y), (x, y + step / 5),
                       (x - step / 5, y)], outline=color, width=2)
    img.alpha_composite(lay)

def pattern_scallops(img, color, step=180):
    lay, d = layer()
    for row, y in enumerate(range(-step, H + step, step // 2)):
        off = step // 2 if row % 2 else 0
        for x in range(-step + off, W + step, step):
            d.arc([x, y, x + step, y + step], 0, 180, fill=color, width=3)
            d.arc([x + step * .22, y + step * .22, x + step * .78, y + step * .78],
                  0, 180, fill=color, width=2)
    img.alpha_composite(lay)

def pattern_kufi(img, color, step=120):
    lay, d = layer()
    for y in range(0, H, step):
        for x in range(0, W, step):
            if (x // step + y // step) % 2 == 0:
                d.rectangle([x + 14, y + 14, x + step - 14, y + step - 14],
                            outline=color, width=7)
                d.rectangle([x + 42, y + 42, x + step - 42, y + step - 42],
                            outline=color, width=5)
            else:
                d.line([x + step / 2, y + 12, x + step / 2, y + step - 12],
                       fill=color, width=7)
                d.line([x + 12, y + step / 2, x + step - 12, y + step / 2],
                       fill=color, width=7)
    img.alpha_composite(lay)

def pattern_tiles(img, colors, step=180):
    lay, d = layer()
    for row, y in enumerate(range(0, H, step)):
        for col, x in enumerate(range(0, W, step)):
            c = colors[(row + col) % len(colors)]
            d.rectangle([x + 4, y + 4, x + step - 4, y + step - 4], fill=c)
            star8(d, x + step / 2, y + step / 2, step * .34,
                  (255, 255, 255, 90), width=4)
    img.alpha_composite(lay)

def pattern_damask(img, color, step=240):
    lay, d = layer()
    for row, y in enumerate(range(0, H + step, step)):
        for x in range(-step // 2 + (step // 2 if row % 2 else 0), W + step, step):
            for k in range(8):
                a = math.radians(k * 45)
                px, py = x + 52 * math.cos(a), y + 52 * math.sin(a)
                d.ellipse([px - 34, py - 17, px + 34, py + 17], outline=color, width=3)
            d.ellipse([x - 20, y - 20, x + 20, y + 20], outline=color, width=3)
    img.alpha_composite(lay)

def sky_stars(img, n=420, seed=7, ymax=1.0, color=(255, 255, 255)):
    lay, d = layer(); rng = random.Random(seed)
    for _ in range(n):
        x, y = rng.uniform(0, W), rng.uniform(0, H * ymax)
        r = rng.choice([1.4, 1.8, 2.4, 3.2]); a = rng.randint(70, 235)
        d.ellipse([x - r, y - r, x + r, y + r], fill=color + (a,))
        if r > 3:
            d.line([x - 12, y, x + 12, y], fill=color + (90,), width=2)
            d.line([x, y - 12, x, y + 12], fill=color + (90,), width=2)
    img.alpha_composite(lay)

def crescent(img, cx, cy, r, color=(245, 197, 66, 255)):
    lay, d = layer()
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=color)
    d.ellipse([cx - r * .25, cy - r * 1.05, cx + r * 1.15, cy + r * .75],
              fill=(0, 0, 0, 0))
    # punch the bite out properly with a mask
    mask = Image.new("L", (W, H), 0); md = ImageDraw.Draw(mask)
    md.ellipse([cx - r, cy - r, cx + r, cy + r], fill=255)
    md.ellipse([cx - r * .2, cy - r * 1.08, cx + r * 1.2, cy + r * .72], fill=0)
    solid = Image.new("RGBA", (W, H), color)
    img.paste(solid, (0, 0), mask)

def silhouette_hills(img, layers):
    lay, d = layer()
    for base, amp, color, phase in layers:
        pts = [(x, base + amp * math.sin(x / W * math.pi * 2.2 + phase)
                + amp * .4 * math.sin(x / W * math.pi * 5.1 + phase * 2))
               for x in range(0, W + 40, 40)]
        d.polygon(pts + [(W, H), (0, H)], fill=color)
    img.alpha_composite(lay)

def mosque(img, base, color, scale=1.0):
    lay, d = layer(); cx = W / 2
    def R(x0, y0, x1, y1): d.rectangle([x0, y0, x1, y1], fill=color)
    R(cx - 330 * scale, base - 260 * scale, cx + 330 * scale, base)
    d.pieslice([cx - 210 * scale, base - 560 * scale, cx + 210 * scale,
                base - 140 * scale], 180, 360, fill=color)
    d.polygon([(cx - 16 * scale, base - 540 * scale), (cx + 16 * scale, base - 540 * scale),
               (cx, base - 660 * scale)], fill=color)
    for sx in (-1, 1):
        mx = cx + sx * 430 * scale
        R(mx - 34 * scale, base - 640 * scale, mx + 34 * scale, base)
        R(mx - 58 * scale, base - 470 * scale, mx + 58 * scale, base - 420 * scale)
        d.polygon([(mx - 52 * scale, base - 640 * scale), (mx + 52 * scale, base - 640 * scale),
                   (mx, base - 790 * scale)], fill=color)
        for wy in range(3):
            d.rounded_rectangle([mx - 13 * scale, base - (390 - wy * 110) * scale,
                                 mx + 13 * scale, base - (330 - wy * 110) * scale],
                                12 * scale, fill=(255, 205, 92, 235))
    for i in range(-2, 3):
        wx = cx + i * 120 * scale
        d.rounded_rectangle([wx - 26 * scale, base - 190 * scale,
                             wx + 26 * scale, base - 40 * scale], 26 * scale,
                            fill=(255, 205, 92, 235))
    img.alpha_composite(lay)

def palm(img, x, base, h, color, lean=60):
    lay, d = layer()
    top = (x + lean, base - h)
    for t in np.linspace(0, 1, 24):
        px = x + lean * t * t; py = base - h * t
        r = 17 * (1 - t * .55)
        d.ellipse([px - r, py - r, px + r, py + r], fill=color)
    for k in range(9):
        a = math.radians(-165 + k * 21)
        length = 300 + (k % 3) * 45
        pts = []
        for t in np.linspace(0, 1, 20):
            pts.append((top[0] + length * t * math.cos(a),
                        top[1] + length * t * math.sin(a) + 190 * t * t))
        d.line(pts, fill=color, width=13)
    img.alpha_composite(lay)

def lantern(img, x, top, s, glow=(255, 190, 80)):
    lay, d = layer()
    d.line([x, 0, x, top], fill=(20, 16, 10, 200), width=5)
    cy = top + 130 * s
    glow_img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow_img)
    gd.ellipse([x - 190 * s, cy - 190 * s, x + 190 * s, cy + 190 * s],
               fill=glow + (70,))
    img.alpha_composite(glow_img.filter(ImageFilter.GaussianBlur(60)))
    body = [(x, top), (x + 62 * s, top + 60 * s), (x + 78 * s, cy),
            (x + 52 * s, top + 215 * s), (x, top + 255 * s),
            (x - 52 * s, top + 215 * s), (x - 78 * s, cy), (x - 62 * s, top + 60 * s)]
    d.polygon(body, fill=(255, 176, 66, 245), outline=(90, 50, 8, 255), width=6)
    d.line([x, top + 8 * s, x, top + 247 * s], fill=(120, 66, 10, 220), width=5)
    d.line([x - 74 * s, cy, x + 74 * s, cy], fill=(120, 66, 10, 220), width=5)
    d.ellipse([x - 26 * s, cy - 46 * s, x + 26 * s, cy + 46 * s],
              fill=(255, 240, 190, 255))
    d.line([x, top + 255 * s, x, top + 310 * s], fill=(90, 50, 8, 255), width=6)
    d.ellipse([x - 13 * s, top + 308 * s, x + 13 * s, top + 334 * s],
              fill=(245, 197, 66, 255))
    img.alpha_composite(lay)

def clouds(img, color=(255, 255, 255, 70), n=16, seed=3):
    lay, d = layer(); rng = random.Random(seed)
    for _ in range(n):
        cx, cy = rng.uniform(-80, W + 80), rng.uniform(60, H * .8)
        s = rng.uniform(.7, 1.7)
        for dx, dy, r in [(-90, 18, 70), (0, -22, 95), (95, 16, 72), (30, 30, 80)]:
            d.ellipse([cx + (dx - r) * s, cy + (dy - r * .55) * s,
                       cx + (dx + r) * s, cy + (dy + r * .55) * s], fill=color)
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(14)))

def confetti(img, n=340, seed=11, alpha=235):
    lay, d = layer(); rng = random.Random(seed)
    cols = [(245, 197, 66), (56, 189, 248), (244, 114, 182), (74, 222, 128),
            (251, 146, 60), (167, 139, 250), (255, 255, 255)]
    for _ in range(n):
        x, y = rng.uniform(0, W), rng.uniform(0, H)
        c = rng.choice(cols) + (alpha,); kind = rng.random()
        if kind < .45:
            w, h = rng.uniform(10, 26), rng.uniform(5, 11); a = rng.uniform(0, math.pi)
            pts = [(x + (dx * math.cos(a) - dy * math.sin(a)),
                    y + (dx * math.sin(a) + dy * math.cos(a)))
                   for dx, dy in [(-w/2, -h/2), (w/2, -h/2), (w/2, h/2), (-w/2, h/2)]]
            d.polygon(pts, fill=c)
        elif kind < .8:
            r = rng.uniform(5, 12); d.ellipse([x-r, y-r, x+r, y+r], fill=c)
        else:
            pts = [(x + 16 * t, y + 22 * math.sin(t * 3.4)) for t in np.linspace(0, 1.6, 14)]
            d.line(pts, fill=c, width=6)
    img.alpha_composite(lay)

# ---------------------------------------------------------------- backgrounds
def backgrounds():
    img = gradient("#123a6d", "#050f24"); pattern_stars(img, (245, 197, 66, 74))
    sky_stars(img, 160, 21); finish(img, "navy_gold_stars", "كحلي وذهبي — نجوم إسلامية", word="نور")

    img = gradient("#0b5e4b", "#03231c", True); pattern_scallops(img, (190, 242, 210, 62))
    pattern_stars(img, (245, 197, 66, 44), 288, 96)
    finish(img, "emerald_arabesque", "زمردي — أرابيسك", word="سلام")

    img = gradient("#f7b267", "#7c2d4e")
    lay, d = layer(); d.ellipse([W*.5-150, 430, W*.5+150, 730], fill=(255, 226, 160, 255))
    img.alpha_composite(lay)
    silhouette_hills(img, [(1050, 90, (214, 130, 74, 255), .4), (1280, 110, (166, 84, 58, 255), 2.1),
                           (1540, 120, (104, 48, 52, 255), 4.0)])
    palm(img, 120, 1660, 620, (46, 24, 34, 255), 130)
    finish(img, "desert_dunes", "صحراء — كثبان عند الغروب")

    img = gradient("#1b2a6b", "#04061a"); sky_stars(img, 520, 5, .78)
    crescent(img, 790, 330, 118)
    silhouette_hills(img, [(1560, 60, (10, 14, 40, 255), 1.0)])
    mosque(img, 1930, (6, 9, 30, 255), 1.12)
    finish(img, "night_mosque", "ليل — مسجد وهلال")

    img = gradient("#2b1454", "#0b0620"); pattern_stars(img, (245, 197, 66, 40), 270, 88)
    sky_stars(img, 200, 9, .7); crescent(img, 190, 250, 82)
    for x, top, s in [(250, 300, 1.15), (540, 150, 1.45), (830, 340, 1.05), (390, 760, .8), (720, 820, .75)]:
        lantern(img, x, top, s)
    silhouette_hills(img, [(1720, 55, (16, 8, 38, 255), 2.6)])
    finish(img, "ramadan_lanterns", "رمضان — فوانيس وهلال", word="رمضان كريم",
           font="ArefRuqaa-Regular.ttf", word_y=.62, word_color=(255, 220, 150, 52))

    img = radial("#6d28d9", "#0a0618", .42, .34)
    for cx, cy, r, c in [(300, 520, 430, (56, 189, 248, 66)), (800, 1150, 520, (244, 114, 182, 58)),
                          (420, 1600, 380, (124, 58, 237, 80))]:
        lay, d = layer(); d.ellipse([cx-r, cy-r, cx+r, cy+r], fill=c)
        img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(120)))
    sky_stars(img, 760, 13)
    finish(img, "purple_nebula", "سديم بنفسجي — فضاء")

    img = gradient("#0e7490", "#082f49")
    lay, d = layer()
    for row in range(26):
        y = 120 + row * 74; amp = 26 + row * 1.6
        pts = [(x, y + amp * math.sin(x / 150 + row * .9)) for x in range(0, W + 30, 30)]
        a = 42 + row * 6
        d.line(pts, fill=(186, 240, 255, min(a, 190)), width=5)
    img.alpha_composite(lay)
    finish(img, "ocean_waves", "بحر — موجات فيروزية", word="بحر")

    img = gradient("#0f766e", "#042f2e", True); pattern_diamonds(img, (153, 246, 228, 66))
    pattern_stars(img, (255, 255, 255, 40), 360, 120)
    finish(img, "teal_geometry", "فيروزي — هندسة إسلامية")

    img = gradient("#6d1039", "#2a0517"); pattern_damask(img, (251, 207, 232, 58))
    finish(img, "burgundy_damask", "عنابي — زخرفة كلاسيكية", word="أصالة",
           font="ElMessiri.ttf")

    img = gradient("#f5e6c8", "#e2c491"); pattern_diamonds(img, (146, 100, 44, 62), 180)
    finish(img, "sand_heritage", "رملي تراثي — فاتح", vignette=.16, word="تراث",
           word_color=(120, 78, 30, 44))

    img = gradient("#ffffff", "#e7e2d8")
    lay, d = layer(); rng = random.Random(31)
    for _ in range(26):
        x, y = rng.uniform(0, W), rng.uniform(0, H); pts = [(x, y)]
        for _ in range(9):
            x += rng.uniform(-160, 190); y += rng.uniform(60, 210); pts.append((x, y))
        d.line(pts, fill=(176, 150, 96, rng.randint(50, 120)), width=rng.randint(2, 5))
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(2)))
    pattern_stars(img, (180, 140, 60, 34), 360, 118)
    finish(img, "white_marble", "رخام أبيض وذهبي — فاتح", vignette=.10)

    img = gradient("#fda4af", "#7e22ce", True); clouds(img, (255, 255, 255, 52), 12, 8)
    confetti(img, 120, 23, 150)
    finish(img, "rose_gradient", "وردي — تدرج ناعم", word="حب", font="Marhey.ttf",
           word_color=(255, 255, 255, 60))

    img = gradient("#f59e0b", "#831843")
    lay, d = layer(); d.ellipse([W*.5-190, 760, W*.5+190, 1140], fill=(255, 214, 140, 255))
    img.alpha_composite(lay)
    silhouette_hills(img, [(1420, 70, (76, 20, 52, 255), 1.4), (1640, 80, (38, 10, 34, 255), 3.3)])
    palm(img, 90, 1920, 900, (24, 8, 24, 255), 190); palm(img, 980, 1920, 760, (24, 8, 24, 255), -160)
    finish(img, "sunset_palms", "غروب — نخيل")

    img = gradient("#fbcfe8", "#334155")
    silhouette_hills(img, [(820, 230, (100, 116, 139, 255), .2), (1120, 260, (71, 85, 105, 255), 2.4),
                           (1460, 240, (30, 41, 59, 255), 4.4)])
    lay, d = layer(); rng = random.Random(4)
    for _ in range(90):  # snow flecks on the ridges
        x = rng.uniform(0, W); y = rng.uniform(620, 1180); r = rng.uniform(3, 10)
        d.ellipse([x-r, y-r, x+r, y+r], fill=(255, 255, 255, 150))
    img.alpha_composite(lay); clouds(img, (255, 255, 255, 64), 10, 17)
    finish(img, "mountains_dawn", "جبال — فجر وردي")

    img = gradient("#14532d", "#04150c")
    lay, d = layer(); rng = random.Random(6)
    for row, (base, hgt, col) in enumerate([(980, 520, (20, 83, 45, 190)),
                                            (1280, 640, (13, 60, 34, 225)),
                                            (1640, 760, (6, 36, 20, 255))]):
        for x in range(-60 + row * 40, W + 80, 118):
            jitter = rng.uniform(-40, 40)
            for k in range(4):
                ww = 150 - k * 30; yy = base - k * hgt * .2
                d.polygon([(x - ww/2, yy), (x + ww/2, yy), (x, yy - hgt * .34)], fill=col)
            d.rectangle([x - 11, base, x + 11, base + 90], fill=col)
    img.alpha_composite(lay); clouds(img, (220, 252, 231, 42), 9, 27)
    finish(img, "forest_mist", "غابة — صنوبر وضباب")

    img = gradient("#020617", "#0f2a3d"); sky_stars(img, 620, 19, .8)
    for off, col in [(0, (74, 222, 128, 96)), (150, (45, 212, 191, 80)), (300, (167, 139, 250, 66))]:
        lay, d = layer()
        pts = [(x, 260 + off + 190 * math.sin(x / 260 + off / 90)) for x in range(0, W + 30, 30)]
        d.polygon(pts + [(W, 1050 + off), (0, 1050 + off)], fill=col)
        img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(46)))
    silhouette_hills(img, [(1620, 150, (2, 8, 20, 255), 1.1)])
    finish(img, "aurora", "شفق قطبي — سماء ليلية")

    img = gradient("#172554", "#050a1e"); pattern_kufi(img, (245, 197, 66, 58))
    finish(img, "geometric_kufi", "كوفي هندسي — أزرق وذهبي", word="الله نور",
           font="ReemKufi.ttf", word_color=(245, 197, 66, 40))

    img = gradient("#0b3b5e", "#061a2c")
    pattern_tiles(img, [(13, 92, 120, 150), (8, 145, 178, 140), (20, 83, 45, 130),
                        (146, 64, 14, 130)], 216)
    finish(img, "andalusian_tiles", "بلاط أندلسي — زليج")

    img = radial("#8a5a33", "#2b1708", .5, .3)
    lay, d = layer(); rng = random.Random(41)
    for _ in range(150):  # coffee beans
        x, y = rng.uniform(0, W), rng.uniform(0, H); a = rng.uniform(0, math.pi)
        pts = [(x + dx * math.cos(a) - dy * math.sin(a), y + dx * math.sin(a) + dy * math.cos(a))
               for dx, dy in [(30 * math.cos(t), 20 * math.sin(t))
                              for t in np.linspace(0, 2 * math.pi, 22)]]
        d.polygon(pts, fill=(58, 32, 14, 120))
        d.line([(x - 26 * math.cos(a), y - 26 * math.sin(a)),
                (x + 26 * math.cos(a), y + 26 * math.sin(a))],
               fill=(30, 16, 6, 160), width=5)
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(3)))
    finish(img, "coffee_warm", "قهوة — بني دافئ", word="قهوة", font="Katibeh-Regular.ttf",
           word_color=(255, 230, 190, 58))

    img = gradient("#26262b", "#09090b", True); pattern_stars(img, (245, 197, 66, 66), 288, 96)
    lay, d = layer()
    for x in (-200, 300, 800):
        d.polygon([(x, H), (x + 360, 0), (x + 470, 0), (x + 110, H)], fill=(245, 197, 66, 22))
    img.alpha_composite(lay)
    finish(img, "charcoal_gold", "فحمي وذهبي — فاخر", word="فخامة", font="ElMessiri.ttf",
           word_color=(245, 197, 66, 46))

    img = gradient("#38bdf8", "#dbeafe"); clouds(img, (255, 255, 255, 150), 22, 12)
    lay, d = layer(); d.ellipse([760, 90, 1010, 340], fill=(255, 236, 170, 255))
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(6)))
    finish(img, "sky_clouds", "سماء — غيوم وشمس", vignette=.12)

    img = gradient("#c4b5fd", "#5b21b6")
    silhouette_hills(img, [(1180, 130, (139, 92, 246, 255), .8), (1460, 140, (109, 40, 217, 255), 2.9),
                           (1720, 120, (76, 29, 149, 255), 4.8)])
    lay, d = layer(); rng = random.Random(51)
    for _ in range(500):
        x, y = rng.uniform(0, W), rng.uniform(1120, H); r = rng.uniform(2.5, 6)
        d.ellipse([x-r, y-r, x+r, y+r], fill=(221, 214, 254, rng.randint(90, 220)))
    img.alpha_composite(lay)
    finish(img, "lavender_hills", "تلال لافندر — بنفسجي")

    img = gradient("#991b1b", "#450a0a"); pattern_damask(img, (254, 202, 202, 46))
    lay, d = layer()
    d.polygon([(330, H), (470, 760), (610, 760), (750, H)], fill=(220, 38, 38, 210))
    d.line([(330, H), (470, 760)], fill=(245, 197, 66, 255), width=9)
    d.line([(750, H), (610, 760)], fill=(245, 197, 66, 255), width=9)
    img.alpha_composite(lay); confetti(img, 90, 61, 170)
    finish(img, "red_carpet", "سجادة حمراء — احتفال")

    img = gradient("#1e3a8a", "#581c87", True); confetti(img, 520, 71)
    lay, d = layer()
    for cx, cy, r in [(180, 300, 130), (900, 420, 150), (540, 210, 105)]:
        d.ellipse([cx-r, cy-r, cx+r, cy+r], outline=(255, 255, 255, 60), width=5)
    img.alpha_composite(lay)
    finish(img, "celebration_confetti", "احتفال — قصاصات ملونة", word="مبروك",
           font="BalooBhaijaan2.ttf", word_color=(255, 255, 255, 62))

    img = gradient("#1c4633", "#0c2418")
    lay, d = layer(); rng = random.Random(81)
    for _ in range(240):
        x, y = rng.uniform(0, W), rng.uniform(0, H)
        d.line([(x, y), (x + rng.uniform(-90, 90), y + rng.uniform(-16, 16))],
               fill=(255, 255, 255, rng.randint(12, 42)), width=rng.randint(2, 7))
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(2)))
    finish(img, "chalkboard", "سبورة — طباشير أخضر", word="درس اليوم",
           font="Marhey.ttf", word_color=(255, 255, 255, 66))

    img = gradient("#fffdf5", "#f3ead3")
    lay, d = layer()
    for y in range(190, H, 92):
        d.line([(70, y), (W - 40, y)], fill=(147, 197, 253, 190), width=3)
    d.line([(W - 120, 0), (W - 120, H)], fill=(252, 165, 165, 220), width=4)
    img.alpha_composite(lay)
    finish(img, "notebook", "دفتر مسطر — فاتح", vignette=.08, grain=4)

    img = gradient("#111827", "#000000")
    lay, d = layer()
    for sx, tx, col in [(120, 330, (56, 189, 248, 74)), (540, 540, (245, 197, 66, 88)),
                        (960, 750, (244, 114, 182, 74))]:
        d.polygon([(sx - 26, 0), (sx + 26, 0), (tx + 260, 1560), (tx - 260, 1560)], fill=col)
        d.ellipse([tx - 300, 1460, tx + 300, 1660], fill=col)
    img.alpha_composite(lay.filter(ImageFilter.GaussianBlur(16)))
    sky_stars(img, 140, 91, .5)
    silhouette_hills(img, [(1720, 30, (0, 0, 0, 255), 0.0)])
    finish(img, "stage_spotlights", "مسرح — أضواء كاشفة", word="نجم البث",
           font="Changa.ttf", word_color=(255, 255, 255, 54), word_y=.5)

    img = gradient("#fbbf24", "#9a3412")
    lay, d = layer(); d.ellipse([90, 180, 330, 420], fill=(255, 240, 200, 255))
    img.alpha_composite(lay)
    # terraced mountains
    lay, d = layer()
    bands = [(880, (146, 84, 40, 255)), (1080, (120, 66, 32, 255)),
             (1300, (94, 52, 28, 255)), (1540, (68, 38, 22, 255))]
    for i, (base, col) in enumerate(bands):
        pts = [(x, base + 120 * math.sin(x / W * math.pi * 1.7 + i * 1.8))
               for x in range(0, W + 40, 40)]
        d.polygon(pts + [(W, H), (0, H)], fill=col)
        for x in range(0, W, 40):  # terrace steps
            y = base + 120 * math.sin(x / W * math.pi * 1.7 + i * 1.8)
            d.line([(x, y + 46), (x + 40, y + 46)], fill=(220, 170, 100, 130), width=5)
    img.alpha_composite(lay)
    # Sanaa-style tower houses on the ridge
    lay, d = layer(); rng = random.Random(101)
    for bx, bw, bh in [(120, 120, 330), (260, 100, 430), (380, 130, 360),
                       (640, 110, 470), (770, 130, 380), (920, 100, 300)]:
        top = 1560 - bh
        d.rectangle([bx, top, bx + bw, 1560], fill=(84, 46, 26, 255))
        d.rectangle([bx, top, bx + bw, top + 26], fill=(240, 230, 210, 255))
        for wy in range(top + 60, 1500, 74):
            for wx in range(bx + 22, bx + bw - 10, 44):
                d.rounded_rectangle([wx, wy, wx + 22, wy + 34], 10,
                                    fill=(255, 224, 150, 240), outline=(240, 230, 210, 255), width=3)
    img.alpha_composite(lay)
    finish(img, "yemen_terraces", "اليمن — مدرجات وبيوت برجية", word="اليمن",
           font="ArefRuqaa-Regular.ttf", word_color=(255, 246, 220, 66), word_y=.22)

# -------------------------------------------------------------------- effects
def save_effect(img, name, label, mode):
    img.save(out("effects", name + ".png"), optimize=True)
    MANIFEST["effects"].append({"label": label, "path": "effects/" + name + ".png",
                                "mode": mode})  # fall | pulse | static

def effects():
    img, d = layer(); confetti(img, 420, 201)
    save_effect(img, "confetti", "قصاصات احتفال", "fall")

    img, d = layer(); rng = random.Random(202)
    for _ in range(90):
        x, y, s = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(16, 44)
        c = rng.choice([(244, 63, 94), (236, 72, 153), (251, 113, 133), (255, 255, 255)]) + (235,)
        d.ellipse([x - s, y - s * .7, x, y + s * .3], fill=c)
        d.ellipse([x, y - s * .7, x + s, y + s * .3], fill=c)
        d.polygon([(x - s * .92, y), (x + s * .92, y), (x, y + s * 1.25)], fill=c)
    save_effect(img, "hearts", "قلوب متطايرة", "fall")

    img, d = layer(); rng = random.Random(203)
    for _ in range(150):
        x, y, r = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(10, 34)
        pts = []
        for k in range(10):
            rr = r if k % 2 == 0 else r * .45
            a = -math.pi / 2 + k * math.pi / 5
            pts.append((x + rr * math.cos(a), y + rr * math.sin(a)))
        d.polygon(pts, fill=rng.choice([(245, 197, 66), (253, 224, 71), (255, 255, 255)]) + (240,))
    save_effect(img, "stars", "نجوم ذهبية", "fall")

    img, d = layer(); rng = random.Random(204)
    for cx, cy in [(260, 420), (820, 300), (540, 760), (200, 1150), (880, 1250), (540, 1580)]:
        col = rng.choice([(245, 197, 66), (56, 189, 248), (244, 114, 182), (74, 222, 128)])
        for k in range(28):
            a = k / 28 * 2 * math.pi; r1, r2 = rng.uniform(60, 120), rng.uniform(190, 300)
            d.line([(cx + r1 * math.cos(a), cy + r1 * math.sin(a)),
                    (cx + r2 * math.cos(a), cy + r2 * math.sin(a))],
                   fill=col + (235,), width=7)
            ex, ey = cx + r2 * math.cos(a), cy + r2 * math.sin(a)
            d.ellipse([ex - 9, ey - 9, ex + 9, ey + 9], fill=(255, 255, 255, 240))
    save_effect(img, "fireworks", "ألعاب نارية", "pulse")

    img, d = layer(); rng = random.Random(205)
    for _ in range(110):
        x, y, r = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(14, 58)
        d.ellipse([x-r, y-r, x+r, y+r], outline=(186, 230, 253, 190), width=4)
        d.arc([x-r*.7, y-r*.7, x+r*.7, y+r*.7], 120, 220, fill=(255, 255, 255, 230), width=6)
    save_effect(img, "bubbles", "فقاعات صابون", "fall")

    img, d = layer(); rng = random.Random(206)
    for _ in range(420):
        x, y, r = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(3, 11)
        d.ellipse([x-r, y-r, x+r, y+r], fill=(255, 255, 255, rng.randint(140, 245)))
    save_effect(img, "snow", "ثلج متساقط", "fall")

    img, d = layer(); rng = random.Random(207)
    for _ in range(130):
        x, y = rng.uniform(0, W), rng.uniform(0, H); a = rng.uniform(0, math.pi)
        w, h = rng.uniform(26, 52), rng.uniform(13, 24)
        pts = [(x + (w * math.cos(t)) * math.cos(a) - (h * math.sin(t)) * math.sin(a),
                y + (w * math.cos(t)) * math.sin(a) + (h * math.sin(t)) * math.cos(a))
               for t in np.linspace(0, 2 * math.pi, 20)]
        d.polygon(pts, fill=rng.choice([(251, 207, 232), (244, 114, 182), (255, 228, 230)]) + (225,))
    save_effect(img, "petals", "بتلات ورد", "fall")

    img, d = layer(); rng = random.Random(208)
    for _ in range(170):
        x, y, r = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(12, 42)
        c = rng.choice([(245, 197, 66), (255, 255, 255), (186, 230, 253)]) + (235,)
        d.polygon([(x, y - r), (x + r * .22, y - r * .22), (x + r, y), (x + r * .22, y + r * .22),
                   (x, y + r), (x - r * .22, y + r * .22), (x - r, y), (x - r * .22, y - r * .22)],
                  fill=c)
    save_effect(img, "sparkles", "بريق ولمعان", "pulse")

    img, d = layer(); rng = random.Random(209)
    for i in range(14):
        x = 90 + (i % 5) * 225 + rng.uniform(-40, 40)
        y = 240 + (i // 5) * 620 + rng.uniform(-70, 70)
        c = rng.choice([(239, 68, 68), (59, 130, 246), (245, 197, 66), (34, 197, 94),
                        (168, 85, 247), (236, 72, 153)]) + (245,)
        d.ellipse([x - 92, y - 118, x + 92, y + 118], fill=c)
        d.ellipse([x - 58, y - 92, x - 14, y - 30], fill=(255, 255, 255, 110))
        d.polygon([(x - 14, y + 116), (x + 14, y + 116), (x, y + 148)], fill=c)
        pts = [(x + 26 * math.sin(t / 46), y + 148 + t) for t in range(0, 260, 16)]
        d.line(pts, fill=(255, 255, 255, 200), width=4)
    save_effect(img, "balloons", "بالونات ملونة", "fall")

    img, d = layer()
    cols = [(239, 68, 68), (245, 197, 66), (34, 197, 94), (59, 130, 246), (236, 72, 153)]
    for row, (y0, sag) in enumerate([(30, 190), (250, 150)]):
        pts = [(x, y0 + sag * math.sin(x / W * math.pi)) for x in range(0, W + 20, 20)]
        d.line(pts, fill=(255, 255, 255, 220), width=5)
        for i in range(9):
            x = 30 + i * 122; y = y0 + sag * math.sin(x / W * math.pi)
            d.polygon([(x, y), (x + 104, y + 8), (x + 52, y + 150)],
                      fill=cols[(i + row) % len(cols)] + (245,))
    save_effect(img, "bunting", "أعلام زينة علوية", "static")

    img, d = layer()
    for inset, width, alpha in [(26, 10, 255), (52, 4, 200), (74, 2, 140)]:
        d.rounded_rectangle([inset, inset, W - inset, H - inset], 54,
                            outline=(245, 197, 66, alpha), width=width)
    for cx, cy in [(26, 26), (W - 26, 26), (26, H - 26), (W - 26, H - 26)]:
        star8(d, cx, cy, 58, (245, 197, 66, 255), width=6)
    save_effect(img, "golden_frame", "إطار ذهبي مزخرف", "static")

    img, d = layer()
    for cx, cy in [(0, 0), (W, 0), (0, H), (W, H)]:
        for k in range(9):
            a = math.radians(10 + k * 10)
            sx = 1 if cx == 0 else -1; sy = 1 if cy == 0 else -1
            r = 330 - abs(k - 4) * 26
            d.line([(cx, cy), (cx + sx * r * math.cos(a), cy + sy * r * math.sin(a))],
                   fill=(245, 197, 66, 150), width=7)
    save_effect(img, "corner_rays", "أشعة ذهبية من الزوايا", "pulse")

# --------------------------------------------------------------------- sounds
SR = 22050
def save_wav(name, label, samples, loop=False):
    samples = np.clip(samples, -1, 1)
    # gentle fade in/out so loops and one-shots never click
    n = min(len(samples), SR // 50)
    if n > 0:
        ramp = np.linspace(0, 1, n)
        samples[:n] *= ramp; samples[-n:] *= ramp[::-1]
    pcm = (samples * 30000).astype("<i2")
    with wave.open(out("sounds", name + ".wav"), "wb") as wf:
        wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(SR)
        wf.writeframes(pcm.tobytes())
    MANIFEST["sounds"].append({"label": label, "path": "sounds/" + name + ".wav",
                               "loop": loop})

def tone(freq, dur, vol=.6, harmonics=(1, .35, .12), decay=3.0, slide_to=None):
    t = np.arange(int(SR * dur)) / SR
    f = np.linspace(freq, slide_to, len(t)) if slide_to else np.full(len(t), freq)
    phase = 2 * np.pi * np.cumsum(f) / SR
    s = sum(a * np.sin(phase * (i + 1)) for i, a in enumerate(harmonics))
    env = np.exp(-decay * t / max(dur, .01)) * np.minimum(1, t * 90)
    return vol * s / sum(harmonics) * env

def noise(dur, vol=.6, smooth=24, seed=1):
    rng = np.random.default_rng(seed)
    s = rng.standard_normal(int(SR * dur))
    if smooth > 1:
        s = np.convolve(s, np.ones(smooth) / smooth, mode="same") * math.sqrt(smooth)
    return vol * s / (np.max(np.abs(s)) + 1e-9)

def seq(notes, note_dur=.22, gap=0.0, **kw):
    parts = []
    for f in notes:
        parts.append(tone(f, note_dur, **kw) if f else np.zeros(int(SR * note_dur)))
        if gap: parts.append(np.zeros(int(SR * gap)))
    return np.concatenate(parts) if parts else np.zeros(1)

def mix_at(base, clip, at_sec):
    i = int(at_sec * SR)
    if i + len(clip) > len(base):
        base = np.pad(base, (0, i + len(clip) - len(base)))
    base[i:i + len(clip)] += clip
    return base

# hijaz-ish scale on D: D Eb F# G A Bb C
HIJAZ = [293.66, 311.13, 369.99, 392.0, 440.0, 466.16, 523.25, 587.33]

def sounds():
    save_wav("ding", "جرس تنبيه", tone(1318.5, .9, .65, (1, .5, .25, .1), 4))
    save_wav("success", "نجاح — نغمات صاعدة",
             seq([523.25, 659.25, 783.99, 1046.5], .18, vol=.6, decay=2.2))
    save_wav("correct", "إجابة صحيحة", seq([880, 1318.5], .16, vol=.6, decay=2.5))
    save_wav("wrong", "إجابة خاطئة", tone(196, .55, .55, (1, .6, .3), 1.6, slide_to=147))
    save_wav("fail_buzz", "طنين فشل", tone(130, .8, .5, (1, .8, .6, .4), .7))
    save_wav("pop", "فرقعة خفيفة", tone(520, .16, .7, (1, .2), 9, slide_to=180))
    save_wav("whoosh", "هبّة هواء", noise(.7, .55, 60, 3) * np.sin(np.linspace(0, math.pi, int(SR*.7)))**2)
    save_wav("coin", "عملة ذهبية", seq([987.77, 1318.5, 1567.98], .11, vol=.55, decay=3))
    save_wav("notification", "إشعار لطيف", seq([784, 1046.5], .14, vol=.5, decay=3))
    save_wav("countdown_beep", "صفارة عدّاد", tone(880, .28, .55, (1, .15), 1.2))
    save_wav("final_beep", "صفارة انتهاء الوقت", tone(1320, .8, .6, (1, .2), 1.0))
    save_wav("bell", "جرس كبير", tone(659.25, 2.2, .7, (1, .6, .42, .25, .12), 2.6))
    save_wav("heartbeat", "نبض قلب",
             mix_at(tone(58, .5, .95, (1, .4), 7), tone(52, .45, .8, (1, .4), 7), .34))
    save_wav("camera_shutter", "صوت كاميرا",
             mix_at(noise(.05, .8, 2, 5), noise(.06, .7, 2, 6), .11))
    clicks = np.zeros(int(SR * 1.6)); rng = random.Random(7)
    for i in range(11):
        clicks = mix_at(clicks, noise(.035, .55, 3, 20 + i), i * .145 + rng.uniform(0, .03))
    save_wav("typewriter", "آلة كاتبة", clicks)
    # applause: many short noise bursts
    app = np.zeros(int(SR * 3.2)); rng = random.Random(8)
    for i in range(260):
        at = rng.betavariate(1.6, 2.2) * 2.9
        app = mix_at(app, noise(.045, rng.uniform(.25, .6), 5, 100 + i), at)
    save_wav("applause", "تصفيق جمهور", app * .8)
    cheer = noise(2.6, .4, 90, 9) * np.linspace(.25, 1, int(SR * 2.6))
    for f in (392, 494, 587, 784):
        cheer = mix_at(cheer, tone(f, 1.6, .16, (1, .3), .8, slide_to=f * 1.12), .5)
    save_wav("cheer", "هتاف حماس", cheer)
    roll = np.zeros(int(SR * 2.4))
    for i in range(90):
        at = 2.2 * (i / 90) ** 1.7
        roll = mix_at(roll, noise(.05, .3 + .5 * i / 90, 14, 300 + i), at)
    roll = mix_at(roll, noise(.7, .85, 30, 399), 2.25)
    save_wav("drum_roll", "قرع طبول تشويقي", roll)
    save_wav("fanfare", "Fanfare — إعلان فائز",
             seq([392, 392, 392, 523.25, 0, 392, 523.25, 659.25], .21,
                 vol=.62, harmonics=(1, .55, .3, .15), decay=1.1))
    save_wav("magic_sparkle", "بريق سحري",
             seq([1567.98, 2093, 2637, 3135.96, 2093, 2637], .13, vol=.45, decay=3.4))
    # --- loops / ambience / music (synthesised, rights-free) ---
    rain = noise(10, .5, 7, 401)
    save_wav("rain_loop", "مطر هادئ — حلقة", rain, loop=True)
    ocean = noise(12, .65, 260, 402)
    t = np.arange(len(ocean)) / SR
    save_wav("ocean_loop", "أمواج بحر — حلقة",
             ocean * (.55 + .45 * np.sin(2 * np.pi * t / 6)), loop=True)
    wind = noise(10, .5, 420, 403)
    save_wav("wind_loop", "رياح خفيفة — حلقة",
             wind * (.6 + .4 * np.sin(2 * np.pi * t[:len(wind)] / 5 + 1)), loop=True)
    birds = np.zeros(int(SR * 10)); rng = random.Random(12)
    for i in range(46):
        f = rng.uniform(2400, 4200)
        birds = mix_at(birds, tone(f, .16, .2, (1, .25), 5,
                                   slide_to=f * rng.uniform(.75, 1.35)),
                       rng.uniform(0, 9.6))
    save_wav("birds_morning", "عصافير صباح — حلقة", birds, loop=True)
    melody = [0, 2, 3, 4, 3, 2, 1, 0, 2, 3, 4, 6, 7, 6, 4, 3,
              4, 3, 2, 1, 2, 0, 1, 0]
    oud = np.zeros(int(SR * 13))
    for i, idx in enumerate(melody):
        oud = mix_at(oud, tone(HIJAZ[idx], 1.1, .55, (1, .45, .2, .07), 4.5), i * .52)
        oud = mix_at(oud, tone(HIJAZ[0] / 2, .8, .3, (1, .3), 3.5), i * .52)
    save_wav("oud_hijaz", "عود — مقام حجاز (مولّد)", oud, loop=True)
    piano_notes = [261.63, 329.63, 392.0, 523.25, 493.88, 392.0, 329.63, 293.66,
                   349.23, 440.0, 523.25, 659.25, 587.33, 523.25, 440.0, 392.0]
    piano = np.zeros(int(SR * 15))
    for i, f in enumerate(piano_notes):
        piano = mix_at(piano, tone(f, 1.7, .42, (1, .4, .16, .05), 2.6), i * .88)
        piano = mix_at(piano, tone(f / 2, 1.7, .2, (1, .3), 2.2), i * .88)
    save_wav("piano_calm", "بيانو هادئ (مولّد)", piano, loop=True)
    ney = np.zeros(int(SR * 12)); tt = np.arange(int(SR * 1.5)) / SR
    for i, idx in enumerate([4, 3, 2, 3, 4, 6, 4, 3]):
        vib = 1 + .006 * np.sin(2 * np.pi * 5.2 * tt)
        clip = .5 * np.sin(2 * np.pi * HIJAZ[idx] * np.cumsum(vib) / SR
                           + .25 * np.sin(2 * np.pi * HIJAZ[idx] * 2 * tt))
        clip *= np.minimum(1, tt * 4) * np.minimum(1, (1.5 - tt) * 4)
        ney = mix_at(ney, clip, i * 1.45)
    save_wav("ney_flute", "ناي — حجاز (مولّد)", ney, loop=True)
    daf = np.zeros(int(SR * 8))
    for bar in range(4):
        for beat, kind in enumerate(["dum", "tak", "tak", "dum", "tak", "dum", "tak", "tak"]):
            at = bar * 2 + beat * .25
            clip = (tone(92, .32, .9, (1, .5, .2), 8) if kind == "dum"
                    else noise(.09, .55, 26, 500 + bar * 8 + beat))
            daf = mix_at(daf, clip, at)
    save_wav("daf_rhythm", "إيقاع دف — حلقة", daf, loop=True)

# ------------------------------------------------------- examples & templates
_rid = [0]
def region(rtype, x, y, w, h, text="", size=64, color=0xFFFFFFFF, bg=0,
           font="Cairo.ttf", **extra):
    _rid[0] += 1
    r = {"id": "bundled%03d" % _rid[0], "type": rtype, "x": x, "y": y, "w": w,
         "h": h, "z": _rid[0], "visible": True, "text": text, "size": size,
         "color": color, "bg": bg, "shape": "round", "start": 0, "end": 0,
         "repeat": 0, "font": font, "expr": "سعيد", "img": "", "strokes": []}
    r.update(extra)
    return r

def scene(bg, bg_img, regions, quiz=None, fx=""):
    s = {"bg": bg, "bgImg": bg_img.split("/")[-1], "break": False, "emergency": False,
         "regions": regions,
         "quiz": quiz or {"idx": 0, "revealed": False, "hintShown": False,
                          "timer": 30, "timerLeft": 30, "team1": 0, "team2": 0,
                          "questions": [{"q": "ما عاصمة اليمن؟",
                                         "opts": ["صنعاء", "عدن", "تعز", "الحديدة"],
                                         "correct": 0, "hint": "مدينة جبلية قديمة",
                                         "points": 10}]},
         "video": {"name": "", "playing": False, "pos": 0, "speed": 1.0,
                   "muted": False, "loop": False}}
    if fx:
        s["fx"] = fx; s["fxAt"] = 0
    return s

def write_json(rel, label, data, category):
    with open(out(*rel.split("/")), "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    MANIFEST[category].append({"label": label, "path": rel})

GOLD, WHITE, SKY, NAVY = 0xFFF5C542, 0xFFFFFFFF, 0xFF38BDF8, 0xFF0B1F3A

def scenes():
    write_json("bundled/scenes/welcome.json", "مشهد: ترحيب بالبث", scene(
        NAVY, "backgrounds/navy_gold_stars.jpg", [
            region("text", 60, 240, 960, 420, "أهلًا وسهلًا بكم", 118, GOLD, font="ArefRuqaa-Regular.ttf"),
            region("text", 60, 700, 960, 300, "بثّنا الصامت يبدأ بعد لحظات", 66),
            region("character", 340, 1080, 400, 400, "", 60, expr="متحمس"),
            region("text", 60, 1560, 960, 220, "اكتبوا من أين تتابعوننا", 58, SKY)]), "scenes")
    write_json("bundled/scenes/quiz_night.json", "مشهد: ليلة أسئلة", scene(
        NAVY, "backgrounds/stage_spotlights.jpg", [
            region("text", 60, 90, 960, 170, "ليلة الأسئلة", 92, GOLD, font="Changa.ttf"),
            region("quiz", 40, 300, 1000, 1180, "", 64),
            region("text", 60, 1560, 960, 220, "الإجابة الأسرع في التعليقات تفوز", 54, SKY)]), "scenes")
    write_json("bundled/scenes/ramadan.json", "مشهد: رمضان كريم", scene(
        0xFF1B1040, "backgrounds/ramadan_lanterns.jpg", [
            region("text", 60, 300, 960, 360, "رمضان كريم", 130, GOLD, font="ArefRuqaa-Regular.ttf"),
            region("text", 60, 760, 960, 320, "تقبل الله صيامكم وقيامكم", 68),
            region("clock", 240, 1180, 600, 200, "", 96, SKY),
            region("text", 60, 1520, 960, 220, "موعدنا بعد التراويح بإذن الله", 56)]), "scenes")
    write_json("bundled/scenes/lesson.json", "مشهد: درس تعليمي", scene(
        0xFF14532D, "backgrounds/chalkboard.jpg", [
            region("text", 60, 140, 960, 260, "درس اليوم", 104, WHITE, font="Marhey.ttf"),
            region("text", 60, 470, 960, 520, "اكتب عنوان الدرس هنا\nثم النقاط الأساسية", 70),
            region("draw", 40, 1080, 1000, 560, "", 60),
            region("text", 60, 1700, 960, 150, "أسئلتكم في التعليقات", 52, GOLD)]), "scenes")
    write_json("bundled/scenes/product.json", "مشهد: عرض منتج", scene(
        0xFF111827, "backgrounds/charcoal_gold.jpg", [
            region("text", 60, 150, 960, 300, "وصل حديثًا", 110, GOLD, font="Changa.ttf"),
            region("image", 140, 520, 800, 800, "اختر صورة المنتج من التحكم", 54),
            region("text", 60, 1400, 960, 260, "السعر: اكتبه هنا", 76),
            region("ticker", 0, 1720, 1080, 150, "توصيل سريع • دفع عند الاستلام • ضمان استبدال", 52,
                   bg=0xFF7C3AED)]), "scenes")
    write_json("bundled/scenes/story.json", "مشهد: حكاية قبل النوم", scene(
        0xFF0F172A, "backgrounds/night_mosque.jpg", [
            region("text", 60, 260, 960, 320, "حكاية الليلة", 108, GOLD, font="Amiri-Bold.ttf"),
            region("text", 90, 680, 900, 640, "كان يا ما كان…\nاكتب حكايتك هنا سطرًا سطرًا", 68,
                   font="Amiri-Regular.ttf"),
            region("character", 390, 1400, 300, 300, "", 60, expr="ينام")]), "scenes")
    write_json("bundled/scenes/sports.json", "مشهد: مباراة ونتائج", scene(
        0xFF052E16, "backgrounds/forest_mist.jpg", [
            region("text", 60, 160, 960, 280, "ليلة المباراة", 104, WHITE, font="Changa.ttf"),
            region("text", 60, 560, 960, 420, "فريقنا  ٠ — ٠  فريقهم", 92, GOLD),
            region("counter", 290, 1060, 500, 380, "60", 200, SKY),
            region("poll", 60, 1500, 960, 240, "استطلاع: من سيفوز؟ اكتب اسم فريقك", 58,
                   bg=0xAA1E3A5F)]), "scenes")
    write_json("bundled/scenes/eid.json", "مشهد: تهنئة عيد", scene(
        0xFF3B0764, "backgrounds/celebration_confetti.jpg", [
            region("text", 60, 320, 960, 380, "عيدكم مبارك", 128, GOLD, font="ArefRuqaa-Regular.ttf"),
            region("text", 60, 820, 960, 320, "كل عام وأنتم بخير\nوعساكم من عواده", 72),
            region("character", 340, 1240, 400, 400, "", 60, expr="يضحك")],
        fx="effects/confetti.png"), "scenes")

def templates():
    # Templates carry regions/background only; the app keeps the current
    # quiz and video when applying one.
    def tpl(name, label, bg, img, regions):
        write_json("bundled/templates/" + name + ".json", label,
                   {"bg": bg, "bgImg": img.split("/")[-1], "break": False, "emergency": False,
                    "regions": regions}, "templates")
    tpl("ramadan_iftar", "قالب: إفطار رمضان", 0xFF1B1040, "backgrounds/ramadan_lanterns.jpg", [
        region("text", 60, 280, 960, 340, "إفطارًا شهيًا", 118, GOLD, font="ArefRuqaa-Regular.ttf"),
        region("clock", 240, 720, 600, 200, "", 100, SKY),
        region("text", 60, 1060, 960, 420, "اللهم لك صمت وعلى رزقك أفطرت", 66, font="Amiri-Regular.ttf"),
        region("text", 60, 1560, 960, 200, "شاركونا أطباقكم اليوم", 56)])
    tpl("eid_greeting", "قالب: معايدة", 0xFF3B0764, "backgrounds/celebration_confetti.jpg", [
        region("text", 60, 300, 960, 360, "من العايدين الفايزين", 104, GOLD, font="ArefRuqaa-Regular.ttf"),
        region("text", 60, 800, 960, 320, "أرسل اسمك ونعايدك على الهواء", 64),
        region("ticker", 0, 1680, 1080, 160, "عيد مبارك • كل عام وأنتم بخير •", 56, bg=0xFF7C3AED)])
    tpl("wedding", "قالب: زفاف", 0xFF500724, "backgrounds/rose_gradient.jpg", [
        region("text", 60, 300, 960, 300, "بارك الله لهما", 110, WHITE, font="Amiri-Bold.ttf"),
        region("text", 60, 720, 960, 360, "العريس …  والعروس …", 84, GOLD, font="ElMessiri.ttf"),
        region("text", 60, 1220, 960, 280, "اكتبوا تهانيكم في التعليقات", 60)])
    tpl("graduation", "قالب: تخرج", NAVY, "backgrounds/navy_gold_stars.jpg", [
        region("text", 60, 280, 960, 340, "ألف مبروك التخرج", 108, GOLD, font="Changa.ttf"),
        region("text", 60, 760, 960, 320, "اسم الخريج هنا", 88),
        region("character", 340, 1180, 400, 400, "", 60, expr="متحمس")])
    tpl("sale", "قالب: تخفيضات", 0xFF450A0A, "backgrounds/red_carpet.jpg", [
        region("text", 60, 240, 960, 340, "تخفيضات اليوم", 116, GOLD, font="Changa.ttf"),
        region("text", 60, 700, 960, 360, "خصم …٪ على كل شيء", 92),
        region("counter", 290, 1140, 500, 360, "60", 190, SKY),
        region("ticker", 0, 1700, 1080, 160, "حتى نفاد الكمية • اطلب الآن في التعليقات •", 54, bg=0xFFB91C1C)])
    tpl("new_product", "قالب: منتج جديد", 0xFF111827, "backgrounds/charcoal_gold.jpg", [
        region("text", 60, 160, 960, 280, "جديدنا", 118, GOLD, font="Changa.ttf"),
        region("image", 140, 500, 800, 780, "صورة المنتج هنا", 54),
        region("text", 60, 1380, 960, 300, "اسم المنتج — السعر", 72)])
    tpl("lesson_math", "قالب: درس رياضيات", 0xFF14532D, "backgrounds/chalkboard.jpg", [
        region("text", 60, 150, 960, 260, "رياضيات اليوم", 100, WHITE, font="Marhey.ttf"),
        region("text", 60, 500, 960, 460, "مثال:  ٧ × ٨ = ؟", 96, GOLD),
        region("draw", 40, 1040, 1000, 600, "", 60),
        region("text", 60, 1720, 960, 140, "أسرع إجابة صحيحة تُثبَّت", 50, SKY)])
    tpl("lesson_arabic", "قالب: درس عربي", 0xFFF5E6C8, "backgrounds/notebook.jpg", [
        region("text", 60, 170, 960, 280, "لغتنا الجميلة", 104, 0xFF7C2D12, font="Amiri-Bold.ttf"),
        region("text", 90, 560, 900, 560, "كلمة اليوم: …\nمعناها: …\nمثال: …", 72, 0xFF1F2937,
               font="Amiri-Regular.ttf"),
        region("text", 60, 1300, 960, 260, "اكتب جملة بالكلمة في التعليقات", 56, 0xFF7C2D12)])
    tpl("football", "قالب: كرة قدم", 0xFF052E16, "backgrounds/forest_mist.jpg", [
        region("text", 60, 170, 960, 280, "المباراة الآن", 104, WHITE, font="Changa.ttf"),
        region("text", 60, 580, 960, 380, "الفريق أ  ٠ — ٠  الفريق ب", 84, GOLD),
        region("poll", 60, 1120, 960, 300, "توقعك للنتيجة؟ اكتبه الآن", 60, bg=0xAA1E3A5F),
        region("ticker", 0, 1680, 1080, 160, "أخبار المباراة لحظة بلحظة •", 54, bg=0xFF14532D)])
    tpl("cooking", "قالب: طبخ", 0xFF431407, "backgrounds/coffee_warm.jpg", [
        region("text", 60, 220, 960, 320, "طبخة اليوم", 114, GOLD, font="Katibeh-Regular.ttf"),
        region("text", 90, 660, 900, 620, "المقادير:\n• …\n• …\n• …", 68),
        region("text", 60, 1440, 960, 260, "اسألوا عن البدائل في التعليقات", 56, SKY)])
    tpl("travel", "قالب: سفر وسياحة", 0xFF082F49, "backgrounds/ocean_waves.jpg", [
        region("text", 60, 240, 960, 320, "رحلتنا اليوم", 112, WHITE, font="Changa.ttf"),
        region("image", 90, 640, 900, 700, "صورة الوجهة هنا", 54),
        region("text", 60, 1440, 960, 260, "أين تريدون الرحلة القادمة؟", 60, GOLD)])
    tpl("charity", "قالب: عمل خيري", 0xFF022C22, "backgrounds/emerald_arabesque.jpg", [
        region("text", 60, 280, 960, 340, "باب خير مفتوح", 112, GOLD, font="Amiri-Bold.ttf"),
        region("text", 90, 740, 900, 480, "هدفنا اليوم: …\nوصلنا إلى: …", 72),
        region("text", 60, 1400, 960, 260, "الدال على الخير كفاعله", 60, SKY, font="Amiri-Regular.ttf")])

def quiz_packs():
    # (question, [options], correct_index, hint)
    packs = {
     "general": ("أسئلة: ثقافة عامة", [
        ("ما عاصمة فرنسا؟", ["لندن", "باريس", "روما", "مدريد"], 1, "مدينة النور"),
        ("ما الرمز الكيميائي للماء؟", ["CO2", "O2", "H2O", "NaCl"], 2, "ذرتا هيدروجين وأكسجين"),
        ("ما أكبر كواكب المجموعة الشمسية؟", ["زحل", "المشتري", "نبتون", "الأرض"], 1, "عملاق غازي"),
        ("كم عدد قارات العالم؟", ["خمس", "ست", "سبع", "ثمان"], 2, "منها آسيا وأفريقيا"),
        ("عند أي درجة يتجمد الماء؟", ["صفر مئوية", "عشر درجات", "مئة درجة", "سالب عشر"], 0, "بداية المقياس المئوي"),
        ("من مؤلف كليلة ودمنة بصيغته العربية؟", ["الجاحظ", "ابن المقفع", "المتنبي", "الخوارزمي"], 1, "حكايات على ألسنة الحيوان"),
        ("كم دقيقة في ثلاث ساعات؟", ["١٢٠", "١٥٠", "١٨٠", "٢١٠"], 2, "الساعة ستون دقيقة"),
        ("ما أسرع حيوان بري؟", ["الأسد", "الفهد", "الحصان", "الغزال"], 1, "يصل إلى نحو مئة كم/ساعة"),
        ("كم عدد ألوان قوس قزح؟", ["خمسة", "ستة", "سبعة", "ثمانية"], 2, "تبدأ بالأحمر وتنتهي بالبنفسجي"),
        ("ما أكبر محيطات الأرض؟", ["الأطلسي", "الهندي", "المتجمد الشمالي", "الهادئ"], 3, "يغطي نحو ثلث سطح الأرض")]),
     "yemen": ("أسئلة: اليمن", [
        ("ما عاصمة اليمن؟", ["صنعاء", "عدن", "تعز", "الحديدة"], 0, "مدينة جبلية قديمة"),
        ("في أي جزيرة يمنية تنمو شجرة دم الأخوين؟", ["كمران", "سقطرى", "حنيش", "ميون"], 1, "جزيرة في بحر العرب"),
        ("ما أعلى قمة في اليمن وشبه جزيرة العرب؟", ["جبل صبر", "جبل النبي شعيب", "جبل حراز", "جبل عيبان"], 1, "قرب صنعاء"),
        ("أين يقع سد مأرب القديم؟", ["حضرموت", "مأرب", "شبوة", "الجوف"], 1, "من أقدم السدود في العالم"),
        ("من أي ميناء يمني اشتهرت القهوة عالميًا؟", ["الحديدة", "المخا", "عدن", "المكلا"], 1, "اسمها صار اسمًا للقهوة"),
        ("أي مدينة يمنية تشتهر بأبراجها الطينية العالية؟", ["شبام حضرموت", "زبييد", "إب", "ذمار"], 0, "تُلقب بناطحات سحاب الصحراء"),
        ("على سفح أي جبل تقع مدينة تعز؟", ["جبل صبر", "جبل النبي شعيب", "جبل شمسان", "جبل التعكر"], 0, "جبل أخضر جنوب المدينة"),
        ("أي مدينة يمنية تطل على البحر الأحمر؟", ["المكلا", "الحديدة", "سيئون", "صعدة"], 1, "ميناء رئيسي على الساحل الغربي"),
        ("ما اسم المضيق عند مدخل البحر الأحمر الجنوبي؟", ["هرمز", "باب المندب", "جبل طارق", "ملقا"], 1, "بين اليمن وجيبوتي"),
        ("أي محافظة يمنية تُعرف باللواء الأخضر؟", ["إب", "ريمة", "المحويت", "حجة"], 0, "أمطار وخضرة طوال العام")]),
     "science": ("أسئلة: علوم", [
        ("ما أقرب نجم إلى الأرض؟", ["القمر", "الشمس", "المريخ", "الشعرى"], 1, "مصدر ضوئنا وحرارتنا"),
        ("ما العملية التي تصنع بها النباتات غذاءها؟", ["التنفس", "البناء الضوئي", "التبخر", "التخمر"], 1, "تحتاج ضوء الشمس"),
        ("من صاحب قانون الجاذبية؟", ["أينشتاين", "نيوتن", "غاليليو", "داروين"], 1, "قصة التفاحة المشهورة"),
        ("كم عدد عظام جسم الإنسان البالغ تقريبًا؟", ["١٠٦", "٢٠٦", "٣٠٦", "٤٠٦"], 1, "نصفها تقريبًا في اليدين والقدمين"),
        ("عند أي درجة يغلي الماء عند سطح البحر؟", ["٨٠", "٩٠", "١٠٠ مئوية", "١٢٠"], 2, "نهاية المقياس المئوي المعتادة"),
        ("ما الغاز الذي نتنفسه لنعيش؟", ["ثاني أكسيد الكربون", "الأكسجين", "النيتروجين", "الهيدروجين"], 1, "تنتجه النباتات"),
        ("ما وحدة قياس التيار الكهربائي؟", ["الفولت", "الأمبير", "الواط", "الأوم"], 1, "يرمز لها بالحرف A"),
        ("كم تستغرق الأرض للدوران حول الشمس؟", ["شهر", "ستة أشهر", "سنة", "عشر سنوات"], 2, "٣٦٥ يومًا تقريبًا"),
        ("ما أصغر وحدة في الكائن الحي؟", ["العضو", "النسيج", "الخلية", "العظم"], 2, "تُرى بالمجهر"),
        ("أي كوكب يُلقب بالكوكب الأحمر؟", ["الزهرة", "المريخ", "عطارد", "زحل"], 1, "لونه من أكسيد الحديد")]),
     "history": ("أسئلة: تاريخ", [
        ("أين بُنيت الأهرامات الشهيرة؟", ["العراق", "مصر", "اليونان", "المكسيك"], 1, "على ضفاف النيل"),
        ("من مؤلف كتاب المقدمة في علم الاجتماع؟", ["ابن خلدون", "ابن سينا", "الغزالي", "ابن بطوطة"], 0, "مؤرخ من تونس"),
        ("في أي عام هبط الإنسان أول مرة على القمر؟", ["١٩٥٩", "١٩٦٩", "١٩٧٩", "١٩٨٩"], 1, "أبولو ١١"),
        ("ما عاصمة الدولة العباسية؟", ["دمشق", "القاهرة", "بغداد", "قرطبة"], 2, "بناها أبو جعفر المنصور"),
        ("من القائد المسلم في معركة حطين؟", ["خالد بن الوليد", "صلاح الدين الأيوبي", "طارق بن زياد", "عمرو بن العاص"], 1, "سنة ١١٨٧م"),
        ("أين يقع سور الصين العظيم؟", ["اليابان", "الصين", "كوريا", "الهند"], 1, "بُني عبر قرون طويلة"),
        ("من مخترع الطباعة بالحروف المتحركة في أوروبا؟", ["غوتنبرغ", "إديسون", "بل", "واط"], 0, "في القرن الخامس عشر"),
        ("ما أقدم كتابة معروفة في العراق القديم؟", ["الهيروغليفية", "المسمارية", "الأبجدية", "الصينية"], 1, "على ألواح طينية"),
        ("أي مدينة أندلسية اشتهرت بمكتباتها وعلمائها؟", ["غرناطة", "قرطبة", "إشبيلية", "طليطلة"], 1, "عاصمة الأمويين في الأندلس"),
        ("من أول من طار بطائرة ناجحة مع أخيه؟", ["الأخوان رايت", "الأخوان غريم", "الأخوان لوميير", "الأخوان مونغولفييه"], 0, "سنة ١٩٠٣")]),
     "geography": ("أسئلة: جغرافيا", [
        ("ما أطول أنهار العالم عادةً في الكتب المدرسية؟", ["الأمازون", "النيل", "الفرات", "المسيسيبي"], 1, "يصب في المتوسط"),
        ("ما أكبر صحراء حارة في العالم؟", ["الربع الخالي", "الصحراء الكبرى", "غوبي", "كالاهاري"], 1, "في شمال أفريقيا"),
        ("أين يقع جبل إفرست؟", ["الألب", "الهيمالايا", "الأطلس", "الأنديز"], 1, "بين نيبال والصين"),
        ("ما عاصمة أستراليا؟", ["سيدني", "ملبورن", "كانبرا", "بيرث"], 2, "ليست أكبر مدنها"),
        ("ما أكبر دول أمريكا الجنوبية مساحة؟", ["الأرجنتين", "البرازيل", "بيرو", "تشيلي"], 1, "لغتها البرتغالية"),
        ("أي بحر يفصل أوروبا عن أفريقيا؟", ["الأحمر", "المتوسط", "الأسود", "قزوين"], 1, "تطل عليه دول عربية كثيرة"),
        ("ما أعمق بحيرة في العالم؟", ["بايكال", "فيكتوريا", "قزوين", "سوبيريور"], 0, "في سيبيريا"),
        ("أي دولة تُعرف بأرض الشمس المشرقة؟", ["الصين", "كوريا", "اليابان", "تايلاند"], 2, "جزر في شرق آسيا"),
        ("ما المضيق بين عُمان وإيران؟", ["باب المندب", "هرمز", "البوسفور", "الدردنيل"], 1, "ممر نفطي مهم"),
        ("أي قارة تقع فيها دولة كينيا؟", ["آسيا", "أفريقيا", "أوروبا", "أمريكا الجنوبية"], 1, "عاصمتها نيروبي")]),
     "kids": ("أسئلة: أطفال", [
        ("ماذا ينتج عن خلط الأزرق والأصفر؟", ["أحمر", "أخضر", "بنفسجي", "برتقالي"], 1, "لون العشب"),
        ("كم عدد أيام الأسبوع؟", ["خمسة", "ستة", "سبعة", "ثمانية"], 2, "من السبت إلى الجمعة"),
        ("كم عدد أضلاع المثلث؟", ["اثنان", "ثلاثة", "أربعة", "خمسة"], 1, "اسمه يدل عليه"),
        ("ما عكس كلمة حار؟", ["دافئ", "بارد", "جاف", "مبلل"], 1, "نشعر به في الشتاء"),
        ("ماذا تصنع النحلة؟", ["الحليب", "العسل", "الحرير", "الجبن"], 1, "من رحيق الأزهار"),
        ("من أين تشرق الشمس؟", ["الغرب", "الشمال", "الشرق", "الجنوب"], 2, "وتغرب عكسه"),
        ("كم عدد أرجل العنكبوت؟", ["ست", "ثمان", "عشر", "أربع"], 1, "أكثر من الحشرات"),
        ("ما صوت القطة؟", ["نباح", "مواء", "صهيل", "خوار"], 1, "مياو"),
        ("كم شهرًا في السنة؟", ["عشرة", "أحد عشر", "اثنا عشر", "ثلاثة عشر"], 2, "يناير أولها"),
        ("أي حيوان يُلقب بسفينة الصحراء؟", ["الحصان", "الجمل", "الحمار", "الغزال"], 1, "يتحمل العطش طويلًا")]),
    }
    for name, (label, qs) in packs.items():
        write_json("bundled/quiz/" + name + ".json", label,
                   {"title": label, "questions": [
                       {"q": q, "opts": opts, "correct": c, "hint": hint,
                        "points": 10} for q, opts, c, hint in qs]}, "quiz")

def phrase_packs():
    packs = {
     "welcome": ("عبارات: ترحيب", ["أهلًا وسهلًا بكم جميعًا", "نورتونا يا أغلى متابعين",
        "مرحبًا بمن انضم الآن", "أهلًا بك {الاسم}، نورت البث", "سعيد بوجودكم معنا الليلة",
        "يوم {اليوم} سعيد عليكم", "من أين تتابعوننا؟ اكتبوا مدينتكم", "أهلًا بأهل اليمن وكل الوطن العربي",
        "وجودكم هو سر نجاح البث", "رحبوا ببعضكم في التعليقات", "أهلًا بالوجوه الجديدة والقديمة",
        "بداية موفقة بإذن الله"]),
     "thanks": ("عبارات: شكر وداعمين", ["شكرًا لدعمكم الكريم", "شكرًا {الاسم} على الهدية",
        "دعمكم يصنع الفرق", "جزاكم الله خيرًا جميعًا", "شكرًا لكل من شارك البث",
        "تقديري لكل قلب أرسلتموه", "أنتم أجمل جمهور", "شكرًا لوقتكم الثمين",
        "لا ننسى دعمكم أبدًا", "بارك الله فيكم وفي أرزاقكم", "شكرًا لمن كتب كلمة طيبة",
        "وجودكم أكبر هدية"]),
     "engagement": ("عبارات: تفاعل وأسئلة", ["اكتبوا إجاباتكم في التعليقات", "ما رأيكم؟ شاركونا",
        "أسرع إجابة صحيحة تُثبَّت", "صوّتوا: نعم أم لا؟", "اكتب رقم اختيارك",
        "من يوافق؟ اكتب أنا", "سؤال للجميع: ما مدينتكم؟", "توقعوا النتيجة قبل الكشف",
        "اكتبوا أسئلتكم وسنجيب", "شاركوا البث مع من تحبون", "اضغطوا قلبًا إن أعجبكم",
        "ما الموضوع الذي تريدونه غدًا؟"]),
     "closing": ("عبارات: ختام ووداع", ["إلى اللقاء في بث قادم", "نعود بعد لحظات، ابقوا معنا",
        "شكرًا لحسن متابعتكم", "تصبحون على خير", "موعدنا غدًا في نفس الوقت بإذن الله",
        "لا تنسوا المتابعة ليصلكم الجديد", "ختامها مسك بوجودكم", "وداعًا يا أصدقاء",
        "أستودعكم الله الذي لا تضيع ودائعه", "انتهى بث اليوم، نراكم قريبًا",
        "آخر كلمة لكم في التعليقات", "دمتم بخير وسعادة"]),
     "ramadan": ("عبارات: رمضان", ["رمضان كريم وكل عام وأنتم بخير", "تقبل الله صيامكم وقيامكم",
        "إفطارًا شهيًا وصومًا مقبولًا", "مبارك عليكم الشهر", "اللهم بلغنا ليلة القدر",
        "سحورًا هنيئًا", "من صام رمضان إيمانًا واحتسابًا غُفر له", "شاركونا أطباق إفطاركم",
        "دعواتكم في هذه الليالي المباركة", "عساكم من عواده", "رمضان يجمعنا",
        "تقبل الله طاعتكم"]),
     "motivational": ("عبارات: تحفيز وحكم", ["من جدّ وجد ومن زرع حصد", "الصبر مفتاح الفرج",
        "لا تؤجل عمل اليوم إلى الغد", "العلم نور والجهل ظلام", "خير الكلام ما قلّ ودلّ",
        "الوقت كالسيف إن لم تقطعه قطعك", "ابتسم، فالحياة أجمل بابتسامتك",
        "كل يوم فرصة جديدة", "ثق بنفسك وتوكل على الله", "القناعة كنز لا يفنى",
        "اصنع معروفًا كل يوم", "النجاح يبدأ بخطوة"]),
    }
    for name, (label, phrases) in packs.items():
        write_json("bundled/phrases/" + name + ".json", label,
                   {"title": label, "phrases": phrases}, "phrases")

PYTHON_EXAMPLES = {
 "hello": ("Python: مرحبا بالعالم", '''# أول برنامج
name = "صديقي"
print("مرحبًا", name)
print("أهلًا بك في بثنا الصامت")
for i in range(1, 4):
    print("العد:", i)
'''),
 "multiplication": ("Python: جدول الضرب", '''# جدول ضرب العدد ٧
n = 7
for i in range(1, 11):
    print(n, "×", i, "=", n * i)
'''),
 "fibonacci": ("Python: متتالية فيبوناتشي", '''# كل عدد مجموع العددين قبله
a, b = 0, 1
for i in range(12):
    print(a)
    a, b = b, a + b
'''),
 "stars_pattern": ("Python: هرم النجوم", '''# رسم هرم بالنجوم
for i in range(1, 8):
    print(" " * (7 - i) + "*" * (2 * i - 1))
'''),
 "countdown": ("Python: عد تنازلي", '''# عدّ تنازلي للبث
for i in range(10, 0, -1):
    print(i)
print("انطلق البث!")
'''),
 "quiz_score": ("Python: حساب نقاط مسابقة", '''# نقاط فريقين
team1 = [10, 10, 0, 10]
team2 = [10, 0, 10, 10]
print("فريق ١:", sum(team1))
print("فريق ٢:", sum(team2))
if sum(team1) > sum(team2):
    print("الفائز فريق ١")
elif sum(team2) > sum(team1):
    print("الفائز فريق ٢")
else:
    print("تعادل!")
'''),
 "word_count": ("Python: عدّ كلمات عربية", '''# عدّ الكلمات والحروف
text = "العلم نور والجهل ظلام"
words = text.split()
print("عدد الكلمات:", len(words))
for w in words:
    print(w, "حروفها", len(w))
'''),
 "dice": ("Python: رمي النرد", '''# نرد عشوائي (بذرة ثابتة في WALIBRA)
import random
for i in range(6):
    print("الرمية", i + 1, ":", random.randint(1, 6))
'''),
 "primes": ("Python: الأعداد الأولية", '''# الأعداد الأولية حتى ٥٠
primes = []
for n in range(2, 51):
    ok = True
    for d in range(2, n):
        if n % d == 0:
            ok = False
            break
    if ok:
        primes.append(n)
print(primes)
print("عددها:", len(primes))
'''),
 "geometry": ("Python: مساحات هندسية", '''# مساحة دائرة ومستطيل ومثلث
import math
r = 5
print("مساحة الدائرة:", round(math.pi * r * r, 2))
print("مساحة المستطيل:", 8 * 3)
print("مساحة المثلث:", 10 * 6 / 2)
'''),
 "names_wheel": ("Python: عجلة الأسماء", '''# اختيار فائز من الأسماء
import random
names = ["أحمد", "سارة", "خالد", "مريم", "يوسف"]
print("المشاركون:", names)
print("الفائز:", random.choice(names))
'''),
 "even_odd": ("Python: زوجي وفردي", '''# فصل الأعداد الزوجية والفردية
nums = list(range(1, 21))
even = [n for n in nums if n % 2 == 0]
odd = [n for n in nums if n % 2 == 1]
print("زوجية:", even)
print("فردية:", odd)
print("مجموع الزوجية:", sum(even))
'''),
}

def python_examples():
    for name, (label, code) in PYTHON_EXAMPLES.items():
        rel = "bundled/python/" + name + ".py"
        with open(out(*rel.split("/")), "w", encoding="utf-8") as f:
            f.write(code)
        MANIFEST["python"].append({"label": label, "path": rel})

def main():
    backgrounds(); effects(); sounds(); scenes(); templates()
    quiz_packs(); phrase_packs(); python_examples()
    total = 0
    for cat in MANIFEST.values():
        for item in cat:
            size = os.path.getsize(os.path.join(ROOT, item["path"]))
            item["bytes"] = size; total += size
    manifest = {"version": 1, "generated": "tools/generate_bundled_assets.py",
                "note": "كل الأصول مولّدة برمجيًا داخل المشروع، دون نت ودون حقوق خارجية.",
                "categories": MANIFEST}
    with open(out("bundled-manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    for cat, items in MANIFEST.items():
        print("%-12s %3d files  %8.2f MB" % (cat, len(items),
              sum(i["bytes"] for i in items) / 1048576))
    print("TOTAL        %3d files  %8.2f MB" % (sum(len(v) for v in MANIFEST.values()),
          total / 1048576))

if __name__ == "__main__":
    main()

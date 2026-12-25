#!/usr/bin/env python3
"""Generate WALIBRA bundled assets (own work, no external rights):
12 numbered backgrounds (PIL), 17 sounds/music/ambience (synthesized
-> ogg via ffmpeg), 20 python examples, phrase/question/sticker/
dictionary libraries, and ASSETS-README.md.
Run: python3 tools/generate_assets.py   (offline; ffmpeg only for ogg)
Needs: Pillow + numpy + ffmpeg (build-time only; the APK needs nothing).
The other generated pack (28 backgrounds, 12 effects, 28 wav, bundled/
JSON) comes from tools/generate_bundled_assets.py; the 39 licensed
fonts are NOT generated here -- see tools/verify_assets.py.
Verify afterwards: python3 tools/verify_assets.py
"""
import math, os, random, shutil, struct, subprocess, sys, wave, zlib
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
W, H = 1080, 1920
random.seed(42); np.random.seed(42)

def lerp(a, b, t): return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

def gradient(top, bottom):
    img = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(img)
    for y in range(H):
        d.line([(0, y), (W, y)], fill=lerp(top, bottom, y / H))
    return img

def stars(d, n=350, alpha=255):
    for _ in range(n):
        x, y, r = random.randint(0, W), random.randint(0, H), random.choice([1, 2, 2, 3])
        c = random.randint(140, 255)
        d.ellipse([x - r, y - r, x + r, y + r], fill=(c, c, min(255, c + 20)))

def glow(img, cx, cy, rad, color):
    ov = Image.new("RGB", (W, H), (0, 0, 0)); d = ImageDraw.Draw(ov)
    d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], fill=color)
    ov = ov.filter(ImageFilter.GaussianBlur(rad // 2))
    return Image.blend(img, Image.blend(img, ov, 0.5), 0.55)

def save(img, name):
    p = os.path.join(ROOT, "backgrounds", name)
    img.save(p, quality=84); print("bg", name, os.path.getsize(p) // 1024, "KB")

def backgrounds():
    # 1 navy stage (brand)
    img = glow(gradient((5, 18, 38), (11, 31, 58)), 540, 620, 520, (20, 70, 130))
    d = ImageDraw.Draw(img); stars(d, 220)
    for r in (300, 420, 540):
        d.arc([540 - r, 620 - r, 540 + r, 620 + r], 200, 340, fill=(56, 189, 248), width=6)
    save(img, "01-navy-stage.jpg")
    # 2 ramadan night: crescent + lanterns + stars
    img = gradient((8, 16, 52), (32, 20, 72)); d = ImageDraw.Draw(img); stars(d, 500)
    d.ellipse([700, 180, 980, 460], fill=(245, 197, 66))
    d.ellipse([770, 150, 1030, 430], fill=(14, 22, 62))
    for x in (150, 330, 880):
        d.line([(x, 0), (x, 300)], fill=(245, 197, 66), width=4)
        d.rounded_rectangle([x - 55, 300, x + 55, 500], 40, outline=(245, 197, 66), width=8)
        d.ellipse([x - 28, 355, x + 28, 445], fill=(255, 220, 130))
    save(img, "02-ramadan.jpg")
    # 3 eid gold
    img = glow(gradient((24, 16, 8), (74, 48, 12)), 540, 800, 640, (120, 84, 20))
    d = ImageDraw.Draw(img); stars(d, 180)
    for i in range(9):
        x = 80 + i * 115; y = 240 + (i % 2) * 60
        d.polygon([(x, y - 46), (x + 14, y - 14), (x + 46, y), (x + 14, y + 14),
                   (x, y + 46), (x - 14, y + 14), (x - 46, y), (x - 14, y - 14)], fill=(245, 197, 66))
    save(img, "03-eid-gold.jpg")
    # 4 lesson board
    img = gradient((10, 46, 34), (16, 74, 52)); d = ImageDraw.Draw(img)
    for x in range(0, W, 90): d.line([(x, 0), (x, H)], fill=(22, 88, 64), width=2)
    for y in range(0, H, 90): d.line([(0, y), (W, y)], fill=(22, 88, 64), width=2)
    d.rounded_rectangle([40, 40, W - 40, H - 40], 30, outline=(180, 140, 80), width=18)
    save(img, "04-lesson-board.jpg")
    # 5 contest neon
    img = gradient((18, 4, 40), (58, 8, 84)); d = ImageDraw.Draw(img)
    for i in range(14):
        y = 120 + i * 135
        d.line([(0, y), (W, y - 260)], fill=(56, 189, 248) if i % 2 else (236, 72, 153), width=5)
    img = img.filter(ImageFilter.GaussianBlur(1.2)); save(img, "05-contest-neon.jpg")
    # 6 islamic geometry pattern
    img = Image.new("RGB", (W, H), (12, 44, 52)); d = ImageDraw.Draw(img)
    s = 180
    for gy in range(-1, H // s + 2):
        for gx in range(-1, W // s + 2):
            cx, cy = gx * s + (s // 2 if gy % 2 else 0), gy * s
            for k in range(8):
                a = k * math.pi / 4
                d.line([(cx, cy), (cx + 78 * math.cos(a), cy + 78 * math.sin(a))], fill=(201, 162, 39), width=4)
            d.ellipse([cx - 26, cy - 26, cx + 26, cy + 26], outline=(56, 189, 248), width=4)
    save(img, "06-islamic-geometry.jpg")
    # 7 waves
    img = gradient((4, 32, 64), (6, 84, 110)); d = ImageDraw.Draw(img)
    for i in range(16):
        base = 500 + i * 95; pts = [(x, base + 46 * math.sin(x / 150 + i)) for x in range(0, W + 20, 20)]
        d.line(pts, fill=lerp((56, 189, 248), (12, 74, 110), i / 16), width=10)
    save(img, "07-waves.jpg")
    # 8 sunrise
    img = gradient((38, 20, 74), (244, 140, 66)); img = glow(img, 540, 1450, 460, (255, 190, 90))
    d = ImageDraw.Draw(img); d.ellipse([330, 1240, 750, 1660], fill=(255, 214, 130))
    d.polygon([(0, 1920), (0, 1620), (420, 1420), (760, 1640), (1080, 1500), (1080, 1920)], fill=(30, 24, 58))
    save(img, "08-sunrise.jpg")
    # 9 paper quote
    img = Image.new("RGB", (W, H), (246, 240, 226)); d = ImageDraw.Draw(img)
    for _ in range(2600):
        x, y = random.randint(0, W), random.randint(0, H)
        d.point((x, y), fill=(232, 222, 198))
    d.rounded_rectangle([56, 56, W - 56, H - 56], 26, outline=(176, 141, 87), width=8)
    d.rounded_rectangle([86, 86, W - 86, H - 86], 20, outline=(176, 141, 87), width=3)
    save(img, "09-paper-quote.jpg")
    # 10 dark code
    img = Image.new("RGB", (W, H), (13, 17, 23)); d = ImageDraw.Draw(img)
    cols = [(88, 166, 255), (63, 185, 80), (210, 168, 255), (255, 166, 87), (139, 148, 158)]
    y = 140
    while y < H - 140:
        x = random.choice([90, 150, 210, 270])
        for _ in range(random.randint(2, 5)):
            ln = random.randint(70, 300)
            d.rounded_rectangle([x, y, min(W - 90, x + ln), y + 26], 13, fill=random.choice(cols))
            x += ln + 34
            if x > W - 220: break
        y += 74
    save(img, "10-dark-code.jpg")
    # 11 purple bokeh
    img = gradient((26, 10, 54), (64, 20, 92))
    ov = Image.new("RGB", (W, H), (0, 0, 0)); d = ImageDraw.Draw(ov)
    for _ in range(90):
        x, y, r = random.randint(0, W), random.randint(0, H), random.randint(24, 130)
        c = random.choice([(120, 60, 200), (56, 189, 248), (236, 72, 153), (245, 197, 66)])
        d.ellipse([x - r, y - r, x + r, y + r], fill=c)
    ov = ov.filter(ImageFilter.GaussianBlur(26))
    save(Image.blend(img, ov, 0.42), "11-purple-bokeh.jpg")
    # 12 break calm
    img = glow(gradient((10, 30, 44), (18, 62, 74)), 540, 760, 560, (24, 96, 110))
    d = ImageDraw.Draw(img)
    for r in (170, 260, 350, 440):
        d.ellipse([540 - r, 760 - r, 540 + r, 760 + r], outline=(125, 211, 252), width=5)
    stars(d, 120); save(img, "12-break-calm.jpg")

SR = 22050
def tone(freq, dur, vol=0.5, kind="sine", slide=0):
    t = np.arange(int(SR * dur)) / SR
    f = freq + slide * t
    ph = 2 * np.pi * np.cumsum(f) / SR
    y = np.sin(ph) if kind == "sine" else np.sign(np.sin(ph)) * 0.6
    env = np.minimum(1, t * 40) * np.exp(-t * 2.2)
    return (y * env * vol).astype(np.float32)

def mix(parts, total=None):
    n = total or max(len(p) for p in parts)
    out = np.zeros(n, dtype=np.float32)
    for p in parts: out[:len(p)] += p
    return np.clip(out, -0.95, 0.95)

def seq(notes, note_dur=0.28, vol=0.45, kind="sine"):
    out = np.zeros(int(SR * note_dur * len(notes)) + SR // 2, dtype=np.float32)
    for i, f in enumerate(notes):
        if f:
            s = tone(f, note_dur * 1.8, vol, kind)
            st = int(i * note_dur * SR); out[st:st + len(s)] += s[:len(out) - st]
    return np.clip(out, -0.95, 0.95)

def noise(dur, vol=0.3, smooth=60):
    y = np.random.randn(int(SR * dur)).astype(np.float32)
    k = np.ones(smooth) / smooth
    y = np.convolve(y, k, mode="same")
    return (y / (np.max(np.abs(y)) + 1e-6) * vol).astype(np.float32)

def write_ogg(samples, name):
    wav = "/tmp/" + name + ".wav"
    with wave.open(wav, "wb") as wf:
        wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(SR)
        wf.writeframes(struct.pack("<%dh" % len(samples), *(np.clip(samples, -1, 1) * 32000).astype(np.int16)))
    out = os.path.join(ROOT, "sounds", name + ".ogg")
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", wav, "-c:a", "libvorbis", "-q:a", "3", out], check=True)
    fix_ogg_serial(out, zlib.crc32(name.encode("utf-8")))
    print("sound", name, os.path.getsize(out) // 1024, "KB")

_OGG_CRC_TABLE = []
for _i in range(256):
    _r = _i << 24
    for _ in range(8):
        _r = ((_r << 1) ^ 0x04C11DB7) & 0xFFFFFFFF if _r & 0x80000000 \
            else (_r << 1) & 0xFFFFFFFF
    _OGG_CRC_TABLE.append(_r)

def fix_ogg_serial(path, serial):
    """Pin the Ogg stream serial number and recompute page CRCs.

    ffmpeg's Ogg muxer writes a random serial number into every page,
    so identical audio produced a different .ogg (different SHA-256)
    on every regeneration. Rewriting the serial to a fixed per-name
    value (and fixing the Ogg CRC, polynomial 0x04C11DB7) makes the
    generated files byte-for-byte reproducible.
    """
    with open(path, "rb") as f:
        data = bytearray(f.read())
    pos = 0
    while pos < len(data):
        if data[pos:pos + 4] != b"OggS":
            raise ValueError("bad Ogg page at %d in %s" % (pos, path))
        nseg = data[pos + 26]
        total = 27 + nseg + sum(data[pos + 27:pos + 27 + nseg])
        page = bytearray(data[pos:pos + total])
        page[14:18] = struct.pack("<I", serial)
        page[22:26] = b"\x00\x00\x00\x00"
        crc = 0
        for b in page:
            crc = ((crc << 8) & 0xFFFFFFFF) ^ _OGG_CRC_TABLE[((crc >> 24) ^ b) & 0xFF]
        page[22:26] = struct.pack("<I", crc)
        data[pos:pos + total] = page
        pos += total
    with open(path, "wb") as f:
        f.write(data)

def sounds():
    write_ogg(seq([880, 1174, 1568], 0.22), "chime")
    write_ogg(seq([523, 659, 784, 1046], 0.2), "success")
    write_ogg(seq([392, 330, 262], 0.3), "alert-soft")
    write_ogg(tone(660, 0.5, 0.5, slide=900), "pop")
    write_ogg(mix([tone(90, 0.7, 0.9), tone(60, 0.9, 0.7)]), "drum")
    write_ogg(seq([1046, 1046, 1318, 1568], 0.16), "countdown-beep")
    write_ogg(tone(880, 1.2, 0.55), "test-tone-880")
    # applause: many short noise bursts
    app = np.zeros(SR * 3, dtype=np.float32)
    for _ in range(220):
        st = random.randint(0, SR * 3 - 3000)
        b = noise(0.09, random.uniform(0.15, 0.5), 8) * np.exp(-np.arange(int(SR * 0.09)) / (SR * 0.02))
        app[st:st + len(b)] += b[:len(app) - st]
    write_ogg(np.clip(app, -0.95, 0.95), "applause")
    # typewriter clicks loop 8s
    tw = noise(8, 0.05, 200)
    for i in range(46):
        st = int(i * 0.17 * SR) + random.randint(0, 800)
        c = noise(0.05, 0.6, 3) * np.exp(-np.arange(int(SR * 0.05)) / (SR * 0.008))
        tw[st:st + len(c)] += c[:len(tw) - st]
    write_ogg(np.clip(tw, -0.95, 0.95), "amb-typewriter")
    # rain loop 12s (crossfade ends)
    rain = noise(12, 0.5, 24)
    fade = SR
    rain[:fade] = rain[:fade] * np.linspace(0, 1, fade) + rain[-fade:] * np.linspace(1, 0, fade)
    write_ogg(rain[:-fade] * 0.8, "amb-rain")
    # waves loop 12s
    wv = noise(12, 0.6, 300)
    t = np.arange(len(wv)) / SR
    wv = wv * (0.45 + 0.55 * (0.5 + 0.5 * np.sin(2 * np.pi * t / 6)))
    write_ogg(wv, "amb-waves")
    # birds: chirps over soft noise
    bd = noise(10, 0.06, 120)
    for i in range(14):
        st = random.randint(0, SR * 9)
        c = tone(random.choice([2400, 2800, 3200]), 0.35, 0.22, slide=random.choice([-900, 700]))
        bd[st:st + len(c)] += c[:len(bd) - st]
    write_ogg(np.clip(bd, -0.95, 0.95), "amb-birds")
    # music loops: chord pads / pluck arpeggios (original progressions)
    def pad(chords, dur_each=4.0, name="music-calm"):
        out = np.zeros(int(SR * dur_each * len(chords)), dtype=np.float32)
        for i, ch in enumerate(chords):
            t = np.arange(int(SR * dur_each)) / SR
            env = np.minimum(1, t / 1.2) * np.minimum(1, (dur_each - t) / 1.2)
            seg = sum(np.sin(2 * np.pi * f * t) for f in ch) / len(ch) * 0.34 * env
            st = int(i * dur_each * SR); out[st:st + len(seg)] += seg.astype(np.float32)
        write_ogg(np.clip(out, -0.95, 0.95), name)
    pad([[262, 330, 392], [220, 262, 330], [175, 220, 262], [196, 247, 294]], 4, "music-calm")
    pad([[294, 370, 440], [247, 294, 370], [220, 277, 330], [262, 330, 392]], 3.5, "music-focus")
    notes = [523, 587, 659, 784, 659, 587, 523, 440] * 2
    write_ogg(seq(notes, 0.42, 0.32), "music-upbeat")
    notes = [392, 440, 494, 587, 494, 440, 392, 330, 392, 440, 494, 440]
    write_ogg(seq(notes, 0.5, 0.34), "music-oud-style")
    write_ogg(seq([659, 784, 988, 1318, 988, 784], 0.34, 0.3), "music-celebrate")

EXAMPLES = {
"01-hello.py": "# أول برنامج\nname = input('ما اسمك؟ ')\nprint('أهلًا بك يا', name)\n",
"02-multiplication.py": "# جدول الضرب\nn = int(input('اكتب رقمًا: '))\nfor i in range(1, 11):\n    print(n, 'x', i, '=', n * i)\n",
"03-even-odd.py": "# زوجي أم فردي؟\nfor n in range(1, 21):\n    print(n, 'زوجي' if n % 2 == 0 else 'فردي')\n",
"04-sum-average.py": "# مجموع ومتوسط\nmarks = [80, 90, 75, 100, 65]\nprint('المجموع', sum(marks))\nprint('المتوسط', sum(marks) / len(marks))\nprint('الأعلى', max(marks), 'الأدنى', min(marks))\n",
"05-guess.py": "# لعبة تخمين (إدخال مسبق)\nsecret = 7\nguess = int(input('خمّن رقمًا من 1 إلى 10: '))\nif guess == secret:\n    print('أحسنت! 🎉')\nelif guess < secret:\n    print('أكبر من ذلك')\nelse:\n    print('أصغر من ذلك')\n",
"06-stars.py": "# مثلث نجوم\nfor i in range(1, 8):\n    print('*' * i)\n",
"07-fibonacci.py": "# متتالية فيبوناتشي\na, b = 0, 1\nfor i in range(12):\n    print(a)\n    a, b = b, a + b\n",
"08-words.py": "# عدّ الكلمات\ntext = 'البث الصامت جميل والتعلم ممتع'\nwords = text.split()\nprint('عدد الكلمات', len(words))\nfor w in words:\n    print(w, len(w))\n",
"09-chart-data.py": "# بيانات لرسم بياني (انسخ الأرقام إلى منطقة رسم)\ndata = [12, 19, 7, 25, 16, 30]\nfor v in data:\n    print(v, '#' * v)\n",
"10-functions.py": "# دوال\ndef area(w, h):\n    return w * h\n\nfor w, h in [(3, 4), (5, 6), (10, 2)]:\n    print(w, h, area(w, h))\n",
"11-dict.py": "# قاموس درجات\nstudents = {'سارة': 95, 'عمر': 88, 'ليان': 99}\nfor name, mark in students.items():\n    print(name, mark)\n",
"12-classes.py": "# أصناف\nclass Counter:\n    def __init__(self):\n        self.n = 0\n    def inc(self):\n        self.n += 1\n        return self.n\n\nc = Counter()\nprint(c.inc(), c.inc(), c.inc())\n",
"13-math-lib.py": "# مكتبة math المدمجة\nimport math\nfor deg in [0, 30, 45, 60, 90]:\n    print(deg, round(math.sin(math.radians(deg)), 3))\nprint('جذر 144 =', math.sqrt(144))\n",
"14-random-lib.py": "# مكتبة random المدمجة\nimport random\nnames = ['سارة', 'عمر', 'ليان', 'يوسف']\nprint('الفائز:', random.choice(names))\nprint('نرد:', random.randint(1, 6))\n",
"15-statistics-lib.py": "# مكتبة statistics المدمجة\nimport statistics\ndata = [10, 20, 20, 30, 40]\nprint('المتوسط', statistics.mean(data))\nprint('الوسيط', statistics.median(data))\n",
"16-quiz-code.py": "# مسابقة برمجية\nquestions = [('عاصمة اليمن؟', 'صنعاء'), ('2+2؟', '4')]\nscore = 0\nfor q, a in questions:\n    ans = input(q + ' ')\n    if ans == a:\n        score += 10\n        print('صحيح')\n    else:\n        print('الصحيح:', a)\nprint('نقاطك', score)\n",
# Examples 17-20 (expanded MiniPython libraries) live here too, so a
# fresh checkout regenerates all 20 examples, not just 01-16.
"17-json-re.py": r'''# مكتبتا json و re المضمّنتان دون نت
import json
import re

data = {"الاسم": "وليد", "النقاط": [10, 20, 30], "نشط": True}
text = json.dumps(data, ensure_ascii=False, sort_keys=True)
print(text)
back = json.loads(text)
print(back["الاسم"], sum(back["النقاط"]))

message = "تواصل: walid@example.com أو 777123456"
print(re.findall(r"\d+", message))
m = re.search(r"(\w+)@(\w+)", message)
print(m.group(1), m.group(2))
print(re.sub(r"\s+", "-", "بث مباشر اليوم"))
''',
"18-datetime-collections.py": '''# التاريخ والمجموعات: datetime و collections
from datetime import date, timedelta
from collections import Counter, defaultdict, deque

today = date(2026, 12, 24)
print("اليوم:", today.isoformat())
print("بعد أسبوع:", today + timedelta(days=7))

votes = Counter(["أحمر", "أزرق", "أحمر", "أخضر", "أحمر", "أزرق"])
print("الأكثر تصويتًا:", votes.most_common(2))

groups = defaultdict(list)
for name, team in [("سارة", "أ"), ("عمر", "ب"), ("ليان", "أ")]:
    groups[team].append(name)
print(dict(groups))

queue = deque(["الأول", "الثاني"])
queue.append("الثالث")
print(queue.popleft(), list(queue))
''',
"19-fractions-decimal.py": '''# حساب دقيق: fractions و decimal
from fractions import Fraction
from decimal import Decimal

half = Fraction(1, 2)
third = Fraction(1, 3)
print("نصف + ثلث =", half + third)
print("ثلث × 3 =", third * 3)

price = Decimal("19.99")
tax = Decimal("0.15")
print("السعر مع الضريبة:", price * (1 + tax))
print("0.1 + 0.2 بدقة Decimal:", Decimal("0.1") + Decimal("0.2"))
''',
"20-itertools-functools.py": '''# أدوات قوية: itertools و functools و heapq
import itertools
import functools
import heapq

print(list(itertools.combinations(["أ", "ب", "ج"], 2)))
print(list(itertools.accumulate([5, 10, 15, 20])))
print(functools.reduce(lambda a, b: a * b, [1, 2, 3, 4]))

@functools.lru_cache(maxsize=50)
def fib(n):
    return n if n < 2 else fib(n - 1) + fib(n - 2)

print("فيبوناتشي 15:", fib(15))
scores = [70, 95, 88, 100, 60]
print("أعلى 3 نتائج:", heapq.nlargest(3, scores))
''',
}

PHRASES = """# عبارات جاهزة مصنفة — سطر: تصنيف|عبارة
ترحيب|أهلًا وسهلًا بكم في بثّنا الصامت 🌙
ترحيب|نوّرتم البث يا {الاسم}، أهلًا بك
ترحيب|اليوم {اليوم}، والتاريخ {التاريخ}، والساعة {الوقت}
شكر|شكرًا لدعمكم وتفاعلكم الجميل
شكر|شكرًا لكل من شارك وكتب في التعليقات
أسئلة|اكتبوا إجاباتكم في التعليقات
أسئلة|ما رأيكم؟ شاركونا في التعليقات
أسئلة|السؤال التالي بعد لحظات، استعدوا
حدود|نحترم الجميع هنا، التعليقات الطيبة فقط
حدود|هذا البث صامت بصري: أكتب ولا أتكلم
مشاكل|نعود بعد لحظات، شكرًا لصبركم
مشاكل|إن انقطع الصوت فالنص أمامكم دائمًا
ختام|إلى اللقاء في بث قادم بإذن الله
ختام|شكرًا لحضوركم، لا تنسوا المتابعة
تحفيز|كل يوم خطوة صغيرة نحو هدف كبير
تحفيز|تعلّم شيئًا جديدًا اليوم وشاركه معنا
"""

QUESTIONS = """# بنك أسئلة — سطر: سؤال|صحيح|خاطئ|خاطئ|خاطئ
ما عاصمة اليمن؟|صنعاء|عدن|تعز|الحديدة
كم عدد أيام السنة الكبيسة؟|366|365|360|364
ما أكبر كوكب في المجموعة الشمسية؟|المشتري|زحل|الأرض|المريخ
كم يساوي 7 × 8؟|56|54|63|48
ما لغة البرمجة التي نتعلمها هنا؟|Python|Java|C++|Ruby
ما عاصمة السعودية؟|الرياض|جدة|مكة|الدمام
كم عدد ألوان قوس قزح؟|7|6|8|5
ما أسرع حيوان بري؟|الفهد|الأسد|الحصان|الغزال
كم دقيقة في الساعة؟|60|90|100|30
ما أكبر محيط في العالم؟|الهادئ|الأطلسي|الهندي|المتجمد
من كتب كلمة print في بايثون لطباعة نص؟|print()|echo|say|write()
كم يساوي 15 + 27؟|42|41|43|52
ما عاصمة مصر؟|القاهرة|الإسكندرية|الجيزة|الأقصر
كم عدد حروف اللغة العربية؟|28|26|29|30
ما الغاز الذي نتنفسه؟|الأكسجين|الهيدروجين|النيتروجين|ثاني أكسيد الكربون
"""

STICKERS = "❤️\n👏\n⭐\n🎉\n🔥\n🌙\n☀️\n✅\n❌\n❓\n💡\n📚\n🎓\n🏆\n🎁\n👑\n🦁\n🐰\n🚀\n🎨\n✏️\n🔢\n🧮\n💻\n📖\n🕌\n🌹\n🍎\n⚽\n🎵\n"

DICT_AR_EN = """# قاموس مصاحب محدود دون نت — عربي|English
أهلًا وسهلًا بكم|Welcome everyone
شكرًا لدعمكم|Thank you for your support
اكتبوا إجاباتكم في التعليقات|Write your answers in the comments
نعود بعد لحظات|We will be back in a moment
إلى اللقاء|See you soon
ما رأيكم؟|What do you think?
السؤال التالي|Next question
أحسنت|Well done
استعدوا|Get ready
مرحبًا|Hello
شكرًا|Thank you
نعم|Yes
لا|No
اليوم|Today
غدًا|Tomorrow
"""

def libraries():
    for name, code in EXAMPLES.items():
        open(os.path.join(ROOT, "examples", name), "w", encoding="utf-8").write(code)
    for name, text in [("phrases.txt", PHRASES), ("questions.txt", QUESTIONS),
                       ("stickers.txt", STICKERS), ("dictionary-ar-en.txt", DICT_AR_EN)]:
        open(os.path.join(ROOT, "library", name), "w", encoding="utf-8").write(text)
    readme = """# أصول WALIBRA المدمجة
الحزمة الكاملة داخل APK دون نت: 39 خطًا مرخصًا (assets/fonts ورخصها
وجردها في assets/licenses/ASSET-LICENSE-INVENTORY.txt)، 40 خلفية،
12 مؤثرًا بصريًا، 45 صوتًا، 20 مثال Python في examples/ و12 في
bundled/python/، 4 مكتبات نصية في library/، و44 ملف مشاهد/قوالب/
أسئلة/عبارات في bundled/ (112 أصلًا في bundled-manifest.json).
ما عدا الخطوط مولّد برمجيًا داخل المشروع (عمل أصلي بحسب توثيق
المشروع، لا حقوق خارجية مسجلة): tools/generate_assets.py يولّد
12 خلفية مرقمة و17 صوت OGG والأمثلة العشرين والمكتبات الأربع
(يحتاج Pillow وnumpy وffmpeg وقت البناء فقط)،
وtools/generate_bundled_assets.py يولّد 28 خلفية و12 مؤثرًا و28 صوت
WAV وملفات bundled/ وbundled-manifest.json (Pillow وnumpy فقط).
الخطوط الـ39 ثنائيات لا يولّدها أي سكربت: 35 خط OFL مصادرها URL في
fonts-manifest.json، و4 خطوط Typewriter Studio تُنسخ من حزمتها
الأصلية (لا URL مسجلًا في المشروع). التحقق الصارم من الحزمة كلها
(أسماء وأحجام وبصمات الخطوط): python3 tools/verify_assets.py —
يفشل بصوت عالٍ عند أي نقص بدل APK ناقص صامت.
"""
    open(os.path.join(ROOT, "ASSETS-README.md"), "w", encoding="utf-8").write(readme)
    print("examples", len(EXAMPLES), "libraries written")

if __name__ == "__main__":
    if shutil.which("ffmpeg") is None:
        sys.exit("ERROR: ffmpeg not found; the 17 .ogg sounds cannot be "
                 "generated. Install ffmpeg (build-time only) and re-run; "
                 "refusing to produce a silently incomplete pack.")
    for d in ("backgrounds", "sounds", "examples", "library"):
        os.makedirs(os.path.join(ROOT, d), exist_ok=True)
    backgrounds(); sounds(); libraries()
    print("done: 12 backgrounds, 17 ogg sounds, %d examples, 4 libraries"
          % len(EXAMPLES))

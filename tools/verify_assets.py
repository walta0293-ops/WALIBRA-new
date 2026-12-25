#!/usr/bin/env python3
"""Strict offline-asset verification for WALIBRA (stdlib only, no network).

Default mode is the FULL pack: the 39 licensed fonts (exact names, sizes
and SHA-256 from fonts-manifest.json / the local pack), every generated
background/effect/sound/example/library file, the 112-entry bundled
manifest, and the license inventory. Anything missing or different is
listed and the exit code is 1 -- a build must never silently ship an
APK without the font pack or other assets.

  python3 tools/verify_assets.py                  # full pack (default)
  python3 tools/verify_assets.py --generated-only # procedural assets only;
        # for code-test CI jobs that produce NO apk. Prints a loud
        # INCOMPLETE banner; never use it to bless a shippable APK.
  python3 tools/verify_assets.py --apk build/WALIBRA-local.apk
        # additionally check the packaged APK contains the full pack.

The 35 SIL OFL fonts can be re-fetched from the per-font URLs recorded in
assets/fonts-manifest.json and must then match the SHA-256 below. The 4
Typewriter Studio fonts (DejaVuSans, DejaVuSansMono, FreeSerif, FreeMono)
have no download URL recorded in this project; copy them from the original
Typewriter Studio bundle and verify against the same hashes. Everything
else is regenerated procedurally by tools/generate_assets.py (needs
ffmpeg for .ogg) and tools/generate_bundled_assets.py.
"""
import argparse
import hashlib
import json
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")

# SHA-256 of the 39 font files as bundled locally (2026-12-25). A font
# fetched from its fonts-manifest.json source URL is only the same font
# if its hash matches here; a different hash means a different version
# and the manifest/README must be updated deliberately, not silently.
FONT_SHA256 = {
    "Alexandria.ttf": "db8ae03b62d55a65aa4e04307878df8c00d6e5388e4800635cbe0e22b6411b64",
    "Almarai-Regular.ttf": "5b5cad33c8e5922083728d271cdcda91f96ba291f1307eccc4f4ef732dc19622",
    "Amiri-Bold.ttf": "cfccb794268e7d573d857e6d6a67f89cf8a053e8ffd85dfa0c8ec1bb36fc4827",
    "Amiri-Regular.ttf": "ab391c4147d054c48976e98322ad0eefe1427aa0e0502a12a4c75d80a70cfcd7",
    "AmiriQuran.ttf": "e2a47644762d16bdfb6d33e0d8db8c6ff30beae84150ef5a705316bbd829455c",
    "ArefRuqaa-Regular.ttf": "ceb786d83ba92f35e96efcd8623c2858d288e0c543c8761ba35b1020989464f9",
    "BalooBhaijaan2.ttf": "3e9f07fbc796c0ddcb3e6e0aa26f9c86741d9f5b7f5cb72f4ed3c06e55a19336",
    "Blaka-Regular.ttf": "5cd0ff67dcfbc371c6450afffe10f6e7027ffada0c31f436beb8865e57b781a3",
    "Cairo.ttf": "667c987182391c91f4e57a2f455b1794fb5e3ee6ca4ef3383e86bb690fa9c964",
    "Changa.ttf": "7c4f7a14d4b70ac8816ea8df3a0b127aee4c5f5af7239aca2afecc84ddc7f4d3",
    "DejaVuSans.ttf": "ae7b7855e115a5966d8b1b3f80f254ccc117ec86f9965e202ee2940453837280",
    "DejaVuSansMono.ttf": "c805f9436dbc268644c1d9584f01a601a653e028e08fd74b9b949f6cf8304d88",
    "ElMessiri.ttf": "5d58d5259d2accccba39cffe12e1226e88b6afc5150e3605eb2a9c2fe06ccab0",
    "FreeMono.ttf": "9691040d4d89266db211cd9da1094cf1991beaaf5e01cc752bc1dab84d483534",
    "FreeSerif.ttf": "c57bf5de095af4e070c2acb5bce634316409ed4203b5098f4fdadb691dc7b3d2",
    "Gulzar-Regular.ttf": "246337973ac64e8b70fe611405dcf32a395a8885c4497dc45dbc4975d3ac0831",
    "Harmattan-Regular.ttf": "5fbaafc51ad21663729b168afaff5f28d3e3087f1fc736ada32d7cd99674c0e0",
    "IBMPlexSansArabic-Regular.ttf": "6f611412270a132bbac838da9259d4c68569b4175f3b3b8fa3fa36a30b56dab9",
    "Jomhuria-Regular.ttf": "17b4b0453acdaafb940a8be8acccc968713e223e5d03942347f6562ca3b1dec3",
    "Katibeh-Regular.ttf": "334eeadb58eb442734fe7dea87412cbbd8c3fd00294252723aadf19a850cf11f",
    "Kufam.ttf": "f17a89b518c833de289598d0662bb9a07d09cc7d75b7079a15f1305f624bbcda",
    "Lalezar-Regular.ttf": "7b80807bc831f141de0f7dcf6816412bf0c548968d548c5156ca388733390ea9",
    "Lateef-Regular.ttf": "fcbd9e0227a4d7238880defa5fd74c012d69351150709e559a8577446145c2fc",
    "Lemonada.ttf": "84134e9e1da7d593839073157980a4d38296d2be10b61469a8f3169204959ad9",
    "Mada.ttf": "bf4d193ee78cea2fd8bdc9e64e5cb7e8a19ff76ab74f97a9a4a0e80f8f4cefde",
    "Marhey.ttf": "19c30686157ec965797fae8c8feb7bb142b082217227562d1a809c067df447e9",
    "MarkaziText.ttf": "424b7331681160ff2a4b209bfc356ea9564d429a7daea43ee4dc28de8ff4f9fe",
    "Mirza-Regular.ttf": "5b1ac6cb285ca3492e313a53d5252b9784bf7607f2835a2d44cb3cbad0168539",
    "NotoKufiArabic.ttf": "494f6b61469d7a02a2d63f0fc4930bb007388d8cfe551de5eb98354e100889f3",
    "NotoNaskhArabic.ttf": "67b5a525a661b607971fbd3f96a81b89d3a768e74534fca84f18ac97e6fab72f",
    "NotoNastaliqUrdu.ttf": "98a4787f34eb6fde57fb9a1121a8f216301196ab0da98ea110cad581be8abbcd",
    "NotoSansArabic.ttf": "63111b5b2e074dd48cc67692e0a2726d86ee94c1c37fe8598257b7b4e87e869e",
    "Rakkas-Regular.ttf": "54278882e4774c14d50c3b555f127d0fe586366d5b787316ebbcbd8108829e60",
    "ReemKufi.ttf": "33ead1986cd48c138c4d906c9e5a6341877268461f97623409a2014de1cd4aa4",
    "ReemKufiFun.ttf": "d1342cebd08afc04a51bf9a28e5ac6a8299c5716c47df9b7ea27f94653aaa40f",
    "Rubik.ttf": "1b3a7437ba2af80e465e773ed60c5036d1ba6ace492d89046dbcf18fb31e4e88",
    "ScheherazadeNew.ttf": "794bac8dc9e83d1d620bc471ea694f5f31d0965ce8006490a79dfc51a2d283b3",
    "Tajawal-Regular.ttf": "6882892da3e03527d5db2bbab3b48bde6ef2e878a43f522d1a4eebda90010a19",
    "Vibes-Regular.ttf": "297d9c8499e7383ac7675932741625ab12d9bb3abd1c31d2659b385d965a7ab7",
}

# Generated by tools/generate_assets.py (not by generate_bundled_assets.py).
NUMBERED_BACKGROUNDS = [
    "01-navy-stage.jpg", "02-ramadan.jpg", "03-eid-gold.jpg",
    "04-lesson-board.jpg", "05-contest-neon.jpg", "06-islamic-geometry.jpg",
    "07-waves.jpg", "08-sunrise.jpg", "09-paper-quote.jpg",
    "10-dark-code.jpg", "11-purple-bokeh.jpg", "12-break-calm.jpg",
]
OGG_SOUNDS = [
    "alert-soft.ogg", "amb-birds.ogg", "amb-rain.ogg", "amb-typewriter.ogg",
    "amb-waves.ogg", "applause.ogg", "chime.ogg", "countdown-beep.ogg",
    "drum.ogg", "music-calm.ogg", "music-celebrate.ogg", "music-focus.ogg",
    "music-oud-style.ogg", "music-upbeat.ogg", "pop.ogg", "success.ogg",
    "test-tone-880.ogg",
]
EXAMPLES = [
    "01-hello.py", "02-multiplication.py", "03-even-odd.py",
    "04-sum-average.py", "05-guess.py", "06-stars.py", "07-fibonacci.py",
    "08-words.py", "09-chart-data.py", "10-functions.py", "11-dict.py",
    "12-classes.py", "13-math-lib.py", "14-random-lib.py",
    "15-statistics-lib.py", "16-quiz-code.py", "17-json-re.py",
    "18-datetime-collections.py", "19-fractions-decimal.py",
    "20-itertools-functools.py",
]
LIBRARY = ["dictionary-ar-en.txt", "phrases.txt", "questions.txt", "stickers.txt"]
BUNDLED_COUNTS = {"backgrounds": 28, "effects": 12, "sounds": 28,
                  "scenes": 8, "quiz": 6, "phrases": 6, "python": 12,
                  "templates": 12}  # total 112

errors = []
warnings = []


def err(msg):
    errors.append(msg)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def listdir(rel):
    d = os.path.join(ASSETS, rel)
    if not os.path.isdir(d):
        err("missing directory: assets/" + rel)
        return []
    return sorted(os.listdir(d))


def check_exact(rel, expected, label):
    actual = listdir(rel)
    for name in expected:
        if name not in actual:
            err("%s missing: assets/%s/%s" % (label, rel, name))
    for name in actual:
        if name not in expected:
            err("%s unexpected file (update docs/verifier deliberately): "
                "assets/%s/%s" % (label, rel, name))
    return actual


def check_magic(relpath, magics, label):
    p = os.path.join(ASSETS, relpath)
    if not os.path.isfile(p) or os.path.getsize(p) == 0:
        return  # already reported as missing
    with open(p, "rb") as f:
        head = f.read(4)
    if not any(head.startswith(m) for m in magics):
        err("%s has wrong magic bytes: assets/%s (head=%r)" % (label, relpath, head))


def load_json(rel):
    p = os.path.join(ASSETS, rel)
    if not os.path.isfile(p):
        err("missing: assets/" + rel)
        return None
    try:
        with open(p, encoding="utf-8") as f:
            return json.load(f)
    except Exception as e:  # noqa: BLE001 - report, do not crash
        err("unparseable JSON assets/%s: %s" % (rel, e))
        return None


def license_file_for(entry):
    """License text file recorded for a fonts-manifest entry, or None."""
    name = entry.get("file", "")
    if name.startswith("DejaVu"):
        return "DejaVu-LICENSE.txt"
    if name in ("FreeSerif.ttf", "FreeMono.ttf"):
        return None  # full GPL text absent; see inventory/marker file
    source = entry.get("source", "")
    if "/ofl/" in source:
        return source.split("/ofl/", 1)[1].split("/", 1)[0] + "-OFL.txt"
    return None


def check_fonts_and_licenses():
    manifest = load_json("fonts-manifest.json")
    if manifest is None:
        return
    if not isinstance(manifest, list) or len(manifest) != 39:
        err("fonts-manifest.json must list exactly 39 fonts, found %s"
            % (len(manifest) if isinstance(manifest, list) else type(manifest)))
        return
    names = [e.get("file", "") for e in manifest]
    if sorted(names) != sorted(FONT_SHA256):
        err("fonts-manifest.json font set differs from the verified 39: "
            "missing=%s extra=%s"
            % (sorted(set(FONT_SHA256) - set(names)),
               sorted(set(names) - set(FONT_SHA256))))
    check_exact("fonts", sorted(FONT_SHA256), "font")
    licenses = listdir("licenses")
    for entry in manifest:
        name = entry.get("file", "")
        p = os.path.join(ASSETS, "fonts", name)
        if os.path.isfile(p):
            if os.path.getsize(p) != entry.get("bytes"):
                err("font size differs from manifest: %s (%d != %s)"
                    % (name, os.path.getsize(p), entry.get("bytes")))
            digest = sha256(p)
            if digest != FONT_SHA256.get(name):
                err("font SHA-256 mismatch: %s (%s != %s)"
                    % (name, digest, FONT_SHA256.get(name)))
            check_magic("fonts/" + name,
                        [b"\x00\x01\x00\x00", b"OTTO", b"true", b"ttcf"], "font")
        lic = license_file_for(entry)
        if lic is None:
            warnings.append(
                "no full license text in project for %s (%s); marked in "
                "licenses/ASSET-LICENSE-INVENTORY.txt and "
                "licenses/GNU-FREEFONT-LICENSE-TEXT-MISSING.txt"
                % (name, entry.get("license", "?")))
        elif lic not in licenses:
            err("license file missing for %s: assets/licenses/%s" % (name, lic))
    for required in ("ASSET-LICENSE-INVENTORY.txt",
                     "GNU-FREEFONT-LICENSE-TEXT-MISSING.txt",
                     "README-bundled-licenses.txt", "DejaVu-LICENSE.txt"):
        if required not in licenses:
            err("missing: assets/licenses/" + required)
    inv = os.path.join(ASSETS, "licenses", "ASSET-LICENSE-INVENTORY.txt")
    if os.path.isfile(inv):
        with open(inv, encoding="utf-8") as f:
            text = f.read()
        for name in FONT_SHA256:
            if name not in text:
                err("license inventory does not mention font " + name)
    print("fonts=39 licenses=%d" % len(licenses))


def check_generated():
    bundled = load_json("bundled-manifest.json")
    categories = {}
    if isinstance(bundled, dict):
        categories = bundled.get("categories", {})
    manifest_paths = []
    for cat, count in sorted(BUNDLED_COUNTS.items()):
        items = categories.get(cat)
        if not isinstance(items, list) or len(items) != count:
            err("bundled-manifest category %s must have %d entries, found %s"
                % (cat, count, len(items) if isinstance(items, list) else None))
            continue
        for item in items:
            rel = item.get("path", "")
            manifest_paths.append(rel)
            p = os.path.join(ASSETS, rel)
            if not os.path.isfile(p) or os.path.getsize(p) == 0:
                err("bundled asset missing/empty: assets/" + rel)
            elif item.get("bytes") is not None and os.path.getsize(p) != item["bytes"]:
                err("bundled asset size differs from manifest: %s (%d != %s)"
                    % (rel, os.path.getsize(p), item["bytes"]))
    if len(manifest_paths) != 112:
        err("bundled-manifest must list 112 assets, found %d" % len(manifest_paths))

    def names(cat):
        return sorted(os.path.basename(i["path"]) for i in categories.get(cat, []))

    check_exact("backgrounds", sorted(NUMBERED_BACKGROUNDS + names("backgrounds")),
                "background")  # 12 + 28 = 40
    check_exact("effects", names("effects"), "effect")  # 12
    check_exact("sounds", sorted(OGG_SOUNDS + names("sounds")), "sound")  # 17+28=45
    check_exact("examples", EXAMPLES, "example")  # 20
    check_exact("library", LIBRARY, "library")  # 4
    for sub in ("scenes", "templates", "quiz", "phrases", "python"):
        check_exact("bundled/" + sub, names(sub), "bundled/" + sub)
    for name in listdir("backgrounds"):
        check_magic("backgrounds/" + name, [b"\xff\xd8"], "background")
    for name in listdir("effects"):
        check_magic("effects/" + name, [b"\x89PNG"], "effect")
    for name in listdir("sounds"):
        check_magic("sounds/" + name,
                    [b"RIFF"] if name.endswith(".wav") else [b"OggS"], "sound")
    for doc in ("ASSETS-README.md", "BUNDLED-ASSETS-AR.md", "fonts-README.md"):
        if not os.path.isfile(os.path.join(ASSETS, doc)):
            err("missing: assets/" + doc)
    print("generated: backgrounds=40 effects=12 sounds=45 examples=20 "
          "library=4 bundled-manifest=112")


def check_apk(path):
    if not os.path.isfile(path):
        err("APK not found: " + path)
        return
    with zipfile.ZipFile(path) as z:
        entries = {i.filename: i for i in z.infolist()}
        fonts = sorted(n for n in entries
                       if n.startswith("assets/fonts/") and n.endswith(".ttf"))
        if fonts != sorted("assets/fonts/" + n for n in FONT_SHA256):
            err("APK font pack incomplete: %d/39 fonts packaged" % len(fonts))
        for name, digest in FONT_SHA256.items():
            entry = "assets/fonts/" + name
            if entry in entries:
                data = z.read(entry)
                if hashlib.sha256(data).hexdigest() != digest:
                    err("APK font hash mismatch: " + name)
        for prefix, count in (("assets/backgrounds/", 40),
                              ("assets/effects/", 12),
                              ("assets/sounds/", 45),
                              ("assets/examples/", 20),
                              ("assets/library/", 4)):
            found = [n for n in entries if n.startswith(prefix)
                     and not n.endswith("/")]
            if len(found) != count:
                err("APK %s has %d files, expected %d" % (prefix, len(found), count))
        for required in ("assets/bundled-manifest.json",
                         "assets/fonts-manifest.json",
                         "assets/licenses/ASSET-LICENSE-INVENTORY.txt",
                         "classes.dex", "AndroidManifest.xml"):
            if required not in entries:
                err("APK missing entry: " + required)
    print("apk checked: %s (%d bytes)" % (path, os.path.getsize(path)))


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--generated-only", action="store_true",
                    help="procedural assets only; NO apk may be shipped "
                         "from this mode (fonts/licenses not checked)")
    ap.add_argument("--apk", metavar="PATH",
                    help="also verify the full pack inside this APK")
    args = ap.parse_args()

    if not os.path.isdir(ASSETS):
        print("ERROR: assets directory not found: " + ASSETS)
        return 1
    if args.generated_only:
        print("=" * 72)
        print("INCOMPLETE PACK MODE (--generated-only): the 39 fonts and "
              "their licenses are NOT verified. This is only for code "
              "tests that produce NO apk. Do not ship an APK from here.")
        print("=" * 72)
    else:
        check_fonts_and_licenses()
    check_generated()
    if args.apk:
        if args.generated_only:
            err("--apk cannot be combined with --generated-only")
        else:
            check_apk(args.apk)

    total_files = 0
    total_bytes = 0
    for base, _dirs, files in os.walk(ASSETS):
        for name in files:
            total_files += 1
            total_bytes += os.path.getsize(os.path.join(base, name))
    print("assets total: %d files, %d bytes" % (total_files, total_bytes))
    for w in warnings:
        print("WARNING: " + w)
    if errors:
        print("ASSET VERIFICATION FAILED (%d problem(s)):" % len(errors))
        for e in errors:
            print("ERROR: " + e)
        print("Fix: regenerate procedural assets with "
              "tools/generate_assets.py + tools/generate_bundled_assets.py; "
              "restore the 39 fonts (35 OFL URLs in fonts-manifest.json, "
              "4 Typewriter Studio fonts copied from that bundle) and "
              "their license texts. Do not ship an incomplete APK.")
        return 1
    print("ASSET VERIFICATION PASSED (%s)"
          % ("generated-only, INCOMPLETE" if args.generated_only else "full pack"))
    return 0


if __name__ == "__main__":
    sys.exit(main())

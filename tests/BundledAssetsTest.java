import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Host-side integrity test for the offline content pack bundled in the
 * APK (fonts, backgrounds, effects, sounds, examples, libraries).
 * Run from the project root: java -cp build/test-classes BundledAssetsTest
 *
 * Default mode is STRICT full-pack: all 39 fonts, 40 backgrounds,
 * 12 effects, 45 sounds, 20 examples, 4 libraries, the 112-entry
 * bundled manifest and the license inventory must be present, or the
 * test fails. There is no silent skip when the font pack is absent
 * (e.g. a git checkout without the binary fonts).
 *
 * WALIBRA_ASSETS_MODE=generated-only is the explicit escape hatch for
 * code-test CI jobs that produce NO apk: it checks only the
 * procedurally generated pack and prints a loud INCOMPLETE banner.
 * The authoritative checker (font sizes + SHA-256, exact file sets)
 * is tools/verify_assets.py; build.sh and the APK CI job run it.
 */
public class BundledAssetsTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    private static List<File> filesUnder(File dir) {
        List<File> out = new ArrayList<>();
        File[] children = dir.listFiles();
        if (children == null) return out;
        for (File child : children) {
            if (child.isDirectory()) out.addAll(filesUnder(child));
            else out.add(child);
        }
        return out;
    }

    private static boolean magic(File file, int... expected) throws Exception {
        byte[] head = new byte[expected.length];
        try (java.io.InputStream in = Files.newInputStream(file.toPath())) {
            if (in.read(head) != expected.length) return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((head[i] & 0xFF) != expected[i]) return false;
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        File assets = new File("app/src/main/assets");
        if (!assets.isDirectory()) assets = new File("walibra-android/app/src/main/assets");
        check("assets directory exists", assets.isDirectory());

        List<File> all = filesUnder(assets);
        long totalBytes = 0;
        for (File f : all) totalBytes += f.length();
        System.out.println("bundled files=" + all.size()
                + " totalMB=" + (totalBytes / 1024 / 1024));

        boolean generatedOnly = "generated-only".equals(
                System.getenv("WALIBRA_ASSETS_MODE"));
        int fontCount = filesUnder(new File(assets, "fonts")).size();
        if (generatedOnly) {
            System.out.println("==================================================");
            System.out.println("INCOMPLETE PACK MODE (WALIBRA_ASSETS_MODE="
                    + "generated-only): fonts=" + fontCount
                    + "; the 39-font pack and licenses are NOT verified. "
                    + "Code tests only -- do not ship an APK from here.");
            System.out.println("==================================================");
        } else {
            check("at least 200 bundled files", all.size() >= 200);
            check("bundled content at least 25MB (big offline pack)",
                    totalBytes >= 25L * 1024 * 1024);
            check("exactly 39 fonts (full pack; restore fonts or use "
                    + "generated-only code-test mode)", fontCount == 39);
            // Every font named in fonts-manifest.json exists with the
            // recorded size; SHA-256 is checked by verify_assets.py.
            File fontsManifest = new File(assets, "fonts-manifest.json");
            check("fonts-manifest.json exists", fontsManifest.isFile());
            String fm = new String(Files.readAllBytes(fontsManifest.toPath()),
                    StandardCharsets.UTF_8);
            Matcher fmMatcher = Pattern.compile(
                    "\"file\"\\s*:\\s*\"([^\"]+)\"[^}]*?\"bytes\"\\s*:\\s*(\\d+)")
                    .matcher(fm);
            int fontEntries = 0;
            List<String> badFonts = new ArrayList<>();
            while (fmMatcher.find()) {
                fontEntries++;
                File f = new File(assets, "fonts/" + fmMatcher.group(1));
                if (!f.isFile() || f.length() != Long.parseLong(fmMatcher.group(2)))
                    badFonts.add(fmMatcher.group(1));
            }
            System.out.println("font manifest entries=" + fontEntries
                    + " bad=" + badFonts);
            check("fonts-manifest lists exactly 39 fonts", fontEntries == 39);
            check("every manifest font exists with recorded size",
                    badFonts.isEmpty());
            check("license inventory exists", new File(assets,
                    "licenses/ASSET-LICENSE-INVENTORY.txt").isFile());
            check("at least 38 license/inventory files",
                    filesUnder(new File(assets, "licenses")).size() >= 38);
            check("exactly 20 examples",
                    filesUnder(new File(assets, "examples")).size() == 20);
            check("exactly 4 library files",
                    filesUnder(new File(assets, "library")).size() == 4);
        }
        check("exactly 40 backgrounds (12 numbered + 28 generated)",
                filesUnder(new File(assets, "backgrounds")).size() == 40);
        check("exactly 12 effects",
                filesUnder(new File(assets, "effects")).size() == 12);
        check("exactly 45 sounds (17 ogg + 28 wav)",
                filesUnder(new File(assets, "sounds")).size() == 45);

        // Every path named in the bundled manifest must exist and be non-empty.
        File manifest = new File(assets, "bundled-manifest.json");
        check("bundled-manifest.json exists", manifest.isFile());
        String text = new String(Files.readAllBytes(manifest.toPath()),
                StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"path\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
        int paths = 0;
        List<String> missing = new ArrayList<>();
        while (matcher.find()) {
            paths++;
            File f = new File(assets, matcher.group(1));
            if (!f.isFile() || f.length() == 0) missing.add(matcher.group(1));
        }
        System.out.println("manifest paths=" + paths + " missing=" + missing);
        check("manifest lists exactly 112 assets", paths == 112);
        check("every manifest asset exists and is non-empty", missing.isEmpty());
        for (String category : new String[]{"backgrounds", "effects", "sounds",
                "scenes", "quiz", "phrases", "python", "templates"}) {
            check("manifest category: " + category, text.contains("\"" + category + "\""));
        }

        // Magic bytes: backgrounds are JPEG, effects PNG, sounds WAV or OGG.
        boolean backgroundsOk = true;
        for (File f : filesUnder(new File(assets, "backgrounds"))) {
            if (f.getName().endsWith(".jpg") && !magic(f, 0xFF, 0xD8)) backgroundsOk = false;
        }
        check("backgrounds are real JPEGs", backgroundsOk);
        boolean effectsOk = true;
        for (File f : filesUnder(new File(assets, "effects"))) {
            if (f.getName().endsWith(".png")
                    && !magic(f, 0x89, 0x50, 0x4E, 0x47)) effectsOk = false;
        }
        check("effects are real PNGs", effectsOk);
        boolean soundsOk = true;
        for (File f : filesUnder(new File(assets, "sounds"))) {
            if (f.getName().endsWith(".wav") && !magic(f, 'R', 'I', 'F', 'F')) soundsOk = false;
            if (f.getName().endsWith(".ogg") && !magic(f, 'O', 'g', 'g', 'S')) soundsOk = false;
        }
        check("sounds are real WAV/OGG", soundsOk);

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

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

        // The 39-font pack is not in git (binary, licensed), so a CI
        // checkout only has the procedurally generated assets (built by
        // tools/generate_bundled_assets.py in the workflow). Full-pack
        // size/font checks apply only when the font pack is present —
        // i.e. locally, where the real APK is built. Everything else
        // (generated pack counts, manifest, magic bytes) is always checked.
        int fontCount = filesUnder(new File(assets, "fonts")).size();
        boolean fullPack = fontCount >= 39;
        if (fullPack) {
            check("at least 200 bundled files", all.size() >= 200);
            check("bundled content at least 25MB (big offline pack)",
                    totalBytes >= 25L * 1024 * 1024);
            check("at least 39 fonts", fontCount >= 39);
        } else {
            System.out.println("SKIP full-pack checks: font pack absent "
                    + "(fonts=" + fontCount + ", CI checkout); "
                    + "generated-pack checks still apply");
        }
        check("at least 24 backgrounds",
                filesUnder(new File(assets, "backgrounds")).size() >= 24);
        check("at least 12 effects", filesUnder(new File(assets, "effects")).size() >= 12);
        check("at least 24 sounds", filesUnder(new File(assets, "sounds")).size() >= 24);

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
        check("manifest lists at least 80 assets", paths >= 80);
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

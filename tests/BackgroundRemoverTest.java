import com.walibra.local.BackgroundRemover;
import com.walibra.local.BackgroundRemover.Options;
import com.walibra.local.BackgroundRemover.Result;
import com.walibra.local.BackgroundRemover.Strength;

import java.util.Arrays;
import java.util.Random;

/**
 * اختبارات JVM لمزيل الخلفية. التشغيل:
 *   javac -encoding UTF-8 -d /tmp/bg-test \
 *     app/src/main/java/com/walibra/local/BackgroundRemover.java \
 *     tests/BackgroundRemoverTest.java
 *   java -cp /tmp/bg-test BackgroundRemoverTest
 * تطبع pass/fail لكل فحص وتخرج بكود غير صفري عند أي فشل.
 */
public class BackgroundRemoverTest {
    private static int passed = 0;
    private static int failed = 0;

    private static final int WHITE = 0xFFFFFFFF;
    private static final int BLACK = 0xFF000000;
    private static final int RED = 0xFFFF0000;
    private static final int GRAY_AA = 0xFF808080;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name);
        }
    }

    private static void checkThrows(String name, Runnable action) {
        boolean threw = false;
        try {
            action.run();
        } catch (RuntimeException e) {
            threw = true;
        }
        check(name, threw);
    }

    private static boolean fitsQuietly(int w, int h) {
        try { BackgroundRemover.validateDimensions(w, h); return true; }
        catch (RuntimeException e) { return false; }
    }

    private static int[] filled(int w, int h, int color) {
        int[] img = new int[w * h];
        Arrays.fill(img, color);
        return img;
    }

    private static void rect(int[] img, int w, int x0, int y0, int x1, int y1, int color) {
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) img[y * w + x] = color;
        }
    }

    private static int alphaAt(Result r, int x, int y) {
        return r.getPixels()[y * r.getWidth() + x] >>> 24;
    }

    private static int rgbAt(Result r, int x, int y) {
        return r.getPixels()[y * r.getWidth() + x] & 0x00FFFFFF;
    }

    public static void main(String[] args) {
        // --- خلفية موحدة ---
        int w = 50, h = 40;
        int[] uniform = filled(w, h, WHITE);
        rect(uniform, w, 15, 15, 34, 24, RED); // جسم 20x10
        int[] uniformCopy = uniform.clone();
        Result r1 = BackgroundRemover.removeBackground(uniform, w, h);
        check("uniform: background detected", r1.isBackgroundDetected());
        check("uniform: corners and edges transparent",
                alphaAt(r1, 0, 0) == 0 && alphaAt(r1, w - 1, h - 1) == 0
                        && alphaAt(r1, 25, 0) == 0 && alphaAt(r1, 0, 20) == 0);
        check("uniform: subject center opaque and exact red",
                alphaAt(r1, 25, 20) == 255 && rgbAt(r1, 25, 20) == 0xFF0000);
        check("uniform: dimensions preserved",
                r1.getWidth() == w && r1.getHeight() == h
                        && r1.getPixels().length == w * h);
        check("uniform: transparent ratio ~0.9",
                r1.getTransparentRatio() > 0.85 && r1.getTransparentRatio() < 0.92);
        check("uniform: ratios sum to 1",
                Math.abs(r1.getTransparentRatio() + r1.getSemiTransparentRatio()
                        + r1.getOpaqueRatio() - 1.0) < 1e-9);
        check("uniform: removed ratio matches transparent ratio",
                Math.abs(r1.getRemovedRatio() - r1.getTransparentRatio()) < 1e-9);
        check("input array not mutated", Arrays.equals(uniform, uniformCopy));

        // --- خلفية متدرجة (عمودية فاتح إلى غامق) ---
        int gw = 80, gh = 80;
        int[] gradient = new int[gw * gh];
        for (int y = 0; y < gh; y++) {
            double t = (double) y / (gh - 1);
            int rr = (int) Math.round(180 + (30 - 180) * t);
            int gg = (int) Math.round(210 + (60 - 210) * t);
            int bb = (int) Math.round(255 + (140 - 255) * t);
            int color = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            for (int x = 0; x < gw; x++) gradient[y * gw + x] = color;
        }
        rect(gradient, gw, 30, 30, 49, 49, 0xFF00B400); // جسم أخضر
        Result r2 = BackgroundRemover.removeBackground(gradient, gw, gh);
        check("gradient: background detected", r2.isBackgroundDetected());
        check("gradient: all four corners transparent",
                alphaAt(r2, 0, 0) == 0 && alphaAt(r2, gw - 1, 0) == 0
                        && alphaAt(r2, 0, gh - 1) == 0 && alphaAt(r2, gw - 1, gh - 1) == 0);
        check("gradient: mid-gradient sides transparent (top/middle/bottom)",
                alphaAt(r2, 5, 5) == 0 && alphaAt(r2, 5, 40) == 0
                        && alphaAt(r2, gw - 5, 40) == 0 && alphaAt(r2, 5, gh - 5) == 0);
        check("gradient: subject center opaque green",
                alphaAt(r2, 40, 40) == 255 && rgbAt(r2, 40, 40) == 0x00B400);
        check("gradient: border reported smooth", r2.getBorderSmoothFraction() > 0.9);

        // --- جسم داخلي بلون الخلفية يبقى (غير متصل بالحواف) ---
        int iw = 80, ih = 80;
        int[] interior = filled(iw, ih, WHITE);
        rect(interior, iw, 20, 20, 59, 59, RED);   // حلقة/إطار أحمر سميك
        rect(interior, iw, 32, 32, 47, 47, WHITE); // داخل أبيض بلون الخلفية
        Result r3 = BackgroundRemover.removeBackground(interior, iw, ih);
        check("interior: outside background transparent",
                alphaAt(r3, 0, 0) == 0 && alphaAt(r3, 10, 40) == 0);
        check("interior: white interior stays opaque white",
                alphaAt(r3, 40, 40) == 255 && rgbAt(r3, 40, 40) == 0xFFFFFF);
        check("interior: red ring stays opaque",
                alphaAt(r3, 26, 40) == 255 && rgbAt(r3, 26, 40) == 0xFF0000);

        // --- حواف ناعمة: بكسل AA رمادي بين أبيض وأسود ---
        int aw = 60, ah = 60;
        int[] aa = filled(aw, ah, WHITE);
        rect(aa, aw, 19, 19, 40, 40, GRAY_AA);  // حلقة AA
        rect(aa, aw, 20, 20, 39, 39, BLACK);    // جسم أسود
        Result r4 = BackgroundRemover.removeBackground(aa, aw, ah);
        int aaAlpha = alphaAt(r4, 19, 30);
        check("soft edge: AA pixel semi-transparent", aaAlpha > 20 && aaAlpha < 220);
        check("soft edge: AA alpha near half (unmixing)",
                aaAlpha > 90 && aaAlpha < 170);
        check("soft edge: halo removed, AA rgb decontaminated toward black",
                (rgbAt(r4, 19, 30) & 0xFF) < 80);
        check("soft edge: subject interior opaque, background transparent",
                alphaAt(r4, 30, 30) == 255 && alphaAt(r4, 5, 30) == 0);
        check("soft edge: some semi-transparent pixels reported",
                r4.getSemiTransparentRatio() > 0);

        // إيقاف إزالة الهالة: يبقى الرمادي وألفا feather فقط.
        Result r4b = BackgroundRemover.removeBackground(aa, aw, ah,
                new Options(Strength.BALANCED, 1, false));
        check("decontaminate off: AA rgb stays gray",
                (rgbAt(r4b, 19, 30) & 0xFF) > 100);
        check("decontaminate off: AA alpha higher than with unmixing",
                alphaAt(r4b, 19, 30) > aaAlpha);

        // feather=0 مع إزالة هالة: ألفا فكّ المزج وحدها.
        Result r4c = BackgroundRemover.removeBackground(aa, aw, ah,
                new Options(Strength.BALANCED, 0, true));
        check("feather 0 + decontaminate: AA still semi and dark",
                alphaAt(r4c, 19, 30) > 90 && alphaAt(r4c, 19, 30) < 170
                        && (rgbAt(r4c, 19, 30) & 0xFF) < 80);

        // --- تنعيم feather على حافة حادة ---
        int[] sharp = filled(aw, ah, WHITE);
        rect(sharp, aw, 20, 20, 39, 39, BLACK);
        Result r5 = BackgroundRemover.removeBackground(sharp, aw, ah,
                new Options(Strength.BALANCED, 2, true));
        int edge1 = alphaAt(r5, 20, 30);
        int edge2 = alphaAt(r5, 21, 30);
        int edge3 = alphaAt(r5, 22, 30);
        check("feather 2: edge pixels semi-transparent",
                edge1 > 0 && edge1 < 255 && edge2 > 0 && edge2 < 255);
        check("feather 2: alpha increases inward to opaque",
                edge1 < edge2 && edge2 < edge3 && edge3 == 255);
        Result r5b = BackgroundRemover.removeBackground(sharp, aw, ah,
                new Options(Strength.BALANCED, 0, false));
        check("feather 0 + no decontaminate: hard edge stays opaque",
                alphaAt(r5b, 20, 30) == 255 && alphaAt(r5b, 19, 30) == 0);

        // --- صورة بلا خلفية واضحة لا تُدمَّر ---
        int nw = 64, nh = 64;
        int[] noise = new int[nw * nh];
        Random random = new Random(42L);
        for (int i = 0; i < noise.length; i++) {
            noise[i] = 0xFF000000 | random.nextInt(0x1000000);
        }
        Result r6 = BackgroundRemover.removeBackground(noise, nw, nh);
        check("no clear background (noise): not detected",
                !r6.isBackgroundDetected());
        check("no clear background (noise): pixels unchanged",
                Arrays.equals(r6.getPixels(), noise));
        check("no clear background (noise): removed ratio 0",
                r6.getRemovedRatio() == 0.0 && r6.getTransparentRatio() == 0.0);

        int[] checker = new int[nw * nh];
        for (int y = 0; y < nh; y++) {
            for (int x = 0; x < nw; x++) {
                checker[y * nw + x] = ((x + y) % 2 == 0) ? BLACK : WHITE;
            }
        }
        Result r6b = BackgroundRemover.removeBackground(checker, nw, nh);
        check("no clear background (checkerboard): unchanged",
                !r6b.isBackgroundDetected() && Arrays.equals(r6b.getPixels(), checker));

        int[] solid = filled(40, 40, RED);
        Result r6c = BackgroundRemover.removeBackground(solid, 40, 40);
        check("solid color image: not destroyed",
                !r6c.isBackgroundDetected() && Arrays.equals(r6c.getPixels(), solid));

        // --- قوة الإزالة: جسم قريب اللون من الخلفية ---
        int sw = 60, sh = 60;
        int[] similar = filled(sw, sh, 0xFFF0F0F0);       // خلفية 240
        rect(similar, sw, 20, 20, 39, 39, 0xFFD7D7D7);   // جسم 215
        rect(similar, sw, 27, 27, 32, 32, BLACK);         // نواة مميزة تبقى دائمًا
        Result gentle = BackgroundRemover.removeBackground(
                similar, sw, sh, Strength.GENTLE);
        Result aggressive = BackgroundRemover.removeBackground(
                similar, sw, sh, Strength.AGGRESSIVE);
        check("gentle: similar-color subject preserved",
                alphaAt(gentle, 24, 30) == 255);
        check("aggressive: similar-color subject eaten (documented risk)",
                alphaAt(aggressive, 24, 30) == 0);
        check("distinct core preserved at both strengths",
                alphaAt(gentle, 30, 30) == 255 && alphaAt(aggressive, 30, 30) == 255);
        check("aggressive removes more than gentle",
                aggressive.getRemovedRatio() > gentle.getRemovedRatio());

        // --- خلفية شفافة أصلًا ---
        int[] transparentBg = filled(40, 40, 0x00000000);
        rect(transparentBg, 40, 10, 10, 29, 29, RED);
        Result r7 = BackgroundRemover.removeBackground(transparentBg, 40, 40);
        check("already transparent background: subject kept, corners clear",
                alphaAt(r7, 20, 20) == 255 && alphaAt(r7, 0, 0) == 0);

        // --- خيارات وحدود أمان ---
        check("options defaults: balanced, auto feather resolves to 1, decontaminate on",
                Options.defaults().getStrength() == Strength.BALANCED
                        && Options.defaults().getFeatherRadius() == -1
                        && Options.defaults().getEffectiveFeatherRadius() == 1
                        && Options.defaults().isDecontaminate());
        check("aggressive auto feather is 2",
                Options.of(Strength.AGGRESSIVE).getEffectiveFeatherRadius() == 2);
        check("null options treated as defaults",
                BackgroundRemover.removeBackground(uniform, w, h, (Options) null)
                        .isBackgroundDetected());
        checkThrows("reject null pixels",
                () -> BackgroundRemover.removeBackground(null, 4, 4));
        checkThrows("reject non-positive dimensions",
                () -> BackgroundRemover.removeBackground(new int[0], 0, 4));
        checkThrows("reject length mismatch",
                () -> BackgroundRemover.removeBackground(new int[10], 4, 4));
        checkThrows("reject dimension over limit",
                () -> BackgroundRemover.removeBackground(
                        new int[BackgroundRemover.MAX_DIMENSION + 1],
                        BackgroundRemover.MAX_DIMENSION + 1, 1));
        checkThrows("reject pixel count over limit before length check",
                () -> BackgroundRemover.removeBackground(new int[4], 2048, 2049));
        checkThrows("reject feather radius too large",
                () -> new Options(Strength.BALANCED,
                        BackgroundRemover.MAX_FEATHER_RADIUS + 1, true));
        checkThrows("reject feather radius below -1",
                () -> new Options(Strength.BALANCED, -2, true));
        check("tiny image safely unchanged",
                !BackgroundRemover.removeBackground(new int[]{RED, WHITE}, 2, 1)
                        .isBackgroundDetected());
        check("peak bytes estimate positive and grows with size",
                BackgroundRemover.estimatePeakBytes(100, 100) > 0
                        && BackgroundRemover.estimatePeakBytes(200, 200)
                                > BackgroundRemover.estimatePeakBytes(100, 100));
        // --- بند 18: حدود ذاكرة حقيقية قبل التخصيص ---
        check("peak estimate saturates, never overflows negative",
                BackgroundRemover.estimatePeakBytes(Integer.MAX_VALUE, Integer.MAX_VALUE)
                        == Long.MAX_VALUE);
        check("fitsLimits accepts max pixels, rejects beyond",
                BackgroundRemover.fitsLimits(2048, 2048)
                        && !BackgroundRemover.fitsLimits(2049, 2048)
                        && !BackgroundRemover.fitsLimits(
                                BackgroundRemover.MAX_DIMENSION + 1, 1)
                        && !BackgroundRemover.fitsLimits(0, 100)
                        && !BackgroundRemover.fitsLimits(Integer.MAX_VALUE, 2));
        check("peak at max pixels within peak cap",
                BackgroundRemover.estimatePeakBytes(2048, 2048)
                        <= BackgroundRemover.MAX_PEAK_BYTES);
        checkThrows("validateDimensions rejects oversized before allocation",
                () -> BackgroundRemover.validateDimensions(4096, 4096));
        checkThrows("validateDimensions rejects crafted huge dims",
                () -> BackgroundRemover.validateDimensions(
                        Integer.MAX_VALUE, Integer.MAX_VALUE));
        check("validateDimensions accepts ordinary photo size",
                fitsQuietly(1920, 1080));

        System.out.println("---");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("FAIL");
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED");
    }
}

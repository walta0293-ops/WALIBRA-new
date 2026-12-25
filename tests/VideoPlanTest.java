import com.walibra.local.VideoPlan;

/** Host-side tests for the pure video-compression planner. Run: see README-AR.md. */
public class VideoPlanTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    private static VideoPlan.SourceInfo src(int w, int h, long durMs, long size,
                                            int vBps, int fps, int aBps,
                                            boolean audio, int rot, String mime) {
        return new VideoPlan.SourceInfo(w, h, durMs, size, vBps, fps, aBps, audio, rot, mime);
    }

    private static boolean evenDims(VideoPlan p) {
        return p.width % 2 == 0 && p.height % 2 == 0
                && p.width >= VideoPlan.MIN_DIMENSION && p.height >= VideoPlan.MIN_DIMENSION;
    }

    private static boolean aspectKept(VideoPlan p, int srcW, int srcH) {
        double srcRatio = (double) srcW / srcH;
        double outRatio = (double) p.width / p.height;
        return Math.abs(outRatio - srcRatio) / srcRatio < 0.02;
    }

    private static boolean throwsIae(Runnable r) {
        try { r.run(); return false; }
        catch (IllegalArgumentException e) { return true; }
    }

    public static void main(String[] args) {
        long mb = 1024L * 1024;
        // 1080p30, 60s, ~90MB, 12Mbps video + 128kbps audio, H.264.
        VideoPlan.SourceInfo hd = src(1920, 1080, 60_000, 90 * mb, 12_000_000, 30,
                128_000, true, 0, "video/avc");

        // --- quality presets on 1080p ---
        VideoPlan light = VideoPlan.forQuality(hd, VideoPlan.Quality.LIGHT);
        check("light caps long side at 854", Math.max(light.width, light.height) <= 854);
        check("light dims even", evenDims(light));
        check("light keeps aspect", aspectKept(light, 1920, 1080));
        check("light fps <= 24", light.frameRate <= 24);
        check("light bitrate modest", light.videoBitrateBps >= 300_000
                && light.videoBitrateBps <= 1_500_000);
        check("light needs compression", light.needsCompression);

        VideoPlan medium = VideoPlan.forQuality(hd, VideoPlan.Quality.MEDIUM);
        check("medium is 1280x720", medium.width == 1280 && medium.height == 720);
        check("medium fps 30", medium.frameRate == 30);
        check("medium bitrate ~2.8Mbps", medium.videoBitrateBps > 2_000_000
                && medium.videoBitrateBps < 3_500_000);

        VideoPlan high = VideoPlan.forQuality(hd, VideoPlan.Quality.HIGH);
        check("high keeps 1920x1080", high.width == 1920 && high.height == 1080);
        check("high bitrate below source 12Mbps", high.videoBitrateBps < 12_000_000);
        check("high needs compression (bitrate)", high.needsCompression);
        check("quality ladder bitrates ordered",
                light.videoBitrateBps < medium.videoBitrateBps
                        && medium.videoBitrateBps < high.videoBitrateBps);
        check("estimated size shrinks with quality",
                light.estimatedSizeBytes < medium.estimatedSizeBytes
                        && medium.estimatedSizeBytes < high.estimatedSizeBytes
                        && high.estimatedSizeBytes < hd.sizeBytes);

        // --- portrait phone video ---
        VideoPlan.SourceInfo portrait = src(1080, 1920, 30_000, 40 * mb, 10_000_000, 30,
                128_000, true, 0, "video/avc");
        VideoPlan pMedium = VideoPlan.forQuality(portrait, VideoPlan.Quality.MEDIUM);
        check("portrait medium is 720x1280", pMedium.width == 720 && pMedium.height == 1280);
        check("portrait aspect kept", aspectKept(pMedium, 1080, 1920));

        // Stored landscape + rotation hint: coded dims stay landscape, rotation carried.
        VideoPlan.SourceInfo rotated = src(1920, 1080, 30_000, 40 * mb, 10_000_000, 30,
                128_000, true, 90, "video/avc");
        VideoPlan rPlan = VideoPlan.forQuality(rotated, VideoPlan.Quality.MEDIUM);
        check("rotation carried in plan", rPlan.rotationDegrees == 90);
        check("coded dims stay landscape", rPlan.width == 1280 && rPlan.height == 720);
        check("rotation normalized", src(640, 360, 1000, 0, 0, 0, 0, false, -90, null)
                .rotationDegrees == 270);

        // --- never upscale; already-small video needs nothing ---
        VideoPlan.SourceInfo small = src(640, 360, 60_000, 6 * mb, 700_000, 30,
                96_000, true, 0, "video/avc");
        VideoPlan smallHigh = VideoPlan.forQuality(small, VideoPlan.Quality.HIGH);
        check("no upscale", smallHigh.width == 640 && smallHigh.height == 360);
        check("small avc needs no compression", !smallHigh.needsCompression);
        check("force reencode flips decision", smallHigh.withForceReencode().needsCompression);
        check("bitrate never above source", smallHigh.videoBitrateBps <= 700_000);

        // Same small video but HEVC: re-encode for H.264 compatibility.
        VideoPlan.SourceInfo hevc = src(640, 360, 60_000, 6 * mb, 700_000, 30,
                96_000, true, 0, "video/hevc");
        check("hevc needs compression for compatibility",
                VideoPlan.forQuality(hevc, VideoPlan.Quality.HIGH).needsCompression);

        // --- odd source dimensions become even, aspect roughly kept ---
        VideoPlan.SourceInfo odd = src(853, 479, 10_000, 5 * mb, 3_000_000, 25,
                0, false, 0, "video/avc");
        VideoPlan oddPlan = VideoPlan.forQuality(odd, VideoPlan.Quality.HIGH);
        check("odd dims made even", evenDims(oddPlan));
        check("odd dims not enlarged", oddPlan.width <= 853 && oddPlan.height <= 479);
        check("odd aspect kept", aspectKept(oddPlan, 853, 479));

        // --- 4K and 60fps are capped to H.264-safe limits ---
        VideoPlan.SourceInfo uhd = src(3840, 2160, 60_000, 400 * mb, 45_000_000, 60,
                192_000, true, 0, "video/hevc");
        VideoPlan uhdHigh = VideoPlan.forQuality(uhd, VideoPlan.Quality.HIGH);
        check("4k long side capped at 1920", Math.max(uhdHigh.width, uhdHigh.height) <= 1920);
        check("4k pixels within H.264 cap",
                (long) uhdHigh.width * uhdHigh.height <= VideoPlan.MAX_PIXELS);
        check("60fps capped at 30 for high", uhdHigh.frameRate == 30);
        check("bitrate within H.264 cap",
                uhdHigh.videoBitrateBps <= VideoPlan.MAX_VIDEO_BITRATE_BPS);
        check("4k needs compression", uhdHigh.needsCompression);

        // Low source fps is preserved, not raised.
        VideoPlan.SourceInfo slow = src(1280, 720, 10_000, 8 * mb, 4_000_000, 15,
                0, false, 0, "video/avc");
        check("15fps source stays 15fps",
                VideoPlan.forQuality(slow, VideoPlan.Quality.MEDIUM).frameRate == 15);

        // --- target-size planning ---
        VideoPlan to10 = VideoPlan.forTargetSize(hd, 10 * mb);
        check("target 10MB estimate near target",
                to10.estimatedSizeBytes <= 10 * mb * 1.05
                        && to10.estimatedSizeBytes >= 10 * mb * 0.7);
        check("target 10MB reachable", to10.targetReachable);
        check("target 10MB needs compression", to10.needsCompression);
        check("target dims even and not upscaled", evenDims(to10) && to10.width <= 1920);

        VideoPlan to2 = VideoPlan.forTargetSize(hd, 2 * mb);
        check("target 2MB estimate near target",
                to2.estimatedSizeBytes <= 2 * mb * 1.05);
        check("tighter target => smaller dims or fewer fps",
                Math.max(to2.width, to2.height) < Math.max(to10.width, to10.height)
                        || to2.frameRate < to10.frameRate);
        check("tighter target => lower bitrate", to2.videoBitrateBps < to10.videoBitrateBps);

        // Generous target: plan must not inflate beyond useful/source bitrate.
        VideoPlan to500 = VideoPlan.forTargetSize(hd, 500 * mb);
        check("generous target keeps source dims", to500.width == 1920 && to500.height == 1080);
        check("generous target does not inflate bitrate",
                to500.videoBitrateBps <= 12_000_000);
        check("already fits target => no compression needed", !to500.needsCompression);

        // Audio share is reserved: same target, heavier audio => lower video bitrate.
        VideoPlan.SourceInfo loudAudio = src(1920, 1080, 60_000, 90 * mb, 12_000_000, 30,
                320_000, true, 0, "video/avc");
        VideoPlan.SourceInfo noAudio = src(1920, 1080, 60_000, 90 * mb, 12_000_000, 30,
                0, false, 0, "video/avc");
        check("audio reserved from budget",
                VideoPlan.forTargetSize(loudAudio, 10 * mb).videoBitrateBps
                        < VideoPlan.forTargetSize(noAudio, 10 * mb).videoBitrateBps);

        // Absurdly small target is flagged unreachable instead of lying.
        VideoPlan tiny = VideoPlan.forTargetSize(hd, 100 * 1024);
        check("tiny target flagged unreachable", !tiny.targetReachable);
        check("tiny target bitrate at floor",
                tiny.videoBitrateBps == VideoPlan.MIN_VIDEO_BITRATE_BPS);
        check("tiny target still even dims", evenDims(tiny));

        // --- needsCompression / estimate helpers ---
        check("needsCompression true when over target",
                VideoPlan.needsCompression(hd, 10 * mb));
        check("needsCompression false when under target",
                !VideoPlan.needsCompression(small, 10 * mb));
        check("needsCompression true for hevc under target",
                VideoPlan.needsCompression(hevc, 10 * mb));
        long est = VideoPlan.estimateSizeBytes(60_000, 1_000_000, 128_000);
        // (1_128_000 bps * 60s / 8) * 1.02 = 8_629_200 bytes.
        check("estimate math exact", est == 8_629_200L);
        check("estimate zero without duration",
                VideoPlan.estimateSizeBytes(0, 1_000_000, 128_000) == 0);

        // Unknown duration: quality planning still works, estimate is 0.
        VideoPlan.SourceInfo noDur = new VideoPlan.SourceInfo(1280, 720, 0, 0);
        VideoPlan noDurPlan = VideoPlan.forQuality(noDur, VideoPlan.Quality.MEDIUM);
        check("quality plan without duration", noDurPlan.width == 1280
                && noDurPlan.estimatedSizeBytes == 0);
        boolean threw = false;
        try {
            VideoPlan.forTargetSize(noDur, 10 * mb);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("target plan without duration rejected", threw);

        // --- invalid input rejected ---
        threw = false;
        try {
            new VideoPlan.SourceInfo(0, 720, 1000, 0);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("zero width rejected", threw);
        threw = false;
        try {
            VideoPlan.forTargetSize(hd, 0);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("zero target rejected", threw);
        threw = false;
        try {
            VideoPlan.forQuality(hd, null);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("null quality rejected", threw);

        // --- Arabic description for the UI ---
        String desc = medium.describeArabic();
        check("arabic description mentions dims and quality",
                desc.contains("1280×720") && desc.contains("متوسطة"));
        check("arabic description notes no need when small",
                smallHigh.describeArabic().contains("لا حاجة للضغط"));
        check("byte formatting arabic units",
                VideoPlan.formatBytesArabic(10 * mb).contains("ميغابايت"));

        // scaleToLongSide direct checks.
        int[] scaled = VideoPlan.scaleToLongSide(1920, 1080, 854);
        check("scale 1080p to 854 long side", scaled[0] == 854 && scaled[1] == 480);
        int[] unscaled = VideoPlan.scaleToLongSide(320, 240, 1920);
        check("scale never upscales", unscaled[0] == 320 && unscaled[1] == 240);

        // --- بند 18: حدود صلبة لمدخلات مصطنعة ---
        check("oversized source dimension rejected", throwsIae(
                () -> src(VideoPlan.MAX_SOURCE_DIMENSION + 1, 100, 1000, 0, 0, 30, 0, false, 0, null)));
        check("oversized source pixels rejected", throwsIae(
                () -> src(7680, 4321, 1000, 0, 0, 30, 0, false, 0, null)));
        check("oversized duration rejected", throwsIae(
                () -> src(640, 480, VideoPlan.MAX_DURATION_MS + 1, 0, 0, 30, 0, false, 0, null)));
        check("oversized size rejected", throwsIae(
                () -> src(640, 480, 1000, VideoPlan.MAX_SOURCE_SIZE_BYTES + 1, 0, 30, 0, false, 0, null)));
        check("oversized bitrates/fps rejected",
                throwsIae(() -> src(640, 480, 1000, 0,
                        VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS + 1, 30, 0, false, 0, null))
                && throwsIae(() -> src(640, 480, 1000, 0, 0,
                        VideoPlan.MAX_SOURCE_FRAME_RATE + 1, 0, false, 0, null))
                && throwsIae(() -> src(640, 480, 1000, 0, 0, 30,
                        VideoPlan.MAX_SOURCE_AUDIO_BITRATE_BPS + 1, true, 0, null)));
        check("max legitimate 8K source accepted",
                src(7680, 4320, 60_000, 500 * mb, 80_000_000, 60, 320_000, true, 0,
                        "video/avc").width == 7680);
        check("estimate saturates instead of overflowing",
                VideoPlan.estimateSizeBytes(Long.MAX_VALUE, Integer.MAX_VALUE,
                        Integer.MAX_VALUE) == VideoPlan.MAX_SOURCE_SIZE_BYTES);
        check("oversized target rejected",
                throwsIae(() -> VideoPlan.forTargetSize(hd,
                        VideoPlan.MAX_SOURCE_SIZE_BYTES + 1))
                && throwsIae(() -> VideoPlan.needsCompression(hd,
                        VideoPlan.MAX_SOURCE_SIZE_BYTES + 1)));
        check("scale rejects crafted dimensions", throwsIae(
                () -> VideoPlan.scaleToLongSide(Integer.MAX_VALUE, 100, 854)));
        check("evenAtLeast clamps huge values",
                VideoPlan.evenAtLeast(Integer.MAX_VALUE) == VideoPlan.MAX_LONG_SIDE);
        VideoPlan cappedPlan = VideoPlan.forQuality(
                src(7680, 4320, VideoPlan.MAX_DURATION_MS, VideoPlan.MAX_SOURCE_SIZE_BYTES,
                        VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS, 480,
                        VideoPlan.MAX_SOURCE_AUDIO_BITRATE_BPS, true, 0, "video/avc"),
                VideoPlan.Quality.HIGH);
        check("plan from maxed source stays within output caps",
                cappedPlan.width <= VideoPlan.MAX_LONG_SIDE
                        && cappedPlan.videoBitrateBps <= VideoPlan.MAX_VIDEO_BITRATE_BPS
                        && cappedPlan.frameRate <= VideoPlan.MAX_FRAME_RATE
                        && cappedPlan.estimatedSizeBytes >= 0
                        && cappedPlan.estimatedSizeBytes <= VideoPlan.MAX_SOURCE_SIZE_BYTES);

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

import com.walibra.local.VideoCompressor;
import com.walibra.local.VideoPlan;

import java.io.File;
import java.io.FileOutputStream;

/**
 * اختبارات JVM لمنطق التحقق من ناتج الضغط (بند 20) وحدود الحجم (بند 18).
 * لا تلمس MediaCodec: الدوال المفحوصة خالصة/ملفات فقط.
 * التشغيل يحتاج android.jar على classpath للتجميع فقط:
 *   javac -cp $ANDROID_HOME/platforms/android-34/android.jar -d /tmp/vc-test \
 *     app/src/main/java/com/walibra/local/VideoPlan.java \
 *     app/src/main/java/com/walibra/local/VideoCompressor.java \
 *     tests/VideoCompressorTest.java
 *   java -cp /tmp/vc-test:$ANDROID_HOME/platforms/android-34/android.jar VideoCompressorTest
 * ملاحظة: outputProblem/basicOutputProblem package-private؛ هذا الاختبار
 * في الحزمة الافتراضية لذا يصل إليهما عبر انعكاس بسيط موثّق أدناه.
 */
public class VideoCompressorTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("pass - " + name); }
        else { failed++; System.out.println("FAIL - " + name); }
    }

    private static String basic(File f, boolean mp4) throws Exception {
        java.lang.reflect.Method m = VideoCompressor.class.getDeclaredMethod(
                "basicOutputProblem", File.class, boolean.class);
        m.setAccessible(true);
        return (String) m.invoke(null, f, mp4);
    }

    private static String problem(long bytes, VideoPlan.SourceInfo out, int w, int h,
                                  long srcDur, boolean copied, long inBytes)
            throws Exception {
        java.lang.reflect.Method m = VideoCompressor.class.getDeclaredMethod(
                "outputProblem", long.class, VideoPlan.SourceInfo.class, int.class,
                int.class, long.class, boolean.class, long.class);
        m.setAccessible(true);
        return (String) m.invoke(null, bytes, out, w, h, srcDur, copied, inBytes);
    }

    private static File writeTemp(byte[] head, int total) throws Exception {
        File f = File.createTempFile("walibra-vc-test", ".mp4");
        f.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(head);
            byte[] zeros = new byte[Math.max(0, total - head.length)];
            out.write(zeros);
        }
        return f;
    }

    public static void main(String[] args) throws Exception {
        byte[] ftyp = {0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};

        check("missing output rejected",
                basic(new File("/nonexistent/walibra-out.mp4"), true) != null);
        check("empty/truncated output rejected",
                basic(writeTemp(ftyp, 100), true) != null);
        check("non-mp4 container rejected for transcode",
                basic(writeTemp(new byte[12], 4096), true) != null);
        check("valid mp4 header accepted",
                basic(writeTemp(ftyp, 4096), true) == null);
        check("copied non-mp4 not rejected on container",
                basic(writeTemp(new byte[12], 4096), false) == null);

        VideoPlan.SourceInfo out = new VideoPlan.SourceInfo(1280, 720, 60_000, 5_000_000);
        check("matching output accepted",
                problem(5_000_000, out, 1280, 720, 60_000, false, 90_000_000) == null);
        check("alignment tolerance accepted",
                problem(5_000_000, new VideoPlan.SourceInfo(1272, 720, 59_500, 5_000_000),
                        1280, 720, 60_000, false, 90_000_000) == null);
        check("rotated dimensions accepted",
                problem(5_000_000, new VideoPlan.SourceInfo(720, 1280, 60_000, 5_000_000),
                        1280, 720, 60_000, false, 90_000_000) == null);
        check("wrong dimensions rejected",
                problem(5_000_000, new VideoPlan.SourceInfo(640, 360, 60_000, 5_000_000),
                        1280, 720, 60_000, false, 90_000_000) != null);
        check("truncated duration rejected",
                problem(5_000_000, new VideoPlan.SourceInfo(1280, 720, 5_000, 5_000_000),
                        1280, 720, 60_000, false, 90_000_000) != null);
        check("unknown output duration rejected when source known",
                problem(5_000_000, new VideoPlan.SourceInfo(1280, 720, 0, 5_000_000),
                        1280, 720, 60_000, false, 90_000_000) != null);
        check("unknown source duration does not block",
                problem(5_000_000, out, 1280, 720, 0, false, 90_000_000) == null);
        check("tiny output rejected",
                problem(100, out, 1280, 720, 60_000, false, 90_000_000) != null);
        check("oversized output rejected",
                problem(VideoCompressor.MAX_OUTPUT_BYTES + 1, out, 1280, 720,
                        60_000, false, 90_000_000) != null);
        check("copy size mismatch rejected",
                problem(4_999_999, out, 1280, 720, 60_000, true, 5_000_000) != null);
        check("exact copy accepted",
                problem(5_000_000, out, 1280, 720, 60_000, true, 5_000_000) == null);
        check("exact tiny copy accepted",
                problem(300, new VideoPlan.SourceInfo(1280, 720, 60_000, 300),
                        1280, 720, 60_000, true, 300) == null);
        check("null probe rejected",
                problem(5_000_000, null, 1280, 720, 60_000, false, 90_000_000) != null);
        check("size caps are sane and ordered",
                VideoCompressor.MIN_OUTPUT_BYTES > 0
                        && VideoCompressor.MAX_INPUT_BYTES >= VideoCompressor.MAX_OUTPUT_BYTES
                        && VideoCompressor.MAX_OUTPUT_BYTES >= 120L * 1024 * 1024);

        System.out.println("---");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
        System.out.println("ALL TESTS PASSED");
    }
}

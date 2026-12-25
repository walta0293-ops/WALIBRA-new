import com.walibra.local.UiSimplify;

/**
 * اختبارات JVM لمنطق إصلاحات واجهة/تحكم MainActivity النقي (في UiSimplify).
 * التشغيل:
 *   javac -encoding UTF-8 -d /tmp/ma-test \
 *     app/src/main/java/com/walibra/local/UiSimplify.java tests/MainActivityFixTest.java
 *   java -cp /tmp/ma-test MainActivityFixTest
 */
public class MainActivityFixTest {
    private static int passed = 0, failed = 0;
    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("passed - " + name); }
        else { failed++; System.out.println("failed - " + name); }
    }

    public static void main(String[] args) {
        long t0 = 1_000_000L;
        // 1) Watchdog: سليم لا يُقطع، سؤال قبل القطع، هامش واسع.
        check("watchdog: نشاط حديث سليم",
                UiSimplify.watchdogAction(t0 + 5000, t0, 0, 0) == UiSimplify.WATCHDOG_OK);
        check("watchdog: قبل ١٢ث لا سؤال ولا قطع",
                UiSimplify.watchdogAction(t0 + 11999, t0, 0, 0) == UiSimplify.WATCHDOG_OK);
        check("watchdog: عند ١٢ث سؤال لا قطع",
                UiSimplify.watchdogAction(t0 + 12000, t0, 0, 0) == UiSimplify.WATCHDOG_PROBE);
        check("watchdog: انتظار رد السؤال لا قطع متعجل",
                UiSimplify.watchdogAction(t0 + 13000, t0, t0 + 12000, 1) == UiSimplify.WATCHDOG_OK);
        check("watchdog: سؤال ثانٍ بعد ثانيتين",
                UiSimplify.watchdogAction(t0 + 14000, t0, t0 + 12000, 1) == UiSimplify.WATCHDOG_PROBE);
        check("watchdog: فوق الحد بلا أسئلة كافية يسأل أولًا",
                UiSimplify.watchdogAction(t0 + 30000, t0, 0, 0) == UiSimplify.WATCHDOG_PROBE);
        check("watchdog: قطع فقط بعد ٢٤ث وسؤالين",
                UiSimplify.watchdogAction(t0 + 24000, t0, t0 + 20000, 2) == UiSimplify.WATCHDOG_CUT);
        check("watchdog: أي حركة تُصفّر (نشاط جديد سليم)",
                UiSimplify.watchdogAction(t0 + 30000, t0 + 29500, t0, 5) == UiSimplify.WATCHDOG_OK);
        check("watchdog: لا نشاط مسجل بعد = لا قطع",
                UiSimplify.watchdogAction(t0, 0, 0, 0) == UiSimplify.WATCHDOG_OK);

        // 3) نقل متوقف.
        check("نقل: تقدم حديث ليس توقفًا",
                !UiSimplify.transferStalled(t0 + 10000, t0, true, true));
        check("نقل: ١٥ث بلا تقدم توقف",
                UiSimplify.transferStalled(t0 + 15001, t0, true, true));
        check("نقل: لا نقل جارٍ = لا توقف",
                !UiSimplify.transferStalled(t0 + 99999, t0, false, true));
        check("نقل: منقطع أصلًا يعالجه المراقب لا النقل",
                !UiSimplify.transferStalled(t0 + 99999, t0, true, false));

        // 2+13) طوارئ/استراحة وصامت.
        check("طوارئ تخفي الوسائط", UiSimplify.mediaHidden(true, false));
        check("استراحة تخفي الوسائط", UiSimplify.mediaHidden(false, true));
        check("بلا طوارئ/استراحة الوسائط ظاهرة", !UiSimplify.mediaHidden(false, false));
        check("المسار د صامت", UiSimplify.isSilentPath("د — بث صامت بصري كامل"));
        check("المسار أ ليس صامتًا", !UiSimplify.isSilentPath("أ — صوت داخلي عبر مشاركة شاشة المستقبل"));
        check("صامت: لا صوت مسموح", !UiSimplify.soundAllowed("د — بث صامت بصري كامل", false, false));
        check("طوارئ: لا صوت ولو المسار أ", !UiSimplify.soundAllowed("أ — صوت", true, false));
        check("استراحة: لا صوت ولو المسار أ", !UiSimplify.soundAllowed("أ — صوت", false, true));
        check("مسار صوتي بلا بوابة: صوت مسموح", UiSimplify.soundAllowed("ب — صوت داخلي", false, false));

        // 14) خطوط زمنية مستقلة.
        long sceneEpoch = t0, regionEpoch = t0 + 60000;
        check("زمني: منطقة بـepoch خاص لم تبدأ بعد",
                !UiSimplify.timelineVisible(regionEpoch + 1000, regionEpoch, sceneEpoch, 5, 0, 0));
        check("زمني: نفس المنطقة بعد بدايتها ظاهرة",
                UiSimplify.timelineVisible(regionEpoch + 6000, regionEpoch, sceneEpoch, 5, 0, 0));
        check("زمني: منطقة قديمة بلا epoch تتبع المشهد",
                UiSimplify.timelineVisible(sceneEpoch + 6000, 0, sceneEpoch, 5, 0, 0));
        check("زمني: انتهاء المنطقة وحدها",
                !UiSimplify.timelineVisible(regionEpoch + 31000, regionEpoch, sceneEpoch, 0, 30, 0));
        check("زمني: تكرار مستقل",
                UiSimplify.timelineVisible(regionEpoch + 65000, regionEpoch, sceneEpoch, 0, 10, 60)
                && !UiSimplify.timelineVisible(regionEpoch + 30000, regionEpoch, sceneEpoch, 0, 10, 60));

        // 15) مناطق أمان.
        int[][] zones = UiSimplify.safeZoneRects(1080, 1920);
        check("أمان: ثلاث مناطق", zones.length == 3);
        int[] xy = UiSimplify.clampToSafeZone(60, 60, 960, 300, 1080, 1920);
        check("أمان: إزاحة من منطقة الأعلى", xy[1] >= 180);
        int[] xy2 = UiSimplify.clampToSafeZone(60, 1600, 700, 260, 1080, 1920);
        check("أمان: إزاحة من منطقة التعليقات", xy2[1] + 260 <= 1500);
        int[] xy3 = UiSimplify.clampToSafeZone(500, 1000, 300, 300, 1080, 1920);
        check("أمان: إزاحة من أزرار اليمين", xy3[0] + 300 <= 880);
        int[] xy4 = UiSimplify.clampToSafeZone(60, 400, 700, 300, 1080, 1920);
        check("أمان: داخل الآمن يبقى مكانه", xy4[0] == 60 && xy4[1] == 400);

        // انتهاء QR/جلسة.
        check("انتهاء: قبل الموعد صالح", !UiSimplify.isExpired(t0, t0 + 1000));
        check("انتهاء: عند الموعد منتهٍ", UiSimplify.isExpired(t0 + 1000, t0 + 1000));
        check("انتهاء: بلا موعد لا انتهاء", !UiSimplify.isExpired(t0, 0));
        check("انتهاء: متبقي QR عشر دقائق",
                UiSimplify.remainingMs(t0, t0 + UiSimplify.PAIRING_TTL_MS) == 600000L);
        check("انتهاء: جلسة ١٢ ساعة", UiSimplify.SESSION_TTL_MS == 12L * 3600 * 1000);

        // 26) RTL وعزل أرقام/إنجليزية، العربية قطعة واحدة.
        String mixed = UiSimplify.bidiIsolate("النتيجة 85% في WALIBRA اليوم");
        check("RTL: عزل الرقم والنسبة", mixed.contains("\u206885%\u2069"));
        check("RTL: عزل الإنجليزية", mixed.contains("\u2068WALIBRA\u2069"));
        check("RTL: العربية متصلة كما هي", mixed.contains("النتيجة") && mixed.contains("اليوم"));
        check("RTL: بلا عربي يرجع كما هو", UiSimplify.bidiIsolate("WALIBRA 123").equals("WALIBRA 123"));
        check("RTL: null آمن", UiSimplify.bidiIsolate(null).equals(""));
        check("RTL: كشف عربي", UiSimplify.hasArabic("مرحبًا") && !UiSimplify.hasArabic("hello 123"));
        String punct = UiSimplify.bidiIsolate("الرمز 123456، ادخله الآن");
        check("RTL: الفاصلة العربية خارج العزل", punct.contains("\u2068123456\u2069،"));

        // 27) إيقاع مؤقت.
        check("أداء: حركة ٢٥٠ms", UiSimplify.tickDelayMs(true, true, true) == 250);
        check("أداء: اتصال هادئ ثانية", UiSimplify.tickDelayMs(true, false, true) == 1000);
        check("أداء: بلا دور ثانيتان", UiSimplify.tickDelayMs(true, false, false) == 2000);
        check("أداء: خلفية ثانيتان بلا رسم", UiSimplify.tickDelayMs(false, true, true) == 2000);

        System.out.println("MainActivityFixTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}

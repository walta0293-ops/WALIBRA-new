import com.walibra.local.UiSimplify;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * اختبارات JVM لمنطق تبسيط الواجهة 7.0. التشغيل:
 *   javac -encoding UTF-8 -d /tmp/ui-test \
 *     app/src/main/java/com/walibra/local/UiSimplify.java tests/UiSimplifyTest.java
 *   java -cp /tmp/ui-test UiSimplifyTest
 */
public class UiSimplifyTest {
    private static int passed = 0, failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("passed - " + name); }
        else { failed++; System.out.println("failed - " + name); }
    }

    public static void main(String[] args) {
        // الأقسام التسعة موجودة كلها بتسميات قصيرة مرقمة.
        check("تسعة أقسام", UiSimplify.SECTION_KEYS.length == 9
                && UiSimplify.SECTION_LABELS.length == 9);
        String[] keys = {"prepare", "text", "video", "image", "audio", "quiz", "code", "more", "buttons"};
        check("مفاتيح الأقسام 1-9", Arrays.equals(keys, UiSimplify.SECTION_KEYS));
        for (String k : keys) {
            String label = UiSimplify.sectionLabel(k);
            check("تسمية قصيرة: " + k, label.length() <= 12 && !label.equals(k));
            String steps = UiSimplify.stepsFor(k);
            check("خطوات ١-٣: " + k, steps.contains("١") && steps.contains("٢") && steps.contains("٣"));
        }
        check("خطوات البدء والمستقبل",
                UiSimplify.stepsFor("home").contains("٣")
                        && UiSimplify.stepsFor("receiver").contains("٣"));
        check("قسم مجهول يرجع للتجهيز", UiSimplify.stepsFor("???").equals(UiSimplify.stepsFor("prepare")));
        check("null آمن", UiSimplify.stepsFor(null).contains("١") && UiSimplify.shortLabel(null).equals(""));

        // تسميات قصيرة للأزرار الرئيسية، والأصلي بلا اختصار يبقى.
        check("اختصار مرسل", UiSimplify.shortLabel("جهاز مرسل — التحكم والكتابة").equals("جهاز مرسل"));
        check("اختصار أرسل", UiSimplify.shortLabel("عرض الآن").equals("أرسل"));
        check("اختصار الخطوط 39", UiSimplify.shortLabel("اختر خطًا من 39").equals("الخطوط 39"));
        check("بلا اختصار يبقى", UiSimplify.shortLabel("تراجع").equals("تراجع"));

        // التجميع أساسي/متقدم: لا فقد ولا تكرار، والترتيب محفوظ.
        List<String> all = Arrays.asList("عرض الآن", "إزالة النص", "تراجع", "ابحث",
                "حفظ المشهد", "إزالة الكل", "تجهيز الشاشة");
        List<List<String>> p = UiSimplify.partition("prepare", all);
        List<String> union = new ArrayList<>(p.get(0));
        union.addAll(p.get(1));
        check("لا فقد في التجميع", union.size() == all.size()
                && new HashSet<>(union).equals(new HashSet<>(all)));
        check("الأساسي أولًا في البحث",
                UiSimplify.primaryFirst("prepare", all).subList(0, p.get(0).size()).equals(p.get(0)));
        check("الإزالة المنفصلة متقدمة لا محذوفة",
                UiSimplify.isAdvanced("text", "إزالة النص")
                        && UiSimplify.isAdvanced("video", "إزالة الفيديو")
                        && UiSimplify.isAdvanced("image", "إزالة الصورة")
                        && UiSimplify.isAdvanced("audio", "إزالة الصوت")
                        && UiSimplify.isAdvanced("more", "إزالة الإيموجي")
                        && UiSimplify.isAdvanced("prepare", "إزالة الكل"));
        check("أزرار رئيسية أساسية",
                !UiSimplify.isAdvanced("prepare", "عرض الآن")
                        && !UiSimplify.isAdvanced("text", "تطبيق النص")
                        && !UiSimplify.isAdvanced("video", "اختيار فيديو وإرساله")
                        && !UiSimplify.isAdvanced("code", "شغّل Python واعرض النتيجة"));
        check("متقدم خاص بقسمه",
                UiSimplify.isAdvanced("video", "ضغط الفيديو قبل الإرسال")
                        && UiSimplify.isAdvanced("image", "إزالة خلفية الصورة")
                        && UiSimplify.isAdvanced("prepare", "Wi-Fi Direct: إنشاء مجموعة")
                        && UiSimplify.isAdvanced("audio", "مسار الصوت: د — بث صامت بصري كامل"));
        check("تقسيم فارغ/null آمن",
                UiSimplify.partition("text", null).get(0).isEmpty()
                        && UiSimplify.partition("text", new ArrayList<String>()).get(1).isEmpty());

        // طي/فتح «متقدم».
        Set<String> open = new HashSet<>();
        check("متقدم مطوي افتراضيًا", !open.contains("text")
                && UiSimplify.advancedToggleLabel(false).contains("متقدم"));
        check("فتح متقدم", UiSimplify.toggleAdvanced(open, "text") && open.contains("text")
                && UiSimplify.advancedToggleLabel(true).contains("إخفاء"));
        check("طي متقدم", !UiSimplify.toggleAdvanced(open, "text") && !open.contains("text"));
        check("أقسام مستقلة", UiSimplify.toggleAdvanced(open, "video")
                && !open.contains("text") && open.contains("video"));

        // تقسيم الصفوف: لا صف يتجاوز الحد، ولا عنصر يضيع.
        List<String> six = Arrays.asList("أ", "ب", "ج", "د", "هـ", "و");
        List<List<String>> rows = UiSimplify.chunk(six, 3);
        check("صفوف 3+3", rows.size() == 2 && rows.get(0).size() == 3 && rows.get(1).size() == 3);
        check("صفوف رموز الكود 6+6", UiSimplify.chunk(
                Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), 6).size() == 2);
        check("chunk فارغ/null", UiSimplify.chunk(null, 3).isEmpty()
                && UiSimplify.chunk(new ArrayList<String>(), 3).isEmpty());
        check("chunk حد صفر يُرفع لواحد", UiSimplify.chunk(six, 0).size() == 6);

        // ألوان هادئة: خلفية فاتحة ونص داكن وكحلي/أخضر مختلفان.
        check("خلفية فاتحة", ((UiSimplify.BG >> 16) & 0xFF) > 0xE0);
        check("نص داكن على الفاتح", ((UiSimplify.TEXT >> 16) & 0xFF) < 0x60);
        check("كحلي وأخضر هادئان", UiSimplify.NAVY != UiSimplify.GREEN
                && ((UiSimplify.GREEN >> 8) & 0xFF) > ((UiSimplify.GREEN >> 16) & 0xFF));


        // شاشة واحدة: تنقل سفلي ثابت وإزالة حمراء منفصلة.
        check("تنقل سفلي أربعة هادئ", UiSimplify.BOTTOM_NAV_KEYS.length == 4
                && UiSimplify.BOTTOM_NAV_LABELS[0].equals("النصوص")
                && UiSimplify.BOTTOM_NAV_LABELS[1].equals("الفيديو والصوت")
                && UiSimplify.BOTTOM_NAV_LABELS[3].equals("المزيد"));
        check("إزالة منفصلة كاملة", UiSimplify.REMOVAL_OPTIONS.length == 7
                && UiSimplify.REMOVAL_OPTIONS[6][1].equals("all"));
        // أحجام جاهزة داخل المسرح.
        int[] full = UiSimplify.presetRect("full", 1080, 1920, 100, 100);
        check("حجم ملء", full[0] == 0 && full[2] == 1080 && full[3] == 1920);
        int[] pip = UiSimplify.presetRect("pip", 1080, 1920, 100, 100);
        check("صورة داخل صورة داخل الحدود", pip[0] + pip[2] <= 1080 && pip[1] + pip[3] <= 1920);
        int[] orig = UiSimplify.presetRect("original", 1080, 1920, 400, 300);
        check("حجم أصلي موسّط", orig[2] == 400 && orig[0] == 340);
        check("حجم مجهول آمن", UiSimplify.presetRect(null, 1080, 1920, 0, 0)[2] >= 40);
        // دورات الأنماط والحركات والانتقالات.
        check("دورة حركة", UiSimplify.nextInCycle(UiSimplify.ANIM_MODES, "words").equals("lines")
                && UiSimplify.nextInCycle(UiSimplify.ANIM_MODES, "fall").equals("none"));
        check("حركات كاملة", UiSimplify.ANIM_MODES.length == UiSimplify.ANIM_LABELS.length
                && UiSimplify.TRANSITION_MODES.length == 7
                && UiSimplify.TEXT_STYLES.length == 6);
        check("تسمية دورة", UiSimplify.cycleLabel(UiSimplify.ANIM_MODES, UiSimplify.ANIM_LABELS, "typewriter")
                .equals("آلة كاتبة"));
        // توزيع وشريط متحرك.
        int[] xs = UiSimplify.distributeX(3, 1080, 300);
        check("توزيع متساوٍ", xs.length == 3 && xs[0] == 0 && xs[2] == 780);
        check("توزيع واحد/صفر", UiSimplify.distributeX(1, 1080, 300)[0] == 390
                && UiSimplify.distributeX(0, 1080, 300).length == 0);
        check("شريط متحرك داخل المدى", UiSimplify.tickerOffset(123456, 2, false, 1000) < 1000
                && UiSimplify.tickerOffset(123456, 2, true, 1000) <= 1000
                && UiSimplify.tickerOffset(1, 2, false, 0) == 0);
        // خطوط عربية ومكتبات مدمجة.
        check("39 اسم خط عربي", UiSimplify.FONT_ARABIC.length == 39
                && UiSimplify.fontArabicName(8).contains("القاهرة")
                && UiSimplify.fontArabicName(99).equals(""));
        check("مكتبات Python مدمجة", UiSimplify.PYTHON_MODULES.length >= 20
                && UiSimplify.searchModules("math").size() == 1
                && UiSimplify.searchModules("").size() == UiSimplify.PYTHON_MODULES.length
                && UiSimplify.searchModules("لا-يوجد").isEmpty());
        // إصلاحات تحكم: مراقب/صامت/زمني/أمان/RTL/أداء (تفصيلها في MainActivityFixTest).
        check("مراقب لا يقطع السليم ويسأل قبل القطع",
                UiSimplify.watchdogAction(100000, 95000, 0, 0) == UiSimplify.WATCHDOG_OK
                && UiSimplify.watchdogAction(112000, 100000, 0, 0) == UiSimplify.WATCHDOG_PROBE
                && UiSimplify.watchdogAction(124000, 100000, 120000, 2) == UiSimplify.WATCHDOG_CUT);
        check("صامت وطوارئ يمنعان الصوت",
                !UiSimplify.soundAllowed("د — بث صامت بصري كامل", false, false)
                && !UiSimplify.soundAllowed("أ — صوت", true, false)
                && UiSimplify.mediaHidden(false, true));
        check("خط زمني مستقل ومناطق أمان",
                UiSimplify.timelineVisible(66000, 60000, 0, 5, 0, 0)
                && UiSimplify.safeZoneRects(1080, 1920).length == 3
                && UiSimplify.clampToSafeZone(60, 60, 960, 300, 1080, 1920)[1] >= 180);
        check("عزل أرقام داخل عربي متصل",
                UiSimplify.bidiIsolate("النتيجة 85% اليوم").contains("\u206885%\u2069"));
        check("إيقاع مؤقت موفر",
                UiSimplify.tickDelayMs(true, false, true) == 1000
                && UiSimplify.tickDelayMs(false, true, true) == 2000);
        System.out.println("UiSimplifyTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}

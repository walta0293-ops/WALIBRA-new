import com.walibra.local.OldProjectIdeas;

/** اختبارات أفكار المشروع الأول. */
public class OldProjectIdeasTest {
    private static int passed = 0, failed = 0;
    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("passed - " + name); }
        else { failed++; System.out.println("failed - " + name); }
    }
    public static void main(String[] args) {
        check("ثمانية تقسيمات", OldProjectIdeas.LAYOUT_IDS.length == 8
                && OldProjectIdeas.LAYOUT_NAMES.length == 8);
        int[] counts = {1, 2, 2, 3, 2, 4, 6, 3};
        for (int i = 0; i < counts.length; i++) {
            Object[][] zones = OldProjectIdeas.layoutZones(OldProjectIdeas.LAYOUT_IDS[i]);
            check("مناطق " + OldProjectIdeas.LAYOUT_NAMES[i], zones.length == counts[i]);
            for (Object[] z : zones) {
                int[] r = OldProjectIdeas.zoneRect(z, 1080, 1920);
                check("مستطيل داخل المسرح " + z[0],
                        r[0] >= 0 && r[1] >= 0 && r[0] + r[2] <= 1080 && r[1] + r[3] <= 1920
                                && r[2] >= 80 && r[3] >= 80);
            }
        }
        check("تقسيم مجهول يرجع كاملًا", OldProjectIdeas.layoutZones("???").length == 1);
        check("ستة قوالب استوديو", OldProjectIdeas.STUDIO_TEMPLATES.length == 6);
        check("ثماني بطاقات بث", OldProjectIdeas.LIVE_CARDS.length == 8);
        check("عشر أوراق كتابة", OldProjectIdeas.PAPER_STYLES.length == 10);
        check("مزاج البحر", "بحر".equals(OldProjectIdeas.moodForText("خاطرة عن البحر والموج")[0]));
        check("مزاج المطر", "مطر ليلي".equals(OldProjectIdeas.moodForText("مطر الشتاء")[0]));
        check("بلا مزاج", OldProjectIdeas.moodForText("نص عادي") == null
                && OldProjectIdeas.moodForText(null) == null);
        check("أمر إخفاء", OldProjectIdeas.parseCommand("اخف العرض").equals("emergency"));
        check("أمر إخفاء بالهمزة", OldProjectIdeas.parseCommand("أخفِ العرض").equals("emergency")
                || OldProjectIdeas.parseCommand("إخفاء العرض").equals("emergency"));
        check("أمر التالي", OldProjectIdeas.parseCommand("التالي").equals("quiz-next"));
        check("أمر رفع الصوت", OldProjectIdeas.parseCommand("ارفع الصوت").equals("volume-up"));
        check("أمر استراحة", OldProjectIdeas.parseCommand("استراحة").equals("break"));
        check("أمر مجهول فارغ", OldProjectIdeas.parseCommand("كلام آخر").isEmpty()
                && OldProjectIdeas.parseCommand(null).isEmpty());
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}

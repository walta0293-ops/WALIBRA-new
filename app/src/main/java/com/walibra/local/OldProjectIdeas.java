package com.walibra.local;

/**
 * أفكار مأخوذة من مشروع وليد الأول (فحص قراءة فقط لملفه، دون تشغيل
 * أي كود منه ودون نسخ خلل اتصاله/فيديوه/صوته):
 * تقسيمات مناطق الشاشة، قوالب الاستوديو، بطاقات البث الجاهزة،
 * أوراق الكتابة، تخمين خلفية من مزاج النص، وأوامر عربية سريعة.
 * منطق نقي قابل للاختبار على JVM.
 */
public final class OldProjectIdeas {
    private OldProjectIdeas() {}

    // ---------- تقسيمات المناطق (من كتالوج قوالب المشروع الأول) ----------
    // كل منطقة: {التسمية، النوع، x, y, w, h} بنسب من المسرح، y من الأعلى.
    public static final String[] LAYOUT_IDS = {
            "full", "split-v", "split-h", "three-cols",
            "main-sidebar", "grid-4", "grid-6", "head-mid-foot"};
    public static final String[] LAYOUT_NAMES = {
            "شاشة كاملة", "منطقتان عموديتان", "منطقتان أفقيتان", "ثلاثة أعمدة",
            "رئيسية مع شريط جانبي", "أربع مناطق", "ست مناطق", "رأس ووسط وتذييل"};

    public static Object[][] layoutZones(String id) {
        if (id == null) id = "full";
        switch (id) {
            case "split-v": return new Object[][]{
                    {"اليمين", "text", 0.50, 0.0, 0.50, 1.0},
                    {"اليسار", "image", 0.0, 0.0, 0.50, 1.0}};
            case "split-h": return new Object[][]{
                    {"الأعلى", "text", 0.0, 0.0, 1.0, 0.50},
                    {"الأسفل", "image", 0.0, 0.50, 1.0, 0.50}};
            case "three-cols": return new Object[][]{
                    {"اليمين", "text", 0.667, 0.0, 0.333, 1.0},
                    {"الوسط", "image", 0.333, 0.0, 0.334, 1.0},
                    {"اليسار", "text", 0.0, 0.0, 0.333, 1.0}};
            case "main-sidebar": return new Object[][]{
                    {"الرئيسية", "image", 0.0, 0.0, 0.72, 1.0},
                    {"الشريط الجانبي", "text", 0.72, 0.0, 0.28, 1.0}};
            case "grid-4": return new Object[][]{
                    {"أعلى يمين", "text", 0.50, 0.0, 0.50, 0.50},
                    {"أعلى يسار", "image", 0.0, 0.0, 0.50, 0.50},
                    {"أسفل يمين", "image", 0.50, 0.50, 0.50, 0.50},
                    {"أسفل يسار", "text", 0.0, 0.50, 0.50, 0.50}};
            case "grid-6": return new Object[][]{
                    {"أعلى يمين", "text", 0.50, 0.0, 0.50, 0.334},
                    {"أعلى يسار", "image", 0.0, 0.0, 0.50, 0.334},
                    {"وسط يمين", "image", 0.50, 0.334, 0.50, 0.333},
                    {"وسط يسار", "text", 0.0, 0.334, 0.50, 0.333},
                    {"أسفل يمين", "text", 0.50, 0.667, 0.50, 0.333},
                    {"أسفل يسار", "image", 0.0, 0.667, 0.50, 0.333}};
            case "head-mid-foot": return new Object[][]{
                    {"الرأس", "text", 0.0, 0.0, 1.0, 0.18},
                    {"الوسط", "image", 0.0, 0.18, 1.0, 0.64},
                    {"التذييل", "ticker", 0.0, 0.82, 1.0, 0.18}};
            default: return new Object[][]{
                    {"الرئيسية", "text", 0.0, 0.0, 1.0, 1.0}};
        }
    }

    /** مستطيل منطقة على مسرح بعرض/ارتفاع معينين، بهامش صغير. */
    public static int[] zoneRect(Object[] zone, int stageW, int stageH) {
        int margin = 24;
        int x = (int) Math.round((Double) zone[2] * stageW) + margin;
        int y = (int) Math.round((Double) zone[3] * stageH) + margin;
        int w = Math.max(80, (int) Math.round((Double) zone[4] * stageW) - margin * 2);
        int h = Math.max(80, (int) Math.round((Double) zone[5] * stageH) - margin * 2);
        return new int[]{x, y, w, h};
    }

    // ---------- قوالب الاستوديو ----------
    // {الاسم، العنوان، السطر الثاني، لون الخلفية}
    public static final Object[][] STUDIO_TEMPLATES = {
            {"نشرة الأخبار", "نشرة الأخبار", "الخبر الأول • الخبر الثاني • الخبر الثالث", 0xFF0B2A4A},
            {"الأخبار العاجلة", "عاجل", "اكتب نص الخبر العاجل هنا", 0xFF7F1D1D},
            {"إعلان تجاري", "عرض خاص", "وصف المنتج أو العرض — خصم 30% لمدة محدودة", 0xFF581C87},
            {"مؤتمر ومحاضرة", "عنوان الجلسة", "اسم المتحدث — القاعة الرئيسية", 0xFF134E4A},
            {"مناسبة وتهنئة", "كل عام وأنتم بخير", "بمناسبة المناسبة السعيدة", 0xFF713F12},
            {"هل تعلم؟", "هل تعلم؟", "اكتب المعلومة هنا", 0xFF1E3A5F},
    };

    // ---------- بطاقات البث الجاهزة ----------
    // {الاسم، العنوان، السطر الثاني}
    public static final String[][] LIVE_CARDS = {
            {"ترحيب", "أهلًا وسهلًا بكم", "نوّرتم البث، أهلًا بكل من انضم إلينا"},
            {"شكر هدية", "شكرًا على الهدية", "جزاك الله خيرًا، دعمك يسعدنا"},
            {"تابع الحساب", "تابع الحساب", "ليصلك كل جديد من بثّنا"},
            {"استراحة", "استراحة قصيرة", "نعود إليكم بعد قليل بإذن الله"},
            {"سؤال للجمهور", "سؤال لكم", "اكتبوا إجاباتكم في التعليقات"},
            {"دعاء", "تقبل الله منا ومنكم", "وجعل أيامكم نورًا وطمأنينة"},
            {"انتظار", "نبدأ بعد قليل", "جهّزوا قلوبكم لخاطرة الليلة"},
            {"وداع", "إلى اللقاء", "شكرًا لحضوركم، نراكم في البث القادم"},
    };

    // ---------- أوراق الكتابة ----------
    // {الاسم، لون الخلفية، لون النص}
    public static final Object[][] PAPER_STYLES = {
            {"ورقة بيضاء صافية", 0xFFFFFFFF, 0xFF1F2937},
            {"ورقة كريمية", 0xFFFFF7E0, 0xFF3F2D14},
            {"رق قديم", 0xFFF1DFB8, 0xFF4A3210},
            {"دفتر مسطّر", 0xFFF8FAFC, 0xFF1E3A5F},
            {"ورق مربعات", 0xFFF0FDF4, 0xFF14532D},
            {"ورقة داكنة بالمصباح", 0xFF111827, 0xFFFDE68A},
            {"ليل بالنجوم", 0xFF0B1026, 0xFFE0E7FF},
            {"ورق كرافت", 0xFFC8A165, 0xFF2D1B05},
            {"مزخرفة بإطار ذهبي", 0xFF1C1917, 0xFFF5C542},
            {"مزخرفة بالورود", 0xFFFFF1F2, 0xFF881337},
    };

    // ---------- تخمين خلفية من مزاج النص ----------
    private static final Object[][] MOODS = {
            {new String[]{"بحر", "شاطئ", "سفينة", "موج"}, "بحر", 0xFF0C4A6E},
            {new String[]{"مطر", "غيم", "شتاء", "برد"}, "مطر ليلي", 0xFF1E293B},
            {new String[]{"طريق", "رحيل", "سفر", "قمر", "ليل"}, "طريق وقمر", 0xFF111827},
            {new String[]{"وحدة", "وحيد", "حزن", "ذكريات"}, "ذكريات", 0xFF312E81},
            {new String[]{"أمل", "فجر", "نور", "صباح", "فرح"}, "فجر", 0xFF7C2D12},
    };

    /** يعيد {اسم المزاج، لون الخلفية} أو null إن لم يطابق النص مزاجًا. */
    public static Object[] moodForText(String text) {
        if (text == null) return null;
        for (Object[] mood : MOODS) {
            for (String word : (String[]) mood[0]) {
                if (text.contains(word)) return new Object[]{mood[1], mood[2]};
            }
        }
        return null;
    }

    // ---------- أوامر عربية سريعة ----------
    /** يحوّل عبارة عربية إلى معرف أمر، أو "" إن لم تُعرف. */
    public static String parseCommand(String raw) {
        if (raw == null) return "";
        String s = raw.trim()
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replace('ة', 'ه').replace('ى', 'ي');
        if (s.isEmpty()) return "";
        if (containsAny(s, "اخف العرض", "اخفاء العرض", "اوقف العرض", "طوارئ")) return "emergency";
        if (containsAny(s, "استراحه", "وقف مؤقت", "ايقاف مؤقت")) return "break";
        if (containsAny(s, "اظهر العرض", "استعد العرض", "استمر", "كمل", "استكمل")) return "resume";
        if (containsAny(s, "اوقف الصوت", "اسكت", "اكتم")) return "mute";
        if (containsAny(s, "ارفع الصوت", "زود الصوت", "اعلي الصوت")) return "volume-up";
        if (containsAny(s, "اخفض الصوت", "قلل الصوت", "نزل الصوت")) return "volume-down";
        if (containsAny(s, "التالي", "سوال تال", "السؤال التالي")) return "quiz-next";
        if (containsAny(s, "اكشف الاجابه", "اظهر الاجابه")) return "quiz-reveal";
        if (containsAny(s, "اعد التشغيل", "من البدايه", "اعاده")) return "restart";
        if (containsAny(s, "ترحيب")) return "welcome";
        if (containsAny(s, "شكر")) return "thanks";
        if (containsAny(s, "وداع", "ختام", "الي اللقاء")) return "farewell";
        if (containsAny(s, "احصائيات", "عدد الملفات")) return "stats";
        return "";
    }

    private static boolean containsAny(String s, String... parts) {
        for (String p : parts) if (s.contains(p)) return true;
        return false;
    }
}

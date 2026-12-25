package com.walibra.local;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * WALIBRA 7.0 — منطق تبسيط الواجهة (نقي، بلا Android، قابل لاختبارات JVM).
 *
 * القاعدة: لا حذف لأي ميزة. كل زر إما أساسي ظاهر، أو متقدم خلف زر
 * «متقدم» القابل للطي/الفتح في قسمه. {@link #partition} يضمن أن كل
 * اسم يدخل يخرج مرة واحدة بالضبط، إما في الأساسي أو في المتقدم.
 */
public final class UiSimplify {
    private UiSimplify() {}

    // ألوان هادئة واضحة متناسقة: خلفية فاتحة، كحلي وأخضر هادئ.
    public static final int BG = 0xFFF6F8F6;        // خلفية فاتحة هادئة
    public static final int SURFACE = 0xFFFFFFFF;   // بطاقة/زر أساسي
    public static final int SURFACE_MUTED = 0xFFEAF1EC; // صندوق المتقدم
    public static final int NAVY = 0xFF14304F;      // كحلي هادئ
    public static final int GREEN = 0xFF1B7A5A;     // أخضر هادئ (فعل رئيسي)
    public static final int TEXT = 0xFF1C2B26;
    public static final int MUTED = 0xFF5A6B62;
    public static final int BORDER = 0xFFC9D8CE;

    /** الأقسام التسعة بترتيبها، كل قسم لحاله. */
    public static final String[] SECTION_KEYS = {
        "prepare", "text", "video", "image", "audio", "quiz", "code", "more", "buttons"
    };
    /** تسميات عربية قصيرة للأقسام. */
    public static final String[] SECTION_LABELS = {
        "١ التجهيز", "٢ النص", "٣ الفيديو", "٤ الصورة", "٥ الصوت",
        "٦ الأسئلة", "٧ الكود", "٨ المزيد", "٩ الأزرار"
    };

    public static String sectionLabel(String key) {
        for (int i = 0; i < SECTION_KEYS.length; i++)
            if (SECTION_KEYS[i].equals(key)) return SECTION_LABELS[i];
        return key == null ? "" : key;
    }

    /** خطوات مرقمة ١-٣ لكل قسم: اختر/جهّز، عدّل، أرسل (أو ما يناسب القسم). */
    public static String stepsFor(String key) {
        if (key == null) key = "prepare";
        switch (key) {
            case "text":    return "١ اكتب النص  ٢ عدّل الخط والحجم  ٣ أرسل";
            case "video":   return "١ اختر الفيديو  ٢ عدّل التشغيل  ٣ أرسل";
            case "image":   return "١ اختر الصورة  ٢ عدّل مكانها وحجمها  ٣ أرسل";
            case "audio":   return "١ اختر الصوت  ٢ افحصه  ٣ أرسل";
            case "quiz":    return "١ جهّز السؤال  ٢ عدّل الخيارات  ٣ أرسل";
            case "code":    return "١ اكتب الكود  ٢ عدّله وشغّله  ٣ أرسل النتيجة";
            case "more":    return "١ اختر  ٢ عدّل  ٣ أرسل";
            case "buttons": return "١ اختر الزر  ٢ عدّل اسمه وحجمه  ٣ احفظ";
            case "home":    return "١ اختر دور الجهاز  ٢ اقترن بالرمز  ٣ ابث";
            case "receiver":return "١ صِل الجهازين  ٢ أدخل الرمز  ٣ اتصل";
            case "prepare":
            default:        return "١ اختر أو أضف  ٢ جهّز مثل المستقبل  ٣ أرسل";
        }
    }

    /** تسميات قصيرة للأزرار الرئيسية الطويلة سابقًا (الاسم الأصلي يبقى مفتاح التخصيص). */
    private static final Map<String, String> SHORT = new HashMap<>();
    static {
        SHORT.put("جهاز مرسل — التحكم والكتابة", "جهاز مرسل");
        SHORT.put("جهاز مستقبل — العرض النظيف للبث", "جهاز مستقبل");
        SHORT.put("جهاز واحد — مسرح وجدولة وتحكم عائم", "جهاز واحد");
        SHORT.put("افحص صوت بثك — مسارات أ–د وسجل توافق", "فحص الصوت");
        SHORT.put("المكتبة المدمجة داخل التطبيق (دون نت)", "المكتبة المدمجة");
        SHORT.put("تجهيز مثل المستقبل", "جهّز");
        SHORT.put("عرض الآن", "أرسل");
        SHORT.put("إظهار / إخفاء التحكم", "التحكم");
        SHORT.put("كل العناصر المضافة — حذف أي عنصر", "حذف عنصر");
        SHORT.put("حذف أي عنصر مضاف", "حذف عنصر");
        SHORT.put("المشاهد المحفوظة", "المشاهد");
        SHORT.put("حفظ المشهد الحالي", "احفظ المشهد");
        SHORT.put("فتح مشهد محفوظ", "افتح مشهدًا");
        SHORT.put("استعادة الأزرار الافتراضية", "استعادة الأزرار");
        SHORT.put("اختيار فيديو وإرساله", "اختر فيديو");
        SHORT.put("إعادة إرسال الفيديو (يستأنف)", "إعادة الإرسال");
        SHORT.put("ضغط الفيديو قبل الإرسال", "ضغط الفيديو");
        SHORT.put("اختر خطًا من 39", "الخطوط 39");
        SHORT.put("الخط التالي من 39", "الخط التالي");
        SHORT.put("ملصقات وإيموجي", "ملصقات");
        SHORT.put("إزالة خلفية الصورة", "إزالة الخلفية");
        SHORT.put("إزالة النص وحده", "إزالة النص");
        SHORT.put("إزالة الصورة وحدها", "إزالة الصورة");
        SHORT.put("إزالة الإيموجي وحده", "إزالة الإيموجي");
        SHORT.put("حذف العنصر المحدد", "حذف المحدد");
        SHORT.put("شغّل Python واعرض النتيجة", "شغّل");
        SHORT.put("اعرض الكود", "اعرض الكود");
        SHORT.put("تعبير: سعيد/حزين/متحمس", "تعبير الشخصية");
        SHORT.put("شخصية تنفذ نصًا", "نفّذ تعبيرًا");
        SHORT.put("ابحث عن المرسل تلقائيًا من جديد", "ابحث من جديد");
        SHORT.put("امسح QR من المرسل (بديل سريع)", "امسح QR");
        SHORT.put("Wi-Fi Direct: ابحث عن المرسل", "Wi-Fi Direct");
        SHORT.put("Wi-Fi Direct: إنشاء مجموعة", "Wi-Fi Direct");
        SHORT.put("قطع Wi-Fi Direct", "قطع الاتصال المباشر");
        SHORT.put("اتصل بالمرسل", "اتصل");
        SHORT.put("اختر خطًا", "الخطوط 39");
        SHORT.put("حفظ المشهد", "احفظ المشهد");
        SHORT.put("افحص صوت بثك", "فحص الصوت");
        SHORT.put("استراحة آمنة", "استراحة");
        SHORT.put("رجوع للتحكم", "رجوع");
        SHORT.put("إرسال الآن", "أرسل");
        SHORT.put("خلفية متحركة/لون", "خلفية");
        SHORT.put("موسيقى من الجهاز", "موسيقى");
    }

    /** التسمية القصيرة المعروضة؛ ما لا اختصار له يبقى كما هو. */
    public static String shortLabel(String name) {
        if (name == null) return "";
        String s = SHORT.get(name);
        return s != null ? s : name;
    }

    /**
     * أسماء تُعد متقدمة في كل قسم (تُخفى خلف «متقدم» ولا تُحذف).
     * ما ليس مذكورًا هنا أساسي ظاهر. الأسماء هي مفاتيح الأزرار الأصلية.
     */
    private static final Map<String, Set<String>> ADVANCED = new HashMap<>();
    static {
        put("prepare", "طبقة أعلى", "طبقة أسفل", "صورة للمنطقة", "لون/خلفية",
            "الخط التالي من 39", "اختر خطًا", "رسم باللمس", "السابقة", "التالية",
            "إظهار/إخفاء", "حذف", "جدولة", "عدّاد ونتائج", "عرض صور", "شاشة استراحة",
            "+ رسم", "+ فيديو حر", "+ ساعة", "Wi-Fi Direct: إنشاء مجموعة", "قطع Wi-Fi Direct");
        put("text", "الخط التالي", "ملصقات وإيموجي", "حذف العنصر المحدد", "إزالة النص وحده");
        put("video", "+10 ثوانٍ", "-10 ثوانٍ", "سرعة", "كتم/تكرار",
            "إعادة إرسال الفيديو (يستأنف)", "ضغط الفيديو قبل الإرسال", "إيقاف الإرسال");
        put("image", "إزالة الصورة وحدها", "إزالة الإيموجي وحده", "إزالة خلفية الصورة");
        put("audio", "مسار الصوت");
        put("quiz", "نقاط فريق ١", "نقاط فريق ٢");
        put("code", "تعبير: سعيد/حزين/متحمس", "شخصية تنفذ نصًا",
            "اقترح ردًا", "موافق، اعرضه", "تجاهله", "خطوة خطوة", "إيقاف الكود");
        put("more", "مناطق آمنة", "حفظ نسخة للتراجع", "شكل هندسي", "سبورة",
            "الأداء", "فحص قبل البث", "بطارية وحرارة",
            "تصدير المشهد", "استيراد مشهد", "استيراد خط");
        put("buttons", "استعادة الأزرار الافتراضية");
        // مشترك كل الأقسام: بحث وإزالة منفصلة وحذف وحفظ وقفل لمس.
        put("common", "ابحث", "قفل اللمس", "فتح قفل اللمس",
            "إزالة النص", "إزالة الفيديو", "إزالة الصورة", "إزالة الصوت",
            "إزالة الإيموجي", "إزالة الكل",
            "كل العناصر المضافة — حذف أي عنصر", "حفظ المشهد", "المشاهد المحفوظة");
        put("home", "افحص صوت بثك — مسارات أ–د وسجل توافق",
            "المكتبة المدمجة داخل التطبيق (دون نت)");
        put("receiver", "ابحث عن المرسل تلقائيًا من جديد",
            "امسح QR من المرسل (بديل سريع)", "Wi-Fi Direct: ابحث عن المرسل",
            "قطع Wi-Fi Direct");
    }
    private static void put(String section, String... names) {
        ADVANCED.put(section, new HashSet<>(Arrays.asList(names)));
    }

    /** هل هذا الزر متقدم في قسمه (أو في المشترك)؟ الاسم قد يحمل قيمة بعد «:». */
    public static boolean isAdvanced(String section, String name) {
        if (name == null) return false;
        String base = name;
        int colon = name.indexOf(':');
        if (colon > 0) base = name.substring(0, colon).trim();
        Set<String> s = ADVANCED.get(section);
        if (s != null && (s.contains(name) || s.contains(base))) return true;
        Set<String> c = ADVANCED.get("common");
        return c != null && (c.contains(name) || c.contains(base));
    }

    /**
     * يقسم الأسماء إلى [أساسي، متقدم] مع الحفاظ على الترتيب ودون فقد
     * أو تكرار: كل اسم وارد يظهر مرة واحدة بالضبط في إحدى القائمتين.
     */
    public static List<List<String>> partition(String section, List<String> names) {
        List<String> primary = new ArrayList<>();
        List<String> advanced = new ArrayList<>();
        if (names != null) {
            for (String n : names) {
                if (isAdvanced(section, n)) advanced.add(n);
                else primary.add(n);
            }
        }
        List<List<String>> out = new ArrayList<>();
        out.add(primary);
        out.add(advanced);
        return out;
    }

    /** الأساسي أولًا ثم المتقدم، للبحث السريع في الأزرار. */
    public static List<String> primaryFirst(String section, List<String> names) {
        List<List<String>> p = partition(section, names);
        List<String> out = new ArrayList<>(p.get(0));
        out.addAll(p.get(1));
        return out;
    }

    /** يقلب حالة فتح «متقدم» لقسم ويعيد الحالة الجديدة. */
    public static boolean toggleAdvanced(Set<String> open, String section) {
        if (open.contains(section)) { open.remove(section); return false; }
        open.add(section);
        return true;
    }

    public static String advancedToggleLabel(boolean open) {
        return open ? "متقدم ▾ إخفاء" : "متقدم ▸ إظهار";
    }

    /** يقسم قائمة إلى صفوف لا يتجاوز كل صف max عنصرًا (لا قصّ ولا تداخل). */
    public static <T> List<List<T>> chunk(List<T> items, int maxPerRow) {
        List<List<T>> rows = new ArrayList<>();
        if (items == null || items.isEmpty()) return rows;
        int max = Math.max(1, maxPerRow);
        for (int i = 0; i < items.size(); i += max)
            rows.add(new ArrayList<>(items.subList(i, Math.min(items.size(), i + max))));
        return rows;
    }

    // ---- شاشة واحدة: شريط علوي، معاينة، تنقل سفلي ثابت ----
    public static final String[] BOTTOM_NAV_KEYS = {"prepare", "text", "video", "image", "more"};
    public static final String[] BOTTOM_NAV_LABELS = {"التجهيز", "نصوص", "فيديو وصوت", "صور", "المزيد"};
    /** خيارات زر الإزالة الأحمر: منفصلة لكل عنصر، والكل وحده. */
    public static final String[][] REMOVAL_OPTIONS = {
        {"إزالة النص وحده", "text"}, {"إزالة الفيديو وحده", "video"},
        {"إزالة الصورة وحدها", "image"}, {"إزالة الصوت وحده", "audio"},
        {"إزالة الإيموجي وحده", "emoji"}, {"حذف عنصر مضاف…", "element"},
        {"إزالة الكل", "all"}
    };
    public static final int REMOVE_RED = 0xFFC62828;

    /** أحجام جاهزة للصورة/الفيديو/العنصر: ملء، نصف، ربع، داخل صورة، أصلي. */
    public static final String[] PRESET_SIZES = {"full", "half", "quarter", "pip", "original"};
    public static final String[] PRESET_SIZE_LABELS = {"ملء الشاشة", "نصف الشاشة", "ربع الشاشة", "صورة داخل صورة", "الحجم الأصلي"};
    /** يعيد {x,y,w,h} داخل مسرح stageW×stageH. */
    public static int[] presetRect(String mode, int stageW, int stageH, int curW, int curH) {
        if (mode == null) mode = "original";
        switch (mode) {
            case "full": return new int[]{0, 0, stageW, stageH};
            case "half": return new int[]{stageW / 4, stageH / 4, stageW / 2, stageH / 2};
            case "quarter": return new int[]{stageW / 4, stageH * 3 / 8, stageW / 2, stageH / 4};
            case "pip": return new int[]{stageW * 62 / 100, stageH * 68 / 100, stageW * 34 / 100, stageH * 19 / 100};
            default: {
                int w = Math.max(40, Math.min(curW, stageW));
                int h = Math.max(40, Math.min(curH, stageH));
                return new int[]{(stageW - w) / 2, (stageH - h) / 2, w, h};
            }
        }
    }

    public static final String[] ANIM_MODES = {"none", "fade", "slide", "pulse", "glow",
            "words", "lines", "typewriter", "wave", "bounce", "zoom", "fall"};
    public static final String[] ANIM_LABELS = {"بلا حركة", "تلاشٍ", "انزلاق", "نبض", "توهج",
            "كلمة كلمة", "سطرًا سطرًا", "آلة كاتبة", "تموّج", "قفز", "تكبير", "تساقط"};
    public static final String[] TRANSITION_MODES = {"fade", "curtain", "slide", "page", "cube", "portal", "none"};
    public static final String[] TRANSITION_LABELS = {"تلاشٍ", "ستارة", "انزلاق", "قلب صفحة", "مكعب", "بوابة ضوئية", "بلا انتقال"};
    public static final String[] TEXT_STYLES = {"normal", "bold", "italic", "underline", "shadow", "outline3d"};
    public static final String[] TEXT_STYLE_LABELS = {"عادي", "عريض", "مائل", "تحته خط", "ظل", "عنوان ثلاثي"};
    public static final String[] FIT_MODES = {"contain", "cover", "stretch"};
    public static final String[] FIT_LABELS = {"احتواء كامل", "ملء مع قص", "تمديد"};

    /** التالي في دورة، مع التفاف آمن. */
    public static String nextInCycle(String[] modes, String current) {
        if (modes == null || modes.length == 0) return current == null ? "" : current;
        for (int i = 0; i < modes.length; i++)
            if (modes[i].equals(current)) return modes[(i + 1) % modes.length];
        return modes[0];
    }
    public static String cycleLabel(String[] modes, String[] labels, String current) {
        if (modes != null && labels != null)
            for (int i = 0; i < Math.min(modes.length, labels.length); i++)
                if (modes[i].equals(current)) return labels[i];
        return current == null ? "" : current;
    }

    /** مواضع توزيع متساوية أفقيًا لعدد عناصر داخل عرض المسرح. */
    public static int[] distributeX(int count, int stageW, int itemW) {
        if (count <= 0) return new int[0];
        int[] xs = new int[count];
        if (count == 1) { xs[0] = Math.max(0, (stageW - itemW) / 2); return xs; }
        int gap = Math.max(0, (stageW - itemW) / (count - 1));
        for (int i = 0; i < count; i++) xs[i] = Math.min(stageW - itemW, i * gap);
        return xs;
    }

    /** إزاحة الشريط المتحرك: اتجاه وسرعة، تلتف داخل المدى. */
    public static int tickerOffset(long nowMs, int speed, boolean leftToRight, int span) {
        if (span <= 0) return 0;
        int step = Math.max(1, speed);
        long raw = (nowMs / (24 / step + 1)) % span;
        return leftToRight ? (int) (span - raw) : (int) raw;
    }

    /** أسماء الخطوط الـ39 بالعربية وتصنيفها، بترتيب FONT_FILES نفسه. */
    public static final String[][] FONT_ARABIC = {
        {"الإسكندرية", "حديث"}, {"المراعي", "حديث"}, {"أميري عريض", "نسخ"},
        {"أميري", "نسخ"}, {"أميري قرآن", "عثماني"}, {"عارف رقعة", "رقعة"},
        {"بالو", "حر"}, {"بلاكا", "كوفي"}, {"القاهرة", "حديث"},
        {"تشانغا", "حديث"}, {"ديجافو سانس", "مدمج"}, {"آلة كاتبة عربية", "كود"},
        {"المسيري", "حر"}, {"فري مونو", "كود"}, {"نسخ كلاسيكي", "نسخ"},
        {"گلزار", "نستعليق"}, {"هرمتان", "نسخ"}, {"آي بي إم بلكس", "حديث"},
        {"جمهورية", "حر"}, {"كاتبة", "ديواني"}, {"كوفام", "كوفي"},
        {"لاليزار", "حر"}, {"لطيف", "نسخ"}, {"ليمونادا", "حر"},
        {"مدى", "حديث"}, {"مرحى", "حر"}, {"مركزي", "نسخ"},
        {"ميرزا", "ثلث"}, {"نوتو كوفي", "كوفي"}, {"نوتو نسخ", "نسخ"},
        {"نوتو نستعليق", "نستعليق"}, {"نوتو سانس عربي", "حديث"}, {"رقّاص", "ديواني"},
        {"ريم كوفي", "كوفي"}, {"ريم فن", "كوفي"}, {"روبيك", "حديث"},
        {"شهرزاد", "عثماني"}, {"تجوّل", "حديث"}, {"فايبز", "ديواني"}
    };
    public static String fontArabicName(int index) {
        if (index < 0 || index >= FONT_ARABIC.length) return "";
        return FONT_ARABIC[index][0] + " — " + FONT_ARABIC[index][1];
    }

    /**
     * مكتبات Python المدمجة دون نت (محاكاة آمنة داخل التطبيق).
     * {الاسم، الوصف، كود اختبار سريع}. تنزيل PyPI الحقيقي يحتاج نت،
     * فلا يُدّعى هنا؛ هذه جاهزة قبل البث وتعمل دون انتظار.
     */
    public static final String[][] PYTHON_MODULES = {
        {"math", "حساب ومثلثات", "import math\nprint(math.sqrt(144))"},
        {"random", "عشوائي وسحب", "import random\nprint(random.randint(1, 6))"},
        {"statistics", "متوسط ووسيط", "import statistics\nprint(statistics.mean([2, 4, 6]))"},
        {"json", "بيانات JSON", "import json\nprint(json.dumps({'a': 1}))"},
        {"re", "أنماط نصية", "import re\nprint(re.findall(r'\\d+', 'a12b3'))"},
        {"datetime", "تاريخ ووقت", "import datetime\nprint(datetime.date(2026, 12, 25).year)"},
        {"collections", "عدّ وقوائم", "from collections import Counter\nprint(Counter('aba')['a'])"},
        {"itertools", "تركيبات وتكرار", "import itertools\nprint(list(itertools.islice(itertools.count(5), 3)))"},
        {"fractions", "كسور دقيقة", "from fractions import Fraction\nprint(Fraction(1, 2) + Fraction(1, 3))"},
        {"decimal", "عشري دقيق", "from decimal import Decimal\nprint(Decimal('0.1') + Decimal('0.2'))"},
        {"heapq", "أولويات", "import heapq\nprint(heapq.nsmallest(2, [5, 1, 4]))"},
        {"bisect", "بحث مرتب", "import bisect\nprint(bisect.bisect([1, 3, 5], 3))"},
        {"string", "حروف وأدوات نص", "import string\nprint(string.ascii_lowercase[:3])"},
        {"textwrap", "لفّ النص", "import textwrap\nprint(textwrap.shorten('hello world again', 8))"},
        {"calendar", "تقويم", "import calendar\nprint(calendar.monthrange(2026, 12)[1])"},
        {"base64", "ترميز", "import base64\nprint(base64.b64encode(b'hi').decode())"},
        {"hashlib", "بصمات", "import hashlib\nprint(len(hashlib.sha256(b'x').hexdigest()))"},
        {"functools", "تخزين مؤقت", "import functools\nprint(functools.reduce(lambda a, b: a + b, [1, 2, 3]))"},
        {"operator", "عمليات كدوال", "import operator\nprint(operator.add(2, 3))"},
        {"time", "وقت وتوقيت", "import time\nprint(time.strftime('%Y', time.gmtime(0)))"}
    };
    public static List<String[]> searchModules(String query) {
        List<String[]> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.US);
        for (String[] m : PYTHON_MODULES)
            if (q.isEmpty() || m[0].contains(q) || m[1].contains(query.trim())) out.add(m);
        return out;
    }
}

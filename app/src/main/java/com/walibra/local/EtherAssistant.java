package com.walibra.local;

import java.util.ArrayList;
import java.util.List;

/**
 * «إيتر — مساعدك الرسمي» داخل WALIBRA: مساعد البث الرئيسي في المرسل.
 * يعمل دون نت بقوالب واقتراحات محلية ذكية من موضوع وليد ونصوصه.
 * بصدق: ليس عقل إيتر الكامل، ولا يتصل بموقع إيتر أو أي أداة خارجية
 * دون مفاتيح ونت؛ الربط الحقيقي يحتاج مفتاح API وموافقة وليد.
 * كل اقتراح هنا نص يراجعه وليد ويوافق عليه قبل أي عرض أو نطق.
 */
public final class EtherAssistant {
    private EtherAssistant() {}

    public static final String TITLE = "إيتر — مساعدك الرسمي";
    public static final String HONESTY =
        "أنا إيتر مساعدك الرسمي داخل WALIBRA، أعمل دون نت بقوالب واقتراحات محلية من موضوعك ونصوصك. "
        + "بصدق: لست عقل إيتر الكامل، ولا أتصل بموقع إيتر أو أدوات خارجية دون مفاتيح ونت. "
        + "كل اقتراح تراجعه وتضغط «موافق» قبل أي عرض أو نطق؛ لا إرسال تلقائي أبدًا.";

    static String clean(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ");
    }

    /** تصنيف موضوع البث من كلمات وليد نفسه. */
    public static String topicKind(String topic) {
        String t = clean(topic);
        if (containsAny(t, "قرآن", "قران", "دين", "إسلام", "اسلام", "ذكر", "أذكار", "اذكار", "صلاة", "حديث", "فقه", "رمضان"))
            return "ديني";
        if (containsAny(t, "تقنية", "ذكاء", "برمجة", "حاسوب", "جوال", "تطبيق", "إلكترونيات", "الكترونيات", "روبوت"))
            return "تقني";
        if (containsAny(t, "كرة", "رياضة", "مباراة", "فريق", "هدف"))
            return "رياضي";
        if (containsAny(t, "طبخ", "وصفة", "أكل", "اكل", "مطبخ"))
            return "طبخ";
        if (containsAny(t, "درس", "تعليم", "مدرسة", "شرح", "لغة", "رياضيات", "علم"))
            return "تعليمي";
        if (containsAny(t, "قصة", "قصص", "حكاية", "شعر", "أدب", "ادب"))
            return "قصصي";
        if (containsAny(t, "مسابقة", "أسئلة", "اسئلة", "تحدي", "لعبة"))
            return "مسابقة";
        return "عام";
    }

    static boolean containsAny(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    /** تجهيز قبل البث: عبارات جاهزة من الموضوع. */
    public static List<String> preparePhrases(String topic) {
        String t = clean(topic);
        String name = t.isEmpty() ? "بثّنا اليوم" : t;
        List<String> o = new ArrayList<>();
        o.add("أهلًا وسهلًا بكم، بثّنا اليوم: " + name);
        switch (topicKind(t)) {
            case "ديني":
                o.add("نبدأ بذكر الله، شاركونا الأجر بكتابة ذكر في التعليقات");
                o.add("اكتبوا سؤالكم بهدوء، ونعرض ما نعرفه بمصدره دون فتوى شخصية");
                break;
            case "تقني":
                o.add("اليوم نشرح خطوة خطوة، جهّزوا أسئلتكم التقنية");
                o.add("جرّبوا معنا واكتبوا أين وقفتم، نساعدكم في التعليقات");
                break;
            case "رياضي":
                o.add("أجواء حماسية اليوم، من تشجعون؟ اكتبوا في التعليقات");
                o.add("توقعوا النتيجة قبل أن نبدأ، وأقرب توقع نكرّمه");
                break;
            case "طبخ":
                o.add("وصفتنا اليوم سهلة ولذيذة، جهّزوا المقادير معنا");
                o.add("اكتبوا من أي مدينة تتابعون، وما وصفتكم المفضلة؟");
                break;
            case "تعليمي":
                o.add("درس اليوم يبدأ الآن، ركّزوا وجهّزوا أسئلتكم");
                o.add("النقطة التالية مهمة، اكتبوها عندكم وشاركونا فهمكم");
                break;
            case "قصصي":
                o.add("قصتنا اليوم مشوقة، ابقوا معنا حتى النهاية");
                o.add("توقعوا ماذا سيحدث، واكتبوا توقعاتكم في التعليقات");
                break;
            case "مسابقة":
                o.add("مسابقتنا تبدأ الآن، أسرع إجابة صحيحة في التعليقات");
                o.add("استعدوا، السؤال التالي يقترب");
                break;
            default:
                o.add("شاركونا رأيكم في التعليقات، رأيكم يهمنا");
                o.add("أهلًا بالجدد، تابعوا الحساب واكتبوا من أين تتابعوننا");
        }
        o.add("شكرًا لدعمكم وتفاعلكم، شاركوا البث مع من تحبون");
        o.add("إلى اللقاء في بث قادم بإذن الله");
        return o;
    }

    /** تجهيز قبل البث: أسئلة للجمهور من الموضوع. */
    public static List<String> prepareQuestions(String topic) {
        String t = clean(topic);
        String name = t.isEmpty() ? "موضوع اليوم" : t;
        List<String> o = new ArrayList<>();
        o.add("ما رأيكم في " + name + "؟ اكتبوا رأيكم في التعليقات");
        switch (topicKind(t)) {
            case "ديني":
                o.add("ما الذكر الذي تحبون أن نبدأ به؟");
                o.add("ما الموضوع الديني الذي تريدونه في البث القادم؟");
                break;
            case "تقني":
                o.add("ما أصعب خطوة واجهتكم؟ اكتبوها ونشرحها معًا");
                o.add("هل جرّبتم هذا من قبل؟ نعم أم لا؟");
                break;
            case "رياضي":
                o.add("من تتوقعون أن يفوز اليوم؟");
                o.add("ما أجمل لحظة رياضية لا تنسونها؟");
                break;
            case "طبخ":
                o.add("ما المكوّن الذي لا تستغنون عنه في مطبخكم؟");
                o.add("هل تفضلون الحلو أم المالح؟");
                break;
            case "تعليمي":
                o.add("ما النقطة التي لم تتضح لكم بعد؟");
                o.add("من يستطيع شرح الفكرة بكلماته؟");
                break;
            case "قصصي":
                o.add("ماذا تتوقعون أن يحدث بعد ذلك؟");
                o.add("من الشخصية التي أعجبتكم أكثر؟ ولماذا؟");
                break;
            case "مسابقة":
                o.add("جاهزون للسؤال التالي؟ اكتبوا: جاهز");
                o.add("من يريد جولة أصعب؟");
                break;
            default:
                o.add("من أين تتابعوننا اليوم؟");
                o.add("ما الموضوع الذي تريدونه في البث القادم؟");
        }
        return o;
    }

    /** تجهيز قبل البث: استطلاع نعم/لا من الموضوع. */
    public static String preparePoll(String topic) {
        String t = clean(topic);
        String name = t.isEmpty() ? "موضوع اليوم" : t;
        return "استطلاع: هل أعجبكم " + name + "؟ اكتبوا نعم أو لا في التعليقات";
    }

    /** خطة تجهيز كاملة مرقمة للعرض على وليد قبل البث. */
    public static String preparePlan(String topic) {
        StringBuilder b = new StringBuilder();
        b.append("خطة إيتر قبل البث — الموضوع: ")
         .append(clean(topic).isEmpty() ? "عام" : clean(topic)).append("\n\n");
        b.append("العبارات:\n");
        int i = 1;
        for (String p : preparePhrases(topic)) b.append(i++).append(". ").append(p).append("\n");
        b.append("\nالأسئلة:\n");
        i = 1;
        for (String q : prepareQuestions(topic)) b.append(i++).append(". ").append(q).append("\n");
        b.append("\nالاستطلاع:\n").append(preparePoll(topic)).append("\n\n");
        b.append("اختر أي بند لمراجعته، ولا يُعرض ولا يُنطق شيء قبل موافقتك.");
        return b.toString();
    }

    /** ردود قصيرة مقترحة على تعليق مشاهد، بمراجعة وليد قبل العرض. */
    public static List<String> replySuggestions(String comment, String topic) {
        String c = clean(comment);
        List<String> o = new ArrayList<>(MoreImprovements.replySuggestions(c));
        if (containsAny(c, "متابع", "جديد", "أول مرة", "اول مرة"))
            o.add(0, "أهلًا بك بيننا، نوّرت البث، تابعنا ليصلك الجديد");
        if (containsAny(c, "هدية", "دعم", "وردة", "قلب"))
            o.add(0, "شكرًا جزيلًا لدعمك الجميل، بارك الله فيك");
        if (containsAny(c, "رابط", "أين", "اين", "كيف أصل", "كيف اصل"))
            o.add(0, "التفاصيل تظهر على الشاشة الآن، تابعنا خطوة خطوة");
        String t = clean(topic);
        if (!t.isEmpty()) o.add("بثّنا اليوم عن: " + t + "، شاركونا رأيكم");
        // إزالة التكرار مع حفظ الترتيب
        List<String> uniq = new ArrayList<>();
        for (String s : o) if (!uniq.contains(s)) uniq.add(s);
        return uniq;
    }

    /** تحريك البث عند الصمت، بحسب مدته والموضوع. */
    public static List<String> silenceMoves(String topic, long silentMs) {
        List<String> o = new ArrayList<>();
        o.add(preparePoll(topic));
        o.addAll(prepareQuestions(topic));
        o.add("أهلًا بالجدد 🌟 تابعوا الحساب واكتبوا من أين تتابعوننا");
        o.add("شاركوا البث مع من تحبون، واكتبوا رأيكم في التعليقات");
        if (silentMs >= 180_000) {
            o.add(0, "لحظة تفاعل: اكتبوا كلمة واحدة تصف يومكم");
            o.add("استعدوا، فقرة جديدة تبدأ الآن");
        }
        List<String> uniq = new ArrayList<>();
        for (String s : o) if (!uniq.contains(s)) uniq.add(s);
        return uniq;
    }

    public static String silenceNote(long silentMs) {
        long sec = Math.max(0, silentMs / 1000);
        if (sec < 60) return "البث يتحرك، لا صمت طويل بعد.";
        if (sec < 180) return "صمت منذ " + sec + " ثانية: سؤال أو استطلاع يحرك البث.";
        return "صمت طويل منذ " + (sec / 60) + " دقائق: استطلاع أو سؤال أو فقرة جديدة الآن.";
    }

    /** تلخيص بعد البث من سجل وليد الفعلي، دون أرقام مخترعة. */
    public static String afterSummary(String topic, String report, List<String> moments,
                                      List<String> audienceQueue, String segmentReminder) {
        StringBuilder b = new StringBuilder();
        b.append("تلخيص إيتر بعد البث");
        if (!clean(topic).isEmpty()) b.append(" — الموضوع: ").append(clean(topic));
        b.append("\n\n").append(report == null ? "" : report);
        b.append("\nأفضل اللحظات:\n");
        if (moments == null || moments.isEmpty()) b.append("لا لحظات محفوظة بعد.\n");
        else { int i = 1; for (String m : moments) b.append(i++).append(". ").append(m).append("\n"); }
        b.append("\nأسئلة بقيت دون عرض: ")
         .append(audienceQueue == null ? 0 : audienceQueue.size()).append("\n");
        if (segmentReminder != null && !segmentReminder.isEmpty())
            b.append(segmentReminder).append("\n");
        b.append("\nاقتراح إيتر للبث القادم: ابدأ بسؤال جمهور، واعرض استطلاعًا في أول خمس دقائق، ")
         .append("واختم بشكر وموعد واضح. كل ذلك بمراجعتك وموافقتك قبل العرض.");
        return b.toString();
    }

    public static String closingPhrase(String topic) {
        String t = clean(topic);
        return t.isEmpty()
            ? "شكرًا لحضوركم وتفاعلكم، إلى اللقاء في بث قادم بإذن الله"
            : "شكرًا لحضوركم في بث " + t + "، إلى اللقاء في بث قادم بإذن الله";
    }
}

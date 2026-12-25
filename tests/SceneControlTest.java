import com.walibra.local.SceneControl;
import com.walibra.local.SceneControl.ButtonCustomization;
import com.walibra.local.SceneControl.ButtonDef;
import com.walibra.local.SceneControl.ButtonLayout;
import com.walibra.local.SceneControl.ButtonSize;
import com.walibra.local.SceneControl.Element;
import com.walibra.local.SceneControl.ElementType;
import com.walibra.local.SceneControl.RemovalScope;
import com.walibra.local.SceneControl.SavedScenes;
import com.walibra.local.SceneControl.Scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * اختبارات JVM لمنطق التحكم بالمشهد والأزرار. التشغيل:
 *   javac -encoding UTF-8 -d /tmp/scene-test \
 *     app/src/main/java/com/walibra/local/SceneControl.java tests/SceneControlTest.java
 *   java -cp /tmp/scene-test SceneControlTest
 * تطبع passed/failed لكل فحص وملخصًا، وتخرج بكود غير صفري عند أي فشل.
 */
public class SceneControlTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("passed - " + name);
        } else {
            failed++;
            System.out.println("failed - " + name);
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

    private static List<String> ids(List<Element> elements) {
        List<String> result = new ArrayList<String>();
        for (Element element : elements) result.add(element.getId());
        return result;
    }

    private static List<String> buttonIds(List<ButtonDef> buttons) {
        List<String> result = new ArrayList<String>();
        for (ButtonDef button : buttons) result.add(button.getId());
        return result;
    }

    private static List<Element> sampleElements() {
        return new ArrayList<Element>(Arrays.asList(
                new Element("t1", ElementType.TEXT, "مرحبا"),
                new Element("v1", ElementType.VIDEO, "مقطع"),
                new Element("i1", ElementType.IMAGE, "صورة"),
                new Element("a1", ElementType.AUDIO, "صوت"),
                new Element("e1", ElementType.EMOJI, "🎉"),
                new Element("t2", ElementType.TEXT, "أهلا")));
    }

    private static List<ButtonDef> sampleButtons() {
        return Arrays.asList(
                new ButtonDef("send_text", "إرسال النص"),
                new ButtonDef("send_video", "إرسال فيديو"),
                new ButtonDef("clear_text", "مسح النصوص"),
                new ButtonDef("welcome", "ترحيب"),
                new ButtonDef("quiz", "سؤال وجواب"),
                new ButtonDef("scene1", "المشهد ١"));
    }

    public static void main(String[] args) {
        // --- إزالة التكرار مع إبقاء الأخير ---
        List<Element> dup = Arrays.asList(
                new Element("a", ElementType.TEXT, "قديم"),
                new Element("b", ElementType.IMAGE, "صورة"),
                new Element("a", ElementType.VIDEO, "جديد"),
                null,
                new Element("c", ElementType.AUDIO, "صوت"),
                new Element("b", ElementType.EMOJI, "أخير"));
        List<Element> deduped = SceneControl.dedupeKeepLast(dup);
        check("dedupe: keep last, at last position",
                ids(deduped).equals(Arrays.asList("a", "c", "b")));
        check("dedupe: last occurrence content wins",
                deduped.get(0).getType() == ElementType.VIDEO
                        && "جديد".equals(deduped.get(0).getLabel())
                        && deduped.get(2).getType() == ElementType.EMOJI);
        check("dedupe: null/empty input gives empty",
                SceneControl.dedupeKeepLast(null).isEmpty()
                        && SceneControl.dedupeKeepLast(new ArrayList<Element>()).isEmpty());
        check("dedupe: original list untouched", dup.size() == 6);
        checkThrows("element: blank id rejected",
                () -> new Element("  ", ElementType.TEXT));
        checkThrows("element: null type rejected",
                () -> new Element("x", null));
        check("element: id trimmed, null label becomes empty",
                "x".equals(new Element(" x ", ElementType.TEXT, null).getId())
                        && "".equals(new Element("x", ElementType.TEXT, null).getLabel()));

        // --- الإزالة المصنفة المنفصلة ---
        List<Element> sample = sampleElements();
        check("remove text only",
                ids(SceneControl.removeByScope(sample, RemovalScope.TEXT))
                        .equals(Arrays.asList("v1", "i1", "a1", "e1")));
        check("remove video only",
                ids(SceneControl.removeByScope(sample, RemovalScope.VIDEO))
                        .equals(Arrays.asList("t1", "i1", "a1", "e1", "t2")));
        check("remove image only",
                ids(SceneControl.removeByScope(sample, RemovalScope.IMAGE))
                        .equals(Arrays.asList("t1", "v1", "a1", "e1", "t2")));
        check("remove audio only",
                ids(SceneControl.removeByScope(sample, RemovalScope.AUDIO))
                        .equals(Arrays.asList("t1", "v1", "i1", "e1", "t2")));
        check("remove emoji only",
                ids(SceneControl.removeByScope(sample, RemovalScope.EMOJI))
                        .equals(Arrays.asList("t1", "v1", "i1", "a1", "t2")));
        check("remove all",
                SceneControl.removeByScope(sample, RemovalScope.ALL).isEmpty());
        check("remove: original untouched", sample.size() == 6);
        check("count by scope",
                SceneControl.countByScope(sample, RemovalScope.TEXT) == 2
                        && SceneControl.countByScope(sample, RemovalScope.ALL) == 6
                        && SceneControl.countByScope(null, RemovalScope.ALL) == 0);
        checkThrows("remove: null scope rejected (never means all)",
                () -> SceneControl.removeByScope(sample, null));
        check("scope parse: case/space tolerant, unknown null",
                RemovalScope.parse(" text ") == RemovalScope.TEXT
                        && RemovalScope.parse("ALL") == RemovalScope.ALL
                        && RemovalScope.parse("emoji") == RemovalScope.EMOJI
                        && RemovalScope.parse("everything") == null
                        && RemovalScope.parse(null) == null);
        check("scope matches",
                RemovalScope.ALL.matches(ElementType.AUDIO)
                        && RemovalScope.VIDEO.matches(ElementType.VIDEO)
                        && !RemovalScope.VIDEO.matches(ElementType.TEXT)
                        && !RemovalScope.VIDEO.matches(null));

        // --- Scene ---
        Scene scene = new Scene();
        scene.addAll(sampleElements());
        scene.add(new Element("t1", ElementType.TEXT, "مستبدل"));
        check("scene: add existing id replaces and moves to end",
                scene.size() == 6
                        && ids(scene.getElements())
                                .equals(Arrays.asList("v1", "i1", "a1", "e1", "t2", "t1"))
                        && "مستبدل".equals(scene.findById("t1").getLabel()));
        check("scene: remove by scope returns count",
                scene.remove(RemovalScope.TEXT) == 2 && scene.size() == 4
                        && !scene.contains("t2") && scene.contains("v1"));
        check("scene: removeById",
                scene.removeById("v1") && !scene.removeById("v1")
                        && !scene.removeById(null));
        check("scene: remove ALL empties",
                scene.remove(RemovalScope.ALL) == 3 && scene.isEmpty());

        // --- التطبيع والبحث العربي ---
        check("normalize: diacritics and tatweel stripped",
                "مرحبا".equals(SceneControl.normalizeArabic("مَرْحَبًا"))
                        && "مرحبا".equals(SceneControl.normalizeArabic("مرحبـــا")));
        check("normalize: alef forms unified",
                "ارسال".equals(SceneControl.normalizeArabic("إرسال"))
                        && "امن".equals(SceneControl.normalizeArabic("آمن")));
        check("normalize: teh marbuta and alef maksura",
                "مدرسه".equals(SceneControl.normalizeArabic("مدرسة"))
                        && "علي".equals(SceneControl.normalizeArabic("على")));
        check("normalize: arabic digits, latin case, spaces",
                "المشهد 12".equals(SceneControl.normalizeArabic("  المشهد   ١٢ "))
                        && "video".equals(SceneControl.normalizeArabic("VIDEO"))
                        && "".equals(SceneControl.normalizeArabic(null)));

        List<ButtonDef> buttons = sampleButtons();
        check("search: alef-insensitive arabic",
                buttonIds(SceneControl.searchButtons(buttons, "ارسال"))
                        .equals(Arrays.asList("send_text", "send_video")));
        check("search: diacritics in query ignored",
                buttonIds(SceneControl.searchButtons(buttons, "تَرْحِيب"))
                        .equals(Arrays.asList("welcome")));
        check("search: teh marbuta written as heh",
                buttonIds(SceneControl.searchButtons(buttons, "مسح النصوص"))
                        .equals(Arrays.asList("clear_text")));
        check("search: arabic digit matches latin digit query",
                buttonIds(SceneControl.searchButtons(buttons, "المشهد 1"))
                        .equals(Arrays.asList("scene1")));
        check("search: multi-word any order",
                buttonIds(SceneControl.searchButtons(buttons, "جواب سؤال"))
                        .equals(Arrays.asList("quiz")));
        check("search: empty query returns all in order",
                buttonIds(SceneControl.searchButtons(buttons, "  "))
                        .equals(buttonIds(buttons)));
        check("search: no match gives empty",
                SceneControl.searchButtons(buttons, "طائرة").isEmpty()
                        && SceneControl.searchButtons(null, "نص").isEmpty());
        List<ButtonDef> ranking = Arrays.asList(
                new ButtonDef("contains", "إرسال النص الآن"),
                new ButtonDef("exact", "نص"),
                new ButtonDef("prefix", "نص ترحيبي"));
        check("search: ranking exact > prefix > contains",
                buttonIds(SceneControl.searchButtons(ranking, "نص"))
                        .equals(Arrays.asList("exact", "prefix", "contains")));

        // --- تخصيص الأزرار: اسم/حجم/ترتيب/إخفاء ---
        ButtonLayout layout = new ButtonLayout();
        check("layout: defaults before customization",
                "إرسال النص".equals(layout.displayName(buttons.get(0)))
                        && layout.sizeOf("send_text") == ButtonSize.MEDIUM
                        && !layout.isHidden("send_text")
                        && buttonIds(layout.visibleButtons(buttons))
                                .equals(buttonIds(buttons)));
        layout.setName("send_text", "ابعث");
        layout.setSize("send_text", ButtonSize.LARGE);
        layout.hide("quiz");
        check("layout: custom name/size/hide applied",
                "ابعث".equals(layout.displayName(buttons.get(0)))
                        && layout.sizeOf("send_text") == ButtonSize.LARGE
                        && layout.isHidden("quiz")
                        && !buttonIds(layout.visibleButtons(buttons)).contains("quiz")
                        && buttonIds(layout.hiddenButtons(buttons))
                                .equals(Arrays.asList("quiz")));
        layout.setName("send_text", "  ");
        check("layout: blank custom name restores default label",
                "إرسال النص".equals(layout.displayName(buttons.get(0))));
        ButtonLayout renameOnly = new ButtonLayout();
        renameOnly.setName("scene1", "مشهدي");
        renameOnly.setSize("quiz", ButtonSize.SMALL);
        check("layout: name/size only customization does not reorder",
                buttonIds(renameOnly.visibleButtons(buttons)).equals(buttonIds(buttons))
                        && !renameOnly.get("scene1").isOrderSet());
        layout.setOrder("welcome", -1);
        check("layout: negative order brings button first",
                "welcome".equals(layout.visibleButtons(buttons).get(0).getId()));
        layout.applyOrder(Arrays.asList("quiz", "welcome", "send_text",
                "send_video", "clear_text", "scene1", "quiz"));
        check("layout: applyOrder assigns sequence, ignores repeats",
                layout.get("quiz").getOrder() == 0
                        && layout.get("welcome").getOrder() == 1
                        && layout.get("send_text").getOrder() == 2
                        && layout.get("scene1").getOrder() == 5);
        layout.show("quiz");
        check("layout: ordered visible after applyOrder+show",
                buttonIds(layout.visibleButtons(buttons)).equals(Arrays.asList(
                        "quiz", "welcome", "send_text",
                        "send_video", "clear_text", "scene1")));
        check("layout: search finds custom and default names",
                buttonIds(layout.search(buttons, "ترحيب", false))
                        .equals(Arrays.asList("welcome")));
        layout.setName("welcome", "أهلا وسهلا");
        check("layout: search by new custom name",
                buttonIds(layout.search(buttons, "اهلا", false))
                        .equals(Arrays.asList("welcome")));
        check("layout: search still finds old default name",
                buttonIds(layout.search(buttons, "ترحيب", false))
                        .equals(Arrays.asList("welcome")));
        layout.hide("welcome");
        check("layout: search excludes hidden unless asked",
                layout.search(buttons, "اهلا", false).isEmpty()
                        && buttonIds(layout.search(buttons, "اهلا", true))
                                .equals(Arrays.asList("welcome")));
        checkThrows("layout: blank button id rejected",
                () -> layout.setName(" ", "اسم"));
        checkThrows("customization: overlong name rejected",
                () -> new ButtonCustomization("b",
                        "اسمطويلجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجدا",
                        ButtonSize.MEDIUM, 0, false));
        check("size parse: unknown gives MEDIUM, scales ordered",
                ButtonSize.parse("huge") == ButtonSize.MEDIUM
                        && ButtonSize.parse(" large ") == ButtonSize.LARGE
                        && ButtonSize.SMALL.getScale() < ButtonSize.MEDIUM.getScale()
                        && ButtonSize.MEDIUM.getScale() < ButtonSize.LARGE.getScale());

        // --- التسلسل النصي الآمن للتخصيص ---
        ButtonLayout tricky = new ButtonLayout();
        tricky.put(new ButtonCustomization("btn|1", "اسم | فيه\nسطر \\ جديد",
                ButtonSize.SMALL, -3, true));
        tricky.put(new ButtonCustomization("عربي", "ترحيب\tبالضيوف",
                ButtonSize.LARGE, 5, false));
        tricky.put(ButtonCustomization.defaults("plain", 7));
        String serialized = tricky.serialize();
        ButtonLayout restored = ButtonLayout.deserialize(serialized);
        check("serialize: round trip with pipe/newline/backslash/tab/arabic",
                restored.size() == 3
                        && restored.get("btn|1").equals(tricky.get("btn|1"))
                        && restored.get("عربي").equals(tricky.get("عربي"))
                        && restored.get("plain").equals(tricky.get("plain")));
        check("serialize: one line per button plus header",
                serialized.split("\n", -1).length == 4
                        && serialized.startsWith("#walibra-buttons v1"));
        ButtonLayout tolerant = ButtonLayout.deserialize(
                "# تعليق\n\n"
                        + "a|أول|SMALL|1|0\n"
                        + "سطر تالف بلا حقول\n"
                        + "b|ثان|HUGE|ليس رقما|0\n"
                        + "c|ثالث|HUGE|2|yes\n"
                        + "a|أخير يفوز|LARGE|9|1\n"
                        + "|بلا معرف|SMALL|0|0\n");
        check("deserialize: tolerant, last duplicate wins, bad lines skipped",
                tolerant.size() == 2
                        && "أخير يفوز".equals(tolerant.get("a").getCustomName())
                        && tolerant.get("a").getSize() == ButtonSize.LARGE
                        && tolerant.get("a").isHidden()
                        && tolerant.get("c").getSize() == ButtonSize.MEDIUM
                        && tolerant.get("c").isHidden());
        check("deserialize: null/empty gives empty layout",
                ButtonLayout.deserialize(null).isEmpty()
                        && ButtonLayout.deserialize("").isEmpty());
        ButtonLayout unordered = new ButtonLayout();
        unordered.setName("scene1", "مشهدي");
        ButtonLayout unorderedRestored =
                ButtonLayout.deserialize(unordered.serialize());
        check("serialize: unset order round trips as unset",
                unorderedRestored.get("scene1").equals(unordered.get("scene1"))
                        && !unorderedRestored.get("scene1").isOrderSet()
                        && buttonIds(unorderedRestored.visibleButtons(buttons))
                                .equals(buttonIds(buttons)));

        // --- أسماء المشاهد المحفوظة ---
        SavedScenes scenes = new SavedScenes();
        check("scenes: add trims and collapses spaces",
                scenes.add("  مشهد   الترحيب ")
                        && scenes.list().equals(Arrays.asList("مشهد الترحيب")));
        check("scenes: duplicate after normalization rejected",
                !scenes.add("مشهد الترحيب")
                        && !scenes.add("مشهد الترحيب ")
                        && scenes.size() == 1);
        check("scenes: teh marbuta duplicate rejected",
                scenes.add("فقرة الأسئلة") && !scenes.add("فقره الاسئله"));
        check("scenes: blank/overlong rejected",
                !scenes.add("   ") && !scenes.add(null)
                        && !scenes.add("اسمطويلجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجداجدا"));
        check("scenes: contains/find normalized",
                scenes.contains("مشهد الترحيب")
                        && "فقرة الأسئلة".equals(scenes.find("فقره الاسئله"))
                        && !scenes.contains("غير موجود"));
        check("scenes: rename keeps position",
                scenes.rename("مشهد الترحيب", "الافتتاحية")
                        && scenes.list().equals(
                                Arrays.asList("الافتتاحية", "فقرة الأسئلة")));
        check("scenes: rename to existing or missing rejected",
                !scenes.rename("الافتتاحية", "فقرة الأسئلة")
                        && !scenes.rename("غير موجود", "جديد")
                        && scenes.size() == 2);
        check("scenes: rename to own variant allowed",
                scenes.rename("فقرة الأسئلة", "فقره الاسئله")
                        && "فقره الاسئله".equals(scenes.list().get(1)));
        check("scenes: remove normalized",
                scenes.remove("الافتتاحيه") && !scenes.remove("الافتتاحية")
                        && scenes.size() == 1);

        SavedScenes trickyScenes = new SavedScenes();
        trickyScenes.add("مشهد | خاص");
        trickyScenes.add("مشهد \\ ثان");
        String scenesText = trickyScenes.serialize();
        SavedScenes restoredScenes = SavedScenes.deserialize(scenesText);
        check("scenes serialize: round trip with pipe and backslash",
                restoredScenes.list().equals(trickyScenes.list()));
        SavedScenes tolerantScenes = SavedScenes.deserialize(
                "#walibra-scenes v1\n\nمشهد أ\nمشهد أ\nمشهد ب\n");
        check("scenes deserialize: blanks/comments/duplicates skipped",
                tolerantScenes.list().equals(Arrays.asList("مشهد أ", "مشهد ب")));
        check("scenes deserialize: null gives empty",
                SavedScenes.deserialize(null).isEmpty());

        System.out.println("passed=" + passed + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}

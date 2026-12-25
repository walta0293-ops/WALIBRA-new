package com.walibra.local;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * منطق تحكم بالمشهد والأزرار خالص (Pure Java — بدون أي اعتماد على Android).
 *
 * <p>يغطي خمسة أشياء:</p>
 * <ol>
 *   <li>إزالة تكرار معرفات العناصر مع إبقاء آخر ظهور لكل معرف
 *       ({@link #dedupeKeepLast(List)} وكلاس {@link Scene}).</li>
 *   <li>إزالة مصنّفة منفصلة حسب النوع: نص / فيديو / صورة / صوت / إيموجي / الكل
 *       ({@link RemovalScope} و{@link #removeByScope(List, RemovalScope)}).</li>
 *   <li>بحث أزرار بالعربية مع تطبيع (تشكيل، تطويل، صور الألف، ة/ه، ى/ي،
 *       الأرقام العربية) وترتيب نتائج: تطابق تام ثم بداية ثم احتواء
 *       ({@link #normalizeArabic(String)} و{@link #searchButtons(List, String)}).</li>
 *   <li>تخصيص الأزرار: اسم معروض، حجم، ترتيب، إخفاء/إظهار، مع تسلسل نصي آمن
 *       بالتهريب (escaping) يتحمل العربية و{@code |} والأسطر الجديدة
 *       ({@link ButtonLayout}).</li>
 *   <li>أسماء مشاهد محفوظة بلا تكرار (التكرار يُكشف بعد التطبيع العربي)
 *       مع تسلسل نصي ({@link SavedScenes}).</li>
 * </ol>
 *
 * <h2>صيغة تسلسل تخصيص الأزرار (سطر لكل زر)</h2>
 * <pre>
 * #walibra-buttons v1
 * buttonId|customName|SIZE|order|hidden
 * </pre>
 * <ul>
 *   <li>{@code SIZE}: ‏SMALL أو MEDIUM أو LARGE (غير المعروف يُقرأ MEDIUM).</li>
 *   <li>{@code order}: عدد صحيح (قد يكون سالبًا لتقديم الزر)، الأصغر أولًا؛
 *       وقد يكون فارغًا بمعنى «لم يُعيَّن ترتيب» فيبقى الزر في موضعه الأصلي
 *       (حتى لا يقفز زر غُيّر اسمه فقط إلى الأمام).</li>
 *   <li>{@code hidden}: ‏1 مخفي، 0 ظاهر (تُقبل أيضًا true/yes عند القراءة).</li>
 *   <li>التهريب داخل أي حقل: {@code \|} و{@code \\} و{@code \n} و{@code \r}
 *       و{@code \t}. القراءة متسامحة: الأسطر الفارغة والتي تبدأ بـ {@code #}
 *       والأسطر التالفة تُتجاهل، وعند تكرار معرف يفوز الأخير.</li>
 * </ul>
 *
 * <h2>صيغة تسلسل أسماء المشاهد (سطر لكل اسم)</h2>
 * <pre>
 * #walibra-scenes v1
 * اسم المشهد
 * </pre>
 * بنفس قواعد التهريب والتسامح عند القراءة.
 *
 * <p>هذه الكلاسات ليست آمنة للخيوط (not thread-safe)؛ تُستخدم من خيط واحد
 * (عادة خيط الواجهة).</p>
 */
public final class SceneControl {

    /** أقصى طول لاسم زر مخصص أو اسم مشهد محفوظ. */
    public static final int MAX_NAME_LENGTH = 60;
    /** أقصى عدد لأسماء المشاهد المحفوظة. */
    public static final int MAX_SAVED_SCENES = 100;

    private SceneControl() {
    }

    // ------------------------------------------------------------------
    // أنواع العناصر ونطاق الإزالة
    // ------------------------------------------------------------------

    /** نوع عنصر معروض في المشهد. */
    public enum ElementType {
        TEXT, VIDEO, IMAGE, AUDIO, EMOJI
    }

    /** نطاق إزالة مصنّف: نوع واحد فقط، أو الكل. */
    public enum RemovalScope {
        TEXT(ElementType.TEXT),
        VIDEO(ElementType.VIDEO),
        IMAGE(ElementType.IMAGE),
        AUDIO(ElementType.AUDIO),
        EMOJI(ElementType.EMOJI),
        ALL(null);

        private final ElementType type;

        RemovalScope(ElementType type) {
            this.type = type;
        }

        /** النوع المقابل، أو {@code null} لنطاق ALL. */
        public ElementType getType() {
            return type;
        }

        /** هل يشمل هذا النطاق إزالة عنصر من النوع المعطى؟ */
        public boolean matches(ElementType elementType) {
            return this == ALL || (elementType != null && type == elementType);
        }

        /**
         * يقرأ نطاقًا من نص مثل "text" أو "VIDEO" أو "all" (بلا حساسية لحالة
         * الأحرف، وتُتجاهل المسافات الطرفية). يعيد {@code null} لغير المعروف
         * حتى لا تتحول قيمة تالفة إلى إزالة شاملة بالخطأ.
         */
        public static RemovalScope parse(String text) {
            if (text == null) return null;
            String key = text.trim().toUpperCase(Locale.ROOT);
            for (RemovalScope scope : values()) {
                if (scope.name().equals(key)) return scope;
            }
            return null;
        }
    }

    /** عنصر مشهد واحد: معرف فريد، نوع، ووصف/محتوى نصي اختياري. */
    public static final class Element {
        private final String id;
        private final ElementType type;
        private final String label;

        public Element(String id, ElementType type, String label) {
            if (id == null || id.trim().isEmpty()) {
                throw new IllegalArgumentException("element id must not be blank");
            }
            if (type == null) {
                throw new IllegalArgumentException("element type must not be null");
            }
            this.id = id.trim();
            this.type = type;
            this.label = label == null ? "" : label;
        }

        public Element(String id, ElementType type) {
            this(id, type, "");
        }

        public String getId() {
            return id;
        }

        public ElementType getType() {
            return type;
        }

        public String getLabel() {
            return label;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Element)) return false;
            Element that = (Element) other;
            return id.equals(that.id) && type == that.type && label.equals(that.label);
        }

        @Override
        public int hashCode() {
            return (id.hashCode() * 31 + type.hashCode()) * 31 + label.hashCode();
        }

        @Override
        public String toString() {
            return "Element{" + id + "," + type + "," + label + "}";
        }
    }

    /**
     * يزيل تكرار المعرفات مع إبقاء آخر ظهور لكل معرف، وفي موضع آخر ظهور.
     * العناصر {@code null} تُتجاهل، والقائمة {@code null} تعطي قائمة فارغة.
     * لا تُعدَّل القائمة الأصلية.
     */
    public static List<Element> dedupeKeepLast(List<Element> elements) {
        Map<String, Element> byId = new LinkedHashMap<String, Element>();
        if (elements != null) {
            for (Element element : elements) {
                if (element == null) continue;
                // الحذف ثم الإدخال ينقل المعرف إلى موضع آخر ظهور له.
                byId.remove(element.getId());
                byId.put(element.getId(), element);
            }
        }
        return new ArrayList<Element>(byId.values());
    }

    /**
     * يعيد قائمة جديدة بلا العناصر التي يشملها نطاق الإزالة، محافظًا على
     * ترتيب الباقي. لا تُعدَّل القائمة الأصلية.
     *
     * @throws IllegalArgumentException إذا كان النطاق {@code null}
     *         (حتى لا تُفسَّر قيمة مفقودة على أنها إزالة الكل).
     */
    public static List<Element> removeByScope(List<Element> elements, RemovalScope scope) {
        if (scope == null) {
            throw new IllegalArgumentException("removal scope must not be null");
        }
        List<Element> result = new ArrayList<Element>();
        if (elements != null) {
            for (Element element : elements) {
                if (element == null) continue;
                if (!scope.matches(element.getType())) result.add(element);
            }
        }
        return result;
    }

    /** كم عنصرًا سيزيله هذا النطاق؟ (لمعاينة التأكيد قبل الحذف) */
    public static int countByScope(List<Element> elements, RemovalScope scope) {
        if (scope == null) {
            throw new IllegalArgumentException("removal scope must not be null");
        }
        int count = 0;
        if (elements != null) {
            for (Element element : elements) {
                if (element != null && scope.matches(element.getType())) count++;
            }
        }
        return count;
    }

    /** مشهد حي: عناصر بمعرفات فريدة، الإضافة بمعرف موجود تستبدل القديم. */
    public static final class Scene {
        private final Map<String, Element> byId = new LinkedHashMap<String, Element>();

        /** يضيف عنصرًا؛ إن وُجد معرفه استُبدل وانتقل إلى النهاية. */
        public void add(Element element) {
            if (element == null) return;
            byId.remove(element.getId());
            byId.put(element.getId(), element);
        }

        /** يضيف مجموعة مع إبقاء آخر ظهور لكل معرف داخلها ومع الموجود. */
        public void addAll(List<Element> elements) {
            if (elements == null) return;
            for (Element element : elements) add(element);
        }

        /** يزيل ما يشمله النطاق ويعيد عدد العناصر المزالة فعلًا. */
        public int remove(RemovalScope scope) {
            if (scope == null) {
                throw new IllegalArgumentException("removal scope must not be null");
            }
            int removed = 0;
            java.util.Iterator<Element> it = byId.values().iterator();
            while (it.hasNext()) {
                if (scope.matches(it.next().getType())) {
                    it.remove();
                    removed++;
                }
            }
            return removed;
        }

        /** يزيل عنصرًا بمعرفه؛ يعيد هل كان موجودًا. */
        public boolean removeById(String id) {
            return id != null && byId.remove(id.trim()) != null;
        }

        public Element findById(String id) {
            return id == null ? null : byId.get(id.trim());
        }

        public boolean contains(String id) {
            return findById(id) != null;
        }

        /** نسخة غير قابلة للتعديل بترتيب الإضافة/الاستبدال. */
        public List<Element> getElements() {
            return Collections.unmodifiableList(new ArrayList<Element>(byId.values()));
        }

        public int size() {
            return byId.size();
        }

        public boolean isEmpty() {
            return byId.isEmpty();
        }

        public void clear() {
            byId.clear();
        }
    }

    // ------------------------------------------------------------------
    // التطبيع والبحث العربي
    // ------------------------------------------------------------------

    /**
     * يطبّع نصًا للبحث والمقارنة العربية:
     * <ul>
     *   <li>يحذف التشكيل (U+064B..U+065F وU+0670) والتطويل (U+0640).</li>
     *   <li>يوحّد الألفات (أ إ آ ٱ) إلى ا، وة إلى ه، وى إلى ي، وؤ إلى و،
     *       وئ إلى ي.</li>
     *   <li>يحوّل الأرقام العربية (٠-٩ و۰-۹) إلى أرقام لاتينية.</li>
     *   <li>يحوّل اللاتيني إلى حروف صغيرة، ويضغط المسافات المتتالية
     *       ويقصّ الطرفين.</li>
     * </ul>
     * {@code null} يعطي نصًا فارغًا.
     */
    public static String normalizeArabic(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        boolean pendingSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= '\u064B' && c <= '\u065F') || c == '\u0670' || c == '\u0640') {
                continue; // تشكيل أو تطويل
            }
            switch (c) {
                case '\u0622': // آ
                case '\u0623': // أ
                case '\u0625': // إ
                case '\u0671': // ٱ
                    c = '\u0627'; // ا
                    break;
                case '\u0629': // ة
                    c = '\u0647'; // ه
                    break;
                case '\u0649': // ى
                case '\u0626': // ئ
                    c = '\u064A'; // ي
                    break;
                case '\u0624': // ؤ
                    c = '\u0648'; // و
                    break;
                default:
                    if (c >= '\u0660' && c <= '\u0669') {
                        c = (char) ('0' + (c - '\u0660'));
                    } else if (c >= '\u06F0' && c <= '\u06F9') {
                        c = (char) ('0' + (c - '\u06F0'));
                    }
                    break;
            }
            if (Character.isWhitespace(c)) {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(Character.toLowerCase(c));
        }
        return out.toString();
    }

    /** تعريف زر ثابت: معرف واسم افتراضي معروض. */
    public static final class ButtonDef {
        private final String id;
        private final String label;

        public ButtonDef(String id, String label) {
            if (id == null || id.trim().isEmpty()) {
                throw new IllegalArgumentException("button id must not be blank");
            }
            if (label == null || label.trim().isEmpty()) {
                throw new IllegalArgumentException("button label must not be blank");
            }
            this.id = id.trim();
            this.label = label.trim();
        }

        public String getId() {
            return id;
        }

        public String getLabel() {
            return label;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof ButtonDef)) return false;
            ButtonDef that = (ButtonDef) other;
            return id.equals(that.id) && label.equals(that.label);
        }

        @Override
        public int hashCode() {
            return id.hashCode() * 31 + label.hashCode();
        }

        @Override
        public String toString() {
            return "ButtonDef{" + id + "," + label + "}";
        }
    }

    /**
     * درجة مطابقة نص مُطبَّع لاستعلام مُطبَّع: 0 تطابق تام، 1 يبدأ به،
     * 2 يحتويه، 3 يحتوي كل كلماته بأي ترتيب، -1 لا مطابقة.
     */
    private static int matchRank(String normalizedText, String normalizedQuery) {
        if (normalizedQuery.isEmpty()) return 2;
        if (normalizedText.equals(normalizedQuery)) return 0;
        if (normalizedText.startsWith(normalizedQuery)) return 1;
        if (normalizedText.contains(normalizedQuery)) return 2;
        for (String token : normalizedQuery.split(" ")) {
            if (!token.isEmpty() && !normalizedText.contains(token)) return -1;
        }
        return 3;
    }

    /**
     * يبحث في أسماء الأزرار الافتراضية بالعربية المُطبَّعة. الاستعلام الفارغ
     * يعيد كل الأزرار بترتيبها الأصلي. النتائج مرتبة بدرجة المطابقة ثم
     * بالترتيب الأصلي.
     */
    public static List<ButtonDef> searchButtons(List<ButtonDef> buttons, String query) {
        List<ButtonDef> result = new ArrayList<ButtonDef>();
        if (buttons == null) return result;
        String normalizedQuery = normalizeArabic(query);
        if (normalizedQuery.isEmpty()) {
            for (ButtonDef button : buttons) {
                if (button != null) result.add(button);
            }
            return result;
        }
        final Map<ButtonDef, Integer> ranks = new LinkedHashMap<ButtonDef, Integer>();
        for (ButtonDef button : buttons) {
            if (button == null) continue;
            int rank = matchRank(normalizeArabic(button.getLabel()), normalizedQuery);
            if (rank >= 0) {
                ranks.put(button, rank);
                result.add(button);
            }
        }
        // فرز مستقر: يحافظ على الترتيب الأصلي داخل الدرجة الواحدة.
        Collections.sort(result, new Comparator<ButtonDef>() {
            @Override
            public int compare(ButtonDef a, ButtonDef b) {
                return ranks.get(a).compareTo(ranks.get(b));
            }
        });
        return result;
    }

    // ------------------------------------------------------------------
    // تخصيص الأزرار: اسم / حجم / ترتيب / إخفاء + تسلسل نصي آمن
    // ------------------------------------------------------------------

    /** حجم زر مع معامل قياس نسبي للواجهة. */
    public enum ButtonSize {
        SMALL(0.85f), MEDIUM(1.0f), LARGE(1.25f);

        private final float scale;

        ButtonSize(float scale) {
            this.scale = scale;
        }

        public float getScale() {
            return scale;
        }

        /** يقرأ حجمًا من نص؛ غير المعروف أو الفارغ يعطي MEDIUM. */
        public static ButtonSize parse(String text) {
            if (text == null) return MEDIUM;
            String key = text.trim().toUpperCase(Locale.ROOT);
            for (ButtonSize size : values()) {
                if (size.name().equals(key)) return size;
            }
            return MEDIUM;
        }
    }

    /** تخصيص زر واحد (غير قابل للتعديل؛ عدّل عبر withXxx أو ButtonLayout). */
    public static final class ButtonCustomization {
        private final String buttonId;
        private final String customName; // null = الاسم الافتراضي
        private final ButtonSize size;
        private final int order;
        private final boolean orderSet;
        private final boolean hidden;

        /** تخصيص بترتيب مُعيَّن صراحة. */
        public ButtonCustomization(String buttonId, String customName,
                                   ButtonSize size, int order, boolean hidden) {
            this(buttonId, customName, size, order, true, hidden);
        }

        private ButtonCustomization(String buttonId, String customName,
                                    ButtonSize size, int order, boolean orderSet,
                                    boolean hidden) {
            if (buttonId == null || buttonId.trim().isEmpty()) {
                throw new IllegalArgumentException("button id must not be blank");
            }
            this.buttonId = buttonId.trim();
            this.customName = cleanName(customName);
            this.size = size == null ? ButtonSize.MEDIUM : size;
            this.order = order;
            this.orderSet = orderSet;
            this.hidden = hidden;
        }

        /** تخصيص افتراضي بترتيب مُعيَّن: بلا اسم مخصص، حجم متوسط، ظاهر. */
        public static ButtonCustomization defaults(String buttonId, int order) {
            return new ButtonCustomization(buttonId, null, ButtonSize.MEDIUM, order, false);
        }

        /** تخصيص افتراضي بلا ترتيب مُعيَّن: يبقى الزر في موضعه الأصلي. */
        static ButtonCustomization defaultsUnordered(String buttonId) {
            return new ButtonCustomization(
                    buttonId, null, ButtonSize.MEDIUM, 0, false, false);
        }

        private static String cleanName(String name) {
            if (name == null) return null;
            String trimmed = name.trim();
            if (trimmed.isEmpty()) return null;
            if (trimmed.length() > MAX_NAME_LENGTH) {
                throw new IllegalArgumentException(
                        "custom name longer than " + MAX_NAME_LENGTH + " chars");
            }
            return trimmed;
        }

        public String getButtonId() {
            return buttonId;
        }

        /** الاسم المخصص أو {@code null} إن كان يُستخدم الافتراضي. */
        public String getCustomName() {
            return customName;
        }

        public boolean hasCustomName() {
            return customName != null;
        }

        public ButtonSize getSize() {
            return size;
        }

        public int getOrder() {
            return order;
        }

        /** هل عُيّن الترتيب صراحة؟ إن لم يُعيَّن يبقى الزر في موضعه الأصلي. */
        public boolean isOrderSet() {
            return orderSet;
        }

        public boolean isHidden() {
            return hidden;
        }

        public ButtonCustomization withName(String name) {
            return new ButtonCustomization(
                    buttonId, name, size, order, orderSet, hidden);
        }

        public ButtonCustomization withSize(ButtonSize newSize) {
            return new ButtonCustomization(
                    buttonId, customName, newSize, order, orderSet, hidden);
        }

        public ButtonCustomization withOrder(int newOrder) {
            return new ButtonCustomization(
                    buttonId, customName, size, newOrder, true, hidden);
        }

        public ButtonCustomization withHidden(boolean newHidden) {
            return new ButtonCustomization(
                    buttonId, customName, size, order, orderSet, newHidden);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof ButtonCustomization)) return false;
            ButtonCustomization that = (ButtonCustomization) other;
            return buttonId.equals(that.buttonId)
                    && (customName == null ? that.customName == null
                                            : customName.equals(that.customName))
                    && size == that.size && orderSet == that.orderSet
                    && (!orderSet || order == that.order) && hidden == that.hidden;
        }

        @Override
        public int hashCode() {
            int hash = buttonId.hashCode();
            hash = hash * 31 + (customName == null ? 0 : customName.hashCode());
            hash = hash * 31 + size.hashCode();
            hash = hash * 31 + (orderSet ? order : 0);
            hash = hash * 31 + (hidden ? 1 : 0);
            return hash;
        }

        @Override
        public String toString() {
            return "ButtonCustomization{" + buttonId + "," + customName + ","
                    + size + "," + (orderSet ? String.valueOf(order) : "-")
                    + "," + hidden + "}";
        }
    }

    /**
     * مجموعة تخصيصات الأزرار كلها، مع تطبيقها على تعريفات الأزرار
     * (ترتيب/إخفاء/اسم معروض/بحث) وتسلسلها نصيًا بأمان.
     */
    public static final class ButtonLayout {
        private final Map<String, ButtonCustomization> byId =
                new LinkedHashMap<String, ButtonCustomization>();

        /** التخصيص المحفوظ لزر، أو {@code null} إن لم يُخصص بعد. */
        public ButtonCustomization get(String buttonId) {
            return buttonId == null ? null : byId.get(buttonId.trim());
        }

        public boolean has(String buttonId) {
            return get(buttonId) != null;
        }

        public int size() {
            return byId.size();
        }

        public boolean isEmpty() {
            return byId.isEmpty();
        }

        public void clear() {
            byId.clear();
        }

        /** يحفظ تخصيصًا كاملًا (يستبدل أي تخصيص سابق لنفس الزر). */
        public void put(ButtonCustomization customization) {
            if (customization == null) return;
            byId.put(customization.getButtonId(), customization);
        }

        /** يزيل تخصيص زر فيعود لافتراضياته؛ يعيد هل كان موجودًا. */
        public boolean remove(String buttonId) {
            return buttonId != null && byId.remove(buttonId.trim()) != null;
        }

        private ButtonCustomization ensure(String buttonId) {
            if (buttonId == null || buttonId.trim().isEmpty()) {
                throw new IllegalArgumentException("button id must not be blank");
            }
            String id = buttonId.trim();
            ButtonCustomization existing = byId.get(id);
            if (existing == null) {
                // بلا ترتيب مُعيَّن: تغيير الاسم أو الحجم وحده لا ينقل الزر.
                existing = ButtonCustomization.defaultsUnordered(id);
                byId.put(id, existing);
            }
            return existing;
        }

        /** يعيّن الاسم المعروض؛ فارغ أو null يعيد الاسم الافتراضي. */
        public void setName(String buttonId, String name) {
            put(ensure(buttonId).withName(name));
        }

        public void setSize(String buttonId, ButtonSize size) {
            put(ensure(buttonId).withSize(size));
        }

        /** يعيّن موضع الترتيب (الأصغر أولًا؛ السالب يقدّم الزر). */
        public void setOrder(String buttonId, int order) {
            put(ensure(buttonId).withOrder(order));
        }

        public void setHidden(String buttonId, boolean hidden) {
            put(ensure(buttonId).withHidden(hidden));
        }

        public void hide(String buttonId) {
            setHidden(buttonId, true);
        }

        public void show(String buttonId) {
            setHidden(buttonId, false);
        }

        public boolean isHidden(String buttonId) {
            ButtonCustomization customization = get(buttonId);
            return customization != null && customization.isHidden();
        }

        /**
         * يفرض ترتيبًا كاملًا: يعطي المعرفات المذكورة ترتيب 0..n-1 بهذا
         * التسلسل (منشئًا تخصيصًا افتراضيًا لمن لا تخصيص له). المعرفات
         * المكررة تُتجاهل بعد أول مرة.
         */
        public void applyOrder(List<String> buttonIdsInOrder) {
            if (buttonIdsInOrder == null) return;
            int next = 0;
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (String buttonId : buttonIdsInOrder) {
                if (buttonId == null || buttonId.trim().isEmpty()) continue;
                String id = buttonId.trim();
                if (!seen.add(id)) continue;
                put(ensure(id).withOrder(next++));
            }
        }

        /** الاسم المعروض فعليًا: المخصص إن وُجد وإلا الافتراضي. */
        public String displayName(ButtonDef button) {
            if (button == null) return "";
            ButtonCustomization customization = get(button.getId());
            return customization != null && customization.hasCustomName()
                    ? customization.getCustomName()
                    : button.getLabel();
        }

        /** الحجم الفعلي لزر (MEDIUM إن لم يُخصص). */
        public ButtonSize sizeOf(String buttonId) {
            ButtonCustomization customization = get(buttonId);
            return customization == null ? ButtonSize.MEDIUM : customization.getSize();
        }

        /**
         * الأزرار مرتبة بتخصيصها: مفتاح الفرز هو الترتيب المُعيَّن صراحة
         * إن وُجد وإلا الموضع الأصلي في القائمة، والأصغر أولًا، والتعادل
         * يُحسم بالترتيب الأصلي (فرز مستقر). لإعادة ترتيب كاملة مرّر كل
         * المعرفات إلى {@link #applyOrder(List)}.
         */
        public List<ButtonDef> orderedButtons(List<ButtonDef> buttons, boolean includeHidden) {
            List<ButtonDef> result = new ArrayList<ButtonDef>();
            if (buttons == null) return result;
            final Map<ButtonDef, Integer> effectiveOrder =
                    new LinkedHashMap<ButtonDef, Integer>();
            for (int i = 0; i < buttons.size(); i++) {
                ButtonDef button = buttons.get(i);
                if (button == null) continue;
                ButtonCustomization customization = get(button.getId());
                if (!includeHidden && customization != null && customization.isHidden()) {
                    continue;
                }
                effectiveOrder.put(button,
                        customization != null && customization.isOrderSet()
                                ? customization.getOrder() : i);
                result.add(button);
            }
            Collections.sort(result, new Comparator<ButtonDef>() {
                @Override
                public int compare(ButtonDef a, ButtonDef b) {
                    return effectiveOrder.get(a).compareTo(effectiveOrder.get(b));
                }
            });
            return result;
        }

        /** الأزرار الظاهرة فقط، مرتبة. */
        public List<ButtonDef> visibleButtons(List<ButtonDef> buttons) {
            return orderedButtons(buttons, false);
        }

        /** الأزرار المخفية فقط، بترتيبها الأصلي. */
        public List<ButtonDef> hiddenButtons(List<ButtonDef> buttons) {
            List<ButtonDef> result = new ArrayList<ButtonDef>();
            if (buttons == null) return result;
            for (ButtonDef button : buttons) {
                if (button != null && isHidden(button.getId())) result.add(button);
            }
            return result;
        }

        /**
         * بحث عربي في الاسم المعروض والافتراضي معًا (فيُوجد الزر باسمه
         * القديم أو الجديد). الاستعلام الفارغ يعيد الكل بترتيب التخصيص.
         * النتائج مرتبة بدرجة المطابقة ثم بترتيب التخصيص.
         */
        public List<ButtonDef> search(List<ButtonDef> buttons, String query,
                                      boolean includeHidden) {
            List<ButtonDef> ordered = orderedButtons(buttons, includeHidden);
            String normalizedQuery = normalizeArabic(query);
            if (normalizedQuery.isEmpty()) return ordered;
            final Map<ButtonDef, Integer> ranks = new LinkedHashMap<ButtonDef, Integer>();
            List<ButtonDef> result = new ArrayList<ButtonDef>();
            for (ButtonDef button : ordered) {
                int rankDisplay = matchRank(
                        normalizeArabic(displayName(button)), normalizedQuery);
                int rankLabel = matchRank(
                        normalizeArabic(button.getLabel()), normalizedQuery);
                int rank = rankDisplay < 0 ? rankLabel
                        : (rankLabel < 0 ? rankDisplay : Math.min(rankDisplay, rankLabel));
                if (rank >= 0) {
                    ranks.put(button, rank);
                    result.add(button);
                }
            }
            Collections.sort(result, new Comparator<ButtonDef>() {
                @Override
                public int compare(ButtonDef a, ButtonDef b) {
                    return ranks.get(a).compareTo(ranks.get(b));
                }
            });
            return result;
        }

        /** كل التخصيصات المحفوظة (نسخة غير قابلة للتعديل). */
        public List<ButtonCustomization> getAll() {
            return Collections.unmodifiableList(
                    new ArrayList<ButtonCustomization>(byId.values()));
        }

        /** يسلّسل التخصيصات نصيًا بالصيغة الموثقة أعلى الكلاس. */
        public String serialize() {
            StringBuilder out = new StringBuilder("#walibra-buttons v1");
            for (ButtonCustomization customization : byId.values()) {
                out.append('\n')
                        .append(escape(customization.getButtonId())).append('|')
                        .append(escape(customization.hasCustomName()
                                ? customization.getCustomName() : "")).append('|')
                        .append(customization.getSize().name()).append('|')
                        .append(customization.isOrderSet()
                                ? String.valueOf(customization.getOrder()) : "")
                        .append('|')
                        .append(customization.isHidden() ? '1' : '0');
            }
            return out.toString();
        }

        /**
         * يقرأ تسلسلًا نصيًا بتسامح: {@code null} أو فارغ يعطي تخطيطًا
         * فارغًا، والأسطر التالفة تُتجاهل، وتكرار المعرف يفوز فيه الأخير،
         * والحجم غير المعروف يصبح MEDIUM. لا يرمي أبدًا بسبب محتوى تالف.
         */
        public static ButtonLayout deserialize(String text) {
            ButtonLayout layout = new ButtonLayout();
            if (text == null) return layout;
            for (String line : text.split("\n", -1)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                List<String> fields = splitEscaped(line);
                if (fields.size() != 5) continue;
                String id = fields.get(0).trim();
                if (id.isEmpty()) continue;
                String orderText = fields.get(3).trim();
                int order = 0;
                boolean orderSet = !orderText.isEmpty();
                if (orderSet) {
                    try {
                        order = Integer.parseInt(orderText);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                }
                String hiddenText = fields.get(4).trim().toLowerCase(Locale.ROOT);
                boolean hidden = hiddenText.equals("1") || hiddenText.equals("true")
                        || hiddenText.equals("yes");
                String name = fields.get(1);
                if (name.trim().length() > MAX_NAME_LENGTH) {
                    name = name.trim().substring(0, MAX_NAME_LENGTH);
                }
                try {
                    layout.put(new ButtonCustomization(id, name,
                            ButtonSize.parse(fields.get(2)), order, orderSet, hidden));
                } catch (IllegalArgumentException e) {
                    // سطر تالف واحد لا يُسقط بقية التخصيصات.
                }
            }
            return layout;
        }
    }

    // ------------------------------------------------------------------
    // أسماء المشاهد المحفوظة
    // ------------------------------------------------------------------

    /**
     * قائمة أسماء مشاهد محفوظة بترتيب الإضافة، بلا تكرار؛ يُكشف التكرار
     * بعد التطبيع العربي فلا يتعايش «مشهد الترحيب» و«مشهد الترحيب » أو
     * صورة ة/ه منه، ويبقى الاسم المعروض كما أُدخل أول مرة.
     */
    public static final class SavedScenes {
        // المفتاح: الاسم المُطبَّع، القيمة: الاسم المعروض.
        private final Map<String, String> byNormalized =
                new LinkedHashMap<String, String>();

        private static String cleanSceneName(String name) {
            if (name == null) return null;
            String cleaned = name.trim().replaceAll("\\s+", " ");
            if (cleaned.isEmpty() || cleaned.length() > MAX_NAME_LENGTH) return null;
            return cleaned;
        }

        /**
         * يحفظ اسم مشهد. يعيد {@code false} دون تغيير إن كان الاسم فارغًا
         * أو أطول من الحد أو مكررًا (بعد التطبيع) أو بلغت القائمة حدها.
         */
        public boolean add(String name) {
            String cleaned = cleanSceneName(name);
            if (cleaned == null) return false;
            String key = normalizeArabic(cleaned);
            if (key.isEmpty() || byNormalized.containsKey(key)) return false;
            if (byNormalized.size() >= MAX_SAVED_SCENES) return false;
            byNormalized.put(key, cleaned);
            return true;
        }

        /** هل الاسم محفوظ؟ (المقارنة بعد التطبيع العربي) */
        public boolean contains(String name) {
            return name != null && byNormalized.containsKey(normalizeArabic(name));
        }

        /** الاسم المعروض المحفوظ المطابق، أو {@code null}. */
        public String find(String name) {
            return name == null ? null : byNormalized.get(normalizeArabic(name));
        }

        /** يحذف اسمًا (بعد التطبيع)؛ يعيد هل كان موجودًا. */
        public boolean remove(String name) {
            return name != null && byNormalized.remove(normalizeArabic(name)) != null;
        }

        /**
         * يعيد تسمية مشهد محفوظ محافظًا على موضعه. يعيد {@code false} دون
         * تغيير إن لم يوجد القديم أو كان الجديد فارغًا/طويلًا/مكررًا لاسم آخر.
         * إعادة التسمية لصورة أخرى من نفس الاسم (ة/ه مثلًا) مسموحة.
         */
        public boolean rename(String oldName, String newName) {
            if (oldName == null) return false;
            String oldKey = normalizeArabic(oldName);
            if (!byNormalized.containsKey(oldKey)) return false;
            String cleaned = cleanSceneName(newName);
            if (cleaned == null) return false;
            String newKey = normalizeArabic(cleaned);
            if (newKey.isEmpty()) return false;
            if (!newKey.equals(oldKey) && byNormalized.containsKey(newKey)) return false;
            // إعادة بناء للحفاظ على الموضع عند تغيّر المفتاح.
            Map<String, String> rebuilt = new LinkedHashMap<String, String>();
            for (Map.Entry<String, String> entry : byNormalized.entrySet()) {
                if (entry.getKey().equals(oldKey)) {
                    rebuilt.put(newKey, cleaned);
                } else {
                    rebuilt.put(entry.getKey(), entry.getValue());
                }
            }
            byNormalized.clear();
            byNormalized.putAll(rebuilt);
            return true;
        }

        /** الأسماء المعروضة بترتيب الحفظ (نسخة غير قابلة للتعديل). */
        public List<String> list() {
            return Collections.unmodifiableList(
                    new ArrayList<String>(byNormalized.values()));
        }

        public int size() {
            return byNormalized.size();
        }

        public boolean isEmpty() {
            return byNormalized.isEmpty();
        }

        public void clear() {
            byNormalized.clear();
        }

        /** يسلّسل الأسماء نصيًا: سطر مُهرَّب لكل اسم. */
        public String serialize() {
            StringBuilder out = new StringBuilder("#walibra-scenes v1");
            for (String name : byNormalized.values()) {
                out.append('\n').append(escape(name));
            }
            return out.toString();
        }

        /**
         * يقرأ تسلسلًا نصيًا بتسامح: الأسطر الفارغة والتعليقات والتالفة
         * والمكررة (بعد التطبيع) تُتجاهل، ولا يرمي أبدًا بسبب محتوى تالف.
         */
        public static SavedScenes deserialize(String text) {
            SavedScenes scenes = new SavedScenes();
            if (text == null) return scenes;
            for (String line : text.split("\n", -1)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                scenes.add(unescape(line));
            }
            return scenes;
        }
    }

    // ------------------------------------------------------------------
    // التهريب النصي الآمن (مشترك بين التسلسلين)
    // ------------------------------------------------------------------

    /** يهرّب {@code \} و{@code |} والسطر الجديد ورجوع العربة والتاب. */
    static String escape(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\': out.append("\\\\"); break;
                case '|': out.append("\\|"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default: out.append(c); break;
            }
        }
        return out.toString();
    }

    /** يفك التهريب؛ تسلسل غير معروف يعطي الحرف نفسه، والشرطة الأخيرة تبقى. */
    static String unescape(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(++i);
                switch (next) {
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    default: out.append(next); break;
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** يقسم سطرًا على {@code |} غير المُهرَّبة ويفك تهريب كل حقل. */
    static List<String> splitEscaped(String line) {
        List<String> fields = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                current.append(c).append(line.charAt(++i));
            } else if (c == '|') {
                fields.add(unescape(current.toString()));
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(unescape(current.toString()));
        return fields;
    }
}

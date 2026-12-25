package com.walibra.local;

import java.util.Arrays;

/**
 * إزالة خلفية متقدمة بمنطق نقي على {@code int[]} بصيغة ARGB مستقيمة
 * (straight alpha: ‏0xAARRGGBB) — بدون أي اعتماد على Android.
 *
 * <h2>الطريقة (ليست ML)</h2>
 * <ol>
 *   <li><b>فحص وضوح الخلفية:</b> تُقاس نعومة ألوان الحواف (نسبة الخطوات
 *       اللونية الصغيرة بين بكسلات الحافة المتجاورة ووسيطها). التدرّج
 *       السلس يمرّ لأن خطواته صغيرة رغم اتساع مداه، أما صورة بلا خلفية
 *       واضحة (ضجيج/رقعة شطرنج/مشهد مزدحم حتى الحواف) فتُعاد نسخة منها
 *       دون أي تعديل مع {@code backgroundDetected=false} — لا تُدمَّر.</li>
 *   <li><b>Flood fill متعدد البذور من كل الحواف</b> باتصال رباعي
 *       (لا قطري، حتى لا يتسرّب عبر الزوايا). يُقبل البكسل المرشّح فقط
 *       بشرطين معًا: خطوة لونية صغيرة من البكسل الأب (سماحية تكيّفية
 *       ترتفع مع ضجيج الحواف المقاس، فتتبع التدرّجات)، وقرب لونه من
 *       لوحة ألوان الحواف (سقف عالمي يمنع الزحف البطيء عبر تدرّج داخل
 *       الجسم). وهناك مسار زحف أضعف: خطوة صغيرة جدًا تسمح ببعد أكبر
 *       قليلًا عن اللوحة (ظلال/ملمس خفيف).</li>
 *   <li><b>حماية الداخل:</b> لا يُزال إلا المتصل بالحواف؛ منطقة داخلية
 *       بلون الخلفية محاطة بالجسم تبقى كما هي مهما شابهت الخلفية.</li>
 *   <li><b>تنعيم الحواف وإزالة الهالة:</b> في شريط حول الحدّ تُقدَّر
 *       ألفا البكسل بفكّ مزج لونه بين لون الخلفية المجاور ولون جسم
 *       مؤكد قريب (color unmixing)، ويُستعاد لون الجسم النقي بإزالة
 *       مساهمة الخلفية (decontamination)، مع منحنى feather بحسب
 *       المسافة من المنطقة المزالة.</li>
 * </ol>
 *
 * <h2>حدود صريحة</h2>
 * <ul>
 *   <li>هذا منطق لوني/اتصالي، ليس نموذج ذكاء اصطناعي: لا يفهم «شخصًا»
 *       أو «منتجًا». جسم يلامس الحافة بلون سلس قد يُؤكل من الحافة،
 *       وجسم بلون قريب جدًا من الخلفية قد يُزال (خصوصًا بقوة
 *       AGGRESSIVE)، وخلفية مزدحمة حتى الحواف تُرفض بأمان دون إزالة.</li>
 *   <li>حدود أمان: أقصى بعد {@link #MAX_DIMENSION} وأقصى بكسلات
 *       {@link #MAX_PIXELS}؛ على المستدعي تصغير الصور الكبيرة أولًا
 *       (وهو أسرع أيضًا). الذروة التقديرية للذاكرة نحو 14 بايت/بكسل
 *       شاملة المدخل والمخرج؛ انظر {@link #estimatePeakBytes}.</li>
 *   <li>المدخل لا يُعدَّل أبدًا. المخرج مصفوفة جديدة يملكها المستدعي.</li>
 *   <li>كل الدوال static وبلا حالة مشتركة: آمنة للخيوط.</li>
 * </ul>
 */
public final class BackgroundRemover {

    /** أقصى عرض أو ارتفاع مقبول (بكسل). */
    public static final int MAX_DIMENSION = 4096;
    /** أقصى عدد بكسلات مقبول (4 ميغابكسل؛ صغّر الصورة قبل الاستدعاء). */
    public static final int MAX_PIXELS = 4_194_304;
    /** أقصى نصف قطر تنعيم حواف. */
    public static final int MAX_FEATHER_RADIUS = 3;
    /** سقف ذروة الذاكرة التقديرية؛ يُرفض ما فوقه قبل أي تخصيص. */
    public static final long MAX_PEAK_BYTES = 64L * 1024 * 1024;

    private BackgroundRemover() { }

    /** قوة الإزالة: سماحية لون أكبر = إزالة أجرأ وخطر أكبر على الجسم. */
    public enum Strength {
        /** محافظة: تحمي جسمًا قريب اللون من الخلفية، قد تترك بقايا. */
        GENTLE(10, 1, 1),
        /** متوازنة: الافتراضية. */
        BALANCED(18, 2, 1),
        /** جريئة: للخلفيات المزعجة/الظلال، قد تأكل جسمًا مشابهًا. */
        AGGRESSIVE(30, 3, 2);

        final int baseStepTolerance;
        final int maxPaletteLevel;
        final int defaultFeatherRadius;

        Strength(int baseStepTolerance, int maxPaletteLevel, int defaultFeatherRadius) {
            this.baseStepTolerance = baseStepTolerance;
            this.maxPaletteLevel = maxPaletteLevel;
            this.defaultFeatherRadius = defaultFeatherRadius;
        }
    }

    /** خيارات الإزالة (غير قابلة للتعديل بعد الإنشاء). */
    public static final class Options {
        private final Strength strength;
        private final int featherRadius; // -1 = تلقائي من القوة
        private final boolean decontaminate;

        /**
         * @param strength قوة الإزالة (null تعني BALANCED)
         * @param featherRadius نصف قطر تنعيم الحواف 0..{@link #MAX_FEATHER_RADIUS}،
         *                      أو -1 لاختيار القوة الافتراضي
         * @param decontaminate فكّ مزج لون الحافة وإزالة هالة الخلفية
         *                      (يعمل حتى مع featherRadius=0 على البكسل
         *                      المجاور مباشرة للمنطقة المزالة)
         */
        public Options(Strength strength, int featherRadius, boolean decontaminate) {
            if (featherRadius < -1 || featherRadius > MAX_FEATHER_RADIUS) {
                throw new IllegalArgumentException(
                        "featherRadius must be -1.." + MAX_FEATHER_RADIUS
                                + ": " + featherRadius);
            }
            this.strength = strength == null ? Strength.BALANCED : strength;
            this.featherRadius = featherRadius;
            this.decontaminate = decontaminate;
        }

        /** BALANCED، تنعيم تلقائي، إزالة هالة مفعّلة. */
        public static Options defaults() {
            return new Options(Strength.BALANCED, -1, true);
        }

        public static Options of(Strength strength) {
            return new Options(strength, -1, true);
        }

        public Strength getStrength() { return strength; }
        /** القيمة المطلوبة؛ -1 تعني تلقائيًا. */
        public int getFeatherRadius() { return featherRadius; }
        /** نصف قطر التنعيم الفعلي بعد حلّ التلقائي. */
        public int getEffectiveFeatherRadius() {
            return featherRadius >= 0 ? featherRadius : strength.defaultFeatherRadius;
        }
        public boolean isDecontaminate() { return decontaminate; }
    }

    /** نتيجة الإزالة: بكسلات جديدة وأبعاد ونسب شفافية وتشخيص. */
    public static final class Result {
        private final int[] pixels;
        private final int width;
        private final int height;
        private final boolean backgroundDetected;
        private final double removedRatio;
        private final double transparentRatio;
        private final double semiTransparentRatio;
        private final double opaqueRatio;
        private final double borderSmoothFraction;

        private Result(int[] pixels, int width, int height,
                       boolean backgroundDetected, double removedRatio,
                       double borderSmoothFraction) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.backgroundDetected = backgroundDetected;
            this.removedRatio = removedRatio;
            this.borderSmoothFraction = borderSmoothFraction;
            long transparent = 0, semi = 0, opaque = 0;
            for (int p : pixels) {
                int a = p >>> 24;
                if (a == 0) transparent++;
                else if (a == 255) opaque++;
                else semi++;
            }
            double n = pixels.length;
            this.transparentRatio = transparent / n;
            this.semiTransparentRatio = semi / n;
            this.opaqueRatio = opaque / n;
        }

        /**
         * البكسلات الناتجة ARGB بنفس أبعاد المدخل. المصفوفة ملك
         * المستدعي (ليست نسخة دفاعية) ويجوز تعديلها.
         */
        public int[] getPixels() { return pixels; }
        public int getWidth() { return width; }
        public int getHeight() { return height; }
        /**
         * هل وُجدت خلفية واضحة وأُزيلت؟ عند false تكون البكسلات نسخة
         * مطابقة من المدخل (رفض آمن، لا تدمير).
         */
        public boolean isBackgroundDetected() { return backgroundDetected; }
        /** نسبة ما أزاله الـflood fill (0 عند الرفض الآمن). */
        public double getRemovedRatio() { return removedRatio; }
        /** نسبة البكسلات الشفافة تمامًا (ألفا 0) في الناتج. */
        public double getTransparentRatio() { return transparentRatio; }
        /** نسبة البكسلات نصف الشفافة (ألفا 1..254) في الناتج. */
        public double getSemiTransparentRatio() { return semiTransparentRatio; }
        /** نسبة البكسلات المعتمة تمامًا (ألفا 255) في الناتج. */
        public double getOpaqueRatio() { return opaqueRatio; }
        /** تشخيص: نسبة خطوات الحافة اللونية الصغيرة (0..1). */
        public double getBorderSmoothFraction() { return borderSmoothFraction; }
    }

    /**
     * تقدير ذروة الذاكرة بالبايت لصورة بهذه الأبعاد (شاملًا المدخل والمخرج).
     * يتشبّع عند Long.MAX_VALUE لأبعاد مصطنعة بدل أن يفيض لقيمة سالبة.
     */
    public static long estimatePeakBytes(int width, int height) {
        if (width <= 0 || height <= 0) return 0;
        long pixels = (long) width * height;
        if (pixels > (Long.MAX_VALUE - 65_536L) / 14L) return Long.MAX_VALUE;
        return 14L * pixels + 65_536L;
    }

    /** هل الأبعاد ضمن حدود الأمان؟ افحص قبل تخصيص مصفوفة البكسلات أصلًا. */
    public static boolean fitsLimits(int width, int height) {
        return width > 0 && height > 0
                && width <= MAX_DIMENSION && height <= MAX_DIMENSION
                && (long) width * height <= MAX_PIXELS
                && estimatePeakBytes(width, height) <= MAX_PEAK_BYTES;
    }

    /**
     * يرمي IllegalArgumentException إن تجاوزت الأبعاد حدود الأمان.
     * على المستدعي استدعاؤه قبل فكّ الصورة/تخصيص البكسلات وتصغيرها أولًا.
     */
    public static void validateDimensions(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                    "width/height must be positive: " + width + "x" + height);
        }
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) {
            throw new IllegalArgumentException(
                    "dimension exceeds " + MAX_DIMENSION + ": " + width + "x" + height
                            + " (downscale first)");
        }
        long pixels = (long) width * height;
        if (pixels > MAX_PIXELS) {
            throw new IllegalArgumentException(
                    "image too large: " + pixels + " pixels > " + MAX_PIXELS
                            + " (downscale first)");
        }
        long peak = estimatePeakBytes(width, height);
        if (peak > MAX_PEAK_BYTES) {
            throw new IllegalArgumentException(
                    "estimated peak memory " + peak + " > " + MAX_PEAK_BYTES
                            + " (downscale first)");
        }
    }

    /** إزالة بخيارات افتراضية. */
    public static Result removeBackground(int[] argb, int width, int height) {
        return removeBackground(argb, width, height, Options.defaults());
    }

    /** إزالة بقوة محددة وبقية الخيارات افتراضية. */
    public static Result removeBackground(int[] argb, int width, int height,
                                          Strength strength) {
        return removeBackground(argb, width, height, Options.of(strength));
    }

    /**
     * يزيل الخلفية المتصلة بالحواف.
     *
     * @param argb بكسلات ARGB مستقيمة الألفا، طولها width*height، لا تُعدَّل
     * @param options الخيارات (null تعني الافتراضية)
     * @throws IllegalArgumentException عند أبعاد/طول غير صالح أو تجاوز حدود الأمان
     */
    public static Result removeBackground(int[] argb, int width, int height,
                                          Options options) {
        validate(argb, width, height);
        if (options == null) options = Options.defaults();
        int n = width * height;

        // صغير جدًا للحكم على خلفية: رفض آمن.
        if (width < 3 || height < 3) {
            return new Result(argb.clone(), width, height, false, 0.0, 0.0);
        }

        Strength strength = options.getStrength();

        // --- إحصاء الحواف: نعومة الخطوات المتجاورة على المحيط ---
        int[] border = borderIndices(width, height);
        int[] steps = new int[border.length];
        int stepCount = 0;
        int smoothCount = 0;
        int smoothThreshold = strength.baseStepTolerance + 4;
        for (int i = 0; i < border.length; i++) {
            int a = argb[border[i]];
            int b = argb[border[(i + 1) % border.length]];
            int d = ((a >>> 24) < 16 || (b >>> 24) < 16) ? 0 : colorDistance(a, b);
            steps[stepCount++] = d;
            if (d <= smoothThreshold) smoothCount++;
        }
        double smoothFraction = (double) smoothCount / border.length;
        int[] sortedSteps = Arrays.copyOf(steps, stepCount);
        Arrays.sort(sortedSteps);
        int medianStep = sortedSteps[sortedSteps.length / 2];

        // بلا خلفية واضحة: لا ندمّر الصورة.
        if (smoothFraction < 0.55 || medianStep > 30) {
            return new Result(argb.clone(), width, height, false, 0.0, smoothFraction);
        }

        // سماحية تكيّفية: ترتفع مع ضجيج الحواف المقاس، بسقف.
        int stepTolerance = Math.min(
                strength.baseStepTolerance + (int) Math.round(medianStep * 0.75),
                (int) Math.round(strength.baseStepTolerance * 2.2));
        int creepStep = Math.max(4, (int) Math.round(stepTolerance * 0.4));

        // --- لوحة ألوان الحواف: مستوى قرب كل خانة لونية (4 بت/قناة) ---
        byte[] paletteLevel = paletteLevels(argb, border);

        // --- Flood fill متعدد البذور من الحواف ---
        byte[] removed = new byte[n];
        int[] queue = new int[n];
        int qHead = 0, qTail = 0;
        long removedCount = 0;

        // بكسلات شفافة أصلًا: مزالة، لكن الداخلية منها لا تبذر توسّعًا
        // (حتى لا تأكل منطقة داخلية محمية عبر ثقب شفاف).
        for (int i = 0; i < n; i++) {
            if ((argb[i] >>> 24) < 16 && !isBorder(i, width, height)) {
                removed[i] = 1;
                removedCount++;
            }
        }
        for (int idx : border) {
            if (removed[idx] == 0) {
                removed[idx] = 1;
                removedCount++;
                queue[qTail++] = idx;
            }
        }
        while (qHead < qTail) {
            int cur = queue[qHead++];
            int cx = cur % width;
            int cy = cur / width;
            int curColor = argb[cur];
            // جيران رباعيو الاتصال فقط.
            if (cx > 0) {
                int nb = cur - 1;
                if (removed[nb] == 0 && accepts(argb[nb], curColor,
                        paletteLevel, strength, stepTolerance, creepStep)) {
                    removed[nb] = 1; removedCount++; queue[qTail++] = nb;
                }
            }
            if (cx < width - 1) {
                int nb = cur + 1;
                if (removed[nb] == 0 && accepts(argb[nb], curColor,
                        paletteLevel, strength, stepTolerance, creepStep)) {
                    removed[nb] = 1; removedCount++; queue[qTail++] = nb;
                }
            }
            if (cy > 0) {
                int nb = cur - width;
                if (removed[nb] == 0 && accepts(argb[nb], curColor,
                        paletteLevel, strength, stepTolerance, creepStep)) {
                    removed[nb] = 1; removedCount++; queue[qTail++] = nb;
                }
            }
            if (cy < height - 1) {
                int nb = cur + width;
                if (removed[nb] == 0 && accepts(argb[nb], curColor,
                        paletteLevel, strength, stepTolerance, creepStep)) {
                    removed[nb] = 1; removedCount++; queue[qTail++] = nb;
                }
            }
        }

        double removedRatio = (double) removedCount / n;
        // كل شيء تقريبًا «خلفية» = غالبًا لا جسم أصلًا: رفض آمن.
        if (removedCount == 0 || removedRatio >= 0.999) {
            return new Result(argb.clone(), width, height, false, 0.0, smoothFraction);
        }

        // --- مسافة كل بكسل باقٍ من المنطقة المزالة (حتى حدّ الشريط) ---
        int feather = options.getEffectiveFeatherRadius();
        int band = Math.max(feather, options.isDecontaminate() ? 1 : 0);
        byte[] dist = new byte[n];
        Arrays.fill(dist, (byte) (band + 1)); // أكبر من الشريط = جسم مؤكد
        if (band > 0) {
            qHead = 0;
            qTail = 0;
            for (int i = 0; i < n; i++) {
                if (removed[i] == 1) {
                    dist[i] = 0;
                    queue[qTail++] = i;
                }
            }
            while (qHead < qTail) {
                int cur = queue[qHead++];
                int d = dist[cur];
                if (d >= band) continue;
                int cx = cur % width;
                int cy = cur / width;
                if (cx > 0 && removed[cur - 1] == 0 && dist[cur - 1] > d + 1) {
                    dist[cur - 1] = (byte) (d + 1); queue[qTail++] = cur - 1;
                }
                if (cx < width - 1 && removed[cur + 1] == 0 && dist[cur + 1] > d + 1) {
                    dist[cur + 1] = (byte) (d + 1); queue[qTail++] = cur + 1;
                }
                if (cy > 0 && removed[cur - width] == 0 && dist[cur - width] > d + 1) {
                    dist[cur - width] = (byte) (d + 1); queue[qTail++] = cur - width;
                }
                if (cy < height - 1 && removed[cur + width] == 0
                        && dist[cur + width] > d + 1) {
                    dist[cur + width] = (byte) (d + 1); queue[qTail++] = cur + width;
                }
            }
        }

        // --- بناء الناتج ---
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            if (removed[i] == 1) {
                out[i] = 0;
                continue;
            }
            int pixel = argb[i];
            int d = dist[i];
            if (band == 0 || d > band) {
                out[i] = pixel; // جسم مؤكد: كما هو تمامًا
                continue;
            }
            out[i] = edgePixel(argb, removed, dist, width, height, i, d,
                    feather, band, options.isDecontaminate());
        }

        return new Result(out, width, height, true, removedRatio, smoothFraction);
    }

    // ---------------------------------------------------------------- داخلي

    private static void validate(int[] argb, int width, int height) {
        if (argb == null) throw new IllegalArgumentException("argb == null");
        // كل حدود الأبعاد/الذاكرة قبل أي تخصيص داخل الإزالة.
        validateDimensions(width, height);
        long pixels = (long) width * height;
        if (argb.length != pixels) {
            throw new IllegalArgumentException(
                    "argb length " + argb.length + " != width*height " + pixels);
        }
    }

    private static boolean isBorder(int idx, int width, int height) {
        int x = idx % width;
        int y = idx / width;
        return x == 0 || y == 0 || x == width - 1 || y == height - 1;
    }

    /** مؤشرات المحيط بترتيب دوراني (كل بكسل حافة مرة واحدة). */
    private static int[] borderIndices(int width, int height) {
        int[] border = new int[2 * width + 2 * height - 4];
        int k = 0;
        for (int x = 0; x < width; x++) border[k++] = x;                    // أعلى
        for (int y = 1; y < height; y++) border[k++] = y * width + width - 1; // أيمن
        for (int x = width - 2; x >= 0; x--) border[k++] = (height - 1) * width + x; // أسفل
        for (int y = height - 2; y >= 1; y--) border[k++] = y * width;      // أيسر
        return border;
    }

    /** مسافة لونية موزونة (تقريب إدراكي) بين لونين، تُهمل الألفا. */
    private static int colorDistance(int a, int b) {
        int dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF);
        int dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF);
        int db = (a & 0xFF) - (b & 0xFF);
        return (int) Math.round(Math.sqrt(0.30 * dr * dr + 0.59 * dg * dg + 0.11 * db * db));
    }

    private static int binOf(int argb) {
        return ((((argb >> 16) & 0xFF) >> 4) << 8)
                | ((((argb >> 8) & 0xFF) >> 4) << 4)
                | ((argb & 0xFF) >> 4);
    }

    /**
     * مستوى قرب كل خانة لونية من لون حافة فعلي: 0 = لون حافة،
     * 1..4 = خانات مجاورة بمسافة تشيبيشيف، 127 = بعيد.
     * خانة = 16 درجة لونية، فالمستوى 2 يعني نحو 32-48 درجة/قناة.
     */
    private static byte[] paletteLevels(int[] argb, int[] border) {
        byte[] level = new byte[4096];
        Arrays.fill(level, (byte) 127);
        int[] queue = new int[4096];
        int qHead = 0, qTail = 0;
        for (int idx : border) {
            if ((argb[idx] >>> 24) < 16) continue;
            int bin = binOf(argb[idx]);
            if (level[bin] != 0) {
                level[bin] = 0;
                queue[qTail++] = bin;
            }
        }
        while (qHead < qTail) {
            int bin = queue[qHead++];
            int lv = level[bin];
            if (lv >= 4) continue;
            int r = (bin >> 8) & 0xF, g = (bin >> 4) & 0xF, b = bin & 0xF;
            for (int dr = -1; dr <= 1; dr++) {
                for (int dg = -1; dg <= 1; dg++) {
                    for (int db = -1; db <= 1; db++) {
                        if (dr == 0 && dg == 0 && db == 0) continue;
                        int nr = r + dr, ng = g + dg, nb = b + db;
                        if (nr < 0 || nr > 15 || ng < 0 || ng > 15 || nb < 0 || nb > 15) {
                            continue;
                        }
                        int nbin = (nr << 8) | (ng << 4) | nb;
                        if (level[nbin] > lv + 1) {
                            level[nbin] = (byte) (lv + 1);
                            queue[qTail++] = nbin;
                        }
                    }
                }
            }
        }
        return level;
    }

    /** هل يُقبل المرشّح خلفيةً انطلاقًا من البكسل الأب؟ */
    private static boolean accepts(int candidate, int parent, byte[] paletteLevel,
                                   Strength strength, int stepTolerance, int creepStep) {
        if ((candidate >>> 24) < 16) return true; // شفاف أصلًا
        int level = paletteLevel[binOf(candidate)];
        int step = colorDistance(candidate, parent);
        if (step <= stepTolerance && level <= strength.maxPaletteLevel) return true;
        // زحف تدرّج/ظل: خطوة صغيرة جدًا تسمح ببعد إضافي واحد عن اللوحة.
        return step <= creepStep && level <= strength.maxPaletteLevel + 1;
    }

    /**
     * بكسل في شريط الحافة: ألفا من منحنى feather وفكّ المزج (الأصغر
     * منهما)، ولون منقّى من هالة الخلفية عند نجاح فكّ المزج.
     */
    private static int edgePixel(int[] argb, byte[] removed, byte[] dist,
                                 int width, int height, int idx, int d,
                                 int feather, int band, boolean decontaminate) {
        int pixel = argb[idx];
        int origAlpha = pixel >>> 24;
        double factor = feather == 0 ? 1.0
                : Math.min(1.0, (d + 0.5) / (feather + 1.0));
        int rgb = pixel & 0x00FFFFFF;

        if (decontaminate) {
            int bg = nearestRemovedColor(argb, removed, width, height, idx, band + 1);
            int fg = nearestDefiniteForeground(argb, removed, dist,
                    width, height, idx, band + 2, band);
            if (bg != 0 && fg != 0) {
                double[] unmixed = unmix(pixel, bg, fg);
                if (unmixed != null) {
                    double matte = unmixed[0];
                    // بعيدًا عن الحدّ مباشرة لا نمحو بكسلًا بلون الخلفية:
                    // قد يكون منطقة داخلية محمية قرب حدّ رقيق.
                    if (d == 1 || matte >= 0.15) {
                        factor = Math.min(factor, matte);
                        rgb = matte < 0.08 ? (fg & 0x00FFFFFF)
                                : decontaminatedRgb(pixel, bg, matte);
                    }
                }
            } else if (bg != 0 && colorDistance(pixel, bg) <= 90) {
                // لا جسم مؤكد قريب (جسم رقيق): ادفع اللون بعيدًا عن
                // الخلفية بمقدار الألفا لتخفيف الهالة دون قلب اللون.
                rgb = pushAwayFromBackground(pixel, bg, Math.max(factor, 0.35));
            }
        }

        int alpha = (int) Math.round(origAlpha * factor);
        if (alpha <= 0) return 0;
        if (alpha > 255) alpha = 255;
        return (alpha << 24) | rgb;
    }

    /** أقرب لون خلفية مزالة ذي لون معنى، أو 0 إن لم يوجد (الألفا >= 16 فلا يصطدم بالأبيض -1). */
    private static int nearestRemovedColor(int[] argb, byte[] removed,
                                           int width, int height, int idx, int radius) {
        int cx = idx % width, cy = idx / width;
        int best = 0;
        int bestDistSq = Integer.MAX_VALUE;
        for (int y = Math.max(0, cy - radius); y <= Math.min(height - 1, cy + radius); y++) {
            for (int x = Math.max(0, cx - radius); x <= Math.min(width - 1, cx + radius); x++) {
                int i = y * width + x;
                if (removed[i] != 1 || (argb[i] >>> 24) < 16) continue;
                int dx = x - cx, dy = y - cy;
                int distSq = dx * dx + dy * dy;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = argb[i];
                }
            }
        }
        return best;
    }

    /** أقرب لون جسم مؤكد (خارج الشريط ومعتم)، أو 0 إن لم يوجد. */
    private static int nearestDefiniteForeground(int[] argb, byte[] removed, byte[] dist,
                                                 int width, int height, int idx,
                                                 int radius, int band) {
        int cx = idx % width, cy = idx / width;
        int best = 0;
        int bestDistSq = Integer.MAX_VALUE;
        for (int y = Math.max(0, cy - radius); y <= Math.min(height - 1, cy + radius); y++) {
            for (int x = Math.max(0, cx - radius); x <= Math.min(width - 1, cx + radius); x++) {
                int i = y * width + x;
                if (removed[i] == 1 || dist[i] <= band || (argb[i] >>> 24) < 200) continue;
                int dx = x - cx, dy = y - cy;
                int distSq = dx * dx + dy * dy;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = argb[i];
                }
            }
        }
        return best;
    }

    /**
     * فكّ مزج: يفترض لون البكسل C = ‏a*F + (1-a)*B ويحلّ a بالإسقاط.
     * يعيد {a} محصورة 0..1، أو null إن لم يكن اللون مزيجًا معقولًا
     * (بقايا كبيرة عن قطعة B-F أو تباين B/F ضعيف جدًا).
     */
    private static double[] unmix(int c, int bg, int fg) {
        double br = (bg >> 16) & 0xFF, bgG = (bg >> 8) & 0xFF, bb = bg & 0xFF;
        double fr = ((fg >> 16) & 0xFF) - br;
        double fgG = ((fg >> 8) & 0xFF) - bgG;
        double fb = (fg & 0xFF) - bb;
        double lenSq = fr * fr + fgG * fgG + fb * fb;
        if (lenSq < 40.0 * 40.0) return null;
        double cr = ((c >> 16) & 0xFF) - br;
        double cg = ((c >> 8) & 0xFF) - bgG;
        double cb = (c & 0xFF) - bb;
        double t = (cr * fr + cg * fgG + cb * fb) / lenSq;
        if (t < -0.05 || t > 1.05) return null;
        double rr = cr - t * fr, rg = cg - t * fgG, rb = cb - t * fb;
        double residual = Math.sqrt(rr * rr + rg * rg + rb * rb);
        if (residual > Math.max(18.0, 0.18 * Math.sqrt(lenSq))) return null;
        return new double[]{Math.max(0.0, Math.min(1.0, t))};
    }

    /** لون الجسم المستعاد: ‏F = (C - (1-a)*B) / a مع حصر 0..255. */
    private static int decontaminatedRgb(int c, int bg, double matte) {
        int r = clamp255((int) Math.round(
                (((c >> 16) & 0xFF) - (1.0 - matte) * ((bg >> 16) & 0xFF)) / matte));
        int g = clamp255((int) Math.round(
                (((c >> 8) & 0xFF) - (1.0 - matte) * ((bg >> 8) & 0xFF)) / matte));
        int b = clamp255((int) Math.round(
                ((c & 0xFF) - (1.0 - matte) * (bg & 0xFF)) / matte));
        return (r << 16) | (g << 8) | b;
    }

    private static int pushAwayFromBackground(int c, int bg, double factor) {
        int r = clamp255((int) Math.round(
                ((bg >> 16) & 0xFF) + (((c >> 16) & 0xFF) - ((bg >> 16) & 0xFF)) / factor));
        int g = clamp255((int) Math.round(
                ((bg >> 8) & 0xFF) + (((c >> 8) & 0xFF) - ((bg >> 8) & 0xFF)) / factor));
        int b = clamp255((int) Math.round(
                (bg & 0xFF) + ((c & 0xFF) - (bg & 0xFF)) / factor));
        return (r << 16) | (g << 8) | b;
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }
}

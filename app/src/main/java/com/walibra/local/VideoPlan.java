package com.walibra.local;

/**
 * خطة ضغط فيديو خالصة (Pure Java — بدون أي اعتماد على Android).
 *
 * <p>تقرّر: أبعاد الإخراج، معدّل بتات الفيديو، معدّل الإطارات، تقدير الحجم
 * الناتج، وهل يحتاج المصدر إلى ضغط أصلًا — إما بحسب جودة مطلوبة
 * (خفيفة/متوسطة/عالية) أو بحسب حجم مستهدف بالبايت.</p>
 *
 * <h2>القواعد</h2>
 * <ul>
 *   <li>لا تكبير أبدًا: أبعاد الإخراج لا تتجاوز أبعاد المصدر.</li>
 *   <li>الأبعاد زوجية دائمًا (شرط H.264 العملي)، ونسبة العرض محفوظة تقريبًا.</li>
 *   <li>حدود H.264 محافظة: أطول ضلع ≤ 1920، عدد البكسلات ≤ 1920×1088،
 *       معدّل البتات بين 64kbps و16Mbps، الإطارات ≤ 60.</li>
 *   <li>الأبعاد هي أبعاد الترميز (coded) كما في الملف؛ دوران العرض
 *       (rotation) يُحمل في الخطة ليضعه المنفّذ تلميحَ اتجاه في الحاوية.</li>
 *   <li>معدّل بتات المصدر المقصود به الفيديو وحده لا المجموع مع الصوت،
 *       وصفر يعني «غير معروف».</li>
 * </ul>
 *
 * <p>التقدير تقريبي بطبيعته (ترميز VBR): يفترض نسخ الصوت كما هو
 * (أو 96kbps إن وُجد صوت بمعدّل غير معروف) ويضيف 2٪ عبءَ حاوية.</p>
 */
public final class VideoPlan {

    /** جودة مستهدفة: سقف أطول ضلع، سقف إطارات، وبتات لكل بكسل/إطار. */
    public enum Quality {
        LIGHT(854, 24, 0.070, "خفيفة"),
        MEDIUM(1280, 30, 0.100, "متوسطة"),
        HIGH(1920, 30, 0.130, "عالية");

        public final int maxLongSide;
        public final int maxFrameRate;
        public final double bitsPerPixel;
        public final String arabicLabel;

        Quality(int maxLongSide, int maxFrameRate, double bitsPerPixel, String arabicLabel) {
            this.maxLongSide = maxLongSide;
            this.maxFrameRate = maxFrameRate;
            this.bitsPerPixel = bitsPerPixel;
            this.arabicLabel = arabicLabel;
        }
    }

    /** معلومات المصدر كما يقرؤها المنفّذ (مثلًا من MediaExtractor). */
    public static final class SourceInfo {
        public final int width;
        public final int height;
        /** المدة بالمللي ثانية؛ صفر = غير معروفة. */
        public final long durationMs;
        /** حجم الملف بالبايت؛ صفر = غير معروف. */
        public final long sizeBytes;
        /** معدّل بتات مسار الفيديو وحده؛ صفر = غير معروف. */
        public final int videoBitrateBps;
        /** إطارات/ثانية مقرّبة؛ صفر = غير معروفة (تُفترض 30). */
        public final int frameRate;
        /** معدّل بتات الصوت؛ صفر = غير معروف. */
        public final int audioBitrateBps;
        public final boolean hasAudio;
        /** دوران العرض: 0 أو 90 أو 180 أو 270 (يُطبَّع تلقائيًا). */
        public final int rotationDegrees;
        /** نوع ترميز الفيديو مثل video/avc؛ قد يكون null إن جُهل. */
        public final String videoMime;

        public SourceInfo(int width, int height, long durationMs, long sizeBytes,
                          int videoBitrateBps, int frameRate, int audioBitrateBps,
                          boolean hasAudio, int rotationDegrees, String videoMime) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("أبعاد الفيديو غير صالحة");
            }
            if (width > MAX_SOURCE_DIMENSION || height > MAX_SOURCE_DIMENSION
                    || (long) width * height > MAX_SOURCE_PIXELS) {
                throw new IllegalArgumentException(
                        "أبعاد الفيديو أكبر من الحد الآمن: " + width + "x" + height);
            }
            if (durationMs < 0 || sizeBytes < 0 || videoBitrateBps < 0
                    || frameRate < 0 || audioBitrateBps < 0) {
                throw new IllegalArgumentException("قيم مصدر الفيديو لا يجوز أن تكون سالبة");
            }
            if (durationMs > MAX_DURATION_MS || sizeBytes > MAX_SOURCE_SIZE_BYTES
                    || videoBitrateBps > MAX_SOURCE_VIDEO_BITRATE_BPS
                    || audioBitrateBps > MAX_SOURCE_AUDIO_BITRATE_BPS
                    || frameRate > MAX_SOURCE_FRAME_RATE) {
                throw new IllegalArgumentException("قيم مصدر الفيديو أكبر من الحد الآمن");
            }
            this.width = width;
            this.height = height;
            this.durationMs = durationMs;
            this.sizeBytes = sizeBytes;
            this.videoBitrateBps = videoBitrateBps;
            this.frameRate = frameRate;
            this.audioBitrateBps = audioBitrateBps;
            this.hasAudio = hasAudio;
            this.rotationDegrees = normalizeRotation(rotationDegrees);
            this.videoMime = videoMime;
        }

        /** منشئ مختصر عندما لا يُعرف إلا الأبعاد والمدة والحجم. */
        public SourceInfo(int width, int height, long durationMs, long sizeBytes) {
            this(width, height, durationMs, sizeBytes, 0, 0, 0, false, 0, null);
        }

        int assumedFrameRate() {
            return frameRate > 0 ? Math.min(frameRate, MAX_FRAME_RATE) : 30;
        }

        int assumedAudioBitrateBps() {
            if (!hasAudio) return 0;
            return audioBitrateBps > 0 ? audioBitrateBps : ASSUMED_AUDIO_BPS;
        }

        boolean isAvc() {
            return videoMime == null || "video/avc".equalsIgnoreCase(videoMime);
        }
    }

    /** حدود صلبة لمدخلات المصدر (بند 18): ملف مصطنع لا يفيض الحساب/الذاكرة. */
    public static final int MAX_SOURCE_DIMENSION = 16384;
    public static final long MAX_SOURCE_PIXELS = 7680L * 4320L;
    public static final long MAX_DURATION_MS = 24L * 60 * 60 * 1000;
    public static final long MAX_SOURCE_SIZE_BYTES = 16L * 1024 * 1024 * 1024;
    public static final int MAX_SOURCE_VIDEO_BITRATE_BPS = 200_000_000;
    public static final int MAX_SOURCE_AUDIO_BITRATE_BPS = 2_000_000;
    public static final int MAX_SOURCE_FRAME_RATE = 480;
    public static final int MIN_DIMENSION = 16;
    public static final int MAX_LONG_SIDE = 1920;
    public static final long MAX_PIXELS = 1920L * 1088L;
    public static final int MIN_VIDEO_BITRATE_BPS = 64_000;
    public static final int MAX_VIDEO_BITRATE_BPS = 16_000_000;
    public static final int MAX_FRAME_RATE = 60;
    public static final int ASSUMED_AUDIO_BPS = 96_000;
    /** عبء حاوية MP4 التقريبي فوق مجموع البتات. */
    public static final double CONTAINER_OVERHEAD = 1.02;

    /** أبعاد الإخراج (زوجية، بلا تكبير عن المصدر). */
    public final int width;
    public final int height;
    public final int videoBitrateBps;
    public final int frameRate;
    /** معدّل بتات الصوت المفترض في التقدير (يُنسخ كما هو عند التنفيذ). */
    public final int audioBitrateBps;
    public final long durationMs;
    public final int sourceWidth;
    public final int sourceHeight;
    public final long sourceSizeBytes;
    /** الحجم المتوقع بالبايت؛ صفر إن جُهلت المدة. */
    public final long estimatedSizeBytes;
    /** الحجم المستهدف بالبايت، أو صفر إن كانت الخطة بحسب الجودة. */
    public final long targetSizeBytes;
    /** الجودة المطلوبة، أو null إن كانت الخطة بحسب حجم مستهدف. */
    public final Quality quality;
    /** هل يستحق المصدر إعادة ترميز أصلًا؟ */
    public final boolean needsCompression;
    /** هل يبدو الحجم المستهدف قابلًا للبلوغ؟ (دائمًا true لخطط الجودة) */
    public final boolean targetReachable;
    public final int rotationDegrees;

    private VideoPlan(SourceInfo src, int width, int height, int videoBitrateBps,
                      int frameRate, long targetSizeBytes, Quality quality,
                      boolean needsCompression, boolean targetReachable) {
        this.width = width;
        this.height = height;
        this.videoBitrateBps = videoBitrateBps;
        this.frameRate = frameRate;
        this.audioBitrateBps = src.assumedAudioBitrateBps();
        this.durationMs = src.durationMs;
        this.sourceWidth = src.width;
        this.sourceHeight = src.height;
        this.sourceSizeBytes = src.sizeBytes;
        this.estimatedSizeBytes = estimateSizeBytes(
                src.durationMs, videoBitrateBps, this.audioBitrateBps);
        this.targetSizeBytes = targetSizeBytes;
        this.quality = quality;
        this.needsCompression = needsCompression;
        this.targetReachable = targetReachable;
        this.rotationDegrees = src.rotationDegrees;
    }

    private VideoPlan(VideoPlan other, boolean needsCompression) {
        this.width = other.width;
        this.height = other.height;
        this.videoBitrateBps = other.videoBitrateBps;
        this.frameRate = other.frameRate;
        this.audioBitrateBps = other.audioBitrateBps;
        this.durationMs = other.durationMs;
        this.sourceWidth = other.sourceWidth;
        this.sourceHeight = other.sourceHeight;
        this.sourceSizeBytes = other.sourceSizeBytes;
        this.estimatedSizeBytes = other.estimatedSizeBytes;
        this.targetSizeBytes = other.targetSizeBytes;
        this.quality = other.quality;
        this.needsCompression = needsCompression;
        this.targetReachable = other.targetReachable;
        this.rotationDegrees = other.rotationDegrees;
    }

    /** نسخة من الخطة تفرض إعادة الترميز حتى لو بدا المصدر صغيرًا بما يكفي. */
    public VideoPlan withForceReencode() {
        return needsCompression ? this : new VideoPlan(this, true);
    }

    // ---------- التخطيط بحسب الجودة ----------

    public static VideoPlan forQuality(SourceInfo src, Quality quality) {
        if (src == null) throw new IllegalArgumentException("معلومات المصدر مفقودة");
        if (quality == null) throw new IllegalArgumentException("الجودة المطلوبة مفقودة");

        int[] dims = scaleToLongSide(src.width, src.height, quality.maxLongSide);
        int fps = Math.min(src.assumedFrameRate(), quality.maxFrameRate);
        int bps = bitrateFor(dims[0], dims[1], fps, quality.bitsPerPixel);
        // لا فائدة من معدّل أعلى من معدّل المصدر نفسه.
        if (src.videoBitrateBps > 0) bps = Math.min(bps, src.videoBitrateBps);
        bps = clampBitrate(bps);

        boolean needs = needsCompression(src, dims[0], dims[1], fps, bps, 0);
        return new VideoPlan(src, dims[0], dims[1], bps, fps, 0, quality, needs, true);
    }

    // ---------- التخطيط بحسب حجم مستهدف ----------

    /**
     * خطة تبلغ {@code targetBytes} تقريبًا: تُحجز حصة الصوت وعبء الحاوية،
     * ويُختار أكبر بُعد يبقى عنده نصيب البكسل مقبولًا (≥0.085 بت/بكسل/إطار)،
     * فإن ضاقت الميزانية عن كل الأبعاد صغُر البعد ثم خُفّضت الإطارات.
     */
    public static VideoPlan forTargetSize(SourceInfo src, long targetBytes) {
        if (src == null) throw new IllegalArgumentException("معلومات المصدر مفقودة");
        if (targetBytes <= 0) throw new IllegalArgumentException("الحجم المستهدف يجب أن يكون موجبًا");
        if (targetBytes > MAX_SOURCE_SIZE_BYTES) {
            throw new IllegalArgumentException("الحجم المستهدف أكبر من الحد الآمن");
        }
        if (src.durationMs <= 0) {
            throw new IllegalArgumentException("لا يمكن التخطيط لحجم مستهدف دون معرفة مدة الفيديو");
        }

        double durationSec = src.durationMs / 1000.0;
        double totalBps = targetBytes * 8.0 / CONTAINER_OVERHEAD / durationSec;
        long budgetBps = Math.round(totalBps) - src.assumedAudioBitrateBps();

        // سقف الجدوى: لا نتجاوز ما تعطيه الجودة العالية ولا معدّل المصدر.
        int[] highDims = scaleToLongSide(src.width, src.height, Quality.HIGH.maxLongSide);
        int fps0 = Math.min(src.assumedFrameRate(), Quality.HIGH.maxFrameRate);
        int usefulCap = bitrateFor(highDims[0], highDims[1], fps0, Quality.HIGH.bitsPerPixel);
        if (src.videoBitrateBps > 0) usefulCap = Math.min(usefulCap, src.videoBitrateBps);

        boolean reachable = budgetBps >= MIN_VIDEO_BITRATE_BPS;
        int bps = (int) Math.max(MIN_VIDEO_BITRATE_BPS, Math.min(budgetBps, usefulCap));
        bps = clampBitrate(bps);

        // اختيار الأبعاد: أكبر مرشّح يبقى نصيب بكسلِه مقبولًا عند هذه الميزانية.
        final double minBitsPerPixel = 0.085;
        int sourceLong = Math.max(src.width, src.height);
        int[] ladder = {1920, 1600, 1280, 1024, 854, 720, 640, 480, 360, 256};
        int[] chosen = null;
        int[] smallest = null;
        // المرشّح الأول هو أبعاد المصدر نفسها (مقيّدة بحدود H.264) إن كانت دون السلم.
        int firstCap = Math.min(sourceLong, MAX_LONG_SIDE);
        for (int i = -1; i < ladder.length; i++) {
            int cap = (i < 0) ? firstCap : ladder[i];
            if (cap > sourceLong && i >= 0) continue;
            if (i >= 0 && cap >= firstCap) continue; // لا نكرّر مرشّح المصدر أو أكبر منه
            int[] dims = scaleToLongSide(src.width, src.height, cap);
            smallest = dims;
            double bpp = (double) bps / ((double) dims[0] * dims[1] * fps0);
            if (bpp >= minBitsPerPixel) {
                chosen = dims;
                break;
            }
        }
        int fps = fps0;
        if (chosen == null) {
            chosen = smallest;
            // ميزانية ضيقة جدًا: خفّض الإطارات ليرتفع نصيب كل إطار، بحد أدنى 12.
            double fpsForBpp = bps / ((double) chosen[0] * chosen[1] * minBitsPerPixel);
            fps = (int) Math.max(12, Math.min(fps0, Math.floor(fpsForBpp)));
        }

        boolean needs = needsCompression(src, chosen[0], chosen[1], fps, bps, targetBytes);
        VideoPlan plan = new VideoPlan(src, chosen[0], chosen[1], bps, fps,
                targetBytes, null, needs, reachable);
        // حتى لو بدت الميزانية كافية حسابيًا، التقدير النهائي هو الحكم.
        if (plan.estimatedSizeBytes > targetBytes * 1.05) {
            plan = new VideoPlan(src, chosen[0], chosen[1], bps, fps,
                    targetBytes, null, needs, false);
        }
        return plan;
    }

    // ---------- قرار الحاجة وتقدير الحجم ----------

    /**
     * هل يستحق المصدر الضغط لبلوغ حجم مستهدف؟ نعم إن تجاوز الحجمَ المستهدف،
     * أو كان ترميزه غير H.264 (لأجل التوافق)، أو كانت الخطة ستصغّر أبعاده
     * أو معدّله تصغيرًا ملموسًا.
     */
    public static boolean needsCompression(SourceInfo src, long targetBytes) {
        if (src == null) throw new IllegalArgumentException("معلومات المصدر مفقودة");
        if (targetBytes <= 0) throw new IllegalArgumentException("الحجم المستهدف يجب أن يكون موجبًا");
        if (targetBytes > MAX_SOURCE_SIZE_BYTES) {
            throw new IllegalArgumentException("الحجم المستهدف أكبر من الحد الآمن");
        }
        if (!src.isAvc()) return true;
        if (src.sizeBytes > 0) return src.sizeBytes > targetBytes * 1.02;
        // الحجم مجهول: قارن التقدير الحالي بالمستهدف إن عُرفت المدة والمعدّل.
        if (src.durationMs > 0 && src.videoBitrateBps > 0) {
            long estimated = estimateSizeBytes(src.durationMs, src.videoBitrateBps,
                    src.assumedAudioBitrateBps());
            return estimated > targetBytes * 1.02;
        }
        return true; // لا دليل على أنه صغير بما يكفي
    }

    private static boolean needsCompression(SourceInfo src, int outW, int outH,
                                            int outFps, int outBps, long targetBytes) {
        if (!src.isAvc()) return true;
        // خطة حجم مستهدف والمصدر يلائمه أصلًا: لا حاجة مهما كان معدّله.
        if (targetBytes > 0 && src.sizeBytes > 0 && src.sizeBytes <= targetBytes * 1.02) {
            return false;
        }
        int sourceLong = Math.max(src.width, src.height);
        int outLong = Math.max(outW, outH);
        if (outLong < sourceLong - 2) return true;
        if (outFps < src.assumedFrameRate() * 0.9) return true;
        if (src.videoBitrateBps > 0 && outBps < src.videoBitrateBps * 0.85) return true;
        if (targetBytes > 0 && src.sizeBytes > targetBytes * 1.02) return true;
        if (targetBytes == 0 && src.sizeBytes > 0 && src.durationMs > 0) {
            long estimated = estimateSizeBytes(src.durationMs, outBps,
                    src.assumedAudioBitrateBps());
            if (estimated < src.sizeBytes * 0.85) return true;
        }
        return false;
    }

    /** تقدير حجم ملف MP4 من المدة ومعدّلي الفيديو والصوت، مع عبء الحاوية. */
    public static long estimateSizeBytes(long durationMs, int videoBitrateBps, int audioBitrateBps) {
        if (durationMs <= 0 || videoBitrateBps < 0 || audioBitrateBps < 0) return 0;
        // تشبّع آمن بدل فيض: مدخلات مصطنعة ضخمة تعطي سقفًا لا قيمة سالبة/ملفوفة.
        long cappedDuration = Math.min(durationMs, MAX_DURATION_MS);
        double bytes = (Math.min(videoBitrateBps, MAX_SOURCE_VIDEO_BITRATE_BPS)
                + (double) Math.min(audioBitrateBps, MAX_SOURCE_AUDIO_BITRATE_BPS))
                * cappedDuration / 8000.0;
        double estimate = bytes * CONTAINER_OVERHEAD;
        if (!(estimate >= 0) || estimate > MAX_SOURCE_SIZE_BYTES) {
            return MAX_SOURCE_SIZE_BYTES;
        }
        return Math.round(estimate);
    }

    // ---------- أدوات الأبعاد والمعدّل ----------

    /**
     * تصغير (لا تكبير) بحيث لا يتجاوز أطول ضلع {@code maxLongSide} ولا يتجاوز
     * عدد البكسلات حدّ H.264، مع الحفاظ على نسبة العرض وأبعاد زوجية ≥16.
     *
     * @return مصفوفة {العرض، الارتفاع}
     */
    public static int[] scaleToLongSide(int width, int height, int maxLongSide) {
        if (width <= 0 || height <= 0 || maxLongSide <= 0) {
            throw new IllegalArgumentException("أبعاد غير صالحة للتصغير");
        }
        if (width > MAX_SOURCE_DIMENSION || height > MAX_SOURCE_DIMENSION
                || (long) width * height > MAX_SOURCE_PIXELS) {
            throw new IllegalArgumentException(
                    "أبعاد أكبر من الحد الآمن للتصغير: " + width + "x" + height);
        }
        int cap = Math.min(maxLongSide, MAX_LONG_SIDE);
        double scale = Math.min(1.0, (double) cap / Math.max(width, height));
        double pixels = (double) width * height * scale * scale;
        if (pixels > MAX_PIXELS) scale *= Math.sqrt((double) MAX_PIXELS / pixels);
        int w = evenAtLeast((int) Math.round(width * scale));
        int h = evenAtLeast((int) Math.round(height * scale));
        // التقريب للزوجي قد يدفع البكسلات فوق الحد قليلًا عند الحافة؛ أنقص الأطول.
        while ((long) w * h > MAX_PIXELS && (w > MIN_DIMENSION || h > MIN_DIMENSION)) {
            if (w >= h && w > MIN_DIMENSION) w -= 2;
            else if (h > MIN_DIMENSION) h -= 2;
            else break;
        }
        return new int[]{w, h};
    }

    /** أقرب عدد زوجي لا يقل عن الحد الأدنى لأبعاد H.264 العملية. */
    public static int evenAtLeast(int value) {
        if (value > MAX_LONG_SIDE) value = MAX_LONG_SIDE;
        int even = (value % 2 == 0) ? value : value - 1;
        return Math.max(MIN_DIMENSION, even);
    }

    static int bitrateFor(int width, int height, int frameRate, double bitsPerPixel) {
        double bps = (double) width * height * frameRate * bitsPerPixel;
        return clampBitrate((int) Math.round(bps / 1000.0) * 1000);
    }

    static int clampBitrate(int bps) {
        return Math.max(MIN_VIDEO_BITRATE_BPS, Math.min(MAX_VIDEO_BITRATE_BPS, bps));
    }

    static int normalizeRotation(int degrees) {
        int r = ((degrees % 360) + 360) % 360;
        // أقرب ربع دورة؛ ما عدا ذلك لا يقبله تلميح اتجاه MP4.
        return ((r + 45) / 90 % 4) * 90;
    }

    // ---------- وصف عربي للواجهة ----------

    /** سطر عربي واحد يلخّص الخطة لعرضه على المستخدم قبل البدء. */
    public String describeArabic() {
        StringBuilder sb = new StringBuilder();
        if (quality != null) sb.append("جودة ").append(quality.arabicLabel).append(": ");
        sb.append(width).append('×').append(height)
                .append("، ").append(frameRate).append(" إطار/ثانية")
                .append("، ").append(Math.round(videoBitrateBps / 1000.0)).append(" كيلوبت/ثانية");
        if (estimatedSizeBytes > 0) {
            sb.append("، الحجم المتوقع نحو ").append(formatBytesArabic(estimatedSizeBytes));
        }
        if (!needsCompression) sb.append(" — الفيديو صغير بما يكفي، لا حاجة للضغط");
        else if (!targetReachable) sb.append(" — تنبيه: الحجم المستهدف ضيّق جدًا وقد لا يُبلغ تمامًا");
        return sb.toString();
    }

    /** تنسيق حجم بالبايت بوحدات عربية مختصرة (أرقام لاتينية للوضوح). */
    public static String formatBytesArabic(long bytes) {
        if (bytes < 0) return "غير معروف";
        if (bytes < 1024) return bytes + " بايت";
        if (bytes < 1024L * 1024) return String.format(java.util.Locale.US, "%.0f كيلوبايت", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(java.util.Locale.US, "%.1f ميغابايت", bytes / (1024.0 * 1024));
        }
        return String.format(java.util.Locale.US, "%.2f غيغابايت", bytes / (1024.0 * 1024 * 1024));
    }

    @Override
    public String toString() {
        return "VideoPlan{" + width + "x" + height + "@" + frameRate
                + ", " + videoBitrateBps + "bps, est=" + estimatedSizeBytes
                + ", needs=" + needsCompression + "}";
    }
}

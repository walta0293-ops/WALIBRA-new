package com.walibra.local;

import android.content.Context;
import android.database.Cursor;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLExt;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.OpenableColumns;
import android.view.Surface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ضغط فيديو حقيقي داخل الجهاز: MediaExtractor + MediaCodec + MediaMuxer.
 *
 * <p>المسار: فكّ ترميز الفيديو إلى {@link SurfaceTexture}، رسم كل إطار بـGLES
 * إلى سطح إدخال مرمّز H.264 (التصغير يتم في GPU)، ونسخ مسار الصوت كما هو
 * إن كان AAC (وإلا يُسقَط الصوت ويُعلَّم ذلك في {@link Result#audioDropped}
 * بدل إفشال الضغط كله). الناتج MP4 دائمًا.</p>
 *
 * <h2>الاستعمال</h2>
 * <pre>
 * VideoPlan.SourceInfo info = VideoCompressor.probe(context, uri);
 * VideoPlan plan = VideoPlan.forQuality(info, VideoPlan.Quality.MEDIUM);
 * VideoCompressor.Handle handle = VideoCompressor.compress(context, uri, outFile, plan,
 *         new VideoCompressor.Listener() { ... });
 * // handle.cancel() للإلغاء
 * </pre>
 *
 * <h2>عقود مهمة</h2>
 * <ul>
 *   <li>كل نداءات {@link Listener} تأتي على خيط عامل خلفي، لا خيط الواجهة؛
 *       على الواجهة أن تنشرها بنفسها (runOnUiThread مثلًا).</li>
 *   <li>التقدم 0..100 متزايد لا يتراجع، أو ‎-1‎ إن جُهلت مدة الفيديو.</li>
 *   <li>يُكتب الناتج في ملف مؤقت بجوار الهدف ثم يُنقل إليه عند النجاح فقط؛
 *       عند الخطأ أو الإلغاء يُحذف المؤقت ولا يُمسّ ملف هدف سابق.</li>
 *   <li>إن قالت الخطة {@code needsCompression == false} نُسخ الملف كما هو
 *       دون إعادة ترميز ({@link Result#copiedWithoutReencode}).</li>
 *   <li>لا تعليق: كل انتظار dequeue بمهلة، ومهلة توقّف (لا إخراج 20 ثانية)
 *       وحدّ زمني كلي (دقيقتان + 8 أضعاف مدة الفيديو) ينهيان العمل بخطأ عربي.</li>
 *   <li>أبعاد الخطة قد تُنقَص قليلًا لتوافق محاذاة مرمّز الجهاز؛ الأبعاد
 *       الفعلية في {@link Result#width}/{@link Result#height}.</li>
 * </ul>
 */
public final class VideoCompressor {

    /** حدود صلبة للحجم (بند 18): لا قراءة/كتابة بلا سقف تملأ القرص/الذاكرة. */
    public static final long MAX_INPUT_BYTES = 512L * 1024 * 1024;
    public static final long MAX_OUTPUT_BYTES = 512L * 1024 * 1024;
    /** أصغر ناتج مقبول عند التحقق؛ أصغر منه ملف مقطوع/فارغ عمليًا. */
    public static final long MIN_OUTPUT_BYTES = 512;
    private static final int MAX_TRACKS = 64;
    private static final int MAX_AUDIO_SAMPLE_BYTES = 4 * 1024 * 1024;

    private VideoCompressor() {
    }

    /** نداءات التقدم والنتيجة؛ تأتي على خيط خلفي (انظر توثيق الصنف). */
    public interface Listener {
        /** 0..100، أو ‎-1‎ إن كانت المدة مجهولة. */
        void onProgress(int percent);

        void onSuccess(Result result);

        /** رسالة خطأ عربية جاهزة للعرض. */
        void onError(String arabicMessage);

        void onCancelled();
    }

    /** خطأ ضغط برسالة عربية جاهزة للعرض على المستخدم. */
    public static final class CompressException extends Exception {
        private static final long serialVersionUID = 1L;
        private final boolean cancelled;

        public CompressException(String arabicMessage) {
            super(arabicMessage);
            this.cancelled = false;
        }

        public CompressException(String arabicMessage, Throwable cause) {
            super(arabicMessage, cause);
            this.cancelled = false;
        }

        private CompressException(boolean cancelled) {
            super("أُلغي ضغط الفيديو");
            this.cancelled = cancelled;
        }

        static CompressException cancelled() {
            return new CompressException(true);
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    /** نتيجة نجاح الضغط (أو النسخ دون إعادة ترميز). */
    public static final class Result {
        public final File output;
        public final long inputBytes;
        public final long outputBytes;
        public final long durationMs;
        /** الأبعاد الفعلية للناتج (أبعاد المصدر عند النسخ دون ترميز). */
        public final int width;
        public final int height;
        public final int videoBitrateBps;
        public final int frameRate;
        /** true إن نُسخ الملف كما هو لأن الخطة رأت أن لا حاجة للضغط. */
        public final boolean copiedWithoutReencode;
        /** true إن نُسخ مسار الصوت كما هو إلى الناتج. */
        public final boolean audioCopied;
        /** true إن كان في المصدر صوت لكنه أُسقط (ترميز غير AAC مثلًا). */
        public final boolean audioDropped;
        public final long elapsedMs;

        Result(File output, long inputBytes, long outputBytes, long durationMs,
               int width, int height, int videoBitrateBps, int frameRate,
               boolean copiedWithoutReencode, boolean audioCopied, boolean audioDropped,
               long elapsedMs) {
            this.output = output;
            this.inputBytes = inputBytes;
            this.outputBytes = outputBytes;
            this.durationMs = durationMs;
            this.width = width;
            this.height = height;
            this.videoBitrateBps = videoBitrateBps;
            this.frameRate = frameRate;
            this.copiedWithoutReencode = copiedWithoutReencode;
            this.audioCopied = audioCopied;
            this.audioDropped = audioDropped;
            this.elapsedMs = elapsedMs;
        }
    }

    /** مقبض عمل جارٍ: إلغاء واستعلام عن الانتهاء. */
    public static final class Handle {
        private final AtomicBoolean cancelled;
        private final AtomicBoolean done;

        Handle(AtomicBoolean cancelled, AtomicBoolean done) {
            this.cancelled = cancelled;
            this.done = done;
        }

        /** طلب إلغاء؛ يصل {@link Listener#onCancelled()} عند توقّف العمل فعلًا. */
        public void cancel() {
            cancelled.set(true);
        }

        public boolean isDone() {
            return done.get();
        }

        public boolean isCancelled() {
            return cancelled.get();
        }
    }

    // ---------- الواجهة العامة ----------

    /** قراءة معلومات فيديو (أبعاد/مدة/حجم/معدّلات/دوران/ترميز) دون ضغط. */
    public static VideoPlan.SourceInfo probe(Context context, Uri input) throws CompressException {
        return probe(new UriSource(context, input)).info;
    }

    /** قراءة معلومات فيديو من ملف دون ضغط. */
    public static VideoPlan.SourceInfo probe(File input) throws CompressException {
        return probe(new FileSource(input)).info;
    }

    /** بدء الضغط في خيط خلفي؛ الإلغاء عبر المقبض المُرجَع. */
    public static Handle compress(Context context, Uri input, File output,
                                  VideoPlan plan, Listener listener) {
        return startAsync(new UriSource(context, input), output, plan, listener);
    }

    /** بدء الضغط في خيط خلفي من ملف؛ الإلغاء عبر المقبض المُرجَع. */
    public static Handle compress(File input, File output, VideoPlan plan, Listener listener) {
        return startAsync(new FileSource(input), output, plan, listener);
    }

    /**
     * ضغط متزامن على الخيط الحالي (لمن يدير خيوطه بنفسه).
     * يُنادى {@code listener.onProgress} فقط إن وُجد مستمع؛ النجاح قيمة مُرجَعة
     * والفشل استثناء. مقاطعة الخيط (interrupt) تُلغي العمل.
     */
    public static Result compressBlocking(Context context, Uri input, File output,
                                          VideoPlan plan, Listener listener)
            throws CompressException {
        return run(new UriSource(context, input), output, plan, listener, new AtomicBoolean(false));
    }

    /** ضغط متزامن من ملف؛ انظر {@link #compressBlocking(Context, Uri, File, VideoPlan, Listener)}. */
    public static Result compressBlocking(File input, File output, VideoPlan plan, Listener listener)
            throws CompressException {
        return run(new FileSource(input), output, plan, listener, new AtomicBoolean(false));
    }

    // ---------- تشغيل ----------

    private static Handle startAsync(final InputSource input, final File output,
                                     final VideoPlan plan, final Listener listener) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean done = new AtomicBoolean(false);
        Thread thread = new Thread(() -> {
            try {
                Result result = run(input, output, plan, listener, cancelled);
                fireSuccess(listener, result);
            } catch (CompressException e) {
                if (e.isCancelled()) fireCancelled(listener);
                else fireError(listener, e.getMessage());
            } catch (RuntimeException e) {
                fireError(listener, "حدث خطأ غير متوقع أثناء ضغط الفيديو: " + e.getMessage());
            } finally {
                done.set(true);
            }
        }, "walibra-video-compress");
        thread.setDaemon(true);
        thread.start();
        return new Handle(cancelled, done);
    }

    private static Result run(InputSource input, File output, VideoPlan plan,
                              Listener listener, AtomicBoolean cancelled)
            throws CompressException {
        if (plan == null) throw new CompressException("خطة الضغط مفقودة");
        if (output == null) throw new CompressException("ملف الإخراج مفقود");
        long startedMs = System.currentTimeMillis();

        File parent = output.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new CompressException("تعذّر إنشاء مجلد الإخراج");
        }
        if (input.isSameFile(output)) {
            throw new CompressException("ملف الإخراج هو نفسه ملف الإدخال؛ اختر اسمًا مختلفًا");
        }

        ProbeData probe = probe(input);
        if (probe.info.sizeBytes > MAX_INPUT_BYTES) {
            throw new CompressException("حجم الفيديو أكبر من الحد الآمن للضغط ("
                    + (MAX_INPUT_BYTES / (1024 * 1024)) + " ميغابايت)");
        }
        if (plan.needsCompression && plan.estimatedSizeBytes > MAX_OUTPUT_BYTES) {
            throw new CompressException("الحجم المتوقع للناتج أكبر من الحد الآمن");
        }
        File temp = new File(parent, output.getName() + ".walibra-part");
        if (temp.exists() && !temp.delete()) {
            throw new CompressException("تعذّر حذف ملف مؤقت قديم بجوار ملف الإخراج");
        }
        try {
            Result partial;
            if (!plan.needsCompression) {
                partial = copyAsIs(input, temp, probe, listener, cancelled, startedMs);
            } else {
                partial = new TranscodeJob(input, temp, plan, probe, listener, cancelled,
                        startedMs).execute();
            }
            // تحقق من الناتج قبل لمس الهدف: وجود/حجم/قابلية قراءة/حاوية/
            // أبعاد/مدة. عند الفشل يُحذف المؤقت ويبقى الأصل/الهدف كما هو.
            VideoPlan.SourceInfo verified = verifyOutput(temp, probe, partial);
            // استبدال بلا فقدان: الهدف السابق إلى نسخة احتياطية أولًا،
            // ولا تُحذف إلا بعد نجاح نقل المؤقت مكانه.
            File backup = new File(parent, output.getName() + ".walibra-backup");
            deleteQuietly(backup);
            boolean hadOutput = output.exists();
            if (hadOutput && !output.renameTo(backup)) {
                throw new CompressException("تعذّر استبدال ملف الإخراج الموجود");
            }
            if (!temp.renameTo(output)) {
                if (hadOutput) backup.renameTo(output); // استعادة الأصل
                throw new CompressException("تعذّر نقل الفيديو المضغوط إلى مكانه النهائي");
            }
            deleteQuietly(backup);
            fireProgress(listener, 100);
            long verifiedDuration = verified.durationMs > 0
                    ? verified.durationMs : partial.durationMs;
            return new Result(output, partial.inputBytes, output.length(), verifiedDuration,
                    partial.width, partial.height, partial.videoBitrateBps, partial.frameRate,
                    partial.copiedWithoutReencode, partial.audioCopied, partial.audioDropped,
                    System.currentTimeMillis() - startedMs);
        } catch (CompressException e) {
            deleteQuietly(temp);
            throw e;
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            throw new CompressException("حدث خطأ غير متوقع أثناء ضغط الفيديو: " + e.getMessage(), e);
        }
    }

    /** نسخ الملف كما هو عندما تقول الخطة إن لا حاجة لإعادة الترميز. */
    private static Result copyAsIs(InputSource input, File temp, ProbeData probe,
                                   Listener listener, AtomicBoolean cancelled, long startedMs)
            throws CompressException {
        long total = input.sizeBytes();
        long copied = 0;
        byte[] buffer = new byte[128 * 1024];
        try (InputStream in = input.openStream();
             OutputStream out = new FileOutputStream(temp)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                checkCancelled(cancelled);
                copied += read;
                if (copied > MAX_OUTPUT_BYTES) {
                    throw new CompressException("حجم الفيديو أكبر من الحد الآمن للنسخ");
                }
                out.write(buffer, 0, read);
                if (total > 0) fireProgress(listener, (int) Math.min(99, copied * 100 / total));
            }
            out.flush();
            if (out instanceof FileOutputStream) {
                ((FileOutputStream) out).getFD().sync();
            }
            if (total > 0 && copied != total) {
                throw new CompressException("نُسخ الفيديو ناقصًا؛ أُلغي الاستبدال");
            }
        } catch (IOException e) {
            throw new CompressException("تعذّرت قراءة الفيديو أو كتابة الناتج: " + e.getMessage(), e);
        }
        return new Result(temp, total > 0 ? total : copied, copied, probe.info.durationMs,
                probe.info.width, probe.info.height, probe.info.videoBitrateBps,
                probe.info.frameRate, true, probe.info.hasAudio, false,
                System.currentTimeMillis() - startedMs);
    }

    // ---------- التحقق من الناتج قبل الاستبدال (بند 20) ----------

    /**
     * فحوص ملف أساسية بلا Android: وجود، حجم ضمن [MIN,MAX]، قابلية قراءة،
     * وتوقيع حاوية MP4 (ftyp) عند توقّع MP4. يعيد وصف المشكلة أو null.
     */
    static String basicOutputProblem(File file, boolean expectMp4) {
        if (file == null || !file.isFile()) return "ملف الناتج غير موجود";
        long length = file.length();
        if (length < MIN_OUTPUT_BYTES) return "ملف الناتج صغير جدًا/مقطوع (" + length + " بايت)";
        if (length > MAX_OUTPUT_BYTES) return "ملف الناتج أكبر من الحد الآمن";
        if (!file.canRead()) return "ملف الناتج غير قابل للقراءة";
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] head = new byte[12];
            int read = 0;
            while (read < head.length) {
                int n = in.read(head, read, head.length - read);
                if (n < 0) break;
                read += n;
            }
            if (read < 8) return "تعذّرت قراءة بداية ملف الناتج";
            if (expectMp4 && !(head[4] == 'f' && head[5] == 't'
                    && head[6] == 'y' && head[7] == 'p')) {
                return "الناتج ليس حاوية MP4 صالحة (لا توقيع ftyp)";
            }
        } catch (IOException e) {
            return "تعذّرت قراءة ملف الناتج: " + e.getMessage();
        }
        return null;
    }

    /**
     * مقارنة منطقية خالصة بين الناتج المفحوص والمتوقع: حجم، أبعاد
     * (بتسامح محاذاة/دوران)، ومدة (بتسامح). يعيد وصف المشكلة أو null.
     */
    static String outputProblem(long outputBytes, VideoPlan.SourceInfo out,
                                int expectedWidth, int expectedHeight,
                                long sourceDurationMs, boolean copied,
                                long inputBytes) {
        boolean exactCopy = copied && inputBytes > 0 && outputBytes == inputBytes;
        if (outputBytes < MIN_OUTPUT_BYTES && !exactCopy) {
            return "ملف الناتج صغير جدًا/مقطوع";
        }
        if (outputBytes > MAX_OUTPUT_BYTES) return "ملف الناتج أكبر من الحد الآمن";
        if (out == null) return "تعذّر فحص الناتج";
        if (copied && inputBytes > 0 && outputBytes != inputBytes) {
            return "حجم النسخة لا يطابق الأصل";
        }
        boolean dimsOk = Math.abs(out.width - expectedWidth) <= 16
                && Math.abs(out.height - expectedHeight) <= 16;
        boolean swappedOk = Math.abs(out.width - expectedHeight) <= 16
                && Math.abs(out.height - expectedWidth) <= 16;
        if (!dimsOk && !swappedOk) {
            return "أبعاد الناتج " + out.width + "x" + out.height
                    + " لا تطابق المتوقع " + expectedWidth + "x" + expectedHeight;
        }
        if (sourceDurationMs > 0) {
            if (out.durationMs <= 0) return "مدة الناتج غير معروفة؛ قد يكون مقطوعًا";
            long tolerance = Math.max(2000, sourceDurationMs / 5);
            if (Math.abs(out.durationMs - sourceDurationMs) > tolerance) {
                return "مدة الناتج " + out.durationMs + "ms لا تطابق المصدر "
                        + sourceDurationMs + "ms";
            }
        }
        return null;
    }

    /** تحقق كامل: ملف + إعادة فحص بالمحلّل + مقارنة. فشل صريح عند أي مشكلة. */
    private static VideoPlan.SourceInfo verifyOutput(File temp, ProbeData source,
                                                     Result partial)
            throws CompressException {
        String basic = basicOutputProblem(temp, !partial.copiedWithoutReencode);
        if (basic != null && partial.copiedWithoutReencode
                && partial.inputBytes > 0 && temp.length() == partial.inputBytes
                && temp.length() < MIN_OUTPUT_BYTES) {
            basic = null; // نسخة مطابقة صغيرة أصلًا: الحجم وحده ليس عيبًا
        }
        if (basic != null) {
            throw new CompressException("فشل التحقق من الفيديو المضغوط: " + basic
                    + "؛ لم يُستبدل الأصل");
        }
        VideoPlan.SourceInfo out;
        try {
            out = probe(new FileSource(temp)).info;
        } catch (CompressException e) {
            throw new CompressException("فشل التحقق من الفيديو المضغوط: "
                    + e.getMessage() + "؛ لم يُستبدل الأصل", e);
        }
        String problem = outputProblem(temp.length(), out, partial.width,
                partial.height, source.info.durationMs,
                partial.copiedWithoutReencode, partial.inputBytes);
        if (problem != null) {
            throw new CompressException("فشل التحقق من الفيديو المضغوط: " + problem
                    + "؛ لم يُستبدل الأصل");
        }
        return out;
    }

    // ---------- فحص المصدر ----------

    private static final class ProbeData {
        VideoPlan.SourceInfo info;
        int videoTrack = -1;
        int audioTrack = -1;
        MediaFormat videoFormat;
        MediaFormat audioFormat;
        int codedWidth;
        int codedHeight;
    }

    private static ProbeData probe(InputSource input) throws CompressException {
        MediaExtractor extractor = null;
        try {
            extractor = input.openExtractor();
            ProbeData data = new ProbeData();
            if (extractor.getTrackCount() > MAX_TRACKS) {
                throw new CompressException("عدد مسارات الفيديو غير معقول؛ قد يكون الملف تالفًا");
            }
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/") && data.videoTrack < 0) {
                    data.videoTrack = i;
                    data.videoFormat = format;
                } else if (mime.startsWith("audio/") && data.audioTrack < 0) {
                    data.audioTrack = i;
                    data.audioFormat = format;
                }
            }
            if (data.videoTrack < 0) {
                throw new CompressException("لم يُعثر على مسار فيديو في هذا الملف");
            }
            MediaFormat v = data.videoFormat;
            data.codedWidth = getInt(v, MediaFormat.KEY_WIDTH, 0);
            data.codedHeight = getInt(v, MediaFormat.KEY_HEIGHT, 0);
            if (data.codedWidth <= 0 || data.codedHeight <= 0) {
                throw new CompressException("أبعاد الفيديو غير معروفة أو غير صالحة");
            }
            if (data.codedWidth > VideoPlan.MAX_SOURCE_DIMENSION
                    || data.codedHeight > VideoPlan.MAX_SOURCE_DIMENSION
                    || (long) data.codedWidth * data.codedHeight
                            > VideoPlan.MAX_SOURCE_PIXELS) {
                throw new CompressException("أبعاد الفيديو أكبر من الحد الآمن للمعالجة");
            }
            // أبعاد العرض بعد قصّ الحواف إن وُجدت.
            int displayW = data.codedWidth
                    - getInt(v, "crop-left", 0) - getInt(v, "crop-right", 0);
            int displayH = data.codedHeight
                    - getInt(v, "crop-top", 0) - getInt(v, "crop-bottom", 0);
            if (displayW <= 0 || displayH <= 0) {
                displayW = data.codedWidth;
                displayH = data.codedHeight;
            }
            long durationMs = getLong(v, MediaFormat.KEY_DURATION, 0) / 1000;
            if (durationMs <= 0 && data.audioFormat != null) {
                durationMs = getLong(data.audioFormat, MediaFormat.KEY_DURATION, 0) / 1000;
            }
            int audioBps = data.audioFormat != null
                    ? getInt(data.audioFormat, MediaFormat.KEY_BIT_RATE, 0) : 0;
            long sizeBytes = input.sizeBytes();
            int videoBps = getInt(v, MediaFormat.KEY_BIT_RATE, 0);
            if (videoBps <= 0 && sizeBytes > 0 && durationMs > 0) {
                // تقدير من الحجم والمدة عند غياب معدّل المسار (بلا فيض).
                double totalBps = sizeBytes * 8000.0 / durationMs;
                double est = Math.max(0, totalBps - audioBps);
                videoBps = est > VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS
                        ? VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS : (int) est;
            }
            if (videoBps > VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS) {
                videoBps = VideoPlan.MAX_SOURCE_VIDEO_BITRATE_BPS;
            }
            if (audioBps > VideoPlan.MAX_SOURCE_AUDIO_BITRATE_BPS) {
                audioBps = VideoPlan.MAX_SOURCE_AUDIO_BITRATE_BPS;
            }
            data.info = new VideoPlan.SourceInfo(
                    displayW, displayH, durationMs, sizeBytes, videoBps,
                    frameRateOf(v), audioBps, data.audioTrack >= 0,
                    getInt(v, MediaFormat.KEY_ROTATION, 0),
                    v.getString(MediaFormat.KEY_MIME));
            return data;
        } catch (IllegalArgumentException e) {
            // قيم مصدر مصطنعة رفضتها حدود VideoPlan.
            throw new CompressException("بيانات الفيديو خارج الحدود الآمنة: "
                    + e.getMessage(), e);
        } catch (IOException e) {
            throw new CompressException("تعذّرت قراءة ملف الفيديو: " + e.getMessage(), e);
        } finally {
            if (extractor != null) extractor.release();
        }
    }

    private static int frameRateOf(MediaFormat format) {
        try {
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                return Math.round(format.getFloat(MediaFormat.KEY_FRAME_RATE));
            }
        } catch (ClassCastException e) {
            return getInt(format, MediaFormat.KEY_FRAME_RATE, 0);
        }
        return 0;
    }

    private static int getInt(MediaFormat format, String key, int fallback) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : fallback;
        } catch (ClassCastException | NullPointerException e) {
            return fallback;
        }
    }

    private static long getLong(MediaFormat format, String key, long fallback) {
        try {
            return format.containsKey(key) ? format.getLong(key) : fallback;
        } catch (ClassCastException | NullPointerException e) {
            return fallback;
        }
    }

    // ---------- مصادر الإدخال ----------

    private interface InputSource {
        MediaExtractor openExtractor() throws IOException;

        InputStream openStream() throws IOException;

        /** الحجم بالبايت أو صفر إن جُهل. */
        long sizeBytes();

        boolean isSameFile(File output);
    }

    private static final class FileSource implements InputSource {
        private final File file;

        FileSource(File file) {
            if (file == null) throw new IllegalArgumentException("ملف الإدخال مفقود");
            this.file = file;
        }

        @Override
        public MediaExtractor openExtractor() throws IOException {
            MediaExtractor extractor = new MediaExtractor();
            try {
                extractor.setDataSource(file.getAbsolutePath());
            } catch (IOException | RuntimeException e) {
                extractor.release();
                throw e;
            }
            return extractor;
        }

        @Override
        public InputStream openStream() throws IOException {
            return new FileInputStream(file);
        }

        @Override
        public long sizeBytes() {
            return file.exists() ? file.length() : 0;
        }

        @Override
        public boolean isSameFile(File output) {
            try {
                return file.getCanonicalPath().equals(output.getCanonicalPath());
            } catch (IOException e) {
                return file.getAbsolutePath().equals(output.getAbsolutePath());
            }
        }
    }

    private static final class UriSource implements InputSource {
        private final Context context;
        private final Uri uri;

        UriSource(Context context, Uri uri) {
            if (context == null) throw new IllegalArgumentException("السياق مفقود");
            if (uri == null) throw new IllegalArgumentException("رابط الفيديو مفقود");
            this.context = context.getApplicationContext();
            this.uri = uri;
        }

        @Override
        public MediaExtractor openExtractor() throws IOException {
            MediaExtractor extractor = new MediaExtractor();
            try {
                extractor.setDataSource(context, uri, null);
            } catch (IOException | RuntimeException e) {
                extractor.release();
                throw e;
            }
            return extractor;
        }

        @Override
        public InputStream openStream() throws IOException {
            InputStream in = context.getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("تعذّر فتح الفيديو للقراءة");
            return in;
        }

        @Override
        public long sizeBytes() {
            try (Cursor cursor = context.getContentResolver().query(
                    uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                    return cursor.getLong(0);
                }
            } catch (RuntimeException ignored) {
                // الحجم معلومة مساعدة فقط.
            }
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                File f = new File(uri.getPath());
                if (f.exists()) return f.length();
            }
            return 0;
        }

        @Override
        public boolean isSameFile(File output) {
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                return new FileSource(new File(uri.getPath())).isSameFile(output);
            }
            return false;
        }
    }

    // ---------- نداءات آمنة ----------

    private static void fireProgress(Listener listener, int percent) {
        if (listener == null) return;
        try {
            listener.onProgress(percent);
        } catch (RuntimeException ignored) {
            // خطأ المستمع لا يُفشل الضغط.
        }
    }

    private static void fireSuccess(Listener listener, Result result) {
        if (listener == null) return;
        try {
            listener.onSuccess(result);
        } catch (RuntimeException ignored) {
        }
    }

    private static void fireError(Listener listener, String message) {
        if (listener == null) return;
        try {
            listener.onError(message);
        } catch (RuntimeException ignored) {
        }
    }

    private static void fireCancelled(Listener listener) {
        if (listener == null) return;
        try {
            listener.onCancelled();
        } catch (RuntimeException ignored) {
        }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CompressException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw CompressException.cancelled();
        }
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (RuntimeException ignored) {
        }
    }

    // ---------- إعادة الترميز ----------

    private static final String AVC_MIME = "video/avc";
    private static final String AAC_MIME = "audio/mp4a-latm";
    private static final long DEQUEUE_TIMEOUT_US = 10_000;
    private static final long STALL_LIMIT_MS = 20_000;

    /** عمل إعادة ترميز واحد؛ كل حالته هنا حتى لا تتفرق في وسائط طويلة. */
    private static final class TranscodeJob {
        private final InputSource input;
        private final File tempOut;
        private final VideoPlan plan;
        private final ProbeData probe;
        private final Listener listener;
        private final AtomicBoolean cancelled;
        private final long startedMs;

        private int outWidth;
        private int outHeight;
        private int outBitrateBps;
        private int outFrameRate;

        private MediaExtractor videoExtractor;
        private MediaExtractor audioExtractor;
        private MediaCodec decoder;
        private MediaCodec encoder;
        private MediaMuxer muxer;
        private Surface encoderSurface;
        private Surface decoderSurface;
        private GlRenderer renderer;
        private HandlerThread frameThread;

        private boolean inputEos;
        private boolean decoderEos;
        private boolean encoderEos;
        private boolean muxerStarted;
        private boolean muxerStopped;
        private int muxVideoTrack = -1;
        private int muxAudioTrack = -1;
        private boolean audioCopyable;
        private boolean audioDropped;
        private long audioSamplesWritten;
        private long videoSamplesWritten;

        private long lastActivityMs;
        private long deadlineMs;
        private long lastRenderedPtsUs;
        private long lastVideoPtsWritten = -1;
        private long lastAudioPtsWritten = -1;
        private int lastPercent = Integer.MIN_VALUE;

        // عيّنة صوت واحدة مقروءة سلفًا للتشابك مع الفيديو.
        private ByteBuffer audioBuffer;
        private final MediaCodec.BufferInfo audioInfo = new MediaCodec.BufferInfo();
        private boolean audioPending;
        private boolean audioEos;

        TranscodeJob(InputSource input, File tempOut, VideoPlan plan, ProbeData probe,
                     Listener listener, AtomicBoolean cancelled, long startedMs) {
            this.input = input;
            this.tempOut = tempOut;
            this.plan = plan;
            this.probe = probe;
            this.listener = listener;
            this.cancelled = cancelled;
            this.startedMs = startedMs;
        }

        Result execute() throws CompressException {
            try {
                prepare();
                runLoop();
                if (muxerStarted && audioCopyable) pumpAudio(Long.MAX_VALUE);
                if (!muxerStarted) {
                    throw new CompressException("لم ينتج مرمّز الجهاز أي إطار؛ قد يكون الفيديو تالفًا");
                }
                muxer.stop();
                muxerStopped = true;
                return new Result(tempOut, input.sizeBytes(), tempOut.length(),
                        probe.info.durationMs, outWidth, outHeight, outBitrateBps, outFrameRate,
                        false, audioCopyable && audioSamplesWritten > 0, audioDropped,
                        System.currentTimeMillis() - startedMs);
            } catch (CompressException e) {
                throw e;
            } catch (MediaCodec.CodecException e) {
                throw new CompressException(
                        "فشل مرمّز الجهاز في معالجة هذا الفيديو (" + e.getDiagnosticInfo() + ")", e);
            } catch (IOException e) {
                throw new CompressException("تعذّرت قراءة الفيديو أو كتابة الناتج: " + e.getMessage(), e);
            } catch (RuntimeException e) {
                throw new CompressException(
                        "تعذّر ضغط هذا الفيديو على هذا الجهاز: " + e.getMessage(), e);
            } finally {
                releaseAll();
            }
        }

        private void prepare() throws IOException, CompressException {
            // أبعاد الخطة مقيّدة بأبعاد المصدر الفعلية (لا تكبير ولو اختلفت الخطة).
            int planLong = Math.max(plan.width, plan.height);
            int[] dims = VideoPlan.scaleToLongSide(probe.info.width, probe.info.height, planLong);
            outWidth = dims[0];
            outHeight = dims[1];
            outBitrateBps = plan.videoBitrateBps;
            outFrameRate = Math.max(1, plan.frameRate);

            encoder = createAvcEncoder(); // يضبط الأبعاد/المعدّل على قدرات الجهاز
            MediaFormat encoderFormat = MediaFormat.createVideoFormat(AVC_MIME, outWidth, outHeight);
            encoderFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            encoderFormat.setInteger(MediaFormat.KEY_BIT_RATE, outBitrateBps);
            encoderFormat.setInteger(MediaFormat.KEY_FRAME_RATE, outFrameRate);
            encoderFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            if (encoderSupportsVbr) {
                encoderFormat.setInteger(MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            }
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoderSurface = encoder.createInputSurface();
            encoder.start();

            renderer = new GlRenderer(encoderSurface, outWidth, outHeight,
                    probe.info.width, probe.info.height);
            frameThread = new HandlerThread("walibra-video-frame");
            frameThread.start();
            renderer.setFrameAvailableHandler(new Handler(frameThread.getLooper()));
            decoderSurface = new Surface(renderer.decoderTexture());
            renderer.decoderTexture().setDefaultBufferSize(probe.codedWidth, probe.codedHeight);

            String sourceMime = probe.videoFormat.getString(MediaFormat.KEY_MIME);
            try {
                decoder = MediaCodec.createDecoderByType(sourceMime);
            } catch (IOException | RuntimeException e) {
                throw new CompressException(
                        "هذا الجهاز لا يستطيع فكّ ترميز هذا الفيديو (" + sourceMime + ")", e);
            }
            decoder.configure(probe.videoFormat, decoderSurface, null, 0);
            decoder.start();

            videoExtractor = input.openExtractor();
            videoExtractor.selectTrack(probe.videoTrack);

            // الصوت يُنسخ كما هو إن كان AAC؛ غيره يُسقَط مع تعليم النتيجة.
            audioCopyable = false;
            if (probe.audioTrack >= 0) {
                String audioMime = probe.audioFormat.getString(MediaFormat.KEY_MIME);
                if (AAC_MIME.equalsIgnoreCase(audioMime)) {
                    audioExtractor = input.openExtractor();
                    audioExtractor.selectTrack(probe.audioTrack);
                    // سقف صلب: KEY_MAX_INPUT_SIZE مصطنع لا يخصص غيغابايتات.
                    int declared = getInt(probe.audioFormat,
                            MediaFormat.KEY_MAX_INPUT_SIZE, 0);
                    int capacity = Math.min(MAX_AUDIO_SAMPLE_BYTES,
                            Math.max(256 * 1024, declared));
                    audioBuffer = ByteBuffer.allocate(capacity);
                    audioCopyable = true;
                } else {
                    audioDropped = true;
                }
            }

            muxer = new MediaMuxer(tempOut.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (probe.info.rotationDegrees != 0) {
                muxer.setOrientationHint(probe.info.rotationDegrees);
            }

            long durationMs = probe.info.durationMs;
            deadlineMs = System.currentTimeMillis() + 120_000
                    + (durationMs > 0 ? durationMs * 8 : 1_800_000);
            lastActivityMs = System.currentTimeMillis();
        }

        private boolean encoderSupportsVbr;

        /**
         * اختيار مرمّز H.264 وضبط الأبعاد على محاذاته وحدوده والمعدّل والإطارات
         * على نطاقاته، حتى لا يرفض الجهاز التهيئة لأسباب شكلية.
         */
        private MediaCodec createAvcEncoder() throws IOException, CompressException {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                boolean supportsAvc = false;
                for (String type : info.getSupportedTypes()) {
                    if (AVC_MIME.equalsIgnoreCase(type)) supportsAvc = true;
                }
                if (!supportsAvc) continue;
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(AVC_MIME);
                MediaCodecInfo.VideoCapabilities video = caps.getVideoCapabilities();
                if (video != null) {
                    int wAlign = Math.max(2, video.getWidthAlignment());
                    int hAlign = Math.max(2, video.getHeightAlignment());
                    outWidth = Math.max(wAlign, outWidth / wAlign * wAlign);
                    outHeight = Math.max(hAlign, outHeight / hAlign * hAlign);
                    // إن لم يدعم الحجم، صغّر بخطوات المحاذاة حتى يقبله أو نصل للحد الأدنى.
                    int guard = 0;
                    while (!video.isSizeSupported(outWidth, outHeight) && guard++ < 200) {
                        if (outWidth >= outHeight && outWidth > wAlign * 4) outWidth -= wAlign;
                        else if (outHeight > hAlign * 4) outHeight -= hAlign;
                        else break;
                    }
                    outBitrateBps = clamp(outBitrateBps, video.getBitrateRange().getLower(),
                            video.getBitrateRange().getUpper());
                    outFrameRate = clamp(outFrameRate, video.getSupportedFrameRates().getLower(),
                            video.getSupportedFrameRates().getUpper());
                }
                MediaCodecInfo.EncoderCapabilities encCaps = caps.getEncoderCapabilities();
                encoderSupportsVbr = encCaps != null && encCaps.isBitrateModeSupported(
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
                try {
                    return MediaCodec.createByCodecName(info.getName());
                } catch (IOException | RuntimeException e) {
                    // جرّب مرمّزًا آخر في القائمة.
                }
            }
            try {
                return MediaCodec.createEncoderByType(AVC_MIME);
            } catch (IOException | RuntimeException e) {
                throw new CompressException("لا يوجد مرمّز H.264 متاح على هذا الجهاز", e);
            }
        }

        private static int clamp(int value, int low, int high) {
            return Math.max(low, Math.min(high, value));
        }

        private void runLoop() throws CompressException {
            MediaCodec.BufferInfo decoderInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encoderInfo = new MediaCodec.BufferInfo();
            while (!encoderEos) {
                checkAlive();
                feedDecoder();
                drainDecoder(decoderInfo);
                drainEncoder(encoderInfo);
                if (muxerStarted && audioCopyable) {
                    // الصوت يسبق الفيديو بنصف ثانية كحد أقصى حتى يتشابكا في الملف.
                    pumpAudio(lastRenderedPtsUs + 500_000);
                }
            }
        }

        private void checkAlive() throws CompressException {
            checkCancelled(cancelled);
            long now = System.currentTimeMillis();
            if (now > deadlineMs) {
                throw new CompressException("استغرق ضغط الفيديو وقتًا أطول من المسموح وتوقّف");
            }
            if (now - lastActivityMs > STALL_LIMIT_MS) {
                throw new CompressException(
                        "توقّف فكّ ترميز الفيديو أو ترميزه دون تقدم؛ قد يكون الملف تالفًا");
            }
        }

        private void feedDecoder() throws CompressException {
            if (inputEos) return;
            int index = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
            if (index < 0) return;
            ByteBuffer buffer = decoder.getInputBuffer(index);
            if (buffer == null) {
                throw new CompressException("تعذّر الحصول على مخزن إدخال لفكّ الترميز");
            }
            if ((videoExtractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                throw new CompressException("هذا الفيديو محمي ولا يمكن ضغطه");
            }
            long sampleSize = videoExtractor.getSampleSize();
            if (sampleSize > buffer.capacity()) {
                throw new CompressException("إطار في الفيديو أكبر مما يقبله مفكّك الجهاز");
            }
            int size;
            try {
                size = videoExtractor.readSampleData(buffer, 0);
            } catch (IllegalArgumentException e) {
                throw new CompressException("إطار في الفيديو أكبر مما يقبله مفكّك الجهاز", e);
            }
            if (size < 0) {
                decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                inputEos = true;
            } else {
                long ptsUs = Math.max(0, videoExtractor.getSampleTime());
                decoder.queueInputBuffer(index, 0, size, ptsUs, 0);
                videoExtractor.advance();
            }
        }

        private void drainDecoder(MediaCodec.BufferInfo info) throws CompressException {
            if (decoderEos) return;
            int index = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US);
            if (index < 0) return; // لا إخراج بعد أو تغيّر الشكل؛ لا شيء نفعله
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean codecConfig = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            // في وضع السطح قد يكون size صفرًا لإطار حقيقي؛ نرسم كل ما ليس
            // تهيئةَ مرمّز ولا نهايةً فارغة.
            boolean render = !codecConfig && !(eos && info.size == 0);
            if (render) renderer.clearFrameFlag();
            decoder.releaseOutputBuffer(index, render);
            lastActivityMs = System.currentTimeMillis();
            if (render) {
                long ptsUs = Math.max(0, info.presentationTimeUs);
                renderer.awaitFrame(cancelled);
                // فرّغ المرمّز قبل الرسم حتى لا يحبسنا سطحه الممتلئ.
                drainEncoder(new MediaCodec.BufferInfo());
                renderer.drawFrame(ptsUs);
                lastRenderedPtsUs = ptsUs;
                reportProgress(ptsUs);
            }
            if (eos) {
                decoderEos = true;
                encoder.signalEndOfInputStream();
            }
        }

        private void drainEncoder(MediaCodec.BufferInfo info) throws CompressException {
            while (!encoderEos) {
                int index = encoder.dequeueOutputBuffer(info, 0);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) {
                        throw new CompressException("تغيّر شكل الناتج أثناء الضغط");
                    }
                    muxVideoTrack = muxer.addTrack(encoder.getOutputFormat());
                    if (audioCopyable) {
                        try {
                            muxAudioTrack = muxer.addTrack(probe.audioFormat);
                        } catch (RuntimeException e) {
                            // صوت لا تقبله الحاوية: أكمل بلا صوت وعلّم النتيجة.
                            audioCopyable = false;
                            audioDropped = true;
                        }
                    }
                    muxer.start();
                    muxerStarted = true;
                    lastActivityMs = System.currentTimeMillis();
                } else if (index >= 0) {
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (info.size > 0
                            && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (!muxerStarted) {
                            throw new CompressException("أنتج المرمّز بيانات قبل بدء الحاوية");
                        }
                        ByteBuffer buffer = encoder.getOutputBuffer(index);
                        if (buffer == null) {
                            throw new CompressException("تعذّر قراءة ناتج المرمّز");
                        }
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        long ptsUs = Math.max(0, info.presentationTimeUs);
                        if (ptsUs <= lastVideoPtsWritten) ptsUs = lastVideoPtsWritten + 1;
                        info.presentationTimeUs = ptsUs;
                        lastVideoPtsWritten = ptsUs;
                        muxer.writeSampleData(muxVideoTrack, buffer, info);
                        if ((++videoSamplesWritten & 63) == 0
                                && tempOut.length() > MAX_OUTPUT_BYTES) {
                            throw new CompressException(
                                    "تجاوز الناتج الحد الآمن للحجم وتوقّف الضغط");
                        }
                    }
                    encoder.releaseOutputBuffer(index, false);
                    lastActivityMs = System.currentTimeMillis();
                    if (eos) encoderEos = true;
                } else {
                    return; // لا ناتج الآن
                }
            }
        }

        private void pumpAudio(long upToPtsUs) throws CompressException {
            while (audioCopyable && !audioEos) {
                checkCancelled(cancelled);
                if (!audioPending) {
                    audioBuffer.clear();
                    int size;
                    try {
                        size = audioExtractor.readSampleData(audioBuffer, 0);
                    } catch (IllegalArgumentException e) {
                        throw new CompressException("عيّنة صوت أكبر من المتوقع في هذا الفيديو", e);
                    }
                    if (size < 0) {
                        audioEos = true;
                        break;
                    }
                    audioInfo.offset = 0;
                    audioInfo.size = size;
                    audioInfo.presentationTimeUs = Math.max(0, audioExtractor.getSampleTime());
                    audioInfo.flags = (audioExtractor.getSampleFlags()
                            & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    audioPending = true;
                }
                if (audioInfo.presentationTimeUs > upToPtsUs) return;
                long ptsUs = audioInfo.presentationTimeUs;
                if (ptsUs <= lastAudioPtsWritten) ptsUs = lastAudioPtsWritten + 1;
                audioInfo.presentationTimeUs = ptsUs;
                lastAudioPtsWritten = ptsUs;
                audioBuffer.position(0);
                audioBuffer.limit(audioInfo.size);
                muxer.writeSampleData(muxAudioTrack, audioBuffer, audioInfo);
                audioSamplesWritten++;
                audioPending = false;
                audioExtractor.advance();
            }
        }

        private void reportProgress(long ptsUs) {
            long durationMs = probe.info.durationMs;
            int percent = durationMs > 0
                    ? (int) Math.min(99, ptsUs / 1000 * 100 / durationMs)
                    : -1;
            if (percent != lastPercent) {
                lastPercent = percent;
                fireProgress(listener, percent);
            }
        }

        private void releaseAll() {
            if (renderer != null) {
                renderer.release();
                renderer = null;
            }
            if (frameThread != null) {
                frameThread.quitSafely();
                frameThread = null;
            }
            if (decoder != null) {
                try { decoder.stop(); } catch (RuntimeException ignored) { }
                decoder.release();
                decoder = null;
            }
            if (encoder != null) {
                try { encoder.stop(); } catch (RuntimeException ignored) { }
                encoder.release();
                encoder = null;
            }
            if (muxer != null) {
                if (muxerStarted && !muxerStopped) {
                    try { muxer.stop(); } catch (RuntimeException ignored) { }
                }
                muxer.release();
                muxer = null;
            }
            if (videoExtractor != null) {
                videoExtractor.release();
                videoExtractor = null;
            }
            if (audioExtractor != null) {
                audioExtractor.release();
                audioExtractor = null;
            }
            if (decoderSurface != null) {
                decoderSurface.release();
                decoderSurface = null;
            }
            if (encoderSurface != null) {
                encoderSurface.release();
                encoderSurface = null;
            }
        }
    }

    // ---------- رسم GLES من سطح المفكّك إلى سطح المرمّز ----------

    /**
     * EGL/GLES20 على خيط العمل: نسيج خارجي (OES) يصله إخراج المفكّك،
     * يُرسم مربعًا كاملًا إلى سطح إدخال المرمّز مع الحفاظ على نسبة العرض
     * (أشرطة سوداء عند الحاجة بسبب محاذاة الأبعاد).
     */
    private static final class GlRenderer {
        private static final String VERTEX_SHADER =
                "attribute vec4 aPosition;\n"
                        + "attribute vec4 aTextureCoord;\n"
                        + "varying vec2 vTextureCoord;\n"
                        + "void main() {\n"
                        + "  gl_Position = aPosition;\n"
                        + "  vTextureCoord = aTextureCoord.xy;\n"
                        + "}\n";
        private static final String FRAGMENT_SHADER =
                "#extension GL_OES_EGL_image_external : require\n"
                        + "precision mediump float;\n"
                        + "varying vec2 vTextureCoord;\n"
                        + "uniform samplerExternalOES sTexture;\n"
                        + "void main() {\n"
                        + "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n"
                        + "}\n";
        private static final float[] QUAD_COORDS = {
                -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f,
        };

        private android.opengl.EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        private android.opengl.EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        private android.opengl.EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        private SurfaceTexture decoderTexture;
        private int textureId;
        private int program;
        private int positionHandle;
        private int textureCoordHandle;
        private final FloatBuffer quadBuffer;
        private final float[] texMatrix = new float[16];
        private final FloatBuffer texCoordBuffer = ByteBuffer.allocateDirect(8 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        private final int outWidth;
        private final int outHeight;
        private final int viewportX;
        private final int viewportY;
        private final int viewportW;
        private final int viewportH;

        private final Object frameLock = new Object();
        private boolean frameAvailable;

        GlRenderer(Surface encoderSurface, int outWidth, int outHeight,
                   int sourceWidth, int sourceHeight) throws CompressException {
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            double scale = Math.min((double) outWidth / sourceWidth,
                    (double) outHeight / sourceHeight);
            this.viewportW = Math.max(2, (int) Math.round(sourceWidth * scale));
            this.viewportH = Math.max(2, (int) Math.round(sourceHeight * scale));
            this.viewportX = (outWidth - viewportW) / 2;
            this.viewportY = (outHeight - viewportH) / 2;
            quadBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            quadBuffer.put(QUAD_COORDS).position(0);
            setupEgl(encoderSurface);
            setupGl();
        }

        SurfaceTexture decoderTexture() {
            return decoderTexture;
        }

        void setFrameAvailableHandler(Handler handler) {
            decoderTexture.setOnFrameAvailableListener(texture -> {
                synchronized (frameLock) {
                    frameAvailable = true;
                    frameLock.notifyAll();
                }
            }, handler);
        }

        void clearFrameFlag() {
            synchronized (frameLock) {
                frameAvailable = false;
            }
        }

        /** انتظار وصول الإطار إلى النسيج بمهلة؛ عند انتهائها نرسم ما وصل. */
        void awaitFrame(AtomicBoolean cancelled) throws CompressException {
            long deadline = System.currentTimeMillis() + 700;
            synchronized (frameLock) {
                while (!frameAvailable) {
                    checkCancelled(cancelled);
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) return;
                    try {
                        frameLock.wait(Math.min(remaining, 50));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw CompressException.cancelled();
                    }
                }
                frameAvailable = false;
            }
        }

        void drawFrame(long ptsUs) throws CompressException {
            decoderTexture.updateTexImage();
            decoderTexture.getTransformMatrix(texMatrix);
            GLES20.glViewport(0, 0, outWidth, outHeight);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glViewport(viewportX, viewportY, viewportW, viewportH);
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            // إحداثيات النسيج تمرّ بمصفوفة التحويل لاحترام قصّ المفكّك وقلبه.
            FloatBuffer texCoords = transformedTexCoords();
            quadBuffer.position(0);
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, quadBuffer);
            GLES20.glEnableVertexAttribArray(positionHandle);
            GLES20.glVertexAttribPointer(textureCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texCoords);
            GLES20.glEnableVertexAttribArray(textureCoordHandle);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(positionHandle);
            GLES20.glDisableVertexAttribArray(textureCoordHandle);
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsUs * 1000L);
            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                throw new CompressException("تعذّر تسليم إطار إلى مرمّز الجهاز");
            }
        }

        private FloatBuffer transformedTexCoords() {
            // زوايا النسيج (0,0) (1,0) (0,1) (1,1) بعد مصفوفة تحويل السطح.
            float[][] corners = {{0f, 0f}, {1f, 0f}, {0f, 1f}, {1f, 1f}};
            float[] out = new float[8];
            float[] in = new float[4];
            float[] result = new float[4];
            for (int i = 0; i < 4; i++) {
                in[0] = corners[i][0];
                in[1] = corners[i][1];
                in[2] = 0f;
                in[3] = 1f;
                Matrix.multiplyMV(result, 0, texMatrix, 0, in, 0);
                out[i * 2] = result[0];
                out[i * 2 + 1] = result[1];
            }
            texCoordBuffer.clear();
            texCoordBuffer.put(out).position(0);
            return texCoordBuffer;
        }

        private void setupEgl(Surface surface) throws CompressException {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                throw new CompressException("تعذّرت تهيئة رسوم الجهاز لضغط الفيديو");
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw new CompressException("تعذّرت تهيئة رسوم الجهاز لضغط الفيديو");
            }
            int[] configAttribs = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGLExt.EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE,
            };
            android.opengl.EGLConfig[] configs = new android.opengl.EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1,
                    numConfigs, 0) || numConfigs[0] == 0) {
                throw new CompressException("لا يدعم الجهاز سطح ترميز الفيديو المطلوب");
            }
            int[] contextAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0],
                    EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
            int[] surfaceAttribs = {EGL14.EGL_NONE};
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface,
                    surfaceAttribs, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT || eglSurface == EGL14.EGL_NO_SURFACE
                    || !EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw new CompressException("تعذّرت تهيئة رسوم الجهاز لضغط الفيديو");
            }
        }

        private void setupGl() throws CompressException {
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            textureId = textures[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            decoderTexture = new SurfaceTexture(textureId);

            int vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
            int fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertexShader);
            GLES20.glAttachShader(program, fragmentShader);
            GLES20.glLinkProgram(program);
            int[] status = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
            if (status[0] == 0) {
                throw new CompressException("تعذّرت تهيئة رسوم الجهاز لضغط الفيديو");
            }
            positionHandle = GLES20.glGetAttribLocation(program, "aPosition");
            textureCoordHandle = GLES20.glGetAttribLocation(program, "aTextureCoord");
        }

        private int compileShader(int type, String source) throws CompressException {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);
            int[] status = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
            if (status[0] == 0) {
                throw new CompressException("تعذّرت تهيئة رسوم الجهاز لضغط الفيديو");
            }
            return shader;
        }

        void release() {
            if (decoderTexture != null) {
                decoderTexture.release();
                decoderTexture = null;
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
                eglDisplay = EGL14.EGL_NO_DISPLAY;
                eglSurface = EGL14.EGL_NO_SURFACE;
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
        }
    }
}

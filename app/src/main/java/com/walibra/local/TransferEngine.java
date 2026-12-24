package com.walibra.local;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java logic for easy pairing and hang-free media transfer.
 *
 * <p>Why this exists (field report: connection was hard, a ~44MB video
 * hung on send): the old sender read the whole file and queued every
 * Base64 chunk into an unbounded single-writer queue before the socket
 * drained. Scene and heartbeat frames queued behind tens of MB, the
 * receiver watchdog closed the socket mid-transfer, and the next try
 * restarted from byte zero — an endless hang loop. The fix is flow
 * control, not speed: small adaptive chunks, a bounded in-flight
 * window released only by receiver acknowledgements, resume from the
 * receiver's contiguous offset after any cut, and a readiness gate so
 * nothing is shown before the receiver has verified and prepared it.
 *
 * <p>No Android APIs here, so every rule is unit-tested on the host JVM
 * (tests/TransferEngineTest.java). Arabic user-facing strings live here
 * too, kept short and simple on purpose.
 */
public final class TransferEngine {
    /** UDP port for the sender discovery beacon (no pairing code in it). */
    public static final int DISCOVERY_PORT = 47124;
    public static final long MAX_FILE_BYTES = 120L * 1024 * 1024;
    /** Chunks allowed in flight before the sender must wait for an ack. */
    public static final int WINDOW_CHUNKS = 4;
    public static final int MIN_CHUNK = 64 * 1024;
    public static final int MAX_CHUNK = 384 * 1024;

    private TransferEngine() {}

    // ---------- pairing input validation (simple Arabic) ----------
    public static boolean isValidCode(String code) {
        if (code == null) return false;
        String c = code.trim();
        if (c.length() != 6) return false;
        for (int i = 0; i < c.length(); i++) if (!Character.isDigit(c.charAt(i))) return false;
        return true;
    }

    public static boolean isValidIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            for (int i = 0; i < p.length(); i++) if (!Character.isDigit(p.charAt(i))) return false;
            int v;
            try { v = Integer.parseInt(p); } catch (NumberFormatException e) { return false; }
            if (v > 255) return false;
        }
        return true;
    }

    /** One short Arabic sentence + the next step, never a stack trace. */
    public static String friendlyError(String kind) {
        switch (kind == null ? "" : kind) {
            case "timeout":
                return "لم يردّ المرسل. تأكد: ١ نقطة الاتصال تعمل ٢ الجهازان على الشبكة نفسها ٣ اضغط «حاول من جديد».";
            case "refused":
                return "وصلنا إلى الجهاز لكن التطبيق لا يستقبل بعد. افتح «جهاز مرسل» على الهاتف الآخر ثم حاول من جديد.";
            case "noroute":
                return "لا طريق إلى المرسل. صِل هذا الجهاز بنقطة اتصال الهاتف الآخر أو بالواي فاي نفسه، ثم حاول من جديد.";
            case "rejected":
                return "رُفض الاقتران. صحّح رمز الستة أرقام كما يظهر على المرسل، ثم حاول من جديد.";
            case "badcode":
                return "الرمز ستة أرقام فقط، كما يظهر على شاشة المرسل.";
            case "badip":
                return "العنوان غير صحيح. اضغط «ابحث عن المرسل تلقائيًا» أو انسخ العنوان من شاشة المرسل.";
            default:
                return "انقطع الاتصال. سنحاول وحدنا من جديد، أو اضغط «حاول من جديد».";
        }
    }

    /** Quick first retries, then calmer; never a silent infinite spin. */
    public static long backoffMs(int attempt) {
        long[] steps = {800, 1500, 2500, 4000, 6000, 8000};
        if (attempt < 0) attempt = 0;
        return steps[Math.min(attempt, steps.length - 1)];
    }

    // ---------- discovery ----------
    /**
     * Beacon payload. Deliberately carries only host+port: the pairing
     * code must never be broadcast, so finding the sender is automatic
     * but pairing still needs the code/QR and the sender's approval.
     */
    public static String beaconPayload(String host, int port) {
        return "WALIBRA1 " + host + " " + port;
    }

    /** Returns {host, port} or null for anything that is not our beacon. */
    public static String[] parseBeacon(String payload) {
        if (payload == null) return null;
        String[] p = payload.trim().split("\\s+");
        if (p.length != 3 || !"WALIBRA1".equals(p[0]) || !isValidIpv4(p[1])) return null;
        try {
            int port = Integer.parseInt(p[2]);
            if (port < 1 || port > 65535) return null;
        } catch (NumberFormatException e) { return null; }
        return new String[]{p[1], p[2]};
    }

    /**
     * Ordered probe list when no beacon is heard: last known sender,
     * common hotspot gateways, then this subnet's gateway. Probing is a
     * short TCP connect to the WALIBRA port only.
     */
    public static List<String> discoveryCandidates(String localIp, String lastIp) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (isValidIpv4(lastIp)) out.add(lastIp.trim());
        // Android hotspot, home routers, iPhone hotspot, Windows hotspot.
        for (String g : new String[]{"192.168.43.1", "192.168.1.1", "192.168.0.1",
                "172.20.10.1", "192.168.137.1", "10.0.0.1"}) out.add(g);
        if (isValidIpv4(localIp)) {
            String prefix = localIp.trim().substring(0, localIp.trim().lastIndexOf('.') + 1);
            out.add(prefix + "1");
        }
        out.remove(localIp == null ? "" : localIp.trim());
        return new ArrayList<>(out);
    }

    /** Full /24 host list for the last-resort scan, gateway first. */
    public static List<String> subnetHosts(String localIp) {
        List<String> out = new ArrayList<>();
        if (!isValidIpv4(localIp)) return out;
        String ip = localIp.trim();
        String prefix = ip.substring(0, ip.lastIndexOf('.') + 1);
        out.add(prefix + "1");
        for (int i = 2; i <= 254; i++) {
            String h = prefix + i;
            if (!h.equals(ip)) out.add(h);
        }
        return out;
    }

    // ---------- chunking / flow control ----------
    /** Smaller chunks on a slow link keep heartbeat frames flowing. */
    public static int chunkSizeFor(long throughputBps) {
        if (throughputBps <= 0) return 128 * 1024;          // unknown: gentle start
        if (throughputBps < 200 * 1024) return MIN_CHUNK;   // very slow hotspot
        if (throughputBps < 1024 * 1024) return 128 * 1024;
        if (throughputBps < 4 * 1024 * 1024) return 256 * 1024;
        return MAX_CHUNK;
    }

    /** True when the sender must pause until the receiver acks more. */
    public static boolean windowFull(long sentBytes, long ackedBytes, int chunkSize) {
        long window = (long) WINDOW_CHUNKS * Math.max(MIN_CHUNK, chunkSize);
        return sentBytes - ackedBytes >= window;
    }

    // ---------- resume ----------
    /**
     * Receiver-side contiguous-prefix tracker. TCP delivers in order, so
     * resume only needs the contiguous offset; a chunk that starts past
     * it is a gap and must not be written (the sender re-sends from the
     * offset we report). Overlaps are harmless and trimmed.
     */
    public static final class ResumeTracker {
        private final long total;
        private long contiguous;
        public ResumeTracker(long total, long alreadyHave) {
            this.total = Math.max(0, total);
            this.contiguous = clamp(alreadyHave, 0, this.total);
        }
        /** Returns bytes to write from this chunk, or 0 to drop it. */
        public synchronized int accept(long offset, int length) {
            if (length <= 0 || offset > contiguous) return 0; // gap: wait for resend
            long end = Math.min(total, offset + length);
            if (end <= contiguous) return 0;                  // pure duplicate
            int write = (int) (end - contiguous);
            contiguous = end;
            return write;
        }
        public synchronized long contiguous() { return contiguous; }
        public synchronized long total() { return total; }
        public synchronized boolean isComplete() { return total > 0 && contiguous >= total; }
    }

    /** Stable id for one file version, so a .part is only resumed for it. */
    public static String fileId(String name, long size, long modifiedMs) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest((name + ":" + size + ":" + modifiedMs).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.ROOT, "%02x", h[i]));
            return sb.toString();
        } catch (Exception e) {
            return Long.toHexString(size * 31 + modifiedMs);
        }
    }

    // ---------- progress ----------
    public static int percent(long done, long total) {
        if (total <= 0) return 0;
        return (int) clamp(done * 100 / total, 0, 100);
    }

    public static long etaSeconds(long done, long total, long throughputBps) {
        if (total <= done) return 0;
        if (throughputBps <= 0) return -1;
        return (total - done + throughputBps - 1) / throughputBps;
    }

    public static String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0)) + "MB";
    }

    public static String progressText(String verb, long done, long total, long throughputBps) {
        StringBuilder sb = new StringBuilder(verb).append(' ')
                .append(percent(done, total)).append("% — ")
                .append(formatMb(done)).append(" من ").append(formatMb(total));
        long eta = etaSeconds(done, total, throughputBps);
        if (eta > 0) sb.append(" — يتبقى نحو ").append(eta < 60 ? eta + " ثانية" : (eta / 60) + " دقيقة");
        return sb.toString();
    }

    // ---------- quality advice for this network ----------
    public static final class Advice {
        public final boolean needsLighterCopy;
        public final int targetHeight;      // 0 = keep original
        public final int targetBitrateKbps; // 0 = keep original
        public final long estSeconds;       // -1 = unknown throughput
        public final String arabic;
        Advice(boolean n, int h, int b, long e, String a) {
            needsLighterCopy = n; targetHeight = h; targetBitrateKbps = b; estSeconds = e; arabic = a;
        }
    }

    /**
     * Decide, from measured link throughput, whether this file will
     * arrive quickly or should first become a lighter copy. A 44MB clip
     * on a 300KB/s hotspot needs ~150s; the same clip at 720p/~1.5Mbps
     * is a few MB and arrives in seconds. Unknown throughput (first
     * send) only flags very large files, and the transfer itself then
     * measures the link for the next decision.
     */
    public static Advice qualityAdvice(long sizeBytes, long durationSec, long throughputBps) {
        long est = throughputBps > 0 ? (sizeBytes + throughputBps - 1) / throughputBps : -1;
        boolean slow = est > 60;
        boolean hugeUnknown = throughputBps <= 0 && sizeBytes > 25L * 1024 * 1024;
        if (!slow && !hugeUnknown) {
            return new Advice(false, 0, 0, est,
                    est >= 0 ? "الشبكة سريعة بما يكفي — يُرسل الفيديو كما هو، نحو " + est + " ثانية."
                             : "يُرسل الفيديو كما هو مع شريط تقدم واستئناف عند القطع.");
        }
        // Pick a target that lands near <=45s on this link when known.
        int height = 720, kbps = 1500;
        if (throughputBps > 0 && throughputBps < 250 * 1024) { height = 480; kbps = 800; }
        else if (throughputBps > 4 * 1024 * 1024) { height = 1080; kbps = 4000; }
        String why = est > 0
                ? "الفيديو كبير على هذه الشبكة: نحو " + est + " ثانية كما هو."
                : "الفيديو كبير (" + formatMb(sizeBytes) + ") وسرعة الشبكة غير مقاسة بعد.";
        return new Advice(true, height, kbps, est, why
                + " النسخة الأخف (" + height + "p) تصل أسرع ولا تعلّق، أو أرسله كما هو وسيُستأنف عند أي قطع.");
    }

    // ---------- readiness gate ----------
    public enum Stage { EMPTY, RECEIVING, VERIFYING, PREPARING, READY, FAILED }

    /**
     * Nothing is displayed before READY: bytes complete, size verified,
     * and the player prepared. Any earlier stage shows progress text
     * instead of a frozen first frame.
     */
    public static boolean canDisplay(Stage s) { return s == Stage.READY; }

    public static String stageArabic(Stage s) {
        switch (s) {
            case RECEIVING: return "يصل الفيديو…";
            case VERIFYING: return "وصل كاملًا — نتحقق منه…";
            case PREPARING: return "يجهّز الفيديو للعرض…";
            case READY: return "الفيديو جاهز ✓";
            case FAILED: return "تعذر تجهيز الفيديو — جرّب نسخة أخف أو أعد الإرسال";
            default: return "لا فيديو بعد";
        }
    }

    static long clamp(long v, long lo, long hi) { return Math.max(lo, Math.min(hi, v)); }
}

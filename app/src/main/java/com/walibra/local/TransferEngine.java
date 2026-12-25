package com.walibra.local;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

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
    /** Legacy pairing code length; still accepted, no longer generated. */
    public static final int LEGACY_CODE_DIGITS = 6;
    /** Pairing code length new pairings should generate. */
    public static final int STRONG_CODE_DIGITS = 8;
    /** Wait for the receiver's resume offset before starting at zero. */
    public static final long RESUME_ACK_TIMEOUT_MS = 3000;
    /** No ack progress for this long while sending = stalled transfer. */
    public static final long ACK_STALL_TIMEOUT_MS = 15000;
    /** No chunk progress for this long while receiving = stalled. */
    public static final long RECEIVE_STALL_TIMEOUT_MS = 20000;
    /** Socket read timeout for one frame; a peer may not hang us forever. */
    public static final long FRAME_READ_TIMEOUT_MS = 30000;
    /** TCP connect timeout when probing/connecting to the sender. */
    public static final long CONNECT_TIMEOUT_MS = 5000;
    /** Beacon lifetime; older beacons are replay and must be ignored. */
    public static final long BEACON_TTL_MS = 30000;
    /** Allowed clock difference between the two phones for beacons/QR. */
    public static final long CLOCK_SKEW_MS = 120000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private TransferEngine() {}

    // ---------- pairing input validation (simple Arabic) ----------
    /**
     * Accepts the legacy 6-digit code and the stronger 8-digit code, so
     * the sender can start generating 8 digits without the receiver's
     * input validation rejecting it. ASCII digits only.
     */
    public static boolean isValidCode(String code) {
        if (code == null) return false;
        String c = code.trim();
        if (c.length() != LEGACY_CODE_DIGITS && c.length() != STRONG_CODE_DIGITS) {
            return false;
        }
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /** True for codes new pairings should use: 8 digits or a QR secret. */
    public static boolean isStrongCode(String code) {
        if (code == null) return false;
        String c = code.trim();
        if (c.length() == STRONG_CODE_DIGITS) return isValidCode(c);
        if (c.length() < 10) return false;
        for (int i = 0; i < c.length(); i++) {
            char ch = c.charAt(i);
            boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z') || ch == '-';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * New pairing code: 8 digits from SecureRandom (10^8 possibilities,
     * 100x the legacy 6-digit space). Display it grouped, e.g. 1234 5678,
     * but compare/store it without spaces.
     */
    public static String generatePairingCode() {
        return String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
    }

    /**
     * High-entropy secret for the QR path, where nobody types it:
     * 20 Crockford-base32 characters, about 100 bits. A QR carrying this
     * instead of a digit code makes offline guessing infeasible; the
     * digit code remains only for manual entry.
     */
    public static String generateQrSecret() {
        final char[] alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
        byte[] raw = new byte[20];
        RANDOM.nextBytes(raw);
        StringBuilder sb = new StringBuilder(20);
        for (byte b : raw) sb.append(alphabet[b & 31]);
        return sb.toString();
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
                return "رُفض الاقتران. صحّح الرمز كما يظهر على المرسل، ثم حاول من جديد.";
            case "badcode":
                return "الرمز أرقام فقط كما يظهر على شاشة المرسل، دون مسافات.";
            case "badip":
                return "العنوان غير صحيح. اضغط «ابحث عن المرسل تلقائيًا» أو انسخ العنوان من شاشة المرسل.";
            case "stalled":
                return "توقف النقل ولم يصل تأكيد جديد. ما وصل محفوظ وسيُستأنف من حيث توقف، أو اضغط «حاول من جديد».";
            case "hash":
                return "وصل جزء تالف من الملف ورُفض. سيُعاد إرساله وحده، أو اضغط «حاول من جديد».";
            case "expired":
                return "انتهت صلاحية رمز الاقتران أو صورته. اعرض رمزًا جديدًا على المرسل ثم امسحه أو أدخله من جديد.";
            case "revoked":
                return "انتهت جلسة الاقتران السابقة. اقترن من جديد بالرمز الظاهر على المرسل ووافق على الاتصال.";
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
     * Legacy v1 beacon payload: host+port only, unauthenticated and with
     * no expiry, so it can be forged or replayed by anyone on the
     * network. Kept for compatibility; new code must use
     * {@link #beaconPayloadV2} or {@link #beaconPayloadAuthenticated}
     * and treat every beacon as a hint, never as trust.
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

    /** Parsed v2 beacon. {@code authenticated} is true only after MAC check. */
    public static final class Beacon {
        public final String host;
        public final int port;
        public final String sessionId;
        public final long issuedAtMs;
        public final long expiresAtMs;
        public final boolean authenticated;
        Beacon(String h, int p, String sid, long iat, long exp, boolean auth) {
            host = h; port = p; sessionId = sid;
            issuedAtMs = iat; expiresAtMs = exp; authenticated = auth;
        }
    }

    /**
     * V2 beacon: host+port plus the pairing session id and an expiry, so
     * a recorded beacon cannot be replayed later to lure the receiver to
     * a stale address. It is still only a discovery hint: anyone on the
     * network can forge one, so pairing must still require the code/QR
     * and the sender's approval, and the receiver must never auto-trust
     * or auto-connect from a beacon alone. When the receiver scanned the
     * QR, it should also require {@code sessionId} to match the QR's.
     * Never put the pairing code, or anything fast-derived from it, in a
     * beacon: a broadcast MAC keyed by a 6-digit code is a cheap offline
     * guessing oracle.
     */
    public static String beaconPayloadV2(String host, int port, String sessionId,
                                         long issuedAtMs) {
        return "WALIBRA2 " + host + " " + port + " " + sessionId + " "
                + issuedAtMs + " " + (issuedAtMs + BEACON_TTL_MS);
    }

    /**
     * Authenticated beacon for receivers that already hold a
     * high-entropy session secret (for example the QR salt): appends a
     * truncated HMAC-SHA256 over the whole payload. The secret must be
     * high-entropy; never pass the digit code here.
     */
    public static String beaconPayloadAuthenticated(String host, int port,
                                                    String sessionId, long issuedAtMs,
                                                    byte[] sessionSecret) {
        String base = beaconPayloadV2(host, port, sessionId, issuedAtMs);
        return base + " " + beaconMacHex(base, sessionSecret);
    }

    /** Parses a v2 beacon; null when malformed, expired, or from the future. */
    public static Beacon parseBeaconV2(String payload, long nowMs) {
        String[] p = payload == null ? null : payload.trim().split("\\s+");
        if (p == null || (p.length != 6 && p.length != 7)
                || !"WALIBRA2".equals(p[0]) || !isValidIpv4(p[1])
                || p[3].isEmpty() || p[3].length() > 64) {
            return null;
        }
        try {
            int port = Integer.parseInt(p[2]);
            long issued = Long.parseLong(p[4]);
            long expires = Long.parseLong(p[5]);
            if (port < 1 || port > 65535 || expires <= issued
                    || expires - issued > BEACON_TTL_MS + CLOCK_SKEW_MS
                    || nowMs > expires + CLOCK_SKEW_MS
                    || issued > nowMs + CLOCK_SKEW_MS) {
                return null;
            }
            return new Beacon(p[1], port, p[3], issued, expires, false);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Parses and MAC-verifies an authenticated beacon. Returns null on
     * any mismatch; the returned beacon has {@code authenticated=true}.
     */
    public static Beacon parseBeaconAuthenticated(String payload, byte[] sessionSecret,
                                                  long nowMs) {
        if (payload == null || sessionSecret == null || sessionSecret.length < 16) {
            return null;
        }
        String trimmed = payload.trim();
        int split = trimmed.lastIndexOf(' ');
        if (split <= 0) return null;
        String base = trimmed.substring(0, split);
        String presentedMac = trimmed.substring(split + 1);
        String expectedMac = beaconMacHex(base, sessionSecret);
        if (!constantTimeEqualsHex(expectedMac, presentedMac)) return null;
        Beacon b = parseBeaconV2(base, nowMs);
        if (b == null) return null;
        return new Beacon(b.host, b.port, b.sessionId, b.issuedAtMs,
                b.expiresAtMs, true);
    }

    private static String beaconMacHex(String base, byte[] sessionSecret) {
        if (sessionSecret == null || sessionSecret.length < 16) {
            throw new IllegalArgumentException(
                    "beacon secret must be at least 16 high-entropy bytes");
        }
        try {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(concat(
                    "WALIBRA/v2/beacon-key".getBytes(StandardCharsets.US_ASCII),
                    sessionSecret));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] tag = mac.doFinal(base.getBytes(StandardCharsets.UTF_8));
            Arrays.fill(key, (byte) 0);
            return toHex(Arrays.copyOf(tag, 16));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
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

    /**
     * File identity bound to the full content hash, so a .part file is
     * only ever resumed for byte-identical content. Prefer this over
     * {@link #fileId}, whose name/size/mtime can collide across versions.
     */
    public static String fileIdV2(String name, long size, String sha256Hex) {
        if (sha256Hex == null || sha256Hex.length() != 64) {
            throw new IllegalArgumentException("full SHA-256 hex required");
        }
        return "v2:" + size + ":" + sha256Hex.toLowerCase(Locale.ROOT);
    }

    // ---------- integrity: SHA-256 per chunk and per file ----------
    /** SHA-256 of {@code data} as lowercase hex. */
    public static String sha256Hex(byte[] data) {
        return sha256Hex(data, 0, data == null ? 0 : data.length);
    }

    /** SHA-256 of a slice as lowercase hex; this is the chunk digest. */
    public static String sha256Hex(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0
                || offset + length > data.length) {
            throw new IllegalArgumentException("invalid digest slice");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(data, offset, length);
            return toHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Constant-time comparison of two hex digests (case-insensitive). */
    public static boolean constantTimeEqualsHex(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(
                a.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                b.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Incremental SHA-256 for the contiguous prefix received so far (or
     * sent so far). {@link #hex()} snapshots without disturbing the
     * running digest, so an ack can carry the prefix digest at its
     * offset and the sender can verify the receiver holds exactly the
     * bytes it sent, not merely the same count.
     */
    public static final class DigestTracker {
        private final MessageDigest digest;
        private long bytes;
        public DigestTracker() {
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (Exception e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }
        public synchronized void update(byte[] data, int offset, int length) {
            if (length <= 0) return;
            digest.update(data, offset, length);
            bytes += length;
        }
        public synchronized long bytes() { return bytes; }
        public synchronized String hex() {
            try {
                return toHex(((MessageDigest) digest.clone()).digest());
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException("SHA-256 not cloneable", e);
            }
        }
    }

    /**
     * Receiver-side tracker that verifies every chunk's SHA-256 before
     * accepting it. A chunk whose digest does not match is rejected
     * whole (return -1) and the contiguous offset does not move, so
     * corrupted or substituted bytes can never enter the .part file or
     * be acknowledged. Overlaps are trimmed exactly as in
     * {@link ResumeTracker}; the digest always covers the chunk as sent.
     */
    public static final class VerifiedResumeTracker {
        private final ResumeTracker resume;
        private final DigestTracker prefix;
        public VerifiedResumeTracker(long total, long alreadyHave) {
            this(total, alreadyHave, new DigestTracker());
        }
        /**
         * Resume form: {@code prefixOfExisting} must already contain the
         * SHA-256 state of the {@code alreadyHave} bytes on disk (hash
         * the .part prefix before constructing), otherwise ack digests
         * cover only this run and will not match the sender's prefix.
         */
        public VerifiedResumeTracker(long total, long alreadyHave,
                                     DigestTracker prefixOfExisting) {
            this.resume = new ResumeTracker(total, alreadyHave);
            this.prefix = prefixOfExisting == null
                    ? new DigestTracker() : prefixOfExisting;
        }
        /**
         * Returns bytes to write from {@code data} (the tail of the
         * chunk), 0 for a gap/duplicate, or -1 when the chunk digest
         * does not match {@code expectedSha256Hex} (reject and re-ack
         * the current offset so the sender resends).
         */
        public synchronized int acceptVerified(long offset, byte[] data,
                                               String expectedSha256Hex) {
            if (data == null || expectedSha256Hex == null) return -1;
            if (!constantTimeEqualsHex(sha256Hex(data), expectedSha256Hex)) {
                return -1;
            }
            int write = resume.accept(offset, data.length);
            if (write > 0) {
                prefix.update(data, data.length - write, write);
            }
            return write;
        }
        public synchronized long contiguous() { return resume.contiguous(); }
        public synchronized boolean isComplete() { return resume.isComplete(); }
        /** Digest of the verified contiguous prefix accepted in this run. */
        public synchronized String prefixSha256Hex() { return prefix.hex(); }
        /** Ack binding file id, contiguous offset, and prefix digest. */
        public synchronized Ack ack(String fileId) {
            return new Ack(fileId, resume.contiguous(), prefix.hex());
        }
    }

    /**
     * One file acknowledgement: which file, how many contiguous bytes,
     * and the SHA-256 of that prefix. An ack that names another file,
     * claims bytes never sent, goes backwards, or carries the wrong
     * digest must not release the sender's window.
     */
    public static final class Ack {
        public final String fileId;
        public final long offset;
        public final String sha256Hex;
        public Ack(String fileId, long offset, String sha256Hex) {
            this.fileId = fileId == null ? "" : fileId;
            this.offset = offset;
            this.sha256Hex = sha256Hex == null ? ""
                    : sha256Hex.trim().toLowerCase(Locale.ROOT);
        }
        /** Wire form for a JSON string field: {@code id|offset|sha256hex}. */
        public String encode() {
            return fileId + "|" + offset + "|" + sha256Hex;
        }
        /** Parses {@link #encode()}; null when malformed. */
        public static Ack decode(String text) {
            if (text == null) return null;
            String[] p = text.trim().split("\\|", -1);
            if (p.length != 3 || p[0].isEmpty() || p[2].length() != 64) {
                return null;
            }
            try {
                long off = Long.parseLong(p[1]);
                if (off < 0) return null;
                for (int i = 0; i < p[2].length(); i++) {
                    char c = p[2].charAt(i);
                    boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F');
                    if (!hex) return null;
                }
                return new Ack(p[0], off, p[2]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        /**
         * Sender-side validation: same file, offset within what was
         * actually sent, not behind the last accepted ack, and the
         * prefix digest matches the sender's own digest at that offset
         * (pass null digest only for a legacy peer, accepting the weaker
         * offset-only check explicitly).
         */
        public boolean isValidFor(String expectedFileId, long sentBytes,
                                  long lastAckedOffset,
                                  String expectedPrefixSha256Hex) {
            if (!fileId.equals(expectedFileId)) return false;
            if (offset < 0 || offset > sentBytes || offset < lastAckedOffset) {
                return false;
            }
            return expectedPrefixSha256Hex == null
                    || constantTimeEqualsHex(sha256Hex, expectedPrefixSha256Hex);
        }
    }

    // ---------- stall detection / deadlines ----------
    /**
     * Detects a transfer that stopped making progress so the caller can
     * fail over to resume/retry instead of hanging forever. Feed every
     * ack (sender) or accepted chunk (receiver) to {@link #onProgress};
     * poll {@link #isStalled} from the wait loop. Progress means the
     * byte count actually increased; repeated acks of the same offset
     * do not reset the clock.
     */
    public static final class StallDetector {
        private final long timeoutMs;
        private long lastProgressBytes;
        private long lastProgressMs;
        private boolean started;
        public StallDetector(long timeoutMs) {
            if (timeoutMs <= 0) throw new IllegalArgumentException("timeout required");
            this.timeoutMs = timeoutMs;
        }
        public synchronized void start(long initialBytes, long nowMs) {
            lastProgressBytes = initialBytes;
            lastProgressMs = nowMs;
            started = true;
        }
        public synchronized void onProgress(long bytes, long nowMs) {
            if (!started || bytes > lastProgressBytes) {
                lastProgressBytes = bytes;
                lastProgressMs = nowMs;
                started = true;
            }
        }
        public synchronized boolean isStalled(long nowMs) {
            return started && nowMs - lastProgressMs > timeoutMs;
        }
        public synchronized long remainingMs(long nowMs) {
            if (!started) return timeoutMs;
            return Math.max(0, timeoutMs - (nowMs - lastProgressMs));
        }
        public synchronized long lastProgressBytes() { return lastProgressBytes; }
    }

    /** True when {@code nowMs} is past {@code startMs + timeoutMs}. */
    public static boolean deadlineExceeded(long startMs, long timeoutMs, long nowMs) {
        return nowMs - startMs > timeoutMs;
    }

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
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

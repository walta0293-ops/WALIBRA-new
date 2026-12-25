package com.walibra.local;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Pairing payload codec plus a dependency-free QR encoder/decoder.
 *
 * <p>Pairing text format:
 * {@code WALIBRA://192.168.1.5:8765?code=123456}, optionally with
 * {@code &salt=<base64url>} carrying the {@link SecureChannel} salt so
 * the scanning phone can derive the same keys, plus the offer
 * lifecycle fields {@code &sid=..&exp=<epoch-ms>&epoch=..} (the
 * SessionGuard session id / expiry / epoch, so a stale QR is rejected
 * before connecting) and the Wi-Fi Direct group credentials
 * {@code &wn=DIRECT-..&wp=<passphrase>}. The code (a high-entropy QR
 * secret, not the typed digit code) and the passphrase are secrets:
 * show this QR only to the phone being paired, and expire it quickly.
 *
 * <p>The QR encoder is a real QR Code generator (byte mode, UTF-8,
 * error-correction level M, versions 1-10, mask chosen by the standard
 * penalty rules), written from scratch because the app ships no QR
 * library. {@link #encodeMatrix(String)} returns modules as
 * {@code boolean[y][x]} ({@code true} = dark) <em>without</em> a quiet
 * zone; the caller draws it (e.g. into an Android Bitmap) and must add
 * a quiet zone of at least 4 light modules around it.
 *
 * <p>The decoder ({@link #decodeMatrix(boolean[][])},
 * {@link #decodeGrayscale(int[][])}) reads codes produced by this
 * encoder, including Reed-Solomon error correction, and tolerates
 * 90-degree rotations. The grayscale entry point thresholds the image
 * (Otsu, with a local adaptive threshold as fallback for uneven
 * light), locates the three finder patterns by their 1:1:3:1:1 run
 * ratio, refines the fourth corner from the alignment pattern when
 * present, and samples the module grid through a perspective
 * homography — so a code photographed at an angle, rotated in the
 * plane, or off-centre among other dark objects still decodes. The
 * old axis-aligned bounding-box sampler remains as a fallback. It is
 * still not a full scanner library: the whole code (with quiet zone)
 * must be in frame and reasonably sharp.
 *
 * <p>Pure Java (no Android APIs) so it can be unit-tested on the host JVM.
 */
public final class QrCodec {
    public static final String SCHEME = "WALIBRA";
    public static final int MIN_VERSION = 1;
    public static final int MAX_VERSION = 10;
    /** Longest UTF-8 payload that fits version 10, level M, byte mode. */
    public static final int MAX_PAYLOAD_BYTES = 213;

    private QrCodec() {}

    // ------------------------------------------------------------------
    // Pairing payload
    // ------------------------------------------------------------------

    /** Parsed pairing payload. The code is secret; {@link #toString()} hides it. */
    public static final class PairingInfo {
        private final String host;
        private final int port;
        private final String code;
        private final byte[] salt; // may be null
        private final String sessionId; // may be null (legacy payload)
        private final long expiresAtMs; // 0 = legacy payload, no expiry carried
        private final long epoch; // 0 = legacy payload
        private final String wifiName; // may be null
        private final String wifiPassphrase; // may be null

        public PairingInfo(String host, int port, String code, byte[] salt) {
            this(host, port, code, salt, null, 0, 0, null, null);
        }

        public PairingInfo(String host, int port, String code, byte[] salt,
                           String sessionId, long expiresAtMs, long epoch,
                           String wifiName, String wifiPassphrase) {
            this.host = validateHost(host);
            this.port = validatePort(port);
            this.code = validateCode(code);
            this.salt = validateSalt(salt);
            this.sessionId = validateOptionalToken(sessionId, "session id", 64);
            if (expiresAtMs < 0 || epoch < 0) {
                throw new IllegalArgumentException("exp/epoch must not be negative");
            }
            this.expiresAtMs = expiresAtMs;
            this.epoch = epoch;
            this.wifiName = validateOptionalToken(wifiName, "wifi name", 32);
            this.wifiPassphrase =
                    validateOptionalToken(wifiPassphrase, "wifi passphrase", 63);
            if ((wifiName == null) != (wifiPassphrase == null)) {
                throw new IllegalArgumentException(
                        "wifi name and passphrase must come together");
            }
        }

        /** IPv4, hostname, or IPv6 literal (without brackets). */
        public String host() { return host; }
        public int port() { return port; }
        /** Secret pairing code. Do not log it. */
        public String code() { return code; }
        /** SecureChannel salt, or null if the payload carried none. */
        public byte[] salt() { return salt == null ? null : salt.clone(); }
        public boolean hasSalt() { return salt != null; }
        /** SessionGuard session id, or null for a legacy payload. */
        public String sessionId() { return sessionId; }
        /** Offer expiry (epoch ms), or 0 for a legacy payload. */
        public long expiresAtMs() { return expiresAtMs; }
        /** Offer epoch, or 0 for a legacy payload. */
        public long epoch() { return epoch; }
        /** Wi-Fi Direct group name (DIRECT-..), or null if not carried. */
        public String wifiName() { return wifiName; }
        /** Wi-Fi Direct group passphrase (secret), or null. */
        public String wifiPassphrase() { return wifiPassphrase; }
        public boolean hasWifi() { return wifiName != null; }
        /**
         * True when this QR is already stale at {@code nowMs} (with a
         * small clock-skew allowance): reject it before connecting.
         * Legacy payloads without an expiry are treated as expired
         * here, so new pairings never silently accept them.
         */
        public boolean isExpired(long nowMs, long clockSkewMs) {
            return expiresAtMs <= 0 || nowMs > expiresAtMs + Math.max(0, clockSkewMs);
        }

        @Override public String toString() {
            return "PairingInfo{" + host + ":" + port + ", code=***, salt="
                    + (salt == null ? "none" : salt.length + " bytes")
                    + ", sid=" + sessionId + ", exp=" + expiresAtMs
                    + ", epoch=" + epoch
                    + ", wifi=" + (wifiName == null ? "none" : wifiName + "/***")
                    + "}";
        }
    }

    /** {@code WALIBRA://host:port?code=...} with the code percent-encoded. */
    public static String encodePairing(String host, int port, String code) {
        return encodePairing(host, port, code, null);
    }

    /** As above, plus {@code &salt=<base64url>} when a salt is given. */
    public static String encodePairing(String host, int port, String code, byte[] salt) {
        return encodePairing(host, port, code, salt, null, 0, 0, null, null);
    }

    /**
     * Full pairing payload: code (QR secret) + salt + offer lifecycle
     * ({@code sid}/{@code exp}/{@code epoch}) + optional Wi-Fi Direct
     * group name/passphrase. Null/zero optional fields are omitted.
     */
    public static String encodePairing(String host, int port, String code, byte[] salt,
                                       String sessionId, long expiresAtMs, long epoch,
                                       String wifiName, String wifiPassphrase) {
        // PairingInfo validates every field (including wifi pairing).
        PairingInfo info = new PairingInfo(host, port, code, salt,
                sessionId, expiresAtMs, epoch, wifiName, wifiPassphrase);
        StringBuilder sb = new StringBuilder();
        sb.append(SCHEME).append("://");
        if (info.host.indexOf(':') >= 0) sb.append('[').append(info.host).append(']');
        else sb.append(info.host);
        sb.append(':').append(info.port);
        sb.append("?code=").append(percentEncode(info.code));
        if (info.salt != null) sb.append("&salt=").append(base64UrlEncode(info.salt));
        if (info.sessionId != null) {
            sb.append("&sid=").append(percentEncode(info.sessionId));
        }
        if (info.expiresAtMs > 0) sb.append("&exp=").append(info.expiresAtMs);
        if (info.epoch > 0) sb.append("&epoch=").append(info.epoch);
        if (info.wifiName != null) {
            sb.append("&wn=").append(percentEncode(info.wifiName));
            sb.append("&wp=").append(percentEncode(info.wifiPassphrase));
        }
        return sb.toString();
    }

    /**
     * Strictly parses a pairing payload. Scheme is case-insensitive;
     * unknown or duplicated parameters, a missing code, a bad port, or
     * a malformed host are rejected.
     */
    public static PairingInfo parsePairing(String text) {
        if (text == null) throw new IllegalArgumentException("pairing text required");
        String t = text.trim();
        String prefix = SCHEME + "://";
        if (t.length() < prefix.length()
                || !t.substring(0, prefix.length()).equalsIgnoreCase(prefix)) {
            throw new IllegalArgumentException("not a WALIBRA pairing payload");
        }
        String rest = t.substring(prefix.length());
        int q = rest.indexOf('?');
        if (q < 0) throw new IllegalArgumentException("pairing payload has no query");
        String authority = rest.substring(0, q);
        String query = rest.substring(q + 1);
        if (authority.isEmpty() || authority.indexOf('/') >= 0
                || authority.indexOf('@') >= 0 || authority.indexOf('#') >= 0) {
            throw new IllegalArgumentException("bad pairing authority");
        }
        String host;
        String portText;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0 || close + 1 >= authority.length() || authority.charAt(close + 1) != ':') {
                throw new IllegalArgumentException("bad IPv6 pairing authority");
            }
            host = authority.substring(1, close);
            portText = authority.substring(close + 2);
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("pairing payload has no port");
            host = authority.substring(0, colon);
            portText = authority.substring(colon + 1);
        }
        int port;
        try {
            if (portText.isEmpty() || portText.length() > 5) throw new NumberFormatException();
            for (int i = 0; i < portText.length(); i++) {
                if (!Character.isDigit(portText.charAt(i))) throw new NumberFormatException();
            }
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad pairing port: " + portText);
        }

        String code = null;
        byte[] salt = null;
        String sessionId = null, wifiName = null, wifiPassphrase = null;
        long expiresAtMs = 0, epoch = 0;
        boolean seenSalt = false;
        boolean seenVersion = false;
        boolean seenSid = false, seenExp = false, seenEpoch = false;
        boolean seenWifiName = false, seenWifiPass = false;
        if (query.isEmpty()) throw new IllegalArgumentException("pairing query is empty");
        for (String pair : query.split("&", -1)) {
            int eq = pair.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("bad pairing parameter: " + pair);
            String key = pair.substring(0, eq);
            String value = pair.substring(eq + 1);
            switch (key) {
                case "code":
                    if (code != null) throw new IllegalArgumentException("duplicate code parameter");
                    code = percentDecode(value);
                    break;
                case "salt":
                    if (seenSalt) throw new IllegalArgumentException("duplicate salt parameter");
                    seenSalt = true;
                    salt = base64UrlDecode(value);
                    break;
                case "v":
                    if (seenVersion || !"1".equals(value)) {
                        throw new IllegalArgumentException("unsupported pairing version");
                    }
                    seenVersion = true;
                    break;
                case "sid":
                    if (seenSid) throw new IllegalArgumentException("duplicate sid parameter");
                    seenSid = true;
                    sessionId = percentDecode(value);
                    break;
                case "exp":
                    if (seenExp) throw new IllegalArgumentException("duplicate exp parameter");
                    seenExp = true;
                    expiresAtMs = parseNonNegativeLong(value, "exp");
                    break;
                case "epoch":
                    if (seenEpoch) {
                        throw new IllegalArgumentException("duplicate epoch parameter");
                    }
                    seenEpoch = true;
                    epoch = parseNonNegativeLong(value, "epoch");
                    break;
                case "wn":
                    if (seenWifiName) {
                        throw new IllegalArgumentException("duplicate wn parameter");
                    }
                    seenWifiName = true;
                    wifiName = percentDecode(value);
                    break;
                case "wp":
                    if (seenWifiPass) {
                        throw new IllegalArgumentException("duplicate wp parameter");
                    }
                    seenWifiPass = true;
                    wifiPassphrase = percentDecode(value);
                    break;
                default:
                    throw new IllegalArgumentException("unknown pairing parameter: " + key);
            }
        }
        if (code == null) throw new IllegalArgumentException("pairing payload has no code");
        return new PairingInfo(host, port, code, salt, sessionId,
                expiresAtMs, epoch, wifiName, wifiPassphrase);
    }

    private static String validateHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) {
            throw new IllegalArgumentException("host required");
        }
        String h = host.trim();
        if (!h.equals(host)) throw new IllegalArgumentException("host has surrounding spaces");
        if (h.indexOf(':') >= 0) { // IPv6 literal, light validation
            for (int i = 0; i < h.length(); i++) {
                char c = h.charAt(i);
                boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F') || c == ':' || c == '.';
                if (!ok) throw new IllegalArgumentException("bad IPv6 host: " + host);
            }
            return h;
        }
        boolean allNumericDots = true;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!Character.isDigit(c) && c != '.') { allNumericDots = false; break; }
        }
        if (allNumericDots) { // must be a dotted quad
            String[] parts = h.split("\\.", -1);
            if (parts.length != 4) throw new IllegalArgumentException("bad IPv4 host: " + host);
            for (String part : parts) {
                if (part.isEmpty() || part.length() > 3) {
                    throw new IllegalArgumentException("bad IPv4 host: " + host);
                }
                int v = Integer.parseInt(part);
                if (v > 255 || (part.length() > 1 && part.charAt(0) == '0')) {
                    throw new IllegalArgumentException("bad IPv4 host: " + host);
                }
            }
            return h;
        }
        for (String label : h.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")) {
                throw new IllegalArgumentException("bad host: " + host);
            }
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '-';
                if (!ok) throw new IllegalArgumentException("bad host: " + host);
            }
        }
        return h;
    }

    private static int validatePort(int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("bad port: " + port);
        return port;
    }

    private static String validateCode(String code) {
        if (code == null || code.isEmpty() || code.length() > 64) {
            throw new IllegalArgumentException("pairing code must be 1-64 characters");
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("pairing code has whitespace/control characters");
            }
        }
        return code;
    }

    private static byte[] validateSalt(byte[] salt) {
        if (salt == null) return null;
        if (salt.length < SecureChannel.SALT_BYTES || salt.length > 64) {
            throw new IllegalArgumentException(
                    "salt must be " + SecureChannel.SALT_BYTES + "-64 bytes");
        }
        return salt.clone();
    }

    private static String validateOptionalToken(String value, String what, int max) {
        if (value == null) return null;
        if (value.isEmpty() || value.length() > max) {
            throw new IllegalArgumentException(what + " must be 1-" + max + " characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(what + " has whitespace/control characters");
            }
        }
        return value;
    }

    private static long parseNonNegativeLong(String value, String what) {
        if (value.isEmpty() || value.length() > 19) {
            throw new IllegalArgumentException("bad " + what + ": " + value);
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                throw new IllegalArgumentException("bad " + what + ": " + value);
            }
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad " + what + ": " + value);
        }
    }

    private static String percentEncode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 0xFF;
            boolean unreserved = (v >= 'A' && v <= 'Z') || (v >= 'a' && v <= 'z')
                    || (v >= '0' && v <= '9') || v == '-' || v == '.' || v == '_' || v == '~';
            if (unreserved) sb.append((char) v);
            else sb.append('%').append("0123456789ABCDEF".charAt(v >> 4))
                    .append("0123456789ABCDEF".charAt(v & 0xF));
        }
        return sb.toString();
    }

    private static String percentDecode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) throw new IllegalArgumentException("bad percent escape");
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("bad percent escape");
                out.write((hi << 4) | lo);
                i += 2;
            } else if (c < 0x80) {
                out.write(c); // '+' stays a literal plus, we never emit it for space
            } else {
                byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(bytes, 0, bytes.length);
            }
        }
        return decodeUtf8Strict(out.toByteArray(), "pairing code is not valid UTF-8");
    }

    private static final String B64URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    private static String base64UrlEncode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            sb.append(B64URL.charAt(b0 >> 2));
            sb.append(B64URL.charAt(((b0 & 3) << 4) | (b1 >> 4)));
            if (i + 1 < data.length) sb.append(B64URL.charAt(((b1 & 0xF) << 2) | (b2 >> 6)));
            if (i + 2 < data.length) sb.append(B64URL.charAt(b2 & 0x3F));
        }
        return sb.toString();
    }

    private static byte[] base64UrlDecode(String s) {
        if (s.isEmpty() || s.length() % 4 == 1) {
            throw new IllegalArgumentException("bad salt encoding");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = B64URL.indexOf(s.charAt(i));
            if (v < 0) throw new IllegalArgumentException("bad salt encoding");
            buffer = (buffer << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // QR tables (error-correction level M, versions 1-10)
    // ------------------------------------------------------------------

    private static final int[] EC_PER_BLOCK_M =
            {10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[][] DATA_CW_PER_BLOCK_M = {
            {16}, {28}, {44}, {32, 32}, {43, 43}, {27, 27, 27, 27},
            {31, 31, 31, 31}, {38, 38, 39, 39}, {36, 36, 36, 37, 37},
            {43, 43, 43, 43, 44}};
    private static final int[][] ALIGNMENT_CENTERS = {
            {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
            {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}};
    private static final int[] REMAINDER_BITS = {0, 7, 7, 7, 7, 7, 0, 0, 0, 0};

    private static int dataCodewords(int version) {
        int sum = 0;
        for (int n : DATA_CW_PER_BLOCK_M[version - 1]) sum += n;
        return sum;
    }

    private static int totalCodewords(int version) {
        return dataCodewords(version)
                + EC_PER_BLOCK_M[version - 1] * DATA_CW_PER_BLOCK_M[version - 1].length;
    }

    private static int byteCapacity(int version) {
        int lengthBits = version <= 9 ? 8 : 16;
        return (dataCodewords(version) * 8 - 4 - lengthBits) / 8;
    }

    // ------------------------------------------------------------------
    // QR encoding
    // ------------------------------------------------------------------

    /**
     * Encodes text (UTF-8, byte mode, level M) into a QR module matrix
     * {@code [y][x]}, {@code true} = dark, without quiet zone. The
     * smallest fitting version 1-10 is chosen.
     */
    public static boolean[][] encodeMatrix(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("QR text required");
        }
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = MIN_VERSION; v <= MAX_VERSION; v++) {
            if (data.length <= byteCapacity(v)) { version = v; break; }
        }
        if (version < 0) {
            throw new IllegalArgumentException("QR payload too long: " + data.length
                    + " bytes (max " + MAX_PAYLOAD_BYTES + ")");
        }
        byte[] codewords = buildCodewords(data, version);
        int size = version * 4 + 17;

        int[][] modules = new int[size][size];
        boolean[][] function = new boolean[size][size];
        for (int[] row : modules) Arrays.fill(row, -1);
        drawFunctionPatterns(modules, function, version);
        placeDataBits(modules, function, codewords, version);

        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = new boolean[size][size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    boolean dark = modules[y][x] == 1;
                    if (!function[y][x] && maskBit(mask, x, y)) dark = !dark;
                    candidate[y][x] = dark;
                }
            }
            drawFormatBits(candidate, mask);
            int penalty = penaltyScore(candidate);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                best = candidate;
            }
        }
        return best;
    }

    /** QR matrix carrying the pairing payload (with salt if given). */
    public static boolean[][] encodePairingMatrix(String host, int port, String code, byte[] salt) {
        return encodeMatrix(encodePairing(host, port, code, salt));
    }

    /** QR matrix carrying the full payload (offer lifecycle + Wi-Fi). */
    public static boolean[][] encodePairingMatrix(String host, int port, String code,
                                                  byte[] salt, String sessionId,
                                                  long expiresAtMs, long epoch,
                                                  String wifiName, String wifiPassphrase) {
        return encodeMatrix(encodePairing(host, port, code, salt, sessionId,
                expiresAtMs, epoch, wifiName, wifiPassphrase));
    }

    /** Renders a matrix to grayscale luminance (0 dark, 255 light) with quiet zone. */
    public static int[][] renderGrayscale(boolean[][] matrix, int scale, int quietModules) {
        validateMatrix(matrix);
        if (scale < 1 || quietModules < 0) {
            throw new IllegalArgumentException("scale >= 1 and quietModules >= 0 required");
        }
        int size = matrix.length;
        int dim = (size + 2 * quietModules) * scale;
        int[][] img = new int[dim][dim];
        for (int[] row : img) Arrays.fill(row, 255);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (!matrix[y][x]) continue;
                int py = (y + quietModules) * scale;
                int px = (x + quietModules) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    Arrays.fill(img[py + dy], px, px + scale, 0);
                }
            }
        }
        return img;
    }

    /** Text rendering for logs/tests, including a quiet zone. */
    public static String toAscii(boolean[][] matrix, int quietModules) {
        validateMatrix(matrix);
        StringBuilder sb = new StringBuilder();
        int size = matrix.length;
        for (int y = -quietModules; y < size + quietModules; y++) {
            for (int x = -quietModules; x < size + quietModules; x++) {
                boolean dark = x >= 0 && y >= 0 && x < size && y < size && matrix[y][x];
                sb.append(dark ? "██" : "  ");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static byte[] buildCodewords(byte[] data, int version) {
        int dataCw = dataCodewords(version);
        BitBuffer bits = new BitBuffer();
        bits.append(0b0100, 4); // byte mode
        bits.append(data.length, version <= 9 ? 8 : 16);
        for (byte b : data) bits.append(b & 0xFF, 8);
        int capacityBits = dataCw * 8;
        bits.append(0, Math.min(4, capacityBits - bits.length())); // terminator
        bits.append(0, (8 - bits.length() % 8) % 8); // align to byte
        for (int pad = 0xEC; bits.length() < capacityBits; pad ^= 0xEC ^ 0x11) {
            bits.append(pad, 8);
        }
        byte[] dataBytes = bits.toBytes();
        if (dataBytes.length != dataCw) throw new IllegalStateException("codeword size mismatch");

        // Split into blocks, compute EC per block, interleave.
        int[] blockSizes = DATA_CW_PER_BLOCK_M[version - 1];
        int ecLen = EC_PER_BLOCK_M[version - 1];
        byte[][] blocks = new byte[blockSizes.length][];
        byte[][] ecs = new byte[blockSizes.length][];
        int offset = 0;
        for (int i = 0; i < blockSizes.length; i++) {
            blocks[i] = Arrays.copyOfRange(dataBytes, offset, offset + blockSizes[i]);
            offset += blockSizes[i];
            ecs[i] = rsComputeRemainder(blocks[i], rsComputeDivisor(ecLen));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int maxBlock = 0;
        for (int n : blockSizes) maxBlock = Math.max(maxBlock, n);
        for (int i = 0; i < maxBlock; i++) {
            for (byte[] block : blocks) if (i < block.length) out.write(block[i]);
        }
        for (int i = 0; i < ecLen; i++) {
            for (byte[] ec : ecs) out.write(ec[i]);
        }
        return out.toByteArray();
    }

    private static void drawFunctionPatterns(int[][] m, boolean[][] fn, int version) {
        int size = m.length;
        for (int i = 0; i < size; i++) { // timing
            setFunction(m, fn, 6, i, i % 2 == 0);
            setFunction(m, fn, i, 6, i % 2 == 0);
        }
        drawFinder(m, fn, 3, 3);
        drawFinder(m, fn, size - 4, 3);
        drawFinder(m, fn, 3, size - 4);
        int[] centers = ALIGNMENT_CENTERS[version - 1];
        for (int cy : centers) {
            for (int cx : centers) {
                boolean corner = (cx == centers[0] && cy == centers[0])
                        || (cx == centers[0] && cy == centers[centers.length - 1])
                        || (cx == centers[centers.length - 1] && cy == centers[0]);
                if (!corner) drawAlignment(m, fn, cx, cy);
            }
        }
        drawFormatBits(m, fn, 0); // reserve format modules
        if (version >= 7) drawVersionBits(m, fn, version);
    }

    private static void setFunction(int[][] m, boolean[][] fn, int x, int y, boolean dark) {
        if (x < 0 || y < 0 || x >= m.length || y >= m.length) return;
        m[y][x] = dark ? 1 : 0;
        fn[y][x] = true;
    }

    private static void drawFinder(int[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunction(m, fn, cx + dx, cy + dy, dist != 2 && dist != 4);
            }
        }
    }

    private static void drawAlignment(int[][] m, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunction(m, fn, cx + dx, cy + dy,
                        Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    /** Format bits for level M (indicator 00) and the given mask. */
    private static int formatBits(int mask) {
        int data = mask; // EC level M indicator is 0b00
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        return ((data << 10) | rem) ^ 0x5412;
    }

    private static void drawFormatBits(int[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        int bits = formatBits(mask);
        for (int i = 0; i <= 5; i++) setFunction(m, fn, 8, i, getBit(bits, i));
        setFunction(m, fn, 8, 7, getBit(bits, 6));
        setFunction(m, fn, 8, 8, getBit(bits, 7));
        setFunction(m, fn, 7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++) setFunction(m, fn, 14 - i, 8, getBit(bits, i));
        for (int i = 0; i < 8; i++) setFunction(m, fn, size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++) setFunction(m, fn, 8, size - 15 + i, getBit(bits, i));
        setFunction(m, fn, 8, size - 8, true); // dark module
    }

    private static void drawFormatBits(boolean[][] m, int mask) {
        int size = m.length;
        int bits = formatBits(mask);
        for (int i = 0; i <= 5; i++) m[i][8] = getBit(bits, i);
        m[7][8] = getBit(bits, 6);
        m[8][8] = getBit(bits, 7);
        m[8][7] = getBit(bits, 8);
        for (int i = 9; i < 15; i++) m[8][14 - i] = getBit(bits, i);
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = getBit(bits, i);
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = getBit(bits, i);
        m[size - 8][8] = true;
    }

    private static void drawVersionBits(int[][] m, boolean[][] fn, int version) {
        int size = m.length;
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = (version << 12) | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = getBit(bits, i);
            setFunction(m, fn, size - 11 + i % 3, i / 3, dark);
            setFunction(m, fn, i / 3, size - 11 + i % 3, dark);
        }
    }

    private static boolean getBit(int value, int index) {
        return ((value >>> index) & 1) != 0;
    }

    private static void placeDataBits(int[][] m, boolean[][] fn, byte[] codewords, int version) {
        int size = m.length;
        int totalBits = codewords.length * 8 + REMAINDER_BITS[version - 1];
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5; // skip timing column
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!fn[y][x]) {
                        boolean dark = false;
                        if (i < codewords.length * 8) {
                            dark = getBit(codewords[i >>> 3] & 0xFF, 7 - (i & 7));
                        }
                        m[y][x] = dark ? 1 : 0;
                        i++;
                    }
                }
            }
        }
        if (i != totalBits) throw new IllegalStateException("data module count mismatch");
    }

    private static boolean maskBit(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (y / 2 + x / 3) % 2 == 0;
            case 5: return (x * y) % 2 + (x * y) % 3 == 0;
            case 6: return ((x * y) % 2 + (x * y) % 3) % 2 == 0;
            case 7: return ((x + y) % 2 + (x * y) % 3) % 2 == 0;
            default: throw new IllegalArgumentException("mask " + mask);
        }
    }

    /** Standard QR mask penalty rules (lower is better). */
    private static int penaltyScore(boolean[][] m) {
        int size = m.length;
        int penalty = 0;
        // Rule 1: runs of >=5 same-colour modules in rows and columns.
        for (int y = 0; y < size; y++) {
            penalty += runPenalty(m[y]);
            boolean[] col = new boolean[size];
            for (int x = 0; x < size; x++) col[x] = m[x][y];
            penalty += runPenalty(col);
        }
        // Rule 2: 2x2 same-colour blocks.
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x]
                        && m[y][x] == m[y + 1][x + 1]) penalty += 3;
            }
        }
        // Rule 3: finder-like pattern with a 4-module light run beside it.
        for (int y = 0; y < size; y++) {
            penalty += finderLikePenalty(m[y]);
            boolean[] col = new boolean[size];
            for (int x = 0; x < size; x++) col[x] = m[x][y];
            penalty += finderLikePenalty(col);
        }
        // Rule 4: dark-module proportion away from 50%.
        int dark = 0;
        for (boolean[] row : m) for (boolean cell : row) if (cell) dark++;
        int total = size * size;
        int k = (int) ((Math.abs(dark * 20L - total * 10L) + total - 1) / total) - 1;
        penalty += Math.max(0, k) * 10;
        return penalty;
    }

    private static int runPenalty(boolean[] line) {
        int penalty = 0;
        int run = 1;
        for (int i = 1; i <= line.length; i++) {
            if (i < line.length && line[i] == line[i - 1]) {
                run++;
            } else {
                if (run >= 5) penalty += 3 + (run - 5);
                run = 1;
            }
        }
        return penalty;
    }

    private static int finderLikePenalty(boolean[] line) {
        int penalty = 0;
        for (int i = 0; i + 11 <= line.length; i++) {
            boolean a = !line[i] && !line[i + 1] && !line[i + 2] && !line[i + 3]
                    && line[i + 4] && !line[i + 5] && line[i + 6] && line[i + 7]
                    && line[i + 8] && !line[i + 9] && line[i + 10];
            boolean b = line[i] && !line[i + 1] && line[i + 2] && line[i + 3]
                    && line[i + 4] && !line[i + 5] && line[i + 6]
                    && !line[i + 7] && !line[i + 8] && !line[i + 9] && !line[i + 10];
            if (a || b) penalty += 40;
        }
        return penalty;
    }

    private static final class BitBuffer {
        private final List<Boolean> bits = new ArrayList<>();
        void append(int value, int length) {
            for (int i = length - 1; i >= 0; i--) bits.add(((value >>> i) & 1) != 0);
        }
        int length() { return bits.size(); }
        byte[] toBytes() {
            byte[] out = new byte[bits.size() / 8];
            for (int i = 0; i < bits.size(); i++) {
                if (bits.get(i)) out[i >>> 3] |= (byte) (1 << (7 - (i & 7)));
            }
            return out;
        }
    }

    // ------------------------------------------------------------------
    // QR decoding
    // ------------------------------------------------------------------

    /**
     * Decodes a module matrix (no quiet zone) produced by
     * {@link #encodeMatrix(String)}; any 90-degree rotation is accepted
     * and Reed-Solomon correction repairs a few damaged modules.
     */
    public static String decodeMatrix(boolean[][] matrix) {
        validateMatrix(matrix);
        IllegalArgumentException failure = null;
        boolean[][] current = matrix;
        for (int rotation = 0; rotation < 4; rotation++) {
            try {
                return decodeOriented(current);
            } catch (IllegalArgumentException e) {
                if (failure == null) failure = e;
            }
            current = rotateClockwise(current);
        }
        throw new IllegalArgumentException("QR matrix could not be decoded", failure);
    }

    /** Decodes a matrix and parses it as a pairing payload. */
    public static PairingInfo decodePairingMatrix(boolean[][] matrix) {
        return parsePairing(decodeMatrix(matrix));
    }

    /**
     * Grayscale camera detector with perspective correction: threshold,
     * finder-pattern detection, homography grid sampling, then
     * {@link #decodeMatrix(boolean[][])}. The code may be rotated,
     * tilted (perspective-distorted) and off-centre; the whole code
     * with its quiet zone must be in frame. Luminance is 0-255,
     * {@code image[y][x]}.
     */
    public static String decodeGrayscale(int[][] image) {
        if (image == null || image.length == 0 || image[0] == null || image[0].length == 0) {
            throw new IllegalArgumentException("image required");
        }
        int height = image.length;
        int width = image[0].length;
        int[] flat = new int[width * height];
        for (int y = 0; y < height; y++) {
            if (image[y] == null || image[y].length != width) {
                throw new IllegalArgumentException("image rows must all have the same width");
            }
            System.arraycopy(image[y], 0, flat, y * width, width);
        }
        return decodeGrayscale(flat, width, height);
    }

    /** Flat-array form of {@link #decodeGrayscale(int[][])} (row-major). */
    public static String decodeGrayscale(int[] luminance, int width, int height) {
        if (luminance == null || width <= 0 || height <= 0
                || luminance.length != width * height) {
            throw new IllegalArgumentException("bad image dimensions");
        }
        int[] histogram = new int[256];
        for (int v : luminance) {
            if (v < 0 || v > 255) throw new IllegalArgumentException("luminance out of range");
            histogram[v]++;
        }
        int threshold = otsuThreshold(histogram, luminance.length);
        boolean[][] dark = new boolean[height][width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                dark[y][x] = luminance[y * width + x] <= threshold;
            }
        }
        try {
            return decodeBinary(dark);
        } catch (IllegalArgumentException first) {
            // Uneven light defeats a global threshold: retry with a
            // local adaptive threshold, then with inverted polarity.
            try {
                return decodeBinary(adaptiveThreshold(luminance, width, height));
            } catch (IllegalArgumentException second) {
                boolean[][] inverted = new boolean[height][width];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) inverted[y][x] = !dark[y][x];
                }
                try {
                    return decodeBinary(inverted);
                } catch (IllegalArgumentException third) {
                    throw first;
                }
            }
        }
    }

    /** Local-mean adaptive threshold (integral image), for uneven light. */
    private static boolean[][] adaptiveThreshold(int[] luminance, int width, int height) {
        long[] integral = new long[(width + 1) * (height + 1)];
        for (int y = 0; y < height; y++) {
            long rowSum = 0;
            for (int x = 0; x < width; x++) {
                rowSum += luminance[y * width + x];
                integral[(y + 1) * (width + 1) + x + 1] =
                        integral[y * (width + 1) + x + 1] + rowSum;
            }
        }
        int radius = Math.max(8, Math.min(width, height) / 16);
        boolean[][] dark = new boolean[height][width];
        for (int y = 0; y < height; y++) {
            int y0 = Math.max(0, y - radius), y1 = Math.min(height, y + radius + 1);
            for (int x = 0; x < width; x++) {
                int x0 = Math.max(0, x - radius), x1 = Math.min(width, x + radius + 1);
                long sum = integral[y1 * (width + 1) + x1] - integral[y0 * (width + 1) + x1]
                        - integral[y1 * (width + 1) + x0] + integral[y0 * (width + 1) + x0];
                double mean = (double) sum / ((x1 - x0) * (y1 - y0));
                dark[y][x] = luminance[y * width + x] < mean - 10;
            }
        }
        return dark;
    }

    /**
     * Decodes a thresholded image ({@code dark[y][x]}, true = dark pixel).
     * Tries perspective-corrected finder detection first (rotated /
     * tilted codes), then the axis-aligned bounding-box sampler.
     */
    public static String decodeBinary(boolean[][] dark) {
        if (dark == null || dark.length == 0 || dark[0] == null || dark[0].length == 0) {
            throw new IllegalArgumentException("image required");
        }
        int height = dark.length;
        int width = dark[0].length;
        for (int y = 0; y < height; y++) {
            if (dark[y] == null || dark[y].length != width) {
                throw new IllegalArgumentException("image rows must all have the same width");
            }
        }
        try {
            return decodePerspective(dark);
        } catch (IllegalArgumentException perspectiveFailure) {
            try {
                return decodeAxisAligned(dark, perspectiveFailure);
            } catch (IllegalArgumentException axisFailure) {
                // A code rotated in the plane (e.g. ~35 degrees) defeats
                // the axis-aligned finder scan: its horizontal/vertical
                // run ratios through a finder centre are no longer
                // 1:1:3:1:1. Orientation is modulo 90 degrees (the
                // matrix decoder accepts 90-degree rotations), so
                // retrying the perspective detector on the image rotated
                // by 15-degree steps leaves at most 7.5 degrees of
                // residual rotation, which the finder scan tolerates.
                // Only reached when both detectors already failed, and
                // format/RS checks still gate every candidate, so this
                // cannot turn a non-QR image into a false decode.
                for (int degrees = 15; degrees < 90; degrees += 15) {
                    try {
                        return decodePerspective(rotateBinary(dark, degrees));
                    } catch (IllegalArgumentException rotatedFailure) {
                        // try the next orientation
                    }
                }
                throw axisFailure;
            }
        }
    }

    /** Nearest-neighbour rotation of a binary image by {@code degrees}. */
    private static boolean[][] rotateBinary(boolean[][] dark, int degrees) {
        int height = dark.length, width = dark[0].length;
        double rad = Math.toRadians(degrees);
        double cos = Math.cos(rad), sin = Math.sin(rad);
        int newWidth = (int) Math.ceil(Math.abs(width * cos) + Math.abs(height * sin));
        int newHeight = (int) Math.ceil(Math.abs(width * sin) + Math.abs(height * cos));
        boolean[][] out = new boolean[newHeight][newWidth];
        double cx = (width - 1) / 2.0, cy = (height - 1) / 2.0;
        double ncx = (newWidth - 1) / 2.0, ncy = (newHeight - 1) / 2.0;
        for (int y = 0; y < newHeight; y++) {
            for (int x = 0; x < newWidth; x++) {
                // Inverse-map the output pixel into the source image.
                double dx = x - ncx, dy = y - ncy;
                int sx = (int) Math.round(cx + dx * cos + dy * sin);
                int sy = (int) Math.round(cy - dx * sin + dy * cos);
                if (sx >= 0 && sy >= 0 && sx < width && sy < height) {
                    out[y][x] = dark[sy][sx];
                }
            }
        }
        return out;
    }

    /** Original bounding-box sampler; needs a roughly axis-aligned code. */
    private static String decodeAxisAligned(boolean[][] dark,
                                            IllegalArgumentException perspectiveFailure) {
        int height = dark.length;
        int width = dark[0].length;
        int minX = width, minY = height, maxX = -1, maxY = -1;
        for (int y = 0; y < height; y++) {
            if (dark[y] == null || dark[y].length != width) {
                throw new IllegalArgumentException("image rows must all have the same width");
            }
            for (int x = 0; x < width; x++) {
                if (dark[y][x]) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) throw new IllegalArgumentException("no dark pixels in image");
        int boxW = maxX - minX + 1;
        int boxH = maxY - minY + 1;
        double ratio = (double) boxW / boxH;
        if (ratio < 0.8 || ratio > 1.25) {
            throw new IllegalArgumentException("dark region is not square (not an axis-aligned QR?)");
        }

        // Try each version: sample the grid and score known function
        // modules (finders, timing, alignment) against the sample.
        List<Object[]> candidates = new ArrayList<>(); // {score, matrix}
        for (int version = MIN_VERSION; version <= MAX_VERSION; version++) {
            int size = version * 4 + 17;
            boolean[][] sampled = sampleGrid(dark, minX, minY, boxW, boxH, size);
            double score = functionPatternScore(sampled, version);
            candidates.add(new Object[]{score, sampled});
        }
        candidates.sort(Comparator.comparingDouble(c -> -((Double) c[0])));
        IllegalArgumentException failure = null;
        for (Object[] candidate : candidates) {
            if ((Double) candidate[0] < 0.90) break;
            try {
                return decodeMatrix((boolean[][]) candidate[1]);
            } catch (IllegalArgumentException e) {
                if (failure == null) failure = e;
            }
        }
        throw new IllegalArgumentException("no QR code found in image", failure);
    }

    // ------------------------------------------------------------------
    // Perspective-corrected detection (finder patterns + homography)
    // ------------------------------------------------------------------

    /** A located finder (or alignment) pattern centre, in image pixels. */
    private static final class Finder {
        double x, y;          // centre
        double moduleX;       // module size measured horizontally
        double moduleY;       // module size measured vertically
        int count;            // scan rows that confirmed this centre
        double quality;       // alignment-pattern ratio error (lower is better)
        Finder(double x, double y, double moduleX, double moduleY) {
            this.x = x; this.y = y; this.moduleX = moduleX; this.moduleY = moduleY;
            this.count = 1;
        }
        double module() { return (moduleX + moduleY) / 2; }
    }

    /**
     * Finds the three finder patterns, orders them (top-left is the
     * right-angle corner), estimates the version from finder spacing,
     * builds a module-to-image homography (fourth point from the
     * alignment pattern when found, else extrapolated), samples the
     * grid through it and decodes. Several dimension / fourth-point
     * hypotheses are scored against the known function patterns and
     * tried best-first; Reed-Solomon then repairs sampling noise.
     */
    private static String decodePerspective(boolean[][] dark) {
        List<Finder> finders = findFinders(dark);
        if (finders.size() < 3) {
            throw new IllegalArgumentException(
                    "fewer than three finder patterns found (" + finders.size() + ")");
        }
        finders.sort(Comparator.comparingInt((Finder f) -> -f.count));
        int limit = Math.min(finders.size(), 9);
        List<Object[]> candidates = new ArrayList<>(); // {score, matrix}
        triples:
        for (int i = 0; i < limit; i++) {
            for (int j = i + 1; j < limit; j++) {
                for (int k = j + 1; k < limit; k++) {
                    collectPerspectiveCandidates(dark, finders.get(i), finders.get(j),
                            finders.get(k), candidates);
                    boolean perfect = false;
                    for (Object[] cand : candidates) {
                        if ((Double) cand[0] >= 0.99) perfect = true;
                    }
                    if (perfect) break triples;
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(c -> -((Double) c[0])));
        IllegalArgumentException failure = null;
        int tried = 0;
        for (Object[] candidate : candidates) {
            if ((Double) candidate[0] < 0.82 || tried >= 24) break;
            tried++;
            try {
                return decodeMatrix((boolean[][]) candidate[1]);
            } catch (IllegalArgumentException e) {
                if (failure == null) failure = e;
            }
        }
        throw new IllegalArgumentException("no perspective QR code decoded", failure);
    }

    /** All dimension / fourth-point hypotheses for one finder triple. */
    private static void collectPerspectiveCandidates(boolean[][] dark, Finder a, Finder b,
                                                     Finder c, List<Object[]> out) {
        // The hypotenuse joins top-right and bottom-left; opposite is top-left.
        double dab = dist2(a, b), dbc = dist2(b, c), dca = dist2(c, a);
        Finder tl, p, q;
        if (dab >= dbc && dab >= dca) { tl = c; p = a; q = b; }
        else if (dbc >= dab && dbc >= dca) { tl = a; p = b; q = c; }
        else { tl = b; p = c; q = a; }
        // In image coordinates (y down) TL->TR x TL->BL must be positive
        // for a non-mirrored code, whatever its in-plane rotation.
        double cross = (p.x - tl.x) * (q.y - tl.y) - (p.y - tl.y) * (q.x - tl.x);
        Finder tr = cross > 0 ? p : q;
        Finder bl = cross > 0 ? q : p;
        if (Math.abs(cross) < 1) return;
        // Right angle at TL, roughly equal legs (perspective allows slack).
        double legTop = Math.sqrt(dist2(tl, tr)), legLeft = Math.sqrt(dist2(tl, bl));
        if (legTop < 14 || legLeft < 14) return;
        double legRatio = legTop / legLeft;
        if (legRatio < 0.45 || legRatio > 2.2) return;
        double cos = ((tr.x - tl.x) * (bl.x - tl.x) + (tr.y - tl.y) * (bl.y - tl.y))
                / (legTop * legLeft);
        if (cos < -0.55 || cos > 0.55) return;

        // Dimension estimates from each leg, using the module size
        // projected along that leg (foreshortening-aware).
        java.util.TreeSet<Integer> sizes = new java.util.TreeSet<>();
        addSizeHypotheses(sizes, legTop / projectedModule(tl, tr) + 7);
        addSizeHypotheses(sizes, legLeft / projectedModule(tl, bl) + 7);
        // Alignment-pattern search once per triple (predicted from the
        // median size): under strong perspective the affine prediction
        // can be several modules off, so search wide and keep several
        // distinct candidates as separate homography hypotheses; the
        // function-pattern score sorts the true one to the top.
        if (sizes.isEmpty()) return; // leg/module estimate outside v1-v10
        List<Finder> alignments = new ArrayList<>();
        int medianSize = new ArrayList<>(sizes).get(sizes.size() / 2);
        if (medianSize >= 25) {
            double[][] src0 = {{3.5, 3.5}, {medianSize - 3.5, 3.5}, {3.5, medianSize - 3.5}};
            double[][] dst0 = {{tl.x, tl.y}, {tr.x, tr.y}, {bl.x, bl.y}};
            double alignModule0 = medianSize - 6.5;
            double[] predicted = predictFourth(src0, dst0, alignModule0, alignModule0);
            double moduleHint = (tl.module() + tr.module() + bl.module()) / 3;
            double radius = Math.max(moduleHint * 7,
                    Math.min(legTop, legLeft) * 0.28);
            alignments = findAlignments(dark, predicted[0], predicted[1], radius,
                    (tr.x - tl.x) / legTop, (tr.y - tl.y) / legTop,
                    (bl.x - tl.x) / legLeft, (bl.y - tl.y) / legLeft,
                    legTop / (medianSize - 7), legLeft / (medianSize - 7));
        }
        for (int size : sizes) {
            int version = (size - 17) / 4;
            double[][] src = {{3.5, 3.5}, {size - 3.5, 3.5}, {3.5, size - 3.5}};
            double[][] dst = {{tl.x, tl.y}, {tr.x, tr.y}, {bl.x, bl.y}};
            double best = 0;
            if (version >= 2) {
                double alignModule = size - 6.5; // centre of last alignment pattern
                for (Finder align : alignments) {
                    best = Math.max(best, addSampled(dark, size, version,
                            new double[][]{src[0], src[1], src[2], {alignModule, alignModule}},
                            new double[][]{dst[0], dst[1], dst[2], {align.x, align.y}}, out));
                }
            }
            // Fourth finder corner by parallelogram, plus diagonal scale
            // variants that mimic perspective foreshortening.
            double brx = tr.x + bl.x - tl.x, bry = tr.y + bl.y - tl.y;
            for (double scale : new double[]{1.0, 0.94, 1.06, 0.88, 1.12}) {
                double fx = tl.x + (brx - tl.x) * scale;
                double fy = tl.y + (bry - tl.y) * scale;
                best = Math.max(best, addSampled(dark, size, version,
                        new double[][]{src[0], src[1], src[2], {size - 3.5, size - 3.5}},
                        new double[][]{dst[0], dst[1], dst[2], {fx, fy}}, out));
            }
            // Last resort (version 1 has no alignment pattern; or the
            // alignment search missed): scan a grid of fourth corners
            // offset along both leg directions. The true corner under
            // perspective is displaced mostly along one leg, which
            // diagonal scaling alone cannot reach.
            if (best < 0.92 || version == 1) {
                double moduleHint = (tl.module() + tr.module() + bl.module()) / 3;
                double topUx = (tr.x - tl.x) / legTop, topUy = (tr.y - tl.y) / legTop;
                double leftUx = (bl.x - tl.x) / legLeft, leftUy = (bl.y - tl.y) / legLeft;
                double step = version == 1 ? 1.5 : 2.0;
                double bestFx = brx, bestFy = bry, bestGrid = best;
                for (double i = -6; i <= 6; i += step) {
                    for (double j = -6; j <= 6; j += step) {
                        if (i == 0 && j == 0) continue;
                        double fx = brx + (i * topUx + j * leftUx) * moduleHint;
                        double fy = bry + (i * topUy + j * leftUy) * moduleHint;
                        double score = addSampled(dark, size, version,
                                new double[][]{src[0], src[1], src[2],
                                        {size - 3.5, size - 3.5}},
                                new double[][]{dst[0], dst[1], dst[2], {fx, fy}}, out);
                        if (score > bestGrid) {
                            bestGrid = score;
                            bestFx = fx;
                            bestFy = fy;
                        }
                    }
                }
                // Refine around the best grid corner at sub-module steps.
                double refineStep = step * moduleHint / 3;
                for (double dy = -step * moduleHint; dy <= step * moduleHint;
                        dy += refineStep) {
                    for (double dx = -step * moduleHint; dx <= step * moduleHint;
                            dx += refineStep) {
                        if (dx == 0 && dy == 0) continue;
                        addSampled(dark, size, version,
                                new double[][]{src[0], src[1], src[2],
                                        {size - 3.5, size - 3.5}},
                                new double[][]{dst[0], dst[1], dst[2],
                                        {bestFx + dx, bestFy + dy}}, out);
                    }
                }
            }
        }
    }

    private static void addSizeHypotheses(java.util.TreeSet<Integer> sizes, double estimate) {
        int snapped = (int) Math.round((estimate - 17) / 4.0) * 4 + 17;
        for (int s = snapped - 4; s <= snapped + 4; s += 4) {
            if (s >= 21 && s <= 57) sizes.add(s);
        }
    }

    private static double dist2(Finder a, Finder b) {
        double dx = a.x - b.x, dy = a.y - b.y;
        return dx * dx + dy * dy;
    }

    /** Mean module extent of two finders projected along the leg between them. */
    private static double projectedModule(Finder a, Finder b) {
        double dx = b.x - a.x, dy = b.y - a.y;
        double len = Math.hypot(dx, dy);
        if (len == 0) return a.module();
        double ux = Math.abs(dx / len), uy = Math.abs(dy / len);
        double ma = Math.hypot(a.moduleX * ux, a.moduleY * uy);
        double mb = Math.hypot(b.moduleX * ux, b.moduleY * uy);
        return Math.max(1, (ma + mb) / 2);
    }

    /** Affine prediction of a module point from the three finder corners. */
    private static double[] predictFourth(double[][] src, double[][] dst,
                                          double mx, double my) {
        double u = (mx - src[0][0]) / (src[1][0] - src[0][0]);
        double v = (my - src[0][1]) / (src[2][1] - src[0][1]);
        return new double[]{
                dst[0][0] + u * (dst[1][0] - dst[0][0]) + v * (dst[2][0] - dst[0][0]),
                dst[0][1] + u * (dst[1][1] - dst[0][1]) + v * (dst[2][1] - dst[0][1])};
    }

    /** Samples the grid through the homography and scores the result. */
    private static double addSampled(boolean[][] dark, int size, int version,
                                   double[][] src, double[][] dst, List<Object[]> out) {
        double[] h = homography(src, dst);
        if (h == null) return 0;
        boolean[][] sampled = new boolean[size][size];
        int height = dark.length, width = dark[0].length;
        for (int my = 0; my < size; my++) {
            for (int mx = 0; mx < size; mx++) {
                // Majority of a 3x3 sub-grid inside the module: tolerant
                // of small corner error and of anti-aliased edges.
                int darkCount = 0, total = 0;
                for (double oy : new double[]{-0.25, 0, 0.25}) {
                    for (double ox : new double[]{-0.25, 0, 0.25}) {
                        double[] pt = applyHomography(h, mx + 0.5 + ox, my + 0.5 + oy);
                        int px = (int) Math.round(pt[0]), py = (int) Math.round(pt[1]);
                        if (px < 0 || py < 0 || px >= width || py >= height) continue;
                        total++;
                        if (dark[py][px]) darkCount++;
                    }
                }
                sampled[my][mx] = total > 0 && darkCount * 2 > total;
            }
        }
        double score = functionPatternScore(sampled, version);
        if (score >= 0.70) out.add(new Object[]{score, sampled});
        return score;
    }

    /**
     * Module-to-image homography from four correspondences, solved as
     * an 8x8 linear system (h33 = 1) by Gaussian elimination.
     * Returns {h11,h12,h13,h21,h22,h23,h31,h32} or null if singular.
     */
    private static double[] homography(double[][] src, double[][] dst) {
        double[][] a = new double[8][9];
        for (int i = 0; i < 4; i++) {
            double x = src[i][0], y = src[i][1], u = dst[i][0], v = dst[i][1];
            a[2 * i] = new double[]{x, y, 1, 0, 0, 0, -u * x, -u * y, u};
            a[2 * i + 1] = new double[]{0, 0, 0, x, y, 1, -v * x, -v * y, v};
        }
        for (int col = 0; col < 8; col++) {
            int pivot = col;
            for (int r = col + 1; r < 8; r++) {
                if (Math.abs(a[r][col]) > Math.abs(a[pivot][col])) pivot = r;
            }
            if (Math.abs(a[pivot][col]) < 1e-12) return null;
            double[] tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp;
            for (int r = 0; r < 8; r++) {
                if (r == col) continue;
                double factor = a[r][col] / a[col][col];
                for (int c2 = col; c2 < 9; c2++) a[r][c2] -= factor * a[col][c2];
            }
        }
        double[] h = new double[8];
        for (int i = 0; i < 8; i++) h[i] = a[i][8] / a[i][i];
        return h;
    }

    private static double[] applyHomography(double[] h, double x, double y) {
        double w = h[6] * x + h[7] * y + 1;
        return new double[]{(h[0] * x + h[1] * y + h[2]) / w,
                (h[3] * x + h[4] * y + h[5]) / w};
    }

    /**
     * Scans rows for the finder run ratio dark:light:dark:light:dark =
     * 1:1:3:1:1, cross-checks each hit vertically and horizontally,
     * and merges repeated hits into one centre per finder pattern.
     */
    private static List<Finder> findFinders(boolean[][] dark) {
        int height = dark.length, width = dark[0].length;
        List<Finder> found = new ArrayList<>();
        int rowStep = height > 1600 ? 2 : 1;
        int[] runStart = new int[width + 1];
        int[] runLength = new int[width + 1];
        boolean[] runDark = new boolean[width + 1];
        for (int y = 0; y < height; y += rowStep) {
            int runs = 0;
            int x = 0;
            while (x < width) {
                boolean d = dark[y][x];
                int start = x;
                while (x < width && dark[y][x] == d) x++;
                runStart[runs] = start;
                runLength[runs] = x - start;
                runDark[runs] = d;
                runs++;
            }
            for (int i = 0; i + 4 < runs; i++) {
                if (!runDark[i]) continue;
                int total = 0;
                for (int j = 0; j < 5; j++) total += runLength[i + j];
                if (total < 7) continue;
                if (!ratioMatches(runLength, i, total, 7)) continue;
                double centreX = runStart[i] + runLength[i] + runLength[i + 1]
                        + runLength[i + 2] / 2.0;
                Finder hit = crossCheckFinder(dark, centreX, y, total / 7.0);
                if (hit != null) mergeFinder(found, hit);
            }
        }
        // Real finders are confirmed by many rows; drop one-off noise
        // unless that would leave fewer than three candidates.
        found.sort(Comparator.comparingInt((Finder f) -> -f.count));
        if (found.size() > 3) {
            int top = found.get(0).count;
            found.removeIf(f -> f.count < Math.max(2, top / 6));
        }
        return found;
    }

    /** 1:1:3:1:1 (units=7) or 1:1:1:1:1 (units=5) run-ratio test. */
    private static boolean ratioMatches(int[] runs, int offset, int total, int units) {
        double module = (double) total / units;
        double tolerance = module * 0.65;
        for (int j = 0; j < 5; j++) {
            double expected = (units == 7 && j == 2) ? 3 * module : module;
            if (Math.abs(runs[offset + j] - expected) > tolerance
                    && Math.abs(runs[offset + j] - expected) > 1.5) return false;
        }
        return true;
    }

    private static boolean ratioMatches5(int[] runs, int total, int units) {
        return ratioMatches(runs, 0, total, units);
    }

    /**
     * Confirms a finder hit: the same ratio must appear on the vertical
     * line through the centre, then again horizontally through the
     * refined centre. Returns the refined centre or null.
     */
    private static Finder crossCheckFinder(boolean[][] dark, double cx, double cy,
                                           double moduleHint) {
        int[] vertical = runsThrough(dark, (int) Math.round(cx), (int) Math.round(cy), true);
        if (vertical == null) return null;
        int totalV = sum5(vertical);
        if (!ratioMatches5(vertical, totalV, 7)) return null;
        double centreY = centreOfRuns(dark, (int) Math.round(cx), (int) Math.round(cy),
                true, vertical);
        int[] horizontal = runsThrough(dark, (int) Math.round(cx),
                (int) Math.round(centreY), false);
        if (horizontal == null) return null;
        int totalH = sum5(horizontal);
        if (!ratioMatches5(horizontal, totalH, 7)) return null;
        double centreX = centreOfRuns(dark, (int) Math.round(cx),
                (int) Math.round(centreY), false, horizontal);
        double moduleX = totalH / 7.0, moduleY = totalV / 7.0;
        // Horizontal and vertical module sizes may differ under tilt,
        // but not wildly; likewise versus the row-scan hint.
        if (moduleX < 0.8 || moduleY < 0.8) return null;
        double ratio = moduleX / moduleY;
        if (ratio < 0.35 || ratio > 2.8) return null;
        if (Math.abs(moduleX - moduleHint) > moduleHint * 0.9 + 1) return null;
        return new Finder(centreX, centreY, moduleX, moduleY);
    }

    /**
     * The five run lengths (dark, light, dark, light, dark) on the
     * vertical/horizontal line through (cx, cy), where (cx, cy) lies in
     * the middle dark run. Null if the pattern runs off the image or
     * the centre pixel is light.
     */
    private static int[] runsThrough(boolean[][] dark, int cx, int cy, boolean vertical) {
        int height = dark.length, width = dark[0].length;
        if (cx < 0 || cy < 0 || cx >= width || cy >= height || !dark[cy][cx]) return null;
        int[] runs = new int[5];
        // Middle dark run, both directions from the centre pixel.
        int back = 0, forward = 0;
        while (true) {
            int x = vertical ? cx : cx - back - 1, y = vertical ? cy - back - 1 : cy;
            if (x < 0 || y < 0 || !dark[y][x]) break;
            back++;
        }
        while (true) {
            int x = vertical ? cx : cx + forward + 1, y = vertical ? cy + forward + 1 : cy;
            if (x >= width || y >= height || !dark[y][x]) break;
            forward++;
        }
        runs[2] = back + forward + 1;
        // Light then dark, backwards.
        int pos = back + 1;
        while (true) {
            int x = vertical ? cx : cx - pos, y = vertical ? cy - pos : cy;
            if (x < 0 || y < 0) return null;
            if (dark[y][x]) break;
            runs[1]++; pos++;
        }
        while (true) {
            int x = vertical ? cx : cx - pos, y = vertical ? cy - pos : cy;
            if (x < 0 || y < 0) break;
            if (!dark[y][x]) break;
            runs[0]++; pos++;
        }
        // Light then dark, forwards.
        pos = forward + 1;
        while (true) {
            int x = vertical ? cx : cx + pos, y = vertical ? cy + pos : cy;
            if (x >= width || y >= height) return null;
            if (dark[y][x]) break;
            runs[3]++; pos++;
        }
        while (true) {
            int x = vertical ? cx : cx + pos, y = vertical ? cy + pos : cy;
            if (x >= width || y >= height) break;
            if (!dark[y][x]) break;
            runs[4]++; pos++;
        }
        if (runs[0] == 0 || runs[1] == 0 || runs[3] == 0 || runs[4] == 0) return null;
        return runs;
    }

    /** Centre coordinate of the middle run measured by {@link #runsThrough}. */
    private static double centreOfRuns(boolean[][] dark, int cx, int cy, boolean vertical,
                                       int[] runs) {
        // Walk back over the middle run to its first pixel, then centre it.
        int start = vertical ? cy : cx;
        while (start > 0) {
            boolean d = vertical ? dark[start - 1][cx] : dark[cy][start - 1];
            if (!d) break;
            start--;
        }
        return start + runs[2] / 2.0;
    }

    private static int sum5(int[] runs) {
        int total = 0;
        for (int r : runs) total += r;
        return total;
    }

    /** Merges a hit into a nearby known centre, or adds it as new. */
    private static void mergeFinder(List<Finder> found, Finder hit) {
        for (Finder f : found) {
            double dx = f.x - hit.x, dy = f.y - hit.y;
            double mergeDistance = Math.max(f.module(), hit.module()) * 1.6;
            if (dx * dx + dy * dy <= mergeDistance * mergeDistance
                    && Math.abs(f.module() - hit.module())
                            <= Math.max(f.module(), hit.module()) * 0.6) {
                int n = f.count;
                f.x = (f.x * n + hit.x) / (n + 1);
                f.y = (f.y * n + hit.y) / (n + 1);
                f.moduleX = (f.moduleX * n + hit.moduleX) / (n + 1);
                f.moduleY = (f.moduleY * n + hit.moduleY) / (n + 1);
                f.count = n + 1;
                return;
            }
        }
        found.add(hit);
    }

    /**
     * Searches near the predicted alignment-pattern centre by template
     * matching the 5x5 alignment pattern (dark border, light ring,
     * dark centre) sampled along the code's own axes — run-ratio
     * scanning is unreliable here because the dark border merges with
     * neighbouring dark data modules. Returns up to ten distinct
     * centres, best match first.
     */
    private static List<Finder> findAlignments(boolean[][] dark, double px, double py,
                                               double radius,
                                               double topUx, double topUy,
                                               double leftUx, double leftUy,
                                               double moduleTop, double moduleLeft) {
        double moduleHint = (moduleTop + moduleLeft) / 2;
        double step = Math.max(1.5, moduleHint / 4);
        List<Finder> hits = new ArrayList<>();
        for (double cy = py - radius; cy <= py + radius; cy += step) {
            for (double cx = px - radius; cx <= px + radius; cx += step) {
                double[] best = alignmentTemplateScore(dark, cx, cy, topUx, topUy,
                        leftUx, leftUy, moduleTop, moduleLeft);
                if (best[0] >= 0.84) {
                    Finder hit = new Finder(cx, cy, moduleTop * best[1],
                            moduleLeft * best[1]);
                    hit.quality = (1 - best[0])
                            + Math.hypot(cx - px, cy - py) / (radius * 20);
                    hits.add(hit);
                }
            }
        }
        hits.sort(Comparator.comparingDouble(f -> f.quality));
        List<Finder> distinct = new ArrayList<>();
        for (Finder hit : hits) {
            boolean near = false;
            for (Finder kept : distinct) {
                if (Math.hypot(kept.x - hit.x, kept.y - hit.y) <= moduleHint * 1.5) {
                    near = true;
                    break;
                }
            }
            if (!near) {
                distinct.add(refineAlignment(dark, hit, topUx, topUy, leftUx, leftUy,
                        moduleTop, moduleLeft, step));
                if (distinct.size() >= 10) break;
            }
        }
        return distinct;
    }

    /** Hill-climbs an alignment centre at shrinking step sizes. */
    private static Finder refineAlignment(boolean[][] dark, Finder hit,
                                          double topUx, double topUy,
                                          double leftUx, double leftUy,
                                          double moduleTop, double moduleLeft,
                                          double step) {
        double cx = hit.x, cy = hit.y;
        double bestScore = alignmentTemplateScore(dark, cx, cy, topUx, topUy,
                leftUx, leftUy, moduleTop, moduleLeft)[0];
        for (double s = step; s >= 0.5; s /= 2) {
            boolean moved = true;
            while (moved) {
                moved = false;
                for (double dy = -s; dy <= s; dy += s) {
                    for (double dx = -s; dx <= s; dx += s) {
                        if (dx == 0 && dy == 0) continue;
                        double score = alignmentTemplateScore(dark, cx + dx, cy + dy,
                                topUx, topUy, leftUx, leftUy, moduleTop, moduleLeft)[0];
                        if (score > bestScore) {
                            bestScore = score;
                            cx += dx;
                            cy += dy;
                            moved = true;
                        }
                    }
                }
            }
        }
        Finder refined = new Finder(cx, cy, hit.moduleX, hit.moduleY);
        refined.quality = 1 - bestScore;
        return refined;
    }

    /**
     * Fraction of the 25 alignment-pattern modules matching at a
     * candidate centre, maximised over local scale factors (perspective
     * makes the far corner's modules smaller or larger than average).
     * Returns {score, scale}.
     */
    private static double[] alignmentTemplateScore(boolean[][] dark, double cx, double cy,
                                                   double topUx, double topUy,
                                                   double leftUx, double leftUy,
                                                   double moduleTop, double moduleLeft) {
        int height = dark.length, width = dark[0].length;
        double bestScore = 0, bestScale = 1;
        for (double scale : new double[]{0.65, 0.8, 0.95, 1.1, 1.25}) {
            int matched = 0;
            for (int j = -2; j <= 2; j++) {
                for (int i = -2; i <= 2; i++) {
                    double x = cx + i * moduleTop * scale * topUx
                            + j * moduleLeft * scale * leftUx;
                    double y = cy + i * moduleTop * scale * topUy
                            + j * moduleLeft * scale * leftUy;
                    int px = (int) Math.round(x), py = (int) Math.round(y);
                    if (px < 0 || py < 0 || px >= width || py >= height) continue;
                    boolean expectedDark = Math.max(Math.abs(i), Math.abs(j)) != 1;
                    if (dark[py][px] == expectedDark) matched++;
                }
            }
            double score = matched / 25.0;
            if (score > bestScore) {
                bestScore = score;
                bestScale = scale;
            }
        }
        return new double[]{bestScore, bestScale};
    }

    private static int otsuThreshold(int[] histogram, int total) {
        long sum = 0;
        for (int i = 0; i < 256; i++) sum += (long) i * histogram[i];
        long sumBackground = 0;
        int weightBackground = 0;
        double bestVariance = -1;
        int threshold = 127;
        for (int t = 0; t < 256; t++) {
            weightBackground += histogram[t];
            if (weightBackground == 0) continue;
            int weightForeground = total - weightBackground;
            if (weightForeground == 0) break;
            sumBackground += (long) t * histogram[t];
            double meanBackground = (double) sumBackground / weightBackground;
            double meanForeground = (double) (sum - sumBackground) / weightForeground;
            double variance = (double) weightBackground * weightForeground
                    * (meanBackground - meanForeground) * (meanBackground - meanForeground);
            if (variance > bestVariance) {
                bestVariance = variance;
                threshold = t;
            }
        }
        return threshold;
    }

    private static boolean[][] sampleGrid(boolean[][] dark, int minX, int minY,
                                          int boxW, int boxH, int size) {
        boolean[][] sampled = new boolean[size][size];
        for (int my = 0; my < size; my++) {
            for (int mx = 0; mx < size; mx++) {
                // Majority of dark pixels in the central half of the cell.
                double x0 = minX + (mx + 0.25) * boxW / size;
                double x1 = minX + (mx + 0.75) * boxW / size;
                double y0 = minY + (my + 0.25) * boxH / size;
                double y1 = minY + (my + 0.75) * boxH / size;
                int darkCount = 0;
                int total = 0;
                for (int y = (int) Math.floor(y0); y < Math.ceil(y1); y++) {
                    for (int x = (int) Math.floor(x0); x < Math.ceil(x1); x++) {
                        if (y < 0 || x < 0 || y >= dark.length || x >= dark[0].length) continue;
                        total++;
                        if (dark[y][x]) darkCount++;
                    }
                }
                if (total == 0) { // tiny image: sample the cell centre
                    int cx = Math.min(dark[0].length - 1,
                            (int) (minX + (mx + 0.5) * boxW / size));
                    int cy = Math.min(dark.length - 1,
                            (int) (minY + (my + 0.5) * boxH / size));
                    sampled[my][mx] = dark[cy][cx];
                } else {
                    sampled[my][mx] = darkCount * 2 > total;
                }
            }
        }
        return sampled;
    }

    /** Fraction of known function modules matching the expected pattern. */
    private static double functionPatternScore(boolean[][] sampled, int version) {
        int size = sampled.length;
        int[][] expected = new int[size][size];
        boolean[][] fn = new boolean[size][size];
        for (int[] row : expected) Arrays.fill(row, -1);
        drawFunctionPatterns(expected, fn, version);
        int matched = 0;
        int known = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // Format modules depend on the mask; skip row/col 8 areas
                // by only scoring finders, timing, alignment, dark module.
                boolean isFormatArea = (x == 8 && (y < 9 || y >= size - 8))
                        || (y == 8 && (x < 9 || x >= size - 8));
                if (!fn[y][x] || isFormatArea) continue;
                if (x == 8 && y == size - 8) continue; // dark module moves under rotation
                known++;
                if (sampled[y][x] == (expected[y][x] == 1)) matched++;
            }
        }
        return known == 0 ? 0 : (double) matched / known;
    }

    private static String decodeOriented(boolean[][] m) {
        int size = m.length;
        int version = (size - 17) / 4;
        int mask = readFormatMask(m);

        int[][] dummy = new int[size][size];
        boolean[][] fn = new boolean[size][size];
        for (int[] row : dummy) Arrays.fill(row, -1);
        drawFunctionPatterns(dummy, fn, version);

        // Read data modules in placement order, unmasking as we go.
        int totalCw = totalCodewords(version);
        byte[] codewords = new byte[totalCw];
        int bitIndex = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (fn[y][x]) continue;
                    if (bitIndex < totalCw * 8) {
                        boolean dark = m[y][x] ^ maskBit(mask, x, y);
                        if (dark) codewords[bitIndex >>> 3] |= (byte) (1 << (7 - (bitIndex & 7)));
                    }
                    bitIndex++;
                }
            }
        }

        // De-interleave blocks and error-correct each one.
        int[] blockSizes = DATA_CW_PER_BLOCK_M[version - 1];
        int ecLen = EC_PER_BLOCK_M[version - 1];
        byte[][] blocks = new byte[blockSizes.length][];
        for (int i = 0; i < blockSizes.length; i++) blocks[i] = new byte[blockSizes[i] + ecLen];
        int pos = 0;
        int maxBlock = 0;
        for (int n : blockSizes) maxBlock = Math.max(maxBlock, n);
        for (int i = 0; i < maxBlock; i++) {
            for (int b = 0; b < blocks.length; b++) {
                if (i < blockSizes[b]) blocks[b][i] = codewords[pos++];
            }
        }
        for (int i = 0; i < ecLen; i++) {
            for (int b = 0; b < blocks.length; b++) {
                blocks[b][blockSizes[b] + i] = codewords[pos++];
            }
        }
        ByteArrayOutputStream dataOut = new ByteArrayOutputStream();
        for (int b = 0; b < blocks.length; b++) {
            byte[] corrected = rsCorrect(blocks[b], ecLen);
            dataOut.write(corrected, 0, blockSizes[b]);
        }
        return parseByteModePayload(dataOut.toByteArray(), version);
    }

    /** Reads both format-information copies; returns the mask (level M only). */
    private static int readFormatMask(boolean[][] m) {
        int size = m.length;
        int first = 0;
        for (int i = 0; i <= 5; i++) if (m[i][8]) first |= 1 << i;
        if (m[7][8]) first |= 1 << 6;
        if (m[8][8]) first |= 1 << 7;
        if (m[8][7]) first |= 1 << 8;
        for (int i = 9; i < 15; i++) if (m[8][14 - i]) first |= 1 << i;
        int second = 0;
        for (int i = 0; i < 8; i++) if (m[8][size - 1 - i]) second |= 1 << i;
        for (int i = 8; i < 15; i++) if (m[size - 15 + i][8]) second |= 1 << i;

        int bestMask = -1;
        int bestDistance = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            int expected = formatBits(mask);
            int distance = Math.min(
                    Integer.bitCount(first ^ expected), Integer.bitCount(second ^ expected));
            if (distance < bestDistance) {
                bestDistance = distance;
                bestMask = mask;
            }
        }
        if (bestDistance > 3) {
            throw new IllegalArgumentException(
                    "format information unreadable (not a level-M QR code?)");
        }
        return bestMask;
    }

    private static String parseByteModePayload(byte[] data, int version) {
        BitReader reader = new BitReader(data);
        int mode = reader.read(4);
        if (mode != 0b0100) {
            throw new IllegalArgumentException("unsupported QR mode: " + mode);
        }
        int length = reader.read(version <= 9 ? 8 : 16);
        if (length > byteCapacity(version) || reader.remaining() < length * 8) {
            throw new IllegalArgumentException("QR payload length out of range");
        }
        byte[] payload = new byte[length];
        for (int i = 0; i < length; i++) payload[i] = (byte) reader.read(8);
        // Validate terminator, alignment, and pad bytes so that a
        // wrongly rotated or foreign code is rejected, not misread.
        int terminator = Math.min(4, reader.remaining());
        if (reader.read(terminator) != 0) {
            throw new IllegalArgumentException("bad QR terminator");
        }
        int align = (8 - reader.position() % 8) % 8;
        if (reader.read(align) != 0) throw new IllegalArgumentException("bad QR alignment");
        for (int pad = 0xEC; reader.remaining() >= 8; pad ^= 0xEC ^ 0x11) {
            if (reader.read(8) != pad) throw new IllegalArgumentException("bad QR pad bytes");
        }
        return decodeUtf8Strict(payload, "QR payload is not valid UTF-8");
    }

    private static final class BitReader {
        private final byte[] data;
        private int position;
        BitReader(byte[] data) { this.data = data; }
        int position() { return position; }
        int remaining() { return data.length * 8 - position; }
        int read(int count) {
            if (count < 0 || remaining() < count) {
                throw new IllegalArgumentException("QR payload truncated");
            }
            int value = 0;
            for (int i = 0; i < count; i++) {
                int bit = (data[position >>> 3] >>> (7 - (position & 7))) & 1;
                value = (value << 1) | bit;
                position++;
            }
            return value;
        }
    }

    private static boolean[][] rotateClockwise(boolean[][] m) {
        int size = m.length;
        boolean[][] out = new boolean[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) out[x][size - 1 - y] = m[y][x];
        }
        return out;
    }

    private static void validateMatrix(boolean[][] matrix) {
        if (matrix == null) throw new IllegalArgumentException("matrix required");
        int size = matrix.length;
        if (size < 21 || size > 57 || (size - 17) % 4 != 0) {
            throw new IllegalArgumentException("bad QR matrix size: " + size);
        }
        for (boolean[] row : matrix) {
            if (row == null || row.length != size) {
                throw new IllegalArgumentException("QR matrix must be square");
            }
        }
    }

    private static String decodeUtf8Strict(byte[] bytes, String error) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(error, e);
        }
    }

    // ------------------------------------------------------------------
    // Reed-Solomon over GF(256), primitive polynomial 0x11D, generator 2
    // ------------------------------------------------------------------

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];
    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static int gfDiv(int a, int b) {
        if (b == 0) throw new IllegalArgumentException("GF division by zero");
        if (a == 0) return 0;
        return GF_EXP[(GF_LOG[a] - GF_LOG[b] + 255) % 255];
    }

    private static int gfPow(int a, int power) {
        if (a == 0) return 0;
        return GF_EXP[(GF_LOG[a] * power) % 255];
    }

    private static int gfInverse(int a) {
        if (a == 0) throw new IllegalArgumentException("GF inverse of zero");
        return GF_EXP[255 - GF_LOG[a]];
    }

    /** Evaluates a polynomial whose coefficients are highest-degree first. */
    private static int gfPolyEvalHigh(int[] coefficients, int x) {
        int result = 0;
        for (int c : coefficients) result = gfMul(result, x) ^ c;
        return result;
    }

    /** Evaluates a polynomial whose coefficients are lowest-degree first. */
    private static int gfPolyEvalLow(int[] coefficients, int x) {
        int result = 0;
        for (int i = coefficients.length - 1; i >= 0; i--) {
            result = gfMul(result, x) ^ coefficients[i];
        }
        return result;
    }

    private static byte[] rsComputeDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = (byte) gfMul(result[j] & 0xFF, root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsComputeRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ (result[0] & 0xFF);
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) {
                result[i] ^= (byte) gfMul(divisor[i] & 0xFF, factor);
            }
        }
        return result;
    }

    /**
     * Corrects up to {@code nsym/2} corrupted bytes in one block
     * (data + EC). Throws if the damage is beyond correction.
     */
    private static byte[] rsCorrect(byte[] received, int nsym) {
        int n = received.length;
        int[] msg = new int[n];
        for (int i = 0; i < n; i++) msg[i] = received[i] & 0xFF;
        int[] syndromes = syndromes(msg, nsym);
        boolean clean = true;
        for (int s : syndromes) if (s != 0) { clean = false; break; }
        if (clean) return received.clone();

        // Berlekamp-Massey: error locator Lambda (lowest-degree first),
        // with S_i + Lambda_1*S_{i-1} + ... + Lambda_L*S_{i-L} = 0.
        int[] c = new int[nsym + 1];
        int[] b = new int[nsym + 1];
        c[0] = 1;
        b[0] = 1;
        int errors = 0;
        int shift = 1;
        int lastDiscrepancy = 1;
        for (int step = 0; step < nsym; step++) {
            int discrepancy = syndromes[step];
            for (int i = 1; i <= errors; i++) {
                discrepancy ^= gfMul(c[i], syndromes[step - i]);
            }
            if (discrepancy == 0) {
                shift++;
            } else {
                int[] previous = c.clone();
                int coefficient = gfDiv(discrepancy, lastDiscrepancy);
                for (int i = 0; i + shift <= nsym; i++) {
                    if (b[i] != 0) c[i + shift] ^= gfMul(coefficient, b[i]);
                }
                if (2 * errors <= step) {
                    errors = step + 1 - errors;
                    b = previous;
                    lastDiscrepancy = discrepancy;
                    shift = 1;
                } else {
                    shift++;
                }
            }
        }
        if (errors == 0 || 2 * errors > nsym) {
            throw new IllegalArgumentException("QR block damaged beyond correction");
        }
        int[] lambda = Arrays.copyOf(c, errors + 1);
        if (lambda[errors] == 0) {
            throw new IllegalArgumentException("QR block damaged beyond correction");
        }
        // Omega(x) = S(x) * Lambda(x) mod x^nsym (lowest-degree first).
        int[] omega = new int[nsym];
        for (int i = 0; i < nsym; i++) {
            if (syndromes[i] == 0) continue;
            for (int j = 0; j < lambda.length && i + j < nsym; j++) {
                omega[i + j] ^= gfMul(syndromes[i], lambda[j]);
            }
        }
        // Formal derivative in characteristic 2 keeps odd-degree terms.
        int[] lambdaPrime = new int[Math.max(1, errors)];
        for (int k = 1; k < lambda.length; k += 2) lambdaPrime[k - 1] = lambda[k];

        int[] corrected = msg.clone();
        int found = 0;
        for (int position = 0; position < n; position++) {
            int location = gfPow(2, n - 1 - position); // X = alpha^(n-1-p)
            int locationInverse = gfInverse(location);
            if (gfPolyEvalLow(lambda, locationInverse) != 0) continue;
            found++;
            int denominator = gfPolyEvalLow(lambdaPrime, locationInverse);
            if (denominator == 0) {
                throw new IllegalArgumentException("QR block damaged beyond correction");
            }
            int magnitude = gfMul(location,
                    gfDiv(gfPolyEvalLow(omega, locationInverse), denominator));
            corrected[position] ^= magnitude;
        }
        if (found != errors) {
            throw new IllegalArgumentException("QR block damaged beyond correction");
        }
        for (int s : syndromes(corrected, nsym)) {
            if (s != 0) {
                throw new IllegalArgumentException("QR block damaged beyond correction");
            }
        }
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) corrected[i];
        return out;
    }

    private static int[] syndromes(int[] msg, int nsym) {
        int[] syndromes = new int[nsym];
        for (int i = 0; i < nsym; i++) {
            syndromes[i] = gfPolyEvalHigh(msg, gfPow(2, i));
        }
        return syndromes;
    }
}

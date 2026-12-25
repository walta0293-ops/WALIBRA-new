package com.walibra.local;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Pairing-offer and session-token lifecycle for WALIBRA (pure Java).
 *
 * <p>One guard lives on the sender. It owns three things the old code
 * scattered across fields with no expiry at all:
 *
 * <ul>
 *   <li><b>Pairing offers.</b> Each offer is one code + one fresh random
 *       salt (never derived from the code) + a random session id + an
 *       epoch + an expiry. The QR code carries the offer; a QR scanned
 *       after {@link #DEFAULT_QR_TTL_MS} is dead and must be re-shown.</li>
 *   <li><b>Rotation grace.</b> Rotating the code (for example after
 *       repeated wrong guesses) used to invalidate a QR the receiver had
 *       already scanned. Here the previous offer stays acceptable
 *       <em>by QR session id only</em> for a short grace window, while
 *       manual code entry only ever accepts the current code. Guessing
 *       the old code by hand gains nothing; the already-issued QR keeps
 *       working briefly.</li>
 *   <li><b>Session tokens.</b> Issued after approval, stored only as a
 *       SHA-256 hash, compared in constant time, expiring after
 *       {@link #DEFAULT_SESSION_TTL_MS}, and explicitly revocable.
 *       Issuing a new token revokes the previous one. An expired or
 *       revoked token must fall back to full pairing (code + approval),
 *       never to silent acceptance.</li>
 * </ul>
 *
 * <p>Failed pairing attempts are counted with a lockout so online
 * guessing is throttled even if the caller forgets to count.
 *
 * <p>All methods take {@code nowMs} explicitly so expiry behaviour is
 * unit-testable without sleeping; callers pass
 * {@code System.currentTimeMillis()}. Methods are synchronized.
 */
public final class SessionGuard {
    /** How long a shown QR / pairing offer stays valid. */
    public static final long DEFAULT_QR_TTL_MS = 5L * 60 * 1000;
    /** How long the previous QR stays acceptable after rotation. */
    public static final long DEFAULT_ROTATION_GRACE_MS = 2L * 60 * 1000;
    /** How long an approved session token stays valid. */
    public static final long DEFAULT_SESSION_TTL_MS = 8L * 60 * 60 * 1000;
    /** Wrong pairing attempts before lockout. */
    public static final int MAX_FAILED_ATTEMPTS = 5;
    /** First lockout length; doubles per further lockout, capped. */
    public static final long BASE_LOCKOUT_MS = 60L * 1000;
    public static final long MAX_LOCKOUT_MS = 15L * 60 * 1000;
    public static final int TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final long qrTtlMs;
    private final long rotationGraceMs;
    private final long sessionTtlMs;

    private PairingOffer current;
    private PairingOffer previous;
    private long previousGraceUntilMs;
    private long nextEpoch = 1;

    private byte[] sessionTokenHash; // SHA-256 of the token, never the token
    private long sessionExpiresAtMs;
    private boolean sessionRevoked;

    private int failedAttempts;
    private int lockoutCount;
    private long lockedUntilMs;

    public SessionGuard() {
        this(DEFAULT_QR_TTL_MS, DEFAULT_ROTATION_GRACE_MS, DEFAULT_SESSION_TTL_MS);
    }

    public SessionGuard(long qrTtlMs, long rotationGraceMs, long sessionTtlMs) {
        if (qrTtlMs <= 0 || rotationGraceMs < 0 || sessionTtlMs <= 0) {
            throw new IllegalArgumentException("invalid SessionGuard lifetimes");
        }
        this.qrTtlMs = qrTtlMs;
        this.rotationGraceMs = rotationGraceMs;
        this.sessionTtlMs = sessionTtlMs;
    }

    /** One pairing offer: code + random salt + session id + expiry. */
    public static final class PairingOffer {
        public final long epoch;
        public final String sessionId;
        public final long issuedAtMs;
        public final long expiresAtMs;
        private final String code;
        private final byte[] salt;

        PairingOffer(long epoch, String sessionId, String code, byte[] salt,
                     long issuedAtMs, long expiresAtMs) {
            this.epoch = epoch;
            this.sessionId = sessionId;
            this.code = code;
            this.salt = salt.clone();
            this.issuedAtMs = issuedAtMs;
            this.expiresAtMs = expiresAtMs;
        }

        /** Secret pairing code for display/QR. Do not log it. */
        public String code() { return code; }
        /** Random salt for {@link SecureChannel}; not secret. */
        public byte[] salt() { return salt.clone(); }
        public boolean isExpired(long nowMs) { return nowMs >= expiresAtMs; }

        @Override public String toString() {
            return "PairingOffer{epoch=" + epoch + ", sessionId=" + sessionId
                    + ", code=***, salt=" + salt.length + " bytes"
                    + ", expiresAtMs=" + expiresAtMs + "}";
        }
    }

    /**
     * Starts a fresh offer for {@code code} with a new random salt and
     * session id. Any previous offer is dropped (use {@link #rotate}
     * when an already-shown QR should survive briefly).
     */
    public synchronized PairingOffer newOffer(String code, long nowMs) {
        current = makeOffer(code, nowMs);
        previous = null;
        previousGraceUntilMs = 0;
        return current;
    }

    /**
     * Rotates to {@code newCode} with fresh salt/session id. The old
     * offer remains acceptable by QR session id until the earlier of its
     * own expiry and {@code nowMs + grace}; manual entry of the old code
     * is rejected immediately.
     */
    public synchronized PairingOffer rotate(String newCode, long nowMs) {
        if (current != null && !current.isExpired(nowMs)) {
            previous = current;
            previousGraceUntilMs = Math.min(current.expiresAtMs, nowMs + rotationGraceMs);
        } else {
            previous = null;
            previousGraceUntilMs = 0;
        }
        current = makeOffer(newCode, nowMs);
        return current;
    }

    private PairingOffer makeOffer(String code, long nowMs) {
        if (code == null || code.trim().length() < SecureChannel.MIN_CODE_LENGTH) {
            throw new IllegalArgumentException("pairing code too short");
        }
        byte[] id = new byte[12];
        RANDOM.nextBytes(id);
        String sessionId = Base64.getUrlEncoder().withoutPadding().encodeToString(id);
        return new PairingOffer(nextEpoch++, sessionId, code.trim(),
                SecureChannel.generateSalt(), nowMs, nowMs + qrTtlMs);
    }

    public synchronized PairingOffer currentOffer() { return current; }

    /** True when the current offer exists and has not expired. */
    public synchronized boolean hasLiveOffer(long nowMs) {
        return current != null && !current.isExpired(nowMs);
    }

    /**
     * Manual code entry: only the current, unexpired code is accepted,
     * and never during lockout. Constant-time comparison.
     */
    public synchronized boolean acceptsManualCode(String code, long nowMs) {
        if (code == null || current == null || current.isExpired(nowMs)
                || isLockedOut(nowMs)) {
            return false;
        }
        return constantTimeEquals(current.code, code.trim());
    }

    /**
     * QR pairing: the session id must name the current offer, or the
     * previous offer inside its rotation-grace window, and the code must
     * match that offer. Expired QRs are always rejected.
     */
    public synchronized boolean acceptsQr(String sessionId, String code, long nowMs) {
        return offerForQr(sessionId, code, nowMs) != null;
    }

    /** The offer a QR refers to, or null if unknown/expired/mismatched. */
    public synchronized PairingOffer offerForQr(String sessionId, String code,
                                                long nowMs) {
        if (sessionId == null || code == null || isLockedOut(nowMs)) return null;
        if (current != null && !current.isExpired(nowMs)
                && current.sessionId.equals(sessionId)
                && constantTimeEquals(current.code, code.trim())) {
            return current;
        }
        if (previous != null && nowMs < previousGraceUntilMs
                && !previous.isExpired(nowMs)
                && previous.sessionId.equals(sessionId)
                && constantTimeEquals(previous.code, code.trim())) {
            return previous;
        }
        return null;
    }

    /**
     * Encodes an offer for a QR payload with its expiry, so the scanning
     * phone can reject a stale QR before connecting:
     * {@code WALIBRA2;epoch=..;sid=..;code=..;salt=<base64url>;exp=..}.
     * The code and salt are already in today's QR; the epoch, session id,
     * and expiry are the additions.
     */
    public static String encodeOffer(PairingOffer offer) {
        if (offer == null) throw new IllegalArgumentException("offer required");
        return "WALIBRA2;epoch=" + offer.epoch
                + ";sid=" + offer.sessionId
                + ";code=" + offer.code()
                + ";salt=" + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(offer.salt())
                + ";exp=" + offer.expiresAtMs;
    }

    /**
     * Parses {@link #encodeOffer} output. Returns null for malformed
     * input or an offer already expired at {@code nowMs} (with a small
     * clock-skew allowance), so stale QRs fail before any connection.
     */
    public static PairingOffer decodeOffer(String text, long nowMs, long clockSkewMs) {
        if (text == null) return null;
        String[] parts = text.trim().split(";", -1);
        if (parts.length != 6 || !"WALIBRA2".equals(parts[0])) return null;
        try {
            Long epoch = null;
            Long exp = null;
            String sid = null, code = null;
            byte[] salt = null;
            for (int i = 1; i < parts.length; i++) {
                int eq = parts[i].indexOf('=');
                if (eq <= 0) return null;
                String key = parts[i].substring(0, eq);
                String value = parts[i].substring(eq + 1);
                switch (key) {
                    case "epoch": epoch = Long.parseLong(value); break;
                    case "sid": sid = value; break;
                    case "code": code = value; break;
                    case "salt": salt = Base64.getUrlDecoder().decode(value); break;
                    case "exp": exp = Long.parseLong(value); break;
                    default: return null;
                }
            }
            if (epoch == null || exp == null || sid == null || sid.isEmpty()
                    || code == null || code.length() < SecureChannel.MIN_CODE_LENGTH
                    || salt == null || salt.length < SecureChannel.SALT_BYTES) {
                return null;
            }
            if (nowMs > exp + Math.max(0, clockSkewMs)) return null; // stale QR
            return new PairingOffer(epoch, sid, code, salt, 0, exp);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---------- session tokens ----------

    /**
     * Issues a fresh session token after approval, revoking any previous
     * one. Only its hash is kept here; the caller sends the token itself
     * inside the sealed channel and nowhere else.
     */
    public synchronized String issueSessionToken(long nowMs) {
        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Arrays.fill(raw, (byte) 0);
        sessionTokenHash = sha256(token.getBytes(StandardCharsets.UTF_8));
        sessionExpiresAtMs = nowMs + sessionTtlMs;
        sessionRevoked = false;
        return token;
    }

    /** True only for the current token, before expiry, not revoked. */
    public synchronized boolean validateSessionToken(String token, long nowMs) {
        if (token == null || token.isEmpty() || sessionTokenHash == null
                || sessionRevoked || nowMs >= sessionExpiresAtMs) {
            return false;
        }
        byte[] presented = sha256(token.getBytes(StandardCharsets.UTF_8));
        boolean ok = MessageDigest.isEqual(sessionTokenHash, presented);
        Arrays.fill(presented, (byte) 0);
        return ok;
    }

    /** Explicit revocation: the token is dead even before its expiry. */
    public synchronized void revokeSessionToken() {
        sessionRevoked = true;
        if (sessionTokenHash != null) Arrays.fill(sessionTokenHash, (byte) 0);
        sessionTokenHash = null;
        sessionExpiresAtMs = 0;
    }

    public synchronized boolean hasLiveSession(long nowMs) {
        return sessionTokenHash != null && !sessionRevoked
                && nowMs < sessionExpiresAtMs;
    }

    public synchronized long sessionExpiresAtMs() { return sessionExpiresAtMs; }

    // ---------- failed-attempt throttling ----------

    /**
     * Records one wrong pairing attempt. Returns true when this attempt
     * triggered (or is inside) a lockout; the caller should then rotate
     * the code and tell the user to wait / re-scan.
     */
    public synchronized boolean recordFailedAttempt(long nowMs) {
        if (isLockedOut(nowMs)) return true;
        failedAttempts++;
        if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
            failedAttempts = 0;
            lockoutCount++;
            long lockout = Math.min(MAX_LOCKOUT_MS,
                    BASE_LOCKOUT_MS << Math.min(lockoutCount - 1, 4));
            lockedUntilMs = nowMs + lockout;
            return true;
        }
        return false;
    }

    /** Successful pairing clears the failure counter and lockout. */
    public synchronized void recordSuccess() {
        failedAttempts = 0;
        lockoutCount = 0;
        lockedUntilMs = 0;
    }

    public synchronized boolean isLockedOut(long nowMs) {
        return nowMs < lockedUntilMs;
    }

    public synchronized long lockoutRemainingMs(long nowMs) {
        return Math.max(0, lockedUntilMs - nowMs);
    }

    public synchronized int failedAttempts() { return failedAttempts; }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

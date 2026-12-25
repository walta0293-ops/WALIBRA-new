package com.walibra.local;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Framing for the local WALIBRA protocol: a 4-byte big-endian length
 * followed by that many UTF-8 bytes (one JSON object per frame).
 * Pure Java on purpose so it can be unit-tested on the host JVM.
 * Note: framing alone gives no encryption or authentication; sealed
 * frames live in {@link SecureChannel}. Plaintext framing is only for
 * the pre-pairing handshake (salt/session-id/expiry, never the code).
 */
public final class FrameCodec {
    /** Cap sized for scene JSON + one file chunk; hostile peers cannot exhaust memory. */
    public static final int MAX_FRAME_BYTES = 4 * 1024 * 1024;

    private static final SecureRandom RANDOM = new SecureRandom();

    private FrameCodec() {}

    public static void writeFrame(DataOutputStream out, String payload) throws IOException {
        if (payload == null || payload.isEmpty()) throw new IOException("empty frame");
        byte[] bytes;
        try {
            ByteBuffer buf = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(payload));
            bytes = new byte[buf.remaining()];
            buf.get(bytes);
        } catch (CharacterCodingException e) {
            throw new IOException("payload is not valid Unicode", e);
        }
        if (bytes.length > MAX_FRAME_BYTES) {
            throw new IOException("frame too large: " + bytes.length);
        }
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    /** Returns the next frame, or null only on clean end of stream. */
    public static String readFrame(DataInputStream in) throws IOException {
        return readFrame(in, MAX_FRAME_BYTES);
    }

    /**
     * As {@link #readFrame(DataInputStream)} with a tighter cap, for
     * handshake frames that should be tiny: a peer announcing a huge
     * handshake frame is rejected before any allocation. Callers must
     * also bound the wait itself with a socket read timeout; a stream
     * alone cannot enforce a deadline.
     */
    public static String readFrame(DataInputStream in, int maxBytes) throws IOException {
        if (maxBytes <= 0 || maxBytes > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("invalid max frame bytes: " + maxBytes);
        }
        int first = in.read();
        if (first < 0) return null; // clean EOF before any header byte
        byte[] header = new byte[4];
        header[0] = (byte) first;
        in.readFully(header, 1, 3); // partial header -> EOFException, not null
        int len = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (len <= 0 || len > maxBytes) {
            throw new IOException("invalid frame length: " + len);
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("frame is not valid UTF-8", e);
        }
    }

    /** Fresh 128-bit handshake nonce as hex; never reuse one. */
    public static String newNonceHex() {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : nonce) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }

    /**
     * Six-digit verification number both phones display during pairing,
     * derived with SHA-256 over the code and the handshake nonce(s).
     * Visual comparison aid only, not authentication: it helps the user
     * spot a man-in-the-middle only if both nonces are fresh and the
     * user actually compares the numbers on both screens.
     */
    public static String verificationNumber(String pairingCode, String nonce) {
        return verificationNumber(pairingCode, nonce, "");
    }

    /**
     * Preferred form: bind the number to <em>both</em> phones' fresh
     * nonces, so neither side (nor a relay) can precompute or force a
     * matching number. Order matters: initiator nonce first on both.
     */
    public static String verificationNumber(String pairingCode, String initiatorNonce,
                                            String responderNonce) {
        if (pairingCode == null || pairingCode.isEmpty()
                || initiatorNonce == null || initiatorNonce.isEmpty()
                || responderNonce == null) {
            throw new IllegalArgumentException("pairing code and nonce required");
        }
        String material = "WALIBRA-verify-v2:" + pairingCode.length() + ":" + pairingCode
                + ":" + initiatorNonce.length() + ":" + initiatorNonce
                + ":" + responderNonce.length() + ":" + responderNonce;
        byte[] hash;
        try {
            hash = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        long v = ((hash[0] & 0xFFL) << 24) | ((hash[1] & 0xFFL) << 16)
                | ((hash[2] & 0xFFL) << 8) | (hash[3] & 0xFFL);
        return String.format(Locale.ROOT, "%06d", v % 1_000_000L);
    }
}

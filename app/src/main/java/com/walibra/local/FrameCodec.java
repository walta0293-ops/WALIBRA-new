package com.walibra.local;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Framing for the local WALIBRA protocol: a 4-byte big-endian length
 * followed by that many UTF-8 bytes (one JSON object per frame).
 * Pure Java on purpose so it can be unit-tested on the host JVM.
 */
public final class FrameCodec {
    /** Hard cap so a broken or hostile peer cannot exhaust memory. */
    public static final int MAX_FRAME_BYTES = 24 * 1024 * 1024;

    private FrameCodec() {}

    public static void writeFrame(DataOutputStream out, String payload) throws IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FRAME_BYTES) {
            throw new IOException("frame too large: " + bytes.length);
        }
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    /** Returns the next frame, or null on clean end of stream. */
    public static String readFrame(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (len < 0 || len > MAX_FRAME_BYTES) {
            throw new IOException("invalid frame length: " + len);
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Four-digit verification number both phones display during pairing.
     * Derived from the pairing code and the receiver's random nonce, so a
     * different device (different nonce) shows a different number.
     */
    public static String verificationNumber(String pairingCode, String nonce) {
        int h = 5381;
        String s = pairingCode + ":" + nonce;
        for (int i = 0; i < s.length(); i++) {
            h = ((h << 5) + h) ^ s.charAt(i);
        }
        int v = Math.abs(h % 10000);
        return String.format("%04d", v);
    }
}

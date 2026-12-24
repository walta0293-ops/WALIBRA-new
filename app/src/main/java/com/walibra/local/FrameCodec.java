package com.walibra.local;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Framing for the local WALIBRA protocol: a 4-byte big-endian length
 * followed by that many UTF-8 bytes (one JSON object per frame).
 * Pure Java on purpose so it can be unit-tested on the host JVM.
 * Note: framing alone gives no encryption or authentication.
 */
public final class FrameCodec {
    /** Cap sized for scene JSON + one file chunk; hostile peers cannot exhaust memory. */
    public static final int MAX_FRAME_BYTES = 4 * 1024 * 1024;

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
        int first = in.read();
        if (first < 0) return null; // clean EOF before any header byte
        byte[] header = new byte[4];
        header[0] = (byte) first;
        in.readFully(header, 1, 3); // partial header -> EOFException, not null
        int len = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (len <= 0 || len > MAX_FRAME_BYTES) {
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

    /**
     * Four-digit verification number both phones display during pairing.
     * Visual comparison aid only, not authentication.
     */
    public static String verificationNumber(String pairingCode, String nonce) {
        if (pairingCode == null || pairingCode.isEmpty() || nonce == null || nonce.isEmpty()) {
            throw new IllegalArgumentException("pairing code and nonce required");
        }
        int h = 5381;
        String s = pairingCode.length() + ":" + pairingCode + ":" + nonce.length() + ":" + nonce;
        for (int i = 0; i < s.length(); i++) {
            h = ((h << 5) + h) ^ s.charAt(i);
        }
        int v = Math.abs(h % 10000);
        return String.format(Locale.ROOT, "%04d", v);
    }
}

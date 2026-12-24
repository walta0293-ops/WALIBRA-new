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
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Authenticated encryption for the local WALIBRA link.
 *
 * <p>Keys are derived from the short pairing code with
 * PBKDF2-HMAC-SHA256 and a random per-session salt. The derived 512 bits
 * are split into two independent AES-256 keys, one per direction, so a
 * frame cannot be reflected back to its sender. Every frame is sealed
 * with AES-GCM (128-bit tag) under a fresh random 96-bit nonce; any
 * tampering, truncation, wrong code, or wrong salt makes decryption
 * fail instead of returning altered plaintext.
 *
 * <p>Wire format of one sealed frame:
 * {@code [version=1][12-byte nonce][ciphertext || 16-byte GCM tag]}.
 * The version byte and the fixed label below are authenticated as
 * additional data, together with any caller-supplied AAD.
 *
 * <p>Both phones must use the same pairing code and the same salt, one
 * as {@link #initiator(char[], byte[])} and the other as
 * {@link #responder(char[], byte[])}. The salt is not secret: generate
 * it on one phone with {@link #generateSalt()} and carry it in the
 * pairing QR code (see {@code QrCodec}) or the handshake. The pairing
 * code itself must never be sent over the link being secured.
 *
 * <p>Pure Java (no Android APIs) so it can be unit-tested on the host
 * JVM. Requires API 26+ on Android for PBKDF2WithHmacSHA256 and
 * java.util.Base64. Instances are not thread-safe for {@link #close()};
 * encrypt/decrypt may be called concurrently.
 */
public final class SecureChannel implements AutoCloseable {
    public static final int SALT_BYTES = 16;
    public static final int NONCE_BYTES = 12;
    public static final int TAG_BITS = 128;
    /** PBKDF2 iterations; paid once per pairing, not per frame. */
    public static final int PBKDF2_ITERATIONS = 210_000;
    /** Cap for one sealed frame on the stream helpers below. */
    public static final int MAX_SEALED_FRAME_BYTES = 4 * 1024 * 1024;

    private static final byte VERSION = 1;
    private static final int HEADER_BYTES = 1 + NONCE_BYTES;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final byte[] AAD_LABEL =
            "WALIBRA-SecureChannel-v1".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] sendKey;
    private final byte[] receiveKey;
    private volatile boolean closed;

    /** Fresh random salt for one pairing session; share it via QR/handshake. */
    public static byte[] generateSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return salt;
    }

    /** The phone that shows the pairing code / accepts the connection. */
    public static SecureChannel initiator(char[] pairingCode, byte[] salt)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, true);
    }

    /** The phone that enters / scans the pairing code and connects. */
    public static SecureChannel responder(char[] pairingCode, byte[] salt)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, false);
    }

    /**
     * @param pairingCode shared secret code; copied for derivation only,
     *                    the caller's array is left untouched (wipe it
     *                    yourself when done)
     * @param salt at least {@link #SALT_BYTES} bytes, identical on both phones
     * @param initiator true on exactly one of the two phones
     */
    public SecureChannel(char[] pairingCode, byte[] salt, boolean initiator)
            throws GeneralSecurityException {
        if (pairingCode == null || pairingCode.length == 0) {
            throw new IllegalArgumentException("pairing code required");
        }
        if (salt == null || salt.length < SALT_BYTES) {
            throw new IllegalArgumentException("salt must be at least " + SALT_BYTES + " bytes");
        }
        char[] codeCopy = pairingCode.clone();
        PBEKeySpec spec = new PBEKeySpec(codeCopy, salt.clone(), PBKDF2_ITERATIONS, 512);
        byte[] derived;
        try {
            derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            Arrays.fill(codeCopy, '\0');
        }
        if (derived == null || derived.length != 64) {
            throw new GeneralSecurityException("key derivation failed");
        }
        byte[] first = Arrays.copyOfRange(derived, 0, 32);
        byte[] second = Arrays.copyOfRange(derived, 32, 64);
        Arrays.fill(derived, (byte) 0);
        this.sendKey = initiator ? first : second;
        this.receiveKey = initiator ? second : first;
    }

    /** Seals raw bytes. Returns {@code [version][nonce][ciphertext+tag]}. */
    public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
        return encrypt(plaintext, null);
    }

    /**
     * Seals raw bytes, binding them to {@code aad} (authenticated, not
     * encrypted; may be null). Decryption must present the same AAD.
     */
    public byte[] encrypt(byte[] plaintext, byte[] aad) throws GeneralSecurityException {
        ensureOpen();
        if (plaintext == null) throw new IllegalArgumentException("plaintext required");
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sendKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(authenticatedHeader(aad));
        byte[] sealed = cipher.doFinal(plaintext);
        byte[] out = new byte[HEADER_BYTES + sealed.length];
        out[0] = VERSION;
        System.arraycopy(nonce, 0, out, 1, NONCE_BYTES);
        System.arraycopy(sealed, 0, out, HEADER_BYTES, sealed.length);
        return out;
    }

    /** Opens a frame sealed by the peer. Throws on any tampering. */
    public byte[] decrypt(byte[] frame) throws GeneralSecurityException {
        return decrypt(frame, null);
    }

    /** Opens a frame sealed by the peer with the same {@code aad}. */
    public byte[] decrypt(byte[] frame, byte[] aad) throws GeneralSecurityException {
        ensureOpen();
        if (frame == null || frame.length < HEADER_BYTES + TAG_BYTES) {
            throw new GeneralSecurityException("sealed frame too short");
        }
        if (frame[0] != VERSION) {
            throw new GeneralSecurityException("unsupported sealed frame version: " + frame[0]);
        }
        byte[] nonce = Arrays.copyOfRange(frame, 1, HEADER_BYTES);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(receiveKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(authenticatedHeader(aad));
        // AEADBadTagException (a GeneralSecurityException) on tampering,
        // wrong pairing code/salt, wrong direction, or wrong AAD.
        return cipher.doFinal(frame, HEADER_BYTES, frame.length - HEADER_BYTES);
    }

    /** Seals one text frame (UTF-8; Arabic text is kept as one string). */
    public byte[] encryptText(String plaintext) throws GeneralSecurityException {
        if (plaintext == null) throw new IllegalArgumentException("plaintext required");
        return encrypt(encodeUtf8Strict(plaintext));
    }

    /** Opens one text frame; rejects plaintext that is not valid UTF-8. */
    public String decryptText(byte[] frame) throws GeneralSecurityException {
        return decodeUtf8Strict(decrypt(frame));
    }

    /** Seals one text frame as Base64, for JSON/text transports. */
    public String encryptTextToBase64(String plaintext) throws GeneralSecurityException {
        return Base64.getEncoder().encodeToString(encryptText(plaintext));
    }

    /** Opens a Base64 text frame produced by {@link #encryptTextToBase64}. */
    public String decryptTextFromBase64(String base64) throws GeneralSecurityException {
        if (base64 == null) throw new IllegalArgumentException("base64 required");
        byte[] frame;
        try {
            frame = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("invalid Base64 sealed frame", e);
        }
        return decryptText(frame);
    }

    /**
     * Writes one sealed text frame as a 4-byte big-endian length followed
     * by the sealed bytes (same framing shape as {@code FrameCodec}, but
     * the payload on the wire is ciphertext).
     */
    public void writeSealedFrame(DataOutputStream out, String plaintext) throws IOException {
        byte[] frame;
        try {
            frame = encryptText(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IOException("encryption failed", e);
        }
        if (frame.length > MAX_SEALED_FRAME_BYTES) {
            throw new IOException("sealed frame too large: " + frame.length);
        }
        out.writeInt(frame.length);
        out.write(frame);
        out.flush();
    }

    /**
     * Reads one sealed text frame. Returns null only on clean end of
     * stream; a partial header, bad length, or tampered frame is an
     * {@link IOException} and the connection must be dropped.
     */
    public String readSealedFrame(DataInputStream in) throws IOException {
        int first = in.read();
        if (first < 0) return null; // clean EOF before any header byte
        byte[] header = new byte[4];
        header[0] = (byte) first;
        in.readFully(header, 1, 3); // partial header -> EOFException
        int len = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (len < HEADER_BYTES + TAG_BYTES || len > MAX_SEALED_FRAME_BYTES) {
            throw new IOException("invalid sealed frame length: " + len);
        }
        byte[] frame = new byte[len];
        in.readFully(frame);
        try {
            return decryptText(frame);
        } catch (GeneralSecurityException e) {
            throw new IOException("sealed frame rejected (tampered or wrong pairing)", e);
        }
    }

    /** Wipes the derived keys. The channel cannot be used afterwards. */
    @Override
    public void close() {
        closed = true;
        Arrays.fill(sendKey, (byte) 0);
        Arrays.fill(receiveKey, (byte) 0);
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("SecureChannel is closed");
    }

    private static byte[] authenticatedHeader(byte[] aad) {
        if (aad == null || aad.length == 0) return AAD_LABEL;
        byte[] out = new byte[AAD_LABEL.length + 1 + aad.length];
        System.arraycopy(AAD_LABEL, 0, out, 0, AAD_LABEL.length);
        out[AAD_LABEL.length] = 0;
        System.arraycopy(aad, 0, out, AAD_LABEL.length + 1, aad.length);
        return out;
    }

    private static byte[] encodeUtf8Strict(String s) throws GeneralSecurityException {
        try {
            ByteBuffer buf = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(s));
            byte[] bytes = new byte[buf.remaining()];
            buf.get(bytes);
            return bytes;
        } catch (CharacterCodingException e) {
            throw new GeneralSecurityException("plaintext is not valid Unicode", e);
        }
    }

    private static String decodeUtf8Strict(byte[] bytes) throws GeneralSecurityException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new GeneralSecurityException("decrypted frame is not valid UTF-8", e);
        }
    }
}

package com.walibra.local;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Authenticated encryption for the local WALIBRA link (protocol v2).
 *
 * <p>Key derivation: the pairing code is stretched with scrypt
 * (RFC 7914, N={@link #SCRYPT_N}, r={@link #SCRYPT_R}, p={@link #SCRYPT_P},
 * about 32 MiB of memory per guess) over a random per-session salt, then
 * split with HKDF-SHA256 (RFC 5869) into independent AES-256 keys per
 * direction, bound to the salt and to an optional caller-supplied session
 * context. A frame therefore cannot be reflected back to its sender, and
 * two pairings (different salt or different context) never share keys.
 *
 * <p>Honest limit: a 6-digit code has only 10^6 possibilities. Scrypt
 * makes each offline guess memory-hard and slow (tens of milliseconds and
 * 32 MiB on a phone-class CPU, far worse on a GPU), so cracking a captured
 * frame takes core-hours to core-days instead of minutes, but it is not
 * impossible. Real fixes are a longer secret (see
 * {@code TransferEngine.generatePairingCode()} for 8 digits and
 * {@code TransferEngine.generateQrSecret()} for a high-entropy QR secret)
 * or a PAKE such as SPAKE2, which needs a handshake exchange this class
 * alone cannot add. Never broadcast anything derived from the code with a
 * fast hash: that would hand attackers a cheap offline oracle.
 *
 * <p>Replay/order protection: every frame carries a strictly monotonic
 * 64-bit sequence number per direction, authenticated as AAD. A duplicate
 * or out-of-order (older) sequence is rejected even if the GCM tag is
 * valid, so a recorded frame cannot be replayed inside one connection.
 * Across connections the sequence restarts, so callers SHOULD pass a
 * fresh random session context (hash of both handshake nonces, see
 * {@link #initiator(char[], byte[], byte[])}) to get fresh keys per
 * connection; without it, the same code+salt re-derives the same keys and
 * a frame recorded from an earlier connection could be replayed into a
 * later one.
 *
 * <p>Wire format of one sealed frame:
 * {@code [version=2][8-byte sequence][12-byte nonce][ciphertext || tag]}.
 * The version byte, sequence, fixed label, and any caller AAD are
 * authenticated as additional data. Version 1 frames are rejected.
 *
 * <p>Both phones must use the same pairing code and the same salt, one as
 * {@link #initiator(char[], byte[])} and the other as
 * {@link #responder(char[], byte[])}. The salt is not secret: generate a
 * fresh one per pairing with {@link #generateSalt()} and carry it in the
 * pairing QR code (see {@code QrCodec}) or send it in a plaintext
 * handshake before the first sealed frame. Deriving the salt
 * deterministically from the code (the old behaviour) defeats the salt
 * entirely and must not be done. The pairing code itself must never be
 * sent over the link being secured, not even inside a sealed frame: a
 * captured sealed frame containing the code is an offline guessing oracle
 * with known plaintext.
 *
 * <p>Derivation is paid once per pairing; a single-entry cache keyed by a
 * hash of (code, salt, parameters) makes automatic reconnects with the
 * same code+salt fast and stops a stranger from forcing repeated scrypt
 * work on the listening phone by reconnecting. The cached master key
 * stays in memory until a different code/salt is derived or
 * {@link #clearKeyCache()} is called; call that on code rotation and on
 * shutdown. {@link #close()} wipes this instance's direction keys but
 * deliberately not the shared cache.
 *
 * <p>Pure Java (no Android APIs) so it can be unit-tested on the host
 * JVM. Requires API 26+ on Android for java.util.Base64. Encrypt and
 * decrypt may be called concurrently; {@link #close()} must not race them.
 */
public final class SecureChannel implements AutoCloseable {
    /** Minimum accepted salt length (legacy 16-byte salts still work). */
    public static final int SALT_BYTES = 16;
    /** Salt length {@link #generateSalt()} produces for new pairings. */
    public static final int RECOMMENDED_SALT_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    public static final int TAG_BITS = 128;
    /** Shortest pairing code accepted; 6 digits is the legacy floor. */
    public static final int MIN_CODE_LENGTH = 6;
    /** scrypt CPU/memory cost; 128 * r * N = 32 MiB per derivation. */
    public static final int SCRYPT_N = 32768;
    public static final int SCRYPT_R = 8;
    public static final int SCRYPT_P = 1;
    /** Cap for one sealed frame on the stream helpers below. */
    public static final int MAX_SEALED_FRAME_BYTES = 4 * 1024 * 1024;

    private static final byte VERSION = 2;
    private static final int SEQ_BYTES = 8;
    private static final int HEADER_BYTES = 1 + SEQ_BYTES + NONCE_BYTES;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final byte[] AAD_LABEL =
            "WALIBRA-SecureChannel-v2".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] sendKey;
    private final byte[] receiveKey;
    private final AtomicLong sendSequence = new AtomicLong(0);
    private final AtomicLong lastReceivedSequence = new AtomicLong(0);
    private volatile boolean closed;

    // Single-entry derived-master cache; see class javadoc.
    private static byte[] cachedKeyHash;
    private static byte[] cachedMasterKey;

    /** Fresh random salt for one pairing session; share it via QR/handshake. */
    public static byte[] generateSalt() {
        byte[] salt = new byte[RECOMMENDED_SALT_BYTES];
        RANDOM.nextBytes(salt);
        return salt;
    }

    /** Wipes the cached derived master key (call on rotation/shutdown). */
    public static synchronized void clearKeyCache() {
        if (cachedMasterKey != null) Arrays.fill(cachedMasterKey, (byte) 0);
        cachedMasterKey = null;
        cachedKeyHash = null;
    }

    /** The phone that shows the pairing code / accepts the connection. */
    public static SecureChannel initiator(char[] pairingCode, byte[] salt)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, true, null);
    }

    /** The phone that enters / scans the pairing code and connects. */
    public static SecureChannel responder(char[] pairingCode, byte[] salt)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, false, null);
    }

    /**
     * As {@link #initiator(char[], byte[])}, but the direction keys are
     * also bound to {@code sessionContext} (for example the hash of both
     * handshake nonces plus both peer ids). Both phones must pass the
     * identical context; a fresh context per connection gives fresh keys
     * per connection and closes cross-connection replay.
     */
    public static SecureChannel initiator(char[] pairingCode, byte[] salt,
                                          byte[] sessionContext)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, true, sessionContext);
    }

    /** Responder variant of {@link #initiator(char[], byte[], byte[])}. */
    public static SecureChannel responder(char[] pairingCode, byte[] salt,
                                          byte[] sessionContext)
            throws GeneralSecurityException {
        return new SecureChannel(pairingCode, salt, false, sessionContext);
    }

    /**
     * @param pairingCode shared secret code, at least
     *                    {@link #MIN_CODE_LENGTH} characters; copied for
     *                    derivation only, the caller's array is left
     *                    untouched (wipe it yourself when done)
     * @param salt at least {@link #SALT_BYTES} random bytes, identical on
     *             both phones; use {@link #generateSalt()} per pairing
     * @param initiator true on exactly one of the two phones
     */
    public SecureChannel(char[] pairingCode, byte[] salt, boolean initiator)
            throws GeneralSecurityException {
        this(pairingCode, salt, initiator, null);
    }

    /** Full constructor; see the factory methods for the context rules. */
    public SecureChannel(char[] pairingCode, byte[] salt, boolean initiator,
                         byte[] sessionContext) throws GeneralSecurityException {
        if (pairingCode == null || pairingCode.length < MIN_CODE_LENGTH) {
            throw new IllegalArgumentException(
                    "pairing code must be at least " + MIN_CODE_LENGTH + " characters");
        }
        if (salt == null || salt.length < SALT_BYTES) {
            throw new IllegalArgumentException("salt must be at least " + SALT_BYTES + " bytes");
        }
        byte[] codeBytes = encodeUtf8Strict(new String(pairingCode));
        byte[] master;
        try {
            master = deriveMasterKey(codeBytes, salt.clone());
        } finally {
            Arrays.fill(codeBytes, (byte) 0);
        }
        try {
            // HKDF: extract with a salt-bound domain separator, expand one
            // key per direction with distinct labels, bound to the context.
            byte[] contextHash = sha256(sessionContext == null
                    ? new byte[0] : sessionContext);
            byte[] hkdfSalt = sha256(concat(
                    "WALIBRA/v2/hkdf-salt".getBytes(StandardCharsets.US_ASCII), salt));
            byte[] prk = hkdfExtract(hkdfSalt, master);
            try {
                byte[] initiatorToResponder = hkdfExpand(prk, concat(
                        "WALIBRA/v2/aes-gcm/initiator->responder"
                                .getBytes(StandardCharsets.US_ASCII), contextHash), 32);
                byte[] responderToInitiator = hkdfExpand(prk, concat(
                        "WALIBRA/v2/aes-gcm/responder->initiator"
                                .getBytes(StandardCharsets.US_ASCII), contextHash), 32);
                this.sendKey = initiator ? initiatorToResponder : responderToInitiator;
                this.receiveKey = initiator ? responderToInitiator : initiatorToResponder;
            } finally {
                Arrays.fill(prk, (byte) 0);
            }
        } finally {
            Arrays.fill(master, (byte) 0);
        }
    }

    private static synchronized byte[] deriveMasterKey(byte[] codeBytes, byte[] salt)
            throws GeneralSecurityException {
        byte[] keyHash = sha256(concat(concat(
                ("WALIBRA/v2/master-cache/" + SCRYPT_N + "/" + SCRYPT_R + "/" + SCRYPT_P)
                        .getBytes(StandardCharsets.US_ASCII), codeBytes), salt));
        if (cachedMasterKey != null && MessageDigest.isEqual(cachedKeyHash, keyHash)) {
            return cachedMasterKey.clone();
        }
        byte[] master = scrypt(codeBytes, salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, 32);
        if (cachedMasterKey != null) Arrays.fill(cachedMasterKey, (byte) 0);
        cachedKeyHash = keyHash;
        cachedMasterKey = master.clone();
        return master;
    }

    /** Seals raw bytes. Returns {@code [version][sequence][nonce][ct+tag]}. */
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
        long seq = sendSequence.incrementAndGet();
        if (seq <= 0) {
            throw new GeneralSecurityException("sequence exhausted; re-pair for fresh keys");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sendKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(authenticatedHeader(seq, aad));
        byte[] sealed = cipher.doFinal(plaintext);
        byte[] out = new byte[HEADER_BYTES + sealed.length];
        out[0] = VERSION;
        writeLongBE(out, 1, seq);
        System.arraycopy(nonce, 0, out, 1 + SEQ_BYTES, NONCE_BYTES);
        System.arraycopy(sealed, 0, out, HEADER_BYTES, sealed.length);
        return out;
    }

    /** Opens a frame sealed by the peer. Throws on any tampering/replay. */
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
        long seq = readLongBE(frame, 1);
        if (seq <= 0 || seq <= lastReceivedSequence.get()) {
            throw new GeneralSecurityException(
                    "replayed or out-of-order sealed frame (sequence " + seq + ")");
        }
        byte[] nonce = Arrays.copyOfRange(frame, 1 + SEQ_BYTES, HEADER_BYTES);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(receiveKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(authenticatedHeader(seq, aad));
        // AEADBadTagException (a GeneralSecurityException) on tampering,
        // wrong pairing code/salt/context, wrong direction, or wrong AAD.
        // The sequence only advances after the tag verifies, so forged
        // frames cannot burn sequence numbers and lock out the real peer.
        byte[] plaintext = cipher.doFinal(frame, HEADER_BYTES, frame.length - HEADER_BYTES);
        synchronized (lastReceivedSequence) {
            if (seq <= lastReceivedSequence.get()) {
                throw new GeneralSecurityException(
                        "replayed or out-of-order sealed frame (sequence " + seq + ")");
            }
            lastReceivedSequence.set(seq);
        }
        return plaintext;
    }

    /** Sequence of the last frame this channel sent (0 before the first). */
    public long lastSentSequence() { return sendSequence.get(); }

    /** Sequence of the last accepted incoming frame (0 before the first). */
    public long lastReceivedSequence() { return lastReceivedSequence.get(); }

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
     * stream; a partial header, bad length, tampered frame, or replayed
     * frame is an {@link IOException} and the connection must be dropped.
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
            throw new IOException("sealed frame rejected (tampered, replayed, or wrong pairing)", e);
        }
    }

    /** Wipes this instance's direction keys. Cannot be used afterwards. */
    @Override
    public void close() {
        closed = true;
        Arrays.fill(sendKey, (byte) 0);
        Arrays.fill(receiveKey, (byte) 0);
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("SecureChannel is closed");
    }

    private static byte[] authenticatedHeader(long seq, byte[] aad) {
        int aadLen = aad == null ? 0 : aad.length;
        byte[] out = new byte[AAD_LABEL.length + 1 + SEQ_BYTES + 1 + aadLen];
        System.arraycopy(AAD_LABEL, 0, out, 0, AAD_LABEL.length);
        int pos = AAD_LABEL.length;
        out[pos++] = 0;
        writeLongBE(out, pos, seq);
        pos += SEQ_BYTES;
        out[pos++] = 0;
        if (aadLen > 0) System.arraycopy(aad, 0, out, pos, aadLen);
        return out;
    }

    private static void writeLongBE(byte[] out, int offset, long value) {
        for (int i = SEQ_BYTES - 1; i >= 0; i--) {
            out[offset + i] = (byte) value;
            value >>>= 8;
        }
    }

    private static long readLongBE(byte[] in, int offset) {
        long value = 0;
        for (int i = 0; i < SEQ_BYTES; i++) {
            value = (value << 8) | (in[offset + i] & 0xFFL);
        }
        return value;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] sha256(byte[] data) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(data);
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

    // ------------------------------------------------------------------
    // HKDF-SHA256 (RFC 5869) and scrypt (RFC 7914), no external library.
    // Public so tests can pin them to the RFC test vectors and other
    // WALIBRA code can derive labelled subkeys the same way.
    // ------------------------------------------------------------------

    /** HKDF-Extract with SHA-256. A null/empty salt means 32 zero bytes. */
    public static byte[] hkdfExtract(byte[] salt, byte[] ikm)
            throws GeneralSecurityException {
        if (ikm == null) throw new IllegalArgumentException("ikm required");
        byte[] key = (salt == null || salt.length == 0) ? new byte[32] : salt;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(ikm);
    }

    /** HKDF-Expand with SHA-256; {@code length} must be 1..255*32. */
    public static byte[] hkdfExpand(byte[] prk, byte[] info, int length)
            throws GeneralSecurityException {
        if (prk == null || prk.length < 32) {
            throw new IllegalArgumentException("prk must be at least 32 bytes");
        }
        if (length < 1 || length > 255 * 32) {
            throw new IllegalArgumentException("invalid HKDF output length: " + length);
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] out = new byte[length];
        byte[] block = new byte[0];
        int done = 0;
        for (int counter = 1; done < length; counter++) {
            mac.update(block);
            if (info != null) mac.update(info);
            mac.update((byte) counter);
            block = mac.doFinal();
            int take = Math.min(block.length, length - done);
            System.arraycopy(block, 0, out, done, take);
            done += take;
        }
        return out;
    }

    /** Full HKDF-SHA256: extract then expand. */
    public static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length)
            throws GeneralSecurityException {
        byte[] prk = hkdfExtract(salt, ikm);
        try {
            return hkdfExpand(prk, info, length);
        } finally {
            Arrays.fill(prk, (byte) 0);
        }
    }

    /**
     * scrypt (RFC 7914) with PBKDF2-HMAC-SHA256. Memory use is about
     * {@code 128 * r * n} bytes; parameters that would allocate more than
     * 256 MiB are rejected so a hostile caller cannot exhaust the heap.
     */
    public static byte[] scrypt(byte[] password, byte[] salt, int n, int r, int p,
                                int dkLen) throws GeneralSecurityException {
        if (password == null || salt == null) {
            throw new IllegalArgumentException("password and salt required");
        }
        if (n <= 1 || (n & (n - 1)) != 0) {
            throw new IllegalArgumentException("scrypt N must be a power of two > 1");
        }
        if (r < 1 || p < 1 || dkLen < 1) {
            throw new IllegalArgumentException("invalid scrypt parameters");
        }
        long memory = 128L * r * n;
        if (memory > 256L * 1024 * 1024 || (long) p * 128L * r > 64L * 1024 * 1024) {
            throw new IllegalArgumentException("scrypt parameters too large");
        }
        int blockBytes = 128 * r;
        byte[] b = pbkdf2HmacSha256(password, salt, 1, p * blockBytes);
        int[] block = new int[blockBytes / 4];
        int[] xy = new int[blockBytes / 2];
        int[] v = new int[(blockBytes / 4) * n];
        try {
            for (int i = 0; i < p; i++) {
                bytesToInts(b, i * blockBytes, block);
                roMix(block, xy, v, n, r);
                intsToBytes(block, b, i * blockBytes);
            }
            return pbkdf2HmacSha256(password, b, 1, dkLen);
        } finally {
            Arrays.fill(b, (byte) 0);
            Arrays.fill(block, 0);
            Arrays.fill(xy, 0);
            Arrays.fill(v, 0);
        }
    }

    /** PBKDF2-HMAC-SHA256 over raw password bytes (no char re-encoding). */
    public static byte[] pbkdf2HmacSha256(byte[] password, byte[] salt, int iterations,
                                          int dkLen) throws GeneralSecurityException {
        if (password == null || salt == null || iterations < 1 || dkLen < 1) {
            throw new IllegalArgumentException("invalid PBKDF2 parameters");
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        // HMAC with an empty key is defined as a zero-padded key; SecretKeySpec
        // rejects empty keys, so substitute one zero byte (same padded key).
        mac.init(new SecretKeySpec(password.length == 0 ? new byte[1] : password,
                "HmacSHA256"));
        byte[] out = new byte[dkLen];
        byte[] u = new byte[32];
        int done = 0;
        for (int blockIndex = 1; done < dkLen; blockIndex++) {
            mac.update(salt);
            mac.update((byte) (blockIndex >>> 24));
            mac.update((byte) (blockIndex >>> 16));
            mac.update((byte) (blockIndex >>> 8));
            mac.update((byte) blockIndex);
            u = mac.doFinal();
            byte[] t = u.clone();
            for (int i = 1; i < iterations; i++) {
                u = mac.doFinal(u);
                for (int j = 0; j < t.length; j++) t[j] ^= u[j];
            }
            int take = Math.min(t.length, dkLen - done);
            System.arraycopy(t, 0, out, done, take);
            done += take;
            Arrays.fill(t, (byte) 0);
        }
        Arrays.fill(u, (byte) 0);
        return out;
    }

    private static void roMix(int[] block, int[] xy, int[] v, int n, int r) {
        int blockInts = 32 * r;
        int[] x = xy;                    // first half of xy
        int xOff = 0;
        int yOff = blockInts;
        System.arraycopy(block, 0, x, xOff, blockInts);
        for (int i = 0; i < n; i++) {
            System.arraycopy(x, xOff, v, i * blockInts, blockInts);
            blockMix(x, xOff, x, yOff, r);
            // swap x/y roles by copying back (xy halves alternate)
            System.arraycopy(x, yOff, x, xOff, blockInts);
        }
        for (int i = 0; i < n; i++) {
            int j = (int) (integerify(x, xOff, r) & (n - 1));
            for (int k = 0; k < blockInts; k++) x[xOff + k] ^= v[j * blockInts + k];
            blockMix(x, xOff, x, yOff, r);
            System.arraycopy(x, yOff, x, xOff, blockInts);
        }
        System.arraycopy(x, xOff, block, 0, blockInts);
    }

    private static long integerify(int[] block, int offset, int r) {
        int last = offset + (2 * r - 1) * 16;
        return (block[last] & 0xFFFFFFFFL) | ((block[last + 1] & 0xFFFFFFFFL) << 32);
    }

    private static void blockMix(int[] in, int inOff, int[] out, int outOff, int r) {
        int[] x = new int[16];
        System.arraycopy(in, inOff + (2 * r - 1) * 16, x, 0, 16);
        for (int i = 0; i < 2 * r; i++) {
            for (int j = 0; j < 16; j++) x[j] ^= in[inOff + i * 16 + j];
            salsa208(x);
            int destBlock = (i % 2 == 0) ? i / 2 : r + i / 2;
            System.arraycopy(x, 0, out, outOff + destBlock * 16, 16);
        }
        Arrays.fill(x, 0);
    }

    private static void salsa208(int[] x) {
        int x0 = x[0], x1 = x[1], x2 = x[2], x3 = x[3];
        int x4 = x[4], x5 = x[5], x6 = x[6], x7 = x[7];
        int x8 = x[8], x9 = x[9], x10 = x[10], x11 = x[11];
        int x12 = x[12], x13 = x[13], x14 = x[14], x15 = x[15];
        for (int round = 0; round < 8; round += 2) {
            x4 ^= Integer.rotateLeft(x0 + x12, 7);
            x8 ^= Integer.rotateLeft(x4 + x0, 9);
            x12 ^= Integer.rotateLeft(x8 + x4, 13);
            x0 ^= Integer.rotateLeft(x12 + x8, 18);
            x9 ^= Integer.rotateLeft(x5 + x1, 7);
            x13 ^= Integer.rotateLeft(x9 + x5, 9);
            x1 ^= Integer.rotateLeft(x13 + x9, 13);
            x5 ^= Integer.rotateLeft(x1 + x13, 18);
            x14 ^= Integer.rotateLeft(x10 + x6, 7);
            x2 ^= Integer.rotateLeft(x14 + x10, 9);
            x6 ^= Integer.rotateLeft(x2 + x14, 13);
            x10 ^= Integer.rotateLeft(x6 + x2, 18);
            x3 ^= Integer.rotateLeft(x15 + x11, 7);
            x7 ^= Integer.rotateLeft(x3 + x15, 9);
            x11 ^= Integer.rotateLeft(x7 + x3, 13);
            x15 ^= Integer.rotateLeft(x11 + x7, 18);
            x1 ^= Integer.rotateLeft(x0 + x3, 7);
            x2 ^= Integer.rotateLeft(x1 + x0, 9);
            x3 ^= Integer.rotateLeft(x2 + x1, 13);
            x0 ^= Integer.rotateLeft(x3 + x2, 18);
            x6 ^= Integer.rotateLeft(x5 + x4, 7);
            x7 ^= Integer.rotateLeft(x6 + x5, 9);
            x4 ^= Integer.rotateLeft(x7 + x6, 13);
            x5 ^= Integer.rotateLeft(x4 + x7, 18);
            x11 ^= Integer.rotateLeft(x10 + x9, 7);
            x8 ^= Integer.rotateLeft(x11 + x10, 9);
            x9 ^= Integer.rotateLeft(x8 + x11, 13);
            x10 ^= Integer.rotateLeft(x9 + x8, 18);
            x12 ^= Integer.rotateLeft(x15 + x14, 7);
            x13 ^= Integer.rotateLeft(x12 + x15, 9);
            x14 ^= Integer.rotateLeft(x13 + x12, 13);
            x15 ^= Integer.rotateLeft(x14 + x13, 18);
        }
        x[0] = x0 + x[0]; x[1] = x1 + x[1]; x[2] = x2 + x[2]; x[3] = x3 + x[3];
        x[4] = x4 + x[4]; x[5] = x5 + x[5]; x[6] = x6 + x[6]; x[7] = x7 + x[7];
        x[8] = x8 + x[8]; x[9] = x9 + x[9]; x[10] = x10 + x[10]; x[11] = x11 + x[11];
        x[12] = x12 + x[12]; x[13] = x13 + x[13]; x[14] = x14 + x[14]; x[15] = x15 + x[15];
    }

    private static void bytesToInts(byte[] in, int offset, int[] out) {
        for (int i = 0; i < out.length; i++) {
            int p = offset + i * 4;
            out[i] = (in[p] & 0xFF) | ((in[p + 1] & 0xFF) << 8)
                    | ((in[p + 2] & 0xFF) << 16) | ((in[p + 3] & 0xFF) << 24);
        }
    }

    private static void intsToBytes(int[] in, byte[] out, int offset) {
        for (int i = 0; i < in.length; i++) {
            int p = offset + i * 4;
            out[p] = (byte) in[i];
            out[p + 1] = (byte) (in[i] >>> 8);
            out[p + 2] = (byte) (in[i] >>> 16);
            out[p + 3] = (byte) (in[i] >>> 24);
        }
    }
}

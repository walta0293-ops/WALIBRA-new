import com.walibra.local.SecureChannel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Host-side tests for SecureChannel. Run with javac/java on the JVM. */
public class SecureChannelTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    private interface ThrowingRunnable { void run() throws Exception; }

    private static void checkThrows(String name, ThrowingRunnable action) {
        boolean threw = false;
        try {
            action.run();
        } catch (Exception e) {
            threw = true;
        }
        check(name, threw);
    }

    public static void main(String[] args) throws Exception {
        char[] code = "123456".toCharArray();
        byte[] salt = SecureChannel.generateSalt();
        check("salt length is recommended 32", salt.length == SecureChannel.RECOMMENDED_SALT_BYTES
                && salt.length >= SecureChannel.SALT_BYTES);
        check("salts are random", !Arrays.equals(salt, SecureChannel.generateSalt()));

        SecureChannel alice = SecureChannel.initiator(code, salt);
        SecureChannel bob = SecureChannel.responder(code, salt);

        // Arabic diacritized text survives as one connected string.
        String arabic = "{\"type\":\"scene\",\"text\":\"السَّلَامُ عَلَيْكُمْ ١٢٣٪\"}";
        byte[] sealed = alice.encryptText(arabic);
        check("sealed frame hides plaintext",
                !new String(sealed, StandardCharsets.ISO_8859_1).contains("scene"));
        check("arabic text round-trip initiator->responder",
                arabic.equals(bob.decryptText(sealed)));
        check("text round-trip responder->initiator",
                "pong".equals(alice.decryptText(bob.encryptText("pong"))));
        check("empty text round-trip", "".equals(bob.decryptText(alice.encryptText(""))));

        // Raw bytes, including NULs and all byte values.
        byte[] raw = new byte[256];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) i;
        check("binary bytes round-trip", Arrays.equals(raw, bob.decrypt(alice.encrypt(raw))));
        check("empty bytes round-trip", bob.decrypt(alice.encrypt(new byte[0])).length == 0);

        // Random nonce: same plaintext seals differently every time.
        byte[] first = alice.encryptText("same");
        byte[] second = alice.encryptText("same");
        check("nonce differs per frame",
                !Arrays.equals(Arrays.copyOfRange(first, 9, 21),
                        Arrays.copyOfRange(second, 9, 21)));
        check("sequence increments per frame",
                alice.lastSentSequence() >= 2 && second[8] == first[8] + 1);
        check("ciphertext differs per frame", !Arrays.equals(first, second));
        check("both frames still decrypt",
                "same".equals(bob.decryptText(first)) && "same".equals(bob.decryptText(second)));

        // Tampering anywhere is rejected, never returned altered.
        byte[] tamperedCipher = sealed.clone();
        tamperedCipher[tamperedCipher.length - 1] ^= 1;
        checkThrows("tampered tag/ciphertext rejected", () -> bob.decryptText(tamperedCipher));
        byte[] tamperedNonce = sealed.clone();
        tamperedNonce[10] ^= 1;
        checkThrows("tampered nonce rejected", () -> bob.decryptText(tamperedNonce));
        byte[] tamperedSeq = sealed.clone();
        tamperedSeq[8] ^= 1;
        checkThrows("tampered sequence rejected", () -> bob.decryptText(tamperedSeq));
        byte[] oldVersion = sealed.clone();
        oldVersion[0] = 1;
        checkThrows("legacy v1 frame rejected", () -> bob.decryptText(oldVersion));
        byte[] tamperedVersion = sealed.clone();
        tamperedVersion[0] = 3;
        checkThrows("unknown version rejected", () -> bob.decryptText(tamperedVersion));
        checkThrows("truncated frame rejected",
                () -> bob.decryptText(Arrays.copyOf(sealed, sealed.length - 1)));
        checkThrows("empty frame rejected", () -> bob.decryptText(new byte[0]));

        // Directional keys: a frame cannot be reflected to its sender.
        checkThrows("reflected frame rejected", () -> alice.decryptText(sealed));

        // Wrong pairing code and wrong salt both fail authentication.
        SecureChannel wrongCode = SecureChannel.responder("654321".toCharArray(), salt);
        checkThrows("wrong pairing code rejected", () -> wrongCode.decryptText(sealed));
        SecureChannel wrongSalt = SecureChannel.responder(code, SecureChannel.generateSalt());
        checkThrows("wrong salt rejected", () -> wrongSalt.decryptText(sealed));
        wrongCode.close();
        wrongSalt.close();

        // Caller-supplied AAD is bound to the frame.
        byte[] aad = "scene-7".getBytes(StandardCharsets.UTF_8);
        byte[] bound = alice.encrypt("payload".getBytes(StandardCharsets.UTF_8), aad);
        check("AAD round-trip", "payload".equals(
                new String(bob.decrypt(bound, aad), StandardCharsets.UTF_8)));
        byte[] bound2 = alice.encrypt("payload".getBytes(StandardCharsets.UTF_8), aad);
        checkThrows("wrong AAD rejected",
                () -> bob.decrypt(bound2, "scene-8".getBytes(StandardCharsets.UTF_8)));
        check("failed AAD attempt does not burn sequence",
                "payload".equals(new String(bob.decrypt(bound2, aad),
                        StandardCharsets.UTF_8)));
        byte[] bound3 = alice.encrypt("payload".getBytes(StandardCharsets.UTF_8), aad);
        checkThrows("missing AAD rejected", () -> bob.decrypt(bound3));

        // Base64 text form.
        String base64 = alice.encryptTextToBase64(arabic);
        check("base64 round-trip", arabic.equals(bob.decryptTextFromBase64(base64)));
        checkThrows("invalid base64 rejected", () -> bob.decryptTextFromBase64("!!!not-base64!!!"));

        // Stream framing: two sealed frames, then clean EOF.
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        alice.writeSealedFrame(out, arabic);
        alice.writeSealedFrame(out, "{\"type\":\"ping\"}");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bos.toByteArray()));
        check("stream frame 1 round-trip", arabic.equals(bob.readSealedFrame(in)));
        check("stream frame 2 round-trip", "{\"type\":\"ping\"}".equals(bob.readSealedFrame(in)));
        check("stream clean EOF returns null", bob.readSealedFrame(in) == null);

        // Tampered stream frame is an IOException, not altered plaintext.
        ByteArrayOutputStream badBos = new ByteArrayOutputStream();
        DataOutputStream badOut = new DataOutputStream(badBos);
        alice.writeSealedFrame(badOut, "secret");
        byte[] wire = badBos.toByteArray();
        wire[wire.length - 1] ^= 1;
        checkThrows("tampered stream frame rejected", () -> bob.readSealedFrame(
                new DataInputStream(new ByteArrayInputStream(wire))));
        checkThrows("partial stream header rejected", () -> bob.readSealedFrame(
                new DataInputStream(new ByteArrayInputStream(new byte[]{0, 0}))));

        // Argument validation.
        checkThrows("empty pairing code rejected",
                () -> SecureChannel.initiator(new char[0], salt));
        checkThrows("short salt rejected",
                () -> SecureChannel.initiator(code, new byte[8]));
        checkThrows("code shorter than 6 rejected",
                () -> SecureChannel.initiator("12345".toCharArray(), salt));

        // Close wipes keys and blocks further use.
        alice.close();
        bob.close();
        checkThrows("encrypt after close rejected", () -> alice.encryptText("x"));
        checkThrows("decrypt after close rejected", () -> bob.decryptText(sealed));


        // ---- v2: replay / order protection (fresh pair, clean sequences) ----
        SecureChannel carol = SecureChannel.initiator(code, salt);
        SecureChannel dave = SecureChannel.responder(code, salt);
        byte[] f1 = carol.encryptText("one");
        byte[] f2 = carol.encryptText("two");
        byte[] f3 = carol.encryptText("three");
        check("in-order frames decrypt", "one".equals(dave.decryptText(f1)));
        checkThrows("replayed frame rejected", () -> dave.decryptText(f1));
        check("next frame still decrypts", "two".equals(dave.decryptText(f2)));
        byte[] forged = f3.clone();
        forged[forged.length - 1] ^= 1;
        checkThrows("forged frame rejected", () -> dave.decryptText(forged));
        check("forgery does not burn sequence", "three".equals(dave.decryptText(f3)));
        checkThrows("old frame after newer rejected", () -> dave.decryptText(f2));
        // Out-of-order delivery: newer first, older then rejected.
        SecureChannel erin = SecureChannel.initiator(code, salt);
        SecureChannel frank = SecureChannel.responder(code, salt);
        byte[] g1 = erin.encryptText("first");
        byte[] g2 = erin.encryptText("second");
        check("newer frame decrypts first", "second".equals(frank.decryptText(g2)));
        checkThrows("older frame after newer rejected", () -> frank.decryptText(g1));
        carol.close(); dave.close(); erin.close(); frank.close();

        // ---- v2: session context separates keys per connection/peer ----
        byte[] ctxA = "session-A-nonces".getBytes(StandardCharsets.UTF_8);
        byte[] ctxB = "session-B-nonces".getBytes(StandardCharsets.UTF_8);
        SecureChannel a1 = SecureChannel.initiator(code, salt, ctxA);
        SecureChannel b1 = SecureChannel.responder(code, salt, ctxA);
        SecureChannel b2 = SecureChannel.responder(code, salt, ctxB);
        SecureChannel b3 = SecureChannel.responder(code, salt);
        byte[] ctxFrame = a1.encryptText("bound to session A");
        check("same session context decrypts",
                "bound to session A".equals(b1.decryptText(ctxFrame)));
        checkThrows("different session context rejected",
                () -> b2.decryptText(a1.encryptText("x")));
        checkThrows("missing session context rejected",
                () -> b3.decryptText(a1.encryptText("y")));
        a1.close(); b1.close(); b2.close(); b3.close();

        // ---- KDF known-answer tests (RFC 7914 scrypt, RFC 5869 HKDF) ----
        check("scrypt RFC7914 vector 1", hex(SecureChannel.scrypt(
                new byte[0], new byte[0], 16, 1, 1, 64)).equals(
                "77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442"
                + "fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906"));
        check("scrypt RFC7914 vector 2", hex(SecureChannel.scrypt(
                "password".getBytes(StandardCharsets.UTF_8),
                "NaCl".getBytes(StandardCharsets.UTF_8), 1024, 8, 16, 64)).equals(
                "fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b373162"
                + "2eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640"));
        byte[] ikm = new byte[22];
        Arrays.fill(ikm, (byte) 0x0b);
        check("hkdf RFC5869 vector 1", hex(SecureChannel.hkdfSha256(ikm,
                unhex("000102030405060708090a0b0c"), unhex("f0f1f2f3f4f5f6f7f8f9"),
                42)).equals(
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"
                + "34007208d5b887185865"));
        checkThrows("scrypt non-power-of-two N rejected",
                () -> SecureChannel.scrypt(new byte[1], new byte[1], 1000, 8, 1, 32));
        checkThrows("scrypt huge memory rejected",
                () -> SecureChannel.scrypt(new byte[1], new byte[1], 1 << 22, 8, 1, 32));

        // Derivation cost is paid once; cache makes reconnects fast and
        // clearKeyCache forces a fresh derivation that still works.
        SecureChannel.clearKeyCache();
        long t0 = System.nanoTime();
        SecureChannel h1 = SecureChannel.initiator("87654321".toCharArray(), salt);
        long deriveMs = (System.nanoTime() - t0) / 1_000_000;
        long t1 = System.nanoTime();
        SecureChannel h2 = SecureChannel.responder("87654321".toCharArray(), salt);
        long cachedMs = (System.nanoTime() - t1) / 1_000_000;
        System.out.println("scrypt derivation ms=" + deriveMs + " cached ms=" + cachedMs);
        check("8-digit code pair works", "ok".equals(h2.decryptText(h1.encryptText("ok"))));
        check("cached derivation much faster", cachedMs < deriveMs);
        SecureChannel.clearKeyCache();
        SecureChannel h3 = SecureChannel.responder("87654321".toCharArray(), salt);
        check("re-derivation after cache clear works",
                "ok2".equals(h3.decryptText(h1.encryptText("ok2"))));
        h1.close(); h2.close(); h3.close();
        SecureChannel.clearKeyCache();

        System.out.println("ALL " + passed + " TESTS PASSED");
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] unhex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}

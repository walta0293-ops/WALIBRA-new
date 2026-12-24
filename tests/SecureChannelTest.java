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
        check("salt length", salt.length == SecureChannel.SALT_BYTES);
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
                !Arrays.equals(Arrays.copyOfRange(first, 1, 13),
                        Arrays.copyOfRange(second, 1, 13)));
        check("ciphertext differs per frame", !Arrays.equals(first, second));
        check("both frames still decrypt",
                "same".equals(bob.decryptText(first)) && "same".equals(bob.decryptText(second)));

        // Tampering anywhere is rejected, never returned altered.
        byte[] tamperedCipher = sealed.clone();
        tamperedCipher[tamperedCipher.length - 1] ^= 1;
        checkThrows("tampered tag/ciphertext rejected", () -> bob.decryptText(tamperedCipher));
        byte[] tamperedNonce = sealed.clone();
        tamperedNonce[1] ^= 1;
        checkThrows("tampered nonce rejected", () -> bob.decryptText(tamperedNonce));
        byte[] tamperedVersion = sealed.clone();
        tamperedVersion[0] = 2;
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
        checkThrows("wrong AAD rejected",
                () -> bob.decrypt(bound, "scene-8".getBytes(StandardCharsets.UTF_8)));
        checkThrows("missing AAD rejected", () -> bob.decrypt(bound));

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

        // Close wipes keys and blocks further use.
        alice.close();
        bob.close();
        checkThrows("encrypt after close rejected", () -> alice.encryptText("x"));
        checkThrows("decrypt after close rejected", () -> bob.decryptText(sealed));

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

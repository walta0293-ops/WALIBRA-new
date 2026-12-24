import com.walibra.local.QrCodec;
import com.walibra.local.SecureChannel;

import java.util.Arrays;

/** Host-side tests for QrCodec. Run with javac/java on the JVM. */
public class QrCodecTest {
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

    private static boolean[][] copy(boolean[][] m) {
        boolean[][] out = new boolean[m.length][];
        for (int i = 0; i < m.length; i++) out[i] = m[i].clone();
        return out;
    }

    private static boolean[][] rotateClockwise(boolean[][] m) {
        int size = m.length;
        boolean[][] out = new boolean[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) out[x][size - 1 - y] = m[y][x];
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        // ---- Pairing payload text ----
        String payload = QrCodec.encodePairing("192.168.1.5", 8765, "123456");
        check("pairing payload exact format",
                "WALIBRA://192.168.1.5:8765?code=123456".equals(payload));
        QrCodec.PairingInfo info = QrCodec.parsePairing(payload);
        check("parse host", "192.168.1.5".equals(info.host()));
        check("parse port", info.port() == 8765);
        check("parse code", "123456".equals(info.code()));
        check("parse no salt", !info.hasSalt() && info.salt() == null);
        check("toString hides code", !info.toString().contains("123456"));

        byte[] salt = SecureChannel.generateSalt();
        String withSalt = QrCodec.encodePairing("10.0.0.2", 9000, "a+b/c=d", salt);
        QrCodec.PairingInfo salted = QrCodec.parsePairing(withSalt);
        check("salt round-trip", Arrays.equals(salt, salted.salt()));
        check("special code characters round-trip", "a+b/c=d".equals(salted.code()));
        check("scheme is case-insensitive on parse",
                "123456".equals(QrCodec.parsePairing(
                        "walibra://192.168.1.5:8765?code=123456").code()));
        check("hostname accepted",
                "phone.local".equals(QrCodec.parsePairing(
                        QrCodec.encodePairing("phone.local", 80, "x")).host()));
        QrCodec.PairingInfo v6 = QrCodec.parsePairing(
                QrCodec.encodePairing("fe80::1", 8765, "123456"));
        check("ipv6 round-trip", "fe80::1".equals(v6.host()) && v6.port() == 8765);

        checkThrows("wrong scheme rejected",
                () -> QrCodec.parsePairing("WALIBRAX://192.168.1.5:8765?code=1"));
        checkThrows("missing code rejected",
                () -> QrCodec.parsePairing("WALIBRA://192.168.1.5:8765?salt=AAAA"));
        checkThrows("duplicate code rejected", () -> QrCodec.parsePairing(
                "WALIBRA://192.168.1.5:8765?code=1&code=2"));
        checkThrows("unknown parameter rejected", () -> QrCodec.parsePairing(
                "WALIBRA://192.168.1.5:8765?code=1&admin=true"));
        checkThrows("bad port rejected",
                () -> QrCodec.parsePairing("WALIBRA://192.168.1.5:99999?code=1"));
        checkThrows("zero port rejected", () -> QrCodec.encodePairing("192.168.1.5", 0, "1"));
        checkThrows("bad ipv4 rejected", () -> QrCodec.encodePairing("192.168.1.999", 80, "1"));
        checkThrows("empty code rejected", () -> QrCodec.encodePairing("192.168.1.5", 80, ""));
        checkThrows("short salt rejected",
                () -> QrCodec.encodePairing("192.168.1.5", 80, "1", new byte[4]));

        // ---- QR matrix encoding ----
        boolean[][] small = QrCodec.encodeMatrix("HELLO");
        check("short payload is version 1 (21x21)", small.length == 21 && small[0].length == 21);
        check("finder centre dark", small[3][3] && small[3][17] && small[17][3]);
        check("finder ring light", !small[1][3] && small[2][2]);
        check("separator light", !small[7][0] && !small[0][7]);
        check("timing pattern", small[6][8] && !small[6][9] && small[8][6]);
        check("dark module", small[13][8]);
        check("decode small matrix", "HELLO".equals(QrCodec.decodeMatrix(small)));

        boolean[][] pairing = QrCodec.encodePairingMatrix("192.168.1.5", 8765, "123456", salt);
        QrCodec.PairingInfo scanned = QrCodec.decodePairingMatrix(pairing);
        check("pairing QR round-trip host/port/code",
                "192.168.1.5".equals(scanned.host()) && scanned.port() == 8765
                        && "123456".equals(scanned.code()));
        check("pairing QR round-trip salt", Arrays.equals(salt, scanned.salt()));

        // The salt from the QR really keys a SecureChannel both ways.
        SecureChannel alice = SecureChannel.initiator("123456".toCharArray(), salt);
        SecureChannel bob = SecureChannel.responder(
                scanned.code().toCharArray(), scanned.salt());
        check("QR salt keys SecureChannel",
                "مرحبا".equals(bob.decryptText(alice.encryptText("مرحبا"))));
        alice.close();
        bob.close();

        String arabic = "السَّلَامُ عَلَيْكُمْ، لوحة البث الصامت ١٢٣";
        check("arabic QR round-trip",
                arabic.equals(QrCodec.decodeMatrix(QrCodec.encodeMatrix(arabic))));

        // Version growth and capacity limits (level M byte mode).
        char[] filler = new char[QrCodec.MAX_PAYLOAD_BYTES];
        Arrays.fill(filler, 'A');
        String maxPayload = new String(filler);
        boolean[][] biggest = QrCodec.encodeMatrix(maxPayload);
        check("max payload is version 10 (57x57)", biggest.length == 57);
        check("max payload round-trip", maxPayload.equals(QrCodec.decodeMatrix(biggest)));
        checkThrows("oversized payload rejected",
                () -> QrCodec.encodeMatrix(maxPayload + "A"));
        checkThrows("empty payload rejected", () -> QrCodec.encodeMatrix(""));

        // Every version boundary round-trips (byte capacities, level M).
        int[] capacities = {14, 26, 42, 62, 84, 106, 122, 152, 180, 213};
        for (int v = 0; v < capacities.length; v++) {
            char[] chars = new char[capacities[v]];
            Arrays.fill(chars, (char) ('a' + v));
            String text = new String(chars);
            boolean[][] matrix = QrCodec.encodeMatrix(text);
            check("version " + (v + 1) + " size and round-trip",
                    matrix.length == (v + 1) * 4 + 17
                            && text.equals(QrCodec.decodeMatrix(matrix)));
        }

        // Rotations are accepted.
        boolean[][] rotated = pairing;
        for (int i = 1; i <= 3; i++) {
            rotated = rotateClockwise(rotated);
            check("rotation " + (i * 90) + " degrees decodes",
                    QrCodec.decodeMatrix(rotated).startsWith("WALIBRA://192.168.1.5:8765"));
        }

        // Reed-Solomon correction repairs a few flipped data modules,
        // and heavy damage is rejected rather than misread.
        boolean[][] damaged = copy(pairing);
        int size = damaged.length;
        damaged[size - 1][size - 1] = !damaged[size - 1][size - 1];
        damaged[size - 1][size - 2] = !damaged[size - 1][size - 2];
        damaged[size - 2][size - 1] = !damaged[size - 2][size - 1];
        check("few flipped modules corrected",
                QrCodec.decodeMatrix(damaged).startsWith("WALIBRA://"));
        boolean[][] destroyed = copy(pairing);
        for (int y = 9; y < size; y++) {
            for (int x = 9; x < size; x++) destroyed[y][x] = (x + y) % 2 == 0;
        }
        checkThrows("heavy damage rejected", () -> QrCodec.decodeMatrix(destroyed));
        checkThrows("non-QR matrix rejected",
                () -> QrCodec.decodeMatrix(new boolean[21][21]));
        checkThrows("bad matrix size rejected",
                () -> QrCodec.decodeMatrix(new boolean[22][22]));

        // ---- Grayscale / camera-style decoding ----
        int[][] image = QrCodec.renderGrayscale(pairing, 8, 4);
        check("rendered grayscale decodes",
                QrCodec.decodeGrayscale(image).startsWith("WALIBRA://192.168.1.5:8765"));

        // Same code offset on a larger light canvas, smaller scale.
        int[][] smallImage = QrCodec.renderGrayscale(pairing, 3, 4);
        int[][] canvas = new int[smallImage.length + 40][smallImage.length + 60];
        for (int[] row : canvas) Arrays.fill(row, 240);
        for (int y = 0; y < smallImage.length; y++) {
            for (int x = 0; x < smallImage.length; x++) {
                canvas[y + 17][x + 29] = smallImage[y][x] == 0 ? 30 : 240;
            }
        }
        check("offset low-contrast grayscale decodes",
                QrCodec.decodeGrayscale(canvas).startsWith("WALIBRA://192.168.1.5:8765"));

        // Flat luminance array form.
        int dim = image.length;
        int[] flat = new int[dim * dim];
        for (int y = 0; y < dim; y++) System.arraycopy(image[y], 0, flat, y * dim, dim);
        check("flat grayscale decodes",
                QrCodec.decodeGrayscale(flat, dim, dim).startsWith("WALIBRA://"));

        checkThrows("blank image rejected",
                () -> QrCodec.decodeGrayscale(new int[100][100]));
        checkThrows("non-square dark region rejected", () -> {
            int[][] img = new int[50][200];
            for (int[] row : img) Arrays.fill(row, 255);
            for (int y = 10; y < 40; y++) Arrays.fill(img[y], 10, 190, 0);
            QrCodec.decodeGrayscale(img);
        });

        check("ascii rendering has quiet zone",
                QrCodec.toAscii(small, 1).split("\n")[0].trim().isEmpty()
                        && QrCodec.toAscii(small, 1).contains("██"));

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

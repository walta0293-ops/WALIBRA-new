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

    /**
     * Warps a QR matrix (with 4-module quiet zone) onto a canvas whose
     * code corners land on the given quad (TL, TR, BR, BL in pixels),
     * by inverse homography with 2x2 supersampling. darkLevel /
     * lightLevel set contrast; gradient adds a left-to-right lighting
     * ramp; blob draws an unrelated dark rectangle in a corner.
     */
    private static int[][] warp(boolean[][] matrix, int canvasW, int canvasH,
                                double[][] quad, int darkLevel, int lightLevel,
                                int gradient, boolean blob) {
        int size = matrix.length;
        double lo = -4, hi = size + 4; // module coords incl. quiet zone
        double[][] src = {{lo, lo}, {hi, lo}, {hi, hi}, {lo, hi}};
        double[] h = homography(src, quad); // module -> image
        double[] inv = invertHomography(h);
        int[][] img = new int[canvasH][canvasW];
        for (int y = 0; y < canvasH; y++) {
            for (int x = 0; x < canvasW; x++) {
                int sum = 0;
                for (double oy : new double[]{0.25, 0.75}) {
                    for (double ox : new double[]{0.25, 0.75}) {
                        double[] m = applyH(inv, x + ox, y + oy);
                        int mx = (int) Math.floor(m[0]), my = (int) Math.floor(m[1]);
                        boolean dark = mx >= 0 && my >= 0 && mx < size && my < size
                                && matrix[my][mx];
                        sum += dark ? darkLevel : lightLevel;
                    }
                }
                int v = sum / 4 + (gradient * x) / Math.max(1, canvasW);
                img[y][x] = Math.max(0, Math.min(255, v));
            }
        }
        if (blob) {
            for (int y = 8; y < 70; y++) Arrays.fill(img[y], 8, 110, darkLevel);
        }
        return img;
    }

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
            double[] tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp;
            for (int r = 0; r < 8; r++) {
                if (r == col) continue;
                double f = a[r][col] / a[col][col];
                for (int c = col; c < 9; c++) a[r][c] -= f * a[col][c];
            }
        }
        double[] h = new double[8];
        for (int i = 0; i < 8; i++) h[i] = a[i][8] / a[i][i];
        return h;
    }

    private static double[] invertHomography(double[] h) {
        double[][] m = {{h[0], h[1], h[2]}, {h[3], h[4], h[5]}, {h[6], h[7], 1}};
        double det = m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
        double[][] inv = new double[3][3];
        inv[0][0] = (m[1][1] * m[2][2] - m[1][2] * m[2][1]) / det;
        inv[0][1] = (m[0][2] * m[2][1] - m[0][1] * m[2][2]) / det;
        inv[0][2] = (m[0][1] * m[1][2] - m[0][2] * m[1][1]) / det;
        inv[1][0] = (m[1][2] * m[2][0] - m[1][0] * m[2][2]) / det;
        inv[1][1] = (m[0][0] * m[2][2] - m[0][2] * m[2][0]) / det;
        inv[1][2] = (m[0][2] * m[1][0] - m[0][0] * m[1][2]) / det;
        inv[2][0] = (m[1][0] * m[2][1] - m[1][1] * m[2][0]) / det;
        inv[2][1] = (m[0][1] * m[2][0] - m[0][0] * m[2][1]) / det;
        inv[2][2] = (m[0][0] * m[1][1] - m[0][1] * m[1][0]) / det;
        double s = inv[2][2];
        return new double[]{inv[0][0] / s, inv[0][1] / s, inv[0][2] / s,
                inv[1][0] / s, inv[1][1] / s, inv[1][2] / s,
                inv[2][0] / s, inv[2][1] / s};
    }

    private static double[] applyH(double[] h, double x, double y) {
        double w = h[6] * x + h[7] * y + 1;
        return new double[]{(h[0] * x + h[1] * y + h[2]) / w,
                (h[3] * x + h[4] * y + h[5]) / w};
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

        // ---- Full offer payload: sid/exp/epoch + Wi-Fi Direct ----
        long exp = 1_800_000_000_000L;
        String full = QrCodec.encodePairing("192.168.43.1", 47123,
                "ABCDEFGHJKMNPQRSTVWX", salt, "sid-abc_123", exp, 7,
                "DIRECT-WALIBRA-ABC123", "passphrase-1234");
        QrCodec.PairingInfo fullInfo = QrCodec.parsePairing(full);
        check("full payload sid/exp/epoch round-trip",
                "sid-abc_123".equals(fullInfo.sessionId())
                        && fullInfo.expiresAtMs() == exp && fullInfo.epoch() == 7);
        check("full payload wifi round-trip",
                "DIRECT-WALIBRA-ABC123".equals(fullInfo.wifiName())
                        && "passphrase-1234".equals(fullInfo.wifiPassphrase())
                        && fullInfo.hasWifi());
        check("full payload fits QR capacity",
                full.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        <= QrCodec.MAX_PAYLOAD_BYTES);
        check("full payload matrix round-trip",
                "sid-abc_123".equals(QrCodec.decodePairingMatrix(
                        QrCodec.encodePairingMatrix("192.168.43.1", 47123,
                                "ABCDEFGHJKMNPQRSTVWX", salt, "sid-abc_123", exp, 7,
                                "DIRECT-WALIBRA-ABC123", "passphrase-1234")).sessionId()));
        check("unexpired QR accepted", !fullInfo.isExpired(exp - 1000, 0));
        check("expired QR rejected before connecting",
                fullInfo.isExpired(exp + 1000, 0));
        check("clock skew allowance honoured",
                !fullInfo.isExpired(exp + 1000, 120000));
        check("legacy payload without exp treated as expired",
                info.isExpired(0, 120000) && info.sessionId() == null
                        && !info.hasWifi());
        check("toString hides wifi passphrase",
                !fullInfo.toString().contains("passphrase-1234"));
        checkThrows("duplicate sid rejected", () -> QrCodec.parsePairing(
                full + "&sid=other"));
        checkThrows("bad exp rejected", () -> QrCodec.parsePairing(
                "WALIBRA://192.168.1.5:8765?code=1&exp=soon"));
        checkThrows("wifi name without passphrase rejected",
                () -> QrCodec.encodePairing("192.168.1.5", 80, "123456", salt,
                        "sid", exp, 1, "DIRECT-WALIBRA-X", null));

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


        // ---- Perspective / tilted camera images (generated warps) ----
        String pairingText = QrCodec.decodeMatrix(pairing);
        // Strong keystone: top edge short and slanted, bottom wide.
        int[][] keystone = warp(pairing, 640, 640,
                new double[][]{{120, 70}, {500, 150}, {560, 570}, {50, 490}},
                0, 255, 0, false);
        check("perspective keystone decodes",
                pairingText.equals(QrCodec.decodeGrayscale(keystone)));
        // Opposite keystone, low contrast, unrelated dark blob in frame.
        int[][] keystone2 = warp(pairing, 640, 640,
                new double[][]{{60, 130}, {570, 60}, {490, 560}, {140, 570}},
                45, 225, 0, true);
        check("perspective opposite + low contrast + dark blob decodes",
                pairingText.equals(QrCodec.decodeGrayscale(keystone2)));
        // Rotated ~35 degrees in the plane, off-centre.
        int[][] rotatedImg = warp(pairing, 700, 700,
                new double[][]{{300, 60}, {640, 300}, {400, 640}, {60, 400}},
                0, 255, 0, false);
        check("rotated 35 degrees decodes",
                pairingText.equals(QrCodec.decodeGrayscale(rotatedImg)));
        // Upside-down-ish (180 rotation) with perspective.
        int[][] upsideDown = warp(pairing, 640, 640,
                new double[][]{{540, 560}, {90, 500}, {140, 80}, {560, 130}},
                0, 255, 0, false);
        check("upside-down perspective decodes",
                pairingText.equals(QrCodec.decodeGrayscale(upsideDown)));
        // Version 1 (no alignment pattern) under perspective.
        int[][] v1 = warp(small, 520, 520,
                new double[][]{{110, 60}, {430, 120}, {470, 460}, {60, 410}},
                0, 255, 0, false);
        check("version 1 perspective decodes (no alignment pattern)",
                "HELLO".equals(QrCodec.decodeGrayscale(v1)));
        // Small code in a big frame (camera thumbnail scale).
        int[][] smallCode = warp(pairing, 640, 480,
                new double[][]{{230, 90}, {430, 120}, {450, 330}, {210, 300}},
                20, 240, 0, false);
        check("small tilted code in frame decodes",
                pairingText.equals(QrCodec.decodeGrayscale(smallCode)));
        // Uneven lighting gradient across a tilted code.
        int[][] gradientImg = warp(pairing, 640, 640,
                new double[][]{{110, 80}, {520, 140}, {550, 560}, {70, 500}},
                0, 150, 90, false);
        check("tilted code under lighting gradient decodes",
                pairingText.equals(QrCodec.decodeGrayscale(gradientImg)));
        // Salt-and-pepper noise on a tilted code.
        int[][] noisy = warp(pairing, 640, 640,
                new double[][]{{100, 90}, {530, 70}, {560, 540}, {80, 560}},
                0, 255, 0, false);
        java.util.Random rng = new java.util.Random(42);
        for (int i = 0; i < 4000; i++) {
            noisy[rng.nextInt(640)][rng.nextInt(640)] = rng.nextBoolean() ? 0 : 255;
        }
        check("tilted code with noise decodes",
                pairingText.equals(QrCodec.decodeGrayscale(noisy)));

        // Pure noise is rejected cleanly (IllegalArgumentException, not
        // an index error from an out-of-range size hypothesis).
        int[][] noiseOnly = new int[700][700];
        java.util.Random noiseRng = new java.util.Random(1);
        for (int y = 0; y < 700; y++)
            for (int x = 0; x < 700; x++)
                noiseOnly[y][x] = noiseRng.nextBoolean() ? 0 : 255;
        boolean cleanReject = false;
        try {
            QrCodec.decodeGrayscale(noiseOnly);
        } catch (IllegalArgumentException e) {
            cleanReject = true;
        }
        check("noise-only image rejected cleanly", cleanReject);

        check("ascii rendering has quiet zone",
                QrCodec.toAscii(small, 1).split("\n")[0].trim().isEmpty()
                        && QrCodec.toAscii(small, 1).contains("██"));

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

import com.walibra.local.TransferEngine;

import java.util.List;

/** Host-side tests: easy pairing + hang-free 44MB-class transfer rules. */
public class TransferEngineTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    public static void main(String[] args) {
        long mb = 1024L * 1024;

        // Pairing input: simple validation, simple Arabic next step.
        check("code 6 digits ok", TransferEngine.isValidCode("123456"));
        check("code short rejected", !TransferEngine.isValidCode("12345"));
        check("code letters rejected", !TransferEngine.isValidCode("12a456"));
        check("ipv4 ok", TransferEngine.isValidIpv4("192.168.43.1"));
        check("ipv4 octet rejected", !TransferEngine.isValidIpv4("192.168.43.999"));
        check("ipv4 junk rejected", !TransferEngine.isValidIpv4("hello"));
        check("friendly timeout has next step",
                TransferEngine.friendlyError("timeout").contains("حاول من جديد"));
        check("friendly errors are arabic sentences",
                TransferEngine.friendlyError("refused").contains("مرسل")
                        && TransferEngine.friendlyError("noroute").contains("نقطة اتصال"));
        check("backoff quick then capped",
                TransferEngine.backoffMs(0) < TransferEngine.backoffMs(3)
                        && TransferEngine.backoffMs(99) == 8000);

        // Discovery: beacon carries host only, never the pairing code.
        String beacon = TransferEngine.beaconPayload("192.168.43.1", 47123);
        String[] parsed = TransferEngine.parseBeacon(beacon);
        check("beacon round-trip", parsed != null && "192.168.43.1".equals(parsed[0])
                && "47123".equals(parsed[1]));
        check("beacon has no code field", beacon.split(" ").length == 3);
        check("foreign beacon rejected", TransferEngine.parseBeacon("HELLO 1.2.3.4 5") == null);
        check("bad beacon ip rejected", TransferEngine.parseBeacon("WALIBRA1 999.1.1.1 47123") == null);
        List<String> cand = TransferEngine.discoveryCandidates("192.168.43.55", "192.168.1.20");
        check("candidates: last first, hotspot gateway present, self excluded",
                "192.168.1.20".equals(cand.get(0)) && cand.contains("192.168.43.1")
                        && !cand.contains("192.168.43.55"));
        List<String> hosts = TransferEngine.subnetHosts("192.168.43.55");
        check("subnet scan gateway first, self excluded, /24 size",
                "192.168.43.1".equals(hosts.get(0)) && !hosts.contains("192.168.43.55")
                        && hosts.size() == 253);
        check("subnet scan bad ip empty", TransferEngine.subnetHosts("nope").isEmpty());

        // Flow control: the anti-hang core. A 44MB file must never be
        // queued whole; the window pauses the sender until acks arrive.
        check("chunk gentle when unknown", TransferEngine.chunkSizeFor(0) == 128 * 1024);
        check("chunk small on slow link", TransferEngine.chunkSizeFor(100 * 1024) == TransferEngine.MIN_CHUNK);
        check("chunk large on fast link", TransferEngine.chunkSizeFor(8 * mb) == TransferEngine.MAX_CHUNK);
        int chunk = 128 * 1024;
        check("window open at start", !TransferEngine.windowFull(0, 0, chunk));
        check("window full after WINDOW_CHUNKS unacked",
                TransferEngine.windowFull((long) TransferEngine.WINDOW_CHUNKS * chunk, 0, chunk));
        check("window reopens on ack",
                !TransferEngine.windowFull((long) TransferEngine.WINDOW_CHUNKS * chunk, chunk, chunk));
        long queuedWorst = (long) TransferEngine.WINDOW_CHUNKS * TransferEngine.MAX_CHUNK;
        check("worst in-flight far below 44MB", queuedWorst < 2 * mb);

        // Resume: contiguous prefix only, gaps dropped, duplicates trimmed.
        TransferEngine.ResumeTracker t = new TransferEngine.ResumeTracker(1000, 0);
        check("accept first chunk", t.accept(0, 400) == 400 && t.contiguous() == 400);
        check("gap chunk dropped", t.accept(600, 400) == 0 && t.contiguous() == 400);
        check("overlap trimmed", t.accept(300, 300) == 200 && t.contiguous() == 600);
        check("duplicate dropped", t.accept(0, 600) == 0);
        check("complete at total", t.accept(600, 400) == 400 && t.isComplete());
        TransferEngine.ResumeTracker resumed = new TransferEngine.ResumeTracker(44 * mb, 20 * mb);
        check("resume keeps prior bytes", resumed.contiguous() == 20 * mb && !resumed.isComplete());
        check("resume clamps corrupt offset",
                new TransferEngine.ResumeTracker(100, 99999).contiguous() == 100);

        // File identity: same file resumes, changed file does not.
        check("fileId stable", TransferEngine.fileId("media.mp4", 44 * mb, 7)
                .equals(TransferEngine.fileId("media.mp4", 44 * mb, 7)));
        check("fileId changes with size", !TransferEngine.fileId("media.mp4", 44 * mb, 7)
                .equals(TransferEngine.fileId("media.mp4", 43 * mb, 7)));

        // Progress + ETA for the reported 44MB case.
        check("percent half", TransferEngine.percent(22 * mb, 44 * mb) == 50);
        check("percent clamped", TransferEngine.percent(99 * mb, 44 * mb) == 100);
        check("eta slow link", TransferEngine.etaSeconds(0, 44 * mb, 300 * 1024) >= 140);
        check("eta unknown", TransferEngine.etaSeconds(0, 44 * mb, 0) == -1);
        check("progress text arabic with percent",
                TransferEngine.progressText("يرسل الفيديو…", 22 * mb, 44 * mb, mb).contains("50%"));

        // Quality by network: 44MB on a slow hotspot needs a lighter
        // copy; on a fast link it goes as-is.
        TransferEngine.Advice slow = TransferEngine.qualityAdvice(44 * mb, 60, 300 * 1024);
        check("44MB slow link -> lighter copy", slow.needsLighterCopy && slow.targetHeight == 720
                && slow.estSeconds > 60 && slow.arabic.contains("أخف"));
        TransferEngine.Advice slower = TransferEngine.qualityAdvice(44 * mb, 60, 150 * 1024);
        check("very slow link -> 480p", slower.needsLighterCopy && slower.targetHeight == 480);
        TransferEngine.Advice fast = TransferEngine.qualityAdvice(44 * mb, 60, 8 * mb);
        check("44MB fast link -> as-is", !fast.needsLighterCopy && fast.targetHeight == 0);
        TransferEngine.Advice small = TransferEngine.qualityAdvice(3 * mb, 20, 0);
        check("small file unknown link -> as-is", !small.needsLighterCopy);
        TransferEngine.Advice hugeUnknown = TransferEngine.qualityAdvice(44 * mb, 60, 0);
        check("huge file unknown link -> warn lighter", hugeUnknown.needsLighterCopy);

        // Readiness gate: nothing displays before READY.
        check("gate closed while receiving", !TransferEngine.canDisplay(TransferEngine.Stage.RECEIVING));
        check("gate closed while preparing", !TransferEngine.canDisplay(TransferEngine.Stage.PREPARING));
        check("gate open only ready", TransferEngine.canDisplay(TransferEngine.Stage.READY)
                && !TransferEngine.canDisplay(TransferEngine.Stage.FAILED)
                && !TransferEngine.canDisplay(TransferEngine.Stage.EMPTY));
        check("stage arabic ready", TransferEngine.stageArabic(TransferEngine.Stage.READY).contains("جاهز"));

        // Simulation of the reported hang: 44MB, ack lag, cut at ~20MB.
        // In-flight must stay bounded and resume must finish the file
        // without re-sending the first 20MB.
        {
            long total = 44 * mb;
            TransferEngine.ResumeTracker rx = new TransferEngine.ResumeTracker(total, 0);
            long sent = 0, acked = 0, maxInFlight = 0;
            int chunkSz = TransferEngine.chunkSizeFor(300 * 1024);
            boolean cut = false;
            while (!rx.isComplete()) {
                if (!cut && rx.contiguous() >= 20 * mb) {
                    cut = true;
                    sent = rx.contiguous(); // resume handshake reports offset
                    acked = sent;
                }
                if (TransferEngine.windowFull(sent, acked, chunkSz)) {
                    acked = rx.contiguous(); // receiver ack arrives
                    continue;
                }
                int n = (int) Math.min(chunkSz, total - sent);
                int wrote = rx.accept(sent, n);
                if (wrote != n) throw new AssertionError("simulation gap at " + sent);
                sent += n;
                maxInFlight = Math.max(maxInFlight, sent - acked);
                if (sent % (5 * chunkSz) == 0) acked = rx.contiguous();
            }
            check("simulation: cut happened and file completed", cut && rx.isComplete());
            check("simulation: in-flight bounded by window",
                    maxInFlight <= (long) TransferEngine.WINDOW_CHUNKS * chunkSz + chunkSz);
        }


        // ---- stronger pairing codes ----
        check("8-digit code valid", TransferEngine.isValidCode("12345678"));
        check("7-digit code rejected", !TransferEngine.isValidCode("1234567"));
        check("generated code is 8 digits",
                TransferEngine.generatePairingCode().matches("[0-9]{8}"));
        check("generated codes differ",
                !TransferEngine.generatePairingCode()
                        .equals(TransferEngine.generatePairingCode())
                || !TransferEngine.generatePairingCode()
                        .equals(TransferEngine.generatePairingCode()));
        String qrSecret = TransferEngine.generateQrSecret();
        check("qr secret is 20 chars and strong",
                qrSecret.length() == 20 && TransferEngine.isStrongCode(qrSecret));
        check("6-digit code not strong", !TransferEngine.isStrongCode("123456"));
        check("8-digit code strong", TransferEngine.isStrongCode("12345678"));

        // ---- beacon v2: expiry, session id, authentication ----
        long now = 1_700_000_000_000L;
        String b2 = TransferEngine.beaconPayloadV2("192.168.43.1", 47123, "sid-abc", now);
        TransferEngine.Beacon parsed2 = TransferEngine.parseBeaconV2(b2, now + 1000);
        check("beacon v2 round-trip", parsed2 != null
                && "192.168.43.1".equals(parsed2.host) && parsed2.port == 47123
                && "sid-abc".equals(parsed2.sessionId) && !parsed2.authenticated);
        check("expired beacon rejected",
                TransferEngine.parseBeaconV2(b2, now + TransferEngine.BEACON_TTL_MS
                        + TransferEngine.CLOCK_SKEW_MS + 1) == null);
        check("future beacon rejected",
                TransferEngine.parseBeaconV2(b2, now - TransferEngine.CLOCK_SKEW_MS - 1) == null);
        check("v1 beacon not accepted as v2",
                TransferEngine.parseBeaconV2(beacon, now) == null);
        byte[] beaconSecret = new byte[32];
        for (int i = 0; i < beaconSecret.length; i++) beaconSecret[i] = (byte) (i + 1);
        String bAuth = TransferEngine.beaconPayloadAuthenticated(
                "192.168.43.1", 47123, "sid-abc", now, beaconSecret);
        TransferEngine.Beacon parsedAuth =
                TransferEngine.parseBeaconAuthenticated(bAuth, beaconSecret, now + 1000);
        check("authenticated beacon verifies", parsedAuth != null && parsedAuth.authenticated
                && "sid-abc".equals(parsedAuth.sessionId));
        String tamperedBeacon = bAuth.replace("192.168.43.1", "192.168.43.99");
        check("tampered authenticated beacon rejected",
                TransferEngine.parseBeaconAuthenticated(tamperedBeacon, beaconSecret, now) == null);
        byte[] wrongSecret = beaconSecret.clone();
        wrongSecret[0] ^= 1;
        check("wrong-secret beacon rejected",
                TransferEngine.parseBeaconAuthenticated(bAuth, wrongSecret, now) == null);
        check("expired authenticated beacon rejected",
                TransferEngine.parseBeaconAuthenticated(bAuth, beaconSecret,
                        now + TransferEngine.BEACON_TTL_MS
                                + TransferEngine.CLOCK_SKEW_MS + 1) == null);
        check("beacon fits legacy 128-byte receive buffer",
                bAuth.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 128);

        // ---- SHA-256 chunk/file integrity + hash-bound ack ----
        check("sha256 known vector", TransferEngine.sha256Hex(
                "abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)).equals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        byte[] chunkA = new byte[400];
        byte[] chunkB = new byte[400];
        for (int i = 0; i < 400; i++) { chunkA[i] = (byte) i; chunkB[i] = (byte) (255 - i); }
        TransferEngine.VerifiedResumeTracker vt =
                new TransferEngine.VerifiedResumeTracker(800, 0);
        check("verified chunk accepted",
                vt.acceptVerified(0, chunkA, TransferEngine.sha256Hex(chunkA)) == 400
                && vt.contiguous() == 400);
        byte[] corrupt = chunkB.clone();
        corrupt[10] ^= 1;
        check("corrupt chunk rejected whole",
                vt.acceptVerified(400, corrupt, TransferEngine.sha256Hex(chunkB)) == -1
                && vt.contiguous() == 400);
        check("gap chunk dropped even when verified",
                vt.acceptVerified(600, chunkB, TransferEngine.sha256Hex(chunkB)) == 0);
        check("good chunk after corrupt accepted",
                vt.acceptVerified(400, chunkB, TransferEngine.sha256Hex(chunkB)) == 400
                && vt.isComplete());
        TransferEngine.DigestTracker senderDigest = new TransferEngine.DigestTracker();
        senderDigest.update(chunkA, 0, chunkA.length);
        senderDigest.update(chunkB, 0, chunkB.length);
        TransferEngine.Ack ack = vt.ack("file-1");
        check("ack offset and prefix digest match sender",
                ack.offset == 800 && ack.sha256Hex.equals(senderDigest.hex()));
        check("ack valid for sender", ack.isValidFor("file-1", 800, 0, senderDigest.hex()));
        check("ack wrong file rejected",
                !ack.isValidFor("file-2", 800, 0, senderDigest.hex()));
        check("ack beyond sent rejected",
                !ack.isValidFor("file-1", 400, 0, senderDigest.hex()));
        check("ack backwards rejected",
                !ack.isValidFor("file-1", 800, 900, senderDigest.hex()));
        check("ack wrong digest rejected",
                !ack.isValidFor("file-1", 800, 0, TransferEngine.sha256Hex(chunkA)));
        TransferEngine.Ack ackRoundTrip = TransferEngine.Ack.decode(ack.encode());
        check("ack encode/decode round-trip", ackRoundTrip != null
                && ackRoundTrip.offset == 800
                && ackRoundTrip.sha256Hex.equals(ack.sha256Hex));
        check("malformed ack rejected", TransferEngine.Ack.decode("junk") == null
                && TransferEngine.Ack.decode("id|-5|" + ack.sha256Hex) == null
                && TransferEngine.Ack.decode("id|5|xyz") == null);
        check("fileIdV2 binds content hash", TransferEngine.fileIdV2(
                "media.mp4", 800, senderDigest.hex()).contains(senderDigest.hex()));

        // ---- stall detection / deadlines ----
        TransferEngine.StallDetector stall =
                new TransferEngine.StallDetector(TransferEngine.ACK_STALL_TIMEOUT_MS);
        stall.start(0, now);
        check("not stalled at start", !stall.isStalled(now + 1000));
        stall.onProgress(1000, now + 5000);
        check("progress resets stall clock", !stall.isStalled(now + 5000 + 14000));
        stall.onProgress(1000, now + 19000); // same bytes: no reset
        check("repeated ack does not reset stall clock",
                stall.isStalled(now + 5000 + 15001));
        check("stall remaining counts down", stall.remainingMs(now + 5000) == 15000);
        check("deadline helper", TransferEngine.deadlineExceeded(now, 3000, now + 3001)
                && !TransferEngine.deadlineExceeded(now, 3000, now + 3000));
        check("friendly stalled/hash/expired arabic",
                TransferEngine.friendlyError("stalled").contains("توقف")
                && TransferEngine.friendlyError("hash").contains("تالف")
                && TransferEngine.friendlyError("expired").contains("انتهت"));

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

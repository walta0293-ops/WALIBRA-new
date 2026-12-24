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

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}

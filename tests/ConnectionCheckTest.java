import com.walibra.local.ConnectionCheck;
public class ConnectionCheckTest {
    static int n = 0;
    static void ok(boolean c, String m) { n++; if (!c) throw new AssertionError(m); }
    public static void main(String[] a) {
        ConnectionCheck c = new ConnectionCheck();
        String empty = c.report(1000);
        ok(empty.contains("غير مختبر"), "empty honest");
        ok(empty.contains("موضع الخلل"), "diagnosis line");
        c.armLink(1000); c.start(1000, false); c.onConnected(3500);
        ok(c.linkMs == 2500, "link time");
        c.onRtt(40); c.onRtt(80); c.onRtt(-5);
        ok(c.rttCount == 2 && c.rttMaxMs == 80, "rtt");
        c.sampleConnected(5000, false); c.sampleConnected(8000, true);
        ok(c.disconnects == 1 && c.disconnectTotalAt(8000) == 3000, "disconnect");
        c.onVideoSample(10000, 1000, true);
        c.onVideoSample(10500, 1000, true);
        c.onVideoSample(11000, 1000, true);
        c.onVideoSample(11500, 1500, true);
        ok(c.freezeEvents == 1 && c.freezeTotalMs == 1000, "freeze " + c.freezeEvents + "/" + c.freezeTotalMs);
        c.audioSent = 1; c.audioAcked = 1; c.audioHeard = 1;
        c.wifiAwareHere = 0; c.wifiAwarePeer = -1;
        String r = c.report(20000);
        ok(r.contains("٢ زمن الربط: 2500"), "report link");
        ok(r.contains("سُمعت — ناجح"), "report audio");
        ok(r.contains("غير متوفر في هذا الجهاز"), "aware absent honest");
        ok(r.contains("الربط بين الجوالين"), "diagnosis link");
        ConnectionCheck v = new ConnectionCheck();
        v.start(0, true); v.onRtt(30);
        v.peerVideoSamples = 20; v.peerFreezeEvents = 2; v.peerFreezeTotalMs = 4000;
        ok(v.report(30000).contains("الفيديو على المستقبل"), "diagnosis video");
        System.out.println("ConnectionCheckTest OK " + n);
    }
}

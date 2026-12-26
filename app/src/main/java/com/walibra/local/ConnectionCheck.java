package com.walibra.local;

/**
 * وضع فحص الاتصال قبل البث: قياسات حقيقية فقط.
 * كل قيمة لم تُقَس تبقى -1/غير مختبرة في التقرير، ولا تُخترع أرقام.
 * منطق نقي بلا Android ليُختبر على الحاسوب.
 */
public final class ConnectionCheck {
    public long startedAtMs = -1, linkMs = -1;
    public int rttCount = 0; public long rttSumMs = 0, rttMaxMs = -1;
    public int disconnects = 0; public long disconnectTotalMs = 0;
    private long downSinceMs = -1; private boolean wasConnected = false, linkArmed = false;
    public int videoSamples = 0, freezeEvents = 0; public long freezeTotalMs = 0;
    private long lastVideoAtMs = -1; private int lastVideoPos = -1;
    private long freezeEpisodeMs = 0; private boolean freezeCounted = false;
    public int audioSent = 0, audioAcked = 0, audioHeard = -1; // -1 لم يُسأل/لم يجب
    public int wifiAwareHere = -1, wifiAwarePeer = -1; // -1 لم يُفحص، 0 غير متوفر، 1 متوفر
    public int peerVideoSamples = -1, peerFreezeEvents = -1; public long peerFreezeTotalMs = -1;

    public synchronized void armLink(long nowMs) { linkArmed = true; startedAtMs = nowMs; linkMs = -1; }
    public synchronized void start(long nowMs, boolean connectedNow) {
        if (startedAtMs < 0) startedAtMs = nowMs;
        wasConnected = connectedNow; // ما قبل أول ربط ليس انقطاعًا
    }
    public synchronized void onConnected(long nowMs) {
        if (linkArmed && linkMs < 0 && startedAtMs >= 0) linkMs = Math.max(0, nowMs - startedAtMs);
        if (downSinceMs >= 0) { disconnectTotalMs += Math.max(0, nowMs - downSinceMs); downSinceMs = -1; }
        wasConnected = true;
    }
    public synchronized void onDisconnected(long nowMs) {
        if (wasConnected) disconnects++;
        if (downSinceMs < 0) downSinceMs = nowMs;
        wasConnected = false;
    }
    public synchronized void sampleConnected(long nowMs, boolean connectedNow) {
        if (connectedNow && !wasConnected) onConnected(nowMs);
        else if (!connectedNow && wasConnected) onDisconnected(nowMs);
    }
    public synchronized void onRtt(long ms) {
        if (ms < 0) return;
        rttCount++; rttSumMs += ms; rttMaxMs = Math.max(rttMaxMs, ms);
    }
    /** عيّنة موضع فيديو المستقبل؛ التجميد = موضع ثابت أثناء التشغيل. */
    public synchronized void onVideoSample(long nowMs, int posMs, boolean playing) {
        videoSamples++;
        if (playing && lastVideoAtMs >= 0 && posMs == lastVideoPos) {
            long dt = Math.max(0, nowMs - lastVideoAtMs);
            if (dt >= 400) {
                freezeTotalMs += dt; freezeEpisodeMs += dt;
                if (freezeEpisodeMs >= 1000 && !freezeCounted) { freezeEvents++; freezeCounted = true; }
            }
        } else { freezeEpisodeMs = 0; freezeCounted = false; }
        lastVideoAtMs = nowMs; lastVideoPos = posMs;
    }
    public synchronized long disconnectTotalAt(long nowMs) {
        return disconnectTotalMs + (downSinceMs >= 0 ? Math.max(0, nowMs - downSinceMs) : 0);
    }
    private static String aware(int v) {
        return v < 0 ? "غير مختبر" : v == 1 ? "متوفر في هذا الجهاز" : "غير متوفر في هذا الجهاز";
    }
    public synchronized String report(long nowMs) {
        long dur = startedAtMs < 0 ? -1 : Math.max(0, nowMs - startedAtMs);
        StringBuilder s = new StringBuilder();
        s.append("تقرير فحص اتصال WALIBRA قبل البث\n");
        s.append("١ مدة الفحص: ").append(dur < 0 ? "غير مختبرة" : (dur / 1000) + " ثانية").append("\n");
        s.append("٢ زمن الربط: ").append(linkMs < 0
            ? "غير مختبر (ابدأ الفحص قبل الربط لقياسه)"
            : linkMs + " مللي ثانية — " + (linkMs <= 30000 ? "ناجح" : "بطيء")).append("\n");
        s.append("٣ زمن الرد بين الجوالين: ").append(rttCount == 0 ? "غير مختبر"
            : "متوسط " + (rttSumMs / rttCount) + " مللي ثانية، أعلى " + rttMaxMs
              + "، من " + rttCount + " قياسًا — " + (rttMaxMs <= 1000 ? "ناجح" : "ضعيف")).append("\n");
        s.append("٤ الانقطاعات: ").append(disconnects).append("، مجموع مدتها ")
         .append(disconnectTotalAt(nowMs) / 1000).append(" ثانية — ")
         .append(disconnects == 0 ? "ناجح" : "فاشل جزئيًا").append("\n");
        int vSamples = peerVideoSamples >= 0 ? peerVideoSamples : videoSamples;
        int vFreeze = peerFreezeEvents >= 0 ? peerFreezeEvents : freezeEvents;
        long vFreezeMs = peerFreezeTotalMs >= 0 ? peerFreezeTotalMs : freezeTotalMs;
        s.append("٥ تجميد الفيديو على المستقبل: ").append(vSamples == 0
            ? "غير مختبر (شغّل فيديو على المستقبل أثناء الفحص)"
            : vFreeze + " مرة، مجموعها " + (vFreezeMs / 1000) + " ثانية، من "
              + vSamples + " عيّنة — " + (vFreeze == 0 ? "ناجح" : "يوجد تجميد")).append("\n");
        s.append("٦ وصول الصوت: ").append(audioSent == 0 ? "غير مختبر"
            : "أُرسلت نغمة " + audioSent + "، وصل تأكيدها " + audioAcked
              + "، سماعها على المستقبل: " + (audioHeard < 0 ? "غير مؤكد بعد"
              : audioHeard == 1 ? "سُمعت — ناجح" : "لم تُسمع — فاشل")).append("\n");
        s.append("٧ Wi-Fi Aware هنا: ").append(aware(wifiAwareHere))
         .append("، وعلى الجوال الآخر: ").append(aware(wifiAwarePeer)).append("\n");
        String where;
        if (disconnects > 0 || (rttCount > 0 && rttMaxMs > 1000)) where = "الربط بين الجوالين";
        else if (vSamples > 0 && vFreeze > 0) where = "الفيديو على المستقبل";
        else if (audioSent > 0 && audioHeard == 0) where = "الصوت على المستقبل";
        else if (rttCount == 0 && vSamples == 0 && audioSent == 0) where = "غير محدد — لم يكتمل الفحص";
        else where = "لا خلل ظاهر في ما قِيس";
        s.append("٨ موضع الخلل: ").append(where).append("\n");
        s.append("٩ ما لم يُقَس يُذكر كما هو أعلاه، ولا أرقام تقديرية في هذا التقرير.");
        return s.toString();
    }
}

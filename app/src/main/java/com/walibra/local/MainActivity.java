package com.walibra.local;

import android.app.*;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.speech.tts.*;
import java.text.SimpleDateFormat;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.security.SecureRandom;

/**
 * WALIBRA 2.0 — silent TikTok stage, two phones or one, fully local.
 * Sender controls, receiver shows only the approved scene (atomic,
 * versioned). No internet service is contacted; sockets are LAN/hotspot.
 */
public class MainActivity extends Activity {
    static final int PORT = 47123;
    static final int STAGE_W = 1080, STAGE_H = 1920;
    static final int NAVY = 0xFF0B1F3A, SKY = 0xFF38BDF8, GOLD = 0xFFF5C542;
    static final String[] FONT_FILES = {"Alexandria.ttf", "Almarai-Regular.ttf", "Amiri-Bold.ttf", "Amiri-Regular.ttf", "AmiriQuran.ttf", "ArefRuqaa-Regular.ttf", "BalooBhaijaan2.ttf", "Blaka-Regular.ttf", "Cairo.ttf", "Changa.ttf", "DejaVuSans.ttf", "DejaVuSansMono.ttf", "ElMessiri.ttf", "FreeMono.ttf", "FreeSerif.ttf", "Gulzar-Regular.ttf", "Harmattan-Regular.ttf", "IBMPlexSansArabic-Regular.ttf", "Jomhuria-Regular.ttf", "Katibeh-Regular.ttf", "Kufam.ttf", "Lalezar-Regular.ttf", "Lateef-Regular.ttf", "Lemonada.ttf", "Mada.ttf", "Marhey.ttf", "MarkaziText.ttf", "Mirza-Regular.ttf", "NotoKufiArabic.ttf", "NotoNaskhArabic.ttf", "NotoNastaliqUrdu.ttf", "NotoSansArabic.ttf", "Rakkas-Regular.ttf", "ReemKufi.ttf", "ReemKufiFun.ttf", "Rubik.ttf", "ScheherazadeNew.ttf", "Tajawal-Regular.ttf", "Vibes-Regular.ttf"};
    final Map<String,Typeface> fontCache = new HashMap<>();
    QuizEngine quizEngine = new QuizEngine();
    final List<String> undoStack = new ArrayList<>(), redoStack = new ArrayList<>();
    final List<String> phrases = new ArrayList<>(Arrays.asList("أهلًا وسهلًا بكم","شكرًا لدعمكم","اكتبوا إجاباتكم في التعليقات","نعود بعد لحظات","إلى اللقاء في بث قادم"));
    final List<String> msgLog = new ArrayList<>(), questionQueue = new ArrayList<>();
    boolean safeZones=false, locked=false, gridOn=false, pointerMode=false, oneHand=false;
    float ttsRate=1f, ttsPitch=1f; boolean duckMusic=true, speaking=false;
    volatile float soundLevel=0f; volatile long soundLevelUntil=0;
    String receiverStatus="لم تصل حالة المستقبل بعد", lastRtt="—";
    long pingSentAt=0, quizDeadline=0, playlistNextAt=0, lastStatusSent=0;
    final List<String> playlist=new ArrayList<>(); int playlistIdx=0, playlistAutoSec=0;
    JSONObject formatClip=null; String groupName="";
    MiniPython.CancellationToken pyToken; MiniPython.StepSession pyStep;
    EditText pyInputs, miscInput; MediaPlayer ambient; String assetMusic="";
    boolean undoing=false; String lastSnapshot=""; int voiceIdx=0;
    final List<String> captionLines=new ArrayList<>(); long captionStartAt=0;
    Typeface fontFor(String font) {
        if (font==null) return Typeface.DEFAULT;
        if (font.endsWith(".ttf")) {
            Typeface t=fontCache.get(font);
            if(t==null){ try{t=Typeface.createFromAsset(getAssets(),"fonts/"+font);}catch(Exception e){t=Typeface.DEFAULT;} fontCache.put(font,t); }
            return t;
        }
        return "serif".equals(font)?Typeface.SERIF:"mono".equals(font)?Typeface.MONOSPACE:"custom".equals(font)&&StageView.customFont!=null?StageView.customFont:Typeface.DEFAULT;
    }

    enum Role { NONE, SENDER, RECEIVER, SINGLE }
    Role role = Role.NONE;

    JSONObject scene = defaultScene();
    long sceneVersion = 0;
    long sceneStartMs = System.currentTimeMillis();
    int selected = 0;
    boolean drawMode = false;
    String perfMode = "متوازن";
    String soundPath = "د — بث صامت بصري كامل";

    ServerSocket server; Socket socket;
    DataInputStream in; DataOutputStream out;
    final Object writeLock = new Object();
    volatile boolean connected = false, approved = false;
    String pairingCode = "", sessionToken = "", receiverIp = "";
    SecureChannel secure; byte[] pairingSalt;
    long lastPongMs = 0;
    ExecutorService io = Executors.newCachedThreadPool();
    // Single writer: frames (scene/file chunks) must keep submission order.
    ExecutorService writer = Executors.newSingleThreadExecutor();
    volatile boolean destroyed = false;
    int failedPairings = 0; volatile boolean stopReconnect = false;
    boolean pairingDialogOpen = false;
    long receivedFileBytes = 0; boolean receivingFile = false;
    int lastVideoSeek = -1; String lastVideoPath = "";
    // Easy connect + hang-free transfer (see TransferEngine): discovery
    // beacon/listener, ack-window flow control, resume, readiness gate.
    volatile boolean beaconOn = false, discoveryOn = false, reconnectLoopOn = false;
    DatagramSocket beaconSocket, discoverySocket;
    WifiManager.MulticastLock multicastLock;
    TextView discoverStatus, progressLabel; ProgressBar progressBar; Button retryBtn;
    volatile TransferEngine.Stage videoStage = TransferEngine.Stage.EMPTY;
    volatile boolean videoPrepared = false;
    final Object ackLock = new Object();
    volatile long ackedBytes = 0, resumeOffset = -1, linkBps = 0;
    volatile boolean sendingFile = false, cancelSend = false;
    File pendingSendFile; String pendingSendName = "";
    TransferEngine.ResumeTracker recvTracker; String recvFileId = "";
    long recvTotal = 0, lastAckSentMs = 0, lastAckMs = 0, lastAckBytes = 0;
    RandomAccessFile recvRaf; boolean recvLegacy = false;
    Handler ui = new Handler(Looper.getMainLooper());

    FrameLayout root; LinearLayout panel; StageView stage; VideoView videoView;
    TextView status; EditText textInput, codeInput, ipInput, quizQ, quizOpts, pyInput, assistInput;
    SeekBar seekX, seekY, seekW, seekH, seekSize;
    Button floatBtn;
    TextToSpeech tts; MediaPlayer music;
    File videoFile; String pendingVideoName = "";
    WifiDirect wifi; boolean wifiWanted = false;
    VideoCompressor.Handle compressHandle;
    final List<String> assistQueue = new ArrayList<>();
    int quizTimerSec = 0; boolean quizTimerRun = false;

    static JSONObject defaultScene() {
        try {
            JSONObject s = new JSONObject();
            s.put("bg", NAVY); s.put("break", false); s.put("emergency", false);
            JSONArray r = new JSONArray();
            r.put(region("text", 60, 140, 960, 420, "مرحبًا بكم في بثّنا الصامت", 92));
            r.put(region("text", 60, 1500, 960, 260, "اكتبوا في التعليقات", 64));
            s.put("regions", r);
            JSONObject q = new JSONObject();
            q.put("idx", 0); q.put("revealed", false); q.put("hintShown", false);
            q.put("timer", 30); q.put("team1", 0); q.put("team2", 0);
            JSONArray qs = new JSONArray();
            JSONObject q1 = new JSONObject();
            q1.put("q", "ما عاصمة اليمن؟"); q1.put("opts", new JSONArray(Arrays.asList("صنعاء", "عدن", "تعز", "الحديدة")));
            q1.put("correct", 0); q1.put("hint", "مدينة جبلية قديمة"); q1.put("points", 10);
            qs.put(q1); q.put("questions", qs); s.put("quiz", q);
            JSONObject v = new JSONObject();
            v.put("name", ""); v.put("playing", false); v.put("pos", 0);
            v.put("speed", 1.0); v.put("muted", false); v.put("loop", false);
            s.put("video", v);
            s.put("bgImg", ""); s.put("bgAnim", "none"); s.put("lock", false);
            s.put("pollYes", 0); s.put("pollNo", 0); s.put("scoreA", 0); s.put("scoreB", 0);
            s.put("countdownEnd", 0); s.put("liveStart", 0); s.put("caption", "");
            s.put("speakText", ""); s.put("speakFrom", 0); s.put("speakTo", 0);
            s.put("transition", "fade"); s.put("transitionAt", 0);
            JSONObject ptr = new JSONObject(); ptr.put("x", 540); ptr.put("y", 960); ptr.put("visible", false);
            s.put("pointer", ptr);
            return s;
        } catch (Exception e) { return new JSONObject(); }
    }
    static JSONObject region(String type, int x, int y, int w, int h, String text, int size) throws Exception {
        JSONObject r = new JSONObject();
        r.put("id", UUID.randomUUID().toString().substring(0, 8));
        r.put("type", type); r.put("x", x); r.put("y", y); r.put("w", w); r.put("h", h);
        r.put("z", 0); r.put("visible", true); r.put("text", text); r.put("size", size);
        r.put("color", 0xFFFFFFFF); r.put("bg", 0); r.put("shape", "round");
        r.put("start", 0); r.put("end", 0); r.put("repeat", 0); r.put("font", "sans");
        r.put("expr", "سعيد"); r.put("img", ""); r.put("strokes", new JSONArray());
        r.put("anim", "none"); r.put("animAt", 0); r.put("frame", "none");
        r.put("locked", false); r.put("group", ""); r.put("flip", false);
        r.put("back", ""); r.put("data", ""); r.put("gallery", new JSONArray());
        r.put("drawColor", 0xFFF5C542); r.put("drawWidth", 10);
        return r;
    }
    JSONArray regions() { try { return scene.getJSONArray("regions"); } catch (Exception e) { return new JSONArray(); } }
    JSONObject sel() {
        JSONArray r = regions();
        if (r.length() == 0) return null;
        selected = Math.max(0, Math.min(selected, r.length() - 1));
        return r.optJSONObject(selected);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tts = new TextToSpeech(this, s -> { if (s == TextToSpeech.SUCCESS) tts.setLanguage(new Locale("ar")); });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            public void onStart(String id) { speaking = true; if (duckMusic && music != null) try { music.setVolume(0.15f, 0.15f); } catch (Exception e) {} refresh(); }
            public void onDone(String id) { speaking = false; if (music != null) try { music.setVolume(1f, 1f); } catch (Exception e) {} refresh(); }
            public void onError(String id) { speaking = false; refresh(); }
            public void onRangeStart(String id, int start, int end, int frame) {
                try { scene.put("speakFrom", start); scene.put("speakTo", end); } catch (Exception e) {}
                refresh();
            }
        });
        applyCapabilityProfile();
        showHome();
        ui.postDelayed(this::tick, 500);
    }

    void showHome() {
        role = Role.NONE;
        ScrollView sv = new ScrollView(this);
        LinearLayout l = col(); l.setPadding(48, 64, 48, 48); l.setBackgroundColor(Color.WHITE);
        l.addView(title("WALIBRA", 44, NAVY));
        l.addView(label("لوحة البث الصامت — دون وجه ودون صوتك الحقيقي، ودون نت بين الجهازين.", 18));
        l.addView(label("١ اختر دور هذا الجهاز  ٢ اقترن بالرمز  ٣ اختر قالبًا وابث", 16));
        l.addView(bigBtn("جهاز مرسل — التحكم والكتابة", v -> startSender()));
        l.addView(bigBtn("جهاز مستقبل — العرض النظيف للبث", v -> startReceiver()));
        l.addView(bigBtn("جهاز واحد — مسرح وجدولة وتحكم عائم", v -> startSingle()));
        l.addView(bigBtn("افحص صوت بثك — مسارات أ–د وسجل توافق", v -> showSoundCheck()));
        l.addView(bigBtn("المكتبة المدمجة داخل التطبيق (دون نت)", v -> showLibraryInfo()));
        l.addView(label("تنبيه صادق: وصول الصوت الداخلي إلى جمهور تيك توك لا يُدّعى قبل إثباته على جهازك في «فحص الصوت».", 14));
        sv.addView(l); setContentView(sv);
    }

    void buildStageUi(boolean withPanel) {
        root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        stage = new StageView(this);
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        videoView = new VideoView(this); videoView.setVisibility(View.GONE);
        root.addView(videoView, new FrameLayout.LayoutParams(10, 10));
        status = new TextView(this); status.setTextColor(Color.WHITE);
        status.setBackgroundColor(0xAA0B1F3A); status.setPadding(20, 10, 20, 10); status.setTextSize(15);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.addView(status, sp);
        // Transfer progress + clear retry, visible only when needed.
        LinearLayout prog = col(); prog.setBackgroundColor(0xCC0B1F3A); prog.setPadding(24, 16, 24, 16);
        progressLabel = new TextView(this); progressLabel.setTextColor(Color.WHITE); progressLabel.setTextSize(16);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        retryBtn = bigBtn("حاول من جديد", v -> retryConnect());
        prog.addView(progressLabel); prog.addView(progressBar); prog.addView(retryBtn);
        prog.setVisibility(View.GONE); prog.setTag("walibraProgress");
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pp.setMargins(24, 24, 24, 140);
        root.addView(prog, pp);
        if (withPanel) {
            ScrollView sv = new ScrollView(this);
            panel = col(); panel.setBackgroundColor(0xF2FFFFFF); panel.setPadding(28, 28, 28, 28);
            sv.addView(panel);
            root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            floatBtn = bigBtn("إظهار / إخفاء التحكم", v -> sv.setVisibility(sv.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            fp.bottomMargin = 150;
            root.addView(floatBtn, fp);
            LinearLayout quick = row();
            quick.setBackgroundColor(0xCC0B1F3A);
            quick.addView(btn("ترحيب", v -> speakMode("أهلًا وسهلًا بكم في بثّنا الصامت", true, false)));
            quick.addView(btn("شكر", v -> speakMode("شكرًا لدعمكم وتفاعلكم", true, false)));
            quick.addView(btn("استراحة", v -> { putScene("break", !scene.optBoolean("break")); pushScene(); }));
            quick.addView(btn("ختام", v -> speakMode("إلى اللقاء في بث قادم بإذن الله", true, false)));
            quick.addView(btn("طوارئ", v -> { putScene("emergency", !scene.optBoolean("emergency")); pushScene(); }));
            FrameLayout.LayoutParams qp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            root.addView(quick, qp);
            buildPanel();
        } else {
            stage.setOnClickListener(v -> { if (!scene.optBoolean("lock"))
                status.setVisibility(status.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); });
            stage.setOnLongClickListener(v -> {
                if (scene.optBoolean("lock")) {
                    try { scene.put("lock", false); } catch (Exception e) {}
                    toast("فُتح قفل المستقبل بضغط مطوّل");
                    refresh();
                }
                return true;
            });
        }
        setContentView(root);
        refresh();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (role == Role.SENDER || role == Role.SINGLE) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_SPACE: pushScene(); return true;
                case KeyEvent.KEYCODE_B: putScene("break", !scene.optBoolean("break")); pushScene(); return true;
                case KeyEvent.KEYCODE_E: putScene("emergency", !scene.optBoolean("emergency")); pushScene(); return true;
                case KeyEvent.KEYCODE_N: playlistNext(); return true;
                case KeyEvent.KEYCODE_Q: quizCmd("next"); return true;
                case KeyEvent.KEYCODE_R: quizCmd("reveal"); return true;
                case KeyEvent.KEYCODE_S: speak(textInput == null ? "" : textInput.getText().toString()); return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- small UI helpers ----------
    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }
    TextView title(String t, int sp, int c) { TextView v = new TextView(this); v.setText(t); v.setTextSize(sp); v.setTextColor(c); v.setGravity(Gravity.CENTER); return v; }
    TextView label(String t, int sp) { TextView v = new TextView(this); v.setText(t); v.setTextSize(sp); v.setTextColor(0xFF222222); v.setPadding(8, 12, 8, 8); return v; }
    TextView head(String t) { TextView v = label(t, 20); v.setTextColor(NAVY); v.setTypeface(Typeface.DEFAULT_BOLD); return v; }
    Button bigBtn(String t, View.OnClickListener c) {
        Button b = new Button(this); b.setText(t); b.setTextSize(17); b.setAllCaps(false);
        b.setMinHeight(120); b.setOnClickListener(c);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(8, 8, 8, 8); b.setLayoutParams(p);
        return b;
    }
    Button btn(String t, View.OnClickListener c) {
        Button b = new Button(this); b.setText(t); b.setTextSize(15); b.setAllCaps(false); b.setOnClickListener(c);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); p.setMargins(4, 4, 4, 4); b.setLayoutParams(p);
        return b;
    }
    EditText input(String hint, String val) {
        EditText e = new EditText(this); e.setHint(hint); e.setText(val); e.setTextSize(16);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(8, 6, 8, 6); e.setLayoutParams(p);
        return e;
    }
    void toast(String t) { ui.post(() -> Toast.makeText(this, t, Toast.LENGTH_LONG).show()); }
    void setStatus(String t) { ui.post(() -> { if (status != null) status.setText(t); }); }
    void showProgress(String verb, long done, long total, boolean showRetry) {
        ui.post(() -> {
            if (root == null || progressBar == null) return;
            View prog = root.findViewWithTag("walibraProgress");
            if (prog != null) prog.setVisibility(View.VISIBLE);
            progressBar.setProgress(TransferEngine.percent(done, total));
            progressLabel.setText(TransferEngine.progressText(verb, done, total, linkBps));
            if (retryBtn != null) retryBtn.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        });
    }
    void showRetry(String message) {
        setStatus(message);
        ui.post(() -> {
            if (root == null || progressBar == null) return;
            View prog = root.findViewWithTag("walibraProgress");
            if (prog != null) prog.setVisibility(View.VISIBLE);
            progressLabel.setText(message);
            if (retryBtn != null) retryBtn.setVisibility(View.VISIBLE);
        });
    }
    void hideProgress() {
        ui.post(() -> {
            if (root == null) return;
            View prog = root.findViewWithTag("walibraProgress");
            if (prog != null) prog.setVisibility(View.GONE);
        });
    }
    /** Clear manual retry: receiver restarts its loop, sender re-sends/resumes. */
    void retryConnect() {
        hideProgress();
        if (role == Role.RECEIVER) {
            if (stopReconnect) { startReceiver(); return; } // rejected: fix the code first
            stopReconnect = false;
            try { if (socket != null) socket.close(); } catch (Exception e) {}
            if (!reconnectLoopOn) connectReceiver();
            else setStatus("نحاول من جديد الآن…");
        } else if (role == Role.SENDER && pendingSendFile != null && !sendingFile) {
            io.execute(() -> sendFile(pendingSendFile, pendingSendName));
        }
    }

    // ---------- sender panel ----------
    void buildPanel() {
        panel.removeAllViews();
        panel.addView(head(role == Role.SINGLE ? "وضع الجهاز الواحد" : "لوحة المرسل"));
        if (role == Role.SENDER) { panel.addView(qrView()); panel.addView(label("امسح QR بالمستقبل — يحمل العنوان والرمز وملح التشفير. الاتصال مشفّر AES-GCM.",14)); }
        if (role == Role.SENDER) panel.addView(label("الاتصال في ٣ خطوات:\n١ صِل الجهازين بنقطة اتصال واحدة أو الواي فاي نفسه (دون نت).\n٢ على المستقبل: سيجد هذا الجهاز وحده تلقائيًا، ثم أدخل الرمز: " + pairingCode + "\n٣ وافق هنا عند ظهور رقم التحقق.\nعنوان هذا الجهاز (احتياط يدوي فقط): " + localIp(), 16));
        if (role == Role.SENDER) {
            LinearLayout rw = row();
            rw.addView(btn("Wi-Fi Direct: إنشاء مجموعة", v -> wifiDirectSender()));
            rw.addView(btn("قطع Wi-Fi Direct", v -> wifiDirectOff()));
            panel.addView(rw);
            panel.addView(label("بديل دون نقطة اتصال: أنشئ مجموعة Wi-Fi Direct هنا، وعلى المستقبل اضغط «Wi-Fi Direct: ابحث عن المرسل» واختر هذا الجهاز، ثم أدخل الرمز كالمعتاد.", 13));
        }
        LinearLayout r1 = row();
        r1.addView(btn("عرض الآن", v -> pushScene()));
        r1.addView(btn("استراحة آمنة", v -> { putScene("break", !scene.optBoolean("break")); pushScene(); }));
        r1.addView(btn("إخفاء فوري", v -> { putScene("emergency", !scene.optBoolean("emergency")); pushScene(); }));
        panel.addView(r1);

        panel.addView(head("القوالب الجاهزة"));
        LinearLayout rt = row();
        rt.addView(btn("فقرة أسئلة", v -> applyTemplate("quiz")));
        rt.addView(btn("خواطر وحكم", v -> applyTemplate("thoughts")));
        rt.addView(btn("شريط أخبار", v -> applyTemplate("news")));
        panel.addView(rt);
        LinearLayout rt2 = row();
        rt2.addView(btn("عدّاد ونتائج", v -> applyTemplate("counter")));
        rt2.addView(btn("عرض صور", v -> applyTemplate("photos")));
        rt2.addView(btn("شاشة استراحة", v -> applyTemplate("break")));
        panel.addView(rt2);

        panel.addView(head("المناطق الحرة — مسرح 1080×1920"));
        LinearLayout ra = row();
        ra.addView(btn("+ نص", v -> addRegion("text")));
        ra.addView(btn("+ شكل", v -> addRegion("shape")));
        ra.addView(btn("+ شخصية", v -> addRegion("character")));
        ra.addView(btn("+ رسم", v -> addRegion("draw"))); ra.addView(btn("+ فيديو حر", v -> addRegion("video"))); ra.addView(btn("+ ساعة", v -> addRegion("clock")));
        panel.addView(ra);
        LinearLayout ra2 = row();
        ra2.addView(btn("السابقة", v -> { selected--; syncPanel(); }));
        ra2.addView(btn("التالية", v -> { selected++; syncPanel(); }));
        ra2.addView(btn("إظهار/إخفاء", v -> { JSONObject s = sel(); if (s != null) try { s.put("visible", !s.optBoolean("visible", true)); } catch (Exception e) {} refresh(); }));
        ra2.addView(btn("حذف", v -> deleteRegion()));
        panel.addView(ra2);
        LinearLayout ra3 = row();
        ra3.addView(btn("طبقة أعلى", v -> bumpZ(1)));
        ra3.addView(btn("طبقة أسفل", v -> bumpZ(-1)));
        ra3.addView(btn("صورة للمنطقة", v -> pickFile(1)));
        ra3.addView(btn("لون/خلفية", v -> cycleColors()));
        panel.addView(ra3);
        textInput = input("نص المنطقة المختارة (عربي متصل)", "");
        panel.addView(textInput);
        LinearLayout ra4 = row();
        ra4.addView(btn("تطبيق النص", v -> { JSONObject s = sel(); if (s != null) try { s.put("text", textInput.getText().toString()); } catch (Exception e) {} refresh(); }));
        ra4.addView(btn("الخط التالي من 39", v -> cycleFont())); ra4.addView(btn("اختر خطًا", v -> showFonts()));
        ra4.addView(btn("رسم باللمس", v -> { drawMode = !drawMode; toast(drawMode ? "ارسم على المعاينة بعد إخفاء التحكم" : "توقف الرسم"); }));
        panel.addView(ra4);
        seekX = seek(panel, "الموضع الأفقي", STAGE_W, v -> setSel("x", v));
        seekY = seek(panel, "الموضع العمودي", STAGE_H, v -> setSel("y", v));
        seekW = seek(panel, "العرض", STAGE_W, v -> setSel("w", Math.max(40, v)));
        seekH = seek(panel, "الارتفاع", STAGE_H, v -> setSel("h", Math.max(40, v)));
        seekSize = seek(panel, "حجم الخط", 220, v -> setSel("size", Math.max(14, v)));
        panel.addView(label("الخط الزمني للمنطقة (ثوانٍ): ظهور، اختفاء (0=دائم)، تكرار كل (0=بلا)", 14));
        LinearLayout rtl = row();
        EditText tStart = input("ظهور", "0"), tEnd = input("اختفاء", "0"), tRep = input("تكرار", "0");
        tStart.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        tEnd.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        tRep.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        rtl.addView(tStart); rtl.addView(tEnd); rtl.addView(tRep);
        rtl.addView(btn("جدولة", v -> {
            JSONObject s = sel(); if (s == null) return;
            try { s.put("start", num(tStart)); s.put("end", num(tEnd)); s.put("repeat", num(tRep)); } catch (Exception e) {}
            sceneStartMs = System.currentTimeMillis(); refresh(); toast("جُدولت المنطقة");
        }));
        panel.addView(rtl);

        panel.addView(head("الفيديو — مشاركة وتحكم كامل"));
        LinearLayout rv = row();
        rv.addView(btn("اختيار فيديو وإرساله", v -> pickFile(2)));
        rv.addView(btn("تشغيل/إيقاف", v -> videoCmd("toggle")));
        rv.addView(btn("إعادة", v -> videoCmd("restart")));
        panel.addView(rv);
        LinearLayout rv2 = row();
        rv2.addView(btn("+10 ثوانٍ", v -> videoCmd("fwd")));
        rv2.addView(btn("-10 ثوانٍ", v -> videoCmd("back")));
        rv2.addView(btn("سرعة", v -> videoCmd("speed")));
        rv2.addView(btn("كتم/تكرار", v -> videoCmd("muteLoop")));
        panel.addView(rv2);
        LinearLayout rv3 = row();
        rv3.addView(btn("إعادة إرسال الفيديو (يستأنف)", v -> retryConnect()));
        rv3.addView(btn("ضغط الفيديو قبل الإرسال", v -> compressVideoUi()));
        rv3.addView(btn("إيقاف الإرسال", v -> { cancelSend = true; toast("سيتوقف الإرسال، وما وصل يبقى للاستئناف"); }));
        panel.addView(rv3);
        panel.addView(label("الفيديو الكبير لا يعلّق: يُرسل بأجزاء صغيرة مع تأكيد وصول، وشريط تقدم، واستئناف من حيث توقف عند أي قطع، ولا يظهر على المستقبل قبل تجهيزه كاملًا.", 13));

        panel.addView(head("فقرة الأسئلة"));
        quizQ = input("سؤال جديد", ""); panel.addView(quizQ);
        quizOpts = input("الخيارات مفصولة بـ | والأول هو الصحيح", ""); panel.addView(quizOpts);
        LinearLayout rq = row();
        rq.addView(btn("أضف سؤالًا", v -> addQuestion()));
        rq.addView(btn("سؤال تالٍ", v -> quizCmd("next")));
        rq.addView(btn("ابدأ العدّاد", v -> quizCmd("timer")));
        panel.addView(rq);
        LinearLayout rq2 = row();
        rq2.addView(btn("أظهر التلميح", v -> quizCmd("hint")));
        rq2.addView(btn("اكشف الإجابة", v -> quizCmd("reveal")));
        rq2.addView(btn("نقاط فريق ١", v -> quizCmd("p1")));
        rq2.addView(btn("نقاط فريق ٢", v -> quizCmd("p2")));
        panel.addView(rq2);

        panel.addView(head("الصوت دون ميكروفون"));
        LinearLayout rs = row();
        rs.addView(btn("انطق النص", v -> speak(textInput.getText().toString())));
        rs.addView(btn("مؤثر صوتي", v -> tone()));
        rs.addView(btn("موسيقى من الجهاز", v -> pickFile(3)));
        panel.addView(rs);
        LinearLayout rs2 = row();
        rs2.addView(btn("مسار الصوت: " + soundPath, v -> cycleSoundPath((Button) v)));
        rs2.addView(btn("افحص صوت بثك", v -> soundCheck()));
        panel.addView(rs2);

        panel.addView(head("الشخصية والمساعد وPython"));
        LinearLayout rc = row();
        rc.addView(btn("تعبير: سعيد/حزين/متحمس", v -> cycleExpr()));
        rc.addView(btn("شخصية تنفذ نصًا", v -> characterCmd()));
        panel.addView(rc);
        assistInput = input("تعليق مشاهد أو رد ملصوق من مساعد", ""); panel.addView(assistInput);
        LinearLayout ras = row();
        ras.addView(btn("اقترح ردًا", v -> assistSuggest()));
        ras.addView(btn("موافق، اعرضه", v -> assistApprove()));
        ras.addView(btn("تجاهله", v -> { if (!assistQueue.isEmpty()) assistQueue.remove(0); toast("تُجاهل الاقتراح"); }));
        panel.addView(ras);
        pyInput = input("كود Python", "for i in range(1, 6):\n    print(i, i*i)");
        pyInput.setMinLines(4); panel.addView(pyInput);
        LinearLayout rp = row();
        rp.addView(btn("شغّل Python واعرض النتيجة", v -> runPython()));
        rp.addView(btn("اعرض الكود", v -> setCodeRegion(pyInput.getText().toString())));
        panel.addView(rp);

        panel.addView(head("كل الأفكار — عبارات واستطلاع وعجلة ونتائج"));
        LinearLayout rx1=row();
        rx1.addView(btn("عبارة جاهزة",v->{String t=phrases.get((int)(System.currentTimeMillis()/1000)%phrases.size()); JSONObject s2=sel(); if(s2!=null)try{s2.put("text",t.replace("{الاسم}","صديقي").replace("{اليوم}",new java.text.SimpleDateFormat("EEEE",new Locale("ar")).format(new Date())));}catch(Exception e){} msgLog.add(t); refresh(); pushScene();}));
        rx1.addView(btn("استطلاع",v->{try{JSONObject r=region("poll",60,500,960,700,"استطلاع: نعم 0 — لا 0",72); r.put("bg",0xFF1E3A5F); regions().put(r);}catch(Exception e){} refresh(); pushScene();}));
        rx1.addView(btn("عجلة الحظ",v->{String[] n=textInput.getText().toString().split("[,،]"); String win=n.length>0?n[new SecureRandom().nextInt(n.length)].trim():"اكتب أسماء مفصولة بفاصلة"; try{JSONObject r=region("wheel",190,600,700,700,"🎉 "+win,72); regions().put(r);}catch(Exception e){} refresh(); pushScene();}));
        panel.addView(rx1);
        LinearLayout rx2=row();
        rx2.addView(btn("مناطق آمنة",v->{safeZones=!safeZones; refresh();}));
        rx2.addView(btn("تراجع",v->{if(!undoStack.isEmpty()){undoing=true; redoStack.add(scene.toString()); try{scene=sanitizeScene(new JSONObject(undoStack.remove(undoStack.size()-1)));}catch(Exception e){} undoing=false; lastSnapshot=scene.toString(); refresh(); pushScene();}}));
        rx2.addView(btn("حفظ نسخة للتراجع",v->{undoStack.add(scene.toString()); toast("حُفظت نسخة");}));
        rx2.addView(btn("قلوب/تصفيق",v->{try{scene.put("effect","❤️ 👏 ⭐"); scene.put("effectAt",System.currentTimeMillis());}catch(Exception e){} refresh(); pushScene();}));
        panel.addView(rx2);
        LinearLayout rx3=row();
        rx3.addView(btn("شريط داعمين",v->{try{JSONObject r=region("ticker",0,1680,1080,170,"شكرًا للداعمين: "+textInput.getText(),56); r.put("bg",0xFF7C3AED); regions().put(r);}catch(Exception e){} refresh(); pushScene();}));
        rx3.addView(btn("خلفية متحركة/لون",v->{int[] bgs={NAVY,0xFF111827,0xFF14532D,0xFF7C2D12,0xFF581C87}; try{scene.put("bg",bgs[(int)(System.currentTimeMillis()/1000)%bgs.length]);}catch(Exception e){} refresh(); pushScene();}));
        rx3.addView(btn("شكل هندسي",v->{addRegion("shape"); JSONObject s2=sel(); String[] sh={"round","circle"}; try{s2.put("shape",sh[(int)(System.currentTimeMillis()/1000)%2]);}catch(Exception e){} refresh();}));
        rx3.addView(btn("سبورة",v->{try{scene.put("bg",0xFF14532D); JSONObject r=region("draw",40,200,1000,1400,"",60); regions().put(r); selected=regions().length()-1; drawMode=true;}catch(Exception e){} refresh(); pushScene();}));
        panel.addView(rx3);
        buildExtraPanel();
        panel.addView(head("الأداء والفحص والمشهد"));
        LinearLayout rpf = row();
        rpf.addView(btn("الأداء: " + perfMode, v -> cyclePerf((Button) v)));
        rpf.addView(btn("فحص قبل البث", v -> preflight()));
        rpf.addView(btn("بطارية وحرارة", v -> batteryInfo()));
        panel.addView(rpf);
        LinearLayout rex = row();
        rex.addView(btn("تصدير المشهد", v -> exportScene()));
        rex.addView(btn("استيراد مشهد", v -> importScene()));
        rex.addView(btn("استيراد خط", v -> pickFile(4)));
        panel.addView(rex);
        panel.addView(label("الخطوط الـ39 مضمّنة مع رخصها في assets/licenses، والمعاينة مطابقة على الجهازين. لا إعلانات في المسرح أبدًا.", 13));
        syncPanel();
    }
    View qrView() {
        View v = new View(this) {
            boolean[][] m;
            @Override protected void onDraw(Canvas cv) {
                super.onDraw(cv);
                try {
                    if (m == null) m = QrCodec.encodePairingMatrix(localIp(), PORT, pairingCode, pairingSalt);
                    int n = m.length, size = Math.min(getWidth(), getHeight());
                    float cell = size / (float)(n + 8);
                    Paint p = new Paint(); p.setColor(Color.WHITE); cv.drawRect(0,0,size,size,p);
                    p.setColor(Color.BLACK);
                    for (int y=0;y<n;y++) for (int x=0;x<n;x++) if (m[y][x])
                        cv.drawRect((x+4)*cell,(y+4)*cell,(x+5)*cell,(y+5)*cell,p);
                } catch (Exception e) {}
            }
        };
        v.setLayoutParams(new LinearLayout.LayoutParams(640,640));
        return v;
    }
    SeekBar seek(LinearLayout parent, String label, int max, java.util.function.IntConsumer c) {
        parent.addView(label(label, 13));
        SeekBar s = new SeekBar(this); s.setMax(max);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean user) { if (user) c.accept(p); }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
        parent.addView(s); return s;
    }
    int num(EditText e) { try { return Integer.parseInt(e.getText().toString().trim()); } catch (Exception x) { return 0; } }
    void putScene(String k, boolean v) { try { scene.put(k, v); } catch (Exception e) {} refresh(); }
    void setSel(String k, int v) {
        JSONObject s = sel(); if (s == null || s.optBoolean("locked")) return;
        try {
            int delta = v - s.optInt(k);
            s.put(k, v);
            String g = s.optString("group");
            if (!g.isEmpty() && (k.equals("x") || k.equals("y"))) {
                for (int i = 0; i < regions().length(); i++) {
                    JSONObject r = regions().optJSONObject(i);
                    if (r != s && g.equals(r.optString("group")) && !r.optBoolean("locked"))
                        r.put(k, r.optInt(k) + delta);
                }
            }
        } catch (Exception e) {}
        refresh();
    }
    void syncPanel() {
        JSONObject s = sel(); if (s == null) return;
        if (textInput != null) textInput.setText(s.optString("text"));
        if (seekX != null) { seekX.setProgress(s.optInt("x")); seekY.setProgress(s.optInt("y")); seekW.setProgress(s.optInt("w")); seekH.setProgress(s.optInt("h")); seekSize.setProgress(s.optInt("size", 60)); }
        refresh();
    }
    void addRegion(String type) {
        int max = perfMode.equals("خفيف") ? 6 : perfMode.equals("كامل") ? 24 : 12;
        if (regions().length() >= max) { toast("بلغت حد مناطق وضع الأداء " + perfMode); return; }
        try {
            JSONObject r = region(type, 90, 700, 900, type.equals("character") ? 700 : 360,
                    type.equals("shape") ? "" : "نص جديد", 72);
            r.put("z", regions().length());
            if (type.equals("shape")) r.put("bg", SKY);
            regions().put(r); selected = regions().length() - 1;
        } catch (Exception e) {}
        syncPanel();
    }
    void deleteRegion() {
        JSONArray r = regions(); if (r.length() <= 1) { toast("يبقى عنصر واحد على الأقل"); return; }
        JSONArray n = new JSONArray();
        for (int i = 0; i < r.length(); i++) if (i != selected) n.put(r.optJSONObject(i));
        try { scene.put("regions", n); } catch (Exception e) {}
        selected = 0; syncPanel();
    }
    void bumpZ(int d) { JSONObject s = sel(); if (s != null) try { s.put("z", s.optInt("z") + d); } catch (Exception e) {} refresh(); }
    void cycleColors() {
        JSONObject s = sel(); if (s == null) return;
        int[] cols = {0xFFFFFFFF, GOLD, SKY, 0xFF111111, 0xFF7CFC9A};
        try {
            int cur = s.optInt("color", 0xFFFFFFFF), idx = 0;
            for (int i = 0; i < cols.length; i++) if (cols[i] == cur) idx = i;
            s.put("color", cols[(idx + 1) % cols.length]);
            s.put("bg", s.optInt("bg") == 0 ? 0x66000000 : 0);
        } catch (Exception e) {}
        refresh();
    }
    void cycleFont() {
        JSONObject s = sel(); if (s == null) return;
        String cur=s.optString("font","sans"); int idx=Arrays.asList(FONT_FILES).indexOf(cur);
        String next=FONT_FILES[(idx+1)%FONT_FILES.length];
        try{s.put("font",next);}catch(Exception e){}
        toast("الخط "+(Arrays.asList(FONT_FILES).indexOf(next)+1)+"/39: "+next.replace(".ttf",""));
        refresh(); pushScene();
    }
    void showFonts() {
        String[] names=new String[FONT_FILES.length];
        for(int i=0;i<names.length;i++) names[i]=(i+1)+". "+FONT_FILES[i].replace(".ttf","");
        new AlertDialog.Builder(this).setTitle("خطوط Typewriter Studio الـ39 — معاينة عند الاختيار")
          .setItems(names,(d,w)->{JSONObject s=sel(); if(s!=null)try{s.put("font",FONT_FILES[w]);}catch(Exception e){} refresh(); pushScene();}).show();
    }

    // ---------- templates ----------
    void applyTemplate(String name) {
        try {
            JSONArray r = new JSONArray();
            switch (name) {
                case "quiz":
                    r.put(region("quiz", 40, 180, 1000, 1250, "", 64));
                    r.put(region("text", 60, 1560, 960, 220, "شاركوا إجاباتكم في التعليقات", 58));
                    break;
                case "thoughts":
                    r.put(region("text", 60, 300, 960, 700, "خاطرة اليوم", 110));
                    r.put(region("text", 60, 1050, 960, 500, "اكتب خاطرتك هنا", 72));
                    break;
                case "news":
                    r.put(region("text", 60, 240, 960, 600, "العنوان الرئيسي", 96));
                    JSONObject tick = region("ticker", 0, 1680, 1080, 170, "خبر عاجل • خبر آخر • تابعونا", 56);
                    tick.put("bg", 0xFFB91C1C); r.put(tick);
                    break;
                case "counter":
                    r.put(region("counter", 140, 420, 800, 700, "60", 240));
                    r.put(region("text", 60, 1250, 960, 300, "النتائج تظهر هنا", 64));
                    break;
                case "photos":
                    r.put(region("image", 60, 260, 960, 1100, "اختر صورة للمنطقة", 54));
                    r.put(region("text", 60, 1450, 960, 260, "وصف الصورة أو المنتج", 62));
                    break;
                case "ramadan":
                    scene.put("bgImg", "02-ramadan.jpg");
                    r.put(region("text", 60, 620, 960, 420, "رمضان كريم 🌙", 130));
                    r.put(region("text", 60, 1120, 960, 300, "تقبل الله طاعتكم", 72));
                    break;
                case "eid":
                    scene.put("bgImg", "03-eid-gold.jpg");
                    r.put(region("text", 60, 700, 960, 420, "عيد مبارك 🎉", 130));
                    r.put(region("character", 340, 1180, 400, 400, "", 60));
                    break;
                case "lesson":
                    scene.put("bgImg", "04-lesson-board.jpg");
                    r.put(region("text", 60, 220, 960, 300, "عنوان الدرس", 104));
                    r.put(region("text", 60, 620, 960, 800, "نقاط الدرس هنا", 72));
                    break;
                case "contest":
                    scene.put("bgImg", "05-contest-neon.jpg");
                    r.put(region("quiz", 40, 180, 1000, 1250, "", 64));
                    r.put(region("score", 60, 1480, 960, 340, "", 84));
                    break;
                case "quote":
                    scene.put("bgImg", "09-paper-quote.jpg");
                    r.put(region("text", 90, 650, 900, 600, "«اكتب اقتباسك هنا»", 92));
                    break;
                case "product":
                    scene.put("bgImg", "11-purple-bokeh.jpg");
                    r.put(region("image", 60, 260, 960, 1000, "صورة المنتج", 54));
                    r.put(region("text", 60, 1350, 960, 300, "اسم المنتج وسعره", 72));
                    break;
                case "blank":
                    scene.put("bgImg", "");
                    r.put(region("text", 60, 850, 960, 260, "", 72));
                    break;
                default:
                    r.put(region("text", 60, 650, 960, 500, "نعود بعد لحظات", 110));
                    r.put(region("character", 290, 1150, 500, 500, "", 60));
            }
            scene.put("transitionAt", System.currentTimeMillis());
            for (int i = 0; i < r.length(); i++) r.getJSONObject(i).put("z", i);
            scene.put("regions", r); selected = 0;
            sceneStartMs = System.currentTimeMillis();
        } catch (Exception e) {}
        syncPanel(); pushScene();
    }

    // ---------- quiz ----------
    JSONObject quiz() { JSONObject q = scene.optJSONObject("quiz"); return q == null ? new JSONObject() : q; }
    void addQuestion() {
        String[] opts = quizOpts.getText().toString().split("\\|");
        if (quizQ.getText().toString().trim().isEmpty() || opts.length < 2) { toast("اكتب السؤال وخيارين على الأقل مفصولة بـ |"); return; }
        try {
            JSONObject q = new JSONObject();
            q.put("q", quizQ.getText().toString().trim());
            JSONArray o = new JSONArray();
            for (int i = 0; i < Math.min(4, opts.length); i++) o.put(opts[i].trim());
            q.put("opts", o); q.put("correct", 0); q.put("hint", "فكّر قليلًا"); q.put("points", 10);
            quiz().getJSONArray("questions").put(q);
            toast("أُضيف السؤال، الأول هو الصحيح");
        } catch (Exception e) {}
        refresh();
    }
    void syncQuizEngine() {
        try {
            quizEngine = new QuizEngine();
            JSONArray qs = quiz().getJSONArray("questions");
            for (int i=0;i<qs.length();i++){JSONObject c=qs.getJSONObject(i); List<String> o=new ArrayList<>(); JSONArray oa=c.getJSONArray("opts"); for(int j=0;j<oa.length();j++)o.add(oa.optString(j)); quizEngine.addQuestion(new QuizEngine.Question(c.optString("q"),o,c.optInt("correct"),c.optString("hint"),c.optInt("points",10)));}
            quizEngine.addTeam("فريق ١"); quizEngine.addTeam("فريق ٢");
            quizEngine.goTo(clamp(quiz().optInt("idx"),0,Math.max(0,qs.length()-1)));
        } catch(Exception e){}
    }
    void quizCmd(String cmd) {
        syncQuizEngine();
        JSONObject q = quiz();
        try {
            int n = q.getJSONArray("questions").length();
            switch (cmd) {
                case "next": q.put("idx", Math.min(n - 1, q.optInt("idx") + 1)); q.put("revealed", false); q.put("hintShown", false); quizTimerRun = false; break;
                case "timer": quizTimerSec = q.optInt("timer", 30); quizTimerRun = true; quizDeadline = System.currentTimeMillis() + quizTimerSec * 1000L; break;
                case "hint": q.put("hintShown", true); break;
                case "reveal": q.put("revealed", true); quizTimerRun = false; tone(); break;
                case "p1": quizEngine.awardCurrentQuestionTo("فريق ١"); q.put("team1", q.optInt("team1") + 10); break;
                case "p2": quizEngine.awardCurrentQuestionTo("فريق ٢"); q.put("team2", q.optInt("team2") + 10); break;
            }
            q.put("timerLeft", quizTimerSec);
        } catch (Exception e) {}
        refresh(); pushScene();
    }

    // ---------- video / audio ----------
    void videoCmd(String cmd) {
        JSONObject v = scene.optJSONObject("video"); if (v == null) return;
        try {
            switch (cmd) {
                case "toggle": v.put("playing", !v.optBoolean("playing")); break;
                case "restart": v.put("pos", 0); v.put("playing", true); if (videoView != null) videoView.seekTo(0); break;
                case "fwd": v.put("pos", (videoView != null ? videoView.getCurrentPosition() : v.optInt("pos")) + 10000); break;
                case "back": v.put("pos", Math.max(0, (videoView != null ? videoView.getCurrentPosition() : v.optInt("pos")) - 10000)); break;
                case "speed": { double s = v.optDouble("speed", 1); v.put("speed", s >= 2 ? 0.5 : s + 0.5); toast("السرعة " + v.optDouble("speed")); break; }
                case "muteLoop": v.put("muted", !v.optBoolean("muted")); v.put("loop", !v.optBoolean("loop")); break;
            }
        } catch (Exception e) {}
        applyVideo(); pushScene();
    }
    /**
     * Readiness gate: the video stays hidden until the file is complete
     * on this device AND the player has prepared it. Starting playback
     * before onPrepared (the old behaviour) froze on a black frame.
     */
    void applyVideo() {
        if (videoView == null || videoFile == null || !videoFile.exists()) return;
        if (role == Role.RECEIVER && receivingFile) return; // never show a partial file
        if (scene.optJSONObject("video") == null) return;
        ui.post(() -> {
            int w = root.getWidth(), h = root.getHeight();
            float sc = Math.min(w / (float) STAGE_W, h / (float) STAGE_H);
            JSONObject vr=null; JSONArray rr=regions();
            for(int i=0;i<rr.length();i++) if("video".equals(rr.optJSONObject(i).optString("type"))) vr=rr.optJSONObject(i);
            int vx=vr==null?60:vr.optInt("x"), vy=vr==null?520:vr.optInt("y"), vw0=vr==null?960:vr.optInt("w"), vh0=vr==null?760:vr.optInt("h");
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.max(10,(int)(vw0*sc)), Math.max(10,(int)(vh0*sc)));
            lp.leftMargin=(int)((w-STAGE_W*sc)/2+vx*sc); lp.topMargin=(int)((h-STAGE_H*sc)/2+vy*sc);
            videoView.setLayoutParams(lp);
            boolean newFile = !videoFile.getAbsolutePath().equals(lastVideoPath);
            if (newFile) {
                lastVideoPath = videoFile.getAbsolutePath(); lastVideoSeek = -1;
                videoPrepared = false; videoStage = TransferEngine.Stage.PREPARING;
                videoView.setVisibility(View.GONE); // hidden while preparing
                setStatus(TransferEngine.stageArabic(videoStage));
                videoView.setOnPreparedListener(mp -> {
                    videoPrepared = true; videoStage = TransferEngine.Stage.READY;
                    JSONObject v = scene.optJSONObject("video");
                    mp.setLooping(v != null && v.optBoolean("loop"));
                    try { mp.setPlaybackParams(mp.getPlaybackParams().setSpeed((float) (v == null ? 1 : v.optDouble("speed", 1)))); } catch (Exception e) {}
                    float vol = (v != null && v.optBoolean("muted")) ? 0 : 1;
                    mp.setVolume(vol, vol);
                    videoView.setVisibility(View.VISIBLE);
                    int pos = v == null ? 0 : v.optInt("pos");
                    if (pos > 0) { lastVideoSeek = pos; videoView.seekTo(pos); }
                    if (v != null && v.optBoolean("playing")) videoView.start(); else videoView.pause();
                    hideProgress();
                    setStatus(TransferEngine.stageArabic(TransferEngine.Stage.READY));
                    if (role == Role.RECEIVER) {
                        JSONObject m = msg("file_ready", "ok");
                        try { m.put("id", recvFileId); } catch (Exception e) {}
                        sendJson(m);
                    }
                });
                videoView.setOnErrorListener((mp, what, extra) -> {
                    videoPrepared = false; videoStage = TransferEngine.Stage.FAILED;
                    videoView.setVisibility(View.GONE);
                    showRetry(TransferEngine.stageArabic(TransferEngine.Stage.FAILED));
                    if (role == Role.RECEIVER) sendJson(msg("file_ready", "error"));
                    return true;
                });
                videoView.setVideoPath(videoFile.getAbsolutePath()); // prepares async
                return;
            }
            if (!TransferEngine.canDisplay(videoStage) || !videoPrepared) return; // gate closed
            JSONObject v = scene.optJSONObject("video"); if (v == null) return;
            videoView.setVisibility(View.VISIBLE);
            if (v.optInt("pos") != lastVideoSeek) { lastVideoSeek = v.optInt("pos"); if (lastVideoSeek > 0) videoView.seekTo(lastVideoSeek); }
            if (v.optBoolean("playing")) videoView.start(); else videoView.pause();
        });
    }
    void speak(String t) { speakMode(t, true, true); }
    void speakMode(String t, boolean display, boolean speakIt) {
        if (t == null || t.trim().isEmpty()) { toast("اكتب نصًا أولًا"); return; }
        String text = expandVars(t);
        if (display) {
            JSONObject s2 = sel();
            if (s2 != null) try { s2.put("text", text); } catch (Exception e) {}
            try { scene.put("speakText", text); } catch (Exception e) {}
            msgLog.add("🖥 " + text);
            refresh(); pushScene();
        }
        if (!speakIt) return;
        if (soundPath.startsWith("د")) toast("المسار د صامت بصري: النص يظهر ولا يُدّعى وصول صوت");
        speakLocal(text);
        JSONObject m = msg("speak", text);
        try { m.put("rate", ttsRate); m.put("pitch", ttsPitch); } catch (Exception e) {}
        sendJson(m);
    }
    void tone() {
        toneLocal();
        sendJson(msg("tone", ""));
    }
    void cycleSoundPath(Button b) {
        int i = Arrays.asList(SOUND_PATHS).indexOf(soundPath);
        soundPath = SOUND_PATHS[(i + 1) % SOUND_PATHS.length];
        b.setText("مسار الصوت: " + soundPath);
        toast("الحالة على هذا الجهاز: " + pathStatus(soundPath));
        if (soundPath.startsWith("ج")) toast("تحذير معلن: صوت الغرفة قد يُسمع عبر المكبر");
    }
    void soundCheck() { showSoundCheck(); }
    // ---------- TikTok sound check: paths A-D, honest, no unproven claim ----------
    static final String[] SOUND_PATHS = {
        "أ — صوت داخلي عبر مشاركة شاشة المستقبل",
        "ب — صوت داخلي من جهاز البث نفسه",
        "ج — صوت عبر مكبر خارجي (معلن)",
        "د — بث صامت بصري كامل"};
    static final String[] SOUND_PATH_DESC = {
        "المستقبل يشارك شاشته رسميًا، والصوت الداخلي (نطق/موسيقى/مؤثرات) قد يمر معها إن سمح أندرويد وتيك توك على جهازك. لا ميكروفون ولا صوت غرفة — لكن الوصول غير مضمون ولا يُدّعى قبل إثباته ببث تجريبي ومشاهدة من جهاز ثالث.",
        "إن لم يمر صوت المستقبل ومرّ صوت جهاز البث نفسه بآلية رسمية، يُشغَّل الصوت من الجهاز الذي يبث فعليًا ويبقى التحكم من المرسل. يُختبر بنفس الطريقة: بث تجريبي + جهاز ثالث.",
        "مكبر صوت صغير قرب هاتف البث يشغّل صوت WALIBRA فقط فيلتقطه ميكروفون البث. خيار صريح بموافقتك ومؤشر واضح، وتحذير: صوت الغرفة قد يُسمع أيضًا. ليس حلًا خفيًا.",
        "إن فشلت كل مسارات الصوت على جهازك يعمل WALIBRA بصريًا بكامل قوته: نصوص متحركة وأسئلة وعدّادات وتنبيهات مرئية (وميض لطيف وشريط «الإجابة بعد ٥ ثوانٍ»). الصوت طبقة إضافية لا أساس."};

    String soundLogJson() { return getPreferences(MODE_PRIVATE).getString("soundLogJson", "[]"); }
    void recordSoundResult(String result) {
        try {
            JSONArray log = new JSONArray(soundLogJson());
            JSONObject e = new JSONObject();
            e.put("when", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()));
            e.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            e.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            e.put("path", soundPath); e.put("result", result);
            e.put("route", audioRouteInfo());
            log.put(e);
            getPreferences(MODE_PRIVATE).edit().putString("soundLogJson", log.toString()).apply();
            toast("سُجّل في سجل التوافق: " + soundPath + " = " + result);
        } catch (Exception ex) { toast("تعذر التسجيل"); }
    }
    String soundLogText() {
        try {
            JSONArray log = new JSONArray(soundLogJson());
            if (log.length() == 0) return "لا فحص مسجل بعد على هذا الجهاز. لا مسار يُسمى «يصل إلى البث» قبل إثباته هنا.";
            StringBuilder sb = new StringBuilder();
            for (int i = log.length() - 1; i >= 0; i--) {
                JSONObject e = log.optJSONObject(i);
                sb.append("• ").append(e.optString("when")).append(" — ").append(e.optString("device"))
                  .append(" / أندرويد ").append(e.optString("android")).append("\n  ")
                  .append(e.optString("path")).append(" = ").append(e.optString("result")).append("\n");
            }
            return sb.toString();
        } catch (Exception e) { return "سجل غير قابل للقراءة"; }
    }
    String pathStatus(String path) {
        try {
            JSONArray log = new JSONArray(soundLogJson());
            String st = "غير مُثبت بعد";
            for (int i = 0; i < log.length(); i++) {
                JSONObject e = log.optJSONObject(i);
                if (e.optString("path").equals(path)) st = e.optString("result") + " (" + e.optString("when") + ")";
            }
            return st;
        } catch (Exception e) { return "غير مُثبت بعد"; }
    }
    String audioRouteInfo() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            StringBuilder sb = new StringBuilder();
            sb.append("مستوى صوت الوسائط: ").append(vol * 100 / max).append("%");
            sb.append(am.isMicrophoneMute() ? " — الميكروفون مكتوم" : " — الميكروفون غير مكتوم");
            if (Build.VERSION.SDK_INT >= 23) {
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    String t = d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ? "بلوتوث"
                        : d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADSET || d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ? "سماعة سلكية"
                        : d.getType() == AudioDeviceInfo.TYPE_USB_HEADSET ? "سماعة USB"
                        : d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ? "مكبر الجهاز" : null;
                    if (t != null) sb.append(" — مخرج: ").append(t);
                }
            }
            return sb.toString();
        } catch (Exception e) { return "تعذر قراءة مسار الصوت"; }
    }
    /** Animated level meter: shows generated test level + stream volume.
        It measures what this device outputs, never what TikTok receives. */
    View levelMeter() {
        View v = new View(this) {
            @Override protected void onDraw(Canvas cv) {
                super.onDraw(cv);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                int w = getWidth(), h = getHeight();
                p.setColor(0xFF334155); cv.drawRoundRect(0, 0, w, h, 18, 18, p);
                float lvl = System.currentTimeMillis() < soundLevelUntil ? soundLevel : 0f;
                p.setColor(lvl > 0.85f ? 0xFFEF4444 : lvl > 0.55f ? GOLD : 0xFF22C55E);
                cv.drawRoundRect(4, 4, 4 + (w - 8) * Math.min(1f, lvl), h - 4, 14, 14, p);
                if (System.currentTimeMillis() < soundLevelUntil) postInvalidateDelayed(60);
            }
        };
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, 64));
        return v;
    }
    void playTestTone() {
        // Distinct 3-tone signature so a third-device observer can match it.
        io.execute(() -> {
            int[] freqs = {660, 880, 1174};
            for (int f : freqs) {
                soundLevel = 0.45f + f / 2200f; soundLevelUntil = System.currentTimeMillis() + 650;
                ui.post(this::refresh);
                try {
                    int sr = 44100, n = sr * 55 / 100;
                    short[] buf = new short[n];
                    for (int i = 0; i < n; i++)
                        buf[i] = (short) (Math.sin(2 * Math.PI * f * i / sr) * 20000 * Math.min(1, i / 800f));
                    AudioTrack at = new AudioTrack(AudioManager.STREAM_MUSIC, sr,
                        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        buf.length * 2, AudioTrack.MODE_STATIC);
                    at.write(buf, 0, buf.length); at.play();
                    Thread.sleep(650); at.release();
                } catch (Exception e) { break; }
            }
            soundLevel = 0; soundLevelUntil = 0;
        });
    }
    void showSoundCheck() {
        ScrollView sv = new ScrollView(this);
        LinearLayout l = col(); l.setPadding(40, 48, 40, 48); l.setBackgroundColor(Color.WHITE);
        l.addView(title("افحص صوت بثك", 34, NAVY));
        l.addView(label("تشغيل الصوت داخل التطبيق لا يعني وصوله إلى جمهور تيك توك؛ المسار يخضع لأندرويد وجهازك وتيك توك. هنا تختبر وتسجّل الحقيقة على جهازك قبل البث لا أثناءه. لا مسار يُسمى «يصل إلى البث» قبل إثباته في سجل التوافق ببث تجريبي ومشاهدة من جهاز ثالث.", 16));
        l.addView(head("١ اختر المسار الذي تختبره"));
        for (int i = 0; i < SOUND_PATHS.length; i++) {
            final int idx = i;
            Button b = bigBtn((soundPath.equals(SOUND_PATHS[i]) ? "● " : "○ ") + SOUND_PATHS[i]
                + "\nالحالة على هذا الجهاز: " + pathStatus(SOUND_PATHS[i]), v -> {
                soundPath = SOUND_PATHS[idx];
                if (soundPath.startsWith("ج")) toast("تحذير معلن: صوت الغرفة قد يُسمع عبر المكبر والميكروفون");
                showSoundCheck();
            });
            l.addView(b);
            l.addView(label(SOUND_PATH_DESC[i], 14));
        }
        l.addView(head("٢ مؤشر مستوى الصوت الخارج من هذا الجهاز"));
        l.addView(levelMeter());
        l.addView(label(audioRouteInfo() + "\nالمؤشر يقيس ما يخرجه جهازك فقط، ولا يقيس ما يصل جمهور تيك توك.", 14));
        l.addView(head("٣ شغّل الاختبار"));
        l.addView(bigBtn("نغمة اختبار مميزة (٣ نغمات) على هذا الجهاز", v -> { playTestTone(); showSoundCheckLater(); }));
        l.addView(bigBtn("عبارة اختبار منطوقة على هذا الجهاز", v -> speakLocal("هذا اختبار صوت واليبرا. واحد، اثنان، ثلاثة. إن سمعتني من جهاز ثالث فالمسار يعمل.")));
        if (role == Role.SENDER) {
            l.addView(bigBtn("أرسل الاختبار إلى المستقبل (نغمة + عبارة + بطاقة بصرية)", v -> {
                sendJson(msg("soundtest", "هذا اختبار صوت واليبرا من المستقبل. واحد، اثنان، ثلاثة."));
                toast(connected ? "أُرسل الاختبار إلى المستقبل" : "المستقبل غير مقترن بعد");
            }));
        }
        l.addView(bigBtn("بطاقة بصرية فقط (المسار د): وميض وشريط تنبيه", v -> visualAlert("🔔 تنبيه بصري — الإجابة بعد ٥ ثوانٍ")));
        l.addView(head("٤ إرشادات مشاركة الشاشة في تيك توك (بصدق)"));
        l.addView(label("١ على جهاز المستقبل افتح تيك توك وابدأ بثًا تجريبيًا خاصًا أو لأصدقاء فقط إن توفر.\n"
            + "٢ اختر مشاركة الشاشة / بث الألعاب من الجوال إن ظهرت في حسابك (الأسماء والتوفر تختلف بحسب الحساب والبلد وإصدار التطبيق).\n"
            + "٣ اختر WALIBRA شاشةً للمشاركة، وفعّل «صوت الجهاز» إن ظهر خياره، واكتم الميكروفون إن أردت بثًا بلا صوت غرفة (إلا المسار ج المعلن).\n"
            + "٤ فعّل «عدم الإزعاج» على المستقبل وأخفِ معاينات الإشعارات وثبّت التطبيق إن دعم جهازك.\n"
            + "٥ من جهاز ثالث مستقل شاهد البث التجريبي واسمع: هل وصلت النغمات الثلاث والعبارة؟\n"
            + "٦ سجّل النتيجة أسفل كما رأيتها فعلًا. إن لم يظهر خيار صوت الجهاز أو لم يصل الصوت، فالمسار أ غير مُثبت على جهازك — جرّب ب ثم ج المعلن أو د البصري الكامل.", 15));
        l.addView(head("٥ سجّل نتيجة هذا المسار على هذا الجهاز"));
        LinearLayout rr = row();
        rr.addView(btn("وصل الصوت ✓", v -> { recordSoundResult("يعمل"); showSoundCheck(); }));
        rr.addView(btn("لم يصل ✗", v -> { recordSoundResult("لا يعمل"); showSoundCheck(); }));
        rr.addView(btn("غير مؤكد ؟", v -> { recordSoundResult("غير مؤكد"); showSoundCheck(); }));
        l.addView(rr);
        l.addView(head("سجل التوافق على هذا الجهاز"));
        l.addView(label(soundLogText(), 14));
        LinearLayout rl = row();
        rl.addView(btn("نسخ السجل", v -> copyText(soundLogText())));
        rl.addView(btn("مسح السجل", v -> { getPreferences(MODE_PRIVATE).edit().remove("soundLogJson").remove("soundLog").apply(); showSoundCheck(); }));
        l.addView(rl);
        l.addView(bigBtn("رجوع", v -> { if (role == Role.NONE) showHome(); else buildStageUi(role != Role.RECEIVER); }));
        sv.addView(l); setContentView(sv);
    }
    void showSoundCheckLater() { ui.postDelayed(this::showSoundCheck, 2200); }
    void visualAlert(String t) {
        try { scene.put("effect", t); scene.put("effectAt", System.currentTimeMillis()); } catch (Exception e) {}
        refresh(); pushScene();
    }
    void copyText(String t) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("WALIBRA", t));
        toast("نُسخ إلى الحافظة");
    }
    void speakLocal(String t) {
        try { scene.put("speakText", expandVars(t)); } catch (Exception e) {}
        tts.setSpeechRate(ttsRate); tts.setPitch(ttsPitch);
        tts.speak(expandVars(t), TextToSpeech.QUEUE_FLUSH, null, "walibra");
        msgLog.add("🔊 " + expandVars(t));
    }
    String expandVars(String t) {
        if (t == null) return "";
        Date now = new Date();
        return t.replace("{الاسم}", "صديقي")
            .replace("{اليوم}", new SimpleDateFormat("EEEE", new Locale("ar")).format(now))
            .replace("{التاريخ}", new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now))
            .replace("{الوقت}", new SimpleDateFormat("HH:mm", Locale.US).format(now));
    }
    void showLibraryInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("كل ما يلي مضمّن داخل APK ويعمل دون نت على الجهازين:\n");
        sb.append("• خطوط: ").append(FONT_FILES.length).append(" خطًا مع رخصها\n");
        sb.append("• خلفيات: ").append(assetList("backgrounds").length).append(" خلفية جاهزة\n");
        sb.append("• أصوات وموسيقى وأجواء: ").append(assetList("sounds").length).append("\n");
        sb.append("• أمثلة Python: ").append(assetList("examples").length).append("\n");
        sb.append("• مكتبات نصية: عبارات مصنفة، بنك أسئلة، ملصقات، قاموس مصاحب\n");
        sb.append("الأصول مولّدة خصيصًا لـWALIBRA (عمل أصلي بلا حقوق خارجية).");
        new AlertDialog.Builder(this).setTitle("المكتبة المدمجة").setMessage(sb.toString())
            .setPositiveButton("تم", null).show();
    }
    String[] assetList(String dir) {
        try { String[] a = getAssets().list(dir); return a == null ? new String[0] : a; }
        catch (Exception e) { return new String[0]; }
    }
    String assetText(String path) {
        try (InputStream is = getAssets().open(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Exception e) { return ""; }
    }
    void playAssetSound(String name, boolean loop, boolean send) {
        try {
            if (music != null) music.release();
            music = new MediaPlayer();
            AssetFileDescriptor afd = getAssets().openFd("sounds/" + name);
            music.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            music.setLooping(loop); music.prepare(); music.start();
            assetMusic = name;
            toast("يعمل الآن: " + name.replace(".ogg", ""));
        } catch (Exception e) { toast("تعذر تشغيل الصوت المدمج"); }
        if (send) { JSONObject m = msg("sound", name); try { m.put("loop", loop); } catch (Exception e) {} sendJson(m); }
    }
    void stopMusic(boolean send) {
        try { if (music != null) { music.stop(); music.release(); music = null; } } catch (Exception e) {}
        if (send) sendJson(msg("sound", ""));
    }
    void applyCapabilityProfile() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long ramGb = mi.totalMem / (1024L * 1024 * 1024);
            perfMode = ramGb <= 2 || Build.VERSION.SDK_INT < 29 ? "خفيف" : ramGb >= 6 ? "كامل" : "متوازن";
        } catch (Exception e) {}
    }
    void vibrate(long ms) {
        try {
            Vibrator vb = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vb != null) vb.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception e) {}
    }

    // ---------- character / assistant / python ----------
    void cycleExpr() {
        JSONObject s = sel();
        String[] ex = {"سعيد", "حزين", "متحمس", "يفكر", "ينام", "يضحك", "يرحب", "يحتفل", "متعب"};
        if (s == null || !s.optString("type").equals("character")) { addRegion("character"); s = sel(); }
        try {
            int i = Arrays.asList(ex).indexOf(s.optString("expr", "سعيد"));
            s.put("expr", ex[(i + 1) % ex.length]); toast("التعبير: " + s.optString("expr"));
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void characterCmd() {
        String t = textInput.getText().toString();
        JSONObject s = sel();
        if (s == null || !s.optString("type").equals("character")) { addRegion("character"); s = sel(); }
        String expr = t.contains("حزين") ? "حزين" : t.contains("حماس") || t.contains("متحمس") ? "متحمس"
                : t.contains("فكر") ? "يفكر" : t.contains("نام") || t.contains("نوم") || t.contains("متعب") ? "متعب"
                : t.contains("ضحك") ? "يضحك" : t.contains("رحب") || t.contains("أهلا") || t.contains("اهلا") ? "يرحب"
                : t.contains("حتفل") || t.contains("فوز") || t.contains("مبروك") ? "يحتفل" : "سعيد";
        try { s.put("expr", expr); s.put("text", t); } catch (Exception e) {}
        refresh(); pushScene(); toast("نفّذت الشخصية: " + expr);
    }
    void assistSuggest() {
        String c = assistInput.getText().toString().trim();
        if (c.isEmpty()) { toast("الصق تعليقًا أو ردًا أولًا"); return; }
        String sug = c.contains("؟") || c.contains("?")
                ? "سؤال جميل! الإجابة بعد لحظات، شاركونا رأيكم"
                : "أهلًا بك! نورت البث، اكتب لنا من أين تتابع";
        assistQueue.add(sug);
        toast("اقتراح بانتظار موافقتك: " + sug);
    }
    void assistApprove() {
        if (assistQueue.isEmpty()) { toast("لا اقتراح بانتظار الموافقة"); return; }
        String t = assistQueue.remove(0);
        JSONObject s = sel();
        if (s != null) try { s.put("text", t); } catch (Exception e) {}
        if (textInput != null) textInput.setText(t);
        refresh(); pushScene();
    }
    void runPython() {
        String code = pyInput.getText().toString();
        pyToken = new MiniPython.CancellationToken();
        MiniPython.CancellationToken token = pyToken;
        List<String> inputs = pyInputLines();
        io.execute(() -> {
            String outText;
            try {
                MiniPython.Result res = MiniPython.run(code,
                    new MiniPython.Options().inputs(inputs).stopToken(token).trace(true));
                outText = res.output();
                if (res.error() != null)
                    outText += "\nخطأ: " + res.error() + "\nشرح عربي: " + explainPythonError(res.error());
                if (!res.variables().isEmpty())
                    outText += "\nالمتغيرات: " + res.variables();
            } catch (Throwable e) {
                outText = "خطأ: " + e.getMessage() + "\nشرح عربي: " + explainPythonError(String.valueOf(e.getMessage()));
            }
            String result = outText;
            ui.post(() -> { setCodeRegion(result); toast("نتيجة Python ظهرت في المسرح"); });
        });
    }
    void setCodeRegion(String t) {
        JSONObject found = null;
        JSONArray r = regions();
        for (int i = 0; i < r.length(); i++) if (r.optJSONObject(i).optString("type").equals("code")) found = r.optJSONObject(i);
        try {
            if (found == null) { found = region("code", 60, 900, 960, 700, t, 52); found.put("bg", 0xFF0F172A); r.put(found); }
            else found.put("text", t);
        } catch (Exception e) {}
        refresh(); pushScene();
    }

    // ---------- extra ideas panel: library, interaction, tools ----------
    void addRow(LinearLayout parent, Object... pairs) {
        LinearLayout r = row();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            final Runnable act = (Runnable) pairs[i + 1];
            r.addView(btn((String) pairs[i], v -> act.run()));
        }
        parent.addView(r);
    }
    void buildExtraPanel() {
        panel.addView(head("مكتبة مدمجة داخل APK — دون نت"));
        miscInput = input("إدخال عام: أسماء/سؤال/أرقام رسم/ترجمة/تعليق", "");
        panel.addView(miscInput);
        addRow(panel,
            "خلفيات جاهزة", (Runnable) this::showBackgrounds,
            "خلفية متحركة", (Runnable) this::cycleBgAnim,
            "قوالب مناسبات", (Runnable) this::showOccasionTemplates);
        addRow(panel,
            "أصوات وموسيقى", (Runnable) this::showSounds,
            "إيقاف الموسيقى", (Runnable) () -> stopMusic(true),
            "خفض الموسيقى عند النطق", (Runnable) () -> { duckMusic = !duckMusic; toast("خفض الموسيقى تلقائيًا: " + (duckMusic ? "مفعّل" : "موقف")); });
        addRow(panel,
            "عبارات مصنفة", (Runnable) this::showPhrases,
            "بنك الأسئلة", (Runnable) this::importQuestionBank,
            "ملصقات", (Runnable) this::showStickers);
        addRow(panel,
            "أمثلة Python", (Runnable) this::showExamples,
            "قاموس مصاحب", (Runnable) this::translateMisc,
            "تشكيل/إزالته", (Runnable) this::tashkeelMisc);
        panel.addView(BundledAssets.section(this)); // أصول إضافية مولّدة (BundledAssets.java)

        panel.addView(head("النطق والعرض"));
        addRow(panel,
            "عرض فقط", (Runnable) () -> speakMode(textInput.getText().toString(), true, false),
            "نطق فقط", (Runnable) () -> speakMode(textInput.getText().toString(), false, true),
            "عرض ونطق", (Runnable) () -> speakMode(textInput.getText().toString(), true, true));
        addRow(panel,
            "سرعة النطق", (Runnable) () -> { ttsRate = ttsRate >= 1.6f ? 0.7f : ttsRate + 0.15f; toast("سرعة النطق " + String.format(Locale.US, "%.2f", ttsRate)); },
            "نبرة الصوت", (Runnable) () -> { ttsPitch = ttsPitch >= 1.5f ? 0.7f : ttsPitch + 0.2f; toast("نبرة الصوت " + String.format(Locale.US, "%.2f", ttsPitch)); },
            "صوت آخر", (Runnable) this::cycleVoice);
        addRow(panel,
            "اقتراح عبارة", (Runnable) this::suggestPhrase,
            "سجل الرسائل", (Runnable) this::showMsgLog,
            "تقسيم نص طويل", (Runnable) this::splitLongText);

        panel.addView(head("تفاعل مع الجمهور"));
        addRow(panel,
            "بطاقة سؤال", (Runnable) this::questionCard,
            "أضف لقائمة الأسئلة", (Runnable) () -> { String q = miscInput.getText().toString().trim(); if (!q.isEmpty()) { questionQueue.add(q); toast("في القائمة: " + questionQueue.size()); } },
            "السؤال التالي من القائمة", (Runnable) this::nextQueuedQuestion);
        addRow(panel,
            "استطلاع: نعم +١", (Runnable) () -> votePoll(true),
            "استطلاع: لا +١", (Runnable) () -> votePoll(false),
            "تصفير الاستطلاع", (Runnable) () -> { try { scene.put("pollYes", 0); scene.put("pollNo", 0); } catch (Exception e) {} refresh(); pushScene(); });
        addRow(panel,
            "لوحة نتائج", (Runnable) this::addScoreboard,
            "فريق أ +١", (Runnable) () -> addScore(true),
            "فريق ب +١", (Runnable) () -> addScore(false));
        addRow(panel,
            "عدّ تنازلي ٣٠ث", (Runnable) () -> startCountdown(30),
            "عدّ تنازلي ٦٠ث", (Runnable) () -> startCountdown(60),
            "مؤقت البث", (Runnable) this::addLiveTimer);
        addRow(panel,
            "خلط الأسئلة", (Runnable) this::shuffleQuiz,
            "إيقاف/استئناف عدّاد الأسئلة", (Runnable) () -> { quizTimerRun = !quizTimerRun; if (quizTimerRun) quizDeadline = System.currentTimeMillis() + quizTimerSec * 1000L; toast(quizTimerRun ? "استؤنف العدّاد" : "أُوقف العدّاد"); },
            "كشف تلقائي عند الصفر", (Runnable) () -> toast("الكشف التلقائي مفعّل عند انتهاء العدّاد"));
        addRow(panel,
            "قائمة تشغيل المشاهد", (Runnable) this::playlistDialog,
            "المشهد التالي", (Runnable) this::playlistNext,
            "شريط داعمين من الإدخال", (Runnable) this::supportersTicker);

        panel.addView(head("أدوات المنطقة والمسرح"));
        addRow(panel,
            "شبكة إرشاد", (Runnable) () -> { gridOn = !gridOn; refresh(); },
            "محاذاة وسط", (Runnable) () -> alignSel("center"),
            "محاذاة يمين/يسار", (Runnable) () -> alignSel("side"));
        addRow(panel,
            "نسخ المنطقة", (Runnable) this::duplicateSel,
            "قفل/فتح المنطقة", (Runnable) this::toggleLockSel,
            "نسخ التنسيق", (Runnable) this::copyFormat);
        addRow(panel,
            "لصق التنسيق", (Runnable) this::pasteFormat,
            "تجميع مع الكل", (Runnable) this::groupAll,
            "حركة نص/انتقال", (Runnable) this::cycleAnim);
        addRow(panel,
            "إطار مزخرف", (Runnable) this::cycleFrame,
            "شكل هندسي آخر", (Runnable) this::cycleShape,
            "مؤشر توضيحي", (Runnable) () -> { pointerMode = !pointerMode; toast(pointerMode ? "المس المعاينة بعد إخفاء التحكم لتحريك المؤشر" : "توقف المؤشر"); });
        addRow(panel,
            "إبراز جزء (تعتيم)", (Runnable) () -> addRegion("spotlight"),
            "بطاقة تعليمية", (Runnable) this::addFlashcard,
            "قلب البطاقة", (Runnable) this::flipFlashcard);
        addRow(panel,
            "رسم بياني من أرقام", (Runnable) this::addChart,
            "معرض صور", (Runnable) this::addGallery,
            "نص مصاحب للفيديو", (Runnable) this::setCaptions);
        addRow(panel,
            "قص الصورة مربعًا", (Runnable) () -> processImage(false),
            "إزالة خلفية الصورة", (Runnable) () -> processImage(true),
            "زخرفة عربية", (Runnable) () -> addRegion("ornament"));
        addRow(panel,
            "لون/سمك الرسم", (Runnable) this::cycleDrawStyle,
            "مسح الرسم", (Runnable) this::clearStrokes,
            "تراجع عن خط", (Runnable) this::undoStroke);
        addRow(panel,
            "إعادة (Redo)", (Runnable) this::redoScene,
            "قفل شاشة المستقبل", (Runnable) this::toggleReceiverLock,
            "يد واحدة: أزرار أكبر", (Runnable) () -> { oneHand = !oneHand; buildPanel(); toast(oneHand ? "وضع اليد الواحدة: أزرار سريعة أسفل الشاشة" : "أُوقف وضع اليد الواحدة"); });
        addRow(panel,
            "صفحة فارغة", (Runnable) () -> applyTemplate("blank"),
            "انتقال المشهد", (Runnable) this::cycleTransition,
            "مؤثرات لحظية", (Runnable) () -> visualAlert("❤️ 👏 ⭐ 🎉"));

        panel.addView(head("Python متقدم"));
        pyInputs = input("مدخلات input() — سطر لكل إجابة", "");
        pyInputs.setMinLines(2); panel.addView(pyInputs);
        addRow(panel,
            "إيقاف الكود", (Runnable) () -> { if (pyToken != null) pyToken.stop(); if (pyStep != null) pyStep.stop(); toast("طُلب إيقاف الكود"); },
            "خطوة خطوة", (Runnable) this::pythonStep,
            "قيم المتغيرات", (Runnable) this::pythonVars);
        addRow(panel,
            "حفظ مشروع", (Runnable) this::saveProject,
            "فتح مشروع", (Runnable) this::openProject,
            "أدوات المحرر", (Runnable) this::editorTools);

        panel.addView(head("فحص وحالة ونسخ احتياطي"));
        addRow(panel,
            "فحص حقيقي قبل البث", (Runnable) this::preflightReal,
            "حالة الجهازين", (Runnable) this::deviceStatus,
            "ملف قدرات الجهاز", (Runnable) this::capabilityInfo);
        addRow(panel,
            "نسخ احتياطي شامل", (Runnable) this::backupAll,
            "استعادة شاملة", (Runnable) this::restoreAll,
            "سجل التراخيص", (Runnable) this::showLicenses);
    }

    void showBackgrounds() {
        String[] files = assetList("backgrounds");
        String[] names = new String[files.length + 1];
        names[0] = "بلا خلفية صورة (لون فقط)";
        for (int i = 0; i < files.length; i++) names[i + 1] = files[i].replace(".jpg", "");
        new AlertDialog.Builder(this).setTitle("خلفيات مدمجة — طبقة مستقلة ثابتة")
            .setItems(names, (d, w) -> {
                try { scene.put("bgImg", w == 0 ? "" : files[w - 1]); } catch (Exception e) {}
                refresh(); pushScene();
            }).show();
    }
    void cycleBgAnim() {
        String[] modes = {"none", "stars", "waves", "particles", "rain"};
        String[] labels = {"بلا حركة", "نجوم", "موجات", "جزيئات ضوئية", "مطر هادئ"};
        int i = Arrays.asList(modes).indexOf(scene.optString("bgAnim", "none"));
        try { scene.put("bgAnim", modes[(i + 1) % modes.length]); } catch (Exception e) {}
        toast("الخلفية المتحركة: " + labels[(i + 1) % modes.length]);
        refresh(); pushScene();
    }
    void showOccasionTemplates() {
        String[] names = {"رمضان", "العيد", "درس", "مسابقة", "اقتباس", "عرض منتج", "صفحة فارغة للتصميم الحر"};
        String[] keys = {"ramadan", "eid", "lesson", "contest", "quote", "product", "blank"};
        new AlertDialog.Builder(this).setTitle("قوالب حسب المناسبة")
            .setItems(names, (d, w) -> applyTemplate(keys[w])).show();
    }
    void showSounds() {
        String[] files = assetList("sounds");
        new AlertDialog.Builder(this).setTitle("أصوات وموسيقى وأجواء مدمجة (تُشغَّل هنا وعلى المستقبل)")
            .setItems(files, (d, w) -> playAssetSound(files[w],
                files[w].startsWith("music") || files[w].startsWith("amb"), true)).show();
    }
    void showPhrases() {
        List<String> items = new ArrayList<>();
        for (String line : assetText("library/phrases.txt").split("\n")) {
            if (line.contains("|") && !line.startsWith("#")) items.add(line.replace("|", ": "));
        }
        String custom = getPreferences(MODE_PRIVATE).getString("customPhrases", "");
        if (!custom.isEmpty()) for (String c : custom.split("\n")) items.add("خاصتي: " + c);
        items.add("+ أضف عبارة خاصة من الإدخال العام");
        new AlertDialog.Builder(this).setTitle("مكتبة عبارات مصنفة — متغيرات {الاسم} {اليوم} {الوقت} تُملأ تلقائيًا")
            .setItems(items.toArray(new String[0]), (d, w) -> {
                if (w == items.size() - 1) {
                    String c = miscInput.getText().toString().trim();
                    if (!c.isEmpty()) {
                        String old = getPreferences(MODE_PRIVATE).getString("customPhrases", "");
                        getPreferences(MODE_PRIVATE).edit().putString("customPhrases", old + c + "\n").apply();
                        toast("حُفظت عبارتك الخاصة");
                    }
                    return;
                }
                String t = items.get(w);
                t = t.substring(t.indexOf(':') + 1).trim();
                speakMode(t, true, false);
            }).show();
    }
    void importQuestionBank() {
        int added = 0;
        try {
            JSONArray qs = quiz().getJSONArray("questions");
            for (String line : assetText("library/questions.txt").split("\n")) {
                if (!line.contains("|") || line.startsWith("#")) continue;
                String[] parts = line.split("\\|");
                if (parts.length < 3) continue;
                JSONObject q = new JSONObject();
                q.put("q", parts[0]); q.put("correct", 0); q.put("hint", "فكّر قليلًا"); q.put("points", 10);
                JSONArray o = new JSONArray();
                for (int i = 1; i < Math.min(5, parts.length); i++) o.put(parts[i]);
                q.put("opts", o); qs.put(q); added++;
            }
        } catch (Exception e) {}
        toast("أُضيف " + added + " سؤالًا من البنك المدمج");
        refresh(); pushScene();
    }
    void showStickers() {
        String[] items = assetText("library/stickers.txt").trim().split("\n");
        new AlertDialog.Builder(this).setTitle("ملصقات مدمجة")
            .setItems(items, (d, w) -> {
                try {
                    JSONObject r = region("sticker", 390, 700, 300, 300, items[w].trim(), 190);
                    r.put("z", regions().length()); regions().put(r);
                } catch (Exception e) {}
                refresh(); pushScene();
            }).show();
    }
    void showExamples() {
        String[] files = assetList("examples");
        new AlertDialog.Builder(this).setTitle("أمثلة Python جاهزة مصنفة للمبتدئين والمتقدمين")
            .setItems(files, (d, w) -> {
                pyInput.setText(assetText("examples/" + files[w]));
                toast("حُمّل المثال: " + files[w]);
            }).show();
    }
    void translateMisc() {
        String t = miscInput.getText().toString().trim();
        String found = null;
        for (String line : assetText("library/dictionary-ar-en.txt").split("\n")) {
            if (!line.contains("|") || line.startsWith("#")) continue;
            String[] p = line.split("\\|");
            if (p[0].trim().equals(t)) found = p[1].trim();
        }
        if (found == null) { toast("غير موجودة في القاموس المدمج المحدود — اكتب الترجمة يدويًا في الإدخال ثم اعرضها"); return; }
        try {
            JSONObject r = region("text", 60, 1560, 960, 200, found, 54);
            r.put("bg", 0x66000000); regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void tashkeelMisc() {
        String t = textInput.getText().toString();
        if (t.matches(".*[ً-ٟ].*")) {
            textInput.setText(t.replaceAll("[ً-ٰٟ]", ""));
            toast("أُزيل التشكيل");
            return;
        }
        Map<String, String> dict = new HashMap<>();
        dict.put("مرحبا", "مَرْحَبًا"); dict.put("اهلا", "أَهْلًا"); dict.put("شكرا", "شُكْرًا");
        dict.put("اليوم", "الْيَوْم"); dict.put("سؤال", "سُؤَال"); dict.put("اجابة", "إِجَابَة");
        dict.put("بث", "بَثّ"); dict.put("تعلم", "تَعَلُّم"); dict.put("كتاب", "كِتَاب");
        StringBuilder sb = new StringBuilder();
        for (String w : t.split(" ")) sb.append(dict.getOrDefault(w, w)).append(" ");
        textInput.setText(sb.toString().trim());
        toast("تشكيل جزئي بقاموس مدمج (ليس تشكيلًا كاملًا لكل كلمة)");
    }
    void cycleVoice() {
        try {
            List<Voice> voices = new ArrayList<>();
            for (Voice v : tts.getVoices()) if (v.getLocale().getLanguage().equals("ar")) voices.add(v);
            if (voices.isEmpty()) { toast("لا أصوات عربية إضافية على هذا الجهاز — الصوت يعتمد على محرك TTS المثبت"); return; }
            voiceIdx = (voiceIdx + 1) % voices.size();
            tts.setVoice(voices.get(voiceIdx));
            toast("الصوت: " + voices.get(voiceIdx).getName() + " (" + (voiceIdx + 1) + "/" + voices.size() + ")");
        } catch (Exception e) { toast("تعذر تغيير الصوت"); }
    }
    void suggestPhrase() {
        String t = (miscInput.getText().toString() + " " + textInput.getText().toString()).trim();
        String sug = t.contains("شكر") ? "شكرًا لدعمكم وتفاعلكم الجميل"
            : t.contains("سؤال") || t.contains("؟") ? "سؤال جميل! اكتبوا إجاباتكم في التعليقات"
            : t.contains("سلام") || t.contains("مرحب") ? "أهلًا وسهلًا بكم، نوّرتم البث"
            : t.contains("وداع") || t.contains("لقاء") ? "إلى اللقاء في بث قادم بإذن الله"
            : "شاركونا رأيكم في التعليقات";
        textInput.setText(sug);
        toast("اقتراح محلي: " + sug);
    }
    void showMsgLog() {
        String text = msgLog.isEmpty() ? "لا رسائل بعد" : String.join("\n", msgLog);
        new AlertDialog.Builder(this).setTitle("سجل ما عُرض ونُطق")
            .setMessage(text).setPositiveButton("تم", null)
            .setNeutralButton("إعادة عرض الأخيرة", (d, w) -> {
                if (!msgLog.isEmpty()) speakMode(msgLog.get(msgLog.size() - 1).replaceAll("^[🖥🔊] ", ""), true, false);
            }).show();
    }
    void splitLongText() {
        String t = textInput.getText().toString().trim();
        if (t.isEmpty()) { toast("اكتب نصًا طويلًا أولًا"); return; }
        String[] words = t.split("\\s+");
        List<String> pages = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String w : words) {
            if (cur.length() + w.length() > 110) { pages.add(cur.toString()); cur = new StringBuilder(); }
            cur.append(w).append(" ");
        }
        if (cur.length() > 0) pages.add(cur.toString());
        playlist.clear();
        for (String pg : pages) { questionQueue.add("PAGE:" + pg.trim()); }
        toast("قُسّم إلى " + pages.size() + " صفحات في قائمة الأسئلة — اعرضها تباعًا بزر السؤال التالي");
        nextQueuedQuestion();
    }
    void questionCard() {
        String q = miscInput.getText().toString().trim();
        if (q.isEmpty()) q = assistInput.getText().toString().trim();
        if (q.isEmpty()) { toast("الصق سؤال المشاهد في الإدخال العام أولًا"); return; }
        try {
            JSONObject r = region("text", 60, 420, 960, 480, "❓ " + q, 76);
            r.put("bg", 0xFF1E3A5F); r.put("frame", "gold"); regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void nextQueuedQuestion() {
        if (questionQueue.isEmpty()) { toast("قائمة الأسئلة فارغة"); return; }
        String q = questionQueue.remove(0);
        miscInput.setText(q.replace("PAGE:", ""));
        questionCard();
        toast("بقي في القائمة: " + questionQueue.size());
    }
    void votePoll(boolean yes) {
        try {
            if (regions().toString().indexOf("\"poll\"") < 0) {
                JSONObject r = region("poll", 60, 500, 960, 560, "استطلاع", 72);
                r.put("bg", 0xFF1E3A5F); regions().put(r);
            }
            scene.put(yes ? "pollYes" : "pollNo", scene.optInt(yes ? "pollYes" : "pollNo") + 1);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void addScoreboard() {
        try {
            JSONObject r = region("score", 60, 420, 960, 560, "", 84);
            r.put("bg", 0xFF14532D); regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void addScore(boolean a) {
        try { scene.put(a ? "scoreA" : "scoreB", scene.optInt(a ? "scoreA" : "scoreB") + 1); } catch (Exception e) {}
        refresh(); pushScene();
    }
    void startCountdown(int sec) {
        try {
            scene.put("countdownEnd", System.currentTimeMillis() + sec * 1000L);
            if (regions().toString().indexOf("\"counter\"") < 0) {
                JSONObject r = region("counter", 190, 560, 700, 700, "", 260);
                regions().put(r);
            }
        } catch (Exception e) {}
        playAssetSound("countdown-beep.ogg", false, true);
        refresh(); pushScene();
    }
    void addLiveTimer() {
        try {
            if (scene.optLong("liveStart") == 0) scene.put("liveStart", System.currentTimeMillis());
            JSONObject r = region("livetimer", 60, 120, 960, 180, "", 80);
            regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void shuffleQuiz() {
        syncQuizEngine();
        quizEngine.shuffle(System.nanoTime());
        try {
            JSONArray qs = new JSONArray();
            for (QuizEngine.Question q : quizEngine.getQuestions()) {
                JSONObject o = new JSONObject();
                o.put("q", q.getText()); o.put("correct", q.getCorrectIndex());
                o.put("hint", q.getHint()); o.put("points", q.getPoints());
                o.put("opts", new JSONArray(q.getOptions())); qs.put(o);
            }
            quiz().put("questions", qs); quiz().put("idx", 0);
            quiz().put("revealed", false); quiz().put("hintShown", false);
        } catch (Exception e) {}
        toast("خُلطت الأسئلة وخياراتها");
        refresh(); pushScene();
    }
    void playlistDialog() {
        String[] names = {"فقرة أسئلة", "خواطر", "أخبار", "عدّاد", "صور", "استراحة", "رمضان", "درس", "مسابقة"};
        String[] keys = {"quiz", "thoughts", "news", "counter", "photos", "break", "ramadan", "lesson", "contest"};
        new AlertDialog.Builder(this).setTitle("قائمة تشغيل المشاهد — اختر للإضافة (الحالية: " + playlist.size() + ")")
            .setItems(names, (d, w) -> {
                playlist.add(keys[w]);
                toast("أُضيف إلى قائمة التشغيل: " + names[w] + " (" + playlist.size() + ")");
                if (playlist.size() == 1) playlistNextAt = System.currentTimeMillis() + 30000;
            })
            .setNeutralButton("تشغيل تلقائي كل ٣٠ث/إيقاف", (d, w) -> {
                playlistAutoSec = playlistAutoSec == 0 ? 30 : 0;
                playlistNextAt = System.currentTimeMillis() + 30000;
                toast(playlistAutoSec > 0 ? "انتقال تلقائي كل ٣٠ ثانية" : "أُوقف الانتقال التلقائي");
            }).show();
    }
    void playlistNext() {
        if (playlist.isEmpty()) { toast("قائمة التشغيل فارغة"); return; }
        applyTemplate(playlist.get(playlistIdx % playlist.size()));
        playlistIdx++;
    }
    void supportersTicker() {
        String names = miscInput.getText().toString().trim();
        try {
            JSONObject r = region("ticker", 0, 1680, 1080, 170,
                "شكرًا للداعمين: " + (names.isEmpty() ? "أنتم الأجمل" : names), 56);
            r.put("bg", 0xFF7C3AED); regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void alignSel(String mode) {
        JSONObject s = sel(); if (s == null) return;
        try {
            if (mode.equals("center")) s.put("x", (STAGE_W - s.optInt("w")) / 2);
            else s.put("x", s.optInt("x") > STAGE_W / 2 ? 40 : STAGE_W - s.optInt("w") - 40);
        } catch (Exception e) {}
        syncPanel(); pushScene();
    }
    void duplicateSel() {
        JSONObject s = sel(); if (s == null) return;
        try {
            JSONObject c = new JSONObject(s.toString());
            c.put("id", UUID.randomUUID().toString().substring(0, 8));
            c.put("x", Math.min(STAGE_W - 100, c.optInt("x") + 40));
            c.put("y", Math.min(STAGE_H - 100, c.optInt("y") + 40));
            c.put("z", regions().length());
            regions().put(c); selected = regions().length() - 1;
        } catch (Exception e) {}
        syncPanel(); pushScene();
    }
    void toggleLockSel() {
        JSONObject s = sel(); if (s == null) return;
        try { s.put("locked", !s.optBoolean("locked")); } catch (Exception e) {}
        toast(s.optBoolean("locked") ? "قُفلت المنطقة" : "فُتح قفل المنطقة");
    }
    void copyFormat() {
        JSONObject s = sel(); if (s == null) return;
        try {
            formatClip = new JSONObject();
            for (String k : new String[]{"font", "size", "color", "bg", "anim", "frame"})
                formatClip.put(k, s.opt(k));
            toast("نُسخ التنسيق");
        } catch (Exception e) {}
    }
    void pasteFormat() {
        JSONObject s = sel();
        if (s == null || formatClip == null) { toast("انسخ تنسيقًا أولًا"); return; }
        try {
            Iterator<String> it = formatClip.keys();
            while (it.hasNext()) { String k = it.next(); s.put(k, formatClip.opt(k)); }
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void groupAll() {
        groupName = groupName.isEmpty() ? "g1" : "";
        try {
            for (int i = 0; i < regions().length(); i++)
                regions().optJSONObject(i).put("group", groupName);
        } catch (Exception e) {}
        toast(groupName.isEmpty() ? "فُكّ التجميع" : "جُمّعت العناصر: تتحرك معًا بالمنزلقات");
    }
    void cycleAnim() {
        JSONObject s = sel(); if (s == null) return;
        String[] modes = {"none", "fade", "slide", "pulse", "glow", "words", "wave", "bounce"};
        String[] labels = {"بلا حركة", "تلاشٍ", "انزلاق", "نبض", "توهج", "كلمة كلمة (عربي متصل)", "تموّج", "قفز"};
        int i = Arrays.asList(modes).indexOf(s.optString("anim", "none"));
        try { s.put("anim", modes[(i + 1) % modes.length]); s.put("animAt", System.currentTimeMillis()); } catch (Exception e) {}
        toast("حركة النص: " + labels[(i + 1) % modes.length]);
        refresh(); pushScene();
    }
    void cycleFrame() {
        JSONObject s = sel(); if (s == null) return;
        String[] modes = {"none", "gold", "neon", "glass", "islamic"};
        int i = Arrays.asList(modes).indexOf(s.optString("frame", "none"));
        try { s.put("frame", modes[(i + 1) % modes.length]); } catch (Exception e) {}
        toast("الإطار: " + modes[(i + 1) % modes.length]);
        refresh(); pushScene();
    }
    void cycleShape() {
        JSONObject s = sel();
        if (s == null || !s.optString("type").equals("shape")) { addRegion("shape"); s = sel(); }
        String[] shapes = {"round", "circle", "line", "arrow", "triangle", "star", "heart",
            "speech", "diamond", "hexagon", "ruler", "protractor", "axes"};
        int i = Arrays.asList(shapes).indexOf(s.optString("shape", "round"));
        try { s.put("shape", shapes[(i + 1) % shapes.length]); if (s.optInt("bg") == 0) s.put("bg", SKY); } catch (Exception e) {}
        toast("الشكل: " + shapes[(i + 1) % shapes.length]);
        refresh(); pushScene();
    }
    void addFlashcard() {
        try {
            JSONObject r = region("flashcard", 90, 560, 900, 700,
                miscInput.getText().toString().trim().isEmpty() ? "السؤال أو الكلمة" : miscInput.getText().toString(), 84);
            r.put("back", textInput.getText().toString().trim().isEmpty() ? "الإجابة" : textInput.getText().toString());
            r.put("bg", 0xFF1E3A5F); regions().put(r); selected = regions().length() - 1;
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void flipFlashcard() {
        for (int i = 0; i < regions().length(); i++) {
            JSONObject r = regions().optJSONObject(i);
            if (r.optString("type").equals("flashcard")) {
                try { r.put("flip", !r.optBoolean("flip")); r.put("animAt", System.currentTimeMillis()); } catch (Exception e) {}
            }
        }
        refresh(); pushScene();
    }
    void addChart() {
        String data = miscInput.getText().toString().trim();
        if (data.isEmpty()) data = "12,19,7,25,16,30";
        try {
            JSONObject r = region("chart", 60, 520, 960, 760, "رسم بياني", 54);
            r.put("data", data); r.put("bg", 0xFF0F172A); regions().put(r);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void addGallery() {
        JSONObject s = sel();
        try {
            JSONObject g = null;
            for (int i = 0; i < regions().length(); i++)
                if (regions().optJSONObject(i).optString("type").equals("gallery")) g = regions().optJSONObject(i);
            if (g == null) {
                g = region("gallery", 60, 300, 960, 1150, "معرض: أضف صورة للمنطقة ثم اضغط معرض صور", 54);
                regions().put(g);
            }
            if (s != null && !s.optString("img").isEmpty()) {
                g.getJSONArray("gallery").put(s.optString("img"));
                toast("أُضيفت صورة للمعرض (" + g.getJSONArray("gallery").length() + ") — تتبدل كل ٤ ثوانٍ");
            } else toast("اختر منطقة صورة فيها صورة أولًا لإضافتها للمعرض");
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void setCaptions() {
        String t = miscInput.getText().toString().trim();
        captionLines.clear();
        if (t.isEmpty()) { toast("اكتب في الإدخال: ثانية|نص مفصولة بـ ; مثال 0|أهلًا;5|اليوم درسنا"); return; }
        for (String part : t.split(";")) captionLines.add(part.trim());
        captionStartAt = System.currentTimeMillis();
        try {
            if (regions().toString().indexOf("\"caption\"") < 0) {
                JSONObject r = region("caption", 40, 1560, 1000, 220, "", 58);
                r.put("bg", 0xAA000000); regions().put(r);
            }
        } catch (Exception e) {}
        toast("نص مصاحب متزامن يعمل");
        refresh(); pushScene();
    }
    void processImage(boolean removeBg) {
        JSONObject s = sel();
        if (s == null || s.optString("img").isEmpty()) { toast("اختر منطقة صورة فيها صورة أولًا"); return; }
        io.execute(() -> {
            try {
                byte[] data = Base64.decode(s.optString("img"), Base64.DEFAULT);
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                Bitmap outBmp;
                final String[] bgNote = {""};
                if (removeBg) {
                    // Advanced: edge-connected flood fill with adaptive
                    // tolerance + feathered alpha + halo removal. Interior
                    // areas matching the background colour are protected.
                    Bitmap argb = bmp.copy(Bitmap.Config.ARGB_8888, false);
                    int w = argb.getWidth(), h = argb.getHeight();
                    int[] px = new int[w * h];
                    argb.getPixels(px, 0, w, 0, 0, w, h);
                    BackgroundRemover.Result rr = BackgroundRemover.removeBackground(
                            px, w, h, BackgroundRemover.Options.defaults());
                    outBmp = Bitmap.createBitmap(rr.getPixels(), w, h, Bitmap.Config.ARGB_8888);
                    bgNote[0] = rr.isBackgroundDetected()
                            ? "أُزيلت الخلفية المتصلة بالحواف (" + Math.round(rr.getRemovedRatio() * 100) + "٪) بحواف ناعمة"
                            : "لم نجد خلفية واضحة متصلة بالحواف، فبقيت الصورة كما هي دون تدمير";
                } else {
                    int side = Math.min(bmp.getWidth(), bmp.getHeight());
                    outBmp = Bitmap.createBitmap(bmp, (bmp.getWidth() - side) / 2,
                        (bmp.getHeight() - side) / 2, side, side);
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                outBmp.compress(removeBg ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 85, bos);
                String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                ui.post(() -> { try { s.put("img", b64); } catch (Exception e) {} refresh(); pushScene();
                    toast(removeBg ? bgNote[0] : "قُصّت الصورة مربعًا"); });
            } catch (Exception e) { toast("تعذر معالجة الصورة"); }
        });
    }
    void cycleDrawStyle() {
        JSONObject s = sel();
        if (s == null || !s.optString("type").equals("draw")) { addRegion("draw"); s = sel(); }
        int[] cols = {GOLD, SKY, 0xFFFFFFFF, 0xFFEF4444, 0xFF22C55E};
        try {
            int cur = s.optInt("drawColor", GOLD), idx = 0;
            for (int i = 0; i < cols.length; i++) if (cols[i] == cur) idx = i;
            s.put("drawColor", cols[(idx + 1) % cols.length]);
            s.put("drawWidth", s.optInt("drawWidth", 10) >= 22 ? 6 : s.optInt("drawWidth", 10) + 8);
        } catch (Exception e) {}
        drawMode = true; refresh(); pushScene();
    }
    void clearStrokes() {
        JSONObject s = sel();
        if (s != null) try { s.put("strokes", new JSONArray()); } catch (Exception e) {}
        refresh(); pushScene();
    }
    void undoStroke() {
        JSONObject s = sel();
        try {
            JSONArray st = s.getJSONArray("strokes");
            JSONArray n = new JSONArray();
            for (int i = 0; i < st.length() - 1; i++) n.put(st.opt(i));
            s.put("strokes", n);
        } catch (Exception e) {}
        refresh(); pushScene();
    }
    void redoScene() {
        if (redoStack.isEmpty()) { toast("لا شيء للإعادة"); return; }
        undoing = true;
        undoStack.add(scene.toString());
        try { scene = sanitizeScene(new JSONObject(redoStack.remove(redoStack.size() - 1))); } catch (Exception e) {}
        undoing = false; refresh(); pushScene();
    }
    void toggleReceiverLock() {
        try { scene.put("lock", !scene.optBoolean("lock")); } catch (Exception e) {}
        toast(scene.optBoolean("lock") ? "قُفلت شاشة المستقبل (فتحها بضغط مطوّل عليها)" : "فُتح قفل المستقبل");
        refresh(); pushScene();
    }
    void cycleTransition() {
        String[] modes = {"fade", "curtain", "slide", "none"};
        int i = Arrays.asList(modes).indexOf(scene.optString("transition", "fade"));
        try {
            scene.put("transition", modes[(i + 1) % modes.length]);
            scene.put("transitionAt", System.currentTimeMillis());
        } catch (Exception e) {}
        toast("انتقال المشهد: " + modes[(i + 1) % modes.length]);
        refresh(); pushScene();
    }
    String explainPythonError(String err) {
        if (err == null) return "";
        String e = err.toLowerCase(Locale.US);
        if (e.contains("nameerror") || e.contains("not defined")) return "اسم غير معرّف: تأكد من كتابة اسم المتغير أو الدالة قبل استخدامه.";
        if (e.contains("syntax")) return "خطأ في الصياغة: راجع الأقواس والنقطتين والمسافات البادئة.";
        if (e.contains("zerodivision") || e.contains("division by zero")) return "قسمة على صفر: لا يمكن القسمة على صفر.";
        if (e.contains("index")) return "فهرس خارج القائمة: الرقم أكبر من عدد العناصر.";
        if (e.contains("type")) return "نوع غير مناسب: عملية بين أنواع مختلفة مثل نص ورقم.";
        if (e.contains("value")) return "قيمة غير صالحة: مثل تحويل نص غير رقمي إلى رقم.";
        if (e.contains("indent")) return "مسافات بادئة غير متسقة: وحّد المسافات داخل الكتلة.";
        if (e.contains("stop") || e.contains("time")) return "أُوقف الكود لطول تشغيله أو بطلبك، حمايةً للبث.";
        return "راجع السطر المذكور في الخطأ الأصلي.";
    }
    List<String> pyInputLines() {
        List<String> in = new ArrayList<>();
        if (pyInputs != null) for (String l : pyInputs.getText().toString().split("\n"))
            if (!l.trim().isEmpty()) in.add(l.trim());
        return in;
    }
    void pythonStep() {
        io.execute(() -> {
            try {
                if (pyStep == null || pyStep.isFinished()) {
                    pyStep = MiniPython.stepSession(pyInput.getText().toString(),
                        new MiniPython.Options().inputs(pyInputLines()));
                }
                boolean more = pyStep.next();
                String out = "السطر: " + pyStep.currentLine() + "\nالمتغيرات: " + pyStep.variables()
                    + "\nالمخرجات:\n" + pyStep.output()
                    + (pyStep.error() != null ? "\nخطأ: " + pyStep.error() + "\n" + explainPythonError(pyStep.error()) : "");
                ui.post(() -> { setCodeRegion(out); toast(more ? "خطوة تالية جاهزة" : "انتهى التنفيذ خطوة خطوة"); });
            } catch (Throwable e) { toast("تعذر التنفيذ خطوة خطوة"); }
        });
    }
    void pythonVars() {
        if (pyStep != null) { setCodeRegion("المتغيرات الآن:\n" + pyStep.variables()); return; }
        toast("شغّل خطوة خطوة أولًا لعرض المتغيرات");
    }
    void saveProject() {
        String name = miscInput.getText().toString().trim();
        if (name.isEmpty()) name = "مشروع " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
        try {
            JSONObject all = new JSONObject(getPreferences(MODE_PRIVATE).getString("pyProjects", "{}"));
            all.put(name, pyInput.getText().toString());
            getPreferences(MODE_PRIVATE).edit().putString("pyProjects", all.toString()).apply();
            toast("حُفظ المشروع: " + name);
        } catch (Exception e) { toast("تعذر الحفظ"); }
    }
    void openProject() {
        try {
            JSONObject all = new JSONObject(getPreferences(MODE_PRIVATE).getString("pyProjects", "{}"));
            List<String> names = new ArrayList<>();
            Iterator<String> it = all.keys();
            while (it.hasNext()) names.add(it.next());
            if (names.isEmpty()) { toast("لا مشاريع محفوظة"); return; }
            new AlertDialog.Builder(this).setTitle("مشاريع Python المحفوظة")
                .setItems(names.toArray(new String[0]), (d, w) -> pyInput.setText(all.optString(names.get(w)))).show();
        } catch (Exception e) { toast("تعذر الفتح"); }
    }
    void editorTools() {
        String code = pyInput.getText().toString();
        String[] lines = code.split("\n", -1);
        StringBuilder numbered = new StringBuilder();
        for (int i = 0; i < lines.length; i++) numbered.append(i + 1).append("  ").append(lines[i]).append("\n");
        new AlertDialog.Builder(this).setTitle("محرر الكود — ترقيم الأسطر")
            .setMessage(numbered.toString())
            .setPositiveButton("إكمال: print", (d, w) -> pyInput.append("\nprint()"))
            .setNeutralButton("بحث واستبدال من الإدخال", (d, w) -> {
                String[] p = miscInput.getText().toString().split("\\|");
                if (p.length == 2) pyInput.setText(pyInput.getText().toString().replace(p[0], p[1]));
                else toast("اكتب في الإدخال: قديم|جديد");
            })
            .setNegativeButton("إغلاق", null).show();
    }
    void preflightReal() {
        StringBuilder sb = new StringBuilder();
        sb.append(connected || role == Role.SINGLE ? "✓ الاتصال بين الجهازين\n" : "✗ لا اتصال بالمستقبل بعد\n");
        Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int temp = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10;
        sb.append(level >= 20 ? "✓" : "✗").append(" البطارية ").append(level).append("% — الحرارة ").append(temp).append("°\n");
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        sb.append(vol > 0 ? "✓" : "✗").append(" مستوى صوت الوسائط ").append(vol).append("\n");
        sb.append(am.isMicrophoneMute() ? "✓ الميكروفون مكتوم\n" : "• الميكروفون غير مكتوم (اكتمه في تيك توك إلا المسار ج)\n");
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            int f = nm.getCurrentInterruptionFilter();
            sb.append(f != NotificationManager.INTERRUPTION_FILTER_ALL
                ? "✓ «عدم الإزعاج» مفعّل\n" : "✗ «عدم الإزعاج» غير مفعّل على هذا الجهاز\n");
        } catch (Exception e) {}
        try {
            int bright = android.provider.Settings.System.getInt(getContentResolver(),
                android.provider.Settings.System.SCREEN_BRIGHTNESS);
            sb.append("• سطوع الشاشة ").append(bright * 100 / 255).append("% (اخفضه على المستقبل لبث طويل)\n");
        } catch (Exception e) {}
        sb.append("• مسار الصوت: ").append(soundPath).append(" — ").append(pathStatus(soundPath)).append("\n");
        sb.append("• حالة المستقبل: ").append(receiverStatus).append("\n");
        sb.append("\nWALIBRA لا يستطيع منع إشعارات أندرويد بنفسه؛ فعّل عدم الإزعاج وإخفاء المعاينات وتثبيت التطبيق على المستقبل بنفسك.");
        new AlertDialog.Builder(this).setTitle("فحص ما قبل البث — قياسات حقيقية")
            .setMessage(sb.toString()).setPositiveButton("تم", null).show();
    }
    void deviceStatus() {
        Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int temp = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10;
        new AlertDialog.Builder(this).setTitle("مؤشر حالة مباشر")
            .setMessage("هذا الجهاز: بطارية " + level + "% — حرارة " + temp + "°\n"
                + "المستقبل: " + receiverStatus + "\n"
                + "الاتصال: " + (connected ? "مقترن" : "غير مقترن") + " — زمن الاستجابة: " + lastRtt + "\n"
                + "الأداء: " + perfMode + " — مسار الصوت: " + soundPath)
            .setPositiveButton("تم", null).show();
    }
    void capabilityInfo() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        new AlertDialog.Builder(this).setTitle("ملف قدرات الجهاز")
            .setMessage("الجهاز: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nأندرويد " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nالذاكرة: " + (mi.totalMem / (1024 * 1024)) + "MB — الأنوية: " + Runtime.getRuntime().availableProcessors()
                + "\nوضع الأداء المضبوط تلقائيًا: " + perfMode
                + " (خفيف: مناطق أقل وانتقالات بسيطة؛ كامل: أقصى مناطق وتأثيرات)")
            .setPositiveButton("تم", null).show();
    }
    void backupAll() {
        try {
            JSONObject all = new JSONObject();
            all.put("scene", scene);
            all.put("soundLogJson", soundLogJson());
            all.put("customPhrases", getPreferences(MODE_PRIVATE).getString("customPhrases", ""));
            all.put("pyProjects", getPreferences(MODE_PRIVATE).getString("pyProjects", "{}"));
            all.put("msgLog", new JSONArray(msgLog));
            copyText(all.toString());
            toast("نُسخ النسخ الاحتياطي الشامل (مشهد وعبارات ومشاريع وسجل توافق) — الصقه في ملف لحفظه");
        } catch (Exception e) { toast("تعذر النسخ الاحتياطي"); }
    }
    void restoreAll() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            JSONObject all = new JSONObject(cm.getPrimaryClip().getItemAt(0).getText().toString());
            JSONObject imp = sanitizeScene(all.optJSONObject("scene"));
            if (imp != null) scene = imp;
            getPreferences(MODE_PRIVATE).edit()
                .putString("soundLogJson", all.optString("soundLogJson", "[]"))
                .putString("customPhrases", all.optString("customPhrases", ""))
                .putString("pyProjects", all.optString("pyProjects", "{}")).apply();
            selected = 0; syncPanel(); pushScene();
            toast("استُعيد النسخ الاحتياطي");
        } catch (Exception e) { toast("لا نسخ احتياطي صالح في الحافظة"); }
    }
    void showLicenses() {
        String[] files = assetList("licenses");
        StringBuilder sb = new StringBuilder("سجل التراخيص:\n• الخطوط الـ39: رخصها في assets/licenses (")
            .append(files.length).append(" ملف رخصة) وتبقى مع أي إعادة توزيع، ولا تُباع خطوط OFL وحدها.\n");
        sb.append("• الخلفيات والأصوات والموسيقى والأمثلة: مولّدة خصيصًا لـWALIBRA، عمل أصلي بلا حقوق خارجية.\n");
        sb.append("• موسيقى تستوردها بنفسك: حقوقها عليك، والمنصة قد تكتم الصوت أو تحذف البث لمحتوى محمي.");
        new AlertDialog.Builder(this).setTitle("سجل التراخيص").setMessage(sb.toString())
            .setPositiveButton("تم", null).show();
    }

    // ---------- performance / preflight / export ----------
    void cyclePerf(Button b) {
        String[] m = {"خفيف", "متوازن", "كامل"};
        perfMode = m[(Arrays.asList(m).indexOf(perfMode) + 1) % m.length];
        b.setText("الأداء: " + perfMode);
        toast(perfMode.equals("خفيف") ? "وضع خفيف: مناطق أقل وانتقالات بسيطة" : "وضع " + perfMode);
    }
    void preflight() { preflightReal(); }
    void batteryInfo() {
        Intent i = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int level = i == null ? -1 : i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int temp = i == null ? -1 : i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10;
        String advice = temp >= 42 ? "الحرارة مرتفعة: خفّف الفيديو والتأثيرات" : "الحرارة مقبولة";
        toast("البطارية " + level + "% — الحرارة " + temp + "° — " + advice);
        if (temp >= 42) perfMode = "خفيف";
    }
    void exportScene() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("WALIBRA", scene.toString()));
        toast("نُسخ المشهد، الصقه حيث تريد حفظه");
    }
    void importScene() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        try {
            String t = cm.getPrimaryClip().getItemAt(0).getText().toString();
            JSONObject imp = sanitizeScene(new JSONObject(t)); if (imp == null) throw new Exception("bad scene"); scene = imp; selected = 0; sceneStartMs = System.currentTimeMillis();
            syncPanel(); pushScene(); toast("استُورد المشهد");
        } catch (Exception e) { toast("لا مشهد صالح في الحافظة"); }
    }

    // ---------- roles & networking ----------
    void startSingle() { role = Role.SINGLE; buildStageUi(true); setStatus("جهاز واحد — الجدولة تعمل وحدها، والزر العائم للتحكم"); }
    void startSender() {
        role = Role.SENDER;
        pairingCode = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000)); failedPairings = 0; pairingSalt = derivedSalt(pairingCode); // QR يحمله، والإدخال اليدوي يشتقه من الرمز
        buildStageUi(true);
        setStatus("١ صِل الجهازين بنفس الشبكة  ٢ على المستقبل أدخل الرمز " + pairingCode + "  ٣ وافق هنا");
        startBeacon();
        io.execute(() -> {
            try {
                server = new ServerSocket(PORT);
                while (role == Role.SENDER && !destroyed) {
                    Socket s = server.accept();
                    io.execute(() -> handlePeer(s, true));
                }
            } catch (Exception e) { showRetry("تعذر فتح منفذ الاتصال. أغلق التطبيق وافتحه، وتأكد أن نقطة الاتصال تعمل."); }
        });
    }
    /** UDP beacon so the receiver finds this sender alone. Host+port
        only — the pairing code is never broadcast. */
    void startBeacon() {
        if (beaconOn) return;
        beaconOn = true;
        acquireMulticastLock();
        io.execute(() -> {
            try {
                beaconSocket = new DatagramSocket();
                beaconSocket.setBroadcast(true);
                while (beaconOn && role == Role.SENDER && !destroyed) {
                    String ip = localIp();
                    if (TransferEngine.isValidIpv4(ip)) {
                        byte[] data = TransferEngine.beaconPayload(ip, PORT).getBytes(StandardCharsets.UTF_8);
                        for (String target : new String[]{"255.255.255.255",
                                ip.substring(0, ip.lastIndexOf('.') + 1) + "255"}) {
                            try { beaconSocket.send(new DatagramPacket(data, data.length,
                                    InetAddress.getByName(target), TransferEngine.DISCOVERY_PORT)); }
                            catch (Exception e) {}
                        }
                    }
                    Thread.sleep(1000);
                }
            } catch (Exception e) {
                // Beacon is a convenience; manual IP/QR still work.
            } finally { beaconOn = false; }
        });
    }
    void acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                multicastLock = wm.createMulticastLock("walibra-discovery");
                multicastLock.setReferenceCounted(false);
            }
            if (!multicastLock.isHeld()) multicastLock.acquire();
        } catch (Exception e) {}
    }
    /** Listen once for a sender beacon; returns its host or null. */
    String listenBeaconOnce(int timeoutMs) {
        DatagramSocket ds = null;
        try {
            acquireMulticastLock();
            ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(TransferEngine.DISCOVERY_PORT));
            ds.setSoTimeout(timeoutMs);
            byte[] buf = new byte[128];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            ds.receive(pkt);
            String[] parsed = TransferEngine.parseBeacon(
                    new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8));
            if (parsed == null) return null;
            // Prefer the packet source: it is the sender as this network
            // sees it, even if the sender picked a wrong local interface.
            String src = pkt.getAddress() == null ? null : pkt.getAddress().getHostAddress();
            return TransferEngine.isValidIpv4(src) ? src : parsed[0];
        } catch (Exception e) {
            return null;
        } finally { if (ds != null) ds.close(); }
    }
    /** Short TCP probes of likely sender addresses; returns host or null. */
    String probeCandidates(boolean fullSubnet) {
        String last = getPreferences(MODE_PRIVATE).getString("lastIp", "");
        List<String> hosts = TransferEngine.discoveryCandidates(localIp(), last);
        String found = probeHosts(hosts);
        if (found == null && fullSubnet) found = probeHosts(TransferEngine.subnetHosts(localIp()));
        return found;
    }
    String probeHosts(List<String> hosts) {
        ExecutorService pool = Executors.newFixedThreadPool(24);
        try {
            List<Future<String>> futs = new ArrayList<>();
            for (String h : hosts) futs.add(pool.submit(() -> {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(h, PORT), 400);
                    return h;
                } catch (Exception e) { return null; }
            }));
            for (Future<String> f : futs) {
                try { String r = f.get(3, TimeUnit.SECONDS); if (r != null) return r; }
                catch (Exception e) {}
            }
            return null;
        } finally { pool.shutdownNow(); }
    }
    /** Beacon first (fast), then likely addresses. Null = not found yet. */
    String discoverSender(boolean fullSubnet) {
        String host = listenBeaconOnce(2500);
        if (host == null) host = probeCandidates(fullSubnet);
        return host;
    }
    void startReceiver() {
        role = Role.RECEIVER;
        LinearLayout l = col(); l.setPadding(48, 64, 48, 48); l.setBackgroundColor(Color.WHITE);
        l.addView(title("المستقبل", 36, NAVY));
        l.addView(label("الاتصال في ٣ خطوات:\n١ صِل الجهازين بنقطة اتصال واحدة أو الواي فاي نفسه (دون نت).\n٢ انتظر «وُجد المرسل» هنا، ثم أدخل رمز الستة أرقام من شاشة المرسل.\n٣ اضغط «اتصل» ووافق على المرسل.", 17));
        discoverStatus = label("نبحث عن المرسل تلقائيًا…", 17);
        l.addView(discoverStatus);
        codeInput = input("رمز الاقتران — ٦ أرقام من شاشة المرسل", "");
        codeInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        l.addView(codeInput);
        ipInput = input("عنوان المرسل (يُملأ وحده — يدوي عند الحاجة فقط)",
                getPreferences(MODE_PRIVATE).getString("lastIp", ""));
        l.addView(ipInput);
        l.addView(bigBtn("اتصل بالمرسل", v -> connectReceiver()));
        l.addView(bigBtn("ابحث عن المرسل تلقائيًا من جديد", v -> searchSenderUi(true)));
        l.addView(bigBtn("امسح QR من المرسل (بديل سريع)", v -> {
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            try { startActivityForResult(i, 99); } catch (Exception e) { toast("لا كاميرا متاحة، أدخل الرمز يدويًا"); }
        }));
        l.addView(bigBtn("Wi-Fi Direct: ابحث عن المرسل", v -> wifiDirectReceiver()));
        l.addView(bigBtn("قطع Wi-Fi Direct", v -> wifiDirectOff()));
        l.addView(bigBtn("رجوع", v -> showHome()));
        setContentView(l);
        searchSenderUi(false);
    }
    void searchSenderUi(boolean fullSubnet) {
        if (discoveryOn) return;
        discoveryOn = true;
        ui.post(() -> { if (discoverStatus != null) discoverStatus.setText("نبحث عن المرسل تلقائيًا…"); });
        io.execute(() -> {
            String host = discoverSender(fullSubnet);
            discoveryOn = false;
            ui.post(() -> {
                if (role != Role.RECEIVER || discoverStatus == null) return;
                if (host != null) {
                    if (ipInput != null) ipInput.setText(host);
                    discoverStatus.setText("وُجد المرسل تلقائيًا ✓ الآن أدخل الرمز واضغط «اتصل بالمرسل».");
                } else {
                    discoverStatus.setText("لم نجد المرسل بعد. تأكد: ١ فتحت «جهاز مرسل» على الهاتف الآخر ٢ الجهازان على الشبكة نفسها، ثم اضغط «ابحث من جديد».");
                }
            });
        });
    }
    void connectReceiver() {
        String code = codeInput == null ? pairingCode : codeInput.getText().toString().trim();
        String ip = ipInput == null ? receiverIp : ipInput.getText().toString().trim();
        if (!TransferEngine.isValidCode(code)) { toast(TransferEngine.friendlyError("badcode")); return; }
        if (!ip.isEmpty() && !TransferEngine.isValidIpv4(ip)) { toast(TransferEngine.friendlyError("badip")); return; }
        pairingCode = code; receiverIp = ip;
        if (!ip.isEmpty()) getPreferences(MODE_PRIVATE).edit().putString("lastIp", ip).apply();
        stopReconnect = false;
        buildStageUi(false);
        setStatus("جارٍ الاتصال بالمرسل…");
        if (reconnectLoopOn) return;
        reconnectLoopOn = true;
        io.execute(() -> {
            int attempt = 0;
            try {
                while (role == Role.RECEIVER && !stopReconnect && !destroyed) {
                    try {
                        if (!TransferEngine.isValidIpv4(receiverIp)) {
                            setStatus("نبحث عن المرسل تلقائيًا…");
                            String host = discoverSender(false);
                            if (host == null) throw new NoRouteToHostException("not found");
                            receiverIp = host;
                            getPreferences(MODE_PRIVATE).edit().putString("lastIp", host).apply();
                        }
                        setStatus(attempt == 0 ? "جارٍ الاتصال بالمرسل…"
                                : "محاولة " + (attempt + 1) + " — جارٍ الاتصال بالمرسل…");
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(receiverIp, PORT), 5000);
                        attempt = 0;
                        handlePeer(s, false); // returns on disconnect/reject
                        if (stopReconnect) break; // rejected: user must fix code
                        throw new IOException("disconnected");
                    } catch (Exception e) {
                        if (stopReconnect || destroyed || role != Role.RECEIVER) break;
                        attempt++;
                        String kind = e instanceof SocketTimeoutException ? "timeout"
                                : e instanceof ConnectException ? "refused"
                                : e instanceof NoRouteToHostException ? "noroute" : "unknown";
                        // A moved sender (new hotspot IP) is re-found, not retried blind.
                        if (attempt % 3 == 0) receiverIp = "";
                        showRetry(TransferEngine.friendlyError(kind)
                                + " (محاولة " + attempt + "، إعادة تلقائية بعد لحظات)");
                        try { Thread.sleep(TransferEngine.backoffMs(attempt - 1)); }
                        catch (InterruptedException x) { return; }
                    }
                }
            } finally { reconnectLoopOn = false; }
        });
    }
    void handlePeer(Socket s, boolean isSender) {
        DataInputStream pin = null; DataOutputStream pout = null;
        boolean authed = false;
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(60000); // unauthenticated peers cannot linger
            pin = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            pout = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            if (!isSender) {
                socket = s; in = pin; out = pout;
                if (pairingSalt == null) pairingSalt = derivedSalt(pairingCode);
                secure = SecureChannel.responder(pairingCode.toCharArray(), pairingSalt);
                String nonce = UUID.randomUUID().toString().substring(0, 8);
                JSONObject hello = msg("hello", pairingCode);
                try { hello.put("nonce", nonce); hello.put("token", sessionToken); } catch (Exception e) {}
                sendJson(hello);
                setStatus("رقم التحقق: " + FrameCodec.verificationNumber(pairingCode, nonce) + " — وافق على المرسل");
            }
            if (isSender) secure = SecureChannel.initiator(pairingCode.toCharArray(), pairingSalt);
            String frame;
            while ((frame = secure.readSealedFrame(pin)) != null) {
                JSONObject m = new JSONObject(frame);
                String type = m.optString("type");
                if (isSender && !authed) {
                    if (!type.equals("hello")) break; // nothing before pairing
                    String code = m.optString("body"), nonce = m.optString("nonce"), tok = m.optString("token");
                    boolean known = !sessionToken.isEmpty() && sessionToken.equals(tok);
                    if (!known && !code.equals(pairingCode)) {
                        failedPairings++;
                        sendJsonTo(pout, msg("reject", "رمز خاطئ"));
                        if (failedPairings >= 5) {
                            // Rotate the code after repeated guessing.
                            pairingCode = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000));
                            failedPairings = 0;
                            ui.post(() -> { buildPanel(); setStatus("تغيّر رمز الاقتران بعد محاولات خاطئة: " + pairingCode); });
                        }
                        break;
                    }
                    if (known) {
                        authed = true; socket = s; in = pin; out = pout;
                        s.setSoTimeout(0); approvePeer();
                    } else {
                        if (pairingDialogOpen) { sendJsonTo(pout, msg("reject", "طلب آخر قيد المراجعة")); break; }
                        pairingDialogOpen = true;
                        String verify = FrameCodec.verificationNumber(pairingCode, nonce);
                        DataOutputStream fpout = pout;
                        ui.post(() -> new AlertDialog.Builder(this).setTitle("طلب اقتران مستقبل")
                            .setMessage("رقم التحقق على الشاشتين: " + verify + "\nوافق فقط إن تطابق الرقم على جهازك الثاني.")
                            .setPositiveButton("موافق، صِله", (d, w) -> {
                                pairingDialogOpen = false;
                                socket = s; out = fpout;
                                try { s.setSoTimeout(0); } catch (Exception e) {}
                                approvePeer();
                            })
                            .setNegativeButton("رفض", (d, w) -> {
                                pairingDialogOpen = false;
                                sendJsonTo(fpout, msg("reject", "رُفض"));
                                try { s.close(); } catch (Exception e) {}
                            })
                            .setOnCancelListener(d -> { pairingDialogOpen = false; try { s.close(); } catch (Exception e) {} })
                            .show());
                        // Wait for the dialog decision on this thread.
                        while (pairingDialogOpen && !s.isClosed()) Thread.sleep(200);
                        if (s.isClosed() || out != pout) break;
                        authed = true;
                    }
                    continue;
                }
                if (!isSender && !authed) {
                    if (type.equals("approved")) {
                        String tok = m.optString("token");
                        if (!tok.equals(sessionToken)) sceneVersion = 0; // new sender session
                        sessionToken = tok; connected = true; approved = true; authed = true;
                        s.setSoTimeout(0);
                        lastPongMs = System.currentTimeMillis();
                        hideProgress(); setStatus("متصل ✓ بانتظار المشهد المعتمد");
                    } else if (type.equals("reject")) {
                        stopReconnect = true; showRetry(TransferEngine.friendlyError("rejected") + " اضغط «حاول من جديد» لتصحيح الرمز."); break;
                    }
                    continue; // ignore everything else before approval
                }
                // Authenticated: enforce direction of each message type.
                if (isSender) {
                    if (type.equals("pong")) {
                        lastPongMs = System.currentTimeMillis(); connected = true;
                        long t0 = m.optLong("t", 0);
                        if (t0 > 0) lastRtt = (System.currentTimeMillis() - t0) + "ms";
                    } else if (type.equals("status")) {
                        receiverStatus = m.optString("body");
                    } else if (type.equals("file_resume") || type.equals("file_ack")) {
                        long off = Math.max(0, m.optLong("offset", 0));
                        long now = System.currentTimeMillis();
                        synchronized (ackLock) {
                            if (type.equals("file_resume")) resumeOffset = off;
                            if (off > ackedBytes) {
                                if (lastAckMs > 0 && now > lastAckMs && off > lastAckBytes) {
                                    long inst = (off - lastAckBytes) * 1000 / (now - lastAckMs);
                                    linkBps = linkBps <= 0 ? inst : (linkBps * 2 + inst) / 3;
                                }
                                ackedBytes = off; lastAckBytes = off; lastAckMs = now;
                            }
                            ackLock.notifyAll();
                        }
                        lastPongMs = now; connected = true;
                        if (pendingSendFile != null && sendingFile)
                            showProgress("يرسل الفيديو…", ackedBytes, pendingSendFile.length(), false);
                    } else if (type.equals("file_ready")) {
                        lastPongMs = System.currentTimeMillis(); connected = true;
                        if ("ok".equals(m.optString("body"))) {
                            hideProgress();
                            setStatus("الفيديو جاهز على المستقبل ✓ يعرض الآن");
                            pendingSendFile = null; pendingSendName = "";
                            try { scene.optJSONObject("video").put("playing", true); } catch (Exception e) {}
                            pushScene();
                        } else {
                            showRetry("وصل الفيديو لكن تعذر تجهيزه على المستقبل. جرّب نسخة أخف أو أعد الإرسال.");
                        }
                    }
                    continue;
                }
                switch (type) {
                    case "scene": {
                        long ver = m.optLong("version");
                        if (ver <= sceneVersion && sceneVersion != 0) break;
                        JSONObject incoming = sanitizeScene(new JSONObject(m.optString("body")));
                        if (incoming == null) break;
                        sceneVersion = ver; scene = incoming;
                        long epoch = m.optLong("epoch", 0);
                        if (epoch > 0) sceneStartMs = epoch;
                        connected = true; lastPongMs = System.currentTimeMillis();
                        refresh(); applyVideo();
                        setStatus("يعرض المشهد المعتمد رقم " + ver);
                        break;
                    }
                    case "ping": {
                        JSONObject pong = msg("pong", "");
                        try { pong.put("t", m.optLong("t", 0)); } catch (Exception e) {}
                        sendJson(pong); break;
                    }
                    case "speak": ui.post(() -> {
                        ttsRate = (float) m.optDouble("rate", 1); ttsPitch = (float) m.optDouble("pitch", 1);
                        speakLocal(m.optString("body"));
                    }); break;
                    case "tone": ui.post(this::toneLocal); break;
                    case "sound": ui.post(() -> {
                        String name = m.optString("body");
                        if (name.isEmpty()) stopMusic(false);
                        else if (BundledAssets.safeSoundName(name)) playAssetSound(name, m.optBoolean("loop"), false);
                    }); break;
                    case "soundtest": ui.post(() -> {
                        visualAlert("🔔 اختبار صوت — هل تسمع من جهاز ثالث؟");
                        playTestTone();
                        speakLocal(m.optString("body"));
                    }); break;
                    case "font": {
                        try {
                            byte[] data = Base64.decode(m.optString("body"), Base64.DEFAULT);
                            if (data.length > 3_000_000) break;
                            File ff = new File(getCacheDir(), "custom_font.ttf");
                            try (FileOutputStream fos = new FileOutputStream(ff)) { fos.write(data); }
                            ui.post(() -> { StageView.customFont = Typeface.createFromFile(ff); refresh(); });
                        } catch (Exception e) {}
                        break;
                    }
                    case "file_begin": {
                        String name = m.optString("body").toLowerCase(Locale.US);
                        String ext = name.endsWith(".mp3") ? ".mp3" : name.endsWith(".m4a") ? ".m4a"
                                : name.endsWith(".ogg") ? ".ogg" : ".mp4";
                        pendingVideoName = "media" + ext; // never trust peer path
                        recvFileId = m.optString("id", "");
                        recvTotal = m.optLong("total", 0);
                        recvLegacy = recvTotal <= 0;
                        File part = new File(getCacheDir(), "walibra_media" + ext + ".part");
                        long have = 0;
                        // Resume only the exact same file version.
                        String savedId = getPreferences(MODE_PRIVATE).getString("recvFileId", "");
                        long savedTotal = getPreferences(MODE_PRIVATE).getLong("recvTotal", 0);
                        if (!recvLegacy && recvFileId.equals(savedId) && recvTotal == savedTotal && part.exists())
                            have = Math.min(part.length(), recvTotal);
                        else {
                            try (FileOutputStream fos = new FileOutputStream(part)) { /* truncate */ }
                            getPreferences(MODE_PRIVATE).edit()
                                    .putString("recvFileId", recvFileId).putLong("recvTotal", recvTotal).apply();
                        }
                        videoFile = part;
                        recvTracker = new TransferEngine.ResumeTracker(
                                recvLegacy ? TransferEngine.MAX_FILE_BYTES : recvTotal, have);
                        receivedFileBytes = have; receivingFile = true;
                        videoPrepared = false; videoStage = TransferEngine.Stage.RECEIVING;
                        ui.post(() -> { if (videoView != null) videoView.setVisibility(View.GONE); });
                        try {
                            if (recvRaf != null) recvRaf.close();
                            recvRaf = new RandomAccessFile(part, "rw");
                            recvRaf.seek(have);
                        } catch (Exception e) { receivingFile = false; break; }
                        JSONObject resume = msg("file_resume", "");
                        try { resume.put("id", recvFileId); resume.put("offset", have); } catch (Exception e) {}
                        sendJson(resume);
                        if (have > 0 && recvTotal > 0) {
                            setStatus("نكمل استقبال الفيديو من " + TransferEngine.percent(have, recvTotal)
                                    + "% — لا نبدأ من الصفر");
                            showProgress("يستقبل الفيديو…", have, recvTotal, false);
                        } else setStatus("يستقبل الفيديو…");
                        break;
                    }
                    case "file_chunk": {
                        if (!receivingFile || videoFile == null || recvRaf == null) break;
                        byte[] data;
                        try { data = Base64.decode(m.optString("body"), Base64.DEFAULT); }
                        catch (Exception e) { break; }
                        long offset = m.optLong("offset", receivedFileBytes);
                        int write = recvTracker.accept(offset, data.length);
                        if (write > 0) {
                            try {
                                recvRaf.seek(recvTracker.contiguous() - write);
                                recvRaf.write(data, data.length - write, write);
                            } catch (Exception e) { break; }
                            receivedFileBytes = recvTracker.contiguous();
                        }
                        lastPongMs = System.currentTimeMillis(); connected = true; // transfer = activity
                        if (receivedFileBytes > TransferEngine.MAX_FILE_BYTES) {
                            receivingFile = false; showRetry("رُفض ملف أكبر من 120MB — اختر نسخة أخف."); break;
                        }
                        long now = System.currentTimeMillis();
                        boolean gap = write == 0 && offset > recvTracker.contiguous();
                        if (gap || now - lastAckSentMs >= 300 || recvTracker.isComplete()) {
                            lastAckSentMs = now;
                            JSONObject ack = msg("file_ack", "");
                            try { ack.put("id", recvFileId); ack.put("offset", recvTracker.contiguous()); }
                            catch (Exception e) {}
                            sendJson(ack);
                            if (recvTotal > 0)
                                showProgress("يستقبل الفيديو…", receivedFileBytes, recvTotal, false);
                        }
                        break;
                    }
                    case "file_done": {
                        if (!receivingFile) break;
                        receivingFile = false;
                        try { if (recvRaf != null) { recvRaf.close(); recvRaf = null; } } catch (Exception e) {}
                        File part = videoFile;
                        if (!recvLegacy && (recvTracker == null || !recvTracker.isComplete()
                                || part == null || part.length() != recvTotal)) {
                            // Keep the .part: next send resumes from here.
                            long have = recvTracker == null ? 0 : recvTracker.contiguous();
                            showRetry("وصل الفيديو ناقصًا (" + TransferEngine.percent(have, recvTotal)
                                    + "%) — اضغط «إعادة إرسال» على المرسل وسنكمل من هنا.");
                            JSONObject resume = msg("file_resume", "");
                            try { resume.put("id", recvFileId); resume.put("offset", have); } catch (Exception e) {}
                            sendJson(resume);
                            break;
                        }
                        videoStage = TransferEngine.Stage.VERIFYING;
                        setStatus(TransferEngine.stageArabic(TransferEngine.Stage.VERIFYING));
                        String ext = pendingVideoName.endsWith(".mp4") ? ".mp4"
                                : pendingVideoName.substring(pendingVideoName.lastIndexOf('.'));
                        File done = new File(getCacheDir(), "walibra_media" + ext);
                        if (done.exists()) done.delete();
                        if (part == null || !part.renameTo(done)) {
                            videoStage = TransferEngine.Stage.FAILED;
                            showRetry(TransferEngine.stageArabic(TransferEngine.Stage.FAILED));
                            sendJson(msg("file_ready", "error"));
                            break;
                        }
                        getPreferences(MODE_PRIVATE).edit().remove("recvFileId").remove("recvTotal").apply();
                        videoFile = done;
                        if (ext.equals(".mp4")) {
                            // Pre-prepare on the receiver; applyVideo's gate
                            // shows it only after onPrepared, then file_ready.
                            lastVideoPath = ""; videoPrepared = false;
                            videoStage = TransferEngine.Stage.PREPARING;
                            setStatus(TransferEngine.stageArabic(TransferEngine.Stage.PREPARING));
                            applyVideo();
                        } else {
                            playMusic(videoFile);
                            hideProgress(); setStatus("وصل الملف وجاهز ✓");
                            sendJson(msg("file_ready", "ok"));
                        }
                        break;
                    }
                    default: break;
                }
            }
        } catch (Exception e) {
            // fall through to safe break
        } finally {
            if (socket == s) { connected = false; approved = false; }
            if (role == Role.RECEIVER && socket == s) {
                // Persist the partial video so the next send resumes.
                if (receivingFile && recvRaf != null) {
                    try { recvRaf.getFD().sync(); recvRaf.close(); } catch (Exception e) {}
                    recvRaf = null; receivingFile = false;
                    videoStage = TransferEngine.Stage.EMPTY;
                }
                try { scene.put("break", true); } catch (Exception e) {}
                refresh(); setStatus("استراحة آمنة — انقطع الاتصال، إعادة اتصال تلقائية وما وصل من الفيديو محفوظ للاستئناف");
            } else if (role == Role.SENDER && socket == s) { setStatus("انقطع المستقبل — بانتظار عودته"); vibrate(300); }
            try { s.close(); } catch (Exception e) {}
        }
    }
    /** Validate/clamp a scene from the peer or clipboard so bad data cannot crash rendering. */
    JSONObject sanitizeScene(JSONObject s) {
        try {
            if (s == null) return null;
            JSONArray r = s.optJSONArray("regions");
            if (r == null) return null;
            JSONArray clean = new JSONArray();
            for (int i = 0; i < Math.min(24, r.length()); i++) {
                JSONObject reg = r.optJSONObject(i); if (reg == null) continue;
                reg.put("x", clamp(reg.optInt("x"), -200, STAGE_W));
                reg.put("y", clamp(reg.optInt("y"), -200, STAGE_H));
                reg.put("w", clamp(reg.optInt("w", 100), 10, STAGE_W));
                reg.put("h", clamp(reg.optInt("h", 100), 10, STAGE_H));
                reg.put("size", clamp(reg.optInt("size", 60), 10, 300));
                String t = reg.optString("text");
                if (t.length() > 4000) reg.put("text", t.substring(0, 4000));
                if (reg.optString("img").length() > 3_000_000) reg.put("img", "");
                JSONArray gal = reg.optJSONArray("gallery");
                if (gal != null) {
                    JSONArray cg = new JSONArray();
                    for (int j = 0; j < Math.min(12, gal.length()); j++)
                        if (gal.optString(j).length() <= 3_000_000) cg.put(gal.optString(j));
                    reg.put("gallery", cg);
                }
                JSONArray strokes = reg.optJSONArray("strokes");
                if (strokes != null) {
                    JSONArray cs = new JSONArray(); int points = 0;
                    for (int j = 0; j < Math.min(200, strokes.length()) && points < 5000; j++) {
                        JSONArray st = strokes.optJSONArray(j); if (st == null) continue;
                        JSONArray cst = new JSONArray();
                        for (int k = 0; k < st.length() && points < 5000; k++, points++) cst.put(st.opt(k));
                        cs.put(cst);
                    }
                    reg.put("strokes", cs);
                }
                clean.put(reg);
            }
            if (clean.length() == 0) return null;
            s.put("regions", clean);
            if (!s.optString("bgImg").matches("[A-Za-z0-9._-]+\\.jpg")) s.put("bgImg", "");
            JSONObject q = s.optJSONObject("quiz");
            if (q != null) {
                JSONArray qs = q.optJSONArray("questions");
                if (qs != null) {
                    JSONArray cq = new JSONArray();
                    for (int i = 0; i < Math.min(100, qs.length()); i++) {
                        JSONObject cur = qs.optJSONObject(i); if (cur == null) continue;
                        JSONArray opts = cur.optJSONArray("opts");
                        if (opts == null || opts.length() < 2) continue;
                        JSONArray co = new JSONArray();
                        for (int j = 0; j < Math.min(4, opts.length()); j++) co.put(opts.optString(j));
                        cur.put("opts", co);
                        cur.put("correct", clamp(cur.optInt("correct"), 0, co.length() - 1));
                        cq.put(cur);
                    }
                    q.put("questions", cq);
                    q.put("idx", cq.length() == 0 ? 0 : clamp(q.optInt("idx"), 0, cq.length() - 1));
                }
            }
            return s;
        } catch (Exception e) { return null; }
    }
    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    void toneLocal() { try { new ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 250); } catch (Exception e) {} }
    void approvePeer() {
        if (sessionToken.isEmpty()) sessionToken = UUID.randomUUID().toString();
        JSONObject m = msg("approved", ""); try { m.put("token", sessionToken); } catch (Exception e) {}
        sendJson(m);
        connected = true; approved = true; lastPongMs = System.currentTimeMillis();
        hideProgress();
        setStatus("مقترن بالمستقبل ✓ — اعرض الآن");
        pushScene();
        if (pendingSendFile != null && pendingSendFile.exists() && !sendingFile) {
            setStatus("عاد الاتصال — نكمل إرسال الفيديو من حيث توقف");
            io.execute(() -> sendFile(pendingSendFile, pendingSendName));
        }
    }
    JSONObject msg(String type, String body) {
        JSONObject m = new JSONObject();
        try { m.put("type", type); m.put("body", body); } catch (Exception e) {}
        return m;
    }
    static byte[] derivedSalt(String code) {
        try { return Arrays.copyOf(java.security.MessageDigest.getInstance("SHA-256")
            .digest(("WALIBRA-salt:"+code).getBytes(StandardCharsets.UTF_8)), 16); }
        catch (Exception e) { return new byte[16]; }
    }
    void sendJsonTo(DataOutputStream target, JSONObject m) {
        if (target == null) return;
        String payload = m.toString();
        SecureChannel sc = secure;
        writer.execute(() -> {
            synchronized (writeLock) {
                try { if (sc != null) sc.writeSealedFrame(target, payload); else FrameCodec.writeFrame(target, payload); }
                catch (Exception e) {}
            }
        });
    }
    void sendJson(JSONObject m) { sendJsonTo(out, m); }
    void pushScene() {
        refresh();
        if (!undoing && (role == Role.SENDER || role == Role.SINGLE)) {
            String snap = scene.toString();
            if (!snap.equals(lastSnapshot)) {
                if (!lastSnapshot.isEmpty()) {
                    undoStack.add(lastSnapshot);
                    if (undoStack.size() > 30) undoStack.remove(0);
                }
                lastSnapshot = snap;
            }
        }
        if (role != Role.SENDER) return;
        sceneVersion++;
        JSONObject m = msg("scene", scene.toString());
        try { m.put("version", sceneVersion); m.put("epoch", sceneStartMs); } catch (Exception e) {}
        sendJson(m);
        setStatus(connected ? "أُرسل المشهد رقم " + sceneVersion : "المشهد جاهز — سيصل عند اقتران المستقبل");
    }
    String localIp() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                Enumeration<InetAddress> addrs = ifs.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception e) {}
        return "غير معروف — فعّل نقطة الاتصال";
    }

    // ---------- files ----------
    void pickFile(int kind) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType(kind == 1 ? "image/*" : kind == 2 ? "video/*" : kind == 3 ? "audio/*" : "*/*");
        startActivityForResult(i, kind);
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == 99) {
            try {
                Bitmap bmp = (Bitmap) data.getExtras().get("data");
                int w=bmp.getWidth(), h=bmp.getHeight(); int[] lum=new int[w*h];
                for(int y=0;y<h;y++)for(int x=0;x<w;x++){int c=bmp.getPixel(x,y); lum[y*w+x]=(Color.red(c)+Color.green(c)+Color.blue(c))/3;}
                QrCodec.PairingInfo info = QrCodec.parsePairing(QrCodec.decodeGrayscale(lum,w,h));
                ipInput.setText(info.host()); codeInput.setText(info.code());
                if (info.hasSalt()) pairingSalt = info.salt();
                toast("قُرئ QR — اضغط اتصل بالمرسل");
            } catch (Exception e) { toast("تعذر قراءة QR، قرّب الكاميرا وحاول أو أدخل يدويًا"); }
            return;
        }
        if (data.getData() == null) return;
        Uri uri = data.getData();
        io.execute(() -> {
            try {
                if (req == 1) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeStream(getContentResolver().openInputStream(uri), null, bounds);
                    if (bounds.outWidth <= 0) throw new IOException("bad image");
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 1;
                    while (bounds.outWidth / opts.inSampleSize > 1440) opts.inSampleSize *= 2;
                    Bitmap bmp = BitmapFactory.decodeStream(getContentResolver().openInputStream(uri), null, opts);
                    if (bmp == null) throw new IOException("bad image");
                    Bitmap small = Bitmap.createScaledBitmap(bmp, 720, Math.max(1, 720 * bmp.getHeight() / bmp.getWidth()), true);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    small.compress(Bitmap.CompressFormat.JPEG, 78, bos);
                    String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                    ui.post(() -> {
                        JSONObject s = sel();
                        if (s == null || !s.optString("type").equals("image")) { addRegion("image"); s = sel(); }
                        try { s.put("img", b64); s.put("text", ""); } catch (Exception e) {}
                        refresh(); pushScene();
                    });
                } else if (req == 4) {
                    File f = new File(getCacheDir(), "custom_font.ttf");
                    copyUri(uri, f);
                    if (f.length() > 3_000_000) { toast("الخط أكبر من 3MB"); return; }
                    byte[] fontBytes = java.nio.file.Files.readAllBytes(f.toPath());
                    sendJson(msg("font", Base64.encodeToString(fontBytes, Base64.NO_WRAP)));
                    ui.post(() -> {
                        StageView.customFont = Typeface.createFromFile(f);
                        JSONObject s2 = sel();
                        if (s2 != null) try { s2.put("font", "custom"); } catch (Exception e) {}
                        toast("استُورد خطك وطُبّق وأُرسل للمستقبل");
                        refresh(); pushScene();
                    });
                } else {
                    String ext = req == 2 ? ".mp4" : ".mp3";
                    File f = new File(getCacheDir(), "walibra_media_local" + ext);
                    copyUri(uri, f);
                    if (f.length() > 120L * 1024 * 1024) { toast("الملف أكبر من 120MB، اختر نسخة أخف"); return; }
                    videoFile = f;
                    // Not playing yet: playback starts only after the
                    // receiver verifies + prepares it (file_ready gate).
                    ui.post(() -> {
                        try {
                            scene.optJSONObject("video").put("name", f.getName());
                            scene.optJSONObject("video").put("playing", false);
                            scene.optJSONObject("video").put("pos", 0);
                        } catch (Exception e) {}
                        if (req == 3) playMusic(f); else { lastVideoPath = ""; applyVideo(); }
                    });
                    if (req == 2 && role == Role.SENDER) {
                        TransferEngine.Advice advice = TransferEngine.qualityAdvice(
                                f.length(), videoDurationSec(f), linkBps);
                        if (advice.needsLighterCopy) {
                            // Quality choice for this network, in simple Arabic.
                            ui.post(() -> new AlertDialog.Builder(this)
                                    .setTitle("فيديو كبير على هذه الشبكة")
                                    .setMessage(advice.arabic
                                            + "\n\nالإرسال كما هو آمن: أجزاء صغيرة وشريط تقدم واستئناف عند القطع، لكنه يأخذ وقتًا."
                                            + "\nأو اضغطه داخل التطبيق الآن إلى نسخة أخف تصل أسرع.")
                                    .setPositiveButton("أرسله كما هو", (d, w) ->
                                            io.execute(() -> { pushScene(); sendFile(f, "media.mp4"); }))
                                    .setNegativeButton("اضغطه داخل التطبيق ثم أرسله", (d, w) -> compressAndSend(f))
                                    .setNeutralButton("إلغاء", null)
                                    .show());
                            return;
                        }
                        toast(advice.arabic);
                    }
                    pushScene();
                    sendFile(f, "media" + ext);
                }
            } catch (Exception e) { toast("تعذر قراءة الملف"); }
        });
    }
    void copyUri(Uri uri, File f) throws Exception {
        long total = 0;
        try (InputStream is = getContentResolver().openInputStream(uri); FileOutputStream fos = new FileOutputStream(f)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > 120L * 1024 * 1024) throw new IOException("file too large");
                fos.write(buf, 0, n);
            }
        }
    }
    long videoDurationSec(File f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d) / 1000;
        } catch (Exception e) { return 0; }
        finally { try { r.release(); } catch (Exception e) {} }
    }
    /**
     * Hang-free send: never queue the whole file. At most
     * TransferEngine.WINDOW_CHUNKS adaptive chunks are in flight; the
     * receiver's acks release more, so heartbeat/scene frames always
     * interleave. After any cut the receiver reports its contiguous
     * offset and we resume there instead of restarting from zero.
     * Runs on an io thread; progress shown is acked (real) progress.
     */
    void sendFile(File f, String name) {
        if (role != Role.SENDER || f == null || !f.exists()) return;
        pendingSendFile = f; pendingSendName = name;
        if (out == null || !connected) {
            showRetry("الفيديو جاهز للإرسال — سيُرسل وحده عند اتصال المستقبل.");
            return;
        }
        if (sendingFile) { toast("الإرسال جارٍ — تابع شريط التقدم"); return; }
        sendingFile = true; cancelSend = false;
        long total = f.length();
        String id = TransferEngine.fileId(name, total, f.lastModified());
        try {
            JSONObject begin = msg("file_begin", name);
            begin.put("id", id); begin.put("total", total);
            begin.put("duration", videoDurationSec(f));
            synchronized (ackLock) { resumeOffset = -1; ackedBytes = 0; lastAckMs = 0; lastAckBytes = 0; }
            sendJson(begin);
            setStatus("نجهّز الإرسال — نسأل المستقبل عمّا وصله قبلًا…");
            showProgress("يرسل الفيديو…", 0, total, false);
            long offset;
            synchronized (ackLock) {
                long deadline = System.currentTimeMillis() + 3000;
                while (resumeOffset < 0 && connected && System.currentTimeMillis() < deadline)
                    ackLock.wait(250);
                offset = resumeOffset < 0 ? 0 : Math.min(resumeOffset, total);
                ackedBytes = offset; lastAckBytes = offset;
            }
            if (offset > 0)
                setStatus("نستأنف الإرسال من " + TransferEngine.percent(offset, total) + "% — لا نبدأ من الصفر");
            long sent = offset;
            boolean stalled = false;
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(offset);
                while (sent < total && !cancelSend && connected && !destroyed) {
                    int chunk = TransferEngine.chunkSizeFor(linkBps);
                    synchronized (ackLock) {
                        long lastAckSeen = ackedBytes;
                        long waitStart = System.currentTimeMillis();
                        while (TransferEngine.windowFull(sent, ackedBytes, chunk)
                                && connected && !cancelSend) {
                            ackLock.wait(500);
                            if (ackedBytes != lastAckSeen) {
                                lastAckSeen = ackedBytes;
                                waitStart = System.currentTimeMillis();
                            } else if (System.currentTimeMillis() - waitStart > 15000) {
                                stalled = true; break;
                            }
                        }
                    }
                    if (stalled || cancelSend || !connected) break;
                    byte[] buf = new byte[(int) Math.min(chunk, total - sent)];
                    int n = raf.read(buf);
                    if (n <= 0) break;
                    JSONObject m = msg("file_chunk",
                            Base64.encodeToString(n == buf.length ? buf : Arrays.copyOf(buf, n), Base64.NO_WRAP));
                    m.put("id", id); m.put("offset", sent);
                    sendJson(m);
                    sent += n;
                }
            }
            if (cancelSend) {
                showRetry("توقف الإرسال عند " + TransferEngine.percent(ackedBytes, total)
                        + "% — ما وصل محفوظ، واضغط «إعادة إرسال» للاستئناف.");
            } else if (sent >= total && connected) {
                JSONObject done = msg("file_done", name);
                done.put("id", id); done.put("total", total);
                sendJson(done);
                showProgress("وصل كاملًا — المستقبل يجهّزه…", total, total, false);
                setStatus("وصل الفيديو كاملًا — المستقبل يجهّزه للعرض…");
                // pendingSendFile clears on file_ready; if the link drops
                // first, approvePeer re-sends and resume makes it cheap.
            } else {
                showRetry("انقطع الإرسال عند " + TransferEngine.percent(ackedBytes, total)
                        + "% — سيُستأنف وحده عند عودة الاتصال، أو اضغط «حاول من جديد».");
            }
        } catch (Exception e) {
            showRetry("تعذر إرسال الفيديو الآن — ما وصل محفوظ للاستئناف. اضغط «حاول من جديد».");
        } finally {
            sendingFile = false;
        }
    }
    void playMusic(File f) {
        try {
            if (music != null) music.release();
            music = new MediaPlayer();
            music.setDataSource(f.getAbsolutePath());
            music.setLooping(true); music.prepare(); music.start();
            toast("الموسيقى تعمل — تأكد من حقوقها قبل البث");
        } catch (Exception e) { toast("تعذر تشغيل الموسيقى"); }
    }

    // ---------- tick: heartbeat, watchdog, timeline, quiz timer ----------
    void tick() {
        try {
            if (role == Role.SENDER && connected) {
                JSONObject ping = msg("ping", "");
                pingSentAt = System.currentTimeMillis();
                try { ping.put("t", pingSentAt); } catch (Exception e) {}
                sendJson(ping);
            }
            if (role == Role.RECEIVER && approved && !receivingFile && System.currentTimeMillis() - lastPongMs > 10000) {
                approved = false;
                try { scene.put("break", true); } catch (Exception e) {}
                setStatus("استراحة آمنة — فقد الاتصال");
                vibrate(200);
                try { if (socket != null) socket.close(); } catch (Exception e) {}
            }
            if (role == Role.RECEIVER && approved
                    && System.currentTimeMillis() - lastStatusSent > 5000) {
                lastStatusSent = System.currentTimeMillis();
                Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                int level = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int temp = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10;
                sendJson(msg("status", "بطارية " + level + "% — حرارة " + temp + "°"));
            }
            if (quizTimerRun) {
                int left = (int) Math.max(0, (quizDeadline - System.currentTimeMillis() + 999) / 1000);
                if (left != quizTimerSec) {
                    quizTimerSec = left;
                    try { quiz().put("timerLeft", quizTimerSec); } catch (Exception e) {}
                    if (quizTimerSec == 0) { quizTimerRun = false; quizCmd("reveal"); }
                    else if (role == Role.SENDER) pushScene();
                }
            }
            if (playlistAutoSec > 0 && !playlist.isEmpty()
                    && System.currentTimeMillis() > playlistNextAt) {
                playlistNextAt = System.currentTimeMillis() + playlistAutoSec * 1000L;
                playlistNext();
            }
            if (!captionLines.isEmpty()) {
                long el = (System.currentTimeMillis() - captionStartAt) / 1000;
                String cur = "";
                for (String line : captionLines) {
                    String[] parts = line.split("\\|", 2);
                    if (parts.length == 2) {
                        try { if (el >= Long.parseLong(parts[0].trim())) cur = parts[1].trim(); }
                        catch (Exception e) {}
                    }
                }
                if (!cur.equals(scene.optString("caption"))) {
                    try { scene.put("caption", cur); } catch (Exception e) {}
                    if (role == Role.SENDER) pushScene();
                }
            }
            refresh();
        } catch (Exception e) {}
        if (!destroyed) ui.postDelayed(this::tick, 500);
    }
    void refresh() { ui.post(() -> { if (stage != null) stage.invalidate(); }); }


    // ---------- Wi-Fi Direct (بديل دون نقطة اتصال) ----------
    WifiDirect ensureWifi() {
        if (wifi == null) wifi = new WifiDirect(this, new WifiDirect.Listener() {
            @Override public void onPeersChanged(List<WifiDirect.Peer> peers) {
                if (role != Role.RECEIVER || peers.isEmpty()) return;
                String[] names = new String[peers.size()];
                for (int i = 0; i < peers.size(); i++) names[i] = peers.get(i).displayName();
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("اختر جهاز المرسل")
                        .setItems(names, (d, w) -> { if (wifi != null) wifi.connect(peers.get(w), 0); })
                        .show();
            }
            @Override public void onGroupFormed(WifiDirect.GroupState state) {
                if (state.isGroupOwner) {
                    setStatus("قامت مجموعة Wi-Fi Direct وهذا الجهاز مالكها ✓ على المستقبل اختر هذا الجهاز ثم أدخل الرمز " + pairingCode);
                    toast("مجموعة Wi-Fi Direct جاهزة — انتظر اتصال المستقبل");
                } else {
                    String host = state.clientConnectHost();
                    if (host != null) {
                        receiverIp = host;
                        if (ipInput != null) ipInput.setText(host);
                        if (discoverStatus != null) discoverStatus.setText(
                                "اتصلنا عبر Wi-Fi Direct ✓ الآن أدخل رمز الستة أرقام واضغط «اتصل بالمرسل».");
                    } else if (wifi != null) wifi.requestConnectionInfo();
                }
            }
            @Override public void onGroupLost() { toast("انقطعت مجموعة Wi-Fi Direct"); }
            @Override public void onInfo(String m) { toast(m); }
            @Override public void onError(String m) { toast(m); }
        });
        return wifi;
    }
    boolean wifiPermissionOk() {
        WifiDirect w = ensureWifi();
        if (!w.isSupported()) { toast("هذا الجهاز لا يدعم Wi-Fi Direct، استخدم نقطة الاتصال"); return false; }
        if (w.hasPermission()) return true;
        toast(WifiDirect.permissionRationaleAr(Build.VERSION.SDK_INT));
        requestPermissions(new String[]{w.requiredPermission()}, 77);
        return false;
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req != 77) return;
        boolean ok = grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (!ok) { toast("بدون الإذن لا يعمل Wi-Fi Direct، ويمكنك استخدام نقطة الاتصال"); return; }
        if (role == Role.SENDER) wifiDirectSender();
        else if (role == Role.RECEIVER) wifiDirectReceiver();
    }
    void wifiDirectSender() {
        if (!wifiPermissionOk()) return;
        wifiWanted = true;
        ensureWifi().start();
        // Sender stays group owner so the existing socket direction holds:
        // receiver joins this group and connects to us on PORT as today.
        ensureWifi().createGroup();
        setStatus("ننشئ مجموعة Wi-Fi Direct… على المستقبل اضغط «Wi-Fi Direct: ابحث عن المرسل»");
    }
    void wifiDirectReceiver() {
        if (!wifiPermissionOk()) return;
        wifiWanted = true;
        ensureWifi().start();
        ensureWifi().startDiscovery();
        if (discoverStatus != null) discoverStatus.setText("نبحث عبر Wi-Fi Direct… تأكد أن المرسل أنشأ المجموعة، ثم اختره من القائمة.");
    }
    void wifiDirectOff() {
        wifiWanted = false;
        if (wifi != null) { wifi.disconnect(); wifi.stopDiscovery(); }
        toast("قُطع Wi-Fi Direct");
    }
    @Override protected void onResume() {
        super.onResume();
        if (wifiWanted && wifi != null) wifi.start();
    }
    @Override protected void onPause() {
        if (wifi != null) wifi.stop();
        super.onPause();
    }

    // ---------- ضغط الفيديو داخل التطبيق ----------
    void compressVideoUi() {
        if (videoFile == null || !videoFile.exists()) { toast("اختر فيديو أولًا من «اختيار فيديو وإرساله»"); return; }
        compressAndSend(videoFile);
    }
    void compressAndSend(File src) {
        String[] labels = {"خفيفة — أسرع وصولًا", "متوسطة — توازن", "عالية — أوضح"};
        VideoPlan.Quality[] qs = {VideoPlan.Quality.LIGHT, VideoPlan.Quality.MEDIUM, VideoPlan.Quality.HIGH};
        new AlertDialog.Builder(this).setTitle("ضغط الفيديو داخل التطبيق")
                .setItems(labels, (d, w) -> startCompress(src, qs[w]))
                .setNegativeButton("إلغاء", null).show();
    }
    void startCompress(File src, VideoPlan.Quality quality) {
        io.execute(() -> {
            try {
                VideoPlan.SourceInfo info = VideoCompressor.probe(src);
                VideoPlan plan = VideoPlan.forQuality(info, quality);
                File outFile = new File(getCacheDir(), "walibra_compressed.mp4");
                ui.post(() -> showProgress("يضغط الفيديو…", 0, 100, false));
                compressHandle = VideoCompressor.compress(src, outFile, plan,
                        new VideoCompressor.Listener() {
                    @Override public void onProgress(int percent) {
                        if (percent >= 0) showProgress("يضغط الفيديو…", percent, 100, false);
                    }
                    @Override public void onSuccess(VideoCompressor.Result r) {
                        hideProgress();
                        videoFile = r.output;
                        toast(r.copiedWithoutReencode
                                ? "الفيديو خفيف أصلًا، سيُرسل كما هو"
                                : "ضُغط الفيديو من " + (r.inputBytes / 1048576) + "MB إلى "
                                        + Math.max(1, r.outputBytes / 1048576) + "MB — يُرسل الآن");
                        io.execute(() -> { pushScene(); sendFile(r.output, "media.mp4"); });
                    }
                    @Override public void onError(String m) { hideProgress(); toast(m); }
                    @Override public void onCancelled() { hideProgress(); toast("أُلغي ضغط الفيديو"); }
                });
            } catch (Exception e) {
                hideProgress();
                toast(e.getMessage() != null ? e.getMessage() : "تعذر ضغط الفيديو");
            }
        });
    }

    @Override protected void onDestroy() {
        destroyed = true; role = Role.NONE;
        if (compressHandle != null) compressHandle.cancel();
        if (wifi != null) { wifi.disconnect(); wifi.close(); wifi = null; }
        beaconOn = false; discoveryOn = false; cancelSend = true;
        try { if (beaconSocket != null) beaconSocket.close(); } catch (Exception e) {}
        try { if (discoverySocket != null) discoverySocket.close(); } catch (Exception e) {}
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception e) {}
        try { if (recvRaf != null) recvRaf.close(); } catch (Exception e) {}
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow(); writer.shutdownNow();
        super.onDestroy();
        try { if (server != null) server.close(); } catch (Exception e) {}
        try { if (socket != null) socket.close(); } catch (Exception e) {}
        if (tts != null) tts.shutdown();
        if (music != null) music.release();
    }

    // ---------- stage rendering ----------
    class StageView extends View {
        static Typeface customFont;
        final Map<String, Bitmap> imgCache = new HashMap<>();
        JSONArray curStroke;
        StageView(Context c) { super(c); setBackgroundColor(Color.BLACK); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (role == Role.RECEIVER && scene.optBoolean("lock")) return true; // locked stage
            if (pointerMode && role != Role.RECEIVER) {
                float sc2 = Math.min(getWidth() / (float) STAGE_W, getHeight() / (float) STAGE_H);
                float ox2 = (getWidth() - STAGE_W * sc2) / 2, oy2 = (getHeight() - STAGE_H * sc2) / 2;
                try {
                    JSONObject ptr = scene.optJSONObject("pointer");
                    if (ptr == null) { ptr = new JSONObject(); scene.put("pointer", ptr); }
                    ptr.put("x", (int) ((e.getX() - ox2) / sc2));
                    ptr.put("y", (int) ((e.getY() - oy2) / sc2));
                    ptr.put("visible", e.getAction() != MotionEvent.ACTION_UP);
                } catch (Exception ex) {}
                if (e.getAction() == MotionEvent.ACTION_UP) pushScene();
                invalidate(); return true;
            }
            if (!drawMode || role == Role.RECEIVER) return super.onTouchEvent(e);
            JSONObject s = sel();
            if (s == null || !s.optString("type").equals("draw")) return true;
            float sc = Math.min(getWidth() / (float) STAGE_W, getHeight() / (float) STAGE_H);
            float ox = (getWidth() - STAGE_W * sc) / 2, oy = (getHeight() - STAGE_H * sc) / 2;
            int x = (int) ((e.getX() - ox) / sc), y = (int) ((e.getY() - oy) / sc);
            try {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    curStroke = new JSONArray(); s.getJSONArray("strokes").put(curStroke);
                }
                if (curStroke != null) { JSONArray p = new JSONArray(); p.put(x); p.put(y); curStroke.put(p); }
                if (e.getAction() == MotionEvent.ACTION_UP) pushScene();
            } catch (Exception ex) {}
            invalidate(); return true;
        }
        boolean timelineVisible(JSONObject r) {
            int start = r.optInt("start"), end = r.optInt("end"), rep = r.optInt("repeat");
            long t = (System.currentTimeMillis() - sceneStartMs) / 1000;
            if (rep > 0) t = t % rep;
            if (t < start) return false;
            return end == 0 || t < end;
        }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            float sc = Math.min(getWidth() / (float) STAGE_W, getHeight() / (float) STAGE_H);
            float ox = (getWidth() - STAGE_W * sc) / 2, oy = (getHeight() - STAGE_H * sc) / 2;
            cv.save(); cv.translate(ox, oy); cv.scale(sc, sc);
            cv.clipRect(0, 0, STAGE_W, STAGE_H);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(scene.optInt("bg", NAVY));
            cv.drawRect(0, 0, STAGE_W, STAGE_H, p);
            drawBackground(cv, p);
            if (scene.optBoolean("emergency")) {
                drawText(cv, "توقف مؤقت", 60, 800, 960, 200, 100, Color.WHITE, "sans");
                cv.restore(); return;
            }
            if (scene.optBoolean("break")) {
                drawText(cv, "نعود بعد لحظات", 60, 750, 960, 260, 110, Color.WHITE, "sans");
                drawCharacter(cv, 340, 1080, 400, 400, "ينام");
                cv.restore(); return;
            }
            JSONArray r = regions();
            List<JSONObject> sorted = new ArrayList<>();
            for (int i = 0; i < r.length(); i++) sorted.add(r.optJSONObject(i));
            sorted.sort(Comparator.comparingInt(a -> a.optInt("z")));
            for (JSONObject reg : sorted) {
                if (!reg.optBoolean("visible", true) || !timelineVisible(reg)) continue;
                drawRegion(cv, reg);
            }
            if (safeZones && role != Role.RECEIVER) {
                Paint zp=new Paint(); zp.setColor(0x88FF0000); zp.setStyle(Paint.Style.STROKE); zp.setStrokeWidth(6);
                cv.drawRect(0,1500,760,1920,zp); cv.drawRect(880,900,1080,1750,zp); cv.drawRect(0,0,1080,180,zp);
                drawText(cv,"مناطق تيك توك الآمنة",60,60,960,100,44,0xFFFF6B6B,"sans");
            }
            String fx=scene.optString("effect","");
            if(!fx.isEmpty() && System.currentTimeMillis()-scene.optLong("effectAt")<4000) {
                drawConfetti(cv, System.currentTimeMillis()-scene.optLong("effectAt"));
                drawText(cv,fx,60,300,960,300,110,GOLD,"sans");
            }
            BundledAssets.drawEffect(MainActivity.this, cv, scene); // مؤثرات PNG المدمجة
            if (gridOn && role != Role.RECEIVER) {
                Paint gp = new Paint(); gp.setColor(0x5538BDF8); gp.setStrokeWidth(2);
                for (int gx = 0; gx <= STAGE_W; gx += 90) cv.drawLine(gx, 0, gx, STAGE_H, gp);
                for (int gy = 0; gy <= STAGE_H; gy += 90) cv.drawLine(0, gy, STAGE_W, gy, gp);
                gp.setColor(0xAA38BDF8); gp.setStrokeWidth(4);
                cv.drawLine(STAGE_W/2, 0, STAGE_W/2, STAGE_H, gp);
                cv.drawLine(0, STAGE_H/2, STAGE_W, STAGE_H/2, gp);
            }
            JSONObject ptr = scene.optJSONObject("pointer");
            if (ptr != null && ptr.optBoolean("visible")) {
                Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
                pp.setColor(0xFFEF4444); pp.setStyle(Paint.Style.STROKE); pp.setStrokeWidth(10);
                cv.drawCircle(ptr.optInt("x"), ptr.optInt("y"), 64, pp);
                pp.setStyle(Paint.Style.FILL);
                cv.drawCircle(ptr.optInt("x"), ptr.optInt("y"), 14, pp);
            }
            drawSpeakHighlight(cv);
            drawTransition(cv);
            cv.restore();
        }

        Bitmap bgCache; String bgCacheName = "";
        void drawBackground(Canvas cv, Paint p) {
            String bgImg = scene.optString("bgImg", "");
            if (!bgImg.isEmpty()) {
                if (!bgImg.equals(bgCacheName)) {
                    bgCacheName = bgImg; bgCache = null;
                    try (InputStream is = getAssets().open("backgrounds/" + bgImg)) {
                        bgCache = BitmapFactory.decodeStream(is);
                    } catch (Exception e) {}
                }
                if (bgCache != null) cv.drawBitmap(bgCache, null, new Rect(0, 0, STAGE_W, STAGE_H), p);
            }
            String anim = scene.optString("bgAnim", "none");
            if (anim.equals("none") || perfMode.equals("خفيف") && anim.equals("particles")) return;
            long t = System.currentTimeMillis();
            Paint ap = new Paint(Paint.ANTI_ALIAS_FLAG);
            java.util.Random rnd = new java.util.Random(7);
            if (anim.equals("stars") || anim.equals("particles")) {
                for (int i = 0; i < 90; i++) {
                    int x = rnd.nextInt(STAGE_W), y0 = rnd.nextInt(STAGE_H);
                    int y = anim.equals("particles") ? (int) ((y0 + t / 14) % STAGE_H) : y0;
                    int tw = 120 + (int) (110 * Math.sin(t / 500.0 + i));
                    ap.setColor(Color.argb(Math.max(30, tw), 255, 240, 190));
                    cv.drawCircle(x, y, 3 + rnd.nextInt(5), ap);
                }
            } else if (anim.equals("waves")) {
                ap.setStyle(Paint.Style.STROKE); ap.setStrokeWidth(9);
                for (int i = 0; i < 9; i++) {
                    ap.setColor(Color.argb(70 + i * 16, 56, 189, 248));
                    Path path = new Path();
                    for (int x = 0; x <= STAGE_W; x += 30) {
                        float y = 1050 + i * 105 + (float) (42 * Math.sin(x / 150.0 + t / 700.0 + i));
                        if (x == 0) path.moveTo(x, y); else path.lineTo(x, y);
                    }
                    cv.drawPath(path, ap);
                }
            } else if (anim.equals("rain")) {
                ap.setColor(0x667DD3FC); ap.setStrokeWidth(4);
                for (int i = 0; i < 110; i++) {
                    int x = rnd.nextInt(STAGE_W), y0 = rnd.nextInt(STAGE_H);
                    int y = (int) ((y0 + t / 3) % STAGE_H);
                    cv.drawLine(x, y, x - 8, y + 46, ap);
                }
            }
        }
        void drawConfetti(Canvas cv, long age) {
            Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
            int[] cols = {GOLD, SKY, 0xFFEC4899, 0xFF22C55E, 0xFFFFFFFF};
            java.util.Random rnd = new java.util.Random(11);
            for (int i = 0; i < 70; i++) {
                int x = rnd.nextInt(STAGE_W);
                int y = (int) ((rnd.nextInt(700) + age / 2.4) % STAGE_H);
                cp.setColor(cols[i % cols.length]);
                cv.save(); cv.translate(x, y); cv.rotate((age / 6 + i * 37) % 360);
                cv.drawRect(-13, -6, 13, 6, cp); cv.restore();
            }
        }
        void drawSpeakHighlight(Canvas cv) {
            String text = scene.optString("speakText", "");
            if (text.isEmpty() || !speaking) return;
            Paint hp = new Paint(Paint.ANTI_ALIAS_FLAG);
            hp.setColor(0xCC0B1F3A);
            cv.drawRoundRect(40, 1640, STAGE_W - 40, 1850, 32, 32, hp);
            int from = clamp(scene.optInt("speakFrom"), 0, text.length());
            int to = clamp(scene.optInt("speakTo"), from, text.length());
            String word = to > from ? text.substring(from, to) : "";
            drawText(cv, text, 70, 1660, STAGE_W - 140, 120, 52, Color.WHITE, "sans");
            if (!word.trim().isEmpty())
                drawText(cv, "▶ " + word.trim(), 70, 1770, STAGE_W - 140, 70, 48, GOLD, "sans");
        }
        void drawTransition(Canvas cv) {
            long age = System.currentTimeMillis() - scene.optLong("transitionAt");
            String tr = scene.optString("transition", "fade");
            if (age < 0 || age > 650 || tr.equals("none")) return;
            float k = age / 650f;
            Paint tp = new Paint();
            if (tr.equals("curtain")) {
                tp.setColor(NAVY);
                float w = STAGE_W / 2f * (1 - k);
                cv.drawRect(0, 0, w, STAGE_H, tp);
                cv.drawRect(STAGE_W - w, 0, STAGE_W, STAGE_H, tp);
            } else if (tr.equals("slide")) {
                tp.setColor(Color.argb((int) (160 * (1 - k)), 11, 31, 58));
                cv.drawRect(STAGE_W * k, 0, STAGE_W, STAGE_H, tp);
            } else {
                tp.setColor(Color.argb((int) (200 * (1 - k)), 0, 0, 0));
                cv.drawRect(0, 0, STAGE_W, STAGE_H, tp);
            }
        }
        void drawFrame(Canvas cv, JSONObject r, int x, int y, int w, int h) {
            String frame = r.optString("frame", "none");
            if (frame.equals("none")) return;
            Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
            fp.setStyle(Paint.Style.STROKE);
            if (frame.equals("gold")) { fp.setColor(GOLD); fp.setStrokeWidth(10); }
            else if (frame.equals("neon")) { fp.setColor(SKY); fp.setStrokeWidth(8); fp.setShadowLayer(26, 0, 0, SKY); }
            else if (frame.equals("glass")) { fp.setColor(0xAAFFFFFF); fp.setStrokeWidth(5); }
            else { fp.setColor(0xFFC9A227); fp.setStrokeWidth(6); }
            cv.drawRoundRect(x + 6, y + 6, x + w - 6, y + h - 6, 40, 40, fp);
            if (frame.equals("islamic")) {
                fp.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 8; i++) {
                    float cx = x + 40 + i * (w - 80) / 7f;
                    cv.save(); cv.translate(cx, y + 6); cv.rotate(45);
                    cv.drawRect(-13, -13, 13, 13, fp); cv.restore();
                    cv.save(); cv.translate(cx, y + h - 6); cv.rotate(45);
                    cv.drawRect(-13, -13, 13, 13, fp); cv.restore();
                }
            }
        }
        void drawRegion(Canvas cv, JSONObject r) {
            int x = r.optInt("x"), y = r.optInt("y"), w = r.optInt("w"), h = r.optInt("h");
            String type = r.optString("type");
            String anim = r.optString("anim", "none");
            long animAge = System.currentTimeMillis() - Math.max(r.optLong("animAt"), sceneStartMs);
            cv.save();
            if (anim.equals("slide") && animAge < 800) cv.translate((800 - animAge) / 800f * 700, 0);
            else if (anim.equals("bounce")) cv.translate(0, (float) (-Math.abs(Math.sin(System.currentTimeMillis() / 280.0)) * 36));
            else if (anim.equals("wave")) cv.translate(0, (float) (Math.sin(System.currentTimeMillis() / 420.0 + x) * 16));
            else if (anim.equals("pulse")) {
                float k = 1f + (float) (Math.sin(System.currentTimeMillis() / 300.0) * 0.045);
                cv.scale(k, k, x + w / 2f, y + h / 2f);
            }
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (r.optInt("bg") != 0) {
                p.setColor(r.optInt("bg"));
                cv.drawRoundRect(x, y, x + w, y + h, 36, 36, p);
            }
            switch (type) {
                case "shape":
                    p.setColor(r.optInt("bg") != 0 ? r.optInt("bg") : SKY);
                    drawShape(cv, p, r.optString("shape", "round"), x, y, w, h);
                    break;
                case "image": {
                    String b64 = r.optString("img");
                    if (!b64.isEmpty()) {
                        String key = r.optString("id") + ":" + b64.length() + ":" + b64.hashCode();
                        Bitmap bmp = imgCache.get(key);
                        if (bmp == null && !imgCache.containsKey(key)) {
                            try {
                                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                                bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                            } catch (Exception e) { bmp = null; }
                            if (imgCache.size() > 12) imgCache.clear();
                            imgCache.put(key, bmp);
                        }
                        if (bmp != null) cv.drawBitmap(bmp, null, new Rect(x, y, x + w, y + h), p);
                    } else drawText(cv, r.optString("text"), x, y, w, h, r.optInt("size", 54), r.optInt("color", -1), r.optString("font"));
                    break;
                }
                case "character":
                    drawCharacter(cv, x, y, w, h, r.optString("expr", "سعيد"));
                    if (!r.optString("text").isEmpty())
                        drawText(cv, r.optString("text"), x, y + h - 120, w, 120, 48, Color.WHITE, "sans");
                    break;
                case "draw": {
                    p.setColor(r.optInt("drawColor", GOLD)); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r.optInt("drawWidth", 10)); p.setStrokeCap(Paint.Cap.ROUND);
                    JSONArray strokes = r.optJSONArray("strokes");
                    if (strokes != null) for (int i = 0; i < strokes.length(); i++) {
                        JSONArray st = strokes.optJSONArray(i); if (st == null) continue;
                        Path path = new Path();
                        for (int j = 0; j < st.length(); j++) {
                            JSONArray pt = st.optJSONArray(j); if (pt == null) continue;
                            if (j == 0) path.moveTo(pt.optInt(0), pt.optInt(1));
                            else path.lineTo(pt.optInt(0), pt.optInt(1));
                        }
                        cv.drawPath(path, p);
                    }
                    p.setStyle(Paint.Style.FILL);
                    break;
                }
                case "quiz": drawQuiz(cv, x, y, w, h); break;
                case "video": drawText(cv,"🎬 فيديو",x,y,w,h,56,SKY,"sans"); break;
                case "clock": drawText(cv,new java.text.SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date()),x,y,w,h,r.optInt("size",90),GOLD,"mono"); break;
                case "poll": {
                    int yes = scene.optInt("pollYes"), no = scene.optInt("pollNo");
                    int total = Math.max(1, yes + no);
                    drawText(cv, r.optString("text"), x, y, w, 150, 66, Color.WHITE, r.optString("font"));
                    Paint pp2 = new Paint(Paint.ANTI_ALIAS_FLAG);
                    pp2.setColor(0xFF22C55E);
                    cv.drawRoundRect(x + 40, y + 190, x + 40 + (w - 80) * yes / total, y + 290, 24, 24, pp2);
                    pp2.setColor(0xFFEF4444);
                    cv.drawRoundRect(x + 40, y + 330, x + 40 + (w - 80) * no / total, y + 430, 24, 24, pp2);
                    drawText(cv, "نعم " + yes + " (" + yes * 100 / total + "%)", x, y + 195, w, 90, 54, Color.WHITE, "sans");
                    drawText(cv, "لا " + no + " (" + no * 100 / total + "%)", x, y + 335, w, 90, 54, Color.WHITE, "sans");
                    break;
                }
                case "wheel": { p.setColor(GOLD); cv.drawCircle(x+w/2,y+h/2,Math.min(w,h)/2-10,p); drawText(cv,r.optString("text"),x,y,w,h,64,NAVY,"sans"); break; }
                case "counter": {
                    long t = scene.optLong("countdownEnd") > 0
                        ? Math.max(0, (scene.optLong("countdownEnd") - System.currentTimeMillis() + 999) / 1000)
                        : Math.max(0, 60 - (System.currentTimeMillis() - sceneStartMs) / 1000);
                    int col = t <= 5 && t > 0 && (System.currentTimeMillis() / 500) % 2 == 0
                        ? 0xFFEF4444 : GOLD;
                    drawText(cv, String.valueOf(t), x, y, w, h, r.optInt("size", 200), col, "sans");
                    if (t <= 5 && t > 0)
                        drawText(cv, "الإجابة بعد " + t + " ثوانٍ", x, y + h - 110, w, 90, 52, Color.WHITE, "sans");
                    break;
                }
                case "ticker": {
                    long off = (System.currentTimeMillis() / 12) % (w + 900);
                    drawText(cv, r.optString("text"), x + w - (int) off, y, w + 900, h, r.optInt("size", 56), Color.WHITE, "sans");
                    break;
                }
                case "sticker": {
                    float bob = (float) (Math.sin(System.currentTimeMillis() / 320.0) * 18);
                    drawText(cv, r.optString("text"), x, y + (int) bob, w, h, r.optInt("size", 190), Color.WHITE, "sans");
                    break;
                }
                case "score": {
                    drawText(cv, "فريق أ", x, y + 30, w / 2, 110, 64, SKY, "sans");
                    drawText(cv, "فريق ب", x + w / 2, y + 30, w / 2, 110, 64, GOLD, "sans");
                    drawText(cv, String.valueOf(scene.optInt("scoreA")), x, y + 150, w / 2, h - 180, 190, Color.WHITE, "sans");
                    drawText(cv, String.valueOf(scene.optInt("scoreB")), x + w / 2, y + 150, w / 2, h - 180, 190, Color.WHITE, "sans");
                    break;
                }
                case "livetimer": {
                    long el = scene.optLong("liveStart") == 0 ? 0
                        : (System.currentTimeMillis() - scene.optLong("liveStart")) / 1000;
                    drawText(cv, String.format(Locale.US, "⏱ %02d:%02d:%02d", el / 3600, el / 60 % 60, el % 60),
                        x, y, w, h, r.optInt("size", 80), GOLD, "mono");
                    break;
                }
                case "caption":
                    drawText(cv, scene.optString("caption"), x, y, w, h, r.optInt("size", 58), Color.WHITE, r.optString("font"));
                    break;
                case "flashcard": {
                    boolean flip = r.optBoolean("flip");
                    long fa = System.currentTimeMillis() - r.optLong("animAt");
                    float squeeze = fa < 420 ? Math.abs(1 - fa / 210f) : 1f;
                    cv.save(); cv.scale(Math.max(0.08f, squeeze), 1f, x + w / 2f, y + h / 2f);
                    drawText(cv, flip ? r.optString("back") : r.optString("text"),
                        x + 40, y + 40, w - 80, h - 160, r.optInt("size", 84), Color.WHITE, r.optString("font"));
                    drawText(cv, flip ? "الإجابة" : "اضغط قلب البطاقة", x, y + h - 110, w, 80, 44, SKY, "sans");
                    cv.restore();
                    break;
                }
                case "chart": {
                    String[] parts = r.optString("data", "1,2,3").split("[,، ]+");
                    java.util.List<Double> vals = new java.util.ArrayList<>();
                    double max = 1;
                    for (String part : parts) try {
                        double v = Double.parseDouble(part.trim());
                        vals.add(v); max = Math.max(max, v);
                    } catch (Exception e) {}
                    if (!vals.isEmpty()) {
                        int bw = (w - 80) / vals.size();
                        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
                        int[] cols = {SKY, GOLD, 0xFF22C55E, 0xFFEC4899, 0xFFA78BFA, 0xFFFB923C};
                        for (int i = 0; i < vals.size(); i++) {
                            int bh = (int) ((h - 220) * vals.get(i) / max);
                            bp.setColor(cols[i % cols.length]);
                            cv.drawRoundRect(x + 40 + i * bw + 8, y + h - 110 - bh,
                                x + 40 + (i + 1) * bw - 8, y + h - 110, 16, 16, bp);
                            drawText(cv, String.valueOf(vals.get(i).intValue()),
                                x + 40 + i * bw, y + h - 100, bw, 70, 44, Color.WHITE, "sans");
                        }
                    }
                    break;
                }
                case "gallery": {
                    JSONArray gal = r.optJSONArray("gallery");
                    if (gal != null && gal.length() > 0) {
                        int idx = (int) ((System.currentTimeMillis() / 4000) % gal.length());
                        String b64 = gal.optString(idx);
                        String key = "gal" + idx + ":" + b64.length() + ":" + b64.hashCode();
                        Bitmap bmp = imgCache.get(key);
                        if (bmp == null && !imgCache.containsKey(key)) {
                            try { byte[] data = Base64.decode(b64, Base64.DEFAULT);
                                bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                            } catch (Exception e) { bmp = null; }
                            if (imgCache.size() > 12) imgCache.clear();
                            imgCache.put(key, bmp);
                        }
                        if (bmp != null) cv.drawBitmap(bmp, null, new Rect(x, y, x + w, y + h), p);
                        drawText(cv, (idx + 1) + " / " + gal.length(), x, y + h - 90, w, 80, 46, GOLD, "sans");
                    } else drawText(cv, r.optString("text"), x, y, w, h, 54, Color.WHITE, "sans");
                    break;
                }
                case "spotlight": {
                    Paint sp = new Paint();
                    sp.setColor(0xB3000000);
                    cv.drawRect(0, 0, STAGE_W, y, sp);
                    cv.drawRect(0, y + h, STAGE_W, STAGE_H, sp);
                    cv.drawRect(0, y, x, y + h, sp);
                    cv.drawRect(x + w, y, STAGE_W, y + h, sp);
                    sp.setStyle(Paint.Style.STROKE); sp.setColor(GOLD); sp.setStrokeWidth(7);
                    cv.drawRoundRect(x, y, x + w, y + h, 36, 36, sp);
                    break;
                }
                case "ornament": {
                    Paint op = new Paint(Paint.ANTI_ALIAS_FLAG);
                    op.setColor(r.optInt("color", 0xFFC9A227) == -1 ? 0xFFC9A227 : r.optInt("color"));
                    op.setStyle(Paint.Style.STROKE); op.setStrokeWidth(6);
                    int step = 110;
                    for (int ox = x + step / 2; ox < x + w; ox += step) {
                        for (int oy : new int[]{y + 30, y + h - 30}) {
                            cv.save(); cv.translate(ox, oy); cv.rotate(45);
                            cv.drawRect(-30, -30, 30, 30, op);
                            cv.drawRect(-16, -16, 16, 16, op);
                            cv.restore();
                        }
                    }
                    break;
                }
                default: {
                    String text = r.optString("text");
                    if (anim.equals("words") && !text.isEmpty()) {
                        String[] words = text.split("\s+");
                        int show = Math.min(words.length, 1 + (int) (animAge / 420));
                        text = String.join(" ", Arrays.copyOf(words, show));
                    }
                    int col = r.optInt("color", -1);
                    if (anim.equals("glow")) {
                        drawText(cv, text, x - 4, y, w, h, r.optInt("size", 64), SKY, r.optString("font"));
                        drawText(cv, text, x + 4, y, w, h, r.optInt("size", 64), SKY, r.optString("font"));
                    }
                    if (anim.equals("fade") && animAge < 900)
                        col = Color.argb((int) (255 * animAge / 900), Color.red(col), Color.green(col), Color.blue(col));
                    drawText(cv, text, x, y, w, h, r.optInt("size", 64), col, r.optString("font"));
                }
            }
            drawFrame(cv, r, x, y, w, h);
            cv.restore();
        }

        void drawShape(Canvas cv, Paint p, String shape, int x, int y, int w, int h) {
            int cx = x + w / 2, cy = y + h / 2;
            switch (shape) {
                case "circle": cv.drawOval(x, y, x + w, y + h, p); break;
                case "line":
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(14); p.setStrokeCap(Paint.Cap.ROUND);
                    cv.drawLine(x + 30, cy, x + w - 30, cy, p); p.setStyle(Paint.Style.FILL); break;
                case "arrow": {
                    Path a = new Path();
                    a.moveTo(x + 30, cy - h / 8f); a.lineTo(x + w * 0.62f, cy - h / 8f);
                    a.lineTo(x + w * 0.62f, y + h * 0.18f); a.lineTo(x + w - 30, cy);
                    a.lineTo(x + w * 0.62f, y + h * 0.82f); a.lineTo(x + w * 0.62f, cy + h / 8f);
                    a.lineTo(x + 30, cy + h / 8f); a.close();
                    cv.drawPath(a, p); break;
                }
                case "triangle": {
                    Path a = new Path();
                    a.moveTo(cx, y + 30); a.lineTo(x + w - 30, y + h - 30); a.lineTo(x + 30, y + h - 30);
                    a.close(); cv.drawPath(a, p); break;
                }
                case "star": {
                    Path a = new Path();
                    int rad = Math.min(w, h) / 2 - 20;
                    for (int i = 0; i < 10; i++) {
                        double ang = -Math.PI / 2 + i * Math.PI / 5;
                        double rr = i % 2 == 0 ? rad : rad * 0.45;
                        float px = cx + (float) (rr * Math.cos(ang)), py = cy + (float) (rr * Math.sin(ang));
                        if (i == 0) a.moveTo(px, py); else a.lineTo(px, py);
                    }
                    a.close(); cv.drawPath(a, p); break;
                }
                case "heart": {
                    Path a = new Path();
                    a.moveTo(cx, y + h * 0.88f);
                    a.cubicTo(x, y + h * 0.45f, x + w * 0.18f, y, cx, y + h * 0.34f);
                    a.cubicTo(x + w * 0.82f, y, x + w, y + h * 0.45f, cx, y + h * 0.88f);
                    cv.drawPath(a, p); break;
                }
                case "speech": {
                    cv.drawRoundRect(x + 20, y + 20, x + w - 20, y + h * 0.78f, 60, 60, p);
                    Path a = new Path();
                    a.moveTo(cx - 60, y + h * 0.78f); a.lineTo(cx + 90, y + h * 0.78f);
                    a.lineTo(cx - 10, y + h - 20); a.close(); cv.drawPath(a, p); break;
                }
                case "diamond": {
                    Path a = new Path();
                    a.moveTo(cx, y + 20); a.lineTo(x + w - 20, cy); a.lineTo(cx, y + h - 20);
                    a.lineTo(x + 20, cy); a.close(); cv.drawPath(a, p); break;
                }
                case "hexagon": {
                    Path a = new Path();
                    int rad = Math.min(w, h) / 2 - 20;
                    for (int i = 0; i < 6; i++) {
                        double ang = i * Math.PI / 3;
                        float px = cx + (float) (rad * Math.cos(ang)), py = cy + (float) (rad * Math.sin(ang));
                        if (i == 0) a.moveTo(px, py); else a.lineTo(px, py);
                    }
                    a.close(); cv.drawPath(a, p); break;
                }
                case "ruler": {
                    cv.drawRoundRect(x + 20, cy - 60, x + w - 20, cy + 60, 18, 18, p);
                    p.setColor(NAVY);
                    for (int i = 0; i <= 10; i++) {
                        float tx = x + 50 + i * (w - 100) / 10f;
                        cv.drawRect(tx, cy - 60, tx + 6, cy - (i % 5 == 0 ? 0 : 28), p);
                    }
                    break;
                }
                case "protractor": {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(10);
                    cv.drawArc(new RectF(x + 30, y + 30, x + w - 30, y + h * 1.5f), 180, 180, false, p);
                    for (int deg = 0; deg <= 180; deg += 30) {
                        double ang = Math.toRadians(180 + deg);
                        float r1 = Math.min(w, h) / 2f - 60, r2 = Math.min(w, h) / 2f - 20;
                        cv.drawLine(cx + (float) (r1 * Math.cos(ang)), y + h * 0.78f + (float) (r1 * Math.sin(ang)),
                            cx + (float) (r2 * Math.cos(ang)), y + h * 0.78f + (float) (r2 * Math.sin(ang)), p);
                    }
                    p.setStyle(Paint.Style.FILL); break;
                }
                case "axes": {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(8);
                    for (int gx = x + 60; gx < x + w - 30; gx += 80) cv.drawLine(gx, y + 30, gx, y + h - 60, p);
                    for (int gy = y + 30; gy < y + h - 60; gy += 80) cv.drawLine(x + 60, gy, x + w - 30, gy, p);
                    p.setStrokeWidth(14);
                    cv.drawLine(x + 60, y + h - 60, x + w - 30, y + h - 60, p);
                    cv.drawLine(x + 60, y + h - 60, x + 60, y + 30, p);
                    p.setStyle(Paint.Style.FILL); break;
                }
                default: cv.drawRoundRect(x, y, x + w, y + h, 48, 48, p);
            }
        }
        void drawQuiz(Canvas cv, int x, int y, int w, int h) {
            JSONObject q = quiz();
            JSONArray qs = q.optJSONArray("questions");
            if (qs == null || qs.length() == 0) { drawText(cv, "لا أسئلة بعد", x, y, w, h, 64, Color.WHITE, "sans"); return; }
            int idx = clamp(q.optInt("idx"), 0, qs.length() - 1);
            JSONObject cur = qs.optJSONObject(idx);
            if (cur == null) return;
            drawText(cv, "السؤال " + (idx + 1) + " من " + qs.length(), x, y, w, 80, 44, SKY, "sans");
            drawText(cv, cur.optString("q"), x, y + 90, w, 300, 76, Color.WHITE, "sans");
            JSONArray opts = cur.optJSONArray("opts");
            String[] letters = {"أ", "ب", "ج", "د"};
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = 0; opts != null && i < Math.min(4, opts.length()); i++) {
                int oy = y + 430 + i * 175;
                boolean correct = q.optBoolean("revealed") && i == cur.optInt("correct");
                p.setColor(correct ? 0xFF16A34A : 0xFF1E3A5F);
                cv.drawRoundRect(x + 20, oy, x + w - 20, oy + 150, 32, 32, p);
                drawText(cv, letters[i] + " — " + opts.optString(i), x + 40, oy + 25, w - 80, 110, 56, Color.WHITE, "sans");
            }
            int left = q.optInt("timerLeft", q.optInt("timer", 30));
            drawText(cv, "الوقت: " + left, x, y + h - 300, w, 90, 54, left <= 5 ? 0xFFFF6B6B : GOLD, "sans");
            if (q.optBoolean("hintShown"))
                drawText(cv, "تلميح: " + cur.optString("hint"), x, y + h - 210, w, 90, 48, SKY, "sans");
            drawText(cv, "فريق ١: " + q.optInt("team1") + "    فريق ٢: " + q.optInt("team2"),
                    x, y + h - 110, w, 90, 52, Color.WHITE, "sans");
        }
        void drawCharacter(Canvas cv, int x, int y, int w, int h, String expr) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int cx = x + w / 2, cy = y + h / 2, rad = Math.min(w, h) / 2 - 10;
            p.setColor(GOLD); cv.drawCircle(cx, cy, rad, p);
            p.setColor(NAVY);
            boolean sleep = expr.equals("ينام"), sad = expr.equals("حزين");
            if (sleep) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(10);
                cv.drawLine(cx - rad / 2, cy - rad / 4, cx - rad / 6, cy - rad / 4, p);
                cv.drawLine(cx + rad / 6, cy - rad / 4, cx + rad / 2, cy - rad / 4, p);
            } else {
                cv.drawCircle(cx - rad / 3, cy - rad / 4, rad / 9, p);
                cv.drawCircle(cx + rad / 3, cy - rad / 4, rad / 9, p);
            }
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(12); p.setStrokeCap(Paint.Cap.ROUND);
            RectF mouth = new RectF(cx - rad / 2, cy - rad / 6, cx + rad / 2, cy + rad * 2 / 3);
            if (speaking) { // mouth moves with synthetic speech
                int open = (int) (rad * (0.16 + 0.14 * Math.abs(Math.sin(System.currentTimeMillis() / 130.0))));
                p.setStyle(Paint.Style.FILL);
                cv.drawOval(cx - rad / 4, cy + rad / 5, cx + rad / 4, cy + rad / 5 + open, p);
            }
            else if (sad || expr.equals("متعب")) cv.drawArc(new RectF(cx - rad / 2, cy + rad / 6, cx + rad / 2, cy + rad), 200, 140, false, p);
            else if (expr.equals("يفكر")) cv.drawLine(cx - rad / 3, cy + rad / 3, cx + rad / 3, cy + rad / 4, p);
            else if (expr.equals("يضحك") || expr.equals("يحتفل")) {
                p.setStyle(Paint.Style.FILL);
                cv.drawArc(mouth, 15, 150, true, p);
            }
            else cv.drawArc(mouth, 20, 140, false, p);
            p.setStyle(Paint.Style.FILL);
            if (expr.equals("يحتفل") || expr.equals("يرحب")) {
                p.setColor(SKY);
                cv.drawCircle(cx - rad - 6, cy - rad / 3, rad / 6, p);
                cv.drawCircle(cx + rad + 6, cy - rad / 3, rad / 6, p);
            }
            if (expr.equals("متعب")) drawText(cv, "💤", cx + rad / 2, cy - rad, rad, rad / 2, 64, SKY, "sans");
        }
        void drawText(Canvas cv, String text, int x, int y, int w, int h, int size, int color, String font) {
            if (text == null || text.isEmpty() || w <= 0) return;
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(color); tp.setTextSize(size);
            tp.setTypeface(fontFor(font));
            // Whole Arabic string in one layout: letters stay connected,
            // diacritics intact, RTL handled by the platform shaper.
            StaticLayout layout = StaticLayout.Builder
                    .obtain(text, 0, text.length(), tp, Math.max(10, w))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(0, 1.25f)
                    .build();
            cv.save(); cv.clipRect(x, y, x + w, y + Math.max(0, h));
            cv.translate(x, y + Math.max(0, (h - layout.getHeight()) / 2));
            layout.draw(cv); cv.restore();
        }
    }
}

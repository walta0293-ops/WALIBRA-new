package com.walibra.local;

import android.app.*;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.net.wifi.aware.WifiAwareManager;
import android.content.pm.PackageManager;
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
    String quizEngineKey = ""; // questions signature the engine was built from
    final List<String> undoStack = new ArrayList<>(), redoStack = new ArrayList<>();
    final List<String> phrases = new ArrayList<>(Arrays.asList("أهلًا وسهلًا بكم","شكرًا لدعمكم","اكتبوا إجاباتكم في التعليقات","نعود بعد لحظات","إلى اللقاء في بث قادم"));
    final List<String> msgLog = new ArrayList<>(), questionQueue = new ArrayList<>();
    boolean safeZones=false, locked=false, gridOn=false, pointerMode=false, oneHand=false;
    float ttsRate=1f, ttsPitch=1f; boolean duckMusic=true, speaking=false; float musicVolume=1f;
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
    // SessionGuard offers: manual 8-digit code and QR secret are separate
    // offers (own random salt/sid/epoch/expiry each); rotation keeps the
    // previous QR acceptable by sid for the grace window only.
    final SessionGuard manualGuard = new SessionGuard(UiSimplify.PAIRING_TTL_MS,
            SessionGuard.DEFAULT_ROTATION_GRACE_MS, UiSimplify.SESSION_TTL_MS);
    final SessionGuard qrGuard = new SessionGuard(UiSimplify.PAIRING_TTL_MS,
            SessionGuard.DEFAULT_ROTATION_GRACE_MS, UiSimplify.SESSION_TTL_MS);
    String qrSecret = "", prevQrSecret = "";
    String prevQrSid = ""; byte[] prevQrSalt; long prevQrExp = 0, prevQrEpoch = 0;
    String wifiGroupName = "", wifiPassphrase = "";
    // Receiver-side scanned-QR state (rejected before connecting if stale).
    boolean qrScanned = false;
    String scannedSid = "", scannedWifiName = "", scannedWifiPass = "";
    long scannedExp = 0, scannedEpoch = 0;
    long lastPongMs = 0;
    // إصلاحات تحكم 7.0: مراقب لا يقطع السليم، انتهاء QR/جلسة، أداء/خلفية.
    volatile long lastActivityMs = 0, lastProbeMs = 0, lastPingSentMs = 0;
    volatile int watchdogProbes = 0;
    volatile long pairingExpiresAt = 0, sessionExpiresAt = 0;
    volatile long lastAckProgressMs = 0, lastChunkMs = 0, lastStallNoticeMs = 0;
    volatile boolean foreground = true, refreshPending = false, tickScheduled = false;
    volatile boolean gatedMusicWasPlaying = false, sessionWarned = false;
    ToneGenerator toneGen; View overlayView; WindowManager overlayWm;
    void touchActivity() { lastActivityMs = System.currentTimeMillis(); watchdogProbes = 0; lastPongMs = lastActivityMs; }
    boolean mediaGated() { return UiSimplify.mediaHidden(scene.optBoolean("emergency"), scene.optBoolean("break")); }
    boolean soundAllowedNow() { return UiSimplify.soundAllowed(soundPath, scene.optBoolean("emergency"), scene.optBoolean("break")); }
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
    TransferEngine.VerifiedResumeTracker recvTracker; String recvFileId = "";
    String recvSha256 = "";
    TransferEngine.StallDetector recvStall;
    long recvTotal = 0, lastAckSentMs = 0, lastAckMs = 0, lastAckBytes = 0;
    // Sender-side ack validation: only acks naming this file, within the
    // bytes actually sent, with the exact prefix digest may open the window.
    volatile String sendFileId = "";
    volatile long sendSentBytes = 0, sendTotalBytes = 0;
    volatile String resumeAckSha = "";
    final java.util.TreeMap<Long, String> sendAckDigests = new java.util.TreeMap<>();
    TransferEngine.DigestTracker sendPrefixDigest;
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
    // 25 Dec control redesign: one section at a time, prepare-on-stage,
    // separate removal, dedupe/ack, customizable searchable buttons.
    String controlSection = "prepare";
    boolean prepareMode = false, receiverHasScene = false, touchLock = false;
    long lastAckedSceneVersion = 0;
    String lastSentSceneBody = "";
    LinearLayout prepareBar, topBar, bottomNav, quickBar; ScrollView panelScroll;
    final Map<String,String> buttonLabels = new HashMap<>();
    final Map<String,Integer> buttonSizes = new HashMap<>();
    final List<String> buttonOrder = new ArrayList<>();
    final Set<String> hiddenButtons = new HashSet<>();
    // 7.0: أقسام «متقدم» المفتوحة حاليًا (تُطوى افتراضيًا، لا حذف).
    final Set<String> advancedOpen = new HashSet<>();
    LinearLayout advBox; Button advToggle;
    // وضع فحص الاتصال قبل البث (منفصل، لا يغيّر ميزات البث)
    final ConnectionCheck connCheck = new ConnectionCheck();
    volatile boolean checkRunning = false;
    TextView checkStatus; long checkLastPingMs = 0;
    // تحسينات البث الـ12 + حل الاتصال
    boolean nightMode=false, largeFont=false, volumeKeys=true;
    long liveStartMs=0; int scenesSent=0, phrasesShown=0, emergencyCount=0;
    final List<String> liveLog=new ArrayList<>();
    void logLive(String e){ liveLog.add(new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())+" "+e); if(liveLog.size()>200)liveLog.remove(0); }
    // تحسينات 13-72
    int themeIdx=0, avOffsetSec=0, stickerSize=190, segmentIdx=0, storyIdx=0;
    boolean saverMode=false, vibrateOn=true, biggerButtons=false, autoFontOn=false, controlLocked=false;
    long lastShowMs=System.currentTimeMillis(), lastBatteryWarnMs=0;
    String lastShownText="", goalName=""; int goalDone=0, goalTarget=10;
    final List<String> audienceQueue=new ArrayList<>(), moments=new ArrayList<>(), rttSamples=new ArrayList<>();
    final Set<String> segmentsDone=new HashSet<>(); final Set<Integer> answeredQ=new HashSet<>();
    final List<String> favorites=new ArrayList<>(), errorLog=new ArrayList<>();
    boolean beginnerMode=true, senderAlert=true; long lastAutosaveMs=0; Object mediaSession=null;
    void logError(String e){errorLog.add(new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())+" "+e);if(errorLog.size()>100)errorLog.remove(0);}
    int uiBg(){return nightMode?0xFF0B1526:MoreImprovements.THEMES[themeIdx][0];}
    int uiSurface(){return nightMode?0xFF16263F:MoreImprovements.THEMES[themeIdx][1];}
    int uiText(){return nightMode?0xFFF2F6FA:MoreImprovements.THEMES[themeIdx][2];}
    int uiNavy(){return nightMode?0xFF9CC7FF:MoreImprovements.THEMES[themeIdx][3];}
    float uiScale(){return BroadcastImprovements.fontScale(largeFont);}
    void saveUiPrefs(){getPreferences(MODE_PRIVATE).edit().putBoolean("nightMode",nightMode).putBoolean("largeFont",largeFont).putBoolean("volumeKeys",volumeKeys)
      .putInt("themeIdx",themeIdx).putInt("avOffsetSec",avOffsetSec).putBoolean("saverMode",saverMode)
      .putBoolean("vibrateOn",vibrateOn).putBoolean("biggerButtons",biggerButtons).putBoolean("autoFontOn",autoFontOn).apply();}
    void loadUiPrefs(){android.content.SharedPreferences pr=getPreferences(MODE_PRIVATE);
      nightMode=pr.getBoolean("nightMode",false);largeFont=pr.getBoolean("largeFont",false);volumeKeys=pr.getBoolean("volumeKeys",true);
      themeIdx=Math.max(0,Math.min(3,pr.getInt("themeIdx",0)));avOffsetSec=pr.getInt("avOffsetSec",0);
      saverMode=pr.getBoolean("saverMode",false);vibrateOn=pr.getBoolean("vibrateOn",true);
      biggerButtons=pr.getBoolean("biggerButtons",false);autoFontOn=pr.getBoolean("autoFontOn",false);
      audienceQueue.addAll(MoreImprovements.parseLines(pr.getString("audienceQueue","")));
      moments.addAll(MoreImprovements.parseLines(pr.getString("moments","")));
      for(String x:pr.getString("segmentsDone","").split(","))if(!x.trim().isEmpty())segmentsDone.add(x.trim());
      goalName=pr.getString("goalName","");goalDone=pr.getInt("goalDone",0);goalTarget=pr.getInt("goalTarget",10);
      beginnerMode=pr.getBoolean("beginnerMode",true);senderAlert=pr.getBoolean("senderAlert",true);
      favorites.addAll(MoreImprovements.parseLines(pr.getString("favorites","")));
      // 28/58 استعادة آخر مشهد بعد إغلاق مفاجئ
      try{String last=pr.getString("lastScene","");if(!last.isEmpty()){JSONObject ls=sanitizeScene(new JSONObject(last));if(ls!=null)scene=ls;}}catch(Exception e){}}


    static JSONObject defaultScene() {
        try {
            JSONObject s = new JSONObject();
            s.put("bg", NAVY); s.put("break", false); s.put("emergency", false);
            s.put("safeZones", false); s.put("soundPath", "د — بث صامت بصري كامل");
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
        applyCapabilityProfile(); loadUiPrefs();
        showHome();
        scheduleTick(500);
    }

    void immersive(boolean on) {
        int flags = on ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE) : 0;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }
    void showHome() {
        endSession("رجوع للرئيسية");
        role = Role.NONE; immersive(false);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = col(); l.setPadding(dp(20), dp(24), dp(20), dp(20)); l.setBackgroundColor(uiBg());
        l.addView(logoView());
        l.addView(title("WALIBRA", 44, uiNavy()));
        l.addView(label("لوحة البث الصامت — دون وجه ودون صوتك الحقيقي، ودون نت بين الجهازين.", 18));
        l.addView(label(UiSimplify.stepsFor("home"), 16));
        // شاشة أولى هادئة: زرّان كبيران فقط، وكل شيء آخر خلف «المزيد».
        Button homeSender=bigBtn("جهاز مرسل — التحكم والكتابة", v -> startSender()); homeSender.setMinHeight(dp(84)); l.addView(homeSender);
        Button homeReceiver=bigBtn("جهاز مستقبل — العرض النظيف للبث", v -> startReceiver()); homeReceiver.setMinHeight(dp(84)); l.addView(homeReceiver);
        LinearLayout homeMore=col(); homeMore.setVisibility(View.GONE);
        Button homeMoreBtn=bigBtn("المزيد", v -> homeMore.setVisibility(homeMore.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        l.addView(homeMoreBtn); l.addView(homeMore);
        homeMore.addView(bigBtn("تحسينات إضافية ١٣–٩٦ وعلاج الفشل", v -> showMoreImprovements()));
        homeMore.addView(bigBtn("حل مشكلة الاتصال — خطوات وبدائل", v -> showConnectionDoctor()));
        homeMore.addView(bigBtn("جهاز واحد — مسرح وجدولة وتحكم عائم", v -> startSingle()));
        homeMore.addView(bigBtn("فحص الاتصال بين الجوالين قبل البث", v -> showConnectionCheck()));
        homeMore.addView(bigBtn("الإعدادات", v -> showSettings()));
        addAdvancedTo(homeMore, "home", () -> {
            panel.addView(bigBtn("افحص صوت بثك — مسارات أ–د وسجل توافق", v -> showSoundCheck()));
            panel.addView(bigBtn("المكتبة المدمجة داخل التطبيق (دون نت)", v -> showLibraryInfo()));
            panel.addView(label("تنبيه صادق: وصول الصوت الداخلي إلى جمهور تيك توك لا يُدّعى قبل إثباته على جهازك في «فحص الصوت».", 14));
        });
        sv.addView(l); setContentView(sv);
    }

    void buildStageUi(boolean withPanel) {
        root = new FrameLayout(this); root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(role == Role.RECEIVER && !receiverHasScene ? Color.WHITE : Color.BLACK);
        immersive(role == Role.RECEIVER);
        stage = new StageView(this);
        videoView = new VideoView(this); videoView.setVisibility(View.GONE);
        status = new TextView(this); status.setTextColor(Color.WHITE);
        status.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        status.setTextAlignment(View.TEXT_ALIGNMENT_CENTER); status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(0xAA14304F); status.setPadding(dp(10), dp(6), dp(10), dp(6));
        status.setTextSize(14); status.setLineSpacing(0, 1.15f); status.setLetterSpacing(0f);
        // Transfer progress + clear retry, visible only when needed.
        LinearLayout prog = col(); prog.setBackgroundColor(0xCC0B1F3A);
        prog.setPadding(dp(14), dp(10), dp(14), dp(10));
        progressLabel = new TextView(this); progressLabel.setTextColor(Color.WHITE); progressLabel.setTextSize(15);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        retryBtn = bigBtn("حاول من جديد", v -> retryConnect());
        prog.addView(progressLabel); prog.addView(progressBar); prog.addView(retryBtn);
        prog.setVisibility(View.GONE); prog.setTag("walibraProgress");
        if (!withPanel) {
            // المستقبل: عرض نظيف ملء الشاشة، أبيض أولًا، والحالة شريط علوي رفيع.
            root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
            root.addView(videoView, new FrameLayout.LayoutParams(10, 10));
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
            root.addView(status, sp);
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            pp.setMargins(dp(14), dp(14), dp(14), dp(14));
            root.addView(prog, pp);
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
        } else {
            // المرسل: تدفق واحد هادئ لا تراكب فيه — شريط علوي، معاينة
            // واسعة نظيفة، لوحة قسم واحد، تنقل سفلي ثابت من أربعة.
            // لا شريط عائم يزاحم المحتوى ولا يقصّه.
            LinearLayout shell = col();
            shell.setBackgroundColor(uiBg());
            root.addView(shell, new FrameLayout.LayoutParams(-1, -1));
            topBar = row(); topBar.setBackgroundColor(UiSimplify.NAVY);
            topBar.setPadding(dp(8), dp(6), dp(8), dp(6));
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            status.setBackgroundColor(Color.TRANSPARENT);
            status.setMaxLines(2); status.setEllipsize(android.text.TextUtils.TruncateAt.END);
            status.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            topBar.addView(status);
            Button sendTop = btn("عرض الآن", v -> { pushScene(); toast("أُرسل المشهد"); });
            sendTop.setBackground(rounded(UiSimplify.GREEN, UiSimplify.GREEN));
            sendTop.setTextColor(Color.WHITE);
            sendTop.setLayoutParams(new LinearLayout.LayoutParams(dp(86), -2));
            topBar.addView(sendTop);
            Button removeTop = btn("إزالة", v -> showRemovalDialog());
            removeTop.setBackground(rounded(UiSimplify.REMOVE_RED, UiSimplify.REMOVE_RED));
            removeTop.setTextColor(Color.WHITE);
            removeTop.setLayoutParams(new LinearLayout.LayoutParams(dp(76), -2));
            topBar.addView(removeTop);
            shell.addView(topBar);
            FrameLayout stageWrap = new FrameLayout(this);
            stageWrap.setBackgroundColor(0xFF0B1F3A);
            stageWrap.addView(stage, new FrameLayout.LayoutParams(-1, -1));
            stageWrap.addView(videoView, new FrameLayout.LayoutParams(10, 10));
            FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            pp.setMargins(dp(12), dp(12), dp(12), dp(12));
            stageWrap.addView(prog, pp);
            shell.addView(stageWrap, new LinearLayout.LayoutParams(-1, 0, 1.15f));
            ScrollView sv = new ScrollView(this); panelScroll = sv;
            panel = col(); panel.setBackgroundColor(uiBg());
            panel.setPadding(dp(14), dp(10), dp(14), dp(14));
            sv.addView(panel);
            shell.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
            bottomNav = row(); bottomNav.setBackgroundColor(UiSimplify.NAVY);
            bottomNav.setPadding(dp(6), dp(6), dp(6), dp(6));
            shell.addView(bottomNav);
            buildBottomNav();
            prepareBar = col(); prepareBar.setBackgroundColor(UiSimplify.NAVY);
            prepareBar.setPadding(dp(12), dp(10), dp(12), dp(10));
            TextView prepLabel = label("١ اسحب العنصر  ٢ اقرص بإصبعين للحجم  ٣ أرسل", 15);
            prepLabel.setTextColor(Color.WHITE);
            prepareBar.addView(prepLabel);
            LinearLayout pr = row();
            pr.addView(btn("إرسال الآن", v -> { pushScene(); toast("أُرسل المشهد"); }));
            pr.addView(btn("حذف المحدد", v -> { deleteRegion(); }));
            pr.addView(btn("رجوع للتحكم", v -> setPrepareMode(false)));
            prepareBar.addView(pr);
            LinearLayout pr2 = row();
            pr2.addView(btn("تكبير", v -> resizeSelected(40)));
            pr2.addView(btn("تصغير", v -> resizeSelected(-40)));
            prepareBar.addView(pr2);
            prepareBar.setVisibility(View.GONE);
            shell.addView(prepareBar);
            // زر إظهار التحكم يظهر فقط عند إخفائه، فلا يزاحم الشاشة عادة.
            floatBtn = btn("إظهار / إخفاء التحكم", v -> setControlVisible(true));
            floatBtn.setText("إظهار التحكم");
            floatBtn.setVisibility(View.GONE);
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            fp.setMargins(dp(12), dp(12), dp(12), dp(12));
            root.addView(floatBtn, fp);
            quickBar = null; // العبارات السريعة داخل اللوحة، لا شريط عائم
            buildPanel();
        }
        if (role == Role.RECEIVER && !receiverHasScene) status.setVisibility(View.GONE);
        setContentView(root);
        refresh();
    }
    /** إخفاء/إظهار لوحة التحكم والتنقل معًا لمعاينة أوسع، دون حذف شيء. */
    void setControlVisible(boolean show) {
        if (panelScroll != null) panelScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        if (bottomNav != null) bottomNav.setVisibility(show ? View.VISIBLE : View.GONE);
        if (floatBtn != null) floatBtn.setVisibility(show ? View.GONE : View.VISIBLE);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        // اختصارات أزرار حجم الصوت: رفع=التالي/إظهار، خفض=طوارئ/إخفاء.
        if (volumeKeys && (role == Role.SENDER || role == Role.SINGLE)
                && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            String act = BroadcastImprovements.volumeAction(keyCode == KeyEvent.KEYCODE_VOLUME_UP, scene.optBoolean("emergency"));
            if (act.equals("next")) { playlistNext(); toast("زر الصوت: المشهد التالي"); }
            else if (act.equals("emergency")) { toggleGate("emergency"); }
            else if (act.equals("show")) { toggleGate("emergency"); }
            return true;
        }
        if (role == Role.SENDER || role == Role.SINGLE) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_SPACE: pushScene(); return true;
                case KeyEvent.KEYCODE_B: toggleGate("break"); return true;
                case KeyEvent.KEYCODE_E: toggleGate("emergency"); return true;
                case KeyEvent.KEYCODE_N: playlistNext(); return true;
                case KeyEvent.KEYCODE_Q: quizCmd("next"); return true;
                case KeyEvent.KEYCODE_R: quizCmd("reveal"); return true;
                case KeyEvent.KEYCODE_S: speak(textInput == null ? "" : textInput.getText().toString()); return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- small UI helpers ----------
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); return l; }
    TextView title(String t, int sp, int c) { TextView v = new TextView(this); v.setText(UiSimplify.bidiIsolate(t)); v.setTextSize(sp*uiScale()); v.setTextColor(c); v.setGravity(Gravity.CENTER); v.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL); v.setTextAlignment(View.TEXT_ALIGNMENT_CENTER); return v; }
    TextView label(String t, int sp) {
        TextView v = new TextView(this); v.setText(UiSimplify.bidiIsolate(t)); v.setTextSize(sp);
        v.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        v.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START); v.setGravity(Gravity.START);
        v.setTextColor(uiText()); v.setPadding(dp(4), dp(6), dp(4), dp(4)); v.setLetterSpacing(0f);
        v.setLineSpacing(0, 1.2f); // عربي مشكّل قطعة واحدة، بلا قصّ
        return v;
    }
    TextView head(String t) { TextView v = label(t, 20); v.setTextColor(uiNavy()); v.setTypeface(Typeface.DEFAULT_BOLD); return v; }
    GradientDrawable rounded(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(28f); d.setStroke(3, stroke);
        return d;
    }
    // زر كبير واضح: تسمية قصيرة (أو اسم المستخدم المعدّل)، نص يلتف ولا يُقص.
    Button makeBtn(String t, View.OnClickListener c, boolean big) {
        loadButtonPrefs();
        Button b = new Button(this);
        String custom = buttonLabels.get(t);
        b.setText(UiSimplify.bidiIsolate(custom != null && !custom.trim().isEmpty() ? custom : UiSimplify.shortLabel(t)));
        b.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        b.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        b.setTag(t);
        int wantSp = Math.round(buttonSizes.getOrDefault(t, big ? MoreImprovements.bigButtonSp(biggerButtons) : 16)*uiScale());
        b.setTextSize(wantSp);
        // خط يتقلص بذكاء حتى تتسع الكلمة كاملة: لا قطع حرف ولا كلمة.
        b.setAutoSizeTextTypeUniformWithConfiguration(11, Math.max(12, wantSp), 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        b.setLetterSpacing(0f);
        b.setAllCaps(false); b.setSingleLine(false); b.setEllipsize(null);
        b.setGravity(Gravity.CENTER); b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setLineSpacing(0, 1.15f);
        if (big) { b.setBackground(rounded(UiSimplify.NAVY, UiSimplify.NAVY)); b.setTextColor(Color.WHITE); }
        else { b.setBackground(rounded(uiSurface(), UiSimplify.BORDER)); b.setTextColor(uiNavy()); }
        if (hiddenButtons.contains(t)) b.setVisibility(View.GONE);
        b.setMinHeight(dp(big ? 58 : 52)); b.setMinWidth(0); b.setMinimumWidth(0); b.setOnClickListener(c);
        LinearLayout.LayoutParams p = big ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(dp(4), dp(4), dp(4), dp(4)); b.setLayoutParams(p);
        return b;
    }
    Button bigBtn(String t, View.OnClickListener c) { return makeBtn(t, c, true); }
    Button btn(String t, View.OnClickListener c) { return makeBtn(t, c, false); }
    EditText input(String hint, String val) {
        EditText e = new EditText(this); e.setHint(hint); e.setText(val); e.setTextSize(16*uiScale());
        e.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_RTL);
        e.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START); e.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        e.setTextColor(uiText()); e.setPadding(dp(12), dp(10), dp(12), dp(10)); e.setLetterSpacing(0f);
        e.setBackground(rounded(uiSurface(), UiSimplify.BORDER));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(dp(4), dp(4), dp(4), dp(4)); e.setLayoutParams(p);
        return e;
    }
    // ---- «متقدم» قابل للطي/الفتح: يخفي ولا يحذف أي ميزة ----
    void beginAdvanced(String key) {
        advBox = col(); advBox.setPadding(14, 14, 14, 14);
        advBox.setBackground(rounded(UiSimplify.SURFACE_MUTED, UiSimplify.BORDER));
        boolean open = advancedOpen.contains(key);
        advBox.setVisibility(open ? View.VISIBLE : View.GONE);
        advToggle = bigBtn("متقدم", null);
        advToggle.setVisibility(View.VISIBLE); // زر المتقدم نفسه لا يُخفى أبدًا
        advToggle.setBackground(rounded(UiSimplify.GREEN, UiSimplify.GREEN));
        advToggle.setText(UiSimplify.advancedToggleLabel(open));
        final LinearLayout box = advBox; final Button toggle = advToggle; final String k = key;
        toggle.setOnClickListener(v -> {
            boolean now = UiSimplify.toggleAdvanced(advancedOpen, k);
            box.setVisibility(now ? View.VISIBLE : View.GONE);
            toggle.setText(UiSimplify.advancedToggleLabel(now));
        });
    }
    /** يبني جزءًا متقدمًا داخل صندوق «متقدم» الحالي (panel يُبدَّل مؤقتًا). */
    void advancedPart(Runnable build) {
        LinearLayout real = panel; panel = advBox;
        try { build.run(); } finally { panel = real; }
    }
    void endAdvanced() {
        advancedPart(this::buildCommonAdvanced);
        panel.addView(advToggle); panel.addView(advBox);
    }
    void addAdvancedTo(LinearLayout parent, String key, Runnable build) {
        beginAdvanced(key); advancedPart(build);
        parent.addView(advToggle); parent.addView(advBox);
    }
    void toast(String t) { String m = UiSimplify.bidiIsolate(t); ui.post(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show()); }
    void setStatus(String t) { String m = UiSimplify.bidiIsolate(t); ui.post(() -> { if (status != null) status.setText(m); }); }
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
        } else if (role == Role.SENDER) {
            pushScene();
            setStatus(connected ? "أُعيد إرسال المشهد ✓" : "بانتظار عودة المستقبل — سيقترن وحده بالجلسة نفسها");
        }
    }


    // ---------- تحسينات البث الـ12 وحل الاتصال ----------
    void showBroadcastImprovements(){
        String[] items={"١ شاشة أولى هادئة بزرين","٢ معاينة حية بالسحب والقرص","٣ زر طوارئ يخفي كل شيء",
        "٤ عبارات بث جاهزة بضغطة","٥ صوت اصطناعي: أصوات وسرعة وطبقة","٦ خلفيات متحركة هادئة",
        "٧ شريط أخبار متحرك","٨ عدّ تنازلي وقرعة واستطلاع","٩ مشاهد محفوظة بضغطة",
        "١٠ أزرار حجم الصوت للتحكم","١١ وضع ليلي وخط أكبر","١٢ تقرير بعد البث"};
        new AlertDialog.Builder(this).setTitle("تحسينات البث — اختر").setItems(items,(d,w)->{
            switch(w){
                case 0: showHome(); break;
                case 1: if(role==Role.NONE){toast("ادخل كمرسل أولًا ثم جهّز بالسحب والقرص");} else setPrepareMode(true); break;
                case 2: toggleGate("emergency"); break;
                case 3: showQuickPhrases(); break;
                case 4: showVoiceControls(); break;
                case 5: showCalmBackgrounds(); break;
                case 6: showNewsTicker(); break;
                case 7: showCountdownRafflePoll(); break;
                case 8: showSavedScenes(); break;
                case 9: volumeKeys=!volumeKeys; saveUiPrefs(); toast(volumeKeys?"مفعّلة: رفع الصوت التالي، خفضه طوارئ":"موقفة"); break;
                case 10: showNightFont(); break;
                case 11: showBroadcastReport(); break;
            }}).setNegativeButton("إغلاق",null).show();
    }
    void showQuickPhrases(){
        new AlertDialog.Builder(this).setTitle("عبارات بث جاهزة — ضغطة تعرض وتنطق بحسب مسار الصوت")
        .setItems(BroadcastImprovements.PHRASE_LABELS,(d,w)->speakMode(BroadcastImprovements.PHRASES[w],true,true))
        .setNegativeButton("إغلاق",null).show();
    }
    void showVoiceControls(){
        String[] items={"تغيير الصوت العربي (من أصوات الجهاز)","سرعة النطق: "+String.format(Locale.US,"%.2f",ttsRate),
        "طبقة الصوت: "+String.format(Locale.US,"%.2f",ttsPitch),"جرّب الصوت الآن"};
        new AlertDialog.Builder(this).setTitle("الصوت الاصطناعي — الأصوات المتاحة من جهازك فقط")
        .setItems(items,(d,w)->{
            if(w==0)cycleVoice();
            else if(w==1){ttsRate=BroadcastImprovements.clampRate(ttsRate>=1.6f?0.7f:ttsRate+0.15f);toast("سرعة النطق "+ttsRate);showVoiceControls();}
            else if(w==2){ttsPitch=BroadcastImprovements.clampPitch(ttsPitch>=1.5f?0.7f:ttsPitch+0.2f);toast("طبقة الصوت "+ttsPitch);showVoiceControls();}
            else speakMode("أهلًا بكم في بثّنا الصامت",true,true);
        }).setNegativeButton("إغلاق",null).show();
    }
    void showCalmBackgrounds(){
        new AlertDialog.Builder(this).setTitle("خلفيات متحركة هادئة لا تشتت المشاهد")
        .setItems(BroadcastImprovements.CALM_BG_LABELS,(d,w)->{
            try{scene.put("bgAnim",BroadcastImprovements.CALM_BG_MODES[w]);}catch(Exception e){}
            toast("الخلفية: "+BroadcastImprovements.CALM_BG_LABELS[w]); refresh(); pushScene();
        }).setNegativeButton("إغلاق",null).show();
    }
    void showNewsTicker(){
        EditText in=input("نص شريط الأخبار", textInput==null?"":textInput.getText().toString());
        new AlertDialog.Builder(this).setTitle("شريط أخبار متحرك أسفل الشاشة").setView(in)
        .setPositiveButton("اعرض الشريط",(d,w)->{
            try{JSONObject r=region("ticker",0,1680,1080,170,BroadcastImprovements.tickerText(in.getText().toString()),56);
            r.put("bg",0xFF14304F); regions().put(r);}catch(Exception e){}
            logLive("عُرض شريط أخبار"); refresh(); pushScene();
        }).setNegativeButton("إلغاء",null).show();
    }
    void showCountdownRafflePoll(){
        String[] items={"عدّ تنازلي ٣٠ ثانية","عدّ تنازلي ٦٠ ثانية","قرعة من أسماء في صندوق النص","استطلاع: نعم +١","استطلاع: لا +١","تصفير الاستطلاع"};
        new AlertDialog.Builder(this).setTitle("عدّ تنازلي وقرعة واستطلاع").setItems(items,(d,w)->{
            if(w==0)startCountdown(30); else if(w==1)startCountdown(60);
            else if(w==2){
                List<String> names=BroadcastImprovements.raffleNames(textInput==null?"":textInput.getText().toString());
                String win=BroadcastImprovements.rafflePick(names,System.nanoTime());
                if(win.isEmpty())toast("اكتب أسماء مفصولة بفاصلة في صندوق النص أولًا");
                else{try{JSONObject r=region("wheel",190,600,700,700,"🎉 "+win,72);regions().put(r);}catch(Exception e){}
                logLive("قرعة: فاز "+win); refresh(); pushScene();}
            } else if(w==3)votePoll(true); else if(w==4)votePoll(false);
            else{try{scene.put("pollYes",0);scene.put("pollNo",0);}catch(Exception e){}refresh();pushScene();}
        }).setNegativeButton("إغلاق",null).show();
    }
    void showNightFont(){
        String[] items={nightMode?"إيقاف الوضع الليلي":"تفعيل الوضع الليلي",largeFont?"إيقاف الخط الأكبر":"تفعيل الخط الأكبر لضعاف النظر"};
        new AlertDialog.Builder(this).setTitle("وضع ليلي وخط أكبر").setItems(items,(d,w)->{
            if(w==0)nightMode=!nightMode; else largeFont=!largeFont; saveUiPrefs();
            if(role==Role.NONE)showHome(); else if(panel!=null)buildPanel();
        }).setNegativeButton("إغلاق",null).show();
    }
    void showBroadcastReport(){
        String report=BroadcastImprovements.report(liveStartMs,System.currentTimeMillis(),liveLog,scenesSent,phrasesShown,emergencyCount,connected&&approved);
        new AlertDialog.Builder(this).setTitle("تقرير بعد البث").setMessage(report)
        .setPositiveButton("انسخ التقرير",(d,w)->{
            ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("walibra-report",report)); toast("نُسخ التقرير");
        }).setNegativeButton("إغلاق",null).show();
    }
    String connectionDiagnosis(){
        String ip=localIp(); boolean hasIp=TransferEngine.isValidIpv4(ip);
        StringBuilder b=new StringBuilder();
        b.append("حالة هذا الجوال الآن:\n");
        b.append("١ الدور: ").append(role==Role.SENDER?"مرسل":role==Role.RECEIVER?"مستقبل":role==Role.SINGLE?"جهاز واحد":"لم يُختر بعد").append("\n");
        b.append("٢ عنوان الشبكة المحلية: ").append(hasIp?ip:"لا عنوان — السبب غالبًا: لا نقطة اتصال ولا واي فاي مشترك. الحل: فعّل نقطة اتصال أحد الجوالين وصِل الآخر بها.").append("\n");
        b.append("٣ الربط بالجوال الآخر: ").append(connected&&approved?"متصل ومعتمد ✓":connected?"متصل بانتظار الاعتماد — وافق على المرسل":"غير متصل بعد").append("\n");
        b.append("٤ Wi-Fi Aware في هذا الجهاز: ").append(wifiAwareAvailable()?"متوفر (فحص فعلي الآن)":"غير متوفر في هذا الجهاز (فحص فعلي الآن) — لا نعتمد عليه").append("\n");
        b.append("٥ إعادة الربط: تلقائية عند الانقطاع، مع بحث أوسع عن المرسل كل ٣ محاولات، والمشهد يُرسل من جديد عند العودة.\n");
        return b.toString();
    }
    void showConnectionDoctor(){
        String msg=connectionDiagnosis()
          +"\nالربط الصحيح خطوة خطوة:\n"
          +"١ على جوال التحكم اختر «جهاز مرسل».\n"
          +"٢ فعّل نقطة اتصال أحد الجوالين وصِل الآخر بها، أو صِلهما بالواي فاي نفسه.\n"
          +"٣ على جوال العرض اختر «جهاز مستقبل»؛ سيبحث عن المرسل وحده.\n"
          +"٤ أدخل الرمز الظاهر على المرسل أو امسح QR.\n"
          +"٥ وافق على الربط في المرسل عند ظهور رقم التحقق.\n"
          +"٦ شغّل «فحص الاتصال» ليثبت النتيجة بالأرقام الحقيقية.\n\n"
          +"بدائل متاحة فعلًا: نقطة اتصال، واي فاي مشترك، Wi-Fi Direct من داخل التطبيق، QR، وإدخال العنوان يدويًا عند الحاجة.";
        String[] acts={"فحص الاتصال الآن","Wi-Fi Direct: ابحث/أنشئ","امسح QR (على المستقبل)","حاول الربط من جديد","انسخ التشخيص"};
        new AlertDialog.Builder(this).setTitle("حل مشكلة الاتصال").setMessage(msg)
        .setItems(acts,(d,w)->{
            if(w==0)showConnectionCheck();
            else if(w==1){if(role==Role.RECEIVER)wifiDirectReceiver();else wifiDirectSender();}
            else if(w==2){if(role==Role.RECEIVER)scanQr();else toast("مسح QR من جوال المستقبل");}
            else if(w==3)retryConnect();
            else{ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("walibra-connection",msg));toast("نُسخ التشخيص");}
        }).setNegativeButton("إغلاق",null).show();
    }

    void buildBottomNav() {
        if (bottomNav == null) return;
        bottomNav.removeAllViews();
        for (int i = 0; i < UiSimplify.BOTTOM_NAV_KEYS.length; i++) {
            String key = UiSimplify.BOTTOM_NAV_KEYS[i];
            Button b = btn(UiSimplify.BOTTOM_NAV_LABELS[i],
                    v -> { controlSection = key; buildPanel(); });
            if (controlSection.equals(key)
                    || (key.equals("video") && controlSection.equals("audio"))) {
                b.setBackground(rounded(UiSimplify.GREEN, UiSimplify.GREEN));
                b.setTextColor(Color.WHITE);
            }
            bottomNav.addView(b);
        }
    }
    /** زر الإزالة الأحمر: إزالة منفصلة لكل عنصر، والكل وحده. */
    void showRemovalDialog() {
        String[] names = new String[UiSimplify.REMOVAL_OPTIONS.length];
        for (int i = 0; i < names.length; i++) names[i] = UiSimplify.REMOVAL_OPTIONS[i][0];
        new AlertDialog.Builder(this).setTitle("إزالة — كل عنصر وحده")
                .setItems(names, (d, w) -> {
                    String kind = UiSimplify.REMOVAL_OPTIONS[w][1];
                    if (kind.equals("element")) showElementsDelete();
                    else removeKind(kind);
                }).setNegativeButton("إلغاء", null).show();
    }
    void showSettings() {
        String[] opts = {"الأداء: " + perfMode, "مسار الصوت: " + soundPath,
                "فحص الصوت", "المكتبة المدمجة", "سجل التراخيص",
                oneHand ? "يد واحدة: مفعّلة" : "يد واحدة: موقفة",
                nightMode ? "الوضع الليلي: مفعّل" : "الوضع الليلي: موقف",
                largeFont ? "الخط الأكبر: مفعّل" : "الخط الأكبر: موقف",
                volumeKeys ? "أزرار حجم الصوت للتحكم: مفعّلة" : "أزرار حجم الصوت للتحكم: موقفة",
                "تقرير بعد البث", "حل مشكلة الاتصال", "تحسينات إضافية ١٣–٩٦ وعلاج الفشل"};
        new AlertDialog.Builder(this).setTitle("الإعدادات").setItems(opts, (d, w) -> {
            switch (w) {
                case 0: cyclePerf(null); break;
                case 1: cycleSoundPath(null); break;
                case 2: showSoundCheck(); break;
                case 3: showLibraryInfo(); break;
                case 4: showLicenses(); break;
                case 5: oneHand = !oneHand; toast(oneHand ? "وضع اليد الواحدة مفعّل" : "أُوقف وضع اليد الواحدة"); break;
                case 6: nightMode=!nightMode; saveUiPrefs(); if(role==Role.NONE)showHome(); else if(panel!=null)buildPanel(); break;
                case 7: largeFont=!largeFont; saveUiPrefs(); if(role==Role.NONE)showHome(); else if(panel!=null)buildPanel(); break;
                case 8: volumeKeys=!volumeKeys; saveUiPrefs(); toast(volumeKeys?"رفع الصوت: التالي، خفضه: طوارئ":"أُوقفت اختصارات أزرار الصوت"); break;
                case 9: showBroadcastReport(); break;
                case 10: showConnectionDoctor(); break;
                case 11: showMoreImprovements(); break;
            }
        }).setNegativeButton("إغلاق", null).show();
    }
    /** شعار WALIBRA مرسوم: W فضي/أزرق، أقواس واي فاي، حلقة مدارية، زر تشغيل. */
    View logoView() {
        View v = new View(this) {
            @Override protected void onDraw(Canvas cv) {
                super.onDraw(cv);
                float w = getWidth(), h = getHeight(), cx = w / 2f;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(0xFF0B1F3A);
                cv.drawRoundRect(6, 6, w - 6, h - 6, 64, 64, p);
                p.setStyle(Paint.Style.STROKE); p.setColor(0xFF38BDF8); p.setStrokeWidth(7);
                cv.save(); cv.translate(cx, h * 0.46f); cv.rotate(-18);
                cv.drawOval(-w * 0.42f, -h * 0.16f, w * 0.42f, h * 0.16f, p); cv.restore();
                p.setStrokeWidth(10); p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 3; i++) {
                    float r = 34 + i * 30;
                    cv.drawArc(cx - r, h * 0.30f - r, cx + r, h * 0.30f + r, 215, 110, false, p);
                }
                p.setStyle(Paint.Style.FILL); p.setColor(0xFF38BDF8);
                cv.drawCircle(cx, h * 0.30f, 11, p);
                p.setColor(0xFFE8EEF4); p.setTextSize(h * 0.34f); p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                cv.drawText("W", cx, h * 0.66f, p);
                p.setTextSize(h * 0.11f);
                cv.drawText("WALIBRA", cx, h * 0.80f, p);
                Path play = new Path();
                play.moveTo(cx - 16, h * 0.845f); play.lineTo(cx - 16, h * 0.915f);
                play.lineTo(cx + 22, h * 0.88f); play.close();
                p.setColor(0xFF38BDF8); cv.drawPath(play, p);
            }
        };
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(150), dp(150));
        lp.gravity = Gravity.CENTER_HORIZONTAL; lp.setMargins(8, 8, 8, 8);
        v.setLayoutParams(lp);
        return v;
    }
    // ---------- sender panel: 7.0 simplified ----------
    // أزرار أقل في كل شاشة: خطوات ١-٣، أساسي ظاهر، وكل ما عداه خلف
    // زر «متقدم» واحد قابل للطي/الفتح في آخر القسم. لا حذف لأي ميزة.
    void buildPanel() {
        panel.removeAllViews();
        loadButtonPrefs();
        if (textInput == null) textInput = input("نص المنطقة المختارة (عربي متصل)", "");
        if (pyInput == null) { pyInput = input("كود Python", "for i in range(1, 6):\n    print(i, i*i)"); pyInput.setMinLines(4);
            pyInput.setTextDirection(View.TEXT_DIRECTION_LTR); pyInput.setGravity(Gravity.START | Gravity.TOP); }
        if (quizQ == null) quizQ = input("سؤال جديد", "");
        if (quizOpts == null) quizOpts = input("الخيارات مفصولة بـ | والأول هو الصحيح", "");
        if (assistInput == null) assistInput = input("تعليق مشاهد أو رد ملصوق من مساعد", "");
        panel.setBackgroundColor(uiBg());
        panel.addView(head(role == Role.SINGLE ? "جهاز واحد" : "لوحة المرسل"));
        // إيتر المساعد الرسمي: الرئيسي المقدم أولًا في المرسل، دون حذف جيم أو أي ميزة.
        Button etherBtn = bigBtn(EtherAssistant.TITLE, v -> showEtherAssistant());
        etherBtn.setVisibility(View.VISIBLE);
        etherBtn.setMinHeight(dp(68));
        etherBtn.setBackground(rounded(UiSimplify.GREEN, UiSimplify.GREEN));
        etherBtn.setTextColor(Color.WHITE);
        panel.addView(etherBtn);
        panel.addView(label(UiSimplify.stepsFor(controlSection), 16));
        if (beginnerMode && !getPreferences(MODE_PRIVATE).getBoolean("explained_"+controlSection,false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("explained_"+controlSection,true).apply();
            panel.addView(label("💡 "+MoreImprovements.sectionExplain(controlSection), 15));
        }
        // شاشة هادئة: لا تبويبات تسعة مزدحمة. التنقل السفلي أربعة أقسام،
        // وبقية الأقسام كلها داخل «المزيد» بأزرار عريضة (لا حذف لميزة).
        LinearLayout rcommon = row();
        rcommon.addView(btn("عرض الآن", v -> pushScene()));
        rcommon.addView(btn("تجهيز مثل المستقبل", v -> setPrepareMode(true)));
        rcommon.addView(btn("تراجع", v -> undoScene()));
        panel.addView(rcommon);
        LinearLayout rquick = row();
        rquick.addView(btn("ترحيب", v -> speakMode("أهلًا وسهلًا بكم في بثّنا الصامت", true, false)));
        rquick.addView(btn("استراحة", v -> toggleGate("break")));
        Button emergencyBtn = btn("طوارئ", v -> toggleGate("emergency"));
        emergencyBtn.setBackground(rounded(UiSimplify.REMOVE_RED, UiSimplify.REMOVE_RED));
        emergencyBtn.setTextColor(Color.WHITE);
        rquick.addView(emergencyBtn);
        panel.addView(rquick);
        buildBottomNav();

        beginAdvanced(controlSection);
        if (controlSection.equals("prepare")) {
            if (role == Role.SENDER) {
                panel.addView(head("الربط بين الجهازين"));
                long qrLeftMin = Math.max(0, UiSimplify.remainingMs(System.currentTimeMillis(), pairingExpiresAt) / 60000);
                panel.addView(label("١ صِل الجهازين بشبكة واحدة\n"
                        + "٢ على المستقبل امسح QR أو أدخل الرمز: " + groupedCode(pairingCode) + "\n"
                        + "٣ وافق هنا عند ظهور رقم التحقق", 16));
                LinearLayout qrCard = col();
                qrCard.setBackground(rounded(UiSimplify.SURFACE, UiSimplify.BORDER));
                qrCard.setPadding(dp(10), dp(10), dp(10), dp(10));
                qrCard.setGravity(Gravity.CENTER_HORIZONTAL);
                qrCard.addView(qrView());
                panel.addView(qrCard);
                panel.addView(label("صلاحية الرمز وQR: " + qrLeftMin + " دقائق متبقية ثم يتجدد وحده "
                        + "(QR الممسوح يبقى مقبولًا دقيقتين بعد التجديد). "
                        + "الاتصال مشفّر AES-GCM. العنوان اليدوي احتياط: " + localIp(), 14));
            }
            if (role == Role.SINGLE) {
                panel.addView(bigBtn("نافذة تحكم عائمة فوق التطبيقات", v -> requestOverlayOrFallback()));
                panel.addView(label("عائم حقيقي فوق تيك توك بإذن أندرويد؛ عند الرفض يبقى زر «التحكم» داخل التطبيق.", 13));
            }
            if (role == Role.SENDER) panel.addView(bigBtn("فحص الاتصال قبل البث — قياس وتقرير", v -> showConnectionCheck()));
            LinearLayout r1 = row();
            r1.addView(btn("عرض الآن", v -> pushScene()));
            r1.addView(btn("استراحة آمنة", v -> toggleGate("break")));
            r1.addView(btn("إخفاء فوري", v -> toggleGate("emergency")));
            panel.addView(r1);
            panel.addView(head("قوالب جاهزة"));
            LinearLayout rt = row();
            rt.addView(btn("فقرة أسئلة", v -> applyTemplate("quiz")));
            rt.addView(btn("خواطر وحكم", v -> applyTemplate("thoughts")));
            rt.addView(btn("شريط أخبار", v -> applyTemplate("news")));
            panel.addView(rt);
            panel.addView(head("أضف عنصرًا"));
            LinearLayout ra = row();
            ra.addView(btn("+ نص", v -> addRegion("text")));
            ra.addView(btn("+ شكل", v -> addRegion("shape")));
            ra.addView(btn("+ شخصية", v -> addRegion("character")));
            panel.addView(ra);
            panel.addView(textInput);
            LinearLayout ra4 = row();
            ra4.addView(btn("تطبيق النص", v -> { JSONObject s = sel(); if (s != null) try { s.put("text", textInput.getText().toString()); } catch (Exception e) {} refresh(); }));
            ra4.addView(btn("اختر خطًا", v -> showFonts()));
            panel.addView(ra4);
            advancedPart(() -> {
                if (role == Role.SENDER) {
                    LinearLayout rw = row();
                    rw.addView(btn("Wi-Fi Direct: إنشاء مجموعة", v -> wifiDirectSender()));
                    rw.addView(btn("قطع Wi-Fi Direct", v -> wifiDirectOff()));
                    panel.addView(rw);
                    panel.addView(label("بديل دون نقطة اتصال: أنشئ مجموعة Wi-Fi Direct هنا، وعلى المستقبل اختر هذا الجهاز ثم أدخل الرمز كالمعتاد.", 13));
                }
                LinearLayout rt2 = row();
                rt2.addView(btn("عدّاد ونتائج", v -> applyTemplate("counter")));
                rt2.addView(btn("عرض صور", v -> applyTemplate("photos")));
                rt2.addView(btn("شاشة استراحة", v -> applyTemplate("break")));
                panel.addView(rt2);
                LinearLayout ra2 = row();
                ra2.addView(btn("+ رسم", v -> addRegion("draw")));
                ra2.addView(btn("+ فيديو حر", v -> addRegion("video")));
                ra2.addView(btn("+ ساعة", v -> addRegion("clock")));
                panel.addView(ra2);
                panel.addView(head("المنطقة المحددة — مسرح 1080×1920"));
                LinearLayout rn = row();
                rn.addView(btn("السابقة", v -> { selected--; syncPanel(); }));
                rn.addView(btn("التالية", v -> { selected++; syncPanel(); }));
                panel.addView(rn);
                LinearLayout rn2 = row();
                rn2.addView(btn("إظهار/إخفاء", v -> { JSONObject s = sel(); if (s != null) try { s.put("visible", !s.optBoolean("visible", true)); } catch (Exception e) {} refresh(); }));
                rn2.addView(btn("حذف", v -> deleteRegion()));
                panel.addView(rn2);
                LinearLayout ra3 = row();
                ra3.addView(btn("طبقة أعلى", v -> bumpZ(1)));
                ra3.addView(btn("طبقة أسفل", v -> bumpZ(-1)));
                ra3.addView(btn("صورة للمنطقة", v -> pickFile(1)));
                ra3.addView(btn("لون/خلفية", v -> cycleColors()));
                panel.addView(ra3);
                LinearLayout rf = row();
                rf.addView(btn("الخط التالي من 39", v -> cycleFont()));
                rf.addView(btn("رسم باللمس", v -> { drawMode = !drawMode; toast(drawMode ? "ارسم على المعاينة بعد إخفاء التحكم" : "توقف الرسم"); }));
                panel.addView(rf);
                seekX = seek(panel, "الموضع الأفقي", STAGE_W, v -> setSel("x", v));
                seekY = seek(panel, "الموضع العمودي", STAGE_H, v -> setSel("y", v));
                seekW = seek(panel, "العرض", STAGE_W, v -> setSel("w", Math.max(40, v)));
                seekH = seek(panel, "الارتفاع", STAGE_H, v -> setSel("h", Math.max(40, v)));
                seekSize = seek(panel, "حجم الخط", 220, v -> setSel("size", Math.max(14, v)));
                LinearLayout rbg = row();
                rbg.addView(btn("خلفية متدرجة", v -> {
                    String next = UiSimplify.nextInCycle(new String[]{"none", "navy", "green", "sunset", "purple"},
                            scene.optString("bgGradient", "none"));
                    try { scene.put("bgGradient", next); } catch (Exception e) {}
                    toast("تدرج الخلفية: " + next); refresh(); pushScene();
                }));
                rbg.addView(btn("تعتيم الخلفية", v -> {
                    int[] vals = {0, 64, 128, 190};
                    int cur = scene.optInt("bgDim", 0), next = 0;
                    for (int i = 0; i < vals.length; i++) if (vals[i] == cur) next = vals[(i + 1) % vals.length];
                    try { scene.put("bgDim", next); } catch (Exception e) {}
                    toast("تعتيم الخلفية: " + next); refresh(); pushScene();
                }));
                rbg.addView(btn("توزيع العناصر", v -> distributeRegions()));
                rbg.addView(btn("علامة WALIBRA", v -> toggleLayer("watermark", "العلامة المائية")));
                panel.addView(rbg);
                LinearLayout rlay = row();
                rlay.addView(btn("طبقة الخلفية", v -> toggleLayer("hideBg", "الخلفية")));
                rlay.addView(btn("طبقة النص", v -> toggleLayer("hideText", "النص")));
                panel.addView(rlay);
                LinearLayout rlay2 = row();
                rlay2.addView(btn("طبقة الصورة", v -> toggleLayer("hideImage", "الصورة")));
                rlay2.addView(btn("طبقة الكود", v -> toggleLayer("hideCode", "الكود")));
                panel.addView(rlay2);
                panel.addView(label("الخط الزمني للمنطقة (ثوانٍ): ظهور، اختفاء (0=دائم)، تكرار كل (0=بلا)", 14));
                LinearLayout rtl = row();
                EditText tStart = input("ظهور", "0"), tEnd = input("اختفاء", "0"), tRep = input("تكرار", "0");
                tStart.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                tEnd.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                tRep.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
                rtl.addView(tStart); rtl.addView(tEnd); rtl.addView(tRep);
                rtl.addView(btn("جدولة", v -> {
                    JSONObject s = sel(); if (s == null) return;
                    // خط مستقل: epoch هذه المنطقة وحدها، لا تصفير لبقية المناطق.
                    try { s.put("start", num(tStart)); s.put("end", num(tEnd)); s.put("repeat", num(tRep));
                          s.put("epoch", System.currentTimeMillis()); } catch (Exception e) {}
                    refresh(); pushScene(); toast("جُدولت المنطقة وحدها");
                }));
                panel.addView(rtl);
            });
        }
        if (controlSection.equals("text")) buildTextSection();
        if (controlSection.equals("image")) buildImageSection();
        if (controlSection.equals("buttons")) buildButtonsSection();
        if (controlSection.equals("video")) {
            panel.addView(head("الفيديو"));
            LinearLayout rv = row();
            rv.addView(btn("اختيار فيديو وإرساله", v -> pickFile(2)));
            rv.addView(btn("تشغيل/إيقاف", v -> videoCmd("toggle")));
            rv.addView(btn("إعادة", v -> videoCmd("restart")));
            panel.addView(rv);
            panel.addView(label("فيديو حتى 120MB: أجزاء مع تأكيد وصول وشريط تقدم واستئناف، ولا يظهر قبل تجهيزه كاملًا.", 13));
            panel.addView(bigBtn("الصوت وفحصه", v -> { controlSection = "audio"; buildPanel(); }));
            advancedPart(() -> {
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
            });
        }
        if (controlSection.equals("quiz")) {
            panel.addView(head("الأسئلة"));
            panel.addView(quizQ); panel.addView(quizOpts);
            LinearLayout rq = row();
            rq.addView(btn("أضف سؤالًا", v -> addQuestion()));
            rq.addView(btn("سؤال تالٍ", v -> quizCmd("next")));
            rq.addView(btn("ابدأ العدّاد", v -> quizCmd("timer")));
            panel.addView(rq);
            LinearLayout rq2 = row();
            rq2.addView(btn("أظهر التلميح", v -> quizCmd("hint")));
            rq2.addView(btn("اكشف الإجابة", v -> quizCmd("reveal")));
            panel.addView(rq2);
            advancedPart(() -> {
                LinearLayout rp = row();
                rp.addView(btn("نقاط فريق ١", v -> quizCmd("p1")));
                rp.addView(btn("نقاط فريق ٢", v -> quizCmd("p2")));
                panel.addView(rp);
            });
        }
        if (controlSection.equals("audio")) {
            panel.addView(head("الصوت"));
            LinearLayout rs = row();
            rs.addView(btn("انطق النص", v -> speak(textInput.getText().toString())));
            rs.addView(btn("مؤثر صوتي", v -> tone()));
            rs.addView(btn("موسيقى من الجهاز", v -> pickFile(3)));
            panel.addView(rs);
            panel.addView(bigBtn("افحص صوت بثك", v -> soundCheck()));
            advancedPart(() -> {
                LinearLayout rs2 = row();
                rs2.addView(btn("مسار الصوت: " + soundPath, v -> cycleSoundPath((Button) v)));
                rs2.addView(btn("مستوى الصوت", v -> {
                    float[] vols = {1f, 0.7f, 0.4f, 0.15f, 0f};
                    float cur = musicVolume, next = vols[0];
                    for (int i = 0; i < vols.length; i++) if (Math.abs(vols[i] - cur) < 0.01f) next = vols[(i + 1) % vols.length];
                    musicVolume = next;
                    try { if (music != null) music.setVolume(next, next); } catch (Exception e) {}
                    toast("مستوى الصوت: " + Math.round(next * 100) + "%");
                }));
                rs2.addView(btn("كتم/إلغاء كتم", v -> {
                    musicVolume = musicVolume == 0f ? 1f : 0f;
                    try { if (music != null) music.setVolume(musicVolume, musicVolume); } catch (Exception e) {}
                    toast(musicVolume == 0f ? "كُتم الصوت" : "أُلغي الكتم");
                }));
                panel.addView(rs2);
            });
        }
        if (controlSection.equals("code")) {
            buildCodeEditor();
            LinearLayout rp = row();
            rp.addView(btn("شغّل Python واعرض النتيجة", v -> runPython()));
            rp.addView(btn("اعرض الكود", v -> setCodeRegion(pyInput.getText().toString())));
            panel.addView(rp);
            advancedPart(() -> {
                panel.addView(head("الشخصية والمساعد"));
                LinearLayout rc = row();
                rc.addView(btn("تعبير: سعيد/حزين/متحمس", v -> cycleExpr()));
                rc.addView(btn("شخصية تنفذ نصًا", v -> characterCmd()));
                panel.addView(rc);
                panel.addView(assistInput);
                LinearLayout ras = row();
                ras.addView(btn("اقترح ردًا", v -> assistSuggest()));
                ras.addView(btn("موافق، اعرضه", v -> assistApprove()));
                ras.addView(btn("تجاهله", v -> { if (!assistQueue.isEmpty()) assistQueue.remove(0); toast("تُجاهل الاقتراح"); }));
                panel.addView(ras);
            });
        }
        if (controlSection.equals("more")) {
            panel.addView(head("مساعدك الرسمي"));
            Button etherMore = bigBtn(EtherAssistant.TITLE, v -> showEtherAssistant());
            etherMore.setVisibility(View.VISIBLE);
            etherMore.setBackground(rounded(UiSimplify.GREEN, UiSimplify.GREEN));
            etherMore.setTextColor(Color.WHITE);
            panel.addView(etherMore);
            panel.addView(head("تحسينات البث وحل الاتصال"));
            panel.addView(bigBtn("تحسينات البث الـ12", v -> showBroadcastImprovements()));
            panel.addView(bigBtn("تحسينات إضافية ١٣–٩٦ وعلاج الفشل", v -> showMoreImprovements()));
            panel.addView(bigBtn("حل مشكلة الاتصال — خطوات وبدائل", v -> showConnectionDoctor()));
            panel.addView(head("المزيد — كل الأقسام"));
            // كل قسم لحاله بزر عريض كامل الكلمات، لا تبويبات ضيقة.
            String[][] sectionBtns = {
                {"prepare", "التجهيز والربط"}, {"text", "النصوص والخطوط"},
                {"video", "الفيديو"}, {"audio", "الصوت وفحصه"},
                {"image", "الصور والخلفيات"}, {"quiz", "الأسئلة والمسابقة"},
                {"code", "الكود والمساعد"}, {"buttons", "الأزرار والمشاهد"}};
            for (String[] sb : sectionBtns) {
                String key = sb[0];
                panel.addView(bigBtn(sb[1], v -> { controlSection = key; buildPanel(); }));
            }
            // أفكار من مشروع وليد الأول، بأزرار عريضة كاملة الكلمات.
            panel.addView(head("من مشروعك الأول"));
            panel.addView(bigBtn("تقسيم الشاشة — مناطق جاهزة", v -> showZoneLayouts()));
            panel.addView(bigBtn("قوالب الاستوديو", v -> showStudioTemplates()));
            panel.addView(bigBtn("بطاقات البث الجاهزة", v -> showLiveCards()));
            panel.addView(bigBtn("ورقة الكتابة", v -> showPaperStyles()));
            panel.addView(bigBtn("أمر عربي سريع", v -> showArabicCommand()));
            panel.addView(head("أدوات سريعة"));
            LinearLayout rqk = row();
            rqk.addView(btn("شكر", v -> speakMode("شكرًا لدعمكم وتفاعلكم", true, false)));
            rqk.addView(btn("ختام", v -> speakMode("إلى اللقاء في بث قادم بإذن الله", true, false)));
            rqk.addView(btn("عبارات", v -> showPhrases()));
            panel.addView(rqk);
            LinearLayout rqk2 = row();
            rqk2.addView(btn("سؤال تالٍ", v -> quizCmd("next")));
            rqk2.addView(btn("سجل أخير", v -> showMsgLog()));
            rqk2.addView(btn("إخفاء التحكم", v -> setControlVisible(false)));
            panel.addView(rqk2);
            LinearLayout rx1 = row();
            rx1.addView(btn("عبارة جاهزة", v -> { String t = phrases.get((int)(System.currentTimeMillis()/1000) % phrases.size()); JSONObject s2 = sel(); if (s2 != null) try { s2.put("text", t.replace("{الاسم}", "صديقي").replace("{اليوم}", new java.text.SimpleDateFormat("EEEE", new Locale("ar")).format(new Date()))); } catch (Exception e) {} msgLog.add(t); refresh(); pushScene(); }));
            rx1.addView(btn("استطلاع", v -> { try { JSONObject r = region("poll", 60, 500, 960, 700, "استطلاع: نعم 0 — لا 0", 72); r.put("bg", 0xFF1E3A5F); regions().put(r); } catch (Exception e) {} refresh(); pushScene(); }));
            rx1.addView(btn("عجلة الحظ", v -> { String[] n = textInput.getText().toString().split("[,،]"); String win = n.length > 0 ? n[new SecureRandom().nextInt(n.length)].trim() : "اكتب أسماء مفصولة بفاصلة"; try { JSONObject r = region("wheel", 190, 600, 700, 700, "🎉 " + win, 72); regions().put(r); } catch (Exception e) {} refresh(); pushScene(); }));
            panel.addView(rx1);
            LinearLayout rx0 = row();
            rx0.addView(btn("قلوب/تصفيق", v -> { try { scene.put("effect", "❤️ 👏 ⭐"); scene.put("effectAt", System.currentTimeMillis()); } catch (Exception e) {} refresh(); pushScene(); }));
            rx0.addView(btn("شريط داعمين", v -> { try { JSONObject r = region("ticker", 0, 1680, 1080, 170, "شكرًا للداعمين: " + textInput.getText(), 56); r.put("bg", 0xFF7C3AED); regions().put(r); } catch (Exception e) {} refresh(); pushScene(); }));
            rx0.addView(btn("خلفية متحركة/لون", v -> { int[] bgs = {NAVY, 0xFF111827, 0xFF14532D, 0xFF7C2D12, 0xFF581C87}; try { scene.put("bg", bgs[(int)(System.currentTimeMillis()/1000) % bgs.length]); } catch (Exception e) {} refresh(); pushScene(); }));
            panel.addView(rx0);
            advancedPart(() -> {
                LinearLayout rx2 = row();
                rx2.addView(btn("مناطق آمنة", v -> {
                    safeZones = !safeZones;
                    try { scene.put("safeZones", safeZones); } catch (Exception e) {}
                    toast(safeZones ? "مناطق الأمان مفعّلة على المعاينة والمستقبل معًا" : "أُوقفت مناطق الأمان على الجهازين");
                    refresh(); pushScene();
                }));
                rx2.addView(btn("حفظ نسخة للتراجع", v -> { undoStack.add(scene.toString()); toast("حُفظت نسخة"); }));
                panel.addView(rx2);
                LinearLayout rx3 = row();
                rx3.addView(btn("شكل هندسي", v -> { addRegion("shape"); JSONObject s2 = sel(); String[] sh = {"round", "circle"}; try { s2.put("shape", sh[(int)(System.currentTimeMillis()/1000) % 2]); } catch (Exception e) {} refresh(); }));
                rx3.addView(btn("سبورة", v -> { try { scene.put("bg", 0xFF14532D); JSONObject r = region("draw", 40, 200, 1000, 1400, "", 60); regions().put(r); selected = regions().length() - 1; drawMode = true; } catch (Exception e) {} refresh(); pushScene(); }));
                panel.addView(rx3);
                LinearLayout rtk = row();
                rtk.addView(btn("اتجاه الشريط", v -> {
                    try { scene.put("tickerLtr", !scene.optBoolean("tickerLtr")); } catch (Exception e) {}
                    toast(scene.optBoolean("tickerLtr") ? "الشريط: يسار إلى يمين" : "الشريط: يمين إلى يسار");
                    refresh(); pushScene();
                }));
                rtk.addView(btn("سرعة الشريط", v -> {
                    int[] vals = {1, 2, 3, 5};
                    int cur = scene.optInt("tickerSpeed", 2), next = vals[0];
                    for (int i = 0; i < vals.length; i++) if (vals[i] == cur) next = vals[(i + 1) % vals.length];
                    try { scene.put("tickerSpeed", next); } catch (Exception e) {}
                    toast("سرعة الشريط: " + next); refresh(); pushScene();
                }));
                rtk.addView(btn("مدة العرض", v -> {
                    JSONObject selR = sel(); if (selR == null) { toast("اختر عنصرًا أولًا"); return; }
                    String next = UiSimplify.nextInCycle(new String[]{"always", "30s", "60s"},
                            selR.optString("duration", "always"));
                    try { selR.put("duration", next);
                        selR.put("end", next.equals("always") ? 0 : next.equals("30s") ? 30 : 60);
                        selR.put("start", 0); selR.put("epoch", System.currentTimeMillis());
                    } catch (Exception e) {}
                    toast("مدة العرض: " + next); refresh(); pushScene();
                }));
                panel.addView(rtk);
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
            });
        }
        endAdvanced();
        syncPanel();
    }
    /** المشترك المتقدم في كل قسم: بحث، قفل لمس، إزالة منفصلة، حذف، مشاهد. */
    void buildCommonAdvanced() {
        panel.addView(head("بحث وإزالة وحفظ"));
        EditText btnSearch = input("بحث سريع في الأزرار…", "");
        LinearLayout rsearch = row();
        btnSearch.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 2));
        rsearch.addView(btnSearch);
        rsearch.addView(btn("ابحث", v -> searchButtons(btnSearch.getText().toString())));
        panel.addView(rsearch);
        LinearLayout rdel = row();
        rdel.addView(btn(touchLock ? "فتح قفل اللمس" : "قفل اللمس",
                v -> { touchLock = !touchLock; toast(touchLock ? "قُفل اللمس الخاطئ في التجهيز" : "فُتح اللمس"); buildPanel(); }));
        rdel.addView(btn("كل العناصر المضافة — حذف أي عنصر", v -> showElementsDelete()));
        panel.addView(rdel);
        LinearLayout rscene = row();
        rscene.addView(btn("حفظ المشهد", v -> saveSceneDialog()));
        rscene.addView(btn("المشاهد المحفوظة", v -> showSavedScenes()));
        panel.addView(rscene);
        panel.addView(label("إزالة منفصلة — كل عنصر وحده:", 14));
        String[][] removals = {{"إزالة النص", "text"}, {"إزالة الفيديو", "video"}, {"إزالة الصورة", "image"},
                {"إزالة الصوت", "audio"}, {"إزالة الإيموجي", "emoji"}, {"إزالة الكل", "all"}};
        for (List<String[]> chunk : UiSimplify.chunk(Arrays.asList(removals), 3)) {
            LinearLayout rr = row();
            for (String[] rem : chunk) {
                String kind = rem[1];
                rr.addView(btn(rem[0], v -> removeKind(kind)));
            }
            panel.addView(rr);
        }
    }
    // ---------- 25 Dec: sections, prepare, removal, buttons, scenes ----------
    void setPrepareMode(boolean on) {
        prepareMode = on;
        if (panelScroll != null) panelScroll.setVisibility(on ? View.GONE : View.VISIBLE);
        if (prepareBar != null) prepareBar.setVisibility(on ? View.VISIBLE : View.GONE);
        if (floatBtn != null) floatBtn.setVisibility(View.GONE);
        if (topBar != null) topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        if (bottomNav != null) bottomNav.setVisibility(on ? View.GONE : View.VISIBLE);
        if (quickBar != null) quickBar.setVisibility(on ? View.GONE : View.VISIBLE);
        if (status != null) status.setVisibility(View.VISIBLE);
        setStatus(on ? "تجهيز الشاشة: اسحب العناصر ثم أرسل" : "لوحة التحكم");
        refresh();
    }
    void resizeSelected(int d) {
        JSONObject s = sel(); if (s == null) return;
        try { s.put("w", clamp(s.optInt("w")+d,40,STAGE_W)); s.put("h", clamp(s.optInt("h")+d,40,STAGE_H)); } catch(Exception e){}
        refresh();
    }
    void undoScene() {
        if (undoStack.isEmpty()) { toast("لا شيء للتراجع"); return; }
        undoing = true; redoStack.add(scene.toString());
        try { JSONObject u = sanitizeScene(new JSONObject(undoStack.remove(undoStack.size()-1))); if (u != null) scene = u; } catch(Exception e){}
        undoing = false; lastSnapshot = scene.toString(); refresh(); pushScene();
    }
    boolean isEmojiRegion(JSONObject r) {
        String t = r.optString("text").trim();
        return r.optString("type").equals("sticker") || r.optString("type").equals("emoji")
            || (!t.isEmpty() && t.codePointCount(0,t.length()) <= 4 && t.codePoints().anyMatch(c -> c >= 0x1F000 || (c>=0x2600 && c<=0x27BF)));
    }
    void removeKind(String kind) { removeKind(kind,false); }
    void removeKind(String kind, boolean confirmed) {
        if (!confirmed && (kind.equals("all") || kind.equals("video") || kind.equals("image"))) {
            new AlertDialog.Builder(this).setTitle("تأكيد إزالة")
                .setMessage("ستزيل: " + kind + ". يمكنك التراجع بعدها من «إلغاء آخر إجراء».")
                .setPositiveButton("نعم، أزل", (d,w)->removeKind(kind,true))
                .setNegativeButton("لا، أبقِ", null).show(); return; }
        undoStack.add(scene.toString());
        try {
            if (kind.equals("audio") || kind.equals("all")) {
                stopMusic(false); if (ambient != null) { try{ambient.stop();}catch(Exception e){} }
                if (tts != null) tts.stop(); sendJson(msg("sound",""));
                scene.put("speakText","");
            }
            if (kind.equals("video") || kind.equals("all")) {
                JSONObject v = scene.optJSONObject("video");
                if (v != null) { v.put("name",""); v.put("playing",false); v.put("pos",0); }
                if (videoView != null) { videoView.stopPlayback(); videoView.setVisibility(View.GONE); }
                videoPrepared = false;
            }
            JSONArray keep = new JSONArray();
            for (int i=0;i<regions().length();i++) {
                JSONObject r = regions().optJSONObject(i); if (r==null) continue;
                String type = r.optString("type");
                boolean drop = kind.equals("all")
                    || (kind.equals("text") && (type.equals("text")||type.equals("ticker")||type.equals("code")))
                    || (kind.equals("video") && type.equals("video"))
                    || (kind.equals("image") && (type.equals("image")||!r.optString("img").isEmpty()))
                    || (kind.equals("emoji") && isEmojiRegion(r));
                if (!drop) keep.put(r);
                else if (kind.equals("image") && !type.equals("image")) { r.put("img",""); keep.put(r); }
            }
            scene.put("regions", keep);
            if (kind.equals("all")) { scene.put("effect",""); scene.put("break",false); scene.put("emergency",false); }
            selected = 0;
        } catch(Exception e){}
        refresh(); pushScene(); toast("أُزيل: " + kind + " — التراجع من تحسين ٧٤");
        if (panel != null && !prepareMode) buildPanel();
    }
    void showElementsDelete() {
        JSONArray r = regions();
        if (r.length()==0) { toast("لا عناصر مضافة"); return; }
        String[] names = new String[r.length()];
        for (int i=0;i<r.length();i++) {
            JSONObject e=r.optJSONObject(i);
            String t=e.optString("text").trim(); if (t.length()>28) t=t.substring(0,28)+"…";
            names[i]=(i+1)+". "+e.optString("type")+(t.isEmpty()?"":" — "+t)+"  ✕ حذف";
        }
        new AlertDialog.Builder(this).setTitle("كل العناصر المضافة — اضغط لحذف أي عنصر")
            .setItems(names,(d,w)->{ selected=w; deleteRegion(); showElementsDelete(); })
            .setNegativeButton("إغلاق",null).show();
    }
    void buildTextSection() {
        panel.addView(head("النص"));
        panel.addView(textInput);
        LinearLayout r = row();
        r.addView(btn("تطبيق النص", v -> { JSONObject s = sel(); if (s != null) try { s.put("text", textInput.getText().toString()); } catch (Exception e) {} refresh(); pushScene(); }));
        r.addView(btn("+ نص جديد", v -> { addRegion("text"); buildPanel(); }));
        r.addView(btn("انطق النص", v -> speak(textInput.getText().toString())));
        panel.addView(r);
        LinearLayout r2 = row();
        r2.addView(btn("اختر خطًا من 39", v -> showFonts()));
        r2.addView(btn("لون/خلفية", v -> cycleColors()));
        r2.addView(btn("عبارات جاهزة", v -> showPhrases()));
        panel.addView(r2);
        seekSize = seek(panel, "حجم الخط", 220, v -> setSel("size", Math.max(14, v)));
        advancedPart(() -> {
            LinearLayout r3 = row();
            r3.addView(btn("الخط التالي", v -> cycleFont()));
            r3.addView(btn("ملصقات وإيموجي", v -> showStickers()));
            r3.addView(btn("حذف العنصر المحدد", v -> deleteRegion()));
            panel.addView(r3);
            LinearLayout r4 = row();
            r4.addView(btn("نمط الخط", v -> cycleRegionField("style", UiSimplify.TEXT_STYLES, UiSimplify.TEXT_STYLE_LABELS, "نمط الخط")));
            r4.addView(btn("حركة النص", v -> cycleRegionField("anim", UiSimplify.ANIM_MODES, UiSimplify.ANIM_LABELS, "حركة النص")));
            r4.addView(btn("موضع النص", v -> cycleTextPosition()));
            panel.addView(r4);
            panel.addView(bigBtn("إزالة النص وحده", v -> removeKind("text")));
            panel.addView(label("العربي يظهر قطعة واحدة متصلة بالتشكيل، ولا يُقص حرفًا حرفًا.", 13));
        });
    }
    void buildImageSection() {
        panel.addView(head("الصورة"));
        LinearLayout r = row();
        r.addView(btn("اختيار صورة", v -> pickFile(1)));
        r.addView(btn("خلفيات جاهزة", v -> showBackgrounds()));
        r.addView(btn("ملصقات وإيموجي", v -> showStickers()));
        panel.addView(r);
        panel.addView(label("لتحريك الصورة وتكبيرها: اضغط «جهّز» في الأعلى واسحبها أو اقرص بإصبعين.", 13));
        advancedPart(() -> {
            LinearLayout r2 = row();
            r2.addView(btn("إزالة الصورة وحدها", v -> removeKind("image")));
            r2.addView(btn("إزالة الإيموجي وحده", v -> removeKind("emoji")));
            r2.addView(btn("إزالة خلفية الصورة", v -> processImage(true)));
            panel.addView(r2);
            LinearLayout r3 = row();
            r3.addView(btn("حجم جاهز", v -> cyclePresetSize()));
            r3.addView(btn("تدوير", v -> cycleRegionInt("rotation", new int[]{0, 15, 45, 90, 180}, "التدوير", "°")));
            r3.addView(btn("شفافية", v -> cycleRegionInt("alpha", new int[]{255, 200, 150, 100}, "الشفافية", "")));
            r3.addView(btn("ملاءمة", v -> cycleRegionField("fit", UiSimplify.FIT_MODES, UiSimplify.FIT_LABELS, "الملاءمة")));
            panel.addView(r3);
        });
    }
    void buildCodeEditor() {
        panel.addView(head("كود Python"));
        List<String> symbols = Arrays.asList("print()", "for ", "if ", "def ", "return ", "    ",
                ":", "()", "[]", "{}", "=", "+");
        for (List<String> chunk : UiSimplify.chunk(symbols, 6)) {
            LinearLayout sym = row();
            for (String symText : chunk) {
                String insert = symText;
                sym.addView(btn(symText.trim().isEmpty() ? "مسافة" : symText, v -> {
                    int pos = Math.max(0, pyInput.getSelectionStart());
                    pyInput.getText().insert(pos, insert);
                    if (insert.endsWith("()")) pyInput.setSelection(pos + insert.length() - 1);
                }));
            }
            panel.addView(sym);
        }
        panel.addView(pyInput);
        LinearLayout r = row();
        r.addView(btn("أمثلة جاهزة", v -> showExamples()));
        panel.addView(r);
        advancedPart(() -> {
            LinearLayout r2 = row();
            r2.addView(btn("خطوة خطوة", v -> pythonStep()));
            r2.addView(btn("إيقاف الكود", v -> { if (pyToken != null) pyToken.stop(); if (pyStep != null) pyStep.stop(); toast("أُوقف الكود"); }));
            panel.addView(r2);
            LinearLayout r3 = row();
            r3.addView(btn("مكتبات Python", v -> showPythonModules()));
            r3.addView(btn("إكمال تلقائي", v -> {
                String code = pyInput.getText().toString();
                String[] words = {"print(", "for ", "while ", "if ", "elif ", "else:", "def ", "return ",
                        "import ", "range(", "len(", "input(", "True", "False", "None"};
                String tail = code.substring(Math.max(0, code.length() - 12));
                for (String w : words) {
                    int cut = Math.min(w.length() - 1, tail.length());
                    for (int k = cut; k >= 2; k--)
                        if (tail.endsWith(w.substring(0, k))) {
                            pyInput.append(w.substring(k)); toast("أُكمل: " + w); return;
                        }
                }
                toast("اكتب بداية كلمة ثم إكمال تلقائي");
            }));
            r3.addView(btn("ترقيم الأسطر", v -> {
                String[] lines = pyInput.getText().toString().split("\n", -1);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < lines.length; i++) sb.append(i + 1).append(": ").append(lines[i]).append("\n");
                new AlertDialog.Builder(this).setTitle("الكود مرقّم الأسطر")
                        .setMessage(sb.toString()).setPositiveButton("تم", null).show();
            }));
            panel.addView(r3);
            panel.addView(label("النتيجة تظهر بوضوح على المسرح وعلى المستقبل، والخطأ يُشرح بالعربية.", 13));
        });
    }
    // Searchable button registry: name -> section/action
    Map<String,Runnable> buttonActions() {
        Map<String,Runnable> m=new LinkedHashMap<>();
        m.put("تجهيز الشاشة",()->setPrepareMode(true));
        m.put("إرسال الآن",this::pushScene);
        m.put("إزالة النص",()->removeKind("text"));
        m.put("إزالة الفيديو",()->removeKind("video"));
        m.put("إزالة الصورة",()->removeKind("image"));
        m.put("إزالة الصوت",()->removeKind("audio"));
        m.put("إزالة الإيموجي",()->removeKind("emoji"));
        m.put("إزالة الكل",()->removeKind("all"));
        m.put("حذف أي عنصر مضاف",this::showElementsDelete);
        m.put("النص والخطوط",()->{controlSection="text";buildPanel();});
        m.put("الفيديو",()->{controlSection="video";buildPanel();});
        m.put("الصورة والخلفيات",()->{controlSection="image";buildPanel();});
        m.put("الصوت وفحصه",()->{controlSection="audio";buildPanel();});
        m.put("الأسئلة",()->{controlSection="quiz";buildPanel();});
        m.put("كود Python",()->{controlSection="code";buildPanel();});
        m.put("حفظ المشهد",this::saveSceneDialog);
        m.put("المشاهد المحفوظة",this::showSavedScenes);
        m.put("تعديل الأزرار",()->{controlSection="buttons";buildPanel();});
        m.put("تراجع",this::undoScene);
        return m;
    }
    void searchButtons(String q) {
        String query=q==null?"":q.trim();
        List<String> names=new ArrayList<>();
        for (String n: buttonActions().keySet())
            if (query.isEmpty() || n.contains(query) || buttonLabels.getOrDefault(n,n).contains(query)) names.add(n);
        if (names.isEmpty()) { toast("لا زر بهذا الاسم"); return; }
        final List<String> sortedNames = UiSimplify.primaryFirst(controlSection, names);
        new AlertDialog.Builder(this).setTitle("نتائج بحث الأزرار")
            .setItems(sortedNames.toArray(new String[0]),(d,w)->buttonActions().get(sortedNames.get(w)).run()).show();
    }
    boolean buttonPrefsLoaded=false;
    void loadButtonPrefs() {
        if (buttonPrefsLoaded) return; buttonPrefsLoaded=true;
        try {
            JSONObject o=new JSONObject(getPreferences(MODE_PRIVATE).getString("buttonPrefs","{}"));
            JSONObject labels=o.optJSONObject("labels"); if(labels!=null){Iterator<String> it=labels.keys();while(it.hasNext()){String k=it.next();buttonLabels.put(k,labels.optString(k));}}
            JSONObject sizes=o.optJSONObject("sizes"); if(sizes!=null){Iterator<String> it=sizes.keys();while(it.hasNext()){String k=it.next();buttonSizes.put(k,sizes.optInt(k,15));}}
            JSONArray order=o.optJSONArray("order"); if(order!=null)for(int i=0;i<order.length();i++)buttonOrder.add(order.optString(i));
            JSONArray hidden=o.optJSONArray("hidden"); if(hidden!=null)for(int i=0;i<hidden.length();i++)hiddenButtons.add(hidden.optString(i));
        } catch(Exception e){}
    }
    void saveButtonPrefs() {
        try {
            JSONObject o=new JSONObject();
            o.put("labels",new JSONObject(buttonLabels)); o.put("sizes",new JSONObject(buttonSizes));
            o.put("order",new JSONArray(buttonOrder)); o.put("hidden",new JSONArray(hiddenButtons));
            getPreferences(MODE_PRIVATE).edit().putString("buttonPrefs",o.toString()).apply();
        } catch(Exception e){}
    }
    void buildButtonsSection() {
        panel.addView(head("الأزرار والمشاهد"));
        LinearLayout r = row();
        r.addView(btn("حفظ المشهد الحالي", v -> saveSceneDialog()));
        r.addView(btn("فتح مشهد محفوظ", v -> showSavedScenes()));
        panel.addView(r);
        panel.addView(label("تعديل كل زر (اسمه وحجمه وترتيبه وإخفاؤه) خلف «متقدم» في الأسفل، ويُحفظ على الجهاز.", 13));
        advancedPart(() -> {
            List<String> names = new ArrayList<>(buttonActions().keySet());
            names.sort(Comparator.comparingInt(n -> { int i = buttonOrder.indexOf(n); return i < 0 ? 999 : i; }));
            for (String n : names) {
                String name = n;
                panel.addView(bigBtn(buttonLabels.getOrDefault(name, name)
                        + (hiddenButtons.contains(name) ? " (مخفي)" : ""),
                        v -> customizeButton(name)));
            }
            panel.addView(bigBtn("استعادة الأزرار الافتراضية", v -> {
                buttonLabels.clear(); buttonSizes.clear(); buttonOrder.clear(); hiddenButtons.clear();
                saveButtonPrefs(); buildPanel(); toast("استُعيدت الأزرار");
            }));
        });
    }
    void customizeButton(String name) {
        EditText nameIn=input("اسم الزر الجديد",buttonLabels.getOrDefault(name,name));
        String[] opts={"حفظ الاسم","تكبير الزر","تصغير الزر","نقله للأعلى","نقله للأسفل",
            hiddenButtons.contains(name)?"إظهار الزر":"إخفاء الزر","تشغيل الزر الآن"};
        LinearLayout box=col(); box.addView(nameIn);
        new AlertDialog.Builder(this).setTitle("تعديل زر: "+name).setView(box)
            .setItems(opts,(d,w)->{
                List<String> order=new ArrayList<>(buttonActions().keySet());
                if(!buttonOrder.isEmpty())order=new ArrayList<>(buttonOrder);
                int idx=order.indexOf(name);
                switch(w){
                    case 0: buttonLabels.put(name,nameIn.getText().toString().trim()); break;
                    case 1: buttonSizes.put(name,Math.min(26,buttonSizes.getOrDefault(name,15)+2)); break;
                    case 2: buttonSizes.put(name,Math.max(11,buttonSizes.getOrDefault(name,15)-2)); break;
                    case 3: if(idx>0){order.remove(idx);order.add(idx-1,name);} buttonOrder.clear();buttonOrder.addAll(order); break;
                    case 4: if(idx>=0&&idx<order.size()-1){order.remove(idx);order.add(idx+1,name);} buttonOrder.clear();buttonOrder.addAll(order); break;
                    case 5: if(hiddenButtons.contains(name))hiddenButtons.remove(name);else hiddenButtons.add(name); break;
                    case 6: buttonActions().get(name).run(); return;
                }
                saveButtonPrefs(); buildPanel(); toast("حُفظ تعديل الزر");
            }).setNegativeButton("إغلاق",null).show();
    }
    JSONObject savedScenes() {
        try { return new JSONObject(getPreferences(MODE_PRIVATE).getString("savedScenes","{}")); }
        catch(Exception e){ return new JSONObject(); }
    }
    void saveSceneDialog() {
        EditText nameIn=input("اسم المشهد","مشهد "+new SimpleDateFormat("HH:mm",Locale.US).format(new Date()));
        new AlertDialog.Builder(this).setTitle("حفظ مشهد جاهز").setView(nameIn)
            .setPositiveButton("احفظ", (d,w)->{
                try { JSONObject all=savedScenes(); all.put(nameIn.getText().toString().trim(),scene.toString());
                    getPreferences(MODE_PRIVATE).edit().putString("savedScenes",all.toString()).apply();
                    toast("حُفظ المشهد"); } catch(Exception e){ toast("تعذر الحفظ"); }
            }).setNegativeButton("إلغاء",null).show();
    }
    void showSavedScenes() {
        JSONObject all=savedScenes(); List<String> names=new ArrayList<>();
        Iterator<String> it=all.keys(); while(it.hasNext())names.add(it.next());
        if(names.isEmpty()){toast("لا مشاهد محفوظة بعد");return;}
        Collections.sort(names);
        new AlertDialog.Builder(this).setTitle("المشاهد المحفوظة — اضغط للفتح، مطوّلًا في القائمة التالية للحذف")
            .setItems(names.toArray(new String[0]),(d,w)->{
                String[] act={"فتح وإرسال","فتح للتجهيز دون إرسال","حذف المشهد"};
                new AlertDialog.Builder(this).setTitle(names.get(w)).setItems(act,(d2,w2)->{
                    if(w2==2){all.remove(names.get(w));getPreferences(MODE_PRIVATE).edit().putString("savedScenes",all.toString()).apply();toast("حُذف المشهد");return;}
                    try{JSONObject loaded=sanitizeScene(new JSONObject(all.optString(names.get(w))));
                        if(loaded!=null){scene=loaded;selected=0;refresh();if(w2==0)pushScene();else setPrepareMode(true);}}catch(Exception e){}
                }).show();
            }).show();
    }
    View qrView() {
        View v = new View(this) {
            boolean[][] m;
            @Override protected void onDraw(Canvas cv) {
                super.onDraw(cv);
                try {
                    if (m == null) {
                        SessionGuard.PairingOffer offer = qrGuard.currentOffer();
                        m = QrCodec.encodePairingMatrix(localIp(), PORT, qrSecret,
                                offer == null ? pairingSalt : offer.salt(),
                                offer == null ? null : offer.sessionId,
                                offer == null ? 0 : offer.expiresAtMs,
                                offer == null ? 0 : offer.epoch,
                                wifiGroupName.isEmpty() ? null : wifiGroupName,
                                wifiPassphrase.isEmpty() ? null : wifiPassphrase);
                    }
                    int n = m.length, size = Math.min(getWidth(), getHeight());
                    float cell = size / (float)(n + 8);
                    Paint p = new Paint(); p.setColor(Color.WHITE); cv.drawRect(0,0,size,size,p);
                    p.setColor(Color.BLACK);
                    for (int y=0;y<n;y++) for (int x=0;x<n;x++) if (m[y][x])
                        cv.drawRect((x+4)*cell,(y+4)*cell,(x+5)*cell,(y+5)*cell,p);
                } catch (Exception e) {}
            }
        };
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(200), dp(200));
        qlp.gravity = Gravity.CENTER_HORIZONTAL; qlp.setMargins(dp(4), dp(4), dp(4), dp(4));
        v.setLayoutParams(qlp);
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
    void putScene(String k, boolean v) { try { scene.put(k, v); } catch (Exception e) {} applyMediaGate(); refresh(); }
    /** طوارئ/استراحة: إخفاء وإيقاف فعلي لكل الوسائط هنا وعلى المستقبل (عبر المشهد). */
    void toggleGate(String k) {
        boolean on = !scene.optBoolean(k);
        if (on && k.equals("emergency")) { emergencyCount++; logLive("طوارئ: أُخفي كل شيء فورًا"); }
        if (!on && k.equals("emergency")) logLive("عاد العرض بعد الطوارئ");
        putScene(k, on);
        if (on) { // أوقف صوت المستقبل صراحة أيضًا، لا المشهد وحده
            sendJson(msg("sound", ""));
            toast(k.equals("emergency") ? "طوارئ: أُخفي الفيديو وأُوقف كل صوت" : "استراحة: أُخفي الفيديو وأُوقف كل صوت");
        } else toast("عاد العرض");
        pushScene();
    }
    /** يُستدعى عند أي تغيّر للمشهد/الدور/الخلفية: بوابة وسائط واحدة. */
    void applyMediaGate() {
        ui.post(() -> {
            if (mediaGated() || !foreground) {
                if (videoView != null) { try { videoView.pause(); } catch (Exception e) {} videoView.setVisibility(View.GONE); }
                try { if (music != null && music.isPlaying()) { gatedMusicWasPlaying = true; music.pause(); } } catch (Exception e) {}
                try { if (ambient != null && ambient.isPlaying()) ambient.pause(); } catch (Exception e) {}
                if (tts != null) tts.stop(); speaking = false;
                if (toneGen != null) try { toneGen.stopTone(); } catch (Exception e) {}
                soundLevel = 0; soundLevelUntil = 0;
            } else {
                if (gatedMusicWasPlaying && music != null) {
                    gatedMusicWasPlaying = false;
                    if (soundAllowedNow()) try { music.start(); } catch (Exception e) {}
                }
                applyVideo(); // يعيد إظهار/تشغيل الفيديو بحسب حالة المشهد
            }
            refresh();
        });
    }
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
        JSONArray r = regions(); if (r.length() == 0) { toast("لا عنصر لحذفه"); return; }
        JSONArray n = new JSONArray();
        for (int i = 0; i < r.length(); i++) if (i != selected) n.put(r.optJSONObject(i));
        try { scene.put("regions", n); } catch (Exception e) {}
        selected = 0; syncPanel(); refresh(); pushScene(); toast("حُذف العنصر");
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
        for(int i=0;i<names.length;i++) names[i]=(i+1)+". "+UiSimplify.fontArabicName(i)
                +" ("+FONT_FILES[i].replace(".ttf","")+")";
        new AlertDialog.Builder(this).setTitle("خطوط Typewriter Studio الـ39 — ثابتة على الجهازين")
          .setItems(names,(d,w)->{JSONObject s=sel(); if(s!=null)try{s.put("font",FONT_FILES[w]);}catch(Exception e){} toast("الخط: "+UiSimplify.fontArabicName(w)); refresh(); pushScene();}).show();
    }
    // ---- 7.0: أنماط وحجوم وطبقات وخلفية ومكتبات ----
    void cycleRegionField(String field, String[] modes, String[] labels, String title) {
        JSONObject s = sel(); if (s == null) { toast("اختر عنصرًا أولًا"); return; }
        String next = UiSimplify.nextInCycle(modes, s.optString(field, modes[0]));
        try { s.put(field, next); s.put("animAt", System.currentTimeMillis()); } catch (Exception e) {}
        toast(title + ": " + UiSimplify.cycleLabel(modes, labels, next));
        refresh(); pushScene();
    }
    void cyclePresetSize() {
        JSONObject s = sel(); if (s == null) { toast("اختر عنصرًا أولًا"); return; }
        String next = UiSimplify.nextInCycle(UiSimplify.PRESET_SIZES, s.optString("preset", "original"));
        int[] r = UiSimplify.presetRect(next, STAGE_W, STAGE_H, s.optInt("w"), s.optInt("h"));
        try { s.put("preset", next); s.put("x", r[0]); s.put("y", r[1]); s.put("w", r[2]); s.put("h", r[3]); } catch (Exception e) {}
        toast("الحجم: " + UiSimplify.cycleLabel(UiSimplify.PRESET_SIZES, UiSimplify.PRESET_SIZE_LABELS, next));
        syncPanel(); refresh(); pushScene();
    }
    void cycleRegionInt(String field, int[] values, String title, String unit) {
        JSONObject s = sel(); if (s == null) { toast("اختر عنصرًا أولًا"); return; }
        int cur = s.optInt(field, values[0]), next = values[0];
        for (int i = 0; i < values.length; i++) if (values[i] == cur) next = values[(i + 1) % values.length];
        try { s.put(field, next); } catch (Exception e) {}
        toast(title + ": " + next + unit);
        refresh(); pushScene();
    }
    void cycleTextPosition() {
        JSONObject s = sel(); if (s == null) { toast("اختر عنصرًا أولًا"); return; }
        int pos = (s.optInt("pos9", -1) + 1) % 9;
        int[] xs = {40, (STAGE_W - s.optInt("w")) / 2, STAGE_W - s.optInt("w") - 40};
        int[] ys = {120, (STAGE_H - s.optInt("h")) / 2, STAGE_H - s.optInt("h") - 220};
        String[] names = {"أعلى يمين", "أعلى وسط", "أعلى يسار", "وسط يمين", "الوسط", "وسط يسار",
                "أسفل يمين", "أسفل وسط", "أسفل يسار"};
        try { s.put("pos9", pos); s.put("x", Math.max(0, xs[pos % 3])); s.put("y", Math.max(0, ys[pos / 3])); } catch (Exception e) {}
        toast("موضع النص: " + names[pos]);
        syncPanel(); refresh(); pushScene();
    }
    void toggleLayer(String key, String name) {
        try { scene.put(key, !scene.optBoolean(key)); } catch (Exception e) {}
        toast(name + ": " + (scene.optBoolean(key) ? "مخفية" : "ظاهرة"));
        refresh(); pushScene();
    }
    void distributeRegions() {
        int n = regions().length();
        if (n < 2) { toast("أضف عنصرين على الأقل للتوزيع"); return; }
        int w = Math.min(420, STAGE_W / n);
        int[] xs = UiSimplify.distributeX(n, STAGE_W, w);
        try {
            for (int i = 0; i < n; i++) {
                JSONObject r = regions().optJSONObject(i);
                if (r != null && !r.optBoolean("locked")) { r.put("x", xs[i]); r.put("w", w); }
            }
        } catch (Exception e) {}
        toast("وُزّعت العناصر بمسافات متساوية");
        refresh(); pushScene();
    }
    void showPythonModules() {
        List<String[]> mods = UiSimplify.searchModules("");
        String[] names = new String[mods.size()];
        for (int i = 0; i < mods.size(); i++) names[i] = mods.get(i)[0] + " — " + mods.get(i)[1] + " (مدمجة)";
        new AlertDialog.Builder(this)
                .setTitle("مكتبات Python المدمجة دون نت — اضغط لاختبارها")
                .setItems(names, (d, w) -> {
                    String[] m = mods.get(w);
                    io.execute(() -> {
                        String out;
                        try { out = MiniPython.run(m[2], new ArrayList<>()); }
                        catch (Exception e) { out = "خطأ: " + e.getMessage(); }
                        String result = out;
                        ui.post(() -> new AlertDialog.Builder(this)
                                .setTitle(m[0] + " — " + m[1])
                                .setMessage("جاهزة قبل البث وتعمل دون نت داخل المحاكاة الآمنة.\n"
                                        + "تنزيل PyPI الحقيقي يحتاج نت فلا يُدّعى هنا.\n\n"
                                        + "اختبار سريع:\n" + m[2] + "\nالنتيجة: " + result)
                                .setPositiveButton("استخدمها في المحرر", (d2, w2) -> {
                                    pyInput.setText(m[2]); controlSection = "code"; buildPanel();
                                })
                                .setNegativeButton("إغلاق", null).show());
                    });
                }).setNegativeButton("إغلاق", null).show();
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

    // ---------- أفكار المشروع الأول ----------
    void showZoneLayouts() {
        new AlertDialog.Builder(this).setTitle("تقسيم الشاشة — اختر تقسيمًا")
                .setItems(OldProjectIdeas.LAYOUT_NAMES,
                        (d, w) -> applyZoneLayout(OldProjectIdeas.LAYOUT_IDS[w]))
                .setNegativeButton("إلغاء", null).show();
    }
    void applyZoneLayout(String id) {
        try {
            JSONArray r = new JSONArray();
            Object[][] zones = OldProjectIdeas.layoutZones(id);
            for (int i = 0; i < zones.length; i++) {
                int[] rect = OldProjectIdeas.zoneRect(zones[i], STAGE_W, STAGE_H);
                String type = (String) zones[i][1];
                String label = type.equals("image") ? "اختر صورة — " + zones[i][0]
                        : type.equals("ticker") ? "شريط: اكتب خبرك هنا"
                        : (String) zones[i][0];
                JSONObject z = region(type, rect[0], rect[1], rect[2], rect[3], label,
                        type.equals("ticker") ? 56 : 72);
                z.put("z", i);
                r.put(z);
            }
            scene.put("regions", r); selected = 0;
            scene.put("transitionAt", System.currentTimeMillis());
            sceneStartMs = System.currentTimeMillis();
            toast("طُبّق تقسيم الشاشة: " + zones.length + " مناطق");
        } catch (Exception e) {}
        syncPanel(); pushScene();
    }
    void showStudioTemplates() {
        String[] names = new String[OldProjectIdeas.STUDIO_TEMPLATES.length];
        for (int i = 0; i < names.length; i++) names[i] = (String) OldProjectIdeas.STUDIO_TEMPLATES[i][0];
        new AlertDialog.Builder(this).setTitle("قوالب الاستوديو")
                .setItems(names, (d, w) -> {
                    Object[] t = OldProjectIdeas.STUDIO_TEMPLATES[w];
                    applyCardScene((String) t[1], (String) t[2], (Integer) t[3]);
                }).setNegativeButton("إلغاء", null).show();
    }
    void showLiveCards() {
        String[] names = new String[OldProjectIdeas.LIVE_CARDS.length];
        for (int i = 0; i < names.length; i++) names[i] = OldProjectIdeas.LIVE_CARDS[i][0];
        new AlertDialog.Builder(this).setTitle("بطاقات البث الجاهزة")
                .setItems(names, (d, w) -> {
                    String[] c = OldProjectIdeas.LIVE_CARDS[w];
                    Object[] mood = OldProjectIdeas.moodForText(c[1] + " " + c[2]);
                    applyCardScene(c[1], c[2], mood != null ? (Integer) mood[1] : NAVY);
                }).setNegativeButton("إلغاء", null).show();
    }
    void applyCardScene(String title, String subtitle, int bg) {
        try {
            scene.put("bg", bg); scene.put("bgImg", "");
            JSONArray r = new JSONArray();
            JSONObject a = region("text", 60, 620, 960, 420, title, 110); a.put("z", 0);
            JSONObject b = region("text", 60, 1120, 960, 300, subtitle, 68); b.put("z", 1);
            r.put(a); r.put(b);
            scene.put("regions", r); selected = 0;
            scene.put("transitionAt", System.currentTimeMillis());
            sceneStartMs = System.currentTimeMillis();
        } catch (Exception e) {}
        syncPanel(); pushScene();
    }
    void showPaperStyles() {
        String[] names = new String[OldProjectIdeas.PAPER_STYLES.length];
        for (int i = 0; i < names.length; i++) names[i] = (String) OldProjectIdeas.PAPER_STYLES[i][0];
        new AlertDialog.Builder(this).setTitle("ورقة الكتابة — تظهر كتابتك كآلة كاتبة")
                .setItems(names, (d, w) -> {
                    Object[] p = OldProjectIdeas.PAPER_STYLES[w];
                    try {
                        scene.put("bg", (Integer) p[1]); scene.put("bgImg", "");
                        JSONObject s = sel();
                        if (s == null || !s.optString("type").equals("text")) {
                            JSONObject r = region("text", 90, 500, 900, 900,
                                    textInput.getText().toString().isEmpty()
                                            ? "اكتب خاطرتك هنا" : textInput.getText().toString(), 76);
                            regions().put(r); selected = regions().length() - 1; s = r;
                        }
                        s.put("color", (Integer) p[2]);
                        s.put("anim", "typewriter");
                        s.put("animAt", System.currentTimeMillis());
                        toast("ورقة: " + p[0]);
                    } catch (Exception e) {}
                    playAssetSound("typewriter.wav", false, true);
                    syncPanel(); pushScene();
                }).setNegativeButton("إلغاء", null).show();
    }
    void showArabicCommand() {
        EditText in = input("مثال: اخف العرض، التالي، ارفع الصوت", "");
        new AlertDialog.Builder(this).setTitle("أمر عربي سريع").setView(in)
                .setPositiveButton("نفّذ", (d, w) -> executeArabicCommand(in.getText().toString()))
                .setNegativeButton("إلغاء", null).show();
    }
    void executeArabicCommand(String raw) {
        String cmd = OldProjectIdeas.parseCommand(raw);
        switch (cmd) {
            case "emergency": if (!scene.optBoolean("emergency")) toggleGate("emergency"); break;
            case "break": if (!scene.optBoolean("break")) toggleGate("break"); break;
            case "resume":
                if (scene.optBoolean("emergency")) toggleGate("emergency");
                if (scene.optBoolean("break")) toggleGate("break");
                break;
            case "mute": musicVolume = 0f; toast("كُتم الصوت"); break;
            case "volume-up": musicVolume = Math.min(1f, musicVolume + 0.25f);
                toast("مستوى الصوت: " + Math.round(musicVolume * 100) + "%"); break;
            case "volume-down": musicVolume = Math.max(0f, musicVolume - 0.25f);
                toast("مستوى الصوت: " + Math.round(musicVolume * 100) + "%"); break;
            case "quiz-next": quizCmd("next"); break;
            case "quiz-reveal": quizCmd("reveal"); break;
            case "restart": pushScene(); toast("أُعيد إرسال المشهد من البداية"); break;
            case "welcome": speakMode("أهلًا وسهلًا بكم في بثّنا الصامت", true, false); break;
            case "thanks": speakMode("شكرًا لدعمكم وتفاعلكم", true, false); break;
            case "farewell": speakMode("إلى اللقاء في بث قادم بإذن الله", true, false); break;
            case "stats": toast("عناصر المشهد: " + regions().length()); break;
            default: toast("لم أفهم الأمر. جرّب: اخف العرض، التالي، ارفع الصوت"); break;
        }
        try { if (music != null) music.setVolume(musicVolume, musicVolume); } catch (Exception e) {}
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
    /**
     * Keeps one QuizEngine alive across commands so its locked/awarded
     * state survives: rebuilding it per command used to reset the lock
     * and let the same question be awarded again. The engine is rebuilt
     * only when the questions themselves change (signature mismatch).
     */
    void syncQuizEngine() {
        try {
            JSONArray qs = quiz().getJSONArray("questions");
            String key = qs.toString();
            if (!key.equals(quizEngineKey) || quizEngine.size() != qs.length()) {
                List<QuizEngine.Question> parsed = new ArrayList<>();
                for (int i=0;i<qs.length();i++){JSONObject c=qs.getJSONObject(i); List<String> o=new ArrayList<>(); JSONArray oa=c.getJSONArray("opts"); for(int j=0;j<oa.length();j++)o.add(oa.optString(j)); parsed.add(new QuizEngine.Question(c.optString("q"),o,c.optInt("correct"),c.optString("hint"),c.optInt("points",10)));}
                // Append-only change (addQuestion): keep the engine and
                // its locked/awarded state, just add the new questions.
                boolean appendOnly = quizEngine.size() <= parsed.size();
                if (appendOnly) {
                    List<QuizEngine.Question> existing = quizEngine.getQuestions();
                    for (int i = 0; i < existing.size() && appendOnly; i++) {
                        QuizEngine.Question a = existing.get(i), b = parsed.get(i);
                        appendOnly = a.getText().equals(b.getText())
                                && a.getOptions().equals(b.getOptions())
                                && a.getCorrectIndex() == b.getCorrectIndex()
                                && a.getHint().equals(b.getHint())
                                && a.getPoints() == b.getPoints();
                    }
                }
                if (appendOnly && quizEngine.size() > 0) {
                    for (int i = quizEngine.size(); i < parsed.size(); i++)
                        quizEngine.addQuestion(parsed.get(i));
                } else {
                    quizEngine = new QuizEngine();
                    for (QuizEngine.Question q : parsed) quizEngine.addQuestion(q);
                    quizEngine.addTeam("فريق ١"); quizEngine.addTeam("فريق ٢");
                }
                quizEngineKey = key;
            }
            int idx = clamp(quiz().optInt("idx"),0,Math.max(0,qs.length()-1));
            if (qs.length() > 0 && quizEngine.getCurrentIndex() != idx)
                quizEngine.goTo(idx);
        } catch(Exception e){}
    }
    void quizCmd(String cmd) {
        syncQuizEngine();
        JSONObject q = quiz();
        try {
            int n = q.getJSONArray("questions").length();
            switch (cmd) {
                case "next": q.put("idx", Math.min(n - 1, q.optInt("idx") + 1)); q.put("revealed", false); q.put("hintShown", false); quizTimerRun = false; syncQuizEngine(); break;
                case "timer": quizTimerSec = q.optInt("timer", 30); quizTimerRun = true; quizDeadline = System.currentTimeMillis() + quizTimerSec * 1000L; break;
                case "hint": q.put("hintShown", true); break;
                case "reveal":
                    q.put("revealed", true); quizTimerRun = false; tone();
                    try { quizEngine.revealAnswer(); } catch (Exception e) {} // locks the question
                    break;
                case "p1": q.put("team1", q.optInt("team1")
                        + quizEngine.awardCurrentQuestionTo("فريق ١")); break;
                case "p2": q.put("team2", q.optInt("team2")
                        + quizEngine.awardCurrentQuestionTo("فريق ٢")); break;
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
        if (mediaGated() || !foreground) {
            ui.post(() -> { if (videoView != null) { try { videoView.pause(); } catch (Exception e) {} videoView.setVisibility(View.GONE); } });
            return;
        }
        if (videoView == null || videoFile == null || !videoFile.exists()) return;
        if (role == Role.RECEIVER && receivingFile) return; // never show a partial file
        if (scene.optJSONObject("video") == null) return;
        ui.post(() -> {
            int w = root.getWidth(), h = root.getHeight();
            float sc = Math.min(w / (float) STAGE_W, h / (float) STAGE_H);
            JSONObject vr=null; JSONArray rr=regions();
            for(int i=0;i<rr.length();i++) if("video".equals(rr.optJSONObject(i).optString("type"))) vr=rr.optJSONObject(i);
            int vx=vr==null?60:vr.optInt("x"), vy=vr==null?520:vr.optInt("y"), vw0=vr==null?960:vr.optInt("w"), vh0=vr==null?760:vr.optInt("h");
            if (safeZones && role == Role.RECEIVER) {
                int[] xy = UiSimplify.clampToSafeZone(vx, vy, vw0, vh0, STAGE_W, STAGE_H);
                vx = xy[0]; vy = xy[1];
            }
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
                    float vol = (v != null && (v.optBoolean("muted") || !soundAllowedNow())) ? 0 : 1;
                    mp.setVolume(vol, vol);
                    if (mediaGated() || !foreground) { videoView.setVisibility(View.GONE); videoView.pause(); return; }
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
            if (mediaGated() || !foreground) { videoView.pause(); videoView.setVisibility(View.GONE); return; }
            videoView.setVisibility(View.VISIBLE);
            if (v.optInt("pos") != lastVideoSeek) { lastVideoSeek = v.optInt("pos"); if (lastVideoSeek > 0) videoView.seekTo(lastVideoSeek); }
            if (v.optBoolean("playing")) videoView.start(); else videoView.pause();
        });
    }
    void speak(String t) { speakMode(t, true, true); }
    void speakMode(String t, boolean display, boolean speakIt) {
        if (t == null || t.trim().isEmpty()) { toast("اكتب نصًا أولًا"); return; }
        String text = expandVars(t); String speech = MoreImprovements.speechPauses(MoreImprovements.numberWords(text)); lastShownText=text; lastShowMs=System.currentTimeMillis();
        if (display) {
            JSONObject s2 = sel();
            if (s2 != null) try { s2.put("text", text); } catch (Exception e) {}
            try { scene.put("speakText", text); } catch (Exception e) {}
            msgLog.add("🖥 " + text); phrasesShown++; logLive("عُرضت عبارة: "+text);
            refresh(); pushScene();
        }
        if (!speakIt) return;
        if (!soundAllowedNow()) { toast(mediaGated() ? "الطوارئ/الاستراحة توقف الصوت" : "المسار د صامت بصري: النص يظهر بلا أي صوت — غيّر مسار الصوت إن أردت نطقًا"); return; }
        speakLocal(speech);
        JSONObject m = msg("speak", speech);
        try { m.put("rate", ttsRate); m.put("pitch", ttsPitch); } catch (Exception e) {}
        sendJson(m);
    }
    void tone() {
        if (!soundAllowedNow()) { toast("لا نغمة في المسار الصامت أو الطوارئ/الاستراحة"); return; }
        toneLocal();
        sendJson(msg("tone", ""));
    }
    void cycleSoundPath(Button b) {
        int i = Arrays.asList(SOUND_PATHS).indexOf(soundPath);
        soundPath = SOUND_PATHS[(i + 1) % SOUND_PATHS.length];
        try { scene.put("soundPath", soundPath); } catch (Exception e) {}
        if (UiSimplify.isSilentPath(soundPath)) { // دخول الصامت يوقف أي صوت جارٍ فورًا
            stopMusic(false); if (tts != null) tts.stop();
            if (toneGen != null) try { toneGen.stopTone(); } catch (Exception e) {}
            sendJson(msg("sound", ""));
        }
        pushScene(); // المستقبل يتبع المسار نفسه فلا يصدر صوتًا في الصامت
        if (b != null) b.setText("مسار الصوت: " + soundPath);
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
        if (!soundAllowedNow()) { visualAlert("🔔 المسار صامت/طوارئ: تنبيه بصري فقط بلا نغمة"); return; }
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
                try { scene.put("soundPath", soundPath); } catch (Exception e) {}
                if (UiSimplify.isSilentPath(soundPath)) { stopMusic(false); if (tts != null) tts.stop(); sendJson(msg("sound", "")); }
                if (role == Role.SENDER) pushScene();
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
        if (!soundAllowedNow()) return; // صامت/طوارئ/استراحة: لا نطق أبدًا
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
        if (!soundAllowedNow()) return; // لا موسيقى/مؤثر في الصامت أو الطوارئ/الاستراحة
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
        if (UiSimplify.isSilentPath(soundPath)) return; // الصامت بلا تنبيه اهتزازي أيضًا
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
            quizEngineKey = qs.toString(); // shuffled engine stays authoritative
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
        String[] modes = UiSimplify.ANIM_MODES;
        String[] labels = UiSimplify.ANIM_LABELS;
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
                    int bw = bmp.getWidth(), bh = bmp.getHeight();
                    if (!BackgroundRemover.fitsLimits(bw, bh)) {
                        // Downscale first: never allocate int[w*h] (or a
                        // full copy) for an image beyond the safe limits.
                        double scale = Math.min(1.0, Math.min(
                                (double) BackgroundRemover.MAX_DIMENSION
                                        / Math.max(bw, bh),
                                Math.sqrt((double) BackgroundRemover.MAX_PIXELS
                                        / ((double) bw * bh))));
                        int nw = Math.max(1, (int) Math.floor(bw * scale));
                        int nh = Math.max(1, (int) Math.floor(bh * scale));
                        bmp = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                    }
                    Bitmap argb = bmp.copy(Bitmap.Config.ARGB_8888, false);
                    int w = argb.getWidth(), h = argb.getHeight();
                    BackgroundRemover.validateDimensions(w, h);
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
        String[] modes = UiSimplify.TRANSITION_MODES;
        int i = Arrays.asList(modes).indexOf(scene.optString("transition", "fade"));
        try {
            scene.put("transition", modes[(i + 1) % modes.length]);
            scene.put("transitionAt", System.currentTimeMillis());
        } catch (Exception e) {}
        toast("انتقال المشهد: " + UiSimplify.TRANSITION_LABELS[(i + 1) % modes.length]);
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
        if (b != null) b.setText("الأداء: " + perfMode);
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

    // ---------- إنهاء جلسة كامل عند تبديل الدور ----------
    /**
     * تبديل الدور/الرجوع ينهي الجلسة فعلًا: مقابس، خادم، منارة، اكتشاف،
     * مجموعة Wi-Fi Direct، قفل بث متعدد، رمز وجلسة ومفتاح، نقل جارٍ،
     * نافذة عائمة ووسائط. لا شيء من الدور السابق يبقى حيًا في الدور الجديد.
     */
    void endSession(String reason) {
        Role old = role; role = Role.NONE;
        cancelSend = true; sendingFile = false; receivingFile = false;
        beaconOn = false; discoveryOn = false; stopReconnect = true;
        connected = false; approved = false; receiverHasScene = false;
        pairingDialogOpen = false; failedPairings = 0; watchdogProbes = 0;
        manualGuard.revokeSessionToken(); qrGuard.revokeSessionToken();
        SecureChannel.clearKeyCache();
        if (secure != null) { try { secure.close(); } catch (Exception e) {} }
        sessionToken = ""; pairingCode = ""; pairingSalt = null; secure = null;
        qrSecret = ""; prevQrSecret = ""; prevQrSid = ""; prevQrSalt = null;
        prevQrExp = 0; prevQrEpoch = 0; wifiGroupName = ""; wifiPassphrase = "";
        qrScanned = false; scannedSid = ""; scannedWifiName = ""; scannedWifiPass = "";
        scannedExp = 0; scannedEpoch = 0;
        sendFileId = ""; sendSentBytes = 0; sendTotalBytes = 0; resumeAckSha = "";
        synchronized (ackLock) { sendAckDigests.clear(); }
        pairingExpiresAt = 0; sessionExpiresAt = 0; sessionWarned = false;
        lastActivityMs = 0; lastProbeMs = 0; lastPongMs = 0;
        pendingSendFile = null; pendingSendName = ""; videoPrepared = false;
        Socket sOld = socket; ServerSocket srvOld = server;
        DatagramSocket bOld = beaconSocket, dOld = discoverySocket;
        socket = null; server = null; in = null; out = null;
        beaconSocket = null; discoverySocket = null;
        try { if (sOld != null) sOld.close(); } catch (Exception e) {}
        try { if (srvOld != null) srvOld.close(); } catch (Exception e) {}
        try { if (bOld != null) bOld.close(); } catch (Exception e) {}
        try { if (dOld != null) dOld.close(); } catch (Exception e) {}
        try { if (recvRaf != null) { recvRaf.close(); recvRaf = null; } } catch (Exception e) {}
        if (wifi != null) { try { wifi.disconnectAndClose(); } catch (Exception e) {} wifi = null; }
        wifiWanted = false;
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception e) {}
        removeOverlay();
        ui.post(() -> {
            if (videoView != null) { try { videoView.pause(); } catch (Exception e) {} videoView.setVisibility(View.GONE); }
            if (role == Role.NONE) stopMusic(false); // لا نوقف موسيقى دور جديد بدأ فورًا
            try { if (ambient != null && ambient.isPlaying()) ambient.pause(); } catch (Exception e) {}
            if (tts != null) tts.stop(); speaking = false;
        });
        if (old != Role.NONE) hideProgress();
    }
    /** Display form of the 8-digit code, grouped; typed without the space. */
    static String groupedCode(String code) {
        return code != null && code.length() == 8
                ? code.substring(0, 4) + " " + code.substring(4) : code;
    }
    /**
     * Fresh pairing offers: 8-digit manual code + high-entropy QR secret,
     * each with its own random salt/session id/epoch/expiry from
     * SessionGuard (never a salt derived from the code). Rotation keeps
     * the previous QR acceptable by session id for the grace window, so
     * an already-scanned QR is not broken; the old manual code dies at
     * once. Wi-Fi Direct credentials are minted once per sender session
     * (a live group keeps its passphrase across code rotation).
     */
    void newPairingOffers(boolean rotate) {
        long now = System.currentTimeMillis();
        String manual = TransferEngine.generatePairingCode();
        String qr = TransferEngine.generateQrSecret();
        if (rotate && manualGuard.currentOffer() != null) {
            prevQrSecret = qrSecret;
            SessionGuard.PairingOffer oldQr = qrGuard.currentOffer();
            if (oldQr != null) {
                prevQrSid = oldQr.sessionId; prevQrSalt = oldQr.salt();
                prevQrExp = oldQr.expiresAtMs; prevQrEpoch = oldQr.epoch;
            }
            manualGuard.rotate(manual, now);
            qrGuard.rotate(qr, now);
        } else {
            prevQrSecret = ""; prevQrSid = ""; prevQrSalt = null;
            prevQrExp = 0; prevQrEpoch = 0;
            manualGuard.newOffer(manual, now);
            qrGuard.newOffer(qr, now);
            wifiPassphrase = TransferEngine.generateQrSecret().substring(0, 16);
            String name = WifiDirect.groupNetworkName(qrGuard.currentOffer().sessionId);
            wifiGroupName = name == null ? "DIRECT-WALIBRA" : name;
        }
        pairingCode = manual; qrSecret = qr;
        pairingSalt = qrGuard.currentOffer().salt();
        pairingExpiresAt = qrGuard.currentOffer().expiresAtMs;
        SecureChannel.clearKeyCache();
    }
    void rotatePairingCode(String why) {
        newPairingOffers(true);
        if (role == Role.SENDER) {
            setStatus(why + " — الرمز الجديد " + groupedCode(pairingCode) + " صالح ١٠ دقائق");
            ui.post(() -> { if (panel != null && role == Role.SENDER) buildPanel(); });
        }
    }

    // ---------- نافذة عائمة حقيقية لجهاز واحد (فوق التطبيقات) ----------
    boolean canOverlay() {
        return Build.VERSION.SDK_INT < 23
                || android.provider.Settings.canDrawOverlays(this);
    }
    /** يطلب إذن العائم بموافقة صريحة؛ الرفض يبقي زر التحكم داخل التطبيق. */
    void requestOverlayOrFallback() {
        if (canOverlay()) { showOverlay(); return; }
        new AlertDialog.Builder(this)
            .setTitle("نافذة تحكم عائمة فوق تيك توك")
            .setMessage("لإظهار أزرار تحكم صغيرة فوق التطبيقات الأخرى يحتاج أندرويد إذن «العرض فوق التطبيقات». "
                    + "إن رفضت يبقى زر «التحكم» داخل WALIBRA كما هو، بلا أي نقص آخر.")
            .setPositiveButton("افتح إعداد الإذن", (d, w) -> {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivityForResult(i, 78);
                } catch (Exception e) { toast("تعذر فتح الإعداد — زر التحكم داخل التطبيق يعمل"); }
            })
            .setNegativeButton("ليس الآن — داخل التطبيق", (d, w) ->
                    toast("يبقى التحكم داخل التطبيق بزر «التحكم»"))
            .show();
    }
    void showOverlay() {
        if (overlayView != null || !canOverlay()) return;
        try {
            overlayWm = (WindowManager) getSystemService(WINDOW_SERVICE);
            LinearLayout box = col(); box.setBackgroundColor(0xE614304F); box.setPadding(dp(10), dp(10), dp(10), dp(10));
            TextView drag = label("⠿ WALIBRA — اسحبني", 15); drag.setTextColor(Color.WHITE);
            box.addView(drag);
            Button ctl = btn("التحكم", v -> {
                boolean show = panelScroll == null || panelScroll.getVisibility() != View.VISIBLE;
                setControlVisible(show);
            });
            ctl.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            box.addView(ctl);
            LinearLayout r = row();
            r.addView(btn("استراحة", v -> toggleGate("break")));
            r.addView(btn("طوارئ", v -> toggleGate("emergency")));
            box.addView(r);
            Button closeOv = btn("إغلاق العائم", v -> removeOverlay());
            closeOv.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            box.addView(closeOv);
            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START; lp.x = 24; lp.y = 240;
            final int[] down = new int[4];
            drag.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    down[0] = lp.x; down[1] = lp.y;
                    down[2] = (int) e.getRawX(); down[3] = (int) e.getRawY();
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    lp.x = down[0] + (int) e.getRawX() - down[2];
                    lp.y = down[1] + (int) e.getRawY() - down[3];
                    try { overlayWm.updateViewLayout(box, lp); } catch (Exception ex) {}
                }
                return true;
            });
            overlayView = box;
            overlayWm.addView(box, lp);
            toast("النافذة العائمة تعمل فوق التطبيقات — اسحبها من عنوانها");
        } catch (Exception e) {
            overlayView = null;
            toast("تعذرت النافذة العائمة على هذا الجهاز — زر التحكم داخل التطبيق يعمل");
        }
    }
    void removeOverlay() {
        if (overlayView != null && overlayWm != null)
            try { overlayWm.removeView(overlayView); } catch (Exception e) {}
        overlayView = null;
    }

    boolean wifiAwareAvailable() {
        try {
            if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) return false;
            WifiAwareManager wm = (WifiAwareManager) getSystemService(WIFI_AWARE_SERVICE);
            return wm != null && wm.isAvailable();
        } catch (Exception e) { return false; }
    }
    void showConnectionCheck() {
        immersive(false);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = col(); l.setPadding(dp(20), dp(24), dp(20), dp(20)); l.setBackgroundColor(UiSimplify.BG);
        l.addView(title("فحص الاتصال قبل البث", 32, UiSimplify.NAVY));
        l.addView(label("١ ثبّت نسخة الفحص نفسها على الجوالين.\n"
            + "٢ صِل الجوالين كالمعتاد: مرسل هنا ومستقبل هناك، ووافق على الربط.\n"
            + "٣ شغّل فيديو على المستقبل إن أردت قياس تجميده.\n"
            + "٤ اضغط «ابدأ الفحص» واتركه ٣٠ ثانية، وأجب عن سؤال النغمة على المستقبل.\n"
            + "٥ اضغط «أنهِ وأظهر التقرير» ثم انسخه وأرسله.", 17));
        connCheck.wifiAwareHere = wifiAwareAvailable() ? 1 : 0;
        l.addView(label("Wi-Fi Aware على هذا الجوال: "
            + (connCheck.wifiAwareHere == 1 ? "متوفر" : "غير متوفر") + " (فحص فعلي الآن، لا وعد باعتماده).", 16));
        if (role == Role.NONE) {
            l.addView(bigBtn("ابدأ كمرسل للفحص", v -> { connCheck.armLink(System.currentTimeMillis()); startSender(); }));
            l.addView(bigBtn("ابدأ كمستقبل للفحص", v -> { connCheck.armLink(System.currentTimeMillis()); startReceiver(); }));
        } else {
            l.addView(bigBtn("ابدأ الفحص الآن", v -> {
                checkRunning = true;
                connCheck.start(System.currentTimeMillis(), connected && approved);
                connCheck.wifiAwareHere = wifiAwareAvailable() ? 1 : 0;
                if (role == Role.SENDER && connected) {
                    sendJson(msg("check_start", ""));
                    connCheck.audioSent++;
                    ui.postDelayed(() -> sendJson(msg("check_tone", "")), 1500);
                    toast("بدأ الفحص — اتركه ٣٠ ثانية");
                } else toast("اربط الجوالين أولًا ثم ابدأ الفحص من المرسل");
            }));
            l.addView(bigBtn("أنهِ وأظهر التقرير", v -> {
                if (role == Role.SENDER && connected) sendJson(msg("check_stop", ""));
                checkRunning = false;
                ui.postDelayed(() -> { if (checkStatus != null)
                    checkStatus.setText(connCheck.report(System.currentTimeMillis())); }, 800);
            }));
            l.addView(bigBtn("انسخ التقرير", v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("walibra-check",
                    connCheck.report(System.currentTimeMillis())));
                toast("نُسخ التقرير — الصقه وأرسله");
            }));
        }
        checkStatus = label(connCheck.report(System.currentTimeMillis()), 16);
        l.addView(checkStatus);
        l.addView(bigBtn("رجوع", v -> {
            checkStatus = null;
            if (role == Role.NONE) showHome(); else buildStageUi(role != Role.RECEIVER);
        }));
        sv.addView(l); setContentView(sv);
    }

    // ---------- roles & networking ----------
    void startSingle() {
        endSession("تبديل دور");
        role = Role.SINGLE; buildStageUi(true);
        setStatus("جهاز واحد — الجدولة تعمل وحدها، والنافذة العائمة للتحكم فوق تيك توك");
        requestOverlayOrFallback();
    }
    void startSender() {
        endSession("تبديل دور");
        role = Role.SENDER;
        failedPairings = 0;
        newPairingOffers(false); // رمز يدوي ٨ أرقام + سر QR، بملح عشوائي لكل عرض
        buildStageUi(true);
        setStatus("١ صِل الجهازين بنفس الشبكة  ٢ على المستقبل امسح QR أو أدخل الرمز " + groupedCode(pairingCode) + " (صالح ١٠ دقائق)  ٣ وافق هنا");
        startBeacon();
        io.execute(() -> {
            try {
                server = new ServerSocket(PORT);
                while (role == Role.SENDER && !destroyed) {
                    Socket s = server.accept();
                    io.execute(() -> handlePeer(s, true));
                }
            } catch (Exception e) { if (role == Role.SENDER && !destroyed) showRetry("تعذر فتح منفذ الاتصال. أغلق التطبيق وافتحه، وتأكد أن نقطة الاتصال تعمل."); }
        });
    }
    /** UDP beacon so the receiver finds this sender alone. V2 payload
        (host+port+session id+expiry) authenticated with the QR offer's
        random salt — the pairing code/secret is never broadcast, and a
        beacon alone never connects or trusts anything. */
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
                    SessionGuard.PairingOffer offer = qrGuard.currentOffer();
                    if (TransferEngine.isValidIpv4(ip) && offer != null
                            && !offer.isExpired(System.currentTimeMillis())) {
                        byte[] data = TransferEngine.beaconPayloadAuthenticated(
                                ip, PORT, offer.sessionId,
                                System.currentTimeMillis(), offer.salt())
                                .getBytes(StandardCharsets.UTF_8);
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
    /**
     * Listen for a sender beacon until the deadline; returns its host or
     * null. Discovery hint only: this never connects by itself — the
     * user still enters/scans the code and presses connect, and the
     * sender still approves. With a scanned QR the beacon must carry
     * the QR's session id and pass its salt-keyed MAC.
     */
    String listenBeaconOnce(int timeoutMs) {
        DatagramSocket ds = null;
        try {
            acquireMulticastLock();
            ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.bind(new InetSocketAddress(TransferEngine.DISCOVERY_PORT));
            long deadline = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[512]; // v2 authenticated beacon buffer
            while (true) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) return null;
                ds.setSoTimeout((int) Math.max(1, left));
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                ds.receive(pkt);
                String text = new String(pkt.getData(), 0, pkt.getLength(),
                        StandardCharsets.UTF_8);
                long now = System.currentTimeMillis();
                TransferEngine.Beacon beacon;
                if (qrScanned && pairingSalt != null) {
                    beacon = TransferEngine.parseBeaconAuthenticated(
                            text, pairingSalt, now);
                    if (beacon == null || !beacon.sessionId.equals(scannedSid)) {
                        continue; // not the sender whose QR we scanned
                    }
                } else {
                    beacon = TransferEngine.parseBeaconV2(text, now);
                    if (beacon == null) continue;
                    if (qrScanned && !beacon.sessionId.equals(scannedSid)) continue;
                }
                // Prefer the packet source: it is the sender as this
                // network sees it, even if it picked a wrong interface.
                String src = pkt.getAddress() == null ? null
                        : pkt.getAddress().getHostAddress();
                return TransferEngine.isValidIpv4(src) ? src : beacon.host;
            }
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
        endSession("تبديل دور");
        role = Role.RECEIVER; receiverHasScene = false; immersive(true);
        ScrollView sv = new ScrollView(this);
        LinearLayout l = col(); l.setPadding(dp(20), dp(24), dp(20), dp(20)); l.setBackgroundColor(uiBg());
        l.addView(title("المستقبل", 36, UiSimplify.NAVY));
        l.addView(label(UiSimplify.stepsFor("receiver"), 17));
        discoverStatus = label("نبحث عن المرسل تلقائيًا…", 17);
        l.addView(discoverStatus);
        codeInput = input("رمز الاقتران — ٨ أرقام من شاشة المرسل", "");
        codeInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        codeInput.setTextDirection(View.TEXT_DIRECTION_LTR); codeInput.setGravity(Gravity.CENTER);
        l.addView(codeInput);
        ipInput = input("عنوان المرسل (يُملأ وحده — يدوي عند الحاجة فقط)",
                getPreferences(MODE_PRIVATE).getString("lastIp", ""));
        ipInput.setTextDirection(View.TEXT_DIRECTION_LTR); ipInput.setGravity(Gravity.CENTER);
        l.addView(ipInput);
        l.addView(bigBtn("اتصل بالمرسل", v -> connectReceiver()));
        l.addView(label("الربط خطوة خطوة: ١ افتح «جهاز مرسل» على الجوال الآخر ٢ صِل الجوالين بنقطة اتصال واحدة أو الواي فاي نفسه ٣ أدخل الرمز الظاهر هناك ٤ وافق على المرسل. عند الانقطاع يعيد هذا الجوال الربط وحده.", 16));
        l.addView(bigBtn("حل مشكلة الاتصال — السبب والحل والبدائل", v -> showConnectionDoctor()));
        l.addView(bigBtn("رجوع", v -> showHome()));
        addAdvancedTo(l, "receiver", () -> {
            panel.addView(bigBtn("ابحث عن المرسل تلقائيًا من جديد", v -> searchSenderUi(true)));
            panel.addView(bigBtn("امسح QR من المرسل (بديل سريع)", v -> scanQr()));
            panel.addView(bigBtn("Wi-Fi Direct: ابحث عن المرسل", v -> wifiDirectReceiver()));
            panel.addView(bigBtn("قطع Wi-Fi Direct", v -> wifiDirectOff()));
        });
        sv.addView(l); setContentView(sv);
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
    /**
     * الكاميرا تُطلب هنا فقط عند مسح QR، وبأقل صلاحية: تفويض تطبيق كاميرا
     * النظام (ACTION_IMAGE_CAPTURE) لا يحتاج صلاحية CAMERA أصلًا، لذا
     * أُزيلت من المانيفست والطلبات الأولية نهائيًا.
     */
    void scanQr() {
        Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
        try { startActivityForResult(i, 99); }
        catch (Exception e) { toast("لا كاميرا متاحة، أدخل الرمز يدويًا"); }
    }
    void connectReceiver() {
        String code = codeInput == null ? pairingCode
                : codeInput.getText().toString().trim().replace(" ", "");
        String ip = ipInput == null ? receiverIp : ipInput.getText().toString().trim();
        boolean usingQr = qrScanned && code.equals(pairingCode)
                && TransferEngine.isStrongCode(code) && !TransferEngine.isValidCode(code);
        if (usingQr) {
            // Stale QR is rejected here, before any connection attempt.
            if (scannedExp <= 0 || (sessionToken.isEmpty()
                    && System.currentTimeMillis()
                    > scannedExp + TransferEngine.CLOCK_SKEW_MS)) {
                toast(TransferEngine.friendlyError("expired"));
                qrScanned = false; scannedSid = ""; pairingSalt = null;
                return;
            }
        } else {
            if (!TransferEngine.isValidCode(code)) { toast(TransferEngine.friendlyError("badcode")); return; }
            qrScanned = false; scannedSid = ""; pairingSalt = null; // manual entry
        }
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
                            String host = discoverSender(attempt >= 2);
                            if (host == null) throw new NoRouteToHostException("not found");
                            receiverIp = host;
                            getPreferences(MODE_PRIVATE).edit().putString("lastIp", host).apply();
                        }
                        setStatus(attempt == 0 ? "جارٍ الاتصال بالمرسل…"
                                : "محاولة " + (attempt + 1) + " — جارٍ الاتصال بالمرسل…");
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(receiverIp, PORT),
                                (int) TransferEngine.CONNECT_TIMEOUT_MS);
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
                        logLive("انقطع الربط: "+kind+" محاولة "+attempt);
                        showRetry("سبب الانقطاع وحله: " + TransferEngine.friendlyError(kind)
                                + " (محاولة " + attempt + "، إعادة ربط تلقائية بعد لحظات، وبحث أوسع عن المرسل كل ٣ محاولات)");
                        try { Thread.sleep(TransferEngine.backoffMs(attempt - 1)); }
                        catch (InterruptedException x) { return; }
                    }
                }
            } finally { reconnectLoopOn = false; }
        });
    }
    /**
     * One peer connection. Handshake (both roles):
     * 1) receiver -> sender plaintext hs1 {nonce, sid?} — never the code;
     * 2) sender -> receiver plaintext hs2 {nonce, sid, exp, epoch, salt}
     *    for the manual offer, or the QR offer named by sid (previous
     *    offer inside its rotation grace included);
     * 3) both derive SecureChannel with the hash of both fresh nonces as
     *    session context; receiver proves the code/QR secret only by
     *    sealing hello (no code in it), sender approves (or a live
     *    SessionGuard token skips the dialog). Wrong code = sealed hello
     *    fails to open = failed attempt recorded, plaintext reject.
     */
    void handlePeer(Socket s, boolean isSender) {
        DataInputStream pin = null; DataOutputStream pout = null;
        boolean authed = false;
        SecureChannel channel = null;
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout((int) TransferEngine.FRAME_READ_TIMEOUT_MS);
            pin = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            pout = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            if (!isSender) {
                socket = s; in = pin; out = pout;
                String nonceR = FrameCodec.newNonceHex();
                JSONObject hs1 = msg("hs1", "");
                hs1.put("nonce", nonceR);
                hs1.put("sid", qrScanned ? scannedSid : "");
                synchronized (writeLock) { FrameCodec.writeFrame(pout, hs1.toString()); }
                String hs2Text = FrameCodec.readFrame(pin, 4096);
                if (hs2Text == null) throw new IOException("handshake closed");
                JSONObject hs2 = new JSONObject(hs2Text);
                if (hs2.optString("type").equals("reject")) { handleReject(hs2); return; }
                if (!hs2.optString("type").equals("hs2")) throw new IOException("bad handshake");
                String nonceS = hs2.optString("nonce"), sid = hs2.optString("sid");
                long exp = hs2.optLong("exp", 0);
                byte[] salt = b64UrlDecode(hs2.optString("salt"));
                long now = System.currentTimeMillis();
                if (!isNonceHex(nonceS) || sid.isEmpty() || salt == null
                        || salt.length < SecureChannel.SALT_BYTES
                        || (sessionToken.isEmpty()
                            && exp + TransferEngine.CLOCK_SKEW_MS < now)) {
                    stopReconnect = true;
                    showRetry(TransferEngine.friendlyError("expired"));
                    return;
                }
                if (qrScanned && (!sid.equals(scannedSid) || exp != scannedExp
                        || pairingSalt == null || !Arrays.equals(salt, pairingSalt))) {
                    // Not the offer we scanned (rotated past grace / wrong sender).
                    stopReconnect = true;
                    showRetry(TransferEngine.friendlyError("expired"));
                    return;
                }
                pairingSalt = salt;
                channel = SecureChannel.responder(pairingCode.toCharArray(), salt,
                        handshakeContext(nonceR, nonceS));
                secure = channel;
                JSONObject hello = msg("hello", ""); // no code/secret in hello
                hello.put("nonce", nonceR); hello.put("sid", sid);
                hello.put("token", sessionToken);
                synchronized (writeLock) { channel.writeSealedFrame(pout, hello.toString()); }
                s.setSoTimeout(130000); // approval dialog on the sender may take a while
                setStatus("رقم التحقق: "
                        + FrameCodec.verificationNumber(pairingCode, nonceS, nonceR)
                        + " — وافق على المرسل");
            } else {
                String hs1Text = FrameCodec.readFrame(pin, 4096);
                if (hs1Text == null) return; // discovery probe / clean EOF
                JSONObject hs1 = new JSONObject(hs1Text);
                if (!hs1.optString("type").equals("hs1")) return;
                String nonceR = hs1.optString("nonce"), sid = hs1.optString("sid");
                if (!isNonceHex(nonceR)) return;
                long now = System.currentTimeMillis();
                if (connected && socket != null && socket != s && !socket.isClosed()) {
                    sendPlainReject(pout, "busy", "متصل بمستقبل آخر الآن");
                    return;
                }
                boolean qrMode = !sid.isEmpty();
                SessionGuard guard = qrMode ? qrGuard : manualGuard;
                if (guard.isLockedOut(now)) {
                    sendPlainReject(pout, "locked",
                            "محاولات كثيرة خاطئة — انتظر قليلًا ثم حاول من جديد");
                    return;
                }
                SessionGuard.PairingOffer offer;
                String secret;
                // Expired offer + live session: handshake may proceed, but
                // only a valid session token inside the sealed hello is
                // accepted (no approval dialog for a stale code/QR).
                boolean tokenOnly = false;
                if (qrMode) {
                    offer = qrGuard.offerForQr(sid, qrSecret, now);
                    if (offer == null && !prevQrSecret.isEmpty()) {
                        offer = qrGuard.offerForQr(sid, prevQrSecret, now);
                    }
                    if (offer == null && manualGuard.hasLiveSession(now)) {
                        SessionGuard.PairingOffer cur = qrGuard.currentOffer();
                        if (cur != null && cur.sessionId.equals(sid)) {
                            offer = cur; tokenOnly = true;
                        } else if (sid.equals(prevQrSid) && prevQrSalt != null) {
                            offer = new SessionGuard.PairingOffer(prevQrEpoch,
                                    prevQrSid, prevQrSecret, prevQrSalt, 0, prevQrExp);
                            tokenOnly = true;
                        }
                    }
                    if (offer == null) {
                        boolean locked = qrGuard.recordFailedAttempt(now);
                        failedPairings = qrGuard.failedAttempts();
                        sendPlainReject(pout, "expired",
                                TransferEngine.friendlyError("expired"));
                        if (locked) rotatePairingCode("تغيّر رمز الاقتران بعد محاولات خاطئة");
                        return;
                    }
                    secret = offer.code();
                } else {
                    offer = manualGuard.currentOffer();
                    if (offer == null) {
                        sendPlainReject(pout, "expired",
                                TransferEngine.friendlyError("expired"));
                        rotatePairingCode("انتهت صلاحية رمز الاقتران وQR");
                        return;
                    }
                    secret = offer.code();
                    if (offer.isExpired(now)
                            || !manualGuard.acceptsManualCode(secret, now)) {
                        if (!manualGuard.hasLiveSession(now)) {
                            sendPlainReject(pout, "expired",
                                    TransferEngine.friendlyError("expired"));
                            rotatePairingCode("انتهت صلاحية رمز الاقتران وQR");
                            return;
                        }
                        tokenOnly = true;
                    }
                }
                String nonceS = FrameCodec.newNonceHex();
                JSONObject hs2 = msg("hs2", "");
                hs2.put("nonce", nonceS); hs2.put("sid", offer.sessionId);
                hs2.put("exp", offer.expiresAtMs); hs2.put("epoch", offer.epoch);
                hs2.put("salt", b64Url(offer.salt()));
                hs2.put("mode", qrMode ? "qr" : "manual");
                synchronized (writeLock) { FrameCodec.writeFrame(pout, hs2.toString()); }
                channel = SecureChannel.initiator(secret.toCharArray(), offer.salt(),
                        handshakeContext(nonceR, nonceS));
                String helloText;
                try {
                    helloText = channel.readSealedFrame(pin);
                } catch (Exception e) {
                    // Sealed hello did not open: wrong code/secret.
                    boolean locked = guard.recordFailedAttempt(System.currentTimeMillis());
                    failedPairings = guard.failedAttempts();
                    sendPlainReject(pout, "badcode",
                            TransferEngine.friendlyError("rejected"));
                    if (locked) rotatePairingCode("تغيّر رمز الاقتران بعد محاولات خاطئة");
                    return;
                }
                if (helloText == null) return;
                JSONObject hello = new JSONObject(helloText);
                if (!hello.optString("type").equals("hello")
                        || !nonceR.equals(hello.optString("nonce"))) {
                    guard.recordFailedAttempt(System.currentTimeMillis());
                    sendPlainReject(pout, "badcode",
                            TransferEngine.friendlyError("rejected"));
                    return;
                }
                String tok = hello.optString("token");
                boolean known = manualGuard.validateSessionToken(
                        tok, System.currentTimeMillis());
                if (tokenOnly && !known) {
                    guard.recordFailedAttempt(System.currentTimeMillis());
                    sendPlainReject(pout, "expired",
                            TransferEngine.friendlyError("expired"));
                    return;
                }
                if (known) {
                    guard.recordSuccess(); failedPairings = 0;
                    authed = true; socket = s; in = pin; out = pout; secure = channel;
                    s.setSoTimeout(0);
                    approvePeer(channel, pout);
                } else {
                    if (pairingDialogOpen) {
                        sendSealedReject(pout, channel, "busy", "طلب آخر قيد المراجعة");
                        return;
                    }
                    pairingDialogOpen = true;
                    String verify = FrameCodec.verificationNumber(secret, nonceS, nonceR);
                    DataOutputStream fpout = pout;
                    DataInputStream fpin = pin;
                    SecureChannel fchannel = channel;
                    SessionGuard fguard = guard;
                    ui.post(() -> new AlertDialog.Builder(this).setTitle("طلب اقتران مستقبل")
                        .setMessage("رقم التحقق على الشاشتين: " + verify + "\nوافق فقط إن تطابق الرقم على جهازك الثاني.")
                        .setPositiveButton("موافق، صِله", (d, w) -> {
                            pairingDialogOpen = false;
                            if (role != Role.SENDER || destroyed) { try { s.close(); } catch (Exception e) {} return; }
                            socket = s; in = fpin; out = fpout; secure = fchannel;
                            try { s.setSoTimeout(0); } catch (Exception e) {}
                            fguard.recordSuccess(); failedPairings = 0;
                            approvePeer(fchannel, fpout);
                        })
                        .setNegativeButton("رفض", (d, w) -> {
                            pairingDialogOpen = false;
                            sendSealedReject(fpout, fchannel, "rejected", "رُفض");
                            try { s.close(); } catch (Exception e) {}
                        })
                        .setOnCancelListener(d -> { pairingDialogOpen = false; try { s.close(); } catch (Exception e) {} })
                        .show());
                    long dialogDeadline = System.currentTimeMillis() + 120000;
                    while (pairingDialogOpen && !s.isClosed()
                            && System.currentTimeMillis() < dialogDeadline) Thread.sleep(200);
                    if (pairingDialogOpen) { pairingDialogOpen = false; try { s.close(); } catch (Exception e) {} }
                    if (s.isClosed() || out != pout) return;
                    authed = true;
                }
            }
            byte[] raw;
            while ((raw = readRawFrame(pin, FrameCodec.MAX_FRAME_BYTES)) != null) {
                if (raw.length > 0 && raw[0] == '{') {
                    // Plaintext after hs2 is only a pre-auth reject.
                    JSONObject pm = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    if (!authed && pm.optString("type").equals("reject")) handleReject(pm);
                    break;
                }
                String frame;
                try { frame = channel.decryptText(raw); }
                catch (Exception e) { break; } // tampered/replayed: drop link
                JSONObject m = new JSONObject(frame);
                String type = m.optString("type");
                if (!isSender && !authed) {
                    if (type.equals("approved")) {
                        String tok = m.optString("token");
                        if (!tok.equals(sessionToken)) sceneVersion = 0; // new sender session
                        sessionToken = tok; connected = true; approved = true; authed = true;
                        connCheck.onConnected(System.currentTimeMillis());
                        sessionExpiresAt = m.optLong("sessionExpiresAt", 0); sessionWarned = false;
                        s.setSoTimeout(0);
                        touchActivity();
                        hideProgress(); setStatus("متصل ✓ بانتظار المشهد المعتمد");
                    } else if (type.equals("reject")) {
                        handleReject(m); break;
                    }
                    continue; // ignore everything else before approval
                }
                if (!authed) break;
                // Authenticated: enforce direction of each message type.
                touchActivity(); // أي حركة واردة تُصفّر مراقب الخمول
                if (isSender) {
                    if (type.equals("ping")) {
                        JSONObject pong = msg("pong", "");
                        try { pong.put("t", m.optLong("t", 0)); } catch (Exception e) {}
                        sendJsonTo(pout, channel, pong);
                    } else if (type.equals("pong")) {
                        connected = true;
                        long t0 = m.optLong("t", 0);
                        if (t0 > 0) { long rtt=System.currentTimeMillis()-t0; lastRtt = rtt + "ms";
                            rttSamples.add(String.valueOf(rtt)); if(rttSamples.size()>30)rttSamples.remove(0);
                            if (checkRunning) connCheck.onRtt(rtt); }
                    } else if (type.equals("scene_ack")) {
                        lastAckedSceneVersion = Math.max(lastAckedSceneVersion, m.optLong("version"));
                        connected = true;
                        setStatus("وصل المشهد " + lastAckedSceneVersion + " للمستقبل ✓");
                    } else if (type.equals("status")) {
                        receiverStatus = m.optString("body");
                    } else if (type.equals("file_resume") || type.equals("file_ack")) {
                        long now = System.currentTimeMillis();
                        TransferEngine.Ack ack =
                                TransferEngine.Ack.decode(m.optString("ack"));
                        boolean valid = false, progressed = false;
                        synchronized (ackLock) {
                            if (ack != null && type.equals("file_resume")) {
                                valid = ack.fileId.equals(sendFileId)
                                        && ack.offset >= 0 && ack.offset <= sendTotalBytes;
                                if (valid) {
                                    resumeOffset = ack.offset;
                                    resumeAckSha = ack.sha256Hex;
                                }
                            } else if (ack != null) {
                                String expected = sendAckDigests.get(ack.offset);
                                valid = expected != null && ack.isValidFor(
                                        sendFileId, sendSentBytes, ackedBytes, expected);
                                if (valid && ack.offset > ackedBytes) {
                                    if (lastAckMs > 0 && now > lastAckMs
                                            && ack.offset > lastAckBytes) {
                                        long inst = (ack.offset - lastAckBytes) * 1000
                                                / (now - lastAckMs);
                                        linkBps = linkBps <= 0 ? inst : (linkBps * 2 + inst) / 3;
                                    }
                                    ackedBytes = ack.offset;
                                    lastAckBytes = ack.offset; lastAckMs = now;
                                    progressed = true;
                                }
                            }
                            ackLock.notifyAll();
                        }
                        if (valid) {
                            connected = true;
                            if (progressed) lastAckProgressMs = now;
                            if (pendingSendFile != null && sendingFile)
                                showProgress("يرسل الفيديو…", ackedBytes, pendingSendFile.length(), false);
                        }
                        // Invalid ack: window stays shut, progress unmoved.
                    } else if (type.equals("check_audio_ack")) {
                        connCheck.audioAcked++;
                    } else if (type.equals("check_audio_heard")) {
                        connCheck.audioHeard = "yes".equals(m.optString("body")) ? 1 : 0;
                    } else if (type.equals("check_peer")) {
                        connCheck.wifiAwarePeer = m.optInt("aware", -1);
                        connCheck.peerVideoSamples = m.optInt("vsamples", -1);
                        connCheck.peerFreezeEvents = m.optInt("vfreeze", -1);
                        connCheck.peerFreezeTotalMs = m.optLong("vfreezems", -1);
                    } else if (type.equals("file_ready")) {
                        connected = true; lastAckProgressMs = System.currentTimeMillis();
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
                        if (ver <= sceneVersion && sceneVersion != 0) {
                            JSONObject ack = msg("scene_ack",""); ack.put("version", sceneVersion); sendJson(ack);
                            break;
                        }
                        JSONObject incoming = sanitizeScene(new JSONObject(m.optString("body")));
                        if (incoming == null) break;
                        sceneVersion = ver; scene = incoming;
                        long epoch = m.optLong("epoch", 0);
                        if (epoch > 0) sceneStartMs = epoch;
                        connected = true; receiverHasScene = true;
                        safeZones = incoming.optBoolean("safeZones", false);
                        String sp = incoming.optString("soundPath", "");
                        if (!sp.isEmpty()) soundPath = sp; // الصامت على المرسل = صامت هنا
                        ui.post(() -> { immersive(true); if (root != null) root.setBackgroundColor(Color.BLACK);
                            if (incoming.optBoolean("lockRotation")) setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                            if (incoming.optBoolean("hideControl") && status != null) status.setVisibility(View.GONE); });
                        applyMediaGate(); refresh(); applyVideo();
                        JSONObject ack = msg("scene_ack",""); ack.put("version", ver); sendJson(ack);
                        setStatus("يعرض المشهد المعتمد رقم " + ver);
                        break;
                    }
                    case "ping": {
                        JSONObject pong = msg("pong", "");
                        try { pong.put("t", m.optLong("t", 0)); } catch (Exception e) {}
                        sendJson(pong); break;
                    }
                    case "pong": break; // رد سؤال المراقب: الحركة سُجّلت أعلاه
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
                    case "check_start": {
                        checkRunning = true;
                        connCheck.start(System.currentTimeMillis(), true);
                        connCheck.wifiAwareHere = wifiAwareAvailable() ? 1 : 0;
                        JSONObject cp = msg("check_peer", "");
                        try { cp.put("aware", connCheck.wifiAwareHere); } catch (Exception e) {}
                        sendJson(cp);
                        ui.post(() -> toast("بدأ فحص الاتصال على هذا المستقبل"));
                        break;
                    }
                    case "check_tone": {
                        ui.post(() -> {
                            playTestTone(); visualAlert("🔔 نغمة فحص الاتصال");
                            new AlertDialog.Builder(this).setTitle("فحص الصوت")
                                .setMessage("هل سمعت نغمة الفحص على هذا الجوال؟")
                                .setPositiveButton("نعم، سمعتها", (d, w) -> sendJson(msg("check_audio_heard", "yes")))
                                .setNegativeButton("لا، لم أسمعها", (d, w) -> sendJson(msg("check_audio_heard", "no")))
                                .show();
                        });
                        sendJson(msg("check_audio_ack", ""));
                        break;
                    }
                    case "check_stop": {
                        checkRunning = false;
                        JSONObject cp2 = msg("check_peer", "");
                        try { cp2.put("aware", connCheck.wifiAwareHere);
                              cp2.put("vsamples", connCheck.videoSamples);
                              cp2.put("vfreeze", connCheck.freezeEvents);
                              cp2.put("vfreezems", connCheck.freezeTotalMs); } catch (Exception e) {}
                        sendJson(cp2);
                        break;
                    }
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
                        recvSha256 = m.optString("sha256", "").toLowerCase(Locale.US);
                        recvLegacy = recvTotal <= 0;
                        if (!recvLegacy && (recvSha256.length() != 64
                                || !recvFileId.equals(TransferEngine.fileIdV2(
                                        name, recvTotal, recvSha256)))) {
                            showRetry(TransferEngine.friendlyError("hash"));
                            break; // begin not bound to a content hash: refuse
                        }
                        File part = new File(getCacheDir(), "walibra_media" + ext + ".part");
                        long have = 0;
                        // Resume only the exact same file version (hash-bound id).
                        String savedId = getPreferences(MODE_PRIVATE).getString("recvFileId", "");
                        long savedTotal = getPreferences(MODE_PRIVATE).getLong("recvTotal", 0);
                        if (!m.optBoolean("restart") && !recvLegacy
                                && recvFileId.equals(savedId) && recvTotal == savedTotal && part.exists())
                            have = Math.min(part.length(), recvTotal);
                        else {
                            try (FileOutputStream fos = new FileOutputStream(part)) { /* truncate */ }
                            getPreferences(MODE_PRIVATE).edit()
                                    .putString("recvFileId", recvFileId).putLong("recvTotal", recvTotal).apply();
                        }
                        videoFile = part;
                        // Seed the prefix digest with the resumed bytes so
                        // ack digests cover the whole prefix, not this run.
                        TransferEngine.DigestTracker prefix = new TransferEngine.DigestTracker();
                        if (have > 0) {
                            try { prefix = hashPrefix(part, have); }
                            catch (Exception e) { have = 0; prefix = new TransferEngine.DigestTracker(); }
                        }
                        recvTracker = new TransferEngine.VerifiedResumeTracker(
                                recvLegacy ? TransferEngine.MAX_FILE_BYTES : recvTotal,
                                have, prefix);
                        receivedFileBytes = have; receivingFile = true;
                        recvStall = new TransferEngine.StallDetector(
                                TransferEngine.RECEIVE_STALL_TIMEOUT_MS);
                        recvStall.start(have, System.currentTimeMillis());
                        lastChunkMs = System.currentTimeMillis();
                        videoPrepared = false; videoStage = TransferEngine.Stage.RECEIVING;
                        ui.post(() -> { if (videoView != null) videoView.setVisibility(View.GONE); });
                        try {
                            if (recvRaf != null) recvRaf.close();
                            recvRaf = new RandomAccessFile(part, "rw");
                            recvRaf.seek(have);
                        } catch (Exception e) { receivingFile = false; break; }
                        sendFileAck("file_resume");
                        if (have > 0 && recvTotal > 0) {
                            setStatus("نكمل استقبال الفيديو من " + TransferEngine.percent(have, recvTotal)
                                    + "% — لا نبدأ من الصفر");
                            showProgress("يستقبل الفيديو…", have, recvTotal, false);
                        } else setStatus("يستقبل الفيديو…");
                        break;
                    }
                    case "file_chunk": {
                        if (!receivingFile || videoFile == null || recvRaf == null
                                || recvTracker == null) break;
                        byte[] data;
                        try { data = Base64.decode(m.optString("body"), Base64.DEFAULT); }
                        catch (Exception e) { break; }
                        long offset = m.optLong("offset", receivedFileBytes);
                        // Chunk is verified against its SHA-256 before it
                        // can enter the .part file or be acknowledged.
                        int write = recvTracker.acceptVerified(
                                offset, data, m.optString("sha256", ""));
                        if (write < 0) {
                            sendFileAck("file_ack"); // re-ack current offset
                            showRetry(TransferEngine.friendlyError("hash"));
                            break;
                        }
                        if (write > 0) {
                            try {
                                recvRaf.seek(recvTracker.contiguous() - write);
                                recvRaf.write(data, data.length - write, write);
                            } catch (Exception e) { break; }
                            receivedFileBytes = recvTracker.contiguous();
                            if (recvStall != null) recvStall.onProgress(
                                    receivedFileBytes, System.currentTimeMillis());
                        }
                        connected = true; lastChunkMs = System.currentTimeMillis(); // transfer = activity
                        if (receivedFileBytes > TransferEngine.MAX_FILE_BYTES) {
                            receivingFile = false; showRetry(MoreImprovements.fileSizeAdvice(121L*1024*1024,120L*1024*1024)); break;
                        }
                        long now = System.currentTimeMillis();
                        boolean gap = write == 0 && offset > recvTracker.contiguous();
                        if (gap || now - lastAckSentMs >= 300 || recvTracker.isComplete()) {
                            lastAckSentMs = now;
                            sendFileAck("file_ack");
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
                        String doneSha = m.optString("sha256", "").toLowerCase(Locale.US);
                        boolean hashOk = recvLegacy || (doneSha.length() == 64
                                && doneSha.equals(recvSha256)
                                && recvTracker != null
                                && TransferEngine.constantTimeEqualsHex(
                                        recvTracker.prefixSha256Hex(), doneSha));
                        if (!recvLegacy && (recvTracker == null || !recvTracker.isComplete()
                                || part == null || part.length() != recvTotal || !hashOk)) {
                            if (!hashOk && recvTracker != null && recvTracker.isComplete()) {
                                // Whole-file hash mismatch: the .part cannot
                                // be trusted or resumed; start clean on retry.
                                if (part != null) part.delete();
                                getPreferences(MODE_PRIVATE).edit()
                                        .remove("recvFileId").remove("recvTotal").apply();
                                showRetry(TransferEngine.friendlyError("hash"));
                            } else {
                                // Keep the .part: next send resumes from here.
                                long have = recvTracker == null ? 0 : recvTracker.contiguous();
                                showRetry("وصل الفيديو ناقصًا (" + TransferEngine.percent(have, recvTotal)
                                        + "%) — اضغط «إعادة إرسال» على المرسل وسنكمل من هنا.");
                            }
                            sendFileAck("file_resume");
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
            if (channel != null) {
                if (secure == channel) secure = null;
                try { channel.close(); } catch (Exception e) {}
            }
            if (socket == s) { connected = false; approved = false; }
            if (role == Role.RECEIVER && socket == s) {
                // Persist the partial video so the next send resumes.
                if (receivingFile && recvRaf != null) {
                    try { recvRaf.getFD().sync(); recvRaf.close(); } catch (Exception e) {}
                    recvRaf = null; receivingFile = false;
                    videoStage = TransferEngine.Stage.EMPTY;
                }
                try { scene.put("break", true); } catch (Exception e) {}
                applyMediaGate(); refresh(); setStatus("استراحة آمنة — انقطع الاتصال، إعادة اتصال تلقائية وما وصل من الفيديو محفوظ للاستئناف");
            } else if (role == Role.SENDER && socket == s) { setStatus("انقطع المستقبل — بانتظار عودته"); vibrate(300); }
            try { s.close(); } catch (Exception e) {}
        }
    }
    /** Receiver-side reject handling: only fixable-by-user reasons stop retries. */
    void handleReject(JSONObject m) {
        String reason = m.optString("reason");
        String body = m.optString("body");
        if (reason.equals("badcode") || reason.equals("rejected")
                || reason.equals("expired")) {
            stopReconnect = true;
            showRetry((body.isEmpty() ? TransferEngine.friendlyError("rejected") : body)
                    + " اضغط «حاول من جديد» لتصحيح الرمز أو مسح QR جديد.");
        } else {
            // busy / locked: transient, the reconnect loop retries alone.
            showRetry(body.isEmpty() ? TransferEngine.friendlyError("rejected") : body);
        }
    }
    JSONObject rejectMsg(String reason, String body) {
        JSONObject m = msg("reject", body);
        try { m.put("reason", reason); } catch (Exception e) {}
        return m;
    }
    void sendSealedReject(DataOutputStream target, SecureChannel sc,
                          String reason, String body) {
        try {
            synchronized (writeLock) {
                sc.writeSealedFrame(target, rejectMsg(reason, body).toString());
            }
        } catch (Exception e) {}
    }
    void sendPlainReject(DataOutputStream target, String reason, String body) {
        try {
            synchronized (writeLock) {
                FrameCodec.writeFrame(target, rejectMsg(reason, body).toString());
            }
        } catch (Exception e) {}
    }
    static boolean isNonceHex(String nonce) {
        if (nonce == null || nonce.length() != 32) return false;
        for (int i = 0; i < nonce.length(); i++) {
            char c = nonce.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }
    /** Session context: SHA-256 hash of both fresh handshake nonces. */
    static byte[] handshakeContext(String responderNonce, String initiatorNonce) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(
                    (responderNonce + ":" + initiatorNonce)
                            .getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    static String b64Url(byte[] data) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
    static byte[] b64UrlDecode(String text) {
        try { return java.util.Base64.getUrlDecoder().decode(text); }
        catch (Exception e) { return null; }
    }
    /** Raw length-prefixed frame bytes, or null only on clean EOF. */
    static byte[] readRawFrame(DataInputStream in, int maxBytes) throws IOException {
        int first = in.read();
        if (first < 0) return null;
        byte[] header = new byte[4];
        header[0] = (byte) first;
        in.readFully(header, 1, 3);
        int len = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16)
                | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (len <= 0 || len > maxBytes) throw new IOException("invalid frame length: " + len);
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return bytes;
    }
    /** file_ack/file_resume carrying Ack.encode() (id|offset|prefix-sha256). */
    void sendFileAck(String type) {
        JSONObject ack = msg(type, "");
        try {
            ack.put("id", recvFileId);
            ack.put("offset", recvTracker == null ? receivedFileBytes
                    : recvTracker.contiguous());
            if (recvTracker != null) ack.put("ack", recvTracker.ack(recvFileId).encode());
        } catch (Exception e) {}
        sendJson(ack);
    }
    /** DigestTracker seeded with the first {@code bytes} of a file. */
    static TransferEngine.DigestTracker hashPrefix(File f, long bytes) throws IOException {
        TransferEngine.DigestTracker tracker = new TransferEngine.DigestTracker();
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            byte[] buf = new byte[65536];
            long left = bytes;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) break;
                tracker.update(buf, 0, n);
                left -= n;
            }
        }
        return tracker;
    }
    /** Validate/clamp a scene from the peer or clipboard so bad data cannot crash rendering. */
    JSONObject sanitizeScene(JSONObject s) {
        try {
            if (s == null) return null;
            JSONArray r = s.optJSONArray("regions");
            if (r == null) return null;
            JSONArray clean = new JSONArray();
            java.util.Set<String> seenIds = new java.util.HashSet<>();
            for (int i = r.length() - 1; i >= 0; i--) { // keep last copy only: no duplicates
                JSONObject dup = r.optJSONObject(i); if (dup == null) continue;
                String id = dup.optString("id");
                if (id.isEmpty()) { id = UUID.randomUUID().toString().substring(0,8); dup.put("id", id); }
                if (!seenIds.add(id)) r.remove(i);
            }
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
            // empty scene is valid: user may delete everything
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
    void toneLocal() {
        if (!soundAllowedNow()) return;
        try { // مولّد واحد يُعاد استخدامه ويُحرَّر في onDestroy (لا تسريب كل نغمة)
            if (toneGen == null) toneGen = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 250);
        } catch (Exception e) {}
    }
    void approvePeer(SecureChannel channel, DataOutputStream target) {
        long now = System.currentTimeMillis();
        if (!manualGuard.hasLiveSession(now)) {
            // Fresh expiring/revocable session token (hash kept sender-side);
            // issuing revokes any previous token.
            sessionToken = manualGuard.issueSessionToken(now);
            sessionWarned = false;
        }
        sessionExpiresAt = manualGuard.sessionExpiresAtMs();
        JSONObject m = msg("approved", "");
        try { m.put("token", sessionToken); m.put("sessionExpiresAt", sessionExpiresAt); } catch (Exception e) {}
        sendJsonTo(target, channel, m);
        connected = true; approved = true; touchActivity(); lastAckedSceneVersion = 0;
        connCheck.onConnected(System.currentTimeMillis()); lastSentSceneBody = "";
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
    void sendJsonTo(DataOutputStream target, JSONObject m) {
        sendJsonTo(target, secure, m);
    }
    /** Sealed send on one peer's own channel (never another peer's keys). */
    void sendJsonTo(DataOutputStream target, SecureChannel sc, JSONObject m) {
        if (target == null || sc == null) return;
        String payload = m.toString();
        writer.execute(() -> {
            synchronized (writeLock) {
                try { sc.writeSealedFrame(target, payload); }
                catch (Exception e) {}
            }
        });
    }
    /**
     * Scene body safe to push to the receiver: quiz questions are built
     * without the correct answer (revealed current question only) and
     * without hints (current question only once hintShown), so the
     * receiver device never holds answers it should not show yet.
     */
    String publicSceneBody() {
        try {
            JSONObject copy = new JSONObject(scene.toString());
            JSONObject q = copy.optJSONObject("quiz");
            if (q != null) {
                JSONArray qs = q.optJSONArray("questions");
                if (qs != null) {
                    int idx = qs.length() == 0 ? 0
                            : clamp(q.optInt("idx"), 0, qs.length() - 1);
                    boolean revealed = q.optBoolean("revealed");
                    boolean hintShown = q.optBoolean("hintShown");
                    JSONArray pub = new JSONArray();
                    for (int i = 0; i < qs.length(); i++) {
                        JSONObject cur = qs.optJSONObject(i);
                        if (cur == null) continue;
                        JSONObject o = new JSONObject();
                        o.put("q", cur.optString("q"));
                        o.put("opts", cur.optJSONArray("opts"));
                        o.put("points", cur.optInt("points", 10));
                        if (i == idx && revealed) o.put("correct", cur.optInt("correct"));
                        if (i == idx && hintShown) o.put("hint", cur.optString("hint"));
                        pub.put(o);
                    }
                    q.put("questions", pub);
                }
            }
            return copy.toString();
        } catch (Exception e) {
            try {
                JSONObject copy = new JSONObject(scene.toString());
                copy.remove("quiz"); // never fall back to leaking answers
                return copy.toString();
            } catch (Exception e2) { return "{}"; }
        }
    }
    void sendJson(JSONObject m) { sendJsonTo(out, m); }
    void pushScene() {
        refresh(); lastShowMs=System.currentTimeMillis();
        try{getPreferences(MODE_PRIVATE).edit().putString("lastScene",scene.toString()).apply();}catch(Exception e){}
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
        try { scene.put("soundPath", soundPath); scene.put("safeZones", safeZones); } catch (Exception e) {}
        String body = publicSceneBody();
        if (body.equals(lastSentSceneBody) && lastAckedSceneVersion == sceneVersion && sceneVersion > 0) {
            setStatus("المشهد نفسه معروض ومؤكد ✓ لا تكرار");
            return;
        }
        sceneVersion++; scenesSent++; if(liveStartMs==0)liveStartMs=System.currentTimeMillis(); lastSentSceneBody = body;
        JSONObject m = msg("scene", body);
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
        if (req == 78) { // عودة من إعداد إذن العائم
            if (canOverlay()) showOverlay();
            else toast("لم يُمنح إذن العائم — زر التحكم داخل التطبيق يعمل");
            return;
        }
        if (res != RESULT_OK || data == null) return;
        if (req == 99) {
            try {
                Bitmap bmp = (Bitmap) data.getExtras().get("data");
                int w=bmp.getWidth(), h=bmp.getHeight(); int[] lum=new int[w*h];
                for(int y=0;y<h;y++)for(int x=0;x<w;x++){int c=bmp.getPixel(x,y); lum[y*w+x]=(Color.red(c)+Color.green(c)+Color.blue(c))/3;}
                QrCodec.PairingInfo info = QrCodec.parsePairing(QrCodec.decodeGrayscale(lum,w,h));
                if (info.isExpired(System.currentTimeMillis(),
                        TransferEngine.CLOCK_SKEW_MS) || !info.hasSalt()
                        || info.sessionId() == null) {
                    // Stale/legacy QR: rejected here, before connecting.
                    qrScanned = false; scannedSid = ""; pairingSalt = null;
                    toast(TransferEngine.friendlyError("expired"));
                    return;
                }
                ipInput.setText(info.host()); codeInput.setText(info.code());
                pairingCode = info.code(); pairingSalt = info.salt();
                qrScanned = true; scannedSid = info.sessionId();
                scannedExp = info.expiresAtMs(); scannedEpoch = info.epoch();
                scannedWifiName = info.hasWifi() ? info.wifiName() : "";
                scannedWifiPass = info.hasWifi() ? info.wifiPassphrase() : "";
                toast("قُرئ QR — اضغط اتصل بالمرسل (صالح حتى "
                        + Math.max(0, (scannedExp - System.currentTimeMillis()) / 60000)
                        + " دقائق)");
            } catch (Exception e) { toast("تعذر قراءة QR، قرّب الكاميرا وحاول أو أدخل يدويًا"); }
            return;
        }
        if ((req == 83 || req == 84) && data.getData() != null) {
            Uri fu = data.getData();
            io.execute(() -> { try {
                if (req == 83) { try (OutputStream os = getContentResolver().openOutputStream(fu)) {
                    os.write(backupJson().getBytes(StandardCharsets.UTF_8)); }
                    ui.post(() -> toast("صُدّرت العبارات والمشاهد والإعدادات إلى ملف")); }
                else { String txt; try (InputStream is = getContentResolver().openInputStream(fu)) {
                    txt = new String(readAll(is), StandardCharsets.UTF_8); }
                    ui.post(() -> restoreBackupJson(txt)); }
            } catch (Exception e) { ui.post(() -> toast("تعذر ملف التصدير/الاستيراد")); } });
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
                    if (f.length() > 120L * 1024 * 1024) { toast(MoreImprovements.fileSizeAdvice(f.length(),120L*1024*1024)); return; }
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
        lastAckProgressMs = System.currentTimeMillis(); lastStallNoticeMs = 0;
        long total = f.length();
        try {
            // Whole-file hash first: identity, begin/done and every ack
            // digest are bound to the exact content being sent.
            setStatus("نحسب بصمة الفيديو قبل الإرسال…");
            String fileSha = hashPrefix(f, total).hex();
            String id = TransferEngine.fileIdV2(name, total, fileSha);
            sendFileId = id; sendTotalBytes = total; sendSentBytes = 0;
            long offset = -1;
            for (int beginTry = 0; beginTry < 2 && offset < 0; beginTry++) {
                JSONObject begin = msg("file_begin", name);
                begin.put("id", id); begin.put("total", total);
                begin.put("sha256", fileSha);
                begin.put("duration", videoDurationSec(f));
                if (beginTry > 0) begin.put("restart", true);
                synchronized (ackLock) {
                    resumeOffset = -1; resumeAckSha = "";
                    ackedBytes = 0; lastAckMs = 0; lastAckBytes = 0;
                    sendAckDigests.clear();
                }
                sendJson(begin);
                setStatus("نجهّز الإرسال — نسأل المستقبل عمّا وصله قبلًا…");
                showProgress("يرسل الفيديو…", 0, total, false);
                long resume;
                String resumeSha;
                synchronized (ackLock) {
                    long deadline = System.currentTimeMillis()
                            + TransferEngine.RESUME_ACK_TIMEOUT_MS;
                    while (resumeOffset < 0 && connected
                            && System.currentTimeMillis() < deadline)
                        ackLock.wait(250);
                    resume = resumeOffset < 0 ? 0 : Math.min(resumeOffset, total);
                    resumeSha = resumeAckSha;
                }
                // The receiver's claimed prefix must hash to our prefix;
                // otherwise its .part is not this file's prefix: restart.
                TransferEngine.DigestTracker prefix = hashPrefix(f, resume);
                if (resume > 0 && !TransferEngine.constantTimeEqualsHex(
                        prefix.hex(), resumeSha)) {
                    if (beginTry == 0) continue; // re-begin with restart
                    resume = 0;
                    prefix = new TransferEngine.DigestTracker();
                }
                offset = resume;
                synchronized (ackLock) {
                    ackedBytes = offset; lastAckBytes = offset;
                    sendAckDigests.put(offset, prefix.hex());
                }
                sendSentBytes = offset;
                // Continue the prefix digest from the resume point so ack
                // digests at later chunk boundaries are exact.
                sendPrefixDigest = prefix;
            }
            if (offset > 0)
                setStatus("نستأنف الإرسال من " + TransferEngine.percent(offset, total) + "% — لا نبدأ من الصفر");
            long sent = offset;
            boolean stalled = false;
            TransferEngine.StallDetector ackStall = new TransferEngine.StallDetector(
                    TransferEngine.ACK_STALL_TIMEOUT_MS);
            ackStall.start(ackedBytes, System.currentTimeMillis());
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(offset);
                while (sent < total && !cancelSend && connected && !destroyed) {
                    int chunk = TransferEngine.chunkSizeFor(linkBps);
                    synchronized (ackLock) {
                        while (TransferEngine.windowFull(sent, ackedBytes, chunk)
                                && connected && !cancelSend) {
                            ackLock.wait(500);
                            ackStall.onProgress(ackedBytes, System.currentTimeMillis());
                            if (ackStall.isStalled(System.currentTimeMillis())) {
                                stalled = true; break;
                            }
                        }
                    }
                    if (stalled || cancelSend || !connected) break;
                    byte[] buf = new byte[(int) Math.min(chunk, total - sent)];
                    int n = raf.read(buf);
                    if (n <= 0) break;
                    byte[] payload = n == buf.length ? buf : Arrays.copyOf(buf, n);
                    JSONObject m = msg("file_chunk",
                            Base64.encodeToString(payload, Base64.NO_WRAP));
                    m.put("id", id); m.put("offset", sent);
                    m.put("sha256", TransferEngine.sha256Hex(payload));
                    sendPrefixDigest.update(payload, 0, n);
                    sent += n;
                    sendSentBytes = sent;
                    synchronized (ackLock) {
                        sendAckDigests.put(sent, sendPrefixDigest.hex());
                    }
                    sendJson(m);
                }
            }
            if (stalled) {
                showRetry("توقف النقل عند " + TransferEngine.percent(ackedBytes, total)
                        + "% بلا أي تقدم ١٥ ثانية — أُلغي الانتظار وما وصل محفوظ. اضغط «حاول من جديد» للاستئناف من هنا، أو أوقف الإرسال من قسم الفيديو.");
            } else if (cancelSend) {
                showRetry("توقف الإرسال عند " + TransferEngine.percent(ackedBytes, total)
                        + "% — ما وصل محفوظ، واضغط «إعادة إرسال» للاستئناف.");
            } else if (sent >= total && connected) {
                JSONObject done = msg("file_done", name);
                done.put("id", id); done.put("total", total);
                done.put("sha256", fileSha);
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
        if (!soundAllowedNow()) return;
        try {
            if (music != null) music.release();
            music = new MediaPlayer();
            music.setDataSource(f.getAbsolutePath());
            music.setLooping(true); music.prepare(); music.start();
            toast("الموسيقى تعمل — تأكد من حقوقها قبل البث");
        } catch (Exception e) { toast("تعذر تشغيل الموسيقى"); }
    }

    // ---------- tick: heartbeat, watchdog, timeline, quiz timer ----------
    void scheduleTick(long delayMs) {
        if (destroyed || tickScheduled) return;
        tickScheduled = true;
        ui.postDelayed(() -> { tickScheduled = false; tick(); }, Math.max(50, delayMs));
    }
    boolean stageAnimated() {
        if (role == Role.NONE || mediaGated()) return false;
        if (!scene.optString("bgAnim", "none").equals("none")) return true;
        if (speaking || quizTimerRun) return true;
        if (System.currentTimeMillis() - scene.optLong("effectAt") < 4000
                && !scene.optString("effect", "").isEmpty()) return true;
        if (System.currentTimeMillis() - scene.optLong("transitionAt") < 650) return true;
        JSONArray r = regions();
        for (int i = 0; i < r.length(); i++) {
            JSONObject reg = r.optJSONObject(i); if (reg == null) continue;
            String t = reg.optString("type"), a = reg.optString("anim", "none");
            if (t.equals("ticker") || t.equals("sticker") || t.equals("clock")
                    || t.equals("counter") || t.equals("livetimer")) return true;
            if (a.equals("bounce") || a.equals("wave") || a.equals("pulse")) return true;
            if (reg.optInt("start") > 0 || reg.optInt("end") > 0 || reg.optInt("repeat") > 0)
                return true; // حدود خط زمني تحتاج فحصًا دوريًا
        }
        return false;
    }
    void sendProbe() {
        JSONObject ping = msg("ping", "");
        pingSentAt = System.currentTimeMillis(); lastPingSentMs = pingSentAt;
        lastProbeMs = pingSentAt; watchdogProbes++;
        try { ping.put("t", pingSentAt); } catch (Exception e) {}
        sendJson(ping);
    }
    void tick() {
        long now = System.currentTimeMillis();
        if (checkRunning) {
            connCheck.sampleConnected(now, connected && approved);
            if (role == Role.RECEIVER && videoView != null) {
                try { connCheck.onVideoSample(now, videoView.getCurrentPosition(), videoView.isPlaying()); }
                catch (Exception e) {}
            }
            if (role == Role.SENDER && connected && now - checkLastPingMs >= 1000) {
                checkLastPingMs = now;
                JSONObject ping = msg("ping", "");
                try { ping.put("t", now); } catch (Exception e) {}
                sendJson(ping);
            }
            if (checkStatus != null) checkStatus.setText(connCheck.report(now));
        }
        try {
            // انتهاء رمز/QR قبل الاقتران: تدوير تلقائي، لا قبول لرمز منتهٍ.
            if (role == Role.SENDER && !connected
                    && !manualGuard.hasLiveSession(now)
                    && UiSimplify.isExpired(now, pairingExpiresAt))
                rotatePairingCode("انتهت صلاحية رمز الاقتران وQR");
            // انتهاء جلسة مقترنة: تحذير قبل ١٠ دقائق ثم إنهاء نظيف وإعادة اقتران.
            if ((role == Role.SENDER || role == Role.RECEIVER) && connected
                    && sessionExpiresAt > 0) {
                long left = UiSimplify.remainingMs(now, sessionExpiresAt);
                if (left <= 10 * 60 * 1000L && left > 0 && !sessionWarned) {
                    sessionWarned = true;
                    setStatus("تنتهي الجلسة بعد " + Math.max(1, left / 60000) + " دقائق — بعدها إعادة اقتران بالرمز");
                }
                if (UiSimplify.isExpired(now, sessionExpiresAt)) {
                    Role r = role;
                    endSession("انتهاء جلسة");
                    if (r == Role.SENDER) { startSender(); setStatus("انتهت الجلسة (١٢ ساعة) — اقترن من جديد بالرمز الجديد"); }
                    else { startReceiver(); toast("انتهت الجلسة — أدخل رمز المرسل الجديد واتصل"); }
                    scheduleTick(1000); return;
                }
            }
            // نبضة هادئة كل ثانيتين للمرسل المقترن (لا كل ٥٠٠ms).
            if (role == Role.SENDER && connected && now - lastPingSentMs >= UiSimplify.PING_INTERVAL_MS) {
                JSONObject ping = msg("ping", "");
                pingSentAt = now; lastPingSentMs = now;
                try { ping.put("t", now); } catch (Exception e) {}
                sendJson(ping);
            }
            // مراقب ثنائي الاتجاه: أي حركة تُصفّره، سؤال قبل القطع، هامش واسع.
            if ((role == Role.RECEIVER && approved) || (role == Role.SENDER && connected)) {
                int act = UiSimplify.watchdogAction(now, lastActivityMs, lastProbeMs, watchdogProbes);
                if (act == UiSimplify.WATCHDOG_PROBE) {
                    sendProbe();
                    setStatus("الاتصال هادئ — نسأل الجهاز الآخر قبل أي قطع…");
                } else if (act == UiSimplify.WATCHDOG_CUT) {
                    watchdogProbes = 0;
                    if (role == Role.RECEIVER) {
                        approved = false;
                        try { scene.put("break", true); } catch (Exception e) {}
                        applyMediaGate();
                        setStatus("استراحة آمنة — فقد الاتصال بعد أسئلة متكررة، إعادة اتصال تلقائية");
                        vibrate(200);
                    } else {
                        connected = false; approved = false; cancelSend = true;
                        showRetry("انقطع المستقبل بعد أسئلة متكررة بلا رد — سيعود وحده عند عودته، أو اضغط «حاول من جديد» لإعادة إرسال الفيديو/المشهد.");
                        logError("انقطع المستقبل بعد أسئلة متكررة");
                        if (senderAlert) { try { if (toneGen == null) toneGen = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
                            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 400); } catch (Exception e) {}
                            if (vibrateOn) vibrate(MoreImprovements.vibrateMs("disconnect")); }
                    }
                    try { if (socket != null) socket.close(); } catch (Exception e) {}
                }
            }
            // نقل متوقف لا يعلّق: كشف وإلغاء انتظار مع واجهة استئناف واضحة.
            if (role == Role.SENDER && UiSimplify.transferStalled(now, lastAckProgressMs, sendingFile, connected)
                    && now - lastStallNoticeMs > UiSimplify.TRANSFER_STALL_MS) {
                lastStallNoticeMs = now; cancelSend = true;
                showRetry("توقف إرسال الفيديو بلا تقدم ١٥ ثانية — أُلغي الانتظار وما وصل محفوظ. اضغط «حاول من جديد» للاستئناف.");
            }
            if (role == Role.RECEIVER && receivingFile && recvStall != null
                    && recvStall.isStalled(now)
                    && now - lastStallNoticeMs > TransferEngine.RECEIVE_STALL_TIMEOUT_MS) {
                lastStallNoticeMs = now;
                showRetry("توقف استقبال الفيديو مؤقتًا — ما وصل محفوظ وسنكمل من هنا عند عودة الإرسال.");
                sendFileAck("file_resume"); // يوقظ مرسلًا ينتظر تأكيدًا
            }
            if (role == Role.RECEIVER && approved
                    && now - lastStatusSent > 5000) {
                lastStatusSent = now;
                Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                int level = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int temp = bi == null ? -1 : bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10;
                sendJson(msg("status", "بطارية " + level + "% — حرارة " + temp + "°"));
            }
            if (quizTimerRun) {
                int left = (int) Math.max(0, (quizDeadline - now + 999) / 1000);
                if (left != quizTimerSec) {
                    quizTimerSec = left;
                    try { quiz().put("timerLeft", quizTimerSec); } catch (Exception e) {}
                    if (quizTimerSec == 0) { quizTimerRun = false; quizCmd("reveal"); }
                    else if (role == Role.SENDER) pushScene();
                }
            }
            if (playlistAutoSec > 0 && !playlist.isEmpty() && now > playlistNextAt) {
                playlistNextAt = now + playlistAutoSec * 1000L;
                playlistNext();
            }
            if (!captionLines.isEmpty()) {
                long el = (now - captionStartAt) / 1000;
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
            if (tempHere()>=42&&!saverMode){saverMode=true;perfMode="خفيف";
                toast(MoreImprovements.heatAdvice(tempHere()));}
            if (MoreImprovements.autosaveDue(now,lastAutosaveMs)) { lastAutosaveMs=now;
                try{getPreferences(MODE_PRIVATE).edit().putString("lastScene",scene.toString()).apply();}catch(Exception e){} }
            if ((role==Role.SENDER||role==Role.SINGLE) && now-lastShowMs>180_000 && now-lastBatteryWarnMs>180_000) {
                lastBatteryWarnMs=now; toast(MoreImprovements.silenceAdvice(now-lastShowMs));
                if(vibrateOn)vibrate(MoreImprovements.vibrateMs("silence"));
            }
            if (foreground && stageAnimated()) refresh();
        } catch (Exception e) {}
        if (!destroyed) scheduleTick(UiSimplify.tickDelayMs(foreground, stageAnimated(), connected));
    }
    /** إعادة رسم مدمجة: طلبات متزامنة كثيرة = رسم واحد، ولا رسم في الخلفية. */
    void refresh() {
        if (!foreground || refreshPending) return;
        refreshPending = true;
        ui.post(() -> { refreshPending = false; if (foreground && stage != null) stage.invalidate(); });
    }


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
                    setStatus("قامت مجموعة Wi-Fi Direct وهذا الجهاز مالكها ✓ على المستقبل امسح QR أو اختر هذا الجهاز ثم أدخل الرمز " + groupedCode(pairingCode));
                    toast("مجموعة Wi-Fi Direct جاهزة — انتظر اتصال المستقبل");
                } else {
                    String host = state.clientConnectHost();
                    if (host != null) {
                        receiverIp = host;
                        if (ipInput != null) ipInput.setText(host);
                        if (discoverStatus != null) discoverStatus.setText(
                                "اتصلنا عبر Wi-Fi Direct ✓ الآن امسح QR أو أدخل رمز الثمانية أرقام واضغط «اتصل بالمرسل».");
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
        // API 29+: named WPA2 group whose random passphrase rides in the
        // QR (no WPS prompt a stranger could accept); older: plain group.
        boolean ok;
        if (Build.VERSION.SDK_INT >= 29 && !wifiGroupName.isEmpty()
                && WifiDirect.isValidGroupPassphrase(wifiPassphrase)) {
            ok = ensureWifi().createGroup(wifiGroupName, wifiPassphrase);
            setStatus("ننشئ مجموعة Wi-Fi Direct بعبارة مرور… على المستقبل امسح QR ثم اضغط «Wi-Fi Direct: ابحث عن المرسل»");
        } else {
            ok = ensureWifi().createGroup();
            setStatus("ننشئ مجموعة Wi-Fi Direct… على المستقبل اضغط «Wi-Fi Direct: ابحث عن المرسل» ووافق على طلب الاتصال");
        }
        if (!ok) toast("تعذر إنشاء مجموعة Wi-Fi Direct — جرّب نقطة الاتصال");
    }
    void wifiDirectReceiver() {
        if (!wifiPermissionOk()) return;
        wifiWanted = true;
        ensureWifi().start();
        // API 29+ with a scanned QR: join the named group directly with
        // its random passphrase, no peer picking / WPS prompt.
        if (Build.VERSION.SDK_INT >= 29 && qrScanned
                && WifiDirect.isValidGroupNetworkName(scannedWifiName)
                && WifiDirect.isValidGroupPassphrase(scannedWifiPass)) {
            if (ensureWifi().connectWithPassphrase(scannedWifiName, scannedWifiPass)) {
                if (discoverStatus != null) discoverStatus.setText(
                        "نتصل بمجموعة المرسل بعبارة مرور QR… ثم اضغط «اتصل بالمرسل».");
                return;
            }
        }
        ensureWifi().startDiscovery();
        if (discoverStatus != null) discoverStatus.setText("نبحث عبر Wi-Fi Direct… تأكد أن المرسل أنشأ المجموعة، ثم اختره من القائمة.");
    }
    void wifiDirectOff() {
        wifiWanted = false;
        if (wifi != null) { wifi.disconnectAndClose(); wifi = null; }
        toast("قُطع Wi-Fi Direct");
    }
    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (role != Role.NONE) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (wifiWanted && wifi != null) wifi.start();
        // عودة من الخلفية: لا قطع فوري — سؤال مراقب أولًا بهامش كامل.
        if (connected || approved) {
            watchdogProbes = 0; lastProbeMs = 0;
            lastActivityMs = System.currentTimeMillis() - UiSimplify.WATCHDOG_SOFT_MS;
        }
        applyMediaGate(); refresh(); scheduleTick(250);
    }
    @Override protected void onPause() {
        foreground = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (wifi != null) wifi.stop();
        // إيقاف وسائط ورسم في الخلفية (العائم وحده يبقى إن فعّله المستخدم).
        if (videoView != null) { try { videoView.pause(); } catch (Exception e) {} }
        try { if (music != null && music.isPlaying()) { gatedMusicWasPlaying = true; music.pause(); } } catch (Exception e) {}
        try { if (ambient != null && ambient.isPlaying()) ambient.pause(); } catch (Exception e) {}
        if (tts != null) tts.stop(); speaking = false;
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
        destroyed = true;
        if (compressHandle != null) compressHandle.cancel();
        endSession("تدمير");
        if (wifi != null) { wifi.disconnectAndClose(); wifi = null; }
        SecureChannel.clearKeyCache();
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow(); writer.shutdownNow();
        super.onDestroy();
        if (tts != null) tts.shutdown();
        if (music != null) music.release();
        if (ambient != null) ambient.release();
        if (toneGen != null) { try { toneGen.release(); } catch (Exception e) {} toneGen = null; }
    }

    // ---------- stage rendering ----------
    class StageView extends View {
        static Typeface customFont;
        final Map<String, Bitmap> imgCache = new HashMap<>();
        JSONArray curStroke;
        float dragDx, dragDy, pinchDist; int dragIdx=-1;
        StageView(Context c) { super(c); setBackgroundColor(Color.BLACK); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (role == Role.RECEIVER && scene.optBoolean("lock")) return true; // locked stage
            if (prepareMode && role != Role.RECEIVER) {
                if (touchLock) return true;
                float psc = Math.min(getWidth()/(float)STAGE_W, getHeight()/(float)STAGE_H);
                float pox = (getWidth()-STAGE_W*psc)/2, poy = (getHeight()-STAGE_H*psc)/2;
                int px = (int)((e.getX()-pox)/psc), py = (int)((e.getY()-poy)/psc);
                if (e.getPointerCount() >= 2) {
                    float dx=e.getX(0)-e.getX(1), dy=e.getY(0)-e.getY(1);
                    float dist=(float)Math.hypot(dx,dy);
                    JSONObject selR=sel();
                    if (selR!=null && pinchDist>0 && dist>0) {
                        float k=dist/pinchDist;
                        try{selR.put("w",clamp((int)(selR.optInt("w")*k),40,STAGE_W));
                            selR.put("h",clamp((int)(selR.optInt("h")*k),40,STAGE_H));}catch(Exception ex){}
                    }
                    pinchDist=dist; invalidate(); return true;
                }
                pinchDist=0;
                if (e.getAction()==MotionEvent.ACTION_DOWN) {
                    dragIdx=-1;
                    JSONArray rr=regions();
                    for(int i=rr.length()-1;i>=0;i--){JSONObject r=rr.optJSONObject(i);if(r==null)continue;
                        if(px>=r.optInt("x")&&px<=r.optInt("x")+r.optInt("w")&&py>=r.optInt("y")&&py<=r.optInt("y")+r.optInt("h")){
                            dragIdx=i;selected=i;dragDx=px-r.optInt("x");dragDy=py-r.optInt("y");break;}}
                    invalidate(); return true;
                }
                if (e.getAction()==MotionEvent.ACTION_MOVE && dragIdx>=0) {
                    JSONObject r=regions().optJSONObject(dragIdx);
                    if(r!=null&&!r.optBoolean("locked"))try{
                        r.put("x",clamp((int)(px-dragDx),-100,STAGE_W-40));
                        r.put("y",clamp((int)(py-dragDy),-100,STAGE_H-40));}catch(Exception ex){}
                    invalidate(); return true;
                }
                if (e.getAction()==MotionEvent.ACTION_UP) { dragIdx=-1; setStatus("جهّزت العنصر — اضغط «إرسال الآن»"); return true; }
                return true;
            }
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
            return UiSimplify.timelineVisible(System.currentTimeMillis(),
                    r.optLong("epoch", 0), sceneStartMs,
                    r.optInt("start"), r.optInt("end"), r.optInt("repeat"));
        }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            float sc = Math.min(getWidth() / (float) STAGE_W, getHeight() / (float) STAGE_H);
            float ox = (getWidth() - STAGE_W * sc) / 2, oy = (getHeight() - STAGE_H * sc) / 2;
            cv.save(); cv.translate(ox, oy); cv.scale(sc, sc);
            cv.clipRect(0, 0, STAGE_W, STAGE_H);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (role == Role.RECEIVER && !receiverHasScene) {
                p.setColor(Color.WHITE); cv.drawRect(0,0,STAGE_W,STAGE_H,p);
                cv.restore(); return;
            }
            p.setColor(scene.optInt("bg", NAVY));
            cv.drawRect(0, 0, STAGE_W, STAGE_H, p);
            String grad = scene.optString("bgGradient", "none");
            if (!grad.equals("none") && !scene.optBoolean("hideBg")) {
                int top = grad.equals("green") ? 0xFF14532D : grad.equals("sunset") ? 0xFF7C2D12
                        : grad.equals("purple") ? 0xFF581C87 : 0xFF0B1F3A;
                int bottom = grad.equals("green") ? 0xFF052E16 : grad.equals("sunset") ? 0xFFF59E0B
                        : grad.equals("purple") ? 0xFF1E1B4B : 0xFF155E75;
                Paint gp2 = new Paint();
                gp2.setShader(new LinearGradient(0, 0, 0, STAGE_H, top, bottom, Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, STAGE_W, STAGE_H, gp2);
            }
            if (!scene.optBoolean("hideBg")) drawBackground(cv, p);
            int bgDim = scene.optInt("bgDim", 0);
            if (bgDim > 0) {
                Paint dp = new Paint();
                dp.setColor(Color.argb(Math.min(255, bgDim), 0, 0, 0));
                cv.drawRect(0, 0, STAGE_W, STAGE_H, dp);
            }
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
                String rt = reg.optString("type");
                if (scene.optBoolean("hideText") && (rt.equals("text") || rt.equals("ticker"))) continue;
                if (scene.optBoolean("hideImage") && (rt.equals("image") || rt.equals("gallery"))) continue;
                if (scene.optBoolean("hideCode") && rt.equals("code")) continue;
                drawRegion(cv, reg);
            }
            if (scene.optBoolean("watermark"))
                drawText(cv, "WALIBRA", STAGE_W - 330, STAGE_H - 110, 300, 80, 44, 0xCCFFFFFF, "sans");
            if (safeZones) { // المعاينة والمستقبل معًا، لا المعاينة فقط
                Paint zp=new Paint(); zp.setColor(0x88FF0000); zp.setStyle(Paint.Style.STROKE); zp.setStrokeWidth(6);
                for (int[] z : UiSimplify.safeZoneRects(STAGE_W, STAGE_H))
                    cv.drawRect(z[0], z[1], z[0] + z[2], z[1] + z[3], zp);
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
            if (prepareMode && role != Role.RECEIVER) {
                JSONObject sr = sel();
                if (sr != null) { Paint op=new Paint(Paint.ANTI_ALIAS_FLAG); op.setColor(GOLD);
                    op.setStyle(Paint.Style.STROKE); op.setStrokeWidth(8);
                    cv.drawRoundRect(sr.optInt("x"),sr.optInt("y"),sr.optInt("x")+sr.optInt("w"),sr.optInt("y")+sr.optInt("h"),28,28,op); }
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
                    bgCacheName = bgImg;
                    if (bgCache != null) { bgCache.recycle(); bgCache = null; }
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
            } else if (tr.equals("slide") || tr.equals("page")) {
                tp.setColor(Color.argb((int) (200 * (1 - k)), 11, 31, 58));
                float edge = tr.equals("page") ? STAGE_W * k * k : STAGE_W * k;
                cv.drawRect(edge, 0, STAGE_W, STAGE_H, tp);
                if (tr.equals("page")) {
                    tp.setColor(Color.argb((int) (120 * (1 - k)), 245, 197, 66));
                    cv.drawRect(edge, 0, edge + 26, STAGE_H, tp);
                }
            } else if (tr.equals("cube")) {
                tp.setColor(Color.argb((int) (170 * (1 - k)), 11, 31, 58));
                cv.drawRect(0, 0, STAGE_W * (1 - k) / 2, STAGE_H, tp);
                cv.drawRect(STAGE_W * (1 + k) / 2, 0, STAGE_W, STAGE_H, tp);
            } else if (tr.equals("portal")) {
                tp.setColor(Color.argb((int) (190 * (1 - k)), 56, 189, 248));
                tp.setStyle(Paint.Style.STROKE); tp.setStrokeWidth(18 + 90 * k);
                cv.drawCircle(STAGE_W / 2f, STAGE_H / 2f, 120 + 900 * k, tp);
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
            if (safeZones && role == Role.RECEIVER) {
                int[] xy = UiSimplify.clampToSafeZone(x, y, w, h, STAGE_W, STAGE_H);
                x = xy[0]; y = xy[1];
            }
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
            } else if (anim.equals("zoom") && animAge < 900) {
                float k = 0.6f + 0.4f * (animAge / 900f);
                cv.scale(k, k, x + w / 2f, y + h / 2f);
            } else if (anim.equals("fall") && animAge < 900) {
                cv.translate(0, -(900 - animAge) / 900f * 500);
            }
            if (r.optInt("rotation", 0) != 0)
                cv.rotate(r.optInt("rotation"), x + w / 2f, y + h / 2f);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setAlpha(Math.max(0, Math.min(255, r.optInt("alpha", 255))));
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
                        if (bmp != null) {
                            String fit = r.optString("fit", "stretch");
                            Rect dst = new Rect(x, y, x + w, y + h);
                            if (!fit.equals("stretch") && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
                                float scale = fit.equals("cover")
                                        ? Math.max(w / (float) bmp.getWidth(), h / (float) bmp.getHeight())
                                        : Math.min(w / (float) bmp.getWidth(), h / (float) bmp.getHeight());
                                int dw = (int) (bmp.getWidth() * scale), dh = (int) (bmp.getHeight() * scale);
                                dst = new Rect(x + (w - dw) / 2, y + (h - dh) / 2,
                                        x + (w + dw) / 2, y + (h + dh) / 2);
                                cv.save(); cv.clipRect(x, y, x + w, y + h);
                                cv.drawBitmap(bmp, null, dst, p); cv.restore();
                            } else cv.drawBitmap(bmp, null, dst, p);
                        }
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
                    int off = UiSimplify.tickerOffset(System.currentTimeMillis(),
                            scene.optInt("tickerSpeed", 2), scene.optBoolean("tickerLtr"), w + 900);
                    int tx = scene.optBoolean("tickerLtr") ? x - 900 + off : x + w - off;
                    drawText(cv, r.optString("text"), tx, y, w + 900, h, r.optInt("size", 56), Color.WHITE, "sans");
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
                    if ((anim.equals("words") || anim.equals("typewriter")) && !text.isEmpty()) {
                        String[] words = text.split("\s+");
                        int show = Math.min(words.length, 1 + (int) (animAge / 420));
                        text = String.join(" ", Arrays.copyOf(words, show));
                        if (anim.equals("typewriter") && show < words.length && (System.currentTimeMillis() / 400) % 2 == 0) text += " \u258c";
                    } else if (anim.equals("lines") && !text.isEmpty()) {
                        String[] textLines = text.split("\n");
                        int showLines = Math.min(textLines.length, 1 + (int) (animAge / 700));
                        text = String.join("\n", Arrays.copyOf(textLines, showLines));
                    }
                    int col = r.optInt("color", -1);
                    if (anim.equals("glow")) {
                        drawText(cv, text, x - 4, y, w, h, r.optInt("size", 64), SKY, r.optString("font"));
                        drawText(cv, text, x + 4, y, w, h, r.optInt("size", 64), SKY, r.optString("font"));
                    }
                    if (anim.equals("fade") && animAge < 900)
                        col = Color.argb((int) (255 * animAge / 900), Color.red(col), Color.green(col), Color.blue(col));
                    String style = r.optString("style", "normal");
                    if (style.equals("shadow") || style.equals("outline3d")) {
                        drawText(cv, text, x + 5, y + 6, w, h, r.optInt("size", 64), 0xAA000000, r.optString("font"));
                        if (style.equals("outline3d"))
                            drawText(cv, text, x - 3, y - 3, w, h, r.optInt("size", 64), GOLD, r.optString("font"));
                    }
                    drawTextStyled(cv, text, x, y, w, h, r.optInt("size", 64), col, r.optString("font"), style);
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
            drawTextStyled(cv, text, x, y, w, h, size, color, font, "normal");
        }
        void drawTextStyled(Canvas cv, String text, int x, int y, int w, int h, int size, int color, String font, String style) {
            if (text == null || text.isEmpty() || w <= 0) return;
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(color); tp.setTextSize(size);
            Typeface base = fontFor(font);
            if ("bold".equals(style) || "outline3d".equals(style))
                tp.setTypeface(Typeface.create(base, Typeface.BOLD));
            else if ("italic".equals(style))
                tp.setTypeface(Typeface.create(base, Typeface.ITALIC));
            else tp.setTypeface(base);
            if ("underline".equals(style)) tp.setUnderlineText(true);
            // Whole Arabic string in one layout: letters stay connected,
            // diacritics intact. Latin/digit runs are bidi-isolated so
            // punctuation/percent do not jump; direction follows Arabic.
            String shown = UiSimplify.bidiIsolate(text);
            StaticLayout layout = StaticLayout.Builder
                    .obtain(shown, 0, shown.length(), tp, Math.max(10, w))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(UiSimplify.hasArabic(text)
                            ? android.text.TextDirectionHeuristics.RTL
                            : android.text.TextDirectionHeuristics.LTR)
                    .setLineSpacing(0, 1.25f)
                    .build();
            cv.save(); cv.clipRect(x, y, x + w, y + Math.max(0, h));
            cv.translate(x, y + Math.max(0, (h - layout.getHeight()) / 2));
            layout.draw(cv); cv.restore();
        }
    }
    // ---------- تحسينات 13-96 وعلاج مواضيع الفشل ----------
    String curText(){return textInput==null?"":textInput.getText().toString().trim();}
    int batteryHere(){Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return i==null?-1:i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);}
    int tempHere(){Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return i==null?-1:i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1)/10;}
    long rttMs(){try{return Long.parseLong(lastRtt.replace("ms","").trim());}catch(Exception e){return 0;}}
    String qualityNow(){return MoreImprovements.linkQuality(connected&&approved,rttMs(),linkBps);}
    void infoDlg(String title,String msg){new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
        .setPositiveButton("تم",null).setNeutralButton("انسخ",(d,w)->copyText(msg)).show();}
    void inputDlg(String title,String hint,String init,java.util.function.Consumer<String> ok){
        EditText in=input(hint,init);in.setMinLines(2);
        new AlertDialog.Builder(this).setTitle(title).setView(in)
        .setPositiveButton("موافق",(d,w)->ok.accept(in.getText().toString()))
        .setNegativeButton("إلغاء",null).show();}
    void chooseDlg(String title,String[] items,java.util.function.IntConsumer ok){
        new AlertDialog.Builder(this).setTitle(title).setItems(items,(d,w)->ok.accept(w))
        .setNegativeButton("إغلاق",null).show();}
    JSONObject addTextRegion(String text,int y,int h,int size,int bg,String frame){
        try{JSONObject r=region("text",60,y,960,h,text,size);r.put("bg",bg);r.put("frame",frame);
            if((bg>>>24)>200)r.put("color",MoreImprovements.readableTextColor(bg));
            r.put("z",regions().length());regions().put(r);selected=regions().length()-1;
            refresh();pushScene();return r;}catch(Exception e){return null;}}
    void saveMorePrefs(){getPreferences(MODE_PRIVATE).edit()
        .putString("audienceQueue",String.join("\n",audienceQueue))
        .putString("moments",String.join("\n",moments))
        .putString("segmentsDone",String.join(",",segmentsDone))
        .putString("favorites",String.join("\n",favorites))
        .putString("goalName",goalName).putInt("goalDone",goalDone).putInt("goalTarget",goalTarget)
        .putBoolean("beginnerMode",beginnerMode).putBoolean("senderAlert",senderAlert).apply();saveUiPrefs();}
    String backupJson(){try{JSONObject all=new JSONObject();
        all.put("scene",scene);all.put("savedScenes",savedScenes().toString());
        all.put("customPhrases",getPreferences(MODE_PRIVATE).getString("customPhrases",""));
        all.put("shortcuts",getPreferences(MODE_PRIVATE).getString("shortcuts",""));
        all.put("segmentsDone",String.join(",",segmentsDone));
        all.put("audienceQueue",String.join("\n",audienceQueue));
        all.put("moments",String.join("\n",moments));
        all.put("favorites",String.join("\n",favorites));
        all.put("theme",themeIdx);all.put("pinHash",getPreferences(MODE_PRIVATE).getString("pinHash",""));
        all.put("soundLogJson",soundLogJson());
        all.put("pyProjects",getPreferences(MODE_PRIVATE).getString("pyProjects","{}"));
        return all.toString();}catch(Exception e){return "{}";}}
    void restoreBackupJson(String txt){try{JSONObject all=new JSONObject(txt);
        JSONObject imp=sanitizeScene(all.optJSONObject("scene"));if(imp!=null)scene=imp;
        getPreferences(MODE_PRIVATE).edit()
          .putString("savedScenes",all.optString("savedScenes","{}"))
          .putString("customPhrases",all.optString("customPhrases",""))
          .putString("shortcuts",all.optString("shortcuts",""))
          .putString("soundLogJson",all.optString("soundLogJson","[]"))
          .putString("pyProjects",all.optString("pyProjects","{}")).apply();
        selected=0;syncPanel();pushScene();toast("استُعيدت النسخة الاحتياطية");
        }catch(Exception e){toast("لا نسخة احتياطية صالحة");logError("استعادة نسخة فاشلة");}}
    byte[] readAll(InputStream is)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];int n;while((n=is.read(buf))>0)b.write(buf,0,n);return b.toByteArray();}

    // ---------- إيتر — مساعدك الرسمي داخل WALIBRA ----------
    String etherTopic(){return getPreferences(MODE_PRIVATE).getString("etherTopic","");}
    void showEtherAssistant(){
        if(controlLocked){unlockControl(this::showEtherAssistant);return;}
        LinearLayout box=col(); box.setPadding(dp(14),dp(10),dp(14),dp(10));
        box.addView(label(EtherAssistant.HONESTY,15));
        String topic=etherTopic();
        box.addView(label(topic.isEmpty()?"موضوع بثك: لم يُحدد بعد — ابدأ بالتجهيز."
            :"موضوع بثك المحفوظ: "+topic,16));
        final AlertDialog[] dlg=new AlertDialog[1];
        box.addView(bigBtn("١ تجهيز قبل البث — موضوع وعبارات وأسئلة واستطلاع",
            v->{dlg[0].dismiss();etherPrepare();}));
        box.addView(bigBtn("٢ ردود قصيرة على تعليقات المشاهدين",
            v->{dlg[0].dismiss();etherReply();}));
        box.addView(bigBtn("٣ تحريك البث عند الصمت",
            v->{dlg[0].dismiss();etherSilence();}));
        box.addView(bigBtn("٤ تلخيص بعد البث",
            v->{dlg[0].dismiss();etherSummary();}));
        ScrollView sv=new ScrollView(this); sv.addView(box);
        dlg[0]=new AlertDialog.Builder(this).setTitle(EtherAssistant.TITLE).setView(sv)
            .setNegativeButton("إغلاق",null).show();
    }
    void etherPrepare(){
        inputDlg("إيتر يجهّز بثك — ما موضوع البث؟","مثال: درس عربي، مسابقة أسئلة، قصص",
            etherTopic(),topic->{
            String t=topic.trim();
            getPreferences(MODE_PRIVATE).edit().putString("etherTopic",t).apply();
            List<String> items=new ArrayList<>();
            for(String x:EtherAssistant.preparePhrases(t))items.add("عبارة: "+x);
            for(String x:EtherAssistant.prepareQuestions(t))items.add("سؤال: "+x);
            items.add("استطلاع: "+EtherAssistant.preparePoll(t));
            items.add("احفظ الأسئلة في قائمة أسئلة الجمهور");
            items.add("انسخ خطة التجهيز كاملة");
            chooseDlg("خطة إيتر قبل البث — اختر بندًا لمراجعته، لا عرض قبل موافقتك",
                items.toArray(new String[0]),w->{
                if(w<items.size()-2){
                    String item=items.get(w);
                    etherReview(item.substring(item.indexOf(": ")+2));
                }else if(w==items.size()-2){
                    for(String q:EtherAssistant.prepareQuestions(t))
                        if(!audienceQueue.contains(q))audienceQueue.add(q);
                    saveMorePrefs();toast("حُفظت الأسئلة في قائمة الجمهور، تعرضها أنت متى شئت");
                }else copyText(EtherAssistant.preparePlan(t));
            });
        });
    }
    void etherReply(){
        String init=assistInput!=null?assistInput.getText().toString():"";
        inputDlg("إيتر يقترح ردًا — الصق تعليق المشاهد","تعليق المشاهد",init,comment->{
            if(comment.trim().isEmpty()){toast("الصق تعليق المشاهد أولًا");return;}
            List<String> sug=EtherAssistant.replySuggestions(comment,etherTopic());
            chooseDlg("ردود إيتر المقترحة — اختر لمراجعته، لا إرسال تلقائي",
                sug.toArray(new String[0]),w->etherReview(sug.get(w)));
        });
    }
    void etherSilence(){
        long idle=System.currentTimeMillis()-lastShowMs;
        List<String> moves=EtherAssistant.silenceMoves(etherTopic(),idle);
        chooseDlg("تحريك البث — "+EtherAssistant.silenceNote(idle),
            moves.toArray(new String[0]),w->etherReview(moves.get(w)));
    }
    void etherSummary(){
        String report=BroadcastImprovements.report(liveStartMs,System.currentTimeMillis(),
            liveLog,scenesSent,phrasesShown,emergencyCount,connected&&approved);
        String sum=EtherAssistant.afterSummary(etherTopic(),report,moments,audienceQueue,
            MoreImprovements.segmentReminder(segmentsDone));
        new AlertDialog.Builder(this).setTitle("تلخيص إيتر بعد البث").setMessage(sum)
            .setPositiveButton("انسخ التلخيص",(d,w)->copyText(sum))
            .setNeutralButton("عبارة ختام للمراجعة",(d,w)->etherReview(EtherAssistant.closingPhrase(etherTopic())))
            .setNegativeButton("إغلاق",null).show();
    }
    /** قائمة موافقة واحدة: لا عرض ولا نطق قبل ضغط وليد «موافق». */
    void etherReview(String suggestion){
        assistQueue.clear(); assistQueue.add(suggestion);
        LinearLayout box=col(); box.setPadding(dp(14),dp(10),dp(14),dp(10));
        box.addView(label(suggestion,19));
        box.addView(label("لا يُعرض ولا يُنطق شيء إلا بضغطك «موافق».",15));
        final AlertDialog[] dlg=new AlertDialog[1];
        box.addView(bigBtn("موافق، اعرضه",v->{dlg[0].dismiss();
            String t=assistQueue.isEmpty()?suggestion:assistQueue.remove(0);
            logLive("وافق وليد على اقتراح إيتر وعُرض: "+t); speakMode(t,true,false);}));
        box.addView(bigBtn("موافق، اعرضه وانطقه",v->{dlg[0].dismiss();
            String t=assistQueue.isEmpty()?suggestion:assistQueue.remove(0);
            logLive("وافق وليد على اقتراح إيتر وعُرض ونُطق: "+t); speakMode(t,true,true);}));
        box.addView(bigBtn("عدّله بنفسي ثم راجعه",v->{dlg[0].dismiss();
            inputDlg("عدّل اقتراح إيتر","النص المعدّل",suggestion,edited->{
                if(!edited.trim().isEmpty())etherReview(edited.trim());});}));
        box.addView(bigBtn("تجاهله",v->{dlg[0].dismiss();
            assistQueue.clear();toast("تُجاهل اقتراح إيتر");}));
        ScrollView sv=new ScrollView(this); sv.addView(box);
        dlg[0]=new AlertDialog.Builder(this)
            .setTitle("إيتر يقترح — راجع قبل أي عرض أو نطق").setView(sv)
            .setNegativeButton("إغلاق",null).show();
    }
    void showChangelog(){infoDlg("WALIBRA 8.6 — نسخة أخيرة واحدة وسجل تغيير",
        "الإصدار الحالي: 8.6-ether (versionCode 14). ثبّتها ترقية فوق أي نسخة سابقة، ولا تحتاج غيرها.\n\n"
        +"الجديد: «إيتر — مساعدك الرسمي» أول لوحة المرسل: تجهيز موضوع وعبارات وأسئلة واستطلاع قبل البث، "
        +"ردود قصيرة على التعليقات، تحريك عند الصمت، وتلخيص بعد البث. كل اقتراح بموافقتك قبل العرض أو النطق، "
        +"ويعمل دون نت بقوالب محلية؛ ليس عقل إيتر الكامل ولا يتصل بموقع إيتر دون مفاتيح ونت. زر جيم وكل الميزات باقية.\n\n"
        +"ما جُمع فيها:\n١ فحص اتصال وحل اتصال وواجهة هادئة بلا كلمات مقطوعة وQR صغير.\n"
        +"٢ أفكار مشروعك الأول: مناطق وقوالب وبطاقات وورقة كتابة وأمر عربي.\n"
        +"٣ تحسينات البث الـ12: طوارئ وعبارات وخلفيات وشريط أخبار وقرعة وتقرير.\n"
        +"٤ تحسينات ١٣–٩٦: ترجمة وردود وفقرات وأسئلة وقفل ونسخ احتياطي وتدريب وكل شيء جاهز.\n"
        +"٥ علاج فشل: اتصال وفيديو وصوت وحذف وتباين وبطارية وحرارة وإشعارات ودوران ونطق وملفات كبيرة.\n\n"
        +"بصدق: لا إثبات نهائي دون تجربة جواليك وبث فعلي؛ فحص الاتصال داخل التطبيق يثبت بالأرقام.\n\n"
        +"خريطة أماكن الأقسام:\n"+String.join("\n",MoreImprovements.SECTION_MAP));}
    void showMoreImprovements(){
        if(controlLocked){unlockControl(()->showMoreImprovements());return;}
        String[] items={
        "سجل التغيير وخريطة الأماكن — نسخة أخيرة واحدة",
        "١٣ ترجمة عبارات دون نت","١٤ ردود مقترحة على تعليقات","١٥ مؤقت فقرات وتنبيه",
        "١٦ لوحة أسئلة كبيرة","١٧ إيموجي وملصقات بحجم","١٨ إطار وشعار في زاوية",
        "١٩ موسيقى خلفية هادئة منخفضة","٢٠ ملخص بث نصي","٢١ وضع تدريب دون تيك توك",
        "٢٢ نسخ احتياطي واستعادة","٢٣ تنبيه انقطاع وإعادة ربط","٢٤ قفل تحكم برقم سري",
        "٢٥ ربط بنقطة اتصال وبدائل","٢٦ جودة فيديو تتكيف","٢٧ تقديم صوت أو صورة",
        "٢٨ حفظ آخر مشهد واستعادته","٢٩ بحث سريع شامل","٣٠ اختصارات عباراتي أولًا",
        "٣١ بطارية الجوالين","٣٢ توفير بيانات وبطارية","٣٣ كتم إشعارات أثناء البث",
        "٣٤ زر جيم لاقتراح رد","٣٥ أسئلة جمهور واحدًا واحدًا","٣٦ شاشة انتظار بعدّ تنازلي",
        "٣٧ شخصية متحركة تتكلم","٣٨ بطاقة جميلة تلقائيًا","٣٩ إبراز اسم مشاهد",
        "٤٠ مؤثرات صوتية خفيفة","٤١ فقرات بث جاهزة","٤٢ تذكير فقرات لم تُعرض",
        "٤٣ لا إزعاج للمرسل","٤٤ اهتزاز عند سؤال أو انقطاع","٤٥ ألوان واجهة محفوظة",
        "٤٦ خط أكبر تلقائيًا","٤٧ صورة ونص وصوت كمشهد واحد","٤٨ كرر آخر عرض",
        "٤٩ عبارات حسب الموضوع","٥٠ سؤال مشاهد كبطاقة","٥١ أهلًا بالجدد",
        "٥٢ أهداف بث للمرسل فقط","٥٣ تنبيه طول الصمت","٥٤ أفضل لحظات",
        "٥٥ قصص صور متتابعة","٥٦ سبورة شرح","٥٧ مؤشر جودة اتصال",
        "٥٨ استعادة بعد إغلاق مفاجئ","٥٩ مشاركة تقرير بموافقتي","٦٠ سماع العبارة قبل عرضها",
        "٦١ نطق أوضح بوقفات","٦٢ تخفيف فيديو عند الضعف","٦٣ تشكيل وخطوط عرض",
        "٦٤ قص وتكبير وفلتر صورة","٦٥ تذكّر الجوال الثاني","٦٦ أزرار أكبر وبحث أسرع",
        "٦٧ نسخ مشهد وتعديله","٦٨ ترتيب أسئلة وإخفاء المجاب","٦٩ رسم جودة في التقرير",
        "٧٠ قفل وبصمة للمرسل","٧١ توفير بطارية","٧٢ فحص سريع قبل البث",
        "٧٣ معاينة صوت وصورة قبل الإرسال","٧٤ إلغاء آخر إجراء","٧٥ إعادة الملغي",
        "٧٦ مفضلة أعلى","٧٧ ألوان تنبيه","٧٨ شرح أول مرة لكل قسم",
        "٧٩ وضع يد واحدة","٨٠ منع إطفاء الشاشة","٨١ سطوع عرض ثابت",
        "٨٢ حفظ تلقائي كل دقيقة","٨٣ تصدير واستيراد من ملف","٨٤ اختبار صوت وفيديو ونص",
        "٨٥ ساعة وسماعة بلوتوث","٨٦ ساعة وتاريخ حيان","٨٧ عدّاد مشاهدة يدوي",
        "٨٨ تنبيه مرسل فقط عند الانقطاع","٨٩ إخفاء تحكم من شاشة العرض","٩٠ قفل دوران العرض",
        "٩١ نسخة احتياطية قبل تحديث","٩٢ سجل أخطاء قابل للنسخ","٩٣ مبتدئ ومحترف",
        "٩٤ تذكير موعد بث","٩٥ مكتبة أصوات تنبيه","٩٦ كل شيء جاهز"};
        chooseDlg("تحسينات إضافية ١٣–٩٦ وعلاج الفشل",items,w->{
            if(w==0){showChangelog();return;} moreAction(w+12);});}
    void unlockControl(Runnable after){
        inputDlg("قفل التحكم — أدخل الرقم السري","٤–٦ أرقام","",pin->{
            if(MoreImprovements.pinMatches(pin,getPreferences(MODE_PRIVATE).getString("pinHash",""))){
                controlLocked=false;toast("فُتح قفل التحكم");after.run();}
            else{toast("رقم سري خطأ");logError("محاولة فتح قفل برقم خطأ");}});}
    void moreAction(int n){
        String text=curText();
        switch(n){
        case 13: chooseDlg("ترجمة دون نت — قاموس عبارات بث محدود",MoreImprovements.LANG_LABELS,lang->{
            String tr=MoreImprovements.translate(text.isEmpty()?"أهلًا وسهلًا بكم":text,lang);
            if(tr==null)infoDlg("ترجمة دون نت","هذه العبارة ليست في القاموس المدمج المحدود، فلا أخمن ترجمتها. جرّب عبارة بث معروفة أو اكتب الترجمة يدويًا.");
            else addTextRegion(tr,1560,200,54,0x66000000,"none");});break;
        case 14: case 34: {String comment=assistInput!=null&&!assistInput.getText().toString().trim().isEmpty()
                ?assistInput.getText().toString():text;
            if(comment.isEmpty()){toast("الصق تعليق المشاهد في صندوق النص أو المساعد أولًا");break;}
            List<String> sug=MoreImprovements.replySuggestions(comment);
            chooseDlg(n==34?"جيم يقترح — راجع قبل العرض، لا إرسال تلقائي":"ردود مقترحة — راجع قبل العرض",
                sug.toArray(new String[0]),w->{assistQueue.clear();assistQueue.add(sug.get(w));
                    toast("الاقتراح بانتظار موافقتك: "+sug.get(w));});}break;
        case 15: case 41: {String[] seg=new String[MoreImprovements.SEGMENTS.length];
            for(int i=0;i<seg.length;i++)seg[i]=MoreImprovements.SEGMENTS[i]+" — "+MoreImprovements.SEGMENT_MIN[i]
                +" دقائق"+(segmentsDone.contains(MoreImprovements.SEGMENTS[i])?" ✓":"");
            chooseDlg("فقرات البث — اضغط لبدء مؤقتها وعرضها",seg,w->{segmentIdx=w;
                segmentsDone.add(MoreImprovements.SEGMENTS[w]);saveMorePrefs();
                addTextRegion("فقرة: "+MoreImprovements.SEGMENTS[w],620,360,110,0xFF1E3A5F,"gold");
                startCountdown(MoreImprovements.SEGMENT_MIN[w]*60);});}break;
        case 16: inputDlg("لوحة أسئلة — سؤال في كل سطر","اكتب الأسئلة",String.join("\n",audienceQueue),in->{
            audienceQueue.clear();audienceQueue.addAll(MoreImprovements.parseLines(in));saveMorePrefs();
            if(!audienceQueue.isEmpty())addTextRegion("❓ "+audienceQueue.get(0),420,560,92,0xFF1E3A5F,"gold");});break;
        case 17: chooseDlg("إيموجي وملصقات — الحجم الحالي "+stickerSize,MoreImprovements.EMOJIS,w->{
            try{JSONObject r=region("sticker",390,700,300,300,MoreImprovements.EMOJIS[w],stickerSize);
                r.put("anim","bounce");r.put("z",regions().length());regions().put(r);}catch(Exception e){}
            stickerSize=MoreImprovements.nextStickerSize(stickerSize);refresh();pushScene();});break;
        case 18: {String[] opts=new String[MoreImprovements.FRAME_LABELS.length+MoreImprovements.LOGO_CORNERS.length];
            System.arraycopy(MoreImprovements.FRAME_LABELS,0,opts,0,MoreImprovements.FRAME_LABELS.length);
            for(int i=0;i<MoreImprovements.LOGO_CORNERS.length;i++)opts[MoreImprovements.FRAME_LABELS.length+i]="شعار WALIBRA "+MoreImprovements.LOGO_CORNERS[i];
            chooseDlg("إطار وشعار في زاوية",opts,w->{JSONObject s=sel();
                if(w<MoreImprovements.FRAME_IDS.length){if(s!=null)try{s.put("frame",MoreImprovements.FRAME_IDS[w]);}catch(Exception e){}}
                else{int[] pos=MoreImprovements.logoPos(w-MoreImprovements.FRAME_IDS.length,STAGE_W,STAGE_H);
                    try{JSONObject r=region("text",pos[0],pos[1],300,80,"WALIBRA",44);r.put("z",99);regions().put(r);}catch(Exception e){}}
                refresh();pushScene();});}break;
        case 19: chooseDlg("موسيقى خلفية هادئة بمستوى منخفض",MoreImprovements.BG_MUSIC_LABELS,w->{
            playAssetSound(MoreImprovements.BG_MUSIC[w],true,true);musicVolume=MoreImprovements.BG_MUSIC_VOLUME;
            ui.postDelayed(()->{try{if(music!=null)music.setVolume(musicVolume,musicVolume);}catch(Exception e){}},400);
            toast("موسيقى منخفضة تحت النطق");});break;
        case 20: infoDlg("ملخص بث نصي",MoreImprovements.liveSummary(
            BroadcastImprovements.report(liveStartMs,System.currentTimeMillis(),liveLog,scenesSent,phrasesShown,emergencyCount,connected&&approved),moments));break;
        case 21: infoDlg("وضع تدريب — بث تجريبي دون تيك توك",String.join("\n",MoreImprovements.TRAINING_STEPS)
            +"\n\nجرّب هنا بأمان: لا شيء يصل لجمهور حتى تفتح تيك توك بنفسك.");
            if(role==Role.NONE)startSingle();break;
        case 22: case 91: {String[] opts={"انسخ النسخة الاحتياطية","استعد من الحافظة","صدّر إلى ملف","استورد من ملف"};
            chooseDlg(n==91?"نسخة احتياطية قبل تحديث — "+MoreImprovements.preUpdateNote():"نسخ احتياطي إعدادات ومشاهد",opts,w->{
                if(w==0)copyText(backupJson());
                else if(w==1){try{ClipboardManager cm=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    restoreBackupJson(cm.getPrimaryClip().getItemAt(0).getText().toString());}catch(Exception e){toast("لا نسخة في الحافظة");}}
                else if(w==2){Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("application/json");
                    i.putExtra(Intent.EXTRA_TITLE,MoreImprovements.exportFileName("backup"));startActivityForResult(i,83);}
                else{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");startActivityForResult(i,84);}});}break;
        case 23: infoDlg("تنبيه انقطاع وإعادة ربط سريع",MoreImprovements.reconnectAdvice(connected&&approved,TransferEngine.isValidIpv4(localIp()))
            +"\nالجودة الآن: "+MoreImprovements.qualityDot(qualityNow()));
            if(!(connected&&approved))retryConnect();break;
        case 24: case 70: {String hash=getPreferences(MODE_PRIVATE).getString("pinHash","");
            boolean bioHw=false,bioEnrolled=false;
            try{android.hardware.biometrics.BiometricManager bm=(android.hardware.biometrics.BiometricManager)getSystemService(BIOMETRIC_SERVICE);
                int can=bm==null?android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE:bm.canAuthenticate();
                bioHw=can!=android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE;
                bioEnrolled=can==android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS;}catch(Exception e){}
            String note=MoreImprovements.biometricNote(bioHw,bioEnrolled);
            if(hash.isEmpty())inputDlg("قفل تحكم — اختر رقمًا سريًا ٤–٦ أرقام\n"+note,"الرقم السري","",pin->{
                if(!MoreImprovements.validPin(pin)){toast("الرقم يجب أن يكون ٤–٦ أرقام");return;}
                getPreferences(MODE_PRIVATE).edit().putString("pinHash",MoreImprovements.pinHash(pin)).apply();
                toast("حُفظ الرقم السري بصمته فقط");});
            else chooseDlg("قفل التحكم\n"+note,new String[]{"اقفل التحكم الآن","غيّر الرقم السري","أزل القفل"},w->{
                if(w==0){controlLocked=true;toast("قُفل التحكم — افتحه من التحسينات");}
                else if(w==1)unlockControl(()->inputDlg("رقم سري جديد","٤–٦ أرقام","",pin->{
                    if(MoreImprovements.validPin(pin)){getPreferences(MODE_PRIVATE).edit()
                        .putString("pinHash",MoreImprovements.pinHash(pin)).apply();toast("غُيّر الرقم السري");}}));
                else unlockControl(()->{getPreferences(MODE_PRIVATE).edit().remove("pinHash").apply();toast("أُزيل القفل");});});}break;
        case 25: chooseDlg("ربط بنقطة اتصال وبدائل — أندرويد يطلب تفعيل النقطة من إعداداته",
            MoreImprovements.LINK_FALLBACKS,w->{
                if(w==0){try{startActivity(new Intent("android.settings.TETHER_SETTINGS"));}
                    catch(Exception e){try{startActivity(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS));}catch(Exception e2){toast("افتح إعدادات نقطة الاتصال يدويًا");}}}
                else if(w==2){if(role==Role.RECEIVER)wifiDirectReceiver();else wifiDirectSender();}
                else showConnectionDoctor();});break;
        case 26: case 62: {String q=MoreImprovements.adaptiveQuality(rttMs(),linkBps,saverMode);
            try{scene.put("videoQuality",q);}catch(Exception e){}
            infoDlg("جودة فيديو تتكيف مع الاتصال","الجودة المقترحة الآن: "+q+"\n"+MoreImprovements.autoVideoAction(q)
                +"\nزمن الرد: "+lastRtt+" — السرعة: "+linkBps);
            if(q.startsWith("خفيفة")&&videoFile!=null&&videoFile.exists())compressAndSend(videoFile);}break;
        case 27: {String[] opts={"الصوت قبل الصورة ٣ ثوانٍ","الصوت قبل الصورة ثانية","معًا","الصورة قبل الصوت ثانية","الصورة قبل الصوت ٣ ثوانٍ"};
            int[] vals={3,1,0,-1,-3};
            chooseDlg("تقديم صوت أو صورة — الحالي: "+MoreImprovements.avOffsetLabel(avOffsetSec),opts,w->{
                avOffsetSec=MoreImprovements.clampAvOffset(vals[w]);saveUiPrefs();
                toast(MoreImprovements.avOffsetLabel(avOffsetSec));});}break;
        case 28: case 58: {String last=getPreferences(MODE_PRIVATE).getString("lastScene","");
            if(last.isEmpty())toast("لا مشهد محفوظ بعد");
            else try{JSONObject ls=sanitizeScene(new JSONObject(last));
                if(ls!=null){scene=ls;selected=0;refresh();pushScene();toast("استُعيد آخر مشهد");}}catch(Exception e){toast("تعذرت الاستعادة");}}break;
        case 29: case 66: inputDlg("بحث سريع في أزرار وعبارات ومشاهد","اكتب كلمة","",q->{
            List<String> all=new ArrayList<>(buttonActions().keySet());
            all.addAll(Arrays.asList(BroadcastImprovements.PHRASES));all.addAll(phrases);
            JSONObject sc=savedScenes();Iterator<String> it=sc.keys();while(it.hasNext())all.add("مشهد: "+it.next());
            List<String> hits=MoreImprovements.searchAll(q,all);
            if(hits.isEmpty()){toast("لا نتائج");return;}
            chooseDlg("نتائج البحث",hits.toArray(new String[0]),w->{String hit=hits.get(w);
                if(buttonActions().containsKey(hit))buttonActions().get(hit).run();
                else if(hit.startsWith("مشهد: "))showSavedScenes();
                else speakMode(hit,true,false);});});break;
        case 30: case 76: {List<String> user=MoreImprovements.parseLines(getPreferences(MODE_PRIVATE).getString(n==76?"favorites":"shortcuts",""));
            List<String> ordered=n==76?MoreImprovements.favoritesFirst(user,new ArrayList<>(buttonActions().keySet()))
                :MoreImprovements.shortcutsFirst(user,Arrays.asList(BroadcastImprovements.PHRASES));
            String[] opts=new String[ordered.size()+1];opts[0]=n==76?"+ ثبّت زرًا في المفضلة":"+ أضف اختصار عبارة";
            for(int i=0;i<ordered.size();i++)opts[i+1]=ordered.get(i);
            chooseDlg(n==76?"مفضلة أعلى الشاشة":"اختصارات عباراتي أولًا",opts,w->{
                if(w==0)inputDlg(opts[0],"اكتب الاسم","",in->{if(in.trim().isEmpty())return;
                    if(n==76){favorites.add(in.trim());saveMorePrefs();}
                    else{String old=getPreferences(MODE_PRIVATE).getString("shortcuts","");
                        getPreferences(MODE_PRIVATE).edit().putString("shortcuts",old+"\n"+in.trim()).apply();}
                    toast("حُفظ في الأعلى");});
                else{String hit=ordered.get(w-1);
                    if(buttonActions().containsKey(hit))buttonActions().get(hit).run();else speakMode(hit,true,false);}});}break;
        case 31: infoDlg("بطارية الجوالين",MoreImprovements.batteryWarning(batteryHere(),
            MoreImprovements.parseBattery(receiverStatus))+"\nهذا الجوال: "+batteryHere()+"٪ — المستقبل: "+receiverStatus
            +"\n"+MoreImprovements.heatAdvice(tempHere()));break;
        case 32: case 71: saverMode=!saverMode;saveUiPrefs();
            if(saverMode){perfMode="خفيف";try{scene.put("bgAnim","none");}catch(Exception e){}stopMusic(true);refresh();pushScene();}
            infoDlg("توفير بيانات وبطارية",MoreImprovements.saverProfile(saverMode)+"\n"
                +String.join("\n",MoreImprovements.BATTERY_SAVERS));break;
        case 33: case 43: {NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            boolean granted=nm!=null&&nm.isNotificationPolicyAccessGranted();
            boolean active=nm!=null&&nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL;
            String note=MoreImprovements.dndNote(granted,active);
            chooseDlg((n==43?"لا إزعاج للمرسل":"كتم إشعارات أثناء البث")+"\n"+note,
                new String[]{"فعّل عدم الإزعاج","أوقف عدم الإزعاج","افتح إذن أندرويد"},w->{
                if(w==2){try{startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));}catch(Exception e){toast("افتح إعدادات عدم الإزعاج يدويًا");}}
                else if(!granted)toast("امنح الإذن من أندرويد أولًا — التطبيق لا يكتم وحده");
                else try{nm.setInterruptionFilter(w==0?NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    :NotificationManager.INTERRUPTION_FILTER_ALL);toast(w==0?"فُعّل عدم الإزعاج":"أُوقف عدم الإزعاج");}
                    catch(Exception e){toast("تعذر تغيير عدم الإزعاج");}});}break;
        case 35: case 50: {if(audienceQueue.isEmpty()){
                inputDlg("أسئلة جمهور — سؤال في كل سطر","الصق الأسئلة","",in->{
                    audienceQueue.addAll(MoreImprovements.parseLines(in));saveMorePrefs();
                    if(vibrateOn)vibrate(MoreImprovements.vibrateMs("question"));
                    toast("جُمعت "+audienceQueue.size()+" أسئلة");});break;}
            String q=audienceQueue.remove(0);saveMorePrefs();
            addTextRegion("❓ "+q,420,560,92,0xFF1E3A5F,"gold");
            toast("بقي "+audienceQueue.size()+" أسئلة");}break;
        case 36: chooseDlg("شاشة انتظار بعدّ تنازلي",new String[]{"٣٠ ثانية","٦٠ ثانية","٥ دقائق"},w->{
            int sec=new int[]{30,60,300}[w];
            addTextRegion(MoreImprovements.waitingText(sec),620,420,96,NAVY,"gold");startCountdown(sec);});break;
        case 37: {String t=text.isEmpty()?"أهلًا وسهلًا بكم في بثّنا الصامت":text;
            try{JSONObject r=region("character",290,520,500,500,t,60);
                r.put("expr",MoreImprovements.characterExpr(t));r.put("z",regions().length());
                regions().put(r);selected=regions().length()-1;}catch(Exception e){}
            refresh();speakMode(t,true,true);
            toast("شخصية متحركة تتكلم بصوت اصطناعي دون وجه حقيقي");}break;
        case 38: {String[] parts=MoreImprovements.cardParts(text);
            applyCardScene(parts[0],parts[1],MoreImprovements.cardBg(text));}break;
        case 39: inputDlg("إبراز اسم مشاهد","اسم المشاهد",text,name->{
            addTextRegion(MoreImprovements.viewerHighlight(name,true),620,360,110,0xFF14532D,"gold");
            playAssetSound("success.ogg",false,true);});break;
        case 40: chooseDlg("مؤثرات صوتية خفيفة",MoreImprovements.EFFECT_LABELS,
            w->playAssetSound(MoreImprovements.EFFECT_FILES[w],false,true));break;
        case 42: infoDlg("تذكير فقرات",MoreImprovements.segmentReminder(segmentsDone));break;
        case 44: vibrateOn=!vibrateOn;saveUiPrefs();
            toast(vibrateOn?"اهتزاز خفيف عند سؤال أو انقطاع: مفعّل":"الاهتزاز موقف");
            if(vibrateOn)vibrate(MoreImprovements.vibrateMs("question"));break;
        case 45: chooseDlg("ألوان واجهة محفوظة",MoreImprovements.THEME_LABELS,w->{themeIdx=w;saveUiPrefs();
            if(role==Role.NONE)showHome();else if(panel!=null)buildPanel();});break;
        case 46: autoFontOn=!autoFontOn;saveUiPrefs();{JSONObject s=sel();
            if(s!=null)try{s.put("size",MoreImprovements.autoFontSize(s.optString("text")));}catch(Exception e){}
            refresh();pushScene();toast(autoFontOn?"خط أكبر تلقائيًا بحسب طول النص: مفعّل":"الخط التلقائي موقف");}break;
        case 47: {boolean hasImg=false;for(int i=0;i<regions().length();i++)
                if(!regions().optJSONObject(i).optString("img").isEmpty())hasImg=true;
            String t=text.isEmpty()?"أهلًا بكم في بثّنا الصامت":text;
            addTextRegion(t,1420,300,MoreImprovements.autoFontSize(t),0xAA0B1F3A,"gold");
            if(avOffsetSec>0){speakMode(t,false,true);ui.postDelayed(this::pushScene,avOffsetSec*1000L);}
            else if(avOffsetSec<0){pushScene();ui.postDelayed(()->speakMode(t,false,true),-avOffsetSec*1000L);}
            else speakMode(t,false,true);
            toast(MoreImprovements.combinedNote(hasImg,true,true));}break;
        case 48: if(lastShownText.isEmpty()){pushScene();toast("كُرر آخر مشهد");}
            else speakMode(lastShownText,true,true);break;
        case 49: chooseDlg("مساعد عبارات حسب الموضوع قبل البدء",MoreImprovements.TOPICS,w->{
            List<String> ps=MoreImprovements.topicPhrases(MoreImprovements.TOPICS[w]);
            chooseDlg("عبارات "+MoreImprovements.TOPICS[w]+" — راجع قبل العرض",ps.toArray(new String[0]),
                x->speakMode(ps.get(x),true,false));});break;
        case 51: applyCardScene("أهلًا بالجدد 🌟","تابعوا الحساب واكتبوا من أين تتابعوننا",0xFF14532D);break;
        case 52: {String[] opts={MoreImprovements.goalProgress(goalName,goalDone,goalTarget),
                "زد التقدم واحدًا","حدد هدفًا جديدًا"};
            chooseDlg("أهداف بث — للمرسل فقط لا تظهر للمشاهدين",opts,w->{
                if(w==1){goalDone++;saveMorePrefs();toast(MoreImprovements.goalProgress(goalName,goalDone,goalTarget));}
                else if(w==2)inputDlg("هدف جديد: الاسم|العدد","مثال: متابعون|١٠٠","",in->{
                    String[] p=in.split("\\|");goalName=p[0].trim();goalDone=0;
                    try{goalTarget=Integer.parseInt(p.length>1?p[1].trim().replaceAll("[^0-9]",""):"10");}catch(Exception e){goalTarget=10;}
                    saveMorePrefs();toast(MoreImprovements.goalProgress(goalName,goalDone,goalTarget));});});}break;
        case 53: infoDlg("طول الصمت",MoreImprovements.silenceAdvice(System.currentTimeMillis()-lastShowMs));break;
        case 54: {String[] opts={"احفظ اللحظة الحالية","اعرض أفضل اللحظات"};
            chooseDlg("أفضل لحظات نصيًا",opts,w->{
                if(w==0){String m=lastShownText.isEmpty()?(liveLog.isEmpty()?"لحظة بث":liveLog.get(liveLog.size()-1)):lastShownText;
                    moments.add(m);saveMorePrefs();toast("حُفظت اللحظة");}
                else infoDlg("أفضل اللحظات",moments.isEmpty()?"لا لحظات بعد":String.join("\n",moments));});}break;
        case 55: {addGallery();
            String cap=text.isEmpty()?"قصتنا اليوم":text;
            addTextRegion(MoreImprovements.storyCaption(storyIdx,Math.max(1,audienceQueue.size()),cap),
                1560,220,62,0xAA0B1F3A,"none");storyIdx++;
            speakMode(cap,false,true);
            toast("قصص صور متتابعة: أضف صورًا للمعرض وستتبدل كل ٤ ثوانٍ مع نص وصوت");}break;
        case 56: try{scene.put("bg",0xFF14532D);scene.put("bgImg","");
            JSONArray r=new JSONArray();
            JSONObject draw=region("draw",40,220,1000,1250,"",60);draw.put("z",0);r.put(draw);
            JSONObject cap=region("text",60,1520,960,240,text.isEmpty()?"سبورة الشرح: ارسم واكتب هنا":text,68);
            cap.put("z",1);r.put(cap);scene.put("regions",r);selected=0;drawMode=true;}catch(Exception e){}
            refresh();pushScene();toast("سبورة شرح تظهر للمشاهدين — ارسم على المعاينة");break;
        case 57: infoDlg("مؤشر جودة اتصال",MoreImprovements.qualityDot(qualityNow())
            +"\nزمن الرد: "+lastRtt+"\n"+MoreImprovements.reconnectAdvice(connected&&approved,TransferEngine.isValidIpv4(localIp())));break;
        case 59: {String report=MoreImprovements.liveSummary(BroadcastImprovements.report(liveStartMs,
                System.currentTimeMillis(),liveLog,scenesSent,phrasesShown,emergencyCount,connected&&approved),moments);
            new AlertDialog.Builder(this).setTitle("مشاركة تقرير بث — بموافقتك فقط")
            .setMessage(report).setPositiveButton("شارك الآن",(d,w)->{
                Intent i=new Intent(Intent.ACTION_SEND);i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT,report);startActivity(Intent.createChooser(i,"مشاركة تقرير البث"));})
            .setNegativeButton("لا تشارك",null).show();}break;
        case 60: {String t=text.isEmpty()?"أهلًا وسهلًا بكم في بثّنا الصامت":text;
            infoDlg("سماع العبارة قبل عرضها",MoreImprovements.previewNote()+"\n\n"+t);
            if(soundAllowedNow())speakLocal(MoreImprovements.numberWords(t));
            else toast("مسار الصوت صامت أو طوارئ: لا سماع الآن");}break;
        case 61: {String t=MoreImprovements.numberWords(text.isEmpty()?"أهلًا بكم، كيف الحال؟ نبدأ الآن":text);
            infoDlg("نطق أوضح بوقفات طبيعية",MoreImprovements.speechPauses(t)
                +"\n\nجمل: "+MoreImprovements.speechChunks(t).size());
            speakMode(t,true,true);}break;
        case 63: {String t=MoreImprovements.tashkeel(text);
            if(textInput!=null)textInput.setText(t);
            chooseDlg("تشكيل جزئي بقاموس وخطوط عرض أجمل",new String[]{"Cairo","Almarai","Amiri Bold","Aref Ruqaa","El Messiri","Scheherazade"},
            w->{JSONObject s=sel();if(s!=null)try{s.put("font",MoreImprovements.DISPLAY_FONTS[w]);
                s.put("text",t);s.put("size",MoreImprovements.autoFontSize(t));}catch(Exception e){}
                refresh();pushScene();toast("تشكيل جزئي لا كامل لكل كلمة");});}break;
        case 64: {JSONObject s=sel();
            if(s==null||s.optString("img").isEmpty()){toast("اختر منطقة صورة فيها صورة أولًا");break;}
            String[] opts=new String[MoreImprovements.IMAGE_FILTERS.length+2];
            opts[0]="قص مربع";opts[1]="تكبير الصورة";
            System.arraycopy(MoreImprovements.IMAGE_FILTERS,0,opts,2,MoreImprovements.IMAGE_FILTERS.length);
            chooseDlg("قص وتكبير وفلتر صورة بضغطة",opts,w->{
                if(w==0)processImage(false);
                else if(w==1){float z=1f;try{z=(float)s.optDouble("zoom",1);}catch(Exception e){}
                    float nz=MoreImprovements.nextZoom(z);
                    try{s.put("zoom",nz);s.put("w",clamp((int)(960*nz),100,STAGE_W));s.put("h",clamp((int)(900*nz),100,STAGE_H));}catch(Exception e){}
                    refresh();pushScene();toast("تكبير ×"+nz);}
                else{try{s.put("filter",MoreImprovements.IMAGE_FILTERS[w-2]);}catch(Exception e){}
                    refresh();pushScene();toast("فلتر: "+MoreImprovements.IMAGE_FILTERS[w-2]
                        +" (يُحفظ مع المشهد؛ تطبيقه البصري الكامل جزئي)");}});}break;
        case 65: {String ip=getPreferences(MODE_PRIVATE).getString("lastIp","");
            infoDlg("تذكّر الجوال الثاني",MoreImprovements.rememberedPeer(ip)
                +"\nعند عودته بنفس الشبكة يبحث عنه المستقبل وحده ويقترن بالجلسة.");
            if(role==Role.RECEIVER)retryConnect();}break;
        case 67: {JSONObject all=savedScenes();List<String> names=new ArrayList<>();
            Iterator<String> it=all.keys();while(it.hasNext())names.add(it.next());
            if(names.isEmpty()){toast("احفظ مشهدًا أولًا ثم انسخه");break;}
            chooseDlg("نسخ مشهد وتعديله",names.toArray(new String[0]),w->{
                try{all.put(MoreImprovements.copySceneName(names.get(w)),all.optString(names.get(w)));
                    getPreferences(MODE_PRIVATE).edit().putString("savedScenes",all.toString()).apply();
                    toast("نُسخ المشهد — افتح النسخة وعدّلها");}catch(Exception e){}});}break;
        case 68: {List<String> qs=new ArrayList<>();
            try{JSONArray arr=quiz().optJSONArray("questions");
                if(arr!=null)for(int i=0;i<arr.length();i++)qs.add(arr.optJSONObject(i).optString("q"));}catch(Exception e){}
            if(qs.isEmpty())qs.addAll(audienceQueue);
            List<String> vis=MoreImprovements.visibleQuestions(qs,answeredQ,true);
            if(vis.isEmpty()){toast("لا أسئلة غير مجابة");break;}
            chooseDlg("أسئلة مرتبة — المجاب مخفي، اضغط للإجابة والعرض",vis.toArray(new String[0]),w->{
                answeredQ.add(qs.indexOf(vis.get(w)));
                addTextRegion("❓ "+vis.get(w),420,560,92,0xFF1E3A5F,"gold");});}break;
        case 69: {List<Integer> rtts=new ArrayList<>();
            for(String x:rttSamples)try{rtts.add(Integer.parseInt(x));}catch(Exception e){}
            infoDlg("رسم جودة اتصال في التقرير",MoreImprovements.qualityChart(rtts)
                +"\nالجودة الآن: "+MoreImprovements.qualityDot(qualityNow()));}break;
        case 72: case 96: infoDlg(n==96?"كل شيء جاهز":"فحص سريع قبل البث",
            (n==96?MoreImprovements.allReady(connected&&approved,soundAllowedNow(),videoPrepared,batteryHere())
                :MoreImprovements.quickCheck(connected&&approved,batteryHere(),
                    MoreImprovements.parseBattery(receiverStatus),regions().length()>0))
            +"\nالجودة: "+MoreImprovements.qualityDot(qualityNow())
            +"\n"+MoreImprovements.heatAdvice(tempHere()));break;
        case 73: {boolean hasImg=false;for(int i=0;i<regions().length();i++)
                if(!regions().optJSONObject(i).optString("img").isEmpty())hasImg=true;
            String t=text.isEmpty()?"أهلًا بكم في بثّنا الصامت":text;final boolean hi=hasImg;
            new AlertDialog.Builder(this).setTitle("معاينة صوت وصورة معًا قبل الإرسال")
            .setMessage(MoreImprovements.previewSummary(t,hi,true))
            .setPositiveButton("اعرض الآن",(d,w)->speakMode(t,true,true))
            .setNeutralButton("اسمع فقط",(d,w)->{if(soundAllowedNow())speakLocal(t);})
            .setNegativeButton("إلغاء",null).show();}break;
        case 74: undoScene();toast(MoreImprovements.undoNote(!undoStack.isEmpty(),!redoStack.isEmpty()));break;
        case 75: redoScene();toast(MoreImprovements.undoNote(!undoStack.isEmpty(),!redoStack.isEmpty()));break;
        case 77: {String lvl=MoreImprovements.alertLevel(connected&&approved,batteryHere());
            if(status!=null)status.setBackgroundColor(MoreImprovements.alertColor(lvl));
            infoDlg("ألوان تنبيه","الحالة: "+("red".equals(lvl)?"🔴 أحمر — عالج الاتصال أو البطارية"
                :"yellow".equals(lvl)?"🟡 أصفر — انتبه للبطارية":"🟢 أخضر — كل شيء مقبول"));}break;
        case 78: infoDlg("شرح قصير لكل قسم",MoreImprovements.sectionExplain(controlSection)
            +"\n\n"+String.join("\n",MoreImprovements.SECTION_MAP));break;
        case 79: oneHand=!oneHand;biggerButtons=oneHand;saveUiPrefs();
            if(panel!=null)buildPanel();toast(MoreImprovements.oneHandNote(oneHand));break;
        case 80: {boolean keep=(getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0;
            if(keep)getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            toast(keep?"قد تنطفئ الشاشة الآن":"منع إطفاء الشاشة أثناء البث مفعّل");}break;
        case 81: chooseDlg("سطوع عرض ثابت",new String[]{"هادئ ٤٠٪","متوسط ٧٠٪","عالٍ ١٠٠٪"},w->{
            float b=MoreImprovements.clampBrightness(new float[]{0.4f,0.7f,1f}[w]);
            WindowManager.LayoutParams lp=getWindow().getAttributes();lp.screenBrightness=b;
            getWindow().setAttributes(lp);toast("سطوع ثابت "+Math.round(b*100)+"٪ على هذا الجوال");});break;
        case 82: lastAutosaveMs=0;toast("حفظ تلقائي كل دقيقة مفعّل — آخر مشهد يُستعاد بعد إغلاق مفاجئ");break;
        case 83: moreAction(22);break;
        case 84: infoDlg("اختبار سريع صوت وفيديو ونص",MoreImprovements.quickAvTest(connected&&approved,!text.isEmpty()));
            addTextRegion("اختبار WALIBRA ✓ نص وصوت وفيديو",620,360,96,0xFF14532D,"gold");
            if(soundAllowedNow())tone();break;
        case 85: {boolean active=mediaSession!=null;
            chooseDlg("ساعة وسماعة بلوتوث\n"+MoreImprovements.bluetoothNote(active),
            new String[]{"فعّل جلسة الوسائط","أوقفها"},w->{
                if(w==0)setupMediaSession();else stopMediaSession();});}break;
        case 86: addTextRegion(MoreImprovements.clockDateText(new Date()),120,300,84,0xAA0B1F3A,"none");
            try{JSONObject r=region("clock",60,430,960,180,"",90);r.put("z",regions().length());regions().put(r);}catch(Exception e){}
            refresh();pushScene();break;
        case 87: inputDlg("عدّاد مشاهدة يدخله وليد","عدد المشاهدين الآن","",in->{
            int cnt=0;try{cnt=Integer.parseInt(in.replaceAll("[^0-9]",""));}catch(Exception e){}
            addTextRegion(MoreImprovements.viewerCountText(cnt),120,180,72,0xAA0B1F3A,"none");});break;
        case 88: senderAlert=!senderAlert;saveMorePrefs();toast(MoreImprovements.senderAlertNote(senderAlert));break;
        case 89: try{scene.put("lock",true);scene.put("hideControl",true);}catch(Exception e){}
            if(status!=null&&role==Role.RECEIVER)status.setVisibility(View.GONE);
            refresh();pushScene();toast("إخفاء تحكم من شاشة العرض نهائيًا — الفتح بضغط مطوّل على المستقبل");break;
        case 90: try{scene.put("lockRotation",!scene.optBoolean("lockRotation"));}catch(Exception e){}
            if(scene.optBoolean("lockRotation"))
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            else setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            pushScene();toast(MoreImprovements.cleanDisplayNote(scene.optBoolean("lock"),scene.optBoolean("lockRotation")));break;
        case 92: infoDlg("سجل أخطاء واضح",MoreImprovements.errorLog(errorLog));break;
        case 93: beginnerMode=!beginnerMode;saveMorePrefs();
            toast(MoreImprovements.modeNote(beginnerMode));
            if(panel!=null)buildPanel();break;
        case 94: inputDlg("تذكير موعد بث: الموعد|الموضوع","مثال: اليوم ٩ مساءً|درس", "",in->{
            String[] p=in.split("\\|");
            String rem=MoreImprovements.liveReminder(p[0],p.length>1?p[1]:"");
            getPreferences(MODE_PRIVATE).edit().putString("liveReminder",rem).apply();
            infoDlg("تذكير موعد بث",rem);});break;
        case 95: chooseDlg("مكتبة أصوات تنبيه",MoreImprovements.ALERT_LABELS,
            w->playAssetSound(MoreImprovements.ALERT_SOUNDS[w],false,true));break;
        default: toast("تحسين "+n+" داخل القائمة");break;
        }
    }
    void setupMediaSession(){
        try{android.media.session.MediaSession ms=new android.media.session.MediaSession(this,"WALIBRA");
            ms.setCallback(new android.media.session.MediaSession.Callback(){
                @Override public boolean onMediaButtonEvent(Intent intent){
                    KeyEvent ke=intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if(ke!=null&&ke.getAction()==KeyEvent.ACTION_DOWN){
                        int code=ke.getKeyCode();
                        if(code==KeyEvent.KEYCODE_MEDIA_NEXT||code==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)playlistNext();
                        else if(code==KeyEvent.KEYCODE_MEDIA_PREVIOUS)toggleGate("emergency");
                        return true;}
                    return super.onMediaButtonEvent(intent);}
                @Override public void onPlay(){playlistNext();}
                @Override public void onPause(){toggleGate("break");}
                @Override public void onSkipToNext(){playlistNext();}
            });
            ms.setActive(true);mediaSession=ms;
            toast("جلسة وسائط نشطة: أزرار السماعة/الساعة المقترنة قد تصل بحسب أندرويد");
        }catch(Exception e){toast("تعذر تفعيل جلسة الوسائط على هذا الجهاز");logError("جلسة وسائط فاشلة");}}
    void stopMediaSession(){try{if(mediaSession!=null){
        ((android.media.session.MediaSession)mediaSession).setActive(false);
        ((android.media.session.MediaSession)mediaSession).release();mediaSession=null;}}catch(Exception e){}
        toast("أُوقفت جلسة الوسائط");}


}

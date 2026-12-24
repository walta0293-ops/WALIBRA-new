package com.walibra.local;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.speech.tts.TextToSpeech;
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
    boolean safeZones=false, locked=false;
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
    String soundPath = "د — بث صامت بصري";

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
    Handler ui = new Handler(Looper.getMainLooper());

    FrameLayout root; LinearLayout panel; StageView stage; VideoView videoView;
    TextView status; EditText textInput, codeInput, ipInput, quizQ, quizOpts, pyInput, assistInput;
    SeekBar seekX, seekY, seekW, seekH, seekSize;
    Button floatBtn;
    TextToSpeech tts; MediaPlayer music;
    File videoFile; String pendingVideoName = "";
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
        if (withPanel) {
            ScrollView sv = new ScrollView(this);
            panel = col(); panel.setBackgroundColor(0xF2FFFFFF); panel.setPadding(28, 28, 28, 28);
            sv.addView(panel);
            root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            floatBtn = bigBtn("إظهار / إخفاء التحكم", v -> sv.setVisibility(sv.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            root.addView(floatBtn, fp);
            buildPanel();
        } else {
            stage.setOnClickListener(v -> status.setVisibility(status.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        }
        setContentView(root);
        refresh();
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

    // ---------- sender panel ----------
    void buildPanel() {
        panel.removeAllViews();
        panel.addView(head(role == Role.SINGLE ? "وضع الجهاز الواحد" : "لوحة المرسل"));
        if (role == Role.SENDER) { panel.addView(qrView()); panel.addView(label("امسح QR بالمستقبل — يحمل العنوان والرمز وملح التشفير. الاتصال مشفّر AES-GCM.",14)); }
        if (role == Role.SENDER) panel.addView(label("رمز الاقتران: " + pairingCode + "   عنوان هذا الجهاز: " + localIp() + "\nعلى المستقبل: أدخل العنوان والرمز، ثم وافق هنا. الاتصال محلي دون نت.", 16));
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
        rx2.addView(btn("تراجع",v->{if(!undoStack.isEmpty()){redoStack.add(scene.toString()); try{scene=sanitizeScene(new JSONObject(undoStack.remove(undoStack.size()-1)));}catch(Exception e){} refresh(); pushScene();}}));
        rx2.addView(btn("حفظ نسخة للتراجع",v->{undoStack.add(scene.toString()); toast("حُفظت نسخة");}));
        rx2.addView(btn("قلوب/تصفيق",v->{try{scene.put("effect","❤️ 👏 ⭐"); scene.put("effectAt",System.currentTimeMillis());}catch(Exception e){} refresh(); pushScene();}));
        panel.addView(rx2);
        LinearLayout rx3=row();
        rx3.addView(btn("شريط داعمين",v->{try{JSONObject r=region("ticker",0,1680,1080,170,"شكرًا للداعمين: "+textInput.getText(),56); r.put("bg",0xFF7C3AED); regions().put(r);}catch(Exception e){} refresh(); pushScene();}));
        rx3.addView(btn("خلفية متحركة/لون",v->{int[] bgs={NAVY,0xFF111827,0xFF14532D,0xFF7C2D12,0xFF581C87}; try{scene.put("bg",bgs[(int)(System.currentTimeMillis()/1000)%bgs.length]);}catch(Exception e){} refresh(); pushScene();}));
        rx3.addView(btn("شكل هندسي",v->{addRegion("shape"); JSONObject s2=sel(); String[] sh={"round","circle"}; try{s2.put("shape",sh[(int)(System.currentTimeMillis()/1000)%2]);}catch(Exception e){} refresh();}));
        rx3.addView(btn("سبورة",v->{try{scene.put("bg",0xFF14532D); JSONObject r=region("draw",40,200,1000,1400,"",60); regions().put(r); selected=regions().length()-1; drawMode=true;}catch(Exception e){} refresh(); pushScene();}));
        panel.addView(rx3);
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
    void setSel(String k, int v) { JSONObject s = sel(); if (s != null) try { s.put(k, v); } catch (Exception e) {} refresh(); }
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
                default:
                    r.put(region("text", 60, 650, 960, 500, "نعود بعد لحظات", 110));
                    r.put(region("character", 290, 1150, 500, 500, "", 60));
            }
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
                case "timer": quizTimerSec = q.optInt("timer", 30); quizTimerRun = true; break;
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
    void applyVideo() {
        if (videoView == null || videoFile == null || !videoFile.exists()) return;
        JSONObject v = scene.optJSONObject("video"); if (v == null) return;
        ui.post(() -> {
            boolean newFile = !videoFile.getAbsolutePath().equals(lastVideoPath);
            if (videoView.getVisibility() != View.VISIBLE || newFile) {
                lastVideoPath = videoFile.getAbsolutePath(); lastVideoSeek = -1;
                videoView.setVisibility(View.VISIBLE);
                videoView.setVideoPath(videoFile.getAbsolutePath());
                videoView.setOnPreparedListener(mp -> {
                    mp.setLooping(v.optBoolean("loop"));
                    try { mp.setPlaybackParams(mp.getPlaybackParams().setSpeed((float) v.optDouble("speed", 1))); } catch (Exception e) {}
                    mp.setVolume(v.optBoolean("muted") ? 0 : 1, v.optBoolean("muted") ? 0 : 1);
                    if (v.optBoolean("playing")) videoView.start();
                });
            }
            int w = root.getWidth(), h = root.getHeight();
            float sc = Math.min(w / (float) STAGE_W, h / (float) STAGE_H);
            JSONObject vr=null; JSONArray rr=regions();
            for(int i=0;i<rr.length();i++) if("video".equals(rr.optJSONObject(i).optString("type"))) vr=rr.optJSONObject(i);
            int vx=vr==null?60:vr.optInt("x"), vy=vr==null?520:vr.optInt("y"), vw0=vr==null?960:vr.optInt("w"), vh0=vr==null?760:vr.optInt("h");
            int vw=(int)(vw0*sc), vh=(int)(vh0*sc);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.max(10,vw), Math.max(10,vh));
            p.leftMargin=(int)((w-STAGE_W*sc)/2+vx*sc); p.topMargin=(int)((h-STAGE_H*sc)/2+vy*sc);
            videoView.setLayoutParams(p);
            if (v.optInt("pos") != lastVideoSeek) { lastVideoSeek = v.optInt("pos"); if (lastVideoSeek > 0) videoView.seekTo(lastVideoSeek); }
            if (v.optBoolean("playing")) videoView.start(); else videoView.pause();
        });
    }
    void speak(String t) {
        if (t == null || t.trim().isEmpty()) { toast("اكتب نصًا أولًا"); return; }
        if (soundPath.startsWith("د")) toast("المسار د صامت بصري: النص يظهر ولا يُدّعى وصول صوت");
        tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "walibra");
        sendJson(msg("speak", t));
    }
    void tone() {
        try { new ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 250); } catch (Exception e) {}
        sendJson(msg("tone", ""));
    }
    void cycleSoundPath(Button b) {
        String[] paths = {"أ — صوت داخلي عبر مشاركة الشاشة", "ب — صوت من جهاز البث", "ج — صوت عبر مكبر (معلن)", "د — بث صامت بصري"};
        int i = Arrays.asList(paths).indexOf(soundPath);
        soundPath = paths[(i + 1) % paths.length];
        b.setText("مسار الصوت: " + soundPath);
        if (soundPath.startsWith("ج")) toast("تحذير: صوت الغرفة قد يُسمع عبر المكبر");
    }
    void soundCheck() {
        String log = getPreferences(MODE_PRIVATE).getString("soundLog", "لا فحص مسجل بعد");
        new AlertDialog.Builder(this).setTitle("افحص صوت بثك")
            .setMessage("١ شغّل بثًا تجريبيًا خاصًا من المستقبل بمشاركة الشاشة الرسمية.\n٢ انطق نصًا من WALIBRA.\n٣ شاهد من جهاز ثالث: هل وصل الصوت؟\n\nالمسار الحالي: " + soundPath + "\nسجل التوافق: " + log + "\n\nلا يُسمى أي مسار «يصل إلى البث» قبل إثباته هنا على جهازك.")
            .setPositiveButton("وصل الصوت، سجّله", (d, w) -> getPreferences(MODE_PRIVATE).edit()
                .putString("soundLog", Build.MODEL + " / أندرويد " + Build.VERSION.RELEASE + " / " + soundPath + " = يعمل").apply())
            .setNegativeButton("لم يصل، سجّله", (d, w) -> getPreferences(MODE_PRIVATE).edit()
                .putString("soundLog", Build.MODEL + " / أندرويد " + Build.VERSION.RELEASE + " / " + soundPath + " = لا يعمل").apply())
            .setNeutralButton("إغلاق", null).show();
    }

    // ---------- character / assistant / python ----------
    void cycleExpr() {
        JSONObject s = sel();
        String[] ex = {"سعيد", "حزين", "متحمس", "يفكر", "ينام", "يضحك"};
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
                : t.contains("فكر") ? "يفكر" : t.contains("نام") || t.contains("نوم") ? "ينام"
                : t.contains("ضحك") ? "يضحك" : "سعيد";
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
        io.execute(() -> {
            String outText;
            try { outText = MiniPython.run(code); }
            catch (Throwable e) { outText = "خطأ: " + e.getMessage(); }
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

    // ---------- performance / preflight / export ----------
    void cyclePerf(Button b) {
        String[] m = {"خفيف", "متوازن", "كامل"};
        perfMode = m[(Arrays.asList(m).indexOf(perfMode) + 1) % m.length];
        b.setText("الأداء: " + perfMode);
        toast(perfMode.equals("خفيف") ? "وضع خفيف: مناطق أقل وانتقالات بسيطة" : "وضع " + perfMode);
    }
    void preflight() {
        new AlertDialog.Builder(this).setTitle("فحص قبل البث")
            .setMessage("على جهاز المستقبل:\n١ فعّل «عدم الإزعاج».\n٢ أخفِ معاينات الإشعارات.\n٣ ثبّت التطبيق (Pin) إن دعم جهازك.\n٤ اشحن الجهاز واخفض السطوع لبث طويل.\n٥ جرّب «افحص صوت بثك» قبل البث لا أثناءه.\n\nWALIBRA لا يستطيع منع إشعارات أندرويد بنفسه، فهذا إرشاد صادق لا ادعاء منع.")
            .setPositiveButton("تم", null).show();
    }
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
        setStatus("مرسل — بانتظار المستقبل على الشبكة المحلية");
        io.execute(() -> {
            try {
                server = new ServerSocket(PORT);
                while (role == Role.SENDER && !destroyed) {
                    Socket s = server.accept();
                    io.execute(() -> handlePeer(s, true));
                }
            } catch (Exception e) { setStatus("تعذر فتح منفذ الاتصال المحلي"); }
        });
    }
    void startReceiver() {
        role = Role.RECEIVER;
        LinearLayout l = col(); l.setPadding(48, 64, 48, 48); l.setBackgroundColor(Color.WHITE);
        l.addView(title("المستقبل", 36, NAVY));
        l.addView(label("١ شغّل نقطة اتصال أحد الهاتفين أو صلهما بنفس الواي فاي (دون نت).\n٢ أدخل عنوان المرسل ورمز الاقتران الظاهرين عنده.\n٣ وافق على المرسل عند ظهور رقم التحقق.", 17));
        ipInput = input("عنوان المرسل مثال 192.168.43.1", getPreferences(MODE_PRIVATE).getString("lastIp", ""));
        codeInput = input("رمز الاقتران ٦ أرقام", "");
        l.addView(ipInput); l.addView(codeInput);
        l.addView(bigBtn("امسح QR من المرسل", v -> {
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            try { startActivityForResult(i, 99); } catch (Exception e) { toast("لا كاميرا متاحة، أدخل يدويًا"); }
        }));
        l.addView(bigBtn("اتصل بالمرسل", v -> connectReceiver()));
        l.addView(bigBtn("رجوع", v -> showHome()));
        setContentView(l);
    }
    void connectReceiver() {
        stopReconnect = false;
        receiverIp = ipInput.getText().toString().trim();
        pairingCode = codeInput.getText().toString().trim();
        getPreferences(MODE_PRIVATE).edit().putString("lastIp", receiverIp).apply();
        buildStageUi(false);
        setStatus("جارٍ الاتصال بالمرسل محليًا…");
        io.execute(() -> {
            while (role == Role.RECEIVER && !stopReconnect && !destroyed) {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(receiverIp, PORT), 5000);
                    handlePeer(s, false);
                } catch (Exception e) {
                    setStatus("استراحة آمنة — إعادة اتصال تلقائية…");
                    try { Thread.sleep(2000); } catch (InterruptedException x) { return; }
                }
            }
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
                        setStatus("متصل — بانتظار المشهد المعتمد");
                    } else if (type.equals("reject")) {
                        stopReconnect = true; setStatus("رُفض الاقتران: " + m.optString("body") + " — صحّح الرمز وحاول من جديد"); break;
                    }
                    continue; // ignore everything else before approval
                }
                // Authenticated: enforce direction of each message type.
                if (isSender) {
                    if (type.equals("pong")) { lastPongMs = System.currentTimeMillis(); connected = true; }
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
                    case "ping": sendJson(msg("pong", "")); break;
                    case "speak": ui.post(() -> tts.speak(m.optString("body"), TextToSpeech.QUEUE_FLUSH, null, "w")); break;
                    case "tone": ui.post(this::toneLocal); break;
                    case "file_begin": {
                        String name = m.optString("body").toLowerCase(Locale.US);
                        String ext = name.endsWith(".mp3") ? ".mp3" : name.endsWith(".m4a") ? ".m4a"
                                : name.endsWith(".ogg") ? ".ogg" : ".mp4";
                        pendingVideoName = "media" + ext; // never trust peer path
                        videoFile = new File(getCacheDir(), "walibra_media" + ext);
                        try (FileOutputStream fos = new FileOutputStream(videoFile)) { /* truncate */ }
                        receivedFileBytes = 0; receivingFile = true;
                        setStatus("يستقبل ملفًا…");
                        break;
                    }
                    case "file_chunk": {
                        if (!receivingFile || videoFile == null) break;
                        byte[] data;
                        try { data = Base64.decode(m.optString("body"), Base64.DEFAULT); }
                        catch (Exception e) { receivingFile = false; break; }
                        receivedFileBytes += data.length;
                        if (receivedFileBytes > 120L * 1024 * 1024) { receivingFile = false; setStatus("رُفض ملف أكبر من 120MB"); break; }
                        try (FileOutputStream fos = new FileOutputStream(videoFile, true)) { fos.write(data); }
                        break;
                    }
                    case "file_done": {
                        if (!receivingFile) break;
                        receivingFile = false;
                        setStatus("وصل الملف وجاهز للعرض");
                        if (pendingVideoName.endsWith(".mp4")) { lastVideoPath = ""; applyVideo(); }
                        else playMusic(videoFile);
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
                try { scene.put("break", true); } catch (Exception e) {}
                refresh(); setStatus("استراحة آمنة — انقطع الاتصال، إعادة اتصال تلقائية");
            } else if (role == Role.SENDER && socket == s) setStatus("انقطع المستقبل — بانتظار عودته");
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
        setStatus("مقترن بالمستقبل — اعرض الآن");
        pushScene();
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
                    ui.post(() -> { StageView.customFont = Typeface.createFromFile(f); toast("استُورد خطك، اختر font=custom في المنطقة"); refresh(); });
                } else {
                    String ext = req == 2 ? ".mp4" : ".mp3";
                    File f = new File(getCacheDir(), "walibra_media_local" + ext);
                    copyUri(uri, f);
                    if (f.length() > 120L * 1024 * 1024) { toast("الملف أكبر من 120MB، اختر نسخة أخف"); return; }
                    videoFile = f;
                    ui.post(() -> {
                        try { scene.optJSONObject("video").put("name", f.getName()); scene.optJSONObject("video").put("playing", true); } catch (Exception e) {}
                        if (req == 3) playMusic(f); else applyVideo();
                    });
                    sendFile(f, "media" + ext);
                    ui.post(this::pushScene);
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
    void sendFile(File f, String name) {
        if (role != Role.SENDER || out == null) return;
        sendJson(msg("file_begin", name));
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[384 * 1024]; int n; long sent = 0;
            while ((n = fis.read(buf)) > 0) {
                sendJson(msg("file_chunk", Base64.encodeToString(Arrays.copyOf(buf, n), Base64.NO_WRAP)));
                sent += n;
                setStatus("يرسل الملف… " + (sent * 100 / Math.max(1, f.length())) + "%");
            }
        } catch (Exception e) {}
        sendJson(msg("file_done", name));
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
            if (role == Role.SENDER && connected) sendJson(msg("ping", ""));
            if (role == Role.RECEIVER && approved && System.currentTimeMillis() - lastPongMs > 4000) {
                approved = false;
                try { scene.put("break", true); } catch (Exception e) {}
                setStatus("استراحة آمنة — فقد الاتصال");
                try { if (socket != null) socket.close(); } catch (Exception e) {} // triggers reconnect loop
            }
            if (quizTimerRun && quizTimerSec > 0) {
                quizTimerSec--;
                try { quiz().put("timerLeft", quizTimerSec); } catch (Exception e) {}
                if (quizTimerSec == 0) { quizTimerRun = false; quizCmd("reveal"); }
                else if (role == Role.SENDER) pushScene();
            }
            refresh();
        } catch (Exception e) {}
        if (!destroyed) ui.postDelayed(this::tick, 1000);
    }
    void refresh() { ui.post(() -> { if (stage != null) stage.invalidate(); }); }

    @Override protected void onDestroy() {
        destroyed = true; role = Role.NONE;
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
            if(!fx.isEmpty() && System.currentTimeMillis()-scene.optLong("effectAt")<4000)
                drawText(cv,fx,60,300,960,300,150,GOLD,"sans");
            cv.restore();
        }
        void drawRegion(Canvas cv, JSONObject r) {
            int x = r.optInt("x"), y = r.optInt("y"), w = r.optInt("w"), h = r.optInt("h");
            String type = r.optString("type");
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (r.optInt("bg") != 0) {
                p.setColor(r.optInt("bg"));
                cv.drawRoundRect(x, y, x + w, y + h, 36, 36, p);
            }
            switch (type) {
                case "shape":
                    p.setColor(r.optInt("bg") != 0 ? r.optInt("bg") : SKY);
                    if (r.optString("shape").equals("circle")) cv.drawOval(x, y, x + w, y + h, p);
                    else cv.drawRoundRect(x, y, x + w, y + h, 48, 48, p);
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
                    p.setColor(GOLD); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(10); p.setStrokeCap(Paint.Cap.ROUND);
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
                case "poll": drawText(cv,r.optString("text"),x,y,w,h,r.optInt("size",60),Color.WHITE,r.optString("font")); break;
                case "wheel": { p.setColor(GOLD); cv.drawCircle(x+w/2,y+h/2,Math.min(w,h)/2-10,p); drawText(cv,r.optString("text"),x,y,w,h,64,NAVY,"sans"); break; }
                case "counter": {
                    long t = Math.max(0, 60 - (System.currentTimeMillis() - sceneStartMs) / 1000);
                    drawText(cv, String.valueOf(t), x, y, w, h, r.optInt("size", 200), GOLD, "sans");
                    break;
                }
                case "ticker": {
                    long off = (System.currentTimeMillis() / 12) % (w + 900);
                    drawText(cv, r.optString("text"), x + w - (int) off, y, w + 900, h, r.optInt("size", 56), Color.WHITE, "sans");
                    break;
                }
                default:
                    drawText(cv, r.optString("text"), x, y, w, h, r.optInt("size", 64), r.optInt("color", -1), r.optString("font"));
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
            if (sad) cv.drawArc(new RectF(cx - rad / 2, cy + rad / 6, cx + rad / 2, cy + rad), 200, 140, false, p);
            else if (expr.equals("يفكر")) cv.drawLine(cx - rad / 3, cy + rad / 3, cx + rad / 3, cy + rad / 4, p);
            else cv.drawArc(mouth, 20, 140, false, p);
            p.setStyle(Paint.Style.FILL);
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

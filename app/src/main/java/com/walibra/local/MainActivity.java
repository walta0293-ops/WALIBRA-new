package com.walibra.local;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * WALIBRA local (offline) edition.
 *
 * Two phones on one hotspot / same Wi-Fi, no internet and no server:
 *  - Sender phone: runs a local TCP server, controls the scene.
 *  - Receiver phone: connects to the sender, shows the clean stage.
 * Pairing: 6-digit code shown on the sender + a 4-digit verification
 * number shown on both phones + explicit approval tap on the sender.
 * After first approval a session token lets the receiver reconnect
 * automatically and the sender re-pushes the current scene.
 *
 * Arabic rule: text is always one whole string in one TextView with
 * letter-spacing 0 and generous line spacing, so letters stay joined
 * and diacritics are never clipped. Never split per letter.
 */
public class MainActivity extends Activity {
    static final int PORT = 47123;
    private static final int REQ_IMAGE = 41;
    private static final int REQ_BG_IMAGE = 42;
    private static final int NAVY = Color.parseColor("#0B1F3A");
    private static final int CYAN = Color.parseColor("#19B5D6");
    private static final int INK = Color.parseColor("#14202E");

    private SharedPreferences prefs;
    private final SecureRandom random = new SecureRandom();
    private final Object sendLock = new Object();

    // Role / connection state
    private boolean isSender;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Socket peerSocket;              // accepted socket (sender) or own socket (receiver)
    private DataInputStream peerIn;
    private DataOutputStream peerOut;
    private volatile boolean approved;

    // Pending approval on the sender
    private Socket pendingSocket;
    private DataInputStream pendingIn;
    private DataOutputStream pendingOut;

    // Scene (single source of truth on the sender; mirrored on receiver)
    private JSONObject scene = defaultScene();
    private String imageB64 = "";
    private String bgImageB64 = "";
    private int textColor = Color.WHITE;
    private int bgColor = NAVY;
    private int textSizeSp = 40;

    // Sender UI refs
    private TextView senderStatus;
    private TextView approvalLabel;
    private LinearLayout approvalRow;
    private EditText textInput;
    private TextView previewText;
    private FrameLayout previewBox;

    // Receiver UI refs
    private TextView receiverStatus;
    private FrameLayout stageRoot;
    private ImageView stageBg;
    private ImageView stageImage;
    private TextView stageText;
    private LinearLayout stageBar;
    private String lastImageHash = "";
    private String lastBgHash = "";

    private TextToSpeech tts;
    private boolean ttsReady;

    private static JSONObject defaultScene() {
        JSONObject s = new JSONObject();
        try {
            s.put("type", "scene");
            s.put("text", "");
            s.put("size", 40);
            s.put("color", Color.WHITE);
            s.put("bgColor", NAVY);
            s.put("image", "");
            s.put("bgImage", "");
            s.put("speak", false);
            s.put("hidden", false);
            s.put("version", 0);
        } catch (Exception ignored) {}
        return s;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("walibra", MODE_PRIVATE);
        loadSceneFromDisk();
        showHome();
    }

    @Override
    protected void onDestroy() {
        running = false;
        closeQuietly(peerSocket);
        closeQuietly(pendingSocket);
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        if (tts != null) { tts.stop(); tts.shutdown(); }
        super.onDestroy();
    }

    // ---------- small UI helpers ----------

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTextDirection(View.TEXT_DIRECTION_RTL);
        t.setLineSpacing(0, 1.3f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button bigButton(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(20);
        b.setTextColor(fg);
        b.setBackgroundColor(bg);
        b.setMinHeight(dp(64));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout column(int pad) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(pad), dp(pad), dp(pad), dp(pad));
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------- home ----------

    private void showHome() {
        running = false;
        LinearLayout root = column(24);
        root.setBackgroundColor(Color.WHITE);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView logo = label("WALIBRA", 44, NAVY, true);
        logo.setGravity(Gravity.CENTER);
        logo.setTextDirection(View.TEXT_DIRECTION_LTR);
        root.addView(logo);
        TextView sub = label("لوحة البث الصامت — نسخة محلية بدون نت", 18, INK, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);

        root.addView(label("\n١. افتح نقطة اتصال من أحد الجوالين، وصِل الجوال الآخر بها.\n"
                + "٢. اختر دور هذا الجهاز.\n"
                + "٣. أدخل رمز الاقتران في المستقبل، ووافق من المرسل.", 17, INK, false));

        Button sender = bigButton("جهاز مرسل\n(التحكم والكتابة)", NAVY, Color.WHITE);
        sender.setOnClickListener(v -> showSender());
        root.addView(sender);

        Button receiver = bigButton("جهاز مستقبل\n(العرض النظيف للبث)", CYAN, Color.WHITE);
        receiver.setOnClickListener(v -> showReceiver());
        root.addView(receiver);

        root.addView(label("\nيعمل دون إنترنت عبر نقطة الاتصال فقط. بث تيك توك نفسه يحتاج نت على جهاز العرض.",
                14, Color.GRAY, false));
        setContentView(root);
    }

    // ---------- sender ----------

    private String pairingCode() {
        String code = prefs.getString("pairingCode", "");
        if (code.length() != 6) {
            code = String.format(Locale.US, "%06d", random.nextInt(1000000));
            prefs.edit().putString("pairingCode", code).apply();
        }
        return code;
    }

    private void showSender() {
        isSender = true;
        running = true;
        approved = false;

        LinearLayout root = column(20);
        root.setBackgroundColor(Color.WHITE);
        root.addView(label("جهاز مرسل — بدون نت", 26, NAVY, true));
        root.addView(label("١. تأكد أن المستقبل متصل بنقطة الاتصال نفسها.\n"
                + "٢. أعطه العنوان والرمز التاليين.\n"
                + "٣. وافق على الاتصال عندما يظهر رقم التحقق.", 16, INK, false));

        TextView addr = label("عنوان هذا الجهاز: " + localIps() + "\nالمنفذ: " + PORT, 17, INK, true);
        root.addView(addr);
        TextView code = label("رمز الاقتران: " + pairingCode(), 30, NAVY, true);
        root.addView(code);
        Button newCode = bigButton("رمز اقتران جديد (يلغي الجلسة القديمة)", Color.LTGRAY, INK);
        newCode.setTextSize(16);
        newCode.setOnClickListener(v -> {
            prefs.edit().remove("pairingCode").remove("sessionToken").apply();
            code.setText("رمز الاقتران: " + pairingCode());
            toast("تم إنشاء رمز جديد");
        });
        root.addView(newCode);

        senderStatus = label("الحالة: بانتظار اتصال المستقبل…", 17, INK, true);
        root.addView(senderStatus);

        approvalLabel = label("", 18, NAVY, true);
        approvalLabel.setVisibility(View.GONE);
        root.addView(approvalLabel);
        approvalRow = new LinearLayout(this);
        approvalRow.setOrientation(LinearLayout.HORIZONTAL);
        approvalRow.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        approvalRow.setVisibility(View.GONE);
        Button approve = bigButton("موافق، صِله", Color.parseColor("#1E9E5A"), Color.WHITE);
        approve.setOnClickListener(v -> approvePending(true));
        Button reject = bigButton("رفض", Color.parseColor("#C0392B"), Color.WHITE);
        reject.setOnClickListener(v -> approvePending(false));
        approvalRow.addView(approve);
        approvalRow.addView(reject);
        root.addView(approvalRow);

        // Preview
        root.addView(label("معاينة ما يراه المشاهدون:", 16, INK, true));
        previewBox = new FrameLayout(this);
        previewBox.setBackgroundColor(bgColor);
        previewBox.setMinimumHeight(dp(150));
        previewText = label("", 28, textColor, true);
        previewText.setGravity(Gravity.CENTER);
        previewText.setLetterSpacing(0f);
        previewBox.addView(previewText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(previewBox);

        // Text input
        textInput = new EditText(this);
        textInput.setHint("اكتب النص الذي سيظهر…");
        textInput.setTextSize(20);
        textInput.setTextDirection(View.TEXT_DIRECTION_RTL);
        textInput.setMinHeight(dp(72));
        textInput.setText(scene.optString("text", ""));
        root.addView(textInput);

        root.addView(label("حجم الخط", 15, INK, false));
        SeekBar size = new SeekBar(this);
        size.setMax(72 - 18);
        size.setProgress(textSizeSp - 18);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                textSizeSp = 18 + p;
                refreshPreview();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(size);

        root.addView(colorRow("لون النص:", new int[]{Color.WHITE, Color.BLACK,
                Color.parseColor("#FFD54F"), CYAN}, c -> { textColor = c; refreshPreview(); }));
        root.addView(colorRow("لون الخلفية:", new int[]{NAVY, Color.BLACK,
                Color.parseColor("#123524"), Color.parseColor("#4A1230")},
                c -> { bgColor = c; refreshPreview(); }));

        Button pickImage = bigButton("اختر صورة للعرض", Color.LTGRAY, INK);
        pickImage.setOnClickListener(v -> pickImage(REQ_IMAGE));
        root.addView(pickImage);
        Button pickBg = bigButton("اختر صورة خلفية منفصلة", Color.LTGRAY, INK);
        pickBg.setOnClickListener(v -> pickImage(REQ_BG_IMAGE));
        root.addView(pickBg);
        Button clearImages = bigButton("إزالة الصورة والخلفية", Color.LTGRAY, INK);
        clearImages.setOnClickListener(v -> { imageB64 = ""; bgImageB64 = ""; toast("أُزيلتا"); });
        root.addView(clearImages);

        Button show = bigButton("عرض الآن", NAVY, Color.WHITE);
        show.setOnClickListener(v -> pushScene(false, false));
        root.addView(show);
        Button showSpeak = bigButton("عرض ونطق بصوت اصطناعي", CYAN, Color.WHITE);
        showSpeak.setOnClickListener(v -> pushScene(true, false));
        root.addView(showSpeak);
        Button hide = bigButton("إخفاء فوري", Color.parseColor("#C0392B"), Color.WHITE);
        hide.setOnClickListener(v -> pushScene(false, true));
        root.addView(hide);
        Button back = bigButton("رجوع", Color.WHITE, INK);
        back.setOnClickListener(v -> { stopNetworking(); showHome(); });
        root.addView(back);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
        refreshPreview();
        startServer();
    }

    private interface ColorPick { void pick(int color); }

    private LinearLayout colorRow(String title, int[] colors, ColorPick pick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(title, 15, INK, false));
        for (int c : colors) {
            Button b = new Button(this);
            b.setBackgroundColor(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> pick.pick(c));
            row.addView(b);
        }
        return row;
    }

    private void refreshPreview() {
        if (previewText == null) return;
        previewText.setText(textInput == null ? "" : textInput.getText().toString());
        previewText.setTextColor(textColor);
        previewText.setTextSize(Math.max(16, textSizeSp * 2 / 3));
        previewBox.setBackgroundColor(bgColor);
    }

    private void pickImage(int request) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        startActivityForResult(i, request);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try {
                String b64 = encodeImage(uri);
                runOnUiThread(() -> {
                    if (requestCode == REQ_IMAGE) imageB64 = b64; else bgImageB64 = b64;
                    toast("جهزت الصورة، اضغط «عرض الآن»");
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("تعذر قراءة الصورة"));
            }
        }).start();
    }

    /** Downscale to at most 1280px and JPEG-encode so local transfer stays fast. */
    private String encodeImage(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Bitmap bmp = BitmapFactory.decodeStream(in);
            if (bmp == null) throw new IllegalStateException("not an image");
            int max = 1280;
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (Math.max(w, h) > max) {
                float scale = (float) max / Math.max(w, h);
                bmp = Bitmap.createScaledBitmap(bmp, Math.round(w * scale), Math.round(h * scale), true);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos);
            return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        }
    }

    // ---------- sender networking ----------

    private void startServer() {
        new Thread(() -> {
            try {
                serverSocket = new ServerSocket(PORT);
                while (running && isSender) {
                    Socket s = serverSocket.accept();
                    handleHello(s);
                }
            } catch (Exception e) {
                if (running && isSender) {
                    runOnUiThread(() -> setSenderStatus("تعذر بدء الخادم المحلي: " + e.getMessage()));
                }
            }
        }).start();
    }

    private void handleHello(Socket s) {
        new Thread(() -> {
            try {
                s.setSoTimeout(30000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                String frame = FrameCodec.readFrame(in);
                if (frame == null) { s.close(); return; }
                JSONObject hello = new JSONObject(frame);
                if (!"hello".equals(hello.optString("type"))) { s.close(); return; }
                String code = hello.optString("code", "");
                String nonce = hello.optString("nonce", "");
                String token = hello.optString("token", "");
                String storedToken = prefs.getString("sessionToken", "");
                boolean tokenOk = storedToken.length() >= 16 && storedToken.equals(token);
                if (!tokenOk && !pairingCode().equals(code)) {
                    FrameCodec.writeFrame(out, "{\"type\":\"rejected\",\"reason\":\"bad-code\"}");
                    s.close();
                    runOnUiThread(() -> setSenderStatus("رُفض اتصال برمز خاطئ."));
                    return;
                }
                s.setSoTimeout(0);
                if (tokenOk) {
                    adoptPeer(s, in, out);
                    sendApproved(out);
                    runOnUiThread(() -> setSenderStatus("المستقبل متصل ✓ (إعادة اتصال تلقائية)"));
                    sendCurrentScene();
                    watchPeerDisconnect();
                } else {
                    pendingSocket = s;
                    pendingIn = in;
                    pendingOut = out;
                    String verify = FrameCodec.verificationNumber(code, nonce);
                    runOnUiThread(() -> {
                        approvalLabel.setText("جهاز مستقبل يطلب الاتصال.\nرقم التحقق: " + verify
                                + "\nتأكد أنه الرقم نفسه على شاشة المستقبل، ثم وافق.");
                        approvalLabel.setVisibility(View.VISIBLE);
                        approvalRow.setVisibility(View.VISIBLE);
                        setSenderStatus("بانتظار موافقتك على الاتصال…");
                    });
                }
            } catch (Exception e) {
                closeQuietly(s);
            }
        }).start();
    }

    private void approvePending(boolean ok) {
        approvalLabel.setVisibility(View.GONE);
        approvalRow.setVisibility(View.GONE);
        final Socket s = pendingSocket;
        final DataInputStream in = pendingIn;
        final DataOutputStream out = pendingOut;
        pendingSocket = null; pendingIn = null; pendingOut = null;
        if (s == null) return;
        new Thread(() -> {
            try {
                if (!ok) {
                    FrameCodec.writeFrame(out, "{\"type\":\"rejected\",\"reason\":\"declined\"}");
                    s.close();
                    runOnUiThread(() -> setSenderStatus("رفضت الاتصال. بانتظار مستقبل آخر…"));
                    return;
                }
                String token = randomToken();
                prefs.edit().putString("sessionToken", token).apply();
                adoptPeer(s, in, out);
                sendApproved(out);
                runOnUiThread(() -> setSenderStatus("المستقبل متصل ✓ اعرض النص والصورة الآن."));
                sendCurrentScene();
                watchPeerDisconnect();
            } catch (Exception e) {
                closeQuietly(s);
            }
        }).start();
    }

    private void adoptPeer(Socket s, DataInputStream in, DataOutputStream out) {
        closeQuietly(peerSocket);
        peerSocket = s;
        peerIn = in;
        peerOut = out;
        approved = true;
    }

    private void sendApproved(DataOutputStream out) throws Exception {
        JSONObject msg = new JSONObject();
        msg.put("type", "approved");
        msg.put("token", prefs.getString("sessionToken", ""));
        synchronized (sendLock) {
            FrameCodec.writeFrame(out, msg.toString());
        }
    }

    /** Detect receiver disconnect so the sender status stays honest. */
    private void watchPeerDisconnect() {
        final Socket s = peerSocket;
        final DataInputStream in = peerIn;
        new Thread(() -> {
            try {
                while (running && isSender && s == peerSocket) {
                    String frame = FrameCodec.readFrame(in);
                    if (frame == null) break;
                    JSONObject msg = new JSONObject(frame);
                    if ("ping".equals(msg.optString("type"))) {
                        synchronized (sendLock) {
                            FrameCodec.writeFrame(peerOut, "{\"type\":\"pong\"}");
                        }
                    }
                }
            } catch (Exception ignored) {}
            if (s == peerSocket) {
                approved = false;
                runOnUiThread(() -> setSenderStatus("انقطع المستقبل. سيعيد الاتصال وحده عند عودته."));
            }
        }).start();
    }

    private void setSenderStatus(String s) {
        if (senderStatus != null) senderStatus.setText("الحالة: " + s);
    }

    private void pushScene(boolean speak, boolean hidden) {
        try {
            scene.put("text", textInput.getText().toString());
            scene.put("size", textSizeSp);
            scene.put("color", textColor);
            scene.put("bgColor", bgColor);
            scene.put("image", imageB64);
            scene.put("bgImage", bgImageB64);
            scene.put("speak", speak);
            scene.put("hidden", hidden);
            scene.put("version", scene.optLong("version", 0) + 1);
        } catch (Exception ignored) {}
        saveSceneToDisk();
        refreshPreview();
        if (!approved || peerOut == null) {
            toast("حُفظ المشهد، وسيُعرض عند اتصال المستقبل");
            return;
        }
        sendCurrentScene();
        toast(hidden ? "أُخفي العرض" : "أُرسل إلى المستقبل");
    }

    private void sendCurrentScene() {
        final String payload = scene.toString();
        final DataOutputStream out = peerOut;
        if (out == null) return;
        new Thread(() -> {
            try {
                synchronized (sendLock) {
                    FrameCodec.writeFrame(out, payload);
                }
            } catch (Exception e) {
                approved = false;
                runOnUiThread(() -> setSenderStatus("تعذر الإرسال، بانتظار إعادة اتصال المستقبل…"));
            }
        }).start();
    }

    // ---------- receiver ----------

    private void showReceiver() {
        isSender = false;
        running = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = column(20);
        root.setBackgroundColor(Color.WHITE);
        root.addView(label("جهاز مستقبل — بدون نت", 26, NAVY, true));
        root.addView(label("١. صِل هذا الجهاز بنقطة اتصال المرسل.\n"
                + "٢. أدخل عنوان المرسل ورمز الاقتران الظاهرين على شاشته.\n"
                + "٣. قارن رقم التحقق، ثم وافق من المرسل.", 16, INK, false));
        root.addView(label("عنوان هذا الجهاز: " + localIps(), 15, Color.GRAY, false));

        EditText ipInput = new EditText(this);
        ipInput.setHint("عنوان المرسل، مثال 192.168.43.1");
        ipInput.setTextSize(20);
        ipInput.setTextDirection(View.TEXT_DIRECTION_LTR);
        ipInput.setText(prefs.getString("senderIp", ""));
        root.addView(ipInput);

        EditText codeInput = new EditText(this);
        codeInput.setHint("رمز الاقتران من ٦ أرقام");
        codeInput.setTextSize(22);
        codeInput.setTextDirection(View.TEXT_DIRECTION_LTR);
        codeInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        root.addView(codeInput);

        receiverStatus = label("الحالة: غير متصل", 17, INK, true);
        root.addView(receiverStatus);

        Button connect = bigButton("اتصال بالمرسل", CYAN, Color.WHITE);
        connect.setOnClickListener(v -> {
            String ip = ipInput.getText().toString().trim();
            String code = codeInput.getText().toString().trim();
            if (ip.isEmpty()) { toast("أدخل عنوان المرسل"); return; }
            prefs.edit().putString("senderIp", ip).apply();
            startReceiverLoop(ip, code);
        });
        root.addView(connect);

        Button stage = bigButton("فتح شاشة العرض النظيفة", NAVY, Color.WHITE);
        stage.setOnClickListener(v -> showStage());
        root.addView(stage);

        Button back = bigButton("رجوع", Color.WHITE, INK);
        back.setOnClickListener(v -> { stopNetworking(); showHome(); });
        root.addView(back);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
        initTts();

        // If we paired before, reconnect on our own.
        String lastIp = prefs.getString("senderIp", "");
        if (!lastIp.isEmpty() && prefs.getString("sessionToken", "").length() >= 16) {
            startReceiverLoop(lastIp, "");
        }
    }

    private void startReceiverLoop(String ip, String code) {
        running = true;
        setReceiverStatus("جارٍ الاتصال بالمرسل…");
        new Thread(() -> {
            while (running && !isSender) {
                try {
                    Socket s = new Socket();
                    s.connect(new java.net.InetSocketAddress(ip, PORT), 5000);
                    s.setSoTimeout(0);
                    DataInputStream in = new DataInputStream(s.getInputStream());
                    DataOutputStream out = new DataOutputStream(s.getOutputStream());
                    String nonce = randomToken().substring(0, 12);
                    JSONObject hello = new JSONObject();
                    hello.put("type", "hello");
                    hello.put("code", code);
                    hello.put("nonce", nonce);
                    hello.put("token", prefs.getString("sessionToken", ""));
                    FrameCodec.writeFrame(out, hello.toString());
                    String verify = FrameCodec.verificationNumber(code, nonce);
                    runOnUiThread(() -> setReceiverStatus(
                            "بانتظار موافقة المرسل… رقم التحقق: " + verify));

                    boolean sessionApproved = false;
                    while (running && !isSender) {
                        String frame = FrameCodec.readFrame(in);
                        if (frame == null) break;
                        JSONObject msg = new JSONObject(frame);
                        String type = msg.optString("type");
                        if ("approved".equals(type)) {
                            sessionApproved = true;
                            approved = true;
                            peerSocket = s; peerIn = in; peerOut = out;
                            String token = msg.optString("token", "");
                            if (token.length() >= 16) {
                                prefs.edit().putString("sessionToken", token).apply();
                            }
                            runOnUiThread(() -> {
                                setReceiverStatus("متصل بالمرسل ✓");
                                showStage();
                            });
                        } else if ("rejected".equals(type)) {
                            runOnUiThread(() -> setReceiverStatus(
                                    "رُفض الاتصال: تحقق من الرمز ووافق من المرسل."));
                            s.close();
                            return; // do not retry with a wrong code forever
                        } else if ("scene".equals(type)) {
                            scene = msg;
                            saveSceneToDisk();
                            runOnUiThread(() -> renderScene());
                        }
                    }
                    if (sessionApproved) {
                        approved = false;
                        runOnUiThread(() -> setReceiverStatus("انقطع الاتصال، إعادة محاولة تلقائية…"));
                    }
                    closeQuietly(s);
                } catch (Exception e) {
                    runOnUiThread(() -> setReceiverStatus(
                            "لا اتصال بعد. تأكد من نقطة الاتصال والعنوان، إعادة محاولة…"));
                }
                try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
            }
        }).start();
    }

    private void setReceiverStatus(String s) {
        if (receiverStatus != null) receiverStatus.setText("الحالة: " + s);
    }

    private void showStage() {
        stageRoot = new FrameLayout(this);
        stageRoot.setBackgroundColor(scene.optInt("bgColor", NAVY));

        stageBg = new ImageView(this);
        stageBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stageRoot.addView(stageBg, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        stageImage = new ImageView(this);
        stageImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams imgLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        imgLp.setMargins(dp(16), dp(16), dp(16), dp(120));
        stageRoot.addView(stageImage, imgLp);

        stageText = label("", 40, Color.WHITE, true);
        stageText.setGravity(Gravity.CENTER);
        stageText.setLetterSpacing(0f); // joined Arabic letters, always
        FrameLayout.LayoutParams txtLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        txtLp.setMargins(dp(20), dp(20), dp(20), dp(48));
        stageRoot.addView(stageText, txtLp);

        stageBar = new LinearLayout(this);
        stageBar.setOrientation(LinearLayout.HORIZONTAL);
        stageBar.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        stageBar.setBackgroundColor(Color.argb(200, 11, 31, 58));
        receiverStatus = label(approved ? "متصل بالمرسل ✓" : "غير متصل", 16, Color.WHITE, true);
        stageBar.addView(receiverStatus);
        Button exit = new Button(this);
        exit.setText("خروج من العرض");
        exit.setOnClickListener(v -> showReceiver());
        stageBar.addView(exit);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        stageRoot.addView(stageBar, barLp);

        stageRoot.setOnClickListener(v ->
                stageBar.setVisibility(stageBar.getVisibility() == View.VISIBLE
                        ? View.GONE : View.VISIBLE));
        setContentView(stageRoot);
        renderScene();
    }

    private void renderScene() {
        if (stageRoot == null) return;
        boolean hidden = scene.optBoolean("hidden", false);
        stageRoot.setBackgroundColor(scene.optInt("bgColor", NAVY));
        stageText.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
        stageImage.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
        stageText.setText(scene.optString("text", ""));
        stageText.setTextColor(scene.optInt("color", Color.WHITE));
        stageText.setTextSize(scene.optInt("size", 40));

        String img = scene.optString("image", "");
        String imgHash = String.valueOf(img.hashCode());
        if (!imgHash.equals(lastImageHash)) {
            lastImageHash = imgHash;
            stageImage.setImageBitmap(decodeB64(img));
        }
        String bg = scene.optString("bgImage", "");
        String bgHash = String.valueOf(bg.hashCode());
        if (!bgHash.equals(lastBgHash)) {
            lastBgHash = bgHash;
            stageBg.setImageBitmap(decodeB64(bg));
        }
        if (scene.optBoolean("speak", false) && ttsReady && tts != null) {
            String text = scene.optString("text", "");
            if (!text.isEmpty()) {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "walibra");
            }
        }
    }

    private Bitmap decodeB64(String b64) {
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Exception e) {
            return null;
        }
    }

    private void initTts() {
        if (tts != null) return;
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(new Locale("ar"));
                ttsReady = r != TextToSpeech.LANG_MISSING_DATA
                        && r != TextToSpeech.LANG_NOT_SUPPORTED;
            }
        });
    }

    // ---------- shared helpers ----------

    private void stopNetworking() {
        running = false;
        approved = false;
        closeQuietly(peerSocket);
        closeQuietly(pendingSocket);
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        peerSocket = null; pendingSocket = null;
    }

    private static void closeQuietly(Socket s) {
        try { if (s != null) s.close(); } catch (Exception ignored) {}
    }

    private String randomToken() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private String localIps() {
        List<String> ips = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        ips.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        return ips.isEmpty() ? "لا عنوان بعد — فعّل نقطة الاتصال أو الواي فاي"
                : String.join(" ، ", ips);
    }

    private void saveSceneToDisk() {
        try (FileOutputStream fos = new FileOutputStream(new File(getFilesDir(), "scene.json"))) {
            fos.write(scene.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private void loadSceneFromDisk() {
        try {
            File f = new File(getFilesDir(), "scene.json");
            if (!f.exists()) return;
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int read = fis.read(bytes);
                if (read <= 0) return;
            }
            scene = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            imageB64 = scene.optString("image", "");
            bgImageB64 = scene.optString("bgImage", "");
            textColor = scene.optInt("color", Color.WHITE);
            bgColor = scene.optInt("bgColor", NAVY);
            textSizeSp = scene.optInt("size", 40);
        } catch (Exception ignored) {}
    }
}

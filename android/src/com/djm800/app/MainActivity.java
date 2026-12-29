package com.djm800.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Two ways to use the app, chosen on the start screen:
 *   1. "Играть на этом устройстве": the sound engine runs inside this app (Engine / AAudio); its control surface is the
 *      engine's own page, shown in a WebView from http://127.0.0.1:PORT/?phone=1.
 *   2. "Пульт для компьютера": the phone is only a touch surface for the desktop program; the computer is found on the
 *      local network (UDP question "DJM800?") and its remote page is shown in a WebView.
 */
public class MainActivity extends Activity {
    private static final int PICK_AUDIO = 1001, PICK_FOLDER = 1002, REQ_MIC = 2001, REQ_NOTE = 2002;
    private static final int REMOTE_PORT = 8850;
    /** The engine lives as long as the process: these survive a re-created activity. */
    private static int enginePort = -1;
    private static boolean localActive;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private View menu;
    private LinearLayout foundBox;
    private TextView scanNote;
    private EditText addrEdit;
    private WebView web;
    private boolean webLocal;
    private String webOrigin = "";
    private ValueCallback<Uri[]> fileCallback;
    /** 12.5: set by the page (button "+ ПАПКА") right before it opens its file input: the next chooser is a folder chooser */
    private volatile boolean folderNext;
    private static final Set<String> AUDIO_EXT = new HashSet<>(java.util.Arrays.asList("mp3", "wav", "flac", "ogg", "oga", "m4a", "mp4", "aac", "aif", "aiff"));
    private SharedPreferences prefs;
    private AudioManager audio;
    private AudioDeviceCallback deviceCallback;
    private boolean scanning;
    private final Runnable devicesChanged = new Runnable() {
        @Override
        public void run() {
            if (enginePort <= 0) return;
            Engine.devices(deviceText());
            if (web != null && webLocal) web.evaluateJavascript("window.onAndroidDevices&&window.onAndroidDevices()", null);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        prefs = getSharedPreferences("djm800", Context.MODE_PRIVATE);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        boolean resumed = localActive && enginePort > 0;
        if (resumed) startLocal(); else showMenu();
        // 12.5.1: the start animation on a fresh start of the app (not when the screen is turned or the app comes back).
        // The theme's window background is white, so that Android's own start picture and the animation match;
        // without the animation the window goes black at once.
        if (savedInstanceState != null || resumed || !showSplash()) getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
    }

    /* ------------------------------------------------------------------ start animation (12.5.1) */

    /** The dancing robot over everything else; it goes after two rounds or at a touch. The frames are in assets/splash.png
     *  (a grid, made by tools/make_icon.py from res/splash.gif) - plain bitmaps, no GIF decoder. Returns false when the
     *  picture cannot be shown: the app then simply starts without it. */
    private boolean showSplash() {
        try {
            android.graphics.Bitmap sheet;
            try (java.io.InputStream in = getAssets().open("splash.png")) { sheet = android.graphics.BitmapFactory.decodeStream(in); }
            if (sheet == null) return false;
            addContentView(new SplashView(sheet), new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private final class SplashView extends View {
        static final int FRAMES = 9, COLS = 3, FRAME_MS = 120, LOOPS = 2;
        private final android.graphics.Bitmap sheet;
        private final int fw, fh;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.Rect src = new android.graphics.Rect();
        private final android.graphics.RectF dst = new android.graphics.RectF();
        private long t0;
        private boolean over;
        private final Runnable end = new Runnable() { @Override public void run() { close(); } };

        SplashView(android.graphics.Bitmap sheet) {
            super(MainActivity.this);
            this.sheet = sheet;
            fw = sheet.getWidth() / COLS;
            fh = sheet.getHeight() / ((FRAMES + COLS - 1) / COLS);
            setBackgroundColor(Color.WHITE);
            setClickable(true);                                  // nothing under it can be touched while it shows
            setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { close(); } });
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            if (over || sheet.isRecycled()) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (t0 == 0) { t0 = now; postDelayed(end, (long) LOOPS * FRAMES * FRAME_MS); }      // the clock starts with the first frame on the screen
            int f = (int) ((now - t0) / FRAME_MS % FRAMES);
            src.set(f % COLS * fw, f / COLS * fh, f % COLS * fw + fw, f / COLS * fh + fh);
            // as large as fits: 80 % of the width, 70 % of the height, but not wider than 360 dp (a tablet would blur it)
            float k = Math.min(Math.min(getWidth() * 0.8f / fw, getHeight() * 0.7f / fh), dp(360) / (float) fw);
            float w = fw * k, h = fh * k, x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
            dst.set(x, y, x + w, y + h);
            c.drawBitmap(sheet, src, dst, paint);
            postInvalidateOnAnimation();
        }

        private void close() {
            if (over) return;
            over = true;
            removeCallbacks(end);
            ViewGroup parent = (ViewGroup) getParent();
            if (parent != null) parent.removeView(this);
            sheet.recycle();
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        }
    }

    /* ------------------------------------------------------------------ start screen */

    private int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private Button button(String s, int fill, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(8));
        g.setStroke(dp(1), 0xFF3A3A3E);
        b.setBackground(g);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private void showMenu() {
        closeWeb();
        localActive = false;
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (menu == null) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(20), dp(24), dp(20), dp(24));
            col.addView(text("DJM-800 DJ App", 24, Color.WHITE, true));
            col.addView(text("2 × CDJ-1000MK3 + DJM-800 • версия " + version(), 13, 0xFF9A9AA0, false));

            col.addView(button("▶  Играть на этом устройстве", 0xFF0B4D8C, new View.OnClickListener() {
                @Override public void onClick(View v) { startLocal(); }
            }));
            col.addView(text("Звуковой движок работает прямо в телефоне или планшете: низкая задержка (AAudio), наушники, USB-звуковая карта, "
                    + "сетевой MIDI. Музыка играет и при выключенном экране.", 13, 0xFF9A9AA0, false));

            TextView h = text("Пульт для компьютера", 18, Color.WHITE, true);
            h.setPadding(0, dp(22), 0, dp(4));
            col.addView(h);
            col.addView(text("Программа DJM-800 на компьютере: вкладка «Remote / Net MIDI» → включить «Пульт». Телефон и компьютер — в одной сети Wi-Fi. "
                    + "Звук остаётся на компьютере, здесь только управление.", 13, 0xFF9A9AA0, false));
            scanNote = text("", 13, 0xFF9A9AA0, false);
            col.addView(scanNote);
            foundBox = new LinearLayout(this);
            foundBox.setOrientation(LinearLayout.VERTICAL);
            col.addView(foundBox);
            col.addView(button("↻  Искать компьютер в сети", 0xFF1C1C1F, new View.OnClickListener() {
                @Override public void onClick(View v) { scan(); }
            }));
            col.addView(text("…или адрес вручную (он показан в программе на компьютере):", 13, 0xFF9A9AA0, false));
            addrEdit = new EditText(this);
            addrEdit.setHint("192.168.1.20:8850");
            addrEdit.setSingleLine(true);
            addrEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            addrEdit.setImeOptions(EditorInfo.IME_ACTION_GO);
            addrEdit.setTextColor(Color.WHITE);
            addrEdit.setHintTextColor(0xFF66666C);
            addrEdit.setText(prefs.getString("addr", ""));
            addrEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) { connectTyped(); return true; }
            });
            col.addView(addrEdit);
            col.addView(button("Подключиться по адресу", 0xFF1C1C1F, new View.OnClickListener() {
                @Override public void onClick(View v) { connectTyped(); }
            }));
            ScrollView sv = new ScrollView(this);
            sv.setFillViewport(true);
            sv.setBackgroundColor(0xFF0A0A0B);
            LinearLayout wrap = new LinearLayout(this);
            wrap.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.min(dp(560), getResources().getDisplayMetrics().widthPixels), ViewGroup.LayoutParams.WRAP_CONTENT);
            wrap.addView(col, lp);
            sv.addView(wrap, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            menu = sv;
        }
        if (menu.getParent() == null) root.addView(menu, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scan();
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private void alert(String message) {
        new AlertDialog.Builder(this).setTitle("DJM-800 DJ App").setMessage(message).setPositiveButton("OK", null).show();
    }

    /* ------------------------------------------------------------------ 1. the engine on this device */

    private void startLocal() {
        if (!Engine.load()) {
            alert("Звуковой движок не загрузился: приложение собрано для процессоров ARM (64 и 32 бита).\n\n" + Engine.loadError());
            showMenu();
            return;
        }
        Engine.devices(deviceText());
        if (enginePort <= 0) {
            File ext = getExternalFilesDir(null);
            File rec = new File(ext != null ? ext : getFilesDir(), "Recordings");
            rec.mkdirs();
            enginePort = Engine.start("--no-ui", "--port", "8800", "--data-dir", getFilesDir().getAbsolutePath(), "--rec-dir", rec.getAbsolutePath());
        }
        if (enginePort <= 0) {
            alert("Звуковой движок не запустился.\n\n" + Engine.infoText());
            showMenu();
            return;
        }
        localActive = true;
        if (deviceCallback == null) {
            deviceCallback = new AudioDeviceCallback() {
                @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { ui.removeCallbacks(devicesChanged); ui.postDelayed(devicesChanged, 500); }
                @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { ui.removeCallbacks(devicesChanged); ui.postDelayed(devicesChanged, 500); }
            };
            audio.registerAudioDeviceCallback(deviceCallback, ui);
        }
        keepAlive(true);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("askedNote", false)) {
            prefs.edit().putBoolean("askedNote", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTE);
        }
        openWeb("http://127.0.0.1:" + enginePort + "/?phone=1", true);
    }

    private void keepAlive(boolean on) {
        Intent i = new Intent(this, PlayService.class);
        try {
            if (on) startForegroundService(i); else stopService(i);
        } catch (RuntimeException ignored) {
            // not allowed right now (app not in front): the sound still works while the app is on the screen
        }
    }

    private static String typeName(int type, boolean out) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "Динамик";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "Микрофон устройства";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return out ? "Гарнитура (провод)" : "Микрофон гарнитуры";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "Наушники (провод)";
            case AudioDeviceInfo.TYPE_LINE_ANALOG: return "Линейный разъём";
            case AudioDeviceInfo.TYPE_LINE_DIGITAL: return "Цифровой разъём";
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB-гарнитура";
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB-аксессуар";
            case AudioDeviceInfo.TYPE_DOCK: return "Док-станция";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return out ? "Bluetooth (с задержкой)" : null;
            case 26 /* TYPE_BLE_HEADSET */: return out ? "Bluetooth LE (с задержкой)" : null;
            case 27 /* TYPE_BLE_SPEAKER */: return out ? "Bluetooth LE (с задержкой)" : null;
            default: return null;                 // telephone paths, radio tuner, … are of no use here
        }
    }

    /** What the engine cannot ask the system itself: "N|rate|frames per burst" and "D|id|o or i|channels|name" lines. */
    private String deviceText() {
        StringBuilder sb = new StringBuilder();
        String rate = audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE), burst = audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
        sb.append("N|").append(rate == null ? "48000" : rate).append('|').append(burst == null ? "192" : burst).append('\n');
        Set<String> used = new HashSet<String>();
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_ALL)) {
            boolean out = d.isSink();
            String name = typeName(d.getType(), out);
            if (name == null) continue;
            int ch = 0;
            for (int c : d.getChannelCounts()) ch = Math.max(ch, c);
            if (ch <= 0) ch = 2;
            int t = d.getType();
            CharSequence product = d.getProductName();
            boolean external = t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_ACCESSORY
                    || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_HDMI || t == 26 || t == 27 || t == AudioDeviceInfo.TYPE_DOCK;
            if (external && product != null && product.length() > 0) name += " — " + product;
            name = name.replace('|', ' ').replace('\n', ' ').replace('\r', ' ').trim();
            if (!used.add((out ? "o" : "i") + name)) { name += " #" + d.getId(); used.add((out ? "o" : "i") + name); }
            sb.append("D|").append(d.getId()).append('|').append(out ? 'o' : 'i').append('|').append(ch).append('|').append(name).append('\n');
        }
        return sb.toString();
    }

    /** 12.5: the sound files of a chosen folder and of its sub-folders (at most 8 levels, 5000 files), sorted by name. */
    private void listFolder(Uri tree, String docId, List<Uri> out, int depth) {
        if (depth > 8 || out.size() >= 5000) return;
        Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        List<String[]> rows = new ArrayList<>();
        android.database.Cursor c = getContentResolver().query(children, new String[]{
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
        if (c == null) return;
        try {
            while (c.moveToNext()) rows.add(new String[]{c.getString(0), c.getString(1) == null ? "" : c.getString(1), c.getString(2) == null ? "" : c.getString(2)});
        } finally {
            c.close();
        }
        Collections.sort(rows, new java.util.Comparator<String[]>() {
            @Override public int compare(String[] a, String[] b) { return a[1].compareToIgnoreCase(b[1]); }
        });
        for (String[] r : rows) {
            if (out.size() >= 5000) return;
            if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(r[2])) { listFolder(tree, r[0], out, depth + 1); continue; }
            int dot = r[1].lastIndexOf('.');
            String ext = dot < 0 ? "" : r[1].substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
            if (r[2].startsWith("audio/") || AUDIO_EXT.contains(ext)) out.add(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, r[0]));
        }
    }

    /** Called by the engine's page (window.DJM). The methods run on a WebView thread. */
    private final class Bridge {
        /** 12.5: the page calls this right before it opens its file input: the chooser that follows asks for a folder */
        @JavascriptInterface
        public void pickFolder() {
            folderNext = true;
        }

        @JavascriptInterface
        public void menu() {
            ui.post(new Runnable() { @Override public void run() { toMenu(); } });
        }

        @JavascriptInterface
        public void askMic() {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                }
            });
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_MIC) return;
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (ok && localActive) keepAlive(true);              // the service may now name the microphone as well
        if (!ok) Toast.makeText(this, "Без разрешения «Микрофон» входы в микшер молчат. Разрешить можно в настройках приложения.", Toast.LENGTH_LONG).show();
        if (web != null && webLocal) web.evaluateJavascript("window.onAndroidMic&&window.onAndroidMic(" + ok + ")", null);
    }

    /* ------------------------------------------------------------------ 2. remote for the desktop program */

    private void scan() {
        if (scanning || scanNote == null) return;
        scanning = true;
        scanNote.setText("Ищу программу DJM-800 в сети…");
        int saved = REMOTE_PORT;
        String a = prefs.getString("addr", "");
        int c = a.lastIndexOf(':');
        if (c > 0) try { saved = Integer.parseInt(a.substring(c + 1).trim()); } catch (NumberFormatException ignored) {}
        final int extraPort = saved;
        new Thread(new Runnable() {
            @Override public void run() {
                final Map<String, String> found = new LinkedHashMap<String, String>();        // "host:port" -> label
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setBroadcast(true);
                    s.setSoTimeout(250);
                    byte[] q = "DJM800?".getBytes(StandardCharsets.UTF_8);
                    Set<InetAddress> targets = new LinkedHashSet<InetAddress>();
                    targets.add(InetAddress.getByName("255.255.255.255"));
                    try {
                        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                            if (!ni.isUp() || ni.isLoopback()) continue;
                            for (InterfaceAddress ia : ni.getInterfaceAddresses()) if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                        }
                    } catch (Exception ignored) {}
                    Set<Integer> ports = new LinkedHashSet<Integer>();
                    ports.add(REMOTE_PORT);
                    if (extraPort > 0 && extraPort < 65536) ports.add(extraPort);
                    byte[] buf = new byte[1024];
                    for (int round = 0; round < 3; round++) {
                        for (InetAddress t : targets) for (int p : ports) {
                            try { s.send(new DatagramPacket(q, q.length, t, p)); } catch (Exception ignored) {}
                        }
                        long end = System.currentTimeMillis() + 600;
                        while (System.currentTimeMillis() < end) {
                            DatagramPacket r = new DatagramPacket(buf, buf.length);
                            try {
                                s.receive(r);
                                JSONObject o = new JSONObject(new String(r.getData(), 0, r.getLength(), StandardCharsets.UTF_8));
                                if (!o.has("djm800")) continue;
                                int port = o.optInt("port", r.getPort());
                                String host = r.getAddress().getHostAddress();
                                found.put(host + ":" + port, o.optString("name", "DJM-800") + "  •  " + host + ":" + port + "  •  " + o.optString("djm800", ""));
                            } catch (SocketTimeoutException ignored) {
                            } catch (Exception ignored) {}
                        }
                        if (!found.isEmpty()) break;
                    }
                } catch (Exception ignored) {}
                ui.post(new Runnable() { @Override public void run() { showFound(found); } });
            }
        }, "djm800-scan").start();
    }

    private void showFound(Map<String, String> found) {
        scanning = false;
        if (foundBox == null || isFinishing()) return;
        foundBox.removeAllViews();
        scanNote.setText(found.isEmpty()
                ? "В сети не найдено. Проверьте: на компьютере включён «Пульт», оба устройства в одной сети Wi-Fi, сетевой экран (брандмауэр) пропускает программу."
                : "Найдено в сети:");
        for (final Map.Entry<String, String> e : found.entrySet()) {
            foundBox.addView(button("🖥  " + e.getValue(), 0xFF14532D, new View.OnClickListener() {
                @Override public void onClick(View v) { openRemote(e.getKey()); }
            }));
        }
    }

    private void connectTyped() {
        String a = addrEdit.getText().toString().trim().replace("http://", "").replace("/", "");
        if (a.isEmpty()) { Toast.makeText(this, "Введите адрес компьютера", Toast.LENGTH_SHORT).show(); return; }
        if (a.indexOf(':') < 0) a += ":" + REMOTE_PORT;
        if (!a.matches("[A-Za-z0-9._-]+:[0-9]{2,5}")) { Toast.makeText(this, "Адрес выглядит так: 192.168.1.20:8850", Toast.LENGTH_LONG).show(); return; }
        openRemote(a);
    }

    private void openRemote(String hostPort) {
        prefs.edit().putString("addr", hostPort).apply();
        if (addrEdit != null) addrEdit.setText(hostPort);
        openWeb("http://" + hostPort + "/", false);
    }

    /* ------------------------------------------------------------------ the page */

    private void openWeb(final String url, final boolean local) {
        closeWeb();
        if (menu != null && menu.getParent() != null) root.removeView(menu);
        webLocal = local;
        Uri u = Uri.parse(url);
        webOrigin = u.getScheme() + "://" + u.getHost() + ":" + u.getPort();
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        web.setHapticFeedbackEnabled(false);
        web.setLongClickable(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(local);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // only the engine's own page (127.0.0.1) may call into the app; the page of a computer on the network gets nothing
        if (local) web.addJavascriptInterface(new Bridge(), "DJM");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri t = request.getUrl();
                return !webOrigin.equals(t.getScheme() + "://" + t.getHost() + ":" + t.getPort());      // the app never leaves its page
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame() || view != web) return;
                if (local) return;                          // the page itself reconnects to the engine
                Toast.makeText(MainActivity.this, "Компьютер не отвечает: " + error.getDescription(), Toast.LENGTH_LONG).show();
                showMenu();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // the page's process died (memory): open it again instead of closing the app; the engine itself is not affected
                if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
                if (view == web) {
                    Toast.makeText(MainActivity.this, "Экран управления перезапущен", Toast.LENGTH_LONG).show();
                    openWeb(url, local);
                }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (!local) return false;
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                boolean folder = folderNext;
                folderNext = false;
                Intent pick;
                if (folder) {
                    // 12.5: a whole folder (with its sub-folders); the files in it are listed in onActivityResult
                    pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } else {
                    // 12.5: the system file picker itself (ACTION_OPEN_DOCUMENT) instead of "any app that can give a file":
                    // it always lets the user mark several files (long press on the first one), other apps often gave one
                    pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("*/*");
                    pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/ogg", "application/x-flac", "application/flac"});
                    pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try {
                    startActivityForResult(pick, folder ? PICK_FOLDER : PICK_AUDIO);
                    if (!folder) Toast.makeText(MainActivity.this, "Несколько файлов: долгое нажатие на первый, затем отметьте остальные", Toast.LENGTH_LONG).show();
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "На устройстве нет приложения для выбора файлов", Toast.LENGTH_LONG).show();
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();                             // the sound never goes through the page
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        immersive();
        web.loadUrl(url);
    }

    private void closeWeb() {
        if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
        if (web != null) {
            WebView w = web;
            web = null;
            root.removeView(w);
            w.removeJavascriptInterface("DJM");
            w.destroy();
        }
    }

    private void immersive() {
        if (web == null) return;
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    /** Back to the start screen. The sound of the local engine is stopped first. */
    private void toMenu() {
        if (web != null && webLocal) {
            web.evaluateJavascript("(function(){try{devStop()}catch(e){}})()", null);
            ui.postDelayed(new Runnable() {
                @Override public void run() { keepAlive(false); showMenu(); }
            }, 300);
        } else {
            showMenu();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FOLDER && fileCallback != null) {
            final ValueCallback<Uri[]> cb = fileCallback;
            fileCallback = null;
            final Uri tree = resultCode == RESULT_OK && data != null ? data.getData() : null;
            if (tree == null) { cb.onReceiveValue(null); return; }
            Toast.makeText(this, "Читаю папку…", Toast.LENGTH_SHORT).show();
            new Thread(new Runnable() {
                @Override public void run() {
                    final List<Uri> found = new ArrayList<>();
                    String err = null;
                    try {
                        listFolder(tree, android.provider.DocumentsContract.getTreeDocumentId(tree), found, 0);
                    } catch (Exception e) {
                        err = String.valueOf(e.getMessage());
                    }
                    final String why = err;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (found.isEmpty()) {
                                Toast.makeText(MainActivity.this, why != null ? "Папка не прочитана: " + why : "В папке нет музыкальных файлов", Toast.LENGTH_LONG).show();
                                cb.onReceiveValue(null);
                            } else {
                                Toast.makeText(MainActivity.this, "Файлов в папке: " + found.size(), Toast.LENGTH_SHORT).show();
                                cb.onReceiveValue(found.toArray(new Uri[0]));
                            }
                        }
                    });
                }
            }, "folder").start();
            return;
        }
        if (requestCode != PICK_AUDIO || fileCallback == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                result = new Uri[clip.getItemCount()];
                for (int i = 0; i < result.length; i++) result[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(result);
        fileCallback = null;
    }

    @Override
    public void onBackPressed() {
        if (web == null) { finish(); return; }
        if (!webLocal) { showMenu(); return; }
        // the page closes its sheet first; otherwise the app goes to the background and keeps playing
        // (a lambda, not an anonymous class: the class file javac 21 writes for a generic anonymous class makes d8 of build-tools 34 fail)
        web.evaluateJavascript("(function(){try{return !!(window.onAndroidBack&&window.onAndroidBack())}catch(e){return false}})()", handled -> {
            if (!"true".equals(handled)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (deviceCallback != null) { audio.unregisterAudioDeviceCallback(deviceCallback); deviceCallback = null; }
        closeWeb();
        boolean leaving = isFinishing();
        super.onDestroy();
        if (leaving) {
            keepAlive(false);
            if (enginePort > 0) {
                // the engine's threads end with the process: a later start gets a fresh one
                Engine.shutdown();
                Process.killProcess(Process.myPid());
            }
        }
    }
}

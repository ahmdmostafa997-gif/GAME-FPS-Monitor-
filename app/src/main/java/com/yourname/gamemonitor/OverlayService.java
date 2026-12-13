package com.yourname.gamemonitor;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rikka.shizuku.Shizuku;

public class OverlayService extends Service {
    public static volatile int currentFps = 0;
    // نفس الـ process: التطبيق بينادي عليه مباشرة عشان التعديلات تظهر فوراً
    public static volatile OverlayService instance;

    private LinearLayout rootView;
    private TextView statsText;
    private TextView closeBtn;
    private WindowManager.LayoutParams overlayParams;
    private WindowManager windowManager;

    private volatile float batteryTemp = 0f;
    private volatile boolean useRoot = false;

    // خيارات العرض الجديدة (بتتحمل من GamePrefs)
    private boolean showFps = true;
    private boolean showCpu = true;
    private boolean showGpu = true;
    private boolean showBat = true;
    private boolean showClose = true;
    private int bgOpacity = 100;   // وضوح الخلفية من 0 لـ 100
    private boolean vertical = false;
    private int styleId = 0;
    private int valueColor = Color.WHITE;
    private int textSizeSp = 16;

    // آخر قيم اتقرت (عشان نعيد الرسم فوراً لما الإعدادات تتغير)
    private volatile int lastFps = -1;
    private volatile float lastCpu = 0f;
    private volatile float lastGpu = 0f;
    private volatile String lastSrc = "No Root";

    private String fpsStatus = "";

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private HandlerThread workerThread;
    private Handler workerHandler;

    // حالة الفريمات
    private volatile String cachedPackage = "";
    private volatile String cachedLayer = "";
    private String fpsSource = "";

    // تخفيف الحمل: الأوامر التقيلة بتتنفذ على فترات مش كل ثانية
    private volatile long lastTempMs = 0;
    private android.os.PowerManager powerManager;
    private float cachedCpu = 0f;
    private float cachedGpu = 0f;
    private long lastPkgMs = 0;
    private long scanRetryAt = 0;
    // لما وضع الروت يتبدّل، الـ worker نفسه بيصفّر حالة الفريمات (مش الـ main thread)
    private volatile boolean resetRequested = false;

    // fallback: timestats
    private boolean timeStatsEnabled = false;
    private final Map<String, Long> tsPrev = new HashMap<>();
    private long tsPrevTime = 0;

    // Temperature{mValue=45.3, mType=0, ...}   type: 0=CPU 1=GPU 2=BAT 3=SKIN
    private static final Pattern HAL_TEMP = Pattern.compile("mValue=(-?[\\d.]+),\\s*mType=(-?\\d+)");

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            batteryTemp = intent.getIntExtra("temperature", 0) / 10.0f;
        }
    };

    private final BroadcastReceiver settingsReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateSettings();
        }
    };

    private final Runnable renderRunnable = new Runnable() {
        @Override
        public void run() {
            renderStats();
        }
    };

    private final Runnable updateRunnable = new Runnable() {
        @Override
        public void run() {
            long start = SystemClock.uptimeMillis();
            boolean screenOn = true;
            try {
                if (powerManager == null) powerManager = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (powerManager != null) screenOn = powerManager.isInteractive();
            } catch (Throwable ignored) {}
            if (screenOn) {
                try {
                    doUpdate();
                } catch (Throwable ignored) {}
            }
            long delay = screenOn ? Math.max(200, 1000 - (SystemClock.uptimeMillis() - start)) : 3000;
            Handler h = workerHandler;
            if (h != null) h.postDelayed(this, delay);
        }
    };

    private static int parseColorSafe(String hex, int fallback) {
        try {
            return Color.parseColor(hex);
        } catch (Throwable t) {
            return fallback;
        }
    }

    public void updateSettings() {
        if (statsText == null) return;
        SharedPreferences prefs = getSharedPreferences("GamePrefs", 0);
        boolean wasRoot = useRoot;
        useRoot = prefs.getBoolean("useRoot", false);
        if (wasRoot != useRoot) resetRequested = true;
        int textSize = prefs.getInt("textSize", 16);
        String textColorHex = prefs.getString("textColor", "#FFFFFF");
        valueColor = parseColorSafe(textColorHex, Color.WHITE);
        textSizeSp = textSize;
        loadOverlayPrefs(prefs);
        statsText.setTextSize(textSize);
        applyLook();
        applyTextLimits();
        renderStats();
    }

    /** يقرا خيارات الشكل الجديدة (الفريمات / الحرارة / الترتيب / الشكل) */
    private void loadOverlayPrefs(SharedPreferences prefs) {
        // نفس المفاتيح اللي MainActivity بتحفظها
        showFps = prefs.getBoolean("showFps", true);
        boolean oldTemp = prefs.getBoolean("showTemp", true); // مفتاح قديم (لو موجود)
        showCpu = prefs.getBoolean("showCpu", oldTemp);
        showGpu = prefs.getBoolean("showGpu", oldTemp);
        showBat = prefs.getBoolean("showBat", oldTemp);
        showClose = prefs.getBoolean("showClose", true);
        bgOpacity = prefs.getInt("bgOpacity", 100);
        vertical = prefs.getBoolean("isVertical", false);
        styleId = prefs.getInt("overlayStyle", 1) - 1; // التطبيق بيحفظ من 1 لـ 5
    }

    private void applyLook() {
        if (rootView == null || statsText == null || closeBtn == null) return;
        Styles.apply(this, Styles.get(styleId), rootView, statsText, closeBtn, textSizeSp, vertical, valueColor, bgOpacity);
        closeBtn.setVisibility(showClose ? View.VISIBLE : View.GONE);
    }

    /**
     * إصلاح اختفاء علامة X: بنحدد أقصى عرض للنص بحيث دايماً يفضل مكان للـ X
     * مهما كبرت الخط (قبل كده النص كان بياخد عرض الشاشة كله والـ X بتتزق بره).
     */
    private void applyTextLimits() {
        if (statsText == null || closeBtn == null || rootView == null) return;
        int screenW = realScreenWidth();
        int offsetX = overlayParams != null ? Math.max(overlayParams.x, 0) : 0;
        screenW = Math.max(screenW - offsetX - safeInsetsX(), 1);
        closeBtn.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int closeW = closeBtn.getMeasuredWidth();
        int margins = 0;
        if (closeBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) closeBtn.getLayoutParams();
            margins = lp.leftMargin + lp.rightMargin;
        }
        if (closeBtn.getVisibility() == View.GONE) {
            closeW = 0;
            margins = 0;
        }
        float d = getResources().getDisplayMetrics().density;
        int reserved = closeW + margins + rootView.getPaddingLeft() + rootView.getPaddingRight() + (int) (8 * d);
        statsText.setMaxWidth(Math.max(screenW - reserved, (int) (60 * d)));
    }

    /** space the system keeps on the left/right (notch, gesture bar) in landscape */
    private int safeInsetsX() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsets wi = windowManager.getCurrentWindowMetrics().getWindowInsets();
                android.graphics.Insets in = wi.getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                return in.left + in.right;
            }
        } catch (Throwable ignored) { }
        return 0;
    }

    /** real screen width right now (changes on rotation), not the stale resources value */
    private int realScreenWidth() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                return windowManager.getCurrentWindowMetrics().getBounds().width();
            }
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            windowManager.getDefaultDisplay().getRealMetrics(dm);
            return dm.widthPixels;
        } catch (Throwable t) {
            return getResources().getDisplayMetrics().widthPixels;
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        try { applyTextLimits(); } catch (Throwable ignored) {}
    }

    /** يبني النص حسب الخيارات ويعرضه (بيتنفذ على الـ main thread) */
    private void renderStats() {
        if (statsText == null) return;
        statsText.setText(Styles.compose(Styles.get(styleId), vertical, showFps, showCpu, showGpu, showBat,
                lastFps, lastCpu, lastGpu, batteryTemp, valueColor));
    }

    // ===================== تشغيل الأوامر =====================

    private Process startProcess(String cmd) {
        String full = cmd + " 2>/dev/null";
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0) {
                Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
                m.setAccessible(true);
                return (Process) m.invoke(null, new String[]{"sh", "-c", full}, null, null);
            }
        } catch (Throwable ignored) {}
        try {
            return Runtime.getRuntime().exec(new String[]{"su", "-c", full});
        } catch (Throwable e) {
            return null;
        }
    }

    /** يشغل الأمر ويرجع الناتج كله، ويقفل الـ process */
    private String exec(String cmd) {
        if (!useRoot) return null;
        Process p = null;
        try {
            p = startProcess(cmd);
            if (p == null) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    // ===================== درجات الحرارة =====================

    private static float normalize(float v) {
        if (v > 1000f) return v / 1000f;
        if (v > 200f) return v / 10f;
        return v;
    }

    private static boolean sane(float v) {
        return v > 15f && v < 130f;
    }

    /** يرجع {cpu, gpu}، و0 معناها مش متاحة */
    private float[] readCpuGpuTemp() {
        float cpu = 0f, gpu = 0f;

        String out = exec("dumpsys thermalservice");
        if (out != null) {
            int idx = out.indexOf("Current temperatures from HAL");
            String section = idx >= 0 ? out.substring(idx) : out;
            Matcher m = HAL_TEMP.matcher(section);
            while (m.find()) {
                try {
                    float v = Float.parseFloat(m.group(1));
                    int type = Integer.parseInt(m.group(2));
                    if (!sane(v)) continue;
                    if (type == 0 && v > cpu) cpu = v;
                    else if (type == 1 && v > gpu) gpu = v;
                } catch (Exception ignored) {}
            }
        }

        if (cpu == 0f) {
            String zones = exec("for z in /sys/class/thermal/thermal_zone*; do echo \"$(cat $z/type) $(cat $z/temp)\"; done");
            if (zones != null) {
                for (String line : zones.split("\n")) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length < 2) continue;
                    String type = parts[0].toLowerCase(Locale.US);
                    float v;
                    try {
                        v = normalize(Float.parseFloat(parts[parts.length - 1]));
                    } catch (Exception e) {
                        continue;
                    }
                    if (!sane(v)) continue;
                    if (type.contains("gpu") || type.contains("mali")) {
                        if (v > gpu) gpu = v;
                    } else if (type.contains("cpu") || type.contains("soc") || type.contains("cluster")
                            || type.contains("big") || type.contains("little") || type.contains("tsens")) {
                        if (v > cpu) cpu = v;
                    }
                }
            }
        }
        return new float[]{cpu, gpu};
    }

    // ===================== الفريمات =====================

    private String getForegroundPackage() {
        String out = exec("dumpsys window | grep -m 4 -E 'mCurrentFocus|mFocusedApp'");
        if (out == null) return "";
        for (String line : out.split("\n")) {
            int i = line.indexOf(" u0 ");
            if (i == -1) continue;
            String rest = line.substring(i + 4).trim();
            if (!rest.contains("/")) continue;
            String pkg = rest.split("/")[0].trim();
            if (!pkg.isEmpty() && !pkg.equals(getPackageName())) return pkg;
        }
        return "";
    }

    private static long parseTs(String s) {
        try {
            long t = Long.parseLong(s);
            return (t <= 0 || t == Long.MAX_VALUE) ? -1 : t;
        } catch (Exception e) {
            return -1;
        }
    }

    /** يعد الفريمات اللي اتعرضت في آخر ثانية للطبقة دي (-1 = الأمر فشل) */
    private int fpsFromLayer(String layer) {
        String out = exec("dumpsys SurfaceFlinger --latency '" + layer.replace("'", "'\\''") + "'");
        if (out == null) return -1;
        String[] lines = out.split("\n");
        long[] ts = new long[lines.length];
        int n = 0;
        long newest = 0;
        for (int i = 1; i < lines.length; i++) { // أول سطر = refresh period
            String[] p = lines[i].trim().split("\\s+");
            if (p.length < 3) continue;
            long t = parseTs(p[1]);          // actual present time
            if (t < 0) t = parseTs(p[0]);    // desired present time
            if (t < 0) continue;
            ts[n++] = t;
            if (t > newest) newest = t;
        }
        if (n == 0) return 0;
        if (System.nanoTime() - newest > 1_500_000_000L) return 0; // الطبقة واقفة
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (ts[i] > newest - 1_000_000_000L) count++;
        }
        return count;
    }

    /** يدور على طبقة اللعبة اللي فيها فريمات. بيرجع 0 لو ملقاش. */
    private int scanLayers(String pkg) {
        String list = exec("dumpsys SurfaceFlinger --list");
        if (list == null) {
            return 0;
        }
        String[] ls = list.split("\n");

        int best = 0;
        String bestLayer = "";
        int matched = 0;

        // الأجهزة الجديدة بترجّع "RequestedLayerState{الاسم parentId=...}" بدل الاسم لوحده
        java.util.ArrayList<String> cands = new java.util.ArrayList<>();
        for (String raw : ls) {
            String layer = extractLayerName(raw);
            if (layer.isEmpty() || !layer.contains(pkg)) continue;
            if (layer.startsWith("Background for") || layer.startsWith("Bounds for")) continue;
            if (layer.startsWith("SurfaceView")) cands.add(0, layer); // SurfaceView الأول
            else cands.add(layer);
        }
        for (String layer : cands) {
            if (++matched > 6) break;
            int f = fpsFromLayer(layer);
            if (f > best) {
                best = f;
                bestLayer = layer;
            }
            if (best >= 20 && layer.startsWith("SurfaceView")) break;
        }
        if (best > 0) {
            cachedLayer = bestLayer;
            return best;
        }
        return 0;
    }

    private static String extractLayerName(String line) {
        line = line.trim();
        String prefix = "RequestedLayerState{";
        if (line.startsWith(prefix)) {
            line = line.substring(prefix.length());
            int i = line.indexOf(" parentId=");
            if (i >= 0) line = line.substring(0, i);
        }
        return line.trim();
    }

    /** Fallback: timestats بيدي totalFrames لكل طبقة، فنحسب الفرق بين قراءتين */
    private int fpsFromTimeStats(String pkg) {
        if (!timeStatsEnabled) {
            exec("dumpsys SurfaceFlinger --timestats -enable");
            timeStatsEnabled = true;
        }
        String out = exec("dumpsys SurfaceFlinger --timestats -dump");
        if (out == null || out.isEmpty()) {
            return -1;
        }

        Map<String, Long> cur = new HashMap<>();
        String layer = null;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("layerName")) {
                int eq = line.indexOf('=');
                layer = eq >= 0 ? line.substring(eq + 1).trim() : null;
            } else if (line.startsWith("totalFrames") && layer != null) {
                int eq = line.indexOf('=');
                if (eq >= 0 && layer.contains(pkg)) {
                    try {
                        cur.put(layer, Long.parseLong(line.substring(eq + 1).trim()));
                    } catch (Exception ignored) {}
                }
                layer = null;
            }
        }

        long now = System.nanoTime();
        int fps = -1;
        if (tsPrevTime > 0 && !cur.isEmpty()) {
            double sec = (now - tsPrevTime) / 1e9;
            long bestDelta = -1;
            for (Map.Entry<String, Long> e : cur.entrySet()) {
                Long prev = tsPrev.get(e.getKey());
                if (prev == null || e.getValue() < prev) continue;
                long d = e.getValue() - prev;
                if (d > bestDelta) bestDelta = d;
            }
            if (bestDelta >= 0 && sec > 0.2) fps = (int) Math.round(bestDelta / sec);
        }
        tsPrev.clear();
        tsPrev.putAll(cur);
        tsPrevTime = now;
        return fps;
    }

    /** يرجع -1 لو مفيش قراءة */
    private int readFps() {
        fpsStatus = "";

        // اللعبة اللي شغالة بنفحصها كل 5 ثواني (2 ثانية لو مفيش لعبة) بدل كل ثانية
        long now = SystemClock.uptimeMillis();
        long gap = cachedPackage.isEmpty() ? 3000 : 5000;
        if (now - lastPkgMs >= gap) {
            lastPkgMs = now;
            String p = getForegroundPackage();
            if (!p.equals(cachedPackage)) {
                cachedPackage = p;
                cachedLayer = "";
                tsPrev.clear();
                tsPrevTime = 0;
                scanRetryAt = 0;
            }
        }
        String pkg = cachedPackage;
        if (pkg.isEmpty()) {
            fpsSource = "";
            fpsStatus = "no-pkg";
            return -1;
        }

        int fps = -1;
        String cl = cachedLayer;
        if (!cl.isEmpty()) {
            fps = fpsFromLayer(cl);
        }
        if (fps <= 0) {
            cachedLayer = "";
            // لو البحث فشل قريب، منعيدوش على طول (ده كان بيحمّل الجهاز)
            if (now < scanRetryAt) {
                fpsSource = "";
                fpsStatus = "no-frames";
                return -1;
            }
            fps = scanLayers(pkg);
        }
        if (fps > 0) {
            fpsSource = shortName(pkg);
            tsPrev.clear();
            tsPrevTime = 0;
            scanRetryAt = 0;
            return fps;
        }
        scanRetryAt = now + 4000;

        int tsFps = fpsFromTimeStats(pkg);
        if (tsFps >= 0) {
            fpsSource = "stats";
            return tsFps;
        }

        fpsSource = "";
        fpsStatus = "no-frames";
        return -1;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > n ? s.substring(0, n) + ".." : s;
    }

    private static String shortName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        String[] parts = pkg.split("\\.");
        String s = parts[parts.length - 1];
        return s.length() > 12 ? s.substring(0, 12) + ".." : s;
    }

    // ===================== التحديث =====================

    private void doUpdate() {
        if (resetRequested) {
            resetRequested = false;
            cachedPackage = ""; cachedLayer = ""; tsPrev.clear(); tsPrevTime = 0;
            lastPkgMs = 0; scanRetryAt = 0; lastTempMs = 0; timeStatsEnabled = false;
        }
        int fpsVal = -1;
        float cpu = 0f, gpu = 0f;
        String src = "No Root";

        if (useRoot) {
            long nowMs = SystemClock.uptimeMillis();
            if (lastTempMs == 0 || nowMs - lastTempMs >= 5000) {
                float[] t = readCpuGpuTemp();
                cachedCpu = t[0];
                cachedGpu = t[1];
                lastTempMs = nowMs;
            }
            cpu = cachedCpu;
            gpu = cachedGpu;

            int fps = readFps();
            if (fps >= 0 && windowManager != null) {
                float refresh = windowManager.getDefaultDisplay().getRefreshRate();
                if (fps > refresh + 5) fps = Math.round(refresh);
            }
            currentFps = Math.max(fps, 0);
            fpsVal = fps;
            src = fpsSource.isEmpty() ? (fpsStatus.isEmpty() ? "?" : fpsStatus) : fpsSource;
        }

        lastFps = fpsVal;
        lastCpu = cpu;
        lastGpu = gpu;
        lastSrc = src;
        uiHandler.post(renderRunnable);
    }

    // ===================== دورة حياة السيرفس =====================

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        SharedPreferences prefs = getSharedPreferences("GamePrefs", 0);
        useRoot = prefs.getBoolean("useRoot", false);
        int textSize = prefs.getInt("textSize", 16);
        String textColorHex = prefs.getString("textColor", "#FFFFFF");

        valueColor = parseColorSafe(textColorHex, Color.WHITE);
        textSizeSp = textSize;
        loadOverlayPrefs(prefs);

        rootView = new OverlayRow(this);
        rootView.setOrientation(LinearLayout.HORIZONTAL);
        rootView.setGravity(Gravity.CENTER_VERTICAL);

        statsText = new TextView(this);
        statsText.setTextColor(valueColor);
        statsText.setTextSize(textSize);
        statsText.setText("Loading...");

        closeBtn = new TextView(this);
        closeBtn.setText("X");
        closeBtn.setTextSize(textSize + 2);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopSelf();
            }
        });

        rootView.addView(statsText);
        rootView.addView(closeBtn);

        // الشكل + حدود العرض (الـ padding والخلفية بقوا جوه Styles.apply)
        applyLook();
        applyTextLimits();

        int layoutFlag = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        final WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28) {
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        params.gravity = Gravity.TOP | Gravity.START;
        overlayParams = params;
        params.x = 0;
        params.y = 100;

        // حساسية السحب: ضعف touchSlop عشان الضغطة العادية ماتتحسبش سحب
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2;

        rootView.setOnTouchListener(new View.OnTouchListener() {
            private float initialTouchX, initialTouchY;
            private int initialX, initialY;
            private long downTime;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downTime = SystemClock.uptimeMillis();
                        moved = false;
                        initialX = params.x;
                        initialY = params.y;
                        initialTouchX = event.getRawX();
                        initialTouchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - initialTouchX;
                        float dy = event.getRawY() - initialTouchY;
                        if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) moved = true;
                        if (moved) {
                            params.x = initialX + (int) dx;
                            params.y = initialY + (int) dy;
                            applyTextLimits();
                            try {
                                windowManager.updateViewLayout(rootView, params);
                            } catch (Throwable ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        return true;
                }
                return false;
            }
        });

        windowManager.addView(rootView, params);

        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));

        // Android 13+: لازم flag للـ receiver الداخلي (RECEIVER_NOT_EXPORTED = 4)
        IntentFilter settingsFilter = new IntentFilter("UPDATE_OVERLAY_SETTINGS");
        boolean registered = false;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                Method m = Context.class.getMethod("registerReceiver", BroadcastReceiver.class, IntentFilter.class, int.class);
                m.invoke(this, settingsReceiver, settingsFilter, 4);
                registered = true;
            } catch (Throwable ignored) {}
        }
        if (!registered) {
            registerReceiver(settingsReceiver, settingsFilter);
        }

        workerThread = new HandlerThread("MonitorWorker", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());
        workerHandler.post(updateRunnable);
        instance = this;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
        Handler h = workerHandler;
        workerHandler = null;
        if (h != null) h.removeCallbacksAndMessages(null);
        if (workerThread != null) workerThread.quitSafely();
        uiHandler.removeCallbacksAndMessages(null);
        if (rootView != null) {
            try { windowManager.removeView(rootView); } catch (Exception ignored) {}
        }
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(settingsReceiver); } catch (Exception ignored) {}

        // رجّع timestats زي ما كان (على thread منفصل عشان ما نبلوكش الـ main)
        if (timeStatsEnabled) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    exec("dumpsys SurfaceFlinger --timestats -disable");
                }
            }).start();
        }
    }

    // ===================== أشكال الأوفرلاي =====================
    // الـ Service واللوحة (OverlayOptionsPanel) بيستخدموا نفس الكود ده،
    // عشان المعاينة اللي في التطبيق تطلع زي الأوفرلاي بالظبط.

    public static final int STYLE_COUNT = 5;

    /** مواصفات شكل واحد (ألوان / خطوط / فاصل / شكل الـ X) */
    public static final class Look {
        final int id;
        public final String name;
        String sep = " | ";
        int sepColor = 0;          // 0 = نفس لون الأرقام
        boolean colon = true;      // "FPS: 60" ولا "FPS 60"
        int labelColor = 0;        // 0 = نفس لون الأرقام
        String labelFont = null;
        String valueFont = null;
        boolean boldValues = false;
        int glow = 0;              // 0 = من غير توهج
        boolean smart = false;     // ألوان حسب الأداء (أخضر/أصفر/أحمر)
        int borderDp = 0;
        int closeColor = 0xFFFF5555;
        int closeShape = 0;        // 0 بدون، 1 دايرة، 2 مستطيل
        int closeFill = 0;
        int closeStroke = 0;

        Look(int id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /**
     * Row = [stats text][X]. The X is measured FIRST and the text gets only the width that is
     * left from what the system really offers, so the X can never be squeezed out.
     */
    static final class OverlayRow extends LinearLayout {
        OverlayRow(Context c) {
            super(c);
            setBaselineAligned(false);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            if (getChildCount() != 2 || getOrientation() != HORIZONTAL) {
                super.onMeasure(wSpec, hSpec);
                return;
            }
            View stats = getChildAt(0);
            View close = getChildAt(1);
            LayoutParams sl = (LayoutParams) stats.getLayoutParams();
            LayoutParams cl = (LayoutParams) close.getLayoutParams();
            int wMode = MeasureSpec.getMode(wSpec);
            int wSize = MeasureSpec.getSize(wSpec);
            int padH = getPaddingLeft() + getPaddingRight();
            int padV = getPaddingTop() + getPaddingBottom();

            int closeW = 0, closeH = 0, cm = 0;
            if (close.getVisibility() != GONE) {
                close.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                closeW = close.getMeasuredWidth();
                closeH = close.getMeasuredHeight() + cl.topMargin + cl.bottomMargin;
                cm = cl.leftMargin + cl.rightMargin;
            }
            int sm = sl.leftMargin + sl.rightMargin;

            int statsWSpec;
            if (wMode == MeasureSpec.UNSPECIFIED) {
                statsWSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            } else {
                int left = Math.max(wSize - padH - closeW - cm - sm, 1);
                statsWSpec = MeasureSpec.makeMeasureSpec(left, MeasureSpec.AT_MOST);
            }
            stats.measure(statsWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));

            int contentW = stats.getMeasuredWidth() + sm + closeW + cm;
            int contentH = Math.max(stats.getMeasuredHeight() + sl.topMargin + sl.bottomMargin, closeH);
            setMeasuredDimension(resolveSize(contentW + padH, wSpec),
                    resolveSize(contentH + padV, hSpec));
        }
    }

    public static final class Styles {
        private static final Look[] ALL = build();

        private static Look[] build() {
            Look[] a = new Look[STYLE_COUNT];
            Look k;

            // 0) Classic: نفس الشكل الأصلي بالظبط
            a[0] = new Look(0, "Classic");

            // 1) Neon: إطار سماوي متوهج + أرقام بيضا
            k = new Look(1, "Neon");
            k.sep = " \u2022 ";
            k.sepColor = 0xFFFF2BD6;
            k.colon = false;
            k.labelColor = 0xFF00E5FF;
            k.labelFont = "sans-serif-medium";
            k.valueFont = "sans-serif-medium";
            k.boldValues = true;
            k.glow = 0xFF00E5FF;
            k.borderDp = 2;
            k.closeColor = 0xFFFF2BD6;
            k.closeShape = 1;
            k.closeStroke = 0xFFFF2BD6;
            a[1] = k;

            // 2) Glass: زجاج غامق شفاف بحدود رفيعة
            k = new Look(2, "Glass");
            k.sepColor = 0x4DFFFFFF;
            k.colon = false;
            k.labelColor = 0xB3FFFFFF;
            k.labelFont = "sans-serif-light";
            k.valueFont = "sans-serif-medium";
            k.closeColor = 0xF2FFFFFF;
            k.closeShape = 1;
            k.closeFill = 0x33FFFFFF;
            a[2] = k;

            // 3) Matrix: تيرمنال أخضر
            k = new Look(3, "Matrix");
            k.sepColor = 0xFF1F8F3A;
            k.labelColor = 0xFF00FF41;
            k.labelFont = "monospace";
            k.valueFont = "monospace";
            k.boldValues = true;
            k.glow = 0xFF00FF41;
            k.closeColor = 0xFF00FF41;
            k.closeShape = 2;
            k.closeStroke = 0xFF00FF41;
            a[3] = k;

            // 4) Gamer: إطار RGB متدرج + أرقام بتتلون حسب الأداء
            k = new Look(4, "Gamer");
            k.sepColor = 0x88FF4DA6;
            k.colon = false;
            k.labelColor = 0xFFA5B0D6;
            k.labelFont = "sans-serif-condensed";
            k.valueFont = "sans-serif-condensed";
            k.boldValues = true;
            k.smart = true;
            k.borderDp = 2;
            k.closeColor = 0xFFFFFFFF;
            k.closeShape = 1;
            k.closeFill = 0xFFFF3D71;
            a[4] = k;
            return a;
        }

        public static Look get(int id) {
            return ALL[(id >= 0 && id < ALL.length) ? id : 0];
        }

        private static int px(float d, float v) {
            return Math.max(1, Math.round(v * d));
        }

        public static Drawable background(Look k, float d) {
            switch (k.id) {
                case 1: { // Neon
                    GradientDrawable halo = new GradientDrawable();
                    halo.setColor(0x2E00E5FF);
                    halo.setCornerRadius(14 * d);
                    GradientDrawable core = new GradientDrawable();
                    core.setColor(0xEB05060F);
                    core.setStroke(px(d, 1.5f), 0xFF00E5FF);
                    core.setCornerRadius(12 * d);
                    LayerDrawable ld = new LayerDrawable(new Drawable[]{halo, core});
                    int in = px(d, 2);
                    ld.setLayerInset(1, in, in, in, in);
                    return ld;
                }
                case 2: { // Glass
                    GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[]{0x99303A52, 0x80151A26});
                    g.setCornerRadius(20 * d);
                    g.setStroke(px(d, 1), 0x55FFFFFF);
                    return g;
                }
                case 3: { // Matrix
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(0xE6000A00);
                    g.setCornerRadius(3 * d);
                    g.setStroke(px(d, 1), 0xCC00FF41);
                    return g;
                }
                case 4: { // Gamer (إطار متدرج = طبقتين)
                    GradientDrawable outer = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                            new int[]{0xFFFF0A78, 0xFF8A2BE2, 0xFF00E5FF});
                    outer.setCornerRadius(14 * d);
                    GradientDrawable inner = new GradientDrawable();
                    inner.setColor(0xF2090912);
                    inner.setCornerRadius(12 * d);
                    LayerDrawable ld = new LayerDrawable(new Drawable[]{outer, inner});
                    int in = px(d, 2);
                    ld.setLayerInset(1, in, in, in, in);
                    return ld;
                }
                default: { // Classic: الخلفية الأصلية
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(Color.parseColor("#99000000"));
                    g.setCornerRadius(30.0f);
                    return g;
                }
            }
        }

        private static int heat(float v, float warn, float hot) {
            if (v <= 0) return 0;
            if (v >= hot) return 0xFFFF5252;
            if (v >= warn) return 0xFFFFC400;
            return 0xFF00E676;
        }

        private static String temp(float v) {
            return String.format(Locale.US, "%.1f\u00B0C", v);
        }

        /** يبني نص الأوفرلاي (أفقي أو رأسي) حسب الاختيارات */
        public static CharSequence compose(Look k, boolean vertical, boolean showFps,
                                           boolean showCpu, boolean showGpu, boolean showBat,
                                           int fps, float cpu, float gpu, float bat, int valueColor) {
            SpannableStringBuilder sb = new SpannableStringBuilder();
            if (showFps) {
                int c = valueColor;
                if (k.smart && fps >= 0) c = fps >= 50 ? 0xFF00E676 : (fps >= 30 ? 0xFFFFC400 : 0xFFFF5252);
                item(sb, k, vertical, "FPS", fps >= 0 ? String.valueOf(fps) : "--", c);
            }
            if (showCpu) {
                int c = (k.smart && heat(cpu, 65, 80) != 0) ? heat(cpu, 65, 80) : valueColor;
                item(sb, k, vertical, "CPU", cpu > 0 ? temp(cpu) : "--", c);
            }
            if (showGpu) {
                int c = (k.smart && heat(gpu, 65, 80) != 0) ? heat(gpu, 65, 80) : valueColor;
                item(sb, k, vertical, "GPU", gpu > 0 ? temp(gpu) : "--", c);
            }
            if (showBat) {
                int c = (k.smart && heat(bat, 38, 43) != 0) ? heat(bat, 38, 43) : valueColor;
                item(sb, k, vertical, "BAT", temp(bat), c);
            }
            if (sb.length() == 0) sb.append("--");
            return sb;
        }

        private static void item(SpannableStringBuilder sb, Look k, boolean vertical,
                                 String label, String value, int valueColor) {
            int fl = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
            if (sb.length() > 0) {
                if (vertical) {
                    sb.append('\n');
                } else {
                    int s0 = sb.length();
                    sb.append(k.sep);
                    if (k.sepColor != 0) sb.setSpan(new ForegroundColorSpan(k.sepColor), s0, sb.length(), fl);
                }
            }
            int s = sb.length();
            sb.append(label).append(k.colon ? ": " : " ");
            int e = sb.length();
            if (k.labelColor != 0) sb.setSpan(new ForegroundColorSpan(k.labelColor), s, e, fl);
            if (k.labelFont != null) sb.setSpan(new TypefaceSpan(k.labelFont), s, e, fl);
            sb.append(value);
            int ve = sb.length();
            sb.setSpan(new ForegroundColorSpan(valueColor), e, ve, fl);
            if (k.valueFont != null) sb.setSpan(new TypefaceSpan(k.valueFont), e, ve, fl);
            if (k.boldValues) sb.setSpan(new StyleSpan(Typeface.BOLD), e, ve, fl);
        }

        /** يطبّق الشكل على الـ views (بيستخدمه الأوفرلاي نفسه ومعاينة اللوحة) */
        public static void apply(Context ctx, Look k, LinearLayout root, TextView stats, TextView close,
                                 int textSizeSp, boolean vertical, int valueColor, int bgPercent) {
            float d = ctx.getResources().getDisplayMetrics().density;
            if (Build.VERSION.SDK_INT >= 17) root.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            Drawable bgd = background(k, d);
            if (bgPercent < 100) bgd.setAlpha(Math.round(255f * Math.max(0, bgPercent) / 100f));
            root.setBackground(bgd);
            root.setGravity(Gravity.CENTER_VERTICAL);

            stats.setTextColor(valueColor);
            if (k.glow != 0) stats.setShadowLayer(px(d, 4), 0, 0, k.glow);
            else stats.setShadowLayer(0, 0, 0, 0);

            int closeSp = Math.max(textSizeSp + 2, 12); // الـ X ماتصغرش عن 12 عشان تتضغط
            close.setTextSize(closeSp);
            close.setTextColor(k.closeColor);

            LinearLayout.LayoutParams lp = null;
            if (close.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                lp = (LinearLayout.LayoutParams) close.getLayoutParams();
            }
            if (lp == null) {
                lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
            }
            lp.gravity = vertical ? Gravity.TOP : Gravity.CENTER_VERTICAL;

            if (k.id == 0) {
                // Classic: نفس القيم الأصلية (px)
                root.setPadding(20, 15, 20, 15);
                stats.setPadding(0, 0, 20, 0);
                lp.leftMargin = 0;
                close.setPadding(10, 0, 10, 0);
                close.setMinWidth(0);
                close.setMinHeight(0);
                close.setGravity(Gravity.TOP | Gravity.START);
                close.setIncludeFontPadding(true);
                close.setTypeface(Typeface.DEFAULT);
                close.setBackground(null);
            } else {
                int ph = px(d, 12 + k.borderDp);
                int pv = px(d, 8 + k.borderDp);
                root.setPadding(ph, pv, ph, pv);
                stats.setPadding(0, 0, 0, 0);
                lp.leftMargin = px(d, 10);
                close.setPadding(0, 0, 0, 0);
                close.setTypeface(Typeface.DEFAULT_BOLD);
                float xPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, closeSp,
                        ctx.getResources().getDisplayMetrics());
                int box = Math.round(xPx * 1.6f);
                close.setMinWidth(box);
                close.setMinHeight(box);
                close.setGravity(Gravity.CENTER);
                close.setIncludeFontPadding(false);
                GradientDrawable cb = new GradientDrawable();
                cb.setShape(k.closeShape == 2 ? GradientDrawable.RECTANGLE : GradientDrawable.OVAL);
                if (k.closeShape == 2) cb.setCornerRadius(2 * d);
                if (k.closeFill != 0) cb.setColor(k.closeFill);
                if (k.closeStroke != 0) cb.setStroke(px(d, 1.5f), k.closeStroke);
                close.setBackground(cb);
            }
            close.setLayoutParams(lp);
        }
    }
}

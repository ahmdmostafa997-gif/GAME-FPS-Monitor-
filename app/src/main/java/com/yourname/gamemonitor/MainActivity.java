package com.yourname.gamemonitor;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.initialization.InitializationStatus;
import com.google.android.gms.ads.initialization.OnInitializationCompleteListener;
import com.unity3d.ads.IUnityAdsInitializationListener;
import com.unity3d.ads.UnityAds;
import com.unity3d.services.banners.BannerErrorInfo;
import com.unity3d.services.banners.BannerView;
import com.unity3d.services.banners.UnityBannerSize;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    // ===== إعلانات Unity (بانر في شاشة الإعدادات بس) =====
    private static final String UNITY_GAME_ID = "800527002";
    private static final String UNITY_BANNER_ID = "BP_Banner_Android";
    // false = إعلانات حقيقية (بتجيب فلوس). true = تجريبية بس
    private static final boolean UNITY_TEST_MODE = false;
    private static boolean unityInitDone = false;
    // AdMob (الأول). لو فشل بنجرب Unity
    private static final String ADMOB_BANNER_ID = "ca-app-pub-7550161623695705/1056051356";
    private static boolean admobInitDone = false;
    private AdView adView;
    private String adLog = "";
    // true = اعرض سبب فشل الإعلان تحت الشاشة (للتشخيص بس)
    private static final boolean SHOW_AD_ERRORS = true;
    private boolean uiStarted = false;
    private final Runnable bannerRetry = new Runnable() {
        @Override public void run() {
            if (!uiStarted || isFinishing()) return;
            destroyBanner();
            loadBanner();
        }
    };
    private FrameLayout bannerBox;
    private BannerView bannerView;

    private static final String[] STYLE_AR = {"كلاسيك", "نيون", "زجاجي", "ماتريكس", "جيمر"};

    private Switch switchRoot;
    private Switch switchFps;
    private Switch switchCpu;
    private Switch switchGpu;
    private Switch switchBat;
    private Switch switchVertical;
    private Switch switchClose;
    private SeekBar seekTextSize;
    private SeekBar seekOpacity;
    private TextView tvOpacity;
    private android.widget.HorizontalScrollView styleScroll;
    private RadioGroup radioGroupColor;
    private TextView tvTextSize;
    private TextView tvStyleName;
    private TextView tvShizuku;
    private LinearLayout styleStrip;

    // المعاينة
    private LinearLayout previewRoot;
    private TextView previewText;
    private TextView previewClose;

    private final LinearLayout[] chips = new LinearLayout[OverlayService.STYLE_COUNT];
    private final TextView[] chipNames = new TextView[OverlayService.STYLE_COUNT];
    private int selectedStyle = 1; // من 1 لـ 5
    private float density;

    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean shizukuRequested = false;
    private final Runnable shizukuRecheck = new Runnable() {
        @Override
        public void run() {
            refreshShizukuStatus();
        }
    };

    private void refreshShizukuStatus() {
        boolean ok = false;
        try {
            if (rikka.shizuku.Shizuku.pingBinder()) {
                if (rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    ok = true;
                } else if (!shizukuRequested) {
                    shizukuRequested = true;
                    rikka.shizuku.Shizuku.requestPermission(100);
                }
            }
        } catch (Throwable e) {
            // شيزوكو مش متثبت على الجهاز
        }
        if (tvShizuku == null) return;
        if (ok) {
            tvShizuku.setText("● Shizuku متصل");
            tvShizuku.setTextColor(Color.parseColor("#00E676"));
        } else {
            tvShizuku.setText("● Shizuku غير متصل");
            tvShizuku.setTextColor(Color.parseColor("#FFC400"));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshShizukuStatus();
    }

    private static final String FEEDBACK_EMAIL = "ahmdmostafa997@gmail.com";

    /** زرار "الإبلاغ عن مشكلة" في آخر شاشة الإعدادات */
    private void setupFeedbackButton() {
        try {
            ViewGroup content = (ViewGroup) findViewById(android.R.id.content);
            ViewGroup scroll = (ViewGroup) content.getChildAt(0);
            ViewGroup inner = (ViewGroup) scroll.getChildAt(0);
            Button btn = new Button(this);
            btn.setText("الإبلاغ عن مشكلة / اقتراح");
            btn.setAllCaps(false);
            btn.setTextColor(Color.parseColor("#22D3EE"));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#141A26"));
            bg.setStroke((int) (1 * density), Color.parseColor("#22D3EE"));
            bg.setCornerRadius(16 * density);
            btn.setBackground(bg);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendFeedback(); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) (52 * density));
            lp.topMargin = (int) (16 * density);
            inner.addView(btn, lp);
        } catch (Throwable ignored) {
        }
    }

    /** يفتح تطبيق الإيميل برسالة جاهزة فيها معلومات الجهاز */
    private void sendFeedback() {
        String ver = "?";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        String body = "اكتب مشكلتك أو اقتراحك هنا:\n\n\n"
                + "----- معلومات الجهاز (متمسحهاش) -----\n"
                + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "App: " + ver + "\n"
                + "Root/Shizuku mode: " + getSharedPreferences("GamePrefs", 0).getBoolean("useRoot", false) + "\n";
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
        i.putExtra(Intent.EXTRA_EMAIL, new String[]{FEEDBACK_EMAIL});
        i.putExtra(Intent.EXTRA_SUBJECT, "Game Monitor - مشكلة / اقتراح");
        i.putExtra(Intent.EXTRA_TEXT, body);
        try {
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "مفيش تطبيق إيميل. ابعت على: " + FEEDBACK_EMAIL, Toast.LENGTH_LONG).show();
        }
    }

    /** بيضيف بانر Unity في آخر الشاشة. لو حصل أي خطأ التطبيق يكمل عادي. */
    private void setupBanner() {
        try {
            // بانر ثابت تحت الشاشة بره الـ ScrollView، مش بيغطي أي إعدادات
            ViewGroup content = (ViewGroup) findViewById(android.R.id.content);
            View scroll = content.getChildAt(0);
            content.removeView(scroll);
            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setBackgroundColor(Color.parseColor("#0B0F17"));
            column.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            bannerBox = new FrameLayout(this);
            bannerBox.setMinimumHeight((int) (50 * density));
            column.addView(bannerBox, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content.addView(column, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            loadBanner();
        } catch (Throwable ignored) {
        }
    }

    /** احتياطي: لو AdMob مجابش إعلان نجرب Unity */
    private void startUnityBanner() {
        try {
            if (unityInitDone) { loadUnityBanner(); return; }
            UnityAds.initialize(getApplicationContext(), UNITY_GAME_ID, UNITY_TEST_MODE,
                    new IUnityAdsInitializationListener() {
                        @Override
                        public void onInitializationComplete() {
                            unityInitDone = true;
                            runOnUiThread(new Runnable() {
                                @Override public void run() { loadUnityBanner(); }
                            });
                        }
                        @Override
                        public void onInitializationFailed(final UnityAds.UnityAdsInitializationError error, final String message) {
                            showAdStatus("Unity init failed: " + error + " - " + message);
                            uiHandler.removeCallbacks(bannerRetry);
                            if (uiStarted) uiHandler.postDelayed(bannerRetry, 90000);
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /** بانر AdMob (الأساسي) */
    private void loadBanner() {
        try {
            if (bannerBox == null || adView != null || bannerView != null || isFinishing() || !uiStarted) return;
            if (!admobInitDone) {
                MobileAds.initialize(getApplicationContext(), new OnInitializationCompleteListener() {
                    @Override public void onInitializationComplete(InitializationStatus status) {
                        admobInitDone = true;
                        runOnUiThread(new Runnable() {
                            @Override public void run() { loadBanner(); }
                        });
                    }
                });
                return;
            }
            adView = new AdView(this);
            adView.setAdSize(AdSize.BANNER);
            adView.setAdUnitId(ADMOB_BANNER_ID);
            adView.setAdListener(new AdListener() {
                @Override public void onAdFailedToLoad(LoadAdError error) {
                    if (SHOW_AD_ERRORS) showAdStatus("AdMob failed: [" + error.getCode() + "] " + error.getMessage());
                    try {
                        if (adView != null) { adView.destroy(); }
                        if (bannerBox != null && !SHOW_AD_ERRORS) bannerBox.removeAllViews();
                    } catch (Throwable ignored) { }
                    adView = null;
                    startUnityBanner();
                }
            });
            bannerBox.addView(adView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL));
            adView.loadAd(new AdRequest.Builder().build());
        } catch (Throwable ignored) {
        }
    }

    /** temporary: shows why the ad did not appear (diagnostics) */
    private void showAdStatus(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    if (bannerBox == null) return;
                    adLog = adLog.length() == 0 ? msg : adLog + "\n" + msg;
                    TextView t = new TextView(MainActivity.this);
                    t.setText(adLog);
                    t.setTextColor(Color.parseColor("#FBBF24"));
                    t.setTextSize(11);
                    t.setPadding((int) (12 * density), (int) (6 * density), (int) (12 * density), (int) (6 * density));
                    bannerBox.removeAllViews();
                    bannerBox.addView(t);
                } catch (Throwable ignored) { }
            }
        });
    }

    private void loadUnityBanner() {
        try {
            if (bannerBox == null || bannerView != null || isFinishing() || !uiStarted) return;
            bannerView = new BannerView(this, UNITY_BANNER_ID, new UnityBannerSize(320, 50));
            bannerView.setListener(new BannerView.IListener() {
                @Override public void onBannerLoaded(BannerView b) { }
                public void onBannerShown(BannerView b) { }
                @Override public void onBannerFailedToLoad(BannerView b, BannerErrorInfo info) {
                    if (SHOW_AD_ERRORS) showAdStatus("Banner failed: [" + info.errorCode + "] " + info.errorMessage);
                    // نحاول تاني بعد 90 ثانية (طول ما الشاشة قدامك بس)
                    uiHandler.removeCallbacks(bannerRetry);
                    if (uiStarted) uiHandler.postDelayed(bannerRetry, 90000);
                }
                @Override public void onBannerClick(BannerView b) { }
                @Override public void onBannerLeftApplication(BannerView b) { }
            });
            bannerBox.addView(bannerView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL));
            bannerView.load();
        } catch (Throwable ignored) {
        }
    }

    /** يقفل البانر ويحرر موارده (عشان مايفضلش شغال والتطبيق في الخلفية وإنت بتلعب) */
    private void destroyBanner() {
        try {
            uiHandler.removeCallbacks(bannerRetry);
            if (adView != null) {
                try { adView.destroy(); } catch (Throwable ignored) { }
                adView = null;
            }
            if (bannerView != null) {
                try {
                    BannerView.class.getMethod("destroy").invoke(bannerView);
                } catch (Throwable ignored) { }
            }
            if (bannerBox != null) bannerBox.removeAllViews();
            bannerView = null;
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onStart() {
        super.onStart();
        uiStarted = true;
        if (bannerBox != null && adView == null && bannerView == null) loadBanner();
    }

    @Override
    protected void onStop() {
        uiStarted = false;
        destroyBanner();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyBanner();
        uiHandler.removeCallbacks(shizukuRecheck);
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;
        setupFeedbackButton();
        setupBanner();

        // ربط العناصر بالـ XML
        switchRoot = (Switch) findViewById(R.id.switchRoot);
        switchFps = (Switch) findViewById(R.id.switchFps);
        switchCpu = (Switch) findViewById(R.id.switchCpu);
        switchGpu = (Switch) findViewById(R.id.switchGpu);
        switchBat = (Switch) findViewById(R.id.switchBat);
        switchVertical = (Switch) findViewById(R.id.switchVertical);
        switchClose = (Switch) findViewById(R.id.switchClose);
        seekTextSize = (SeekBar) findViewById(R.id.seekTextSize);
        seekOpacity = (SeekBar) findViewById(R.id.seekOpacity);
        tvOpacity = (TextView) findViewById(R.id.tvOpacity);
        styleScroll = (android.widget.HorizontalScrollView) findViewById(R.id.styleScroll);
        radioGroupColor = (RadioGroup) findViewById(R.id.radioGroupColor);
        tvTextSize = (TextView) findViewById(R.id.tvTextSize);
        tvStyleName = (TextView) findViewById(R.id.tvStyleName);
        tvShizuku = (TextView) findViewById(R.id.tvShizuku);
        styleStrip = (LinearLayout) findViewById(R.id.styleStrip);
        Button btnStart = (Button) findViewById(R.id.btnStart);
        Button btnStop = (Button) findViewById(R.id.btnStop);

        // حالة Shizuku (بنعيد الفحص كذا مرة لأن الاتصال بيوصل متأخر بعد فتح التطبيق)
        refreshShizukuStatus();
        uiHandler.postDelayed(shizukuRecheck, 1000);
        uiHandler.postDelayed(shizukuRecheck, 3000);

        // تحميل الإعدادات المحفوظة
        SharedPreferences prefs = getSharedPreferences("GamePrefs", MODE_PRIVATE);
        switchRoot.setChecked(prefs.getBoolean("useRoot", false));
        switchFps.setChecked(prefs.getBoolean("showFps", true));
        boolean oldTemp = prefs.getBoolean("showTemp", true); // مفتاح قديم
        switchCpu.setChecked(prefs.getBoolean("showCpu", oldTemp));
        switchGpu.setChecked(prefs.getBoolean("showGpu", oldTemp));
        switchBat.setChecked(prefs.getBoolean("showBat", oldTemp));
        switchVertical.setChecked(prefs.getBoolean("isVertical", false));
        switchClose.setChecked(prefs.getBoolean("showClose", true));
        seekTextSize.setProgress(Math.max(0, prefs.getInt("textSize", 16) - 4)); // الحجم من 4
        seekOpacity.setProgress(prefs.getInt("bgOpacity", 100));
        selectedStyle = prefs.getInt("overlayStyle", 1);
        if (selectedStyle < 1 || selectedStyle > OverlayService.STYLE_COUNT) selectedStyle = 1;

        String savedColor = prefs.getString("textColor", "#FFFFFF");
        int rid = R.id.radioWhite;
        if ("#00FF00".equals(savedColor)) rid = R.id.radioGreen;
        else if ("#FFFF00".equals(savedColor)) rid = R.id.radioYellow;
        else if ("#00E5FF".equals(savedColor)) rid = R.id.radioCyan;
        radioGroupColor.check(rid);

        buildPreview();
        buildStyleChips();
        updateUi();
        styleScroll.post(new Runnable() {
            @Override
            public void run() {
                styleScroll.scrollTo(Math.max(0, chips[selectedStyle - 1].getLeft() - dp(8)), 0);
            }
        });

        // تحديث مباشر عند تغيير أي حاجة
        CompoundButton.OnCheckedChangeListener switchListener = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                // لازم الفريمات أو الحرارة يفضل واحد منهم شغال
                if (!switchFps.isChecked() && !switchCpu.isChecked()
                        && !switchGpu.isChecked() && !switchBat.isChecked()) {
                    Toast.makeText(MainActivity.this, "لازم تسيب واحد على الأقل شغال", Toast.LENGTH_SHORT).show();
                    buttonView.setChecked(true);
                    return;
                }
                applyLiveChanges();
            }
        };

        switchRoot.setOnCheckedChangeListener(switchListener);
        switchFps.setOnCheckedChangeListener(switchListener);
        switchCpu.setOnCheckedChangeListener(switchListener);
        switchGpu.setOnCheckedChangeListener(switchListener);
        switchBat.setOnCheckedChangeListener(switchListener);
        switchVertical.setOnCheckedChangeListener(switchListener);
        switchClose.setOnCheckedChangeListener(switchListener);

        radioGroupColor.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                applyLiveChanges();
            }
        });

        SeekBar.OnSeekBarChangeListener seekListener = new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                applyLiveChanges();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        };
        seekTextSize.setOnSeekBarChangeListener(seekListener);
        seekOpacity.setOnSeekBarChangeListener(seekListener);

        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (checkOverlayPermission()) {
                    applyLiveChanges();
                    startService(new Intent(MainActivity.this, OverlayService.class));
                }
            }
        });

        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopService(new Intent(MainActivity.this, OverlayService.class));
            }
        });
    }

    // ------------------------------------------------------------ واجهة

    private int dp(float v) {
        return Math.round(v * density);
    }

    private String currentColorHex() {
        int id = radioGroupColor.getCheckedRadioButtonId();
        if (id == R.id.radioGreen) return "#00FF00";
        if (id == R.id.radioYellow) return "#FFFF00";
        if (id == R.id.radioCyan) return "#00E5FF";
        return "#FFFFFF";
    }

    private void buildPreview() {
        LinearLayout box = (LinearLayout) findViewById(R.id.previewBox);
        if (Build.VERSION.SDK_INT >= 17) box.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        previewRoot = new LinearLayout(this);
        previewRoot.setOrientation(LinearLayout.HORIZONTAL);
        previewText = new TextView(this);
        previewClose = new TextView(this);
        previewClose.setText("X");
        previewRoot.addView(previewText);
        previewRoot.addView(previewClose);
        box.addView(previewRoot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // نسيب مكان للـ X في المعاينة
        int screenW = getResources().getDisplayMetrics().widthPixels;
        previewText.setMaxWidth(Math.max(dp(120), screenW - dp(170)));
    }

    private void buildStyleChips() {
        for (int i = 0; i < OverlayService.STYLE_COUNT; i++) {
            final int index = i;
            OverlayService.Look k = OverlayService.Styles.get(i);

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.VERTICAL);
            chip.setGravity(Gravity.CENTER_HORIZONTAL);
            chip.setPadding(dp(8), dp(10), dp(8), dp(8));

            LinearLayout pv = new LinearLayout(this);
            pv.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 17) pv.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            pv.setBackground(OverlayService.Styles.background(k, density));
            pv.setPadding(dp(10), dp(8), dp(10), dp(8));
            TextView tv = new TextView(this);
            tv.setTextSize(12);
            tv.setTextColor(Color.WHITE);
            tv.setSingleLine(true);
            if (k.glow != 0) tv.setShadowLayer(dp(3), 0, 0, k.glow);
            tv.setText(OverlayService.Styles.compose(k, false, true, false, false, false, 60, 0f, 0f, 0f, Color.WHITE));
            pv.addView(tv);
            chip.addView(pv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView name = new TextView(this);
            name.setText(STYLE_AR[i]);
            name.setTextSize(12);
            name.setPadding(0, dp(8), 0, 0);
            chip.addView(name);

            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectedStyle = index + 1;
                    applyLiveChanges();
                }
            });

            chips[i] = chip;
            chipNames[i] = name;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(8), 0);
            styleStrip.addView(chip, lp);
        }
    }

    /** يحدّث المعاينة واختيار الشكل وكلمة حجم الخط */
    private void updateUi() {
        int size = seekTextSize.getProgress() + 4;
        tvTextSize.setText(size + " sp");
        int opacity = seekOpacity.getProgress();
        tvOpacity.setText(opacity + "%");
        tvStyleName.setText(STYLE_AR[selectedStyle - 1]);

        for (int i = 0; i < chips.length; i++) {
            boolean sel = (i == selectedStyle - 1);
            GradientDrawable g = new GradientDrawable();
            g.setColor(Color.parseColor("#1A2232"));
            g.setCornerRadius(dp(12));
            g.setStroke(sel ? dp(2) : dp(1), Color.parseColor(sel ? "#22D3EE" : "#232C3D"));
            chips[i].setBackground(g);
            chipNames[i].setTextColor(Color.parseColor(sel ? "#22D3EE" : "#8C97AB"));
        }

        int ts = Math.min(size, 20);
        int color = Color.parseColor(currentColorHex());
        boolean vert = switchVertical.isChecked();
        OverlayService.Look k = OverlayService.Styles.get(selectedStyle - 1);
        previewText.setTextSize(ts);
        OverlayService.Styles.apply(this, k, previewRoot, previewText, previewClose, ts, vert, color, opacity);
        previewClose.setVisibility(switchClose.isChecked() ? View.VISIBLE : View.GONE);
        previewText.setText(OverlayService.Styles.compose(k, vert, switchFps.isChecked(),
                switchCpu.isChecked(), switchGpu.isChecked(), switchBat.isChecked(),
                60, 42.5f, 39.0f, 35.0f, color));
    }

    // ------------------------------------------------------------ الأساسيات (زي ما كانت)

    private void applyLiveChanges() {
        SharedPreferences prefs = getSharedPreferences("GamePrefs", MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();

        editor.putBoolean("useRoot", switchRoot.isChecked());
        editor.putBoolean("showFps", switchFps.isChecked());
        editor.putBoolean("showCpu", switchCpu.isChecked());
        editor.putBoolean("showGpu", switchGpu.isChecked());
        editor.putBoolean("showBat", switchBat.isChecked());
        editor.putBoolean("isVertical", switchVertical.isChecked());
        editor.putBoolean("showClose", switchClose.isChecked());
        editor.putInt("textSize", seekTextSize.getProgress() + 4);
        editor.putInt("bgOpacity", seekOpacity.getProgress());
        editor.putInt("overlayStyle", selectedStyle); // من 1 لـ 5
        editor.putString("textColor", currentColorHex());
        editor.apply();

        Intent intent = new Intent("UPDATE_OVERLAY_SETTINGS");
        sendBroadcast(intent);
        // نفس الـ process: بننده على الأوفرلاي مباشرة عشان التعديل يظهر فوراً
        OverlayService svc = OverlayService.instance;
        if (svc != null) svc.updateSettings();

        updateUi();
    }

    private boolean checkOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, 1);
            Toast.makeText(this, "برجاء إعطاء صلاحية الظهور", Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }
}

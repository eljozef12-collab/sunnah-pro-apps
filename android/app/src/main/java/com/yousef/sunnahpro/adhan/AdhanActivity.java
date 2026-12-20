package com.yousef.sunnahpro.adhan;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageButton;

import androidx.appcompat.app.AppCompatActivity;

import com.yousef.sunnahpro.R;

/**
 * AdhanActivity — شاشة الأذان الكاملة
 * ─────────────────────────────────────
 * بتظهر فوق الـ Lock Screen.
 * بتعرض ثيم الأذان المختار (HTML) في WebView.
 * فيها زر إيقاف عائم.
 * بتقفل تلقائياً لما الأذان يخلص (عبر Broadcast من AdhanService).
 */
public class AdhanActivity extends AppCompatActivity {

    private WebView webView;

    // ── Receiver لإغلاق الشاشة تلقائياً لما الأذان يخلص ──
    private final BroadcastReceiver closeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // الأذان خلص — اقفل شاشة الأذان
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // ── اجعل الشاشة تظهر فوق الـ Lock Screen ──
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
                            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON |
                            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        }

        // إبقاء الشاشة مضاءة طالما شاشة الأذان شغالة
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // شاشة كاملة (Full Screen / Immersive)
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        setContentView(R.layout.activity_adhan);

        webView = findViewById(R.id.adhanWebView);
        ImageButton stopBtn = findViewById(R.id.stopAdhanBtn);

        // ── تحميل ثيم الأذان ──
        setupWebView();
        loadTheme();

        // ── زر الإيقاف ──
        if (stopBtn != null) {
            stopBtn.setOnClickListener(v -> {
                stopAdhanService();
                finish();
            });
        }

        // ── تسجيل Receiver لإغلاق الشاشة تلقائياً ──
        IntentFilter filter = new IntentFilter("com.yousef.sunnahpro.CLOSE_ADHAN_SCREEN");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(closeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(closeReceiver, filter);
        }
    }

    private void setupWebView() {
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        webView.setBackgroundColor(0xFF000000);
        webView.setWebViewClient(new WebViewClient());

        // ربط الجافاسكريبت بالأندرويد
        webView.addJavascriptInterface(new AdhanJSInterface(), "Android");
    }

    // ── كلاس الربط بين Web & Android ──
    private class AdhanJSInterface {

        @android.webkit.JavascriptInterface
        public void stopAdhan() {
            runOnUiThread(() -> {
                stopAdhanService();
                finish();
            });
        }

        @android.webkit.JavascriptInterface
        public void closeAdhanScreen() {
            runOnUiThread(() -> {
                stopAdhanService();
                finish();
            });
        }

        @android.webkit.JavascriptInterface
        public void openApp() {
            runOnUiThread(() -> {
                stopAdhanService();
                Intent intent = new Intent(AdhanActivity.this, com.yousef.sunnahpro.MainActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(intent);
                finish();
            });
        }

        @android.webkit.JavascriptInterface
        public void muteAdhan(boolean isMuted) {
            Intent muteIntent = new Intent(AdhanActivity.this, AdhanService.class);
            muteIntent.setAction("MUTE_ADHAN");
            muteIntent.putExtra("isMuted", isMuted);
            startService(muteIntent);
        }

        @android.webkit.JavascriptInterface
        public void snoozeAdhan(int minutes) {
            runOnUiThread(() -> {
                String prayer = getIntent().getStringExtra("prayer");
                AdhanScheduler.scheduleSnooze(AdhanActivity.this, Math.max(1, minutes), prayer);
                stopAdhanService();
                finish();
            });
        }
    }

    private void loadTheme() {
        String prayer = getIntent().getStringExtra("prayer");
        if (prayer == null)
            prayer = "dhuhr";

        // اقرأ الثيم والمواقيت المحفوظة
        AdhanPreferences prefs = new AdhanPreferences(this);
        String theme = prefs.getTheme();

        // خريطة الثيمات
        String themeFile;
        switch (theme != null ? theme : "classic") {
            case "golden":
                themeFile = "2.html";
                break;
            case "stars":
                themeFile = "3.html";
                break;
            case "arc":
                themeFile = "4.html";
                break;
            case "waterfall":
                themeFile = "5.html";
                break;
            case "lanterns":
                themeFile = "6.html";
                break;
            default:
                themeFile = "1.html";
                break;
        }

        android.net.Uri.Builder uri = android.net.Uri.parse("file:///android_asset/assets/templates/azan/" + themeFile)
                .buildUpon()
                .appendQueryParameter("prayer", prayer)
                .appendQueryParameter("theme", theme != null ? theme : "classic");
        for (String p : AdhanPreferences.PRAYERS) {
            String t = prefs.getPrayerTime(p);
            if (t != null && !t.isEmpty()) uri.appendQueryParameter(p, t);
        }
        String fajrBg = prefs.getFajrSpecialBg();
        if ("fajr".equals(prayer) && fajrBg != null && !"none".equals(fajrBg)) {
            uri.appendQueryParameter("fajrBg", fajrBg);
        }
        webView.loadUrl(uri.build().toString());
    }

    private void stopAdhanService() {
        Intent stop = new Intent(this, AdhanService.class);
        stop.setAction("STOP_ADHAN");
        startService(stop);
    }

    @Override
    public void onBackPressed() {
        stopAdhanService();
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        // ── فك تسجيل الـ Receiver ──
        try {
            unregisterReceiver(closeReceiver);
        } catch (Exception e) {
            // ممكن يكون اتفك قبل كده
        }

        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }
}

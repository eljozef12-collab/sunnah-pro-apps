package com.yousef.sunnahpro;

import android.Manifest;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.os.Environment;

import com.google.android.gms.auth.api.identity.BeginSignInRequest;
import com.google.android.gms.auth.api.identity.GetSignInIntentRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.SignInClient;
import com.google.android.gms.auth.api.identity.SignInCredential;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.CommonStatusCodes;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends AppCompatActivity {

    private WebView myWebView;
    private WebAppInterface webAppInterface;
    private OtaManager otaManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable otaWatchdog;
    private static final String WEB_CLIENT_ID = "535050339950-077ioqlsnt5cdahg3p8iidh6skrgmhdd.apps.googleusercontent.com";
    private SignInClient oneTapClient;
    private BeginSignInRequest signInRequest;
    private static final int REQ_ONE_TAP = 2;

    // Adhan permission request codes
    private static final int REQ_LOCATION = 3001;
    private static final int REQ_NOTIFICATION = 3002;

    // Track one-shot recovery from corrupted/stale web files (OTA slot → legacy www_updates → bundled)
    private boolean recoveredFromHotUpdate = false;
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";

    // Explicit MIME map avoids Android ROMs returning text/plain for ES modules (.js/.mjs)
    private static @Nullable String guessSafeMimeType(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".json") || lower.endsWith(".webmanifest")) return "application/json";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".otf")) return "font/otf";
        if (lower.endsWith(".wasm")) return "application/wasm";
        return null;
    }

    private static @Nullable WebResourceResponse withSafeMime(@Nullable WebResourceResponse res, @NonNull String path) {
        if (res == null) return null;
        String mime = guessSafeMimeType(path);
        if (mime != null) {
            res.setMimeType(mime);
            if (mime.startsWith("text/") || mime.equals("application/javascript") || mime.equals("application/json")) {
                res.setEncoding("UTF-8");
            }
        }
        Map<String, String> headers = res.getResponseHeaders();
        Map<String, String> nextHeaders = headers != null ? new HashMap<>(headers) : new HashMap<>();
        if (!nextHeaders.containsKey("Access-Control-Allow-Origin")) {
            nextHeaders.put("Access-Control-Allow-Origin", "*");
        }
        res.setResponseHeaders(nextHeaders);
        return res;
    }

    // 🚀 كلاس عسكري المرور الذكي (Smart Path Handler) — يقرأ من الـ OTA slot النشط ديناميكياً
    private static class SmartPathHandler implements WebViewAssetLoader.PathHandler {
        private final WebViewAssetLoader.PathHandler assetsHandler;
        private final WebViewAssetLoader.PathHandler slotAHandler;
        private final WebViewAssetLoader.PathHandler slotBHandler;
        private final OtaManager ota;
        private final File slotADir;
        private final File slotBDir;

        public SmartPathHandler(Context context, OtaManager ota) {
            this.ota = ota;
            this.assetsHandler = new WebViewAssetLoader.AssetsPathHandler(context);
            this.slotADir = new File(context.getFilesDir(), "ota/slot_a");
            this.slotBDir = new File(context.getFilesDir(), "ota/slot_b");
            this.slotAHandler = new WebViewAssetLoader.InternalStoragePathHandler(context, slotADir);
            this.slotBHandler = new WebViewAssetLoader.InternalStoragePathHandler(context, slotBDir);
        }

        @Override
        @Nullable
        public WebResourceResponse handle(@NonNull String path) {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            // 1. عسكري المرور بيقرأ الـ slot اللي OtaManager بيحدده دلوقتي (pending أثناء الـ trial)
            File servingDir = ota.getServingDir();
            if (servingDir != null) {
                File file = new File(servingDir, normalized);
                if (file.exists() && file.isFile()) {
                    WebViewAssetLoader.PathHandler slotHandler =
                            servingDir.equals(slotADir) ? slotAHandler : slotBHandler;
                    WebResourceResponse res = slotHandler.handle(normalized);
                    if (res != null) {
                        Log.d("SmartHandler", "Serving from OTA slot: " + normalized);
                        return withSafeMime(res, normalized);
                    }
                }
            }

            // 2. fallback لأصول الـ APK (الملفات ثابتة أو محذوفة)
            return withSafeMime(assetsHandler.handle(normalized), normalized);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 🚀 السطر السحري: إرجاع الثيم الأساسي قبل بناء الواجهة
        setTheme(R.style.Theme_SunnahPro);

        super.onCreate(savedInstanceState);

        // إخفاء الأكشن بار
        try {
            if (getSupportActionBar() != null) {
                getSupportActionBar().hide();
            }
        } catch (Exception e) {
        }

        // إعداد تسجيل الدخول بجوجل
        oneTapClient = Identity.getSignInClient(this);
        signInRequest = BeginSignInRequest.builder()
                .setGoogleIdTokenRequestOptions(BeginSignInRequest.GoogleIdTokenRequestOptions.builder()
                        .setSupported(true)
                        .setServerClientId(WEB_CLIENT_ID)
                        .setFilterByAuthorizedAccounts(false)
                        .build())
                .setAutoSelectEnabled(false)
                .build();

        // محرك OTA — Singleton بيتشارك مع WebAppInterface
        otaManager = OtaManager.getInstance(this);

        // 🚀 فحص ما إذا كان التطبيق تم تحديثه بالكامل (APK Update)
        SharedPreferences prefs = getSharedPreferences("SunnahPrefs", Context.MODE_PRIVATE);
        int savedApkCode = prefs.getInt("last_apk_version_code", 0);
        
        int currentApkCode = 1;
        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                currentApkCode = (int) pInfo.getLongVersionCode();
            } else {
                currentApkCode = pInfo.versionCode;
            }
        } catch (Exception ignored) {}

        // إذا كان الإصدار الحالي للـ APK أحدث من المحفوظ، إذن هذا تحديث متجر!
        if (currentApkCode > savedApkCode) {
            // 1. مسح أي ملفات ويب قديمة (hot update قديم + OTA slots)
            File oldUpdatesDir = new File(getFilesDir(), "www_updates");
            if (oldUpdatesDir.exists()) {
                deleteRecursive(oldUpdatesDir);
            }
            otaManager.onApkUpdated(); // يمسح filesDir/ota + يصفّر مفاتيح OTA
            
            // 2. تحديث الأرقام في الذاكرة
            String appVersionName = "1.0.0";
            try {
                PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
                appVersionName = pInfo.versionName;
            } catch (Exception ignored) {}
            
            prefs.edit()
                 .putInt("last_apk_version_code", currentApkCode)
                 .putInt("web_version_code", currentApkCode)
                 .putString("web_version", appVersionName)
                 .apply();
                 
            Log.d("UpdateSystem", "🚀 تم اكتشاف تحديث للـ APK، تم تنظيف الملفات القديمة.");
        }

        // 🚀 نظام التنظيف الذكي (Self-Cleaning Mechanism)
        prefs = getSharedPreferences("SunnahPrefs", Context.MODE_PRIVATE);
        int downloadedWebVersion = prefs.getInt("DOWNLOADED_WEB_VERSION", 0);
        int bundledWebVersion = BuildConfig.BUNDLED_WEB_VERSION;

        if (bundledWebVersion > downloadedWebVersion) {
            // الـ APK يحتوي على نسخة ويب أحدث، إذن نمسح أي تحديثات ساخنة قديمة من الذاكرة
            File updateDir = new File(getFilesDir(), "www_updates");
            deleteRecursive(updateDir); // نستخدم الدالة لمسح المجلد بالكامل

            // نحدث الذاكرة عشان الموبايل يعرف إننا شغالين على النسخة النظيفة المدمجة
            prefs.edit().putInt("DOWNLOADED_WEB_VERSION", bundledWebVersion).apply();
            Log.d("SunnahPro", "🧹 تم تنظيف التحديثات الساخنة القديمة. نستخدم الآن الويب المدمج رقم: " + bundledWebVersion);
        }

        // 🚀 محرك OTA: ترحيل www_updates القديمة + تنظيف الـ slots + عدّاد الـ trial — لازم قبل بناء الـ WebView
        otaManager.onColdStart();

        setupAndLoadWebView();

        // التعامل مع زر الرجوع — يفوّض إلى Unified LIFO backStack في الويب أولاً
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                myWebView.evaluateJavascript(
                        "(function(){ if (typeof window.handleHardwareBack === 'function') { window.handleHardwareBack(); return true; } return false; })()",
                        value -> {
                            if ("true".equals(value)) return;
                            if (myWebView.canGoBack()) {
                                myWebView.goBack();
                            } else {
                                setEnabled(false);
                                getOnBackPressedDispatcher().onBackPressed();
                            }
                        });
            }
        });
    }

    private void tryRecoverFromHotUpdate(String reason) {
        if (recoveredFromHotUpdate) return;

        // 1) OTA: لو فيه pending slot في الـ trial → rollback فوري للـ active/أصول APK
        if (otaManager != null && otaManager.performRollback("load_error: " + reason)) {
            recoveredFromHotUpdate = true;
            Log.w("MainActivity", "OTA slot rolled back due to load error. Reason: " + reason);
            if (myWebView != null) {
                runOnUiThread(() -> myWebView.loadUrl(START_URL));
            }
            return;
        }

        // 2) Legacy: www_updates القديمة (edge cases قبل الـ migration)
        File updateDir = new File(getFilesDir(), "www_updates");
        File[] files = updateDir.listFiles();
        if (files == null || files.length == 0) return;

        recoveredFromHotUpdate = true;
        Log.w("MainActivity", "Wiping stale/broken www_updates and reloading bundled assets. Reason: " + reason);
        deleteRecursive(updateDir);
        updateDir.mkdirs();
        if (myWebView != null) {
            runOnUiThread(() -> myWebView.loadUrl(START_URL));
        }
    }

    private void setupAndLoadWebView() {
        if (myWebView != null) {
            try {
                myWebView.destroy();
            } catch (Exception ignored) {}
        }

        myWebView = new WebView(this);
        // Solid theme background prevents transparent GPU compositor black/flicker bugs on tablets
        myWebView.setBackgroundColor(Color.parseColor("#020a0a"));
        setContentView(myWebView);

        WebSettings webSettings = myWebView.getSettings();
        webSettings.setJavaScriptEnabled(true);
        webSettings.setDomStorageEnabled(true);
        webSettings.setDatabaseEnabled(true);
        webSettings.setAllowFileAccess(true);
        webSettings.setAllowContentAccess(true);
        webSettings.setMediaPlaybackRequiresUserGesture(false);
        // بنلغي الكاش عشان نضمن إن الـ WebView دايماً يسأل عسكري المرور
        webSettings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            webSettings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        File localFilesDir = new File(getFilesDir(), "local_files");
        if (!localFilesDir.exists()) {
            localFilesDir.mkdirs();
        }

        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new SmartPathHandler(this, otaManager))
                .addPathHandler("/local/", new WebViewAssetLoader.InternalStoragePathHandler(this, localFilesDir))
                .build();

        myWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e("WebViewJS", consoleMessage.message() + " (" + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber() + ")");
                    if (otaManager != null) {
                        otaManager.recordJsError("console:" + consoleMessage.message()
                                + " @" + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber());
                    }
                }
                return super.onConsoleMessage(consoleMessage);
            }
        });

        myWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                startOtaWatchdogIfTrialing();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request == null || request.getUrl() == null) return;
                String url = request.getUrl().toString();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Log.e("WebViewErr", "Error " + error.getErrorCode() + " " + error.getDescription() + " on " + url);
                }
                if (otaManager != null && error != null) {
                    otaManager.recordJsError("net:" + error.getErrorCode() + " " + error.getDescription());
                }
                if (request.isForMainFrame() || url.startsWith("https://appassets.androidplatform.net/assets/")) {
                    if (url.endsWith(".js") || url.endsWith(".mjs") || url.endsWith(".css") || request.isForMainFrame()) {
                        tryRecoverFromHotUpdate("load error on " + url);
                    }
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                super.onReceivedHttpError(view, request, errorResponse);
                if (request == null || request.getUrl() == null || errorResponse == null) return;
                String url = request.getUrl().toString();
                if (url.startsWith("https://appassets.androidplatform.net/assets/") && errorResponse.getStatusCode() >= 400) {
                    Log.e("WebViewHttp", "HTTP " + errorResponse.getStatusCode() + " on " + url);
                    if (url.endsWith(".js") || url.endsWith(".mjs") || url.endsWith(".css") || request.isForMainFrame()) {
                        tryRecoverFromHotUpdate("HTTP " + errorResponse.getStatusCode() + " on " + url);
                    }
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Log.e("WebViewCrash", "Render process gone (didCrash=" + detail.didCrash() + "), recreating WebView");
                } else {
                    Log.e("WebViewCrash", "Render process gone, recreating WebView");
                }
                if (otaManager != null) {
                    otaManager.recordJsError("render_process_gone");
                }
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        setupAndLoadWebView();
                    }
                });
                return true;
            }
        });

        webAppInterface = new WebAppInterface(this, myWebView);
        myWebView.addJavascriptInterface(webAppInterface, "Android");

        myWebView.loadUrl(START_URL);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // إعادة جدولة الأذان عند فتح التطبيق (بيحدث المواقيت)
        try {
            com.yousef.sunnahpro.adhan.AdhanPreferences adhanPrefs = new com.yousef.sunnahpro.adhan.AdhanPreferences(
                    this);
            if (adhanPrefs.isAdhanEnabled()) {
                com.yousef.sunnahpro.adhan.AdhanScheduler.rescheduleAll(this);
            }
        } catch (Exception e) {
            Log.w("MainActivity", "Adhan reschedule on resume failed: " + e.getMessage());
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // إيقاف حساس البوصلة عند الخروج للخلفية (توفير بطارية)
        if (webAppInterface != null) {
            webAppInterface.stopCompassSensor();
        }
    }

    // ══════════════════════════════════════════════════
    // طلب صلاحية الموقع
    // ══════════════════════════════════════════════════
    public void requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this,
                Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[] {
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    }, REQ_LOCATION);
        } else {
            // الصلاحية موجودة بالفعل
            notifyWebView("onPermissionResult", "'location', true");
        }
    }

    // ══════════════════════════════════════════════════
    // طلب صلاحية الإشعارات
    // ══════════════════════════════════════════════════
    public void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIFICATION);
            } else {
                notifyWebView("onPermissionResult", "'notification', true");
            }
        } else {
            notifyWebView("onPermissionResult", "'notification', true");
        }
    }

    // ══════════════════════════════════════════════════
    // طلب صلاحية المنبه الدقيق
    // ══════════════════════════════════════════════════
    public void requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null && !am.canScheduleExactAlarms()) {
                Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } else {
                notifyWebView("onPermissionResult", "'alarm', true");
            }
        } else {
            notifyWebView("onPermissionResult", "'alarm', true");
        }
    }

    // ══════════════════════════════════════════════════
    // نتيجة طلب الصلاحيات
    // ══════════════════════════════════════════════════
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;

        switch (requestCode) {
            case REQ_LOCATION:
                notifyWebView("onPermissionResult", "'location', " + granted);
                break;
            case REQ_NOTIFICATION:
                notifyWebView("onPermissionResult", "'notification', " + granted);
                break;
        }
    }

    /** إرسال رسالة للويب */
    private void notifyWebView(String function, String args) {
        if (myWebView != null) {
            runOnUiThread(() -> myWebView.evaluateJavascript(
                    "if(window." + function + ") window." + function + "(" + args + ");", null));
        }
    }

    // متغيرات لتتبع تحميل الـ APK
    private long downloadId = -1;
    private String pendingApkFileName = null;
    private BroadcastReceiver downloadReceiver;

    // دالة لحذف الملفات والمجلدات بشكل متكرر (عشان تنظيف التحديثات القديمة)
    private void deleteRecursive(File fileOrDirectory) {
        if (fileOrDirectory != null && fileOrDirectory.exists()) {
            if (fileOrDirectory.isDirectory()) {
                File[] children = fileOrDirectory.listFiles();
                if (children != null) {
                    for (File child : children) {
                        deleteRecursive(child);
                    }
                }
            }
            fileOrDirectory.delete();
        }
    }

    // دالة تحميل وتثبيت الـ APK (باسم ملف فريد في مجلد التطبيق الخاص لمنع تثبيت نسخة قديمة مكررة)
    public void openUpdateLink(String url) {
        try {
            Toast.makeText(this, "جاري تنزيل التحديث في الخلفية... ستظهر لك رسالة التثبيت عند الانتهاء.",
                    Toast.LENGTH_LONG).show();

            // تنظيف أي ملفات APK قديمة في مجلد التحميلات الخاص بالتطبيق
            File appDownloadsDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (appDownloadsDir != null && appDownloadsDir.exists()) {
                File[] oldFiles = appDownloadsDir.listFiles();
                if (oldFiles != null) {
                    for (File f : oldFiles) {
                        if (f.isFile() && f.getName().endsWith(".apk")) {
                            f.delete();
                        }
                    }
                }
            }

            // اسم فريد لكل تحديث لمنع DownloadManager من إعادة تسمية الملف (-1) وتثبيت النسخة القديمة
            String fileName = "SunnahPro_Update_" + System.currentTimeMillis() + ".apk";
            pendingApkFileName = fileName;

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle("تحديث Sunnah Pro");
            request.setDescription("جاري تنزيل أحدث إصدار من التطبيق...");
            request.setMimeType("application/vnd.android.package-archive");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName);

            DownloadManager downloadManager = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (downloadManager != null) {
                downloadId = downloadManager.enqueue(request);

                // تسجيل مراقب للاستماع لما التحميل يخلص عشان يفتح شاشة التثبيت
                if (downloadReceiver == null) {
                    downloadReceiver = new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                            if (id == downloadId && pendingApkFileName != null) {
                                DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
                                if (dm != null) {
                                    DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
                                    try (android.database.Cursor c = dm.query(q)) {
                                        if (c != null && c.moveToFirst()) {
                                            int statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                                            if (statusIdx >= 0 && c.getInt(statusIdx) != DownloadManager.STATUS_SUCCESSFUL) {
                                                Toast.makeText(context, "فشل تنزيل التحديث، يرجى المحاولة مرة أخرى.", Toast.LENGTH_LONG).show();
                                                return;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                                installApk(pendingApkFileName);
                            }
                        }
                    };

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        registerReceiver(downloadReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                                Context.RECEIVER_EXPORTED);
                    } else {
                        registerReceiver(downloadReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
                    }
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "فشل بدء التحميل الداخلي، جاري التحويل للمتصفح...", Toast.LENGTH_SHORT).show();
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        }
    }

    // دالة لتشغيل ملف الـ APK وطلب تثبيته أوتوماتيكياً
    private void installApk(String fileName) {
        try {
            File appDownloadsDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            File file = new File(appDownloadsDir, fileName);
            if (!file.exists())
                return;

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);

            Uri apkUri;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                apkUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            } else {
                apkUri = Uri.fromFile(file);
            }

            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "فشل بدء التثبيت التلقائي", Toast.LENGTH_SHORT).show();
            Log.e("InstallAPK", "Error: " + e.getMessage());
        }
    }

    /**
     * Watchdog الـ OTA: لو إحنا في trial boot والـ React ما أكدش خلال 10 ثواني
     * → rollback فوري + reload على الـ slot السليم.
     */
    private void startOtaWatchdogIfTrialing() {
        if (otaWatchdog != null) {
            mainHandler.removeCallbacks(otaWatchdog);
            otaWatchdog = null;
        }
        if (otaManager == null || !otaManager.isTrialBoot()) return;

        otaWatchdog = () -> {
            if (otaManager.isTrialConfirmed()) return;
            if (otaManager.performRollback("watchdog_timeout")) {
                Log.w("MainActivity", "OTA watchdog fired — rolled back, reloading");
                if (myWebView != null) {
                    myWebView.reload();
                }
            }
        };
        mainHandler.postDelayed(otaWatchdog, 10_000);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (otaWatchdog != null) {
            mainHandler.removeCallbacks(otaWatchdog);
            otaWatchdog = null;
        }
        if (downloadReceiver != null) {
            try {
                unregisterReceiver(downloadReceiver);
            } catch (Exception ignored) {
            }
        }
        if (myWebView != null) {
            com.yousef.sunnahpro.media.MediaPlaybackService.clearWebView(myWebView);
            com.yousef.sunnahpro.media.MediaPlaybackService.stop(this);
            try {
                myWebView.destroy();
            } catch (Exception ignored) {
            }
            myWebView = null;
        }
    }

    private void notifyGoogleSignInError(String code) {
        if (myWebView == null) return;
        String safe = (code == null ? "UNKNOWN" : code).replace("\\", "\\\\").replace("'", "\\'");
        runOnUiThread(() -> myWebView.evaluateJavascript(
                "if(window.handleAndroidGoogleLoginError) window.handleAndroidGoogleLoginError('" + safe + "');",
                null));
    }

    public void startNativeGoogleSignIn() {
        // Explicit "Sign in with Google" button flow: never blocked by One Tap cooldown.
        GetSignInIntentRequest intentRequest = GetSignInIntentRequest.builder()
                .setServerClientId(WEB_CLIENT_ID)
                .build();
        oneTapClient.getSignInIntent(intentRequest)
                .addOnSuccessListener(this, pendingIntent -> {
                    try {
                        startIntentSenderForResult(
                                pendingIntent.getIntentSender(), REQ_ONE_TAP,
                                null, 0, 0, 0);
                    } catch (IntentSender.SendIntentException e) {
                        Log.e("GoogleSignIn", "Couldn't start Sign-In Intent UI: " + e.getLocalizedMessage());
                        notifyGoogleSignInError("INTENT_ERROR");
                    }
                })
                .addOnFailureListener(this, err -> {
                    Log.w("GoogleSignIn", "getSignInIntent failed, trying One Tap fallback: " + err.getLocalizedMessage());
                    oneTapClient.beginSignIn(signInRequest)
                            .addOnSuccessListener(this, result -> {
                                try {
                                    startIntentSenderForResult(
                                            result.getPendingIntent().getIntentSender(), REQ_ONE_TAP,
                                            null, 0, 0, 0);
                                } catch (IntentSender.SendIntentException e) {
                                    Log.e("GoogleSignIn", "Couldn't start One Tap UI: " + e.getLocalizedMessage());
                                    notifyGoogleSignInError("INTENT_ERROR");
                                }
                            })
                            .addOnFailureListener(this, e2 -> {
                                Log.e("GoogleSignIn", "Both Sign-In flows failed: " + e2.getLocalizedMessage());
                                notifyGoogleSignInError(e2.getLocalizedMessage() != null ? e2.getLocalizedMessage() : "PLAY_SERVICES_ERROR");
                            });
                });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ONE_TAP) {
            if (data == null) {
                notifyGoogleSignInError("CANCELED");
                return;
            }
            try {
                SignInCredential credential = oneTapClient.getSignInCredentialFromIntent(data);
                String idToken = credential.getGoogleIdToken();
                if (idToken != null && !idToken.isEmpty()) {
                    myWebView.evaluateJavascript(
                            "if(window.handleAndroidGoogleLogin) window.handleAndroidGoogleLogin('" + idToken + "');",
                            null);
                } else {
                    notifyGoogleSignInError("NO_ID_TOKEN");
                }
            } catch (ApiException e) {
                Log.e("GoogleSignIn", "Error getting credential: code=" + e.getStatusCode(), e);
                if (e.getStatusCode() == CommonStatusCodes.CANCELED) {
                    notifyGoogleSignInError("CANCELED");
                } else {
                    notifyGoogleSignInError("API_ERROR_" + e.getStatusCode());
                }
            }
        }
    }
}
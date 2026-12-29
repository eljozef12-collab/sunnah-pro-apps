package com.yousef.sunnahpro;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class WebAppInterface {
    Context mContext;
    WebView mWebView;
    CompassHelper compassHelper;
    private final OtaManager otaManager;

    WebAppInterface(Context c, WebView w) {
        mContext = c;
        mWebView = w;
        com.yousef.sunnahpro.media.MediaPlaybackService.setWebView(w);
        otaManager = OtaManager.getInstance(c);
    }

    // ============================================================
    // 🧭 Compass — حساس البوصلة الأصلي
    // ============================================================

    @JavascriptInterface
    public void triggerGoogleSignIn() {
        if (mContext instanceof MainActivity) {
            ((MainActivity) mContext).runOnUiThread(() -> {
                ((MainActivity) mContext).startNativeGoogleSignIn();
            });
        }
    }

    @JavascriptInterface
    public void startCompass() {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (compassHelper == null) {
                compassHelper = new CompassHelper(mContext, mWebView);
            }
            boolean started = compassHelper.start();
            Log.d("WebAppInterface", "🧭 Compass start: " + started);
        });
    }

    @JavascriptInterface
    public void stopCompass() {
        new Handler(Looper.getMainLooper()).post(() -> {
            if (compassHelper != null) {
                compassHelper.stop();
            }
        });
    }

    @JavascriptInterface
    public void calibrateCompass() {
        // Android doesn't have a programmatic calibration API
        // We just notify the user to do the figure-8 motion
        Log.d("WebAppInterface", "🧭 Calibrate compass requested");
    }

    @JavascriptInterface
    public void vibrate(int duration) {
        try {
            android.os.Vibrator v = (android.os.Vibrator) mContext.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    v.vibrate(android.os.VibrationEffect.createOneShot(duration,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(duration);
                }
            }
        } catch (Exception e) {
            Log.e("WebAppInterface", "Vibrate error: " + e.getMessage());
        }
    }

    /**
     * إيقاف البوصلة — يُستدعى من onPause في MainActivity
     */
    public void stopCompassSensor() {
        if (compassHelper != null) {
            compassHelper.stop();
        }
    }

    // 1. قراءة إصدار الـ APK (الخزنة الكبيرة) - بيجيبها من build.gradle
    @JavascriptInterface
    public String getAppVersionName() {
        try {
            PackageInfo pInfo = mContext.getPackageManager().getPackageInfo(mContext.getPackageName(), 0);
            return pInfo.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "1.0.0";
        }
    }

    // 2. قراءة إصدار الويب السريع — من محرك OTA (slot نشط أو المدمج)
    @JavascriptInterface
    public String getWebVersionName() {
        int effective = otaManager.getEffectiveWebVersion();
        if (effective > BuildConfig.BUNDLED_WEB_VERSION) {
            return "OTA-" + effective;
        }
        return getAppVersionName();
    }

    // 🌟 جديد: قراءة رقم الإصدار الحقيقي للـ APK كـ Integer
    @JavascriptInterface
    public int getAppVersionCode() {
        try {
            PackageInfo pInfo = mContext.getPackageManager().getPackageInfo(mContext.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) pInfo.getLongVersionCode();
            } else {
                return pInfo.versionCode;
            }
        } catch (PackageManager.NameNotFoundException e) {
            return 1;
        }
    }

    // 🌟 قراءة رقم الإصدار الفعلي للويب (slot نشط/تجريبي أو المدمج — أياً كان أحدث)
    @JavascriptInterface
    public int getWebVersionCode() {
        return otaManager.getEffectiveWebVersion();
    }

    // ============================================================
    // 2.5 محرك OTA — Stage / Confirm / Diagnostics
    // ============================================================

    /**
     * تحميل حزمة OTA في الخلفية — صامت تماماً، التفعيل مع الـ cold start الجاي.
     * versionCode = web_version_code، expectedSha256 = بصمة الـ zip.
     */
    @JavascriptInterface
    public void stageWebOta(final String zipUrl, final String expectedSha256, final int versionCode) {
        otaManager.stageWebOta(zipUrl, expectedSha256, versionCode);
    }

    /**
     * React أكد إن الإقلاع على الـ slot الجديد نجح → ترقية pending لـ active.
     * بيتنادى مرة واحدة بعد أول render ناجح — idempotent.
     */
    @JavascriptInterface
    public void confirmWebBootOk() {
        otaManager.confirmWebBootOk();
    }

    /**
     * بلاغات فشل OTA المتراكمة — بيرجع JSON array مرة واحدة ويمسحها.
     * الويب بيحولها لـ app_errors عن طريق telemetry pipeline.
     */
    @JavascriptInterface
    public String consumeOtaDiagnostics() {
        return otaManager.consumeOtaDiagnostics();
    }

    // 3. تحميل الـ Zip الصغير وفكه (واستبدال الملفات القديمة فوراً)
    @JavascriptInterface
    public void updateWebFiles(final String zipUrl, final int newVersionCode) {
        // بنشغل التحميل في الخلفية عشان منجمدش الشاشة
        new Thread(() -> {
            boolean success = downloadAndExtractZip(zipUrl);

            // نرجع نكلم الواجهة الأمامية عشان ندي للمستخدم النتيجة
            new Handler(Looper.getMainLooper()).post(() -> {
                if (success) {
                    // تسجيل الإصدار الجديد في الذاكرة كرقم صحيح كود
                    mContext.getSharedPreferences("SunnahPrefs", Context.MODE_PRIVATE)
                            .edit().putInt("DOWNLOADED_WEB_VERSION", newVersionCode).apply();

                    // عمل ريفريش للصفحة عشان عسكري المرور يشوف الملفات الجديدة
                    mWebView.evaluateJavascript(
                            "alert('تم تحديث المحتوى بنجاح! سيتم الآن إعادة تشغيل الواجهة.'); location.reload();",
                            null);
                } else {
                    mWebView.evaluateJavascript("alert('حدث خطأ أثناء تحميل التحديث، يرجى المحاولة لاحقاً.');", null);
                }
            });
        }).start();
    }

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

    // دالة فك الضغط الذكية (تمت ترقيتها لتمسح القديم بالكامل لضمان تحديث نظيف)
    private boolean downloadAndExtractZip(String zipUrl) {
        try {
            File outputDir = new File(mContext.getFilesDir(), "www_updates");
            if (outputDir.exists()) {
                // مسح المجلد بالكامل علشان لو هيكل الملفات اتغير ميحصلش تداخل
                deleteRecursive(outputDir);
            }
            outputDir.mkdirs();

            URL url = new URL(zipUrl);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.connect();

            InputStream is = new BufferedInputStream(connection.getInputStream());
            ZipInputStream zis = new ZipInputStream(is);
            ZipEntry ze;

            while ((ze = zis.getNextEntry()) != null) {
                File file = new File(outputDir, ze.getName());

                if (ze.isDirectory()) {
                    file.mkdirs();
                } else {
                    File parent = file.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }

                    // السطر ده هو قلب "الاستبدال": FileOutputStream بيمسح أي ملف قديم بنفس الاسم
                    // وبيكتب الجديد فوقه فوراً
                    FileOutputStream fos = new FileOutputStream(file);
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = zis.read(buffer)) != -1) {
                        fos.write(buffer, 0, count);
                    }
                    fos.close();
                }
                zis.closeEntry();
            }
            zis.close();
            return true;
        } catch (Exception e) {
            Log.e("SunnahUpdate", "Error extracting zip: " + e.getMessage());
            return false;
        }
    }

    // 4. دالة تحميل الـ APK الكامل لو كان التحديث جذري
    @JavascriptInterface
    public void downloadNewApk(String url) {
        if (mContext instanceof MainActivity) {
            ((MainActivity) mContext).runOnUiThread(() -> {
                ((MainActivity) mContext).openUpdateLink(url);
            });
        }
    }

    // ============================================================
    // 5. فحص وجود ملف محلي (الأهم عشان الجافاسكريبت يعرف الكتاب متحمل ولا لأ)
    // ============================================================
    @JavascriptInterface
    public boolean isFileExists(String folder, String fileName) {
        File localDir = new File(mContext.getFilesDir(), "local_files/" + folder);
        File file = new File(localDir, fileName);
        boolean exists = file.exists() && file.length() > 0;
        Log.d("WebAppInterface", "isFileExists: " + folder + "/" + fileName + " = " + exists);
        return exists;
    }

    // ============================================================
    // 6. فتح رابط خارجي في متصفح الموبايل (عشان نتفادى مشاكل target="_blank")
    // ============================================================
    @JavascriptInterface
    public void openExternalLink(String url) {
        try {
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url));
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            mContext.startActivity(intent);
        } catch (Exception e) {
            Log.e("WebAppInterface", "Cannot open external link: " + e.getMessage());
        }
    }

    // ============================================================
    // حفظ صورة مولّدة (مثل بطاقة التفسير) في معرض الصور / Pictures/SunnahPro
    // ============================================================
    @JavascriptInterface
    public boolean saveImage(final String base64Data, final String fileName, final String mimeType) {
        if (base64Data == null || base64Data.trim().isEmpty()) {
            return false;
        }
        try {
            String cleanBase64 = base64Data;
            int commaIdx = cleanBase64.indexOf(',');
            if (cleanBase64.startsWith("data:") && commaIdx >= 0) {
                cleanBase64 = cleanBase64.substring(commaIdx + 1);
            }
            final byte[] bytes = android.util.Base64.decode(cleanBase64, android.util.Base64.DEFAULT);
            if (bytes == null || bytes.length == 0) {
                return false;
            }
            final String safeMime = (mimeType != null && !mimeType.trim().isEmpty()) ? mimeType.trim() : "image/jpeg";
            String rawName = (fileName != null && !fileName.trim().isEmpty()) ? fileName.trim() : ("SunnahPro_" + System.currentTimeMillis() + ".jpg");
            // Keep filename safe for filesystem & MediaStore
            final String safeName = rawName.replaceAll("[\\\\/:*?\"<>|]", "_");

            new Thread(() -> {
                boolean saved = false;
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        android.content.ContentValues values = new android.content.ContentValues();
                        values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, safeName);
                        values.put(android.provider.MediaStore.Images.Media.MIME_TYPE, safeMime);
                        values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                                android.os.Environment.DIRECTORY_PICTURES + "/SunnahPro");
                        values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 1);

                        android.content.ContentResolver resolver = mContext.getContentResolver();
                        android.net.Uri uri = resolver.insert(
                                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                        if (uri != null) {
                            try (java.io.OutputStream out = resolver.openOutputStream(uri)) {
                                if (out != null) {
                                    out.write(bytes);
                                    out.flush();
                                }
                            }
                            values.clear();
                            values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0);
                            resolver.update(uri, values, null, null);
                            saved = true;
                        }
                    } else {
                        File picturesDir = new File(
                                android.os.Environment.getExternalStoragePublicDirectory(
                                        android.os.Environment.DIRECTORY_PICTURES),
                                "SunnahPro");
                        if (!picturesDir.exists()) {
                            picturesDir.mkdirs();
                        }
                        File outFile = new File(picturesDir, safeName);
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            fos.write(bytes);
                            fos.flush();
                        }
                        android.media.MediaScannerConnection.scanFile(
                                mContext,
                                new String[] { outFile.getAbsolutePath() },
                                new String[] { safeMime },
                                null);
                        saved = true;
                    }
                } catch (Exception e) {
                    Log.e("WebAppInterface", "saveImage failed: " + e.getMessage());
                }

                final boolean ok = saved;
                new Handler(Looper.getMainLooper()).post(() -> {
                    android.widget.Toast.makeText(
                            mContext,
                            ok ? "تم حفظ البطاقة في معرض الصور ✅" : "تعذّر حفظ الصورة، يرجى المحاولة مرة أخرى",
                            android.widget.Toast.LENGTH_SHORT).show();
                });
            }).start();
            return true;
        } catch (Exception e) {
            Log.e("WebAppInterface", "saveImage decode error: " + e.getMessage());
            return false;
        }
    }

    // ============================================================
    // 6. تحميل ملف واحد من الإنترنت وحفظه محلياً
    // ============================================================
    @JavascriptInterface
    public void downloadFile(final String fileUrl, final String folder, final String fileName) {
        new Thread(() -> {
            try {
                File localDir = new File(mContext.getFilesDir(), "local_files/" + folder);
                if (!localDir.exists()) {
                    localDir.mkdirs();
                }

                File outputFile = new File(localDir, fileName);

                URL url = new URL(fileUrl);
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.connect();

                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    Log.e("WebAppInterface",
                            "Download failed: HTTP " + connection.getResponseCode() + " for " + fileUrl);
                    return;
                }

                InputStream is = new BufferedInputStream(connection.getInputStream());
                FileOutputStream fos = new FileOutputStream(outputFile);
                byte[] buffer = new byte[8192];
                int count;
                while ((count = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, count);
                }
                fos.flush();
                fos.close();
                is.close();
                connection.disconnect();

                Log.d("WebAppInterface",
                        "Download complete: " + folder + "/" + fileName + " (" + outputFile.length() + " bytes)");

            } catch (Exception e) {
                Log.e("WebAppInterface", "Download error for " + fileUrl + ": " + e.getMessage());
            }
        }).start();
    }

    // ============================================================
    // 7. تحميل ملف مع إرسال التقدم والإكمال للجافاسكريبت (Callback)
    // ============================================================
    @JavascriptInterface
    public void downloadFileWithCallback(final String fileUrl, final String folder, final String fileName,
            final String onCompleteJS, final String onProgressJS) {
        new Thread(() -> {
            try {
                File localDir = new File(mContext.getFilesDir(), "local_files/" + folder);
                if (!localDir.exists()) {
                    localDir.mkdirs();
                }

                File outputFile = new File(localDir, fileName);

                URL url = new URL(fileUrl);
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.connect();

                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    Log.e("WebAppInterface", "Download failed: HTTP " + connection.getResponseCode());
                    return;
                }

                int totalSize = connection.getContentLength();
                InputStream is = new BufferedInputStream(connection.getInputStream());
                FileOutputStream fos = new FileOutputStream(outputFile);
                byte[] buffer = new byte[8192];
                int count;
                long downloaded = 0;
                int lastProgress = 0;

                while ((count = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, count);
                    downloaded += count;

                    if (totalSize > 0) {
                        int progress = (int) ((downloaded * 100) / totalSize);
                        // كل 5% نبعت تحديث عشان منثقلش على الـ UI
                        if (progress > lastProgress + 4) {
                            lastProgress = progress;
                            final int p = progress;
                            new Handler(Looper.getMainLooper())
                                    .post(() -> mWebView.evaluateJavascript(onProgressJS + "(" + p + ");", null));
                        }
                    }
                }
                fos.flush();
                fos.close();
                is.close();
                connection.disconnect();

                Log.d("WebAppInterface", "Download with callback complete: " + folder + "/" + fileName);

                // إرسال 100% ثم الإكمال
                new Handler(Looper.getMainLooper()).post(() -> {
                    mWebView.evaluateJavascript(onProgressJS + "(100);", null);
                    mWebView.evaluateJavascript(onCompleteJS + ";", null);
                });

            } catch (Exception e) {
                Log.e("WebAppInterface", "Download error: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() -> mWebView
                        .evaluateJavascript("if(window.onDownloadError) window.onDownloadError('interrupted');", null));
            }
        }).start();
    }

    // ============================================================
    // 8. تحميل مجموعة ملفات (Batch Download) مع تتبع التقدم
    // ============================================================
    @JavascriptInterface
    public void downloadBatch(final String jsonQueue, final String surahName, final String reciterName) {
        new Thread(() -> {
            try {
                org.json.JSONArray queue = new org.json.JSONArray(jsonQueue);
                int total = queue.length();
                int completed = 0;

                Log.d("WebAppInterface",
                        "Starting batch download: " + total + " files for " + surahName + " - " + reciterName);

                for (int i = 0; i < total; i++) {
                    org.json.JSONObject item = queue.getJSONObject(i);
                    String fileUrl = item.getString("url");
                    String folder = item.getString("folder");
                    String fileName = item.getString("file");

                    File localDir = new File(mContext.getFilesDir(), "local_files/" + folder);
                    if (!localDir.exists()) {
                        localDir.mkdirs();
                    }

                    File outputFile = new File(localDir, fileName);

                    // لو الملف موجود قبل كده، خطيه
                    if (outputFile.exists() && outputFile.length() > 0) {
                        completed++;
                        continue;
                    }

                    try {
                        URL url = new URL(fileUrl);
                        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                        connection.setConnectTimeout(10000);
                        connection.setReadTimeout(20000);
                        connection.connect();

                        if (connection.getResponseCode() == HttpURLConnection.HTTP_OK) {
                            InputStream is = new BufferedInputStream(connection.getInputStream());
                            FileOutputStream fos = new FileOutputStream(outputFile);
                            byte[] buffer = new byte[8192];
                            int count;
                            while ((count = is.read(buffer)) != -1) {
                                fos.write(buffer, 0, count);
                            }
                            fos.flush();
                            fos.close();
                            is.close();
                        }
                        connection.disconnect();
                    } catch (Exception fileError) {
                        Log.e("WebAppInterface", "Batch item error: " + fileName + " - " + fileError.getMessage());
                    }

                    completed++;
                    final int progress = (int) ((completed * 100.0) / total);
                    new Handler(Looper.getMainLooper()).post(() -> mWebView.evaluateJavascript(
                            "if(window.updateDownloadProgress) window.updateDownloadProgress(" + progress + ");",
                            null));
                }

                // إرسال إشارة الانتهاء
                new Handler(Looper.getMainLooper()).post(() -> mWebView
                        .evaluateJavascript("if(window.onBatchComplete) window.onBatchComplete();", null));

                Log.d("WebAppInterface", "Batch download complete: " + total + " files");

            } catch (Exception e) {
                Log.e("WebAppInterface", "Batch download error: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() -> mWebView
                        .evaluateJavascript("if(window.onDownloadError) window.onDownloadError('interrupted');", null));
            }
        }).start();
    }

    // ============================================================
    // 9. نظام الأذان — Bridge Functions
    // ============================================================

    /**
     * حفظ إعدادات الأذان وجدولة المنبهات
     * الفرونت بيبعت JSON فيه كل الإعدادات
     */
    @JavascriptInterface
    public void scheduleAdhan(final String configJson) {
        try {
            // حفظ الإعدادات
            com.yousef.sunnahpro.adhan.AdhanPreferences prefs = new com.yousef.sunnahpro.adhan.AdhanPreferences(
                    mContext);
            prefs.saveFromJson(configJson);

            // جدولة المنبهات
            com.yousef.sunnahpro.adhan.AdhanScheduler.rescheduleAll(mContext);

            Log.d("WebAppInterface", "✅ Adhan scheduled successfully");

            // إرسال تأكيد للفرونت
            new Handler(Looper.getMainLooper()).post(() -> mWebView.evaluateJavascript(
                    "if(window.onAdhanScheduled) window.onAdhanScheduled(true);", null));

        } catch (Exception e) {
            Log.e("WebAppInterface", "❌ Failed to schedule adhan: " + e.getMessage());
            new Handler(Looper.getMainLooper()).post(() -> mWebView.evaluateJavascript(
                    "if(window.onAdhanScheduled) window.onAdhanScheduled(false);", null));
        }
    }

    /**
     * إرجاع إعدادات الأذان المحفوظة (للفرونت)
     */
    @JavascriptInterface
    public String getAdhanSettings() {
        try {
            com.yousef.sunnahpro.adhan.AdhanPreferences prefs = new com.yousef.sunnahpro.adhan.AdhanPreferences(
                    mContext);
            return prefs.toJson();
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error reading adhan settings: " + e.getMessage());
            return "{}";
        }
    }

    /**
     * تجربة أذان صلاة معينة
     */
    @JavascriptInterface
    public void testAdhan(String prayer) {
        try {
            android.content.Intent intent = new android.content.Intent(mContext,
                    com.yousef.sunnahpro.adhan.AdhanService.class);
            intent.putExtra("prayer", prayer);
            intent.putExtra("alertType", "adhan");
            intent.setAction("PLAY_ADHAN");

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                mContext.startForegroundService(intent);
            } else {
                mContext.startService(intent);
            }

            Log.d("WebAppInterface", "🔊 Testing adhan for: " + prayer);
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error testing adhan: " + e.getMessage());
        }
    }

    /**
     * اختبار الأذان الذكي — يجدول عبر AlarmManager بعد X ثانية
     * المستخدم يقدر يقفل التطبيق ولسه هيسمع الأذان!
     */
    @JavascriptInterface
    public void testAdhanDelayed(String prayer, int delaySeconds) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) mContext.getSystemService(
                    android.content.Context.ALARM_SERVICE);
            if (am == null)
                return;

            android.content.Intent intent = new android.content.Intent(mContext,
                    com.yousef.sunnahpro.adhan.AdhanReceiver.class);
            intent.putExtra("prayer", prayer);
            intent.putExtra("alertType", "adhan");
            intent.setAction("com.yousef.sunnahpro.TEST_ADHAN");

            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(mContext,
                    9999, intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);

            long triggerTime = System.currentTimeMillis() + (delaySeconds * 1000L);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerTime, pi);
                } else {
                    am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerTime, pi);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, triggerTime, pi);
            } else {
                am.setExact(android.app.AlarmManager.RTC_WAKEUP, triggerTime, pi);
            }

            Log.d("WebAppInterface", "⏰ Test adhan scheduled for " + prayer
                    + " in " + delaySeconds + " seconds");

        } catch (Exception e) {
            Log.e("WebAppInterface", "Error scheduling test adhan: " + e.getMessage());
        }
    }

    /**
     * إيقاف الأذان
     */
    @JavascriptInterface
    public void stopAdhan() {
        try {
            android.content.Intent intent = new android.content.Intent(mContext,
                    com.yousef.sunnahpro.adhan.AdhanService.class);
            intent.setAction("STOP_ADHAN");
            mContext.startService(intent);
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error stopping adhan: " + e.getMessage());
        }
    }

    /**
     * طلب صلاحية الموقع
     */
    @JavascriptInterface
    public void requestLocationPermission() {
        if (mContext instanceof MainActivity) {
            ((MainActivity) mContext).runOnUiThread(() -> {
                if (mContext instanceof MainActivity) {
                    ((MainActivity) mContext).requestLocationPermission();
                }
            });
        }
    }

    /**
     * طلب صلاحية الإشعارات (Android 13+)
     */
    @JavascriptInterface
    public void requestNotificationPermission() {
        if (mContext instanceof MainActivity) {
            ((MainActivity) mContext).runOnUiThread(() -> {
                if (mContext instanceof MainActivity) {
                    ((MainActivity) mContext).requestNotificationPermission();
                }
            });
        }
    }

    /**
     * طلب صلاحية المنبه الدقيق (Android 12+)
     */
    @JavascriptInterface
    public void requestExactAlarmPermission() {
        if (mContext instanceof MainActivity) {
            ((MainActivity) mContext).runOnUiThread(() -> {
                if (mContext instanceof MainActivity) {
                    ((MainActivity) mContext).requestExactAlarmPermission();
                }
            });
        }
    }

    /**
     * فحص صلاحية الموقع
     */
    @JavascriptInterface
    public boolean hasLocationPermission() {
        return android.content.pm.PackageManager.PERMISSION_GRANTED == androidx.core.content.ContextCompat
                .checkSelfPermission(mContext,
                        android.Manifest.permission.ACCESS_FINE_LOCATION);
    }

    /**
     * فحص صلاحية الإشعارات
     */
    @JavascriptInterface
    public boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return android.content.pm.PackageManager.PERMISSION_GRANTED == androidx.core.content.ContextCompat
                    .checkSelfPermission(mContext,
                            android.Manifest.permission.POST_NOTIFICATIONS);
        }
        return true; // ما قبل Android 13 مش محتاج صلاحية
    }

    /**
     * فحص صلاحية المنبّه الدقيق (Android 12+)
     */
    @JavascriptInterface
    public boolean canScheduleExactAlarms() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            android.app.AlarmManager am = (android.app.AlarmManager) mContext
                    .getSystemService(Context.ALARM_SERVICE);
            return am != null && am.canScheduleExactAlarms();
        }
        return true;
    }

    /**
     * فحص صلاحية الشاشة الكاملة فوق القفل (Android 14+)
     */
    @JavascriptInterface
    public boolean canUseFullScreenIntent() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            android.app.NotificationManager nm = (android.app.NotificationManager) mContext
                    .getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.canUseFullScreenIntent();
        }
        return true;
    }

    /**
     * فتح إعدادات صلاحية الشاشة الكاملة فوق القفل (Android 14+)
     */
    @JavascriptInterface
    public void requestFullScreenIntentPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT);
                intent.setData(Uri.parse("package:" + mContext.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(intent);
            } catch (Exception e) {
                Log.e("WebAppInterface", "Error requesting full screen intent: " + e.getMessage());
            }
        }
    }

    /**
     * فحص صلاحية الظهور فوق التطبيقات الأخرى
     */
    @JavascriptInterface
    public boolean canDrawOverlays() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return android.provider.Settings.canDrawOverlays(mContext);
        }
        return true;
    }

    /**
     * فتح إعدادات صلاحية الظهور فوق التطبيقات الأخرى
     */
    @JavascriptInterface
    public void requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + mContext.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(intent);
            } catch (Exception e) {
                Log.e("WebAppInterface", "Error requesting overlay permission: " + e.getMessage());
            }
        }
    }

    /**
     * فحص استثناء توفير البطارية
     */
    @JavascriptInterface
    public boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.os.PowerManager pm = (android.os.PowerManager) mContext
                    .getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(mContext.getPackageName());
        }
        return true;
    }

    /**
     * طلب استثناء توفير البطارية
     */
    @JavascriptInterface
    public void requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + mContext.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mContext.startActivity(intent);
            } catch (Exception e) {
                Log.e("WebAppInterface", "Error requesting battery optimization ignore: " + e.getMessage());
            }
        }
    }

    /**
     * غفوة الأذان (مؤقت جديد بعد X دقيقة)
     */
    @JavascriptInterface
    public void snoozeAdhan(int minutes) {
        try {
            stopAdhan();
            com.yousef.sunnahpro.adhan.AdhanScheduler.scheduleSnooze(mContext, Math.max(1, minutes), "dhuhr");
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error snoozing adhan: " + e.getMessage());
        }
    }

    /**
     * كتم/إلغاء كتم صوت الأذان الحالي
     */
    @JavascriptInterface
    public void muteAdhan(boolean muted) {
        try {
            Intent muteIntent = new Intent(mContext, com.yousef.sunnahpro.adhan.AdhanService.class);
            muteIntent.setAction("MUTE_ADHAN");
            muteIntent.putExtra("isMuted", muted);
            mContext.startService(muteIntent);
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error muting adhan: " + e.getMessage());
        }
    }

    // ============================================================
    // 🎵 Lock-screen / Notification Media Controls Bridge
    // ============================================================

    @JavascriptInterface
    public void updateMediaNotification(String json) {
        if (json == null || json.trim().isEmpty()) return;
        try {
            org.json.JSONObject obj = new org.json.JSONObject(json);
            String title = obj.optString("title", "Sunnah Pro");
            String subtitle = obj.optString("subtitle", "Sunnah Pro");
            String album = obj.optString("album", "Sunnah Pro");
            String coverUrl = obj.optString("coverUrl", "");
            boolean isPlaying = obj.optBoolean("isPlaying", false);
            boolean isLive = obj.optBoolean("isLive", false);
            boolean hasQueue = obj.optBoolean("hasQueue", false);
            double positionSec = obj.optDouble("positionSec", 0.0);
            double durationSec = obj.optDouble("durationSec", 0.0);

            long positionMs = Double.isFinite(positionSec) && positionSec > 0 ? Math.round(positionSec * 1000.0) : 0L;
            long durationMs = Double.isFinite(durationSec) && durationSec > 0 ? Math.round(durationSec * 1000.0) : 0L;

            com.yousef.sunnahpro.media.MediaPlaybackService.setWebView(mWebView);

            Intent intent = new Intent(mContext, com.yousef.sunnahpro.media.MediaPlaybackService.class);
            intent.setAction(com.yousef.sunnahpro.media.MediaPlaybackService.ACTION_UPDATE);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_TITLE, title);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_SUBTITLE, subtitle);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_ALBUM, album);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_COVER_URL, coverUrl);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_IS_PLAYING, isPlaying);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_IS_LIVE, isLive);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_HAS_QUEUE, hasQueue);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_POSITION_MS, positionMs);
            intent.putExtra(com.yousef.sunnahpro.media.MediaPlaybackService.EXTRA_DURATION_MS, durationMs);

            if (isPlaying && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                androidx.core.content.ContextCompat.startForegroundService(mContext, intent);
            } else {
                mContext.startService(intent);
            }
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error updating media notification: " + e.getMessage());
        }
    }

    @JavascriptInterface
    public void clearMediaNotification() {
        com.yousef.sunnahpro.media.MediaPlaybackService.stop(mContext);
    }

    // ============================================================
    // 🔔 Official Android System Notifications (Broadcasts & Live Updates)
    // ============================================================

    @JavascriptInterface
    public void showNotification(String title, String body, String kind) {
        if (title == null || title.trim().isEmpty()) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                int perm = androidx.core.content.ContextCompat.checkSelfPermission(
                        mContext,
                        android.Manifest.permission.POST_NOTIFICATIONS
                );
                if (perm != PackageManager.PERMISSION_GRANTED) return;
            }

            android.app.NotificationManager nm =
                    (android.app.NotificationManager) mContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            boolean isUpdate = "update".equalsIgnoreCase(kind) || "warning".equalsIgnoreCase(kind);
            String channelId = isUpdate ? "sunnah_pro_updates" : "sunnah_pro_notices";
            String channelName = isUpdate ? "تحديثات سُنّة برو" : "إشعارات وتنبيهات سُنّة برو";

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.NotificationChannel channel = new android.app.NotificationChannel(
                        channelId,
                        channelName,
                        isUpdate
                                ? android.app.NotificationManager.IMPORTANCE_HIGH
                                : android.app.NotificationManager.IMPORTANCE_DEFAULT
                );
                channel.setDescription("إشعارات سُنّة برو الرسمية والتحديثات والتذكيرات الإيمانية");
                channel.enableLights(true);
                channel.setLightColor(0xFFD4AF37);
                nm.createNotificationChannel(channel);
            }

            Intent launchIntent = new Intent(mContext, MainActivity.class);
            launchIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int pendingFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    ? android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE
                    : android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    mContext,
                    channelId.hashCode(),
                    launchIntent,
                    pendingFlags
            );

            String safeBody = body != null ? body.trim() : "";
            androidx.core.app.NotificationCompat.Builder builder =
                    new androidx.core.app.NotificationCompat.Builder(mContext, channelId)
                            .setSmallIcon(R.mipmap.ic_launcher)
                            .setContentTitle(title.trim())
                            .setContentText(safeBody)
                            .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle().bigText(safeBody))
                            .setColor(0xFFD4AF37)
                            .setAutoCancel(true)
                            .setContentIntent(pi)
                            .setPriority(isUpdate
                                    ? androidx.core.app.NotificationCompat.PRIORITY_HIGH
                                    : androidx.core.app.NotificationCompat.PRIORITY_DEFAULT);

            int notifId = isUpdate ? 4201 : (4300 + (Math.abs(title.hashCode()) % 500));
            nm.notify(notifId, builder.build());
        } catch (Exception e) {
            Log.e("WebAppInterface", "Error showing system notification: " + e.getMessage());
        }
    }
}

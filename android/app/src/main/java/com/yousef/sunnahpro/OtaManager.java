package com.yousef.sunnahpro;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * محرك التحديثات الصامتة للواجهة (A/B Slots + Auto-Rollback).
 *
 * البنية:
 *   filesDir/ota/slot_a/ و filesDir/ota/slot_b/ — نسختين معزولتين من حزمة الويب
 *   cacheDir/ota_stage.zip — ملف التحميل المؤقت
 *
 * المفاتيح في SharedPreferences("SunnahPrefs"):
 *   ota_active_slot            "" | "a" | "b"   (الفاضي = أصول الـ APK)
 *   ota_pending_slot           "" | "a" | "b"
 *   ota_pending_web_version    int
 *   ota_active_web_version     int
 *   ota_blacklist_web_version  int
 *   ota_trial_boot_count       int
 *   ota_pending_reports        String (JSON array — بلاغات فشل تُستهلك مرة واحدة)
 *   ota_migration_done         boolean
 *
 * الحالة Singleton — MainActivity و WebAppInterface بيشاركوا نفس الحالة.
 */
public class OtaManager {

    private static final String TAG = "OtaManager";
    public static final String SLOT_A = "a";
    public static final String SLOT_B = "b";
    public static final String SLOT_NONE = "";

    public static final String DIR_OTA = "ota";
    public static final String DIR_SLOT_A = "slot_a";
    public static final String DIR_SLOT_B = "slot_b";
    public static final String STAGE_ZIP = "ota_stage.zip";

    public static final int MAX_BOOT_ATTEMPTS = 2;
    public static final long MAX_ZIP_BYTES = 50L * 1024 * 1024; // 50MB سقف أمان
    private static final int MAX_REPORTED_ERRORS = 3;
    private static final int MAX_PENDING_REPORTS = 5;

    private static volatile OtaManager instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final File otaRoot;
    private final File slotADir;
    private final File slotBDir;
    private final File stageZip;
    private final AtomicBoolean staging = new AtomicBoolean(false);

    // حالةruntime للـ trial الحالي (مش محتاجة persist — لو العملية ماتت الـ boot count هو الحارس)
    private volatile boolean trialBoot = false;
    private volatile boolean trialConfirmed = false;

    // آخر أخطاء JS/تحميل — بتتملى من WebChromeClient/WebViewClient في MainActivity
    private final ArrayDeque<String> recentErrors = new ArrayDeque<>();

    private OtaManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences("SunnahPrefs", Context.MODE_PRIVATE);
        File filesDir = appContext.getFilesDir();
        this.otaRoot = new File(filesDir, DIR_OTA);
        this.slotADir = new File(otaRoot, DIR_SLOT_A);
        this.slotBDir = new File(otaRoot, DIR_SLOT_B);
        this.stageZip = new File(appContext.getCacheDir(), STAGE_ZIP);
    }

    public static synchronized OtaManager getInstance(Context context) {
        if (instance == null) {
            instance = new OtaManager(context);
        }
        return instance;
    }

    // ============================================================
    // Boot / State Machine — يتنادى من MainActivity.onCreate قبل بناء الـ handler
    // ============================================================

    public void onColdStart() {
        migrateLegacyHotUpdate();
        bundledCleanupIfNeeded();

        String pending = getPendingSlot();
        if (!SLOT_NONE.equals(pending)) {
            // إقلاع تجريبي على نسخة لم تتأكد بعد
            int attempts = prefs.getInt("ota_trial_boot_count", 0) + 1;
            prefs.edit().putInt("ota_trial_boot_count", attempts).apply();
            trialBoot = true;
            trialConfirmed = false;
            Log.d(TAG, "Trial boot #" + attempts + " on pending slot " + pending
                    + " (web v" + getPendingWebVersion() + ")");

            if (attempts >= MAX_BOOT_ATTEMPTS) {
                // crashed/failed twice without confirm → auto-rollback
                performRollback("boot_loop");
            }
        } else {
            trialBoot = false;
            trialConfirmed = true; // مفيش trial — الـ watchdog مش هيشتغل
        }
    }

    /** يتنادى لما الـ APK نفسه يتحدث (currentApkCode > last_apk_version_code) */
    public void onApkUpdated() {
        deleteRecursive(otaRoot);
        prefs.edit()
                .remove("ota_active_slot")
                .remove("ota_pending_slot")
                .remove("ota_pending_web_version")
                .remove("ota_active_web_version")
                .remove("ota_blacklist_web_version")
                .remove("ota_trial_boot_count")
                .apply();
        trialBoot = false;
        trialConfirmed = true;
        Log.d(TAG, "APK updated — OTA slots wiped");
    }

    /** ترحيل لمرة واحدة: www_updates القديمة → slot_a */
    private void migrateLegacyHotUpdate() {
        if (prefs.getBoolean("ota_migration_done", false)) return;
        prefs.edit().putBoolean("ota_migration_done", true).apply();

        File legacyDir = new File(appContext.getFilesDir(), "www_updates");
        if (!legacyDir.exists()) return;

        File indexFile = new File(legacyDir, "index.html");
        if (indexFile.exists()) {
            try {
                otaRoot.mkdirs();
                File target = slotADir;
                deleteRecursive(target);
                target.mkdirs();
                moveDirContents(legacyDir, target);
                int legacyVersion = Math.max(
                        prefs.getInt("DOWNLOADED_WEB_VERSION", 0),
                        BuildConfig.BUNDLED_WEB_VERSION);
                prefs.edit()
                        .putString("ota_active_slot", SLOT_A)
                        .putInt("ota_active_web_version", legacyVersion)
                        .remove("DOWNLOADED_WEB_VERSION")
                        .apply();
                Log.d(TAG, "Migrated legacy www_updates → slot_a (web v" + legacyVersion + ")");
            } catch (Exception e) {
                Log.e(TAG, "Legacy migration failed: " + e.getMessage());
            }
        }
        deleteRecursive(legacyDir);
    }

    private void moveDirContents(File from, File to) {
        File[] children = from.listFiles();
        if (children == null) return;
        for (File child : children) {
            File dest = new File(to, child.getName());
            if (child.isDirectory()) {
                dest.mkdirs();
                moveDirContents(child, dest);
            } else {
                child.renameTo(dest);
            }
        }
    }

    /** لو الـ APK المدمج أحدث من أي slot → امسح الـ OTA بالكامل */
    private void bundledCleanupIfNeeded() {
        int bundled = BuildConfig.BUNDLED_WEB_VERSION;
        int active = getActiveWebVersion();
        int pending = getPendingWebVersion();
        int best = Math.max(active, pending);
        if (best > 0 && bundled >= best) {
            deleteRecursive(otaRoot);
            prefs.edit()
                    .remove("ota_active_slot")
                    .remove("ota_pending_slot")
                    .remove("ota_pending_web_version")
                    .remove("ota_active_web_version")
                    .remove("ota_trial_boot_count")
                    .apply();
            trialBoot = false;
            trialConfirmed = true;
            Log.d(TAG, "Bundled web v" + bundled + " >= OTA v" + best + " — slots wiped");
        }
    }

    // ============================================================
    // Serving — بيتنادى مع كل request من الـ PathHandler
    // ============================================================

    /** المجلد اللي بيتقدم دلوقتي: pending (trial) أولاً ثم active. null = أصول APK */
    public File getServingDir() {
        String pending = getPendingSlot();
        if (!SLOT_NONE.equals(pending)) {
            return dirForSlot(pending);
        }
        String active = getActiveSlot();
        if (!SLOT_NONE.equals(active)) {
            return dirForSlot(active);
        }
        return null;
    }

    private File dirForSlot(String slot) {
        if (SLOT_A.equals(slot)) return slotADir;
        if (SLOT_B.equals(slot)) return slotBDir;
        return null;
    }

    public boolean isTrialBoot() {
        return trialBoot && !trialConfirmed && !SLOT_NONE.equals(getPendingSlot());
    }

    public boolean isTrialConfirmed() {
        return trialConfirmed;
    }

    /** النسخة الفعلية للويب الشغالة = max(الـ slot بيتقدم, المدمج) */
    public int getEffectiveWebVersion() {
        String pending = getPendingSlot();
        int serving;
        if (!SLOT_NONE.equals(pending)) {
            serving = getPendingWebVersion();
        } else {
            serving = getActiveWebVersion();
        }
        return Math.max(serving, BuildConfig.BUNDLED_WEB_VERSION);
    }

    // ============================================================
    // Confirm / Rollback
    // ============================================================

    /** React أكد إن الـ boot نجح → ترقية pending لـ active */
    public void confirmWebBootOk() {
        String pending = getPendingSlot();
        if (SLOT_NONE.equals(pending)) return; // مفيش trial — no-op

        int pendingVersion = getPendingWebVersion();
        prefs.edit()
                .putString("ota_active_slot", pending)
                .putInt("ota_active_web_version", pendingVersion)
                .remove("ota_pending_slot")
                .remove("ota_pending_web_version")
                .putInt("ota_trial_boot_count", 0)
                .apply();

        // مسح الـ slot التاني (القديم) — التوفير + نظافة
        String other = SLOT_A.equals(pending) ? SLOT_B : SLOT_A;
        deleteRecursive(dirForSlot(other));

        trialBoot = false;
        trialConfirmed = true;
        Log.d(TAG, "OTA v" + pendingVersion + " confirmed on slot " + pending);
    }

    /**
     * Rollback: حظر النسخة الفاشلة + بلاغ + مسح pending + الرجوع للـ active/أصول APK.
     * بيرجع true لو كان فيه pending اتلغى (المستدعي يعمل reload).
     */
    public boolean performRollback(String reason) {
        String pending = getPendingSlot();
        if (SLOT_NONE.equals(pending)) return false;

        int failedVersion = getPendingWebVersion();
        prefs.edit()
                .putInt("ota_blacklist_web_version", failedVersion)
                .remove("ota_pending_slot")
                .remove("ota_pending_web_version")
                .putInt("ota_trial_boot_count", 0)
                .apply();

        deleteRecursive(dirForSlot(pending));
        recordFailure(reason, failedVersion);

        trialBoot = false;
        trialConfirmed = true;
        Log.w(TAG, "OTA v" + failedVersion + " rolled back: " + reason);
        return true;
    }

    // ============================================================
    // Staging — تحميل + تحقق + فك في الـ slot الفاضي
    // ============================================================

    public void stageWebOta(final String zipUrl, final String expectedSha256, final int versionCode) {
        new Thread(() -> {
            // حراس قبل أي حاجة
            if (!zipUrl.toLowerCase().startsWith("https://")) {
                Log.w(TAG, "stageWebOta rejected: non-https url");
                return;
            }
            if (!staging.compareAndSet(false, true)) {
                Log.d(TAG, "stageWebOta skipped: already staging");
                return;
            }
            try {
                int floor = Math.max(getEffectiveWebVersion(), BuildConfig.BUNDLED_WEB_VERSION);
                if (versionCode <= floor) {
                    Log.d(TAG, "stageWebOta skipped: v" + versionCode + " <= current v" + floor);
                    return;
                }
                if (versionCode == prefs.getInt("ota_blacklist_web_version", 0)) {
                    Log.d(TAG, "stageWebOta skipped: v" + versionCode + " blacklisted");
                    return;
                }
                if (!SLOT_NONE.equals(getPendingSlot())) {
                    // trial شغال — نستنى ما يتأكد أو يتلغى
                    Log.d(TAG, "stageWebOta skipped: pending slot exists");
                    return;
                }

                // الـ slot الهدف = عكس الـ active (أو slot_a لو مفيش active)
                String active = getActiveSlot();
                String target = SLOT_A.equals(active) ? SLOT_B : SLOT_A;
                File targetDir = dirForSlot(target);

                // 1) تحميل في cacheDir
                if (!downloadToCache(zipUrl)) {
                    recordFailure("download_failed", versionCode);
                    return;
                }

                // 2) تحقق SHA-256
                if (expectedSha256 != null && !expectedSha256.isEmpty()) {
                    String actual = sha256File(stageZip);
                    if (actual == null || !actual.equalsIgnoreCase(expectedSha256.trim())) {
                        Log.w(TAG, "SHA-256 mismatch for v" + versionCode);
                        recordFailure("sha256_mismatch", versionCode);
                        return;
                    }
                }

                // 3) فك في الـ slot الهدف (امسحه الأول)
                deleteRecursive(targetDir);
                targetDir.mkdirs();
                if (!extractZipSafe(stageZip, targetDir)) {
                    deleteRecursive(targetDir);
                    recordFailure("extract_failed", versionCode);
                    return;
                }

                // 4) تسجيل pending — يتفعل مع الـ cold start الجاي
                prefs.edit()
                        .putString("ota_pending_slot", target)
                        .putInt("ota_pending_web_version", versionCode)
                        .apply();
                Log.d(TAG, "OTA v" + versionCode + " staged on slot " + target
                        + " — activates next cold start");
            } catch (Exception e) {
                Log.e(TAG, "stageWebOta error: " + e.getMessage());
                recordFailure("staging_error", versionCode);
            } finally {
                staging.set(false);
                if (stageZip.exists()) stageZip.delete();
            }
        }).start();
    }

    private boolean downloadToCache(String zipUrl) {
        HttpURLConnectionHolder conn = null;
        try {
            java.net.URL url = new java.net.URL(zipUrl);
            java.net.HttpURLConnection connection = (java.net.HttpURLConnection) url.openConnection();
            conn = new HttpURLConnectionHolder(connection);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            connection.setInstanceFollowRedirects(true);
            connection.connect();

            if (connection.getResponseCode() != java.net.HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "OTA download HTTP " + connection.getResponseCode());
                return false;
            }
            long contentLength = connection.getContentLengthLong();
            if (contentLength > MAX_ZIP_BYTES) {
                Log.w(TAG, "OTA zip too large: " + contentLength);
                return false;
            }

            InputStream is = new BufferedInputStream(connection.getInputStream());
            FileOutputStream fos = new FileOutputStream(stageZip);
            byte[] buffer = new byte[16384];
            long total = 0;
            int count;
            while ((count = is.read(buffer)) != -1) {
                total += count;
                if (total > MAX_ZIP_BYTES) {
                    Log.w(TAG, "OTA zip exceeded size cap while streaming");
                    fos.close();
                    is.close();
                    return false;
                }
                fos.write(buffer, 0, count);
            }
            fos.close();
            is.close();
            return stageZip.exists() && stageZip.length() > 0;
        } catch (Exception e) {
            Log.e(TAG, "OTA download error: " + e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.connection.disconnect();
        }
    }

    // غلاف صغير عشان نقدر نعمل disconnect في finally
    private static class HttpURLConnectionHolder {
        final java.net.HttpURLConnection connection;
        HttpURLConnectionHolder(java.net.HttpURLConnection c) { this.connection = c; }
    }

    private String sha256File(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = new FileInputStream(file)) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = is.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                }
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            Log.e(TAG, "SHA-256 compute error: " + e.getMessage());
            return null;
        }
    }

    /** فك ضغط مع حماية Zip Slip — بيرفض أي entry بيهرب بره الـ targetDir */
    private boolean extractZipSafe(File zipFile, File targetDir) {
        try {
            String targetCanonical = targetDir.getCanonicalPath() + File.separator;
            try (ZipInputStream zis = new ZipInputStream(
                    new BufferedInputStream(new FileInputStream(zipFile)))) {
                ZipEntry ze;
                while ((ze = zis.getNextEntry()) != null) {
                    File dest = new File(targetDir, ze.getName());
                    String destCanonical = dest.getCanonicalPath();
                    if (!destCanonical.startsWith(targetCanonical)
                            && !destCanonical.equals(targetDir.getCanonicalPath())) {
                        Log.w(TAG, "Zip Slip blocked: " + ze.getName());
                        return false;
                    }
                    if (ze.isDirectory()) {
                        dest.mkdirs();
                    } else {
                        File parent = dest.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        try (FileOutputStream fos = new FileOutputStream(dest)) {
                            byte[] buffer = new byte[16384];
                            int count;
                            while ((count = zis.read(buffer)) != -1) {
                                fos.write(buffer, 0, count);
                            }
                        }
                    }
                    zis.closeEntry();
                }
            }
            // لازم يكون فيه index.html — وإلا الـ slot مش صالح
            return new File(targetDir, "index.html").exists();
        } catch (Exception e) {
            Log.e(TAG, "Extract error: " + e.getMessage());
            return false;
        }
    }

    // ============================================================
    // Diagnostics — أخطاء JS تُلتقط من MainActivity وتُبلَّغ عبر الويب
    // ============================================================

    public void recordJsError(String message) {
        synchronized (recentErrors) {
            recentErrors.addLast(truncate(message, 300));
            while (recentErrors.size() > MAX_REPORTED_ERRORS) recentErrors.pollFirst();
        }
    }

    private JSONArray snapshotErrors() {
        synchronized (recentErrors) {
            JSONArray arr = new JSONArray();
            for (String e : recentErrors) arr.put(e);
            return arr;
        }
    }

    private void recordFailure(String reason, int webVersionCode) {
        try {
            JSONObject report = new JSONObject();
            report.put("web_version_code", webVersionCode);
            report.put("reason", reason);
            report.put("apk_build", getApkVersionCode());
            report.put("at", System.currentTimeMillis());
            report.put("errors", snapshotErrors());

            SharedPreferences.Editor editor = prefs.edit();
            JSONArray existing = new JSONArray(prefs.getString("ota_pending_reports", "[]"));
            // dedupe: نفس version+reason مرة واحدة بس
            for (int i = 0; i < existing.length(); i++) {
                JSONObject r = existing.optJSONObject(i);
                if (r != null
                        && r.optInt("web_version_code") == webVersionCode
                        && reason.equals(r.optString("reason"))) {
                    editor.apply();
                    return;
                }
            }
            existing.put(report);
            while (existing.length() > MAX_PENDING_REPORTS) existing.remove(0);
            editor.putString("ota_pending_reports", existing.toString()).apply();
        } catch (Exception e) {
            Log.e(TAG, "recordFailure error: " + e.getMessage());
        }
    }

    /** الويب بيستهلك البلاغات مرة واحدة — بيرجع JSON array أو "" */
    public String consumeOtaDiagnostics() {
        String raw = prefs.getString("ota_pending_reports", "");
        if (raw == null || raw.isEmpty() || "[]".equals(raw)) return "";
        prefs.edit().remove("ota_pending_reports").apply();
        return raw;
    }

    // ============================================================
    // Helpers
    // ============================================================

    private int getApkVersionCode() {
        try {
            android.content.pm.PackageInfo pInfo = appContext.getPackageManager()
                    .getPackageInfo(appContext.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) pInfo.getLongVersionCode();
            }
            return pInfo.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String getActiveSlot() {
        return prefs.getString("ota_active_slot", SLOT_NONE);
    }

    private String getPendingSlot() {
        return prefs.getString("ota_pending_slot", SLOT_NONE);
    }

    private int getActiveWebVersion() {
        return prefs.getInt("ota_active_web_version", 0);
    }

    private int getPendingWebVersion() {
        return prefs.getInt("ota_pending_web_version", 0);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private void deleteRecursive(File fileOrDirectory) {
        if (fileOrDirectory != null && fileOrDirectory.exists()) {
            if (fileOrDirectory.isDirectory()) {
                File[] children = fileOrDirectory.listFiles();
                if (children != null) {
                    for (File child : children) deleteRecursive(child);
                }
            }
            fileOrDirectory.delete();
        }
    }
}

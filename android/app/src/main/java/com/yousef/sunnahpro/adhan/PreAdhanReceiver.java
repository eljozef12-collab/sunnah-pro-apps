package com.yousef.sunnahpro.adhan;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import com.yousef.sunnahpro.R;

import java.util.HashMap;
import java.util.Map;

/**
 * PreAdhanReceiver — التنبيه المسبق (قبل الأذان بـ 10 دقائق)
 * ─────────────────────────────────────────────────────────────
 * بيعرض إشعار هادي للمستخدم: "صلاة الظهر بعد 10 دقائق"
 */
public class PreAdhanReceiver extends BroadcastReceiver {

    private static final String TAG = "PreAdhanReceiver";
    private static final String CHANNEL_ID = "pre_adhan_channel";
    private static final int NOTIFICATION_ID = 3001;

    private static final Map<String, String> PRAYER_NAMES = new HashMap<>();

    static {
        PRAYER_NAMES.put("fajr", "الفجر");
        PRAYER_NAMES.put("dhuhr", "الظهر");
        PRAYER_NAMES.put("asr", "العصر");
        PRAYER_NAMES.put("maghrib", "المغرب");
        PRAYER_NAMES.put("isha", "العشاء");
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String prayer = intent.getStringExtra("prayer");
        if (prayer == null)
            return;

        String prayerName = PRAYER_NAMES.getOrDefault(prayer, prayer);
        Log.d(TAG, "🔔 Pre-adhan alert for: " + prayerName);

        long adhanTime = intent.getLongExtra("adhanTime", 0);

        createNotificationChannel(context);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("🕌 صلاة " + prayerName + " تقترب")
                .setContentText("استعد للصلاة — حان وقت التحضر")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .setDefaults(NotificationCompat.DEFAULT_VIBRATE);

        // إضافة عداد تنازلي شغال في الإشعار نفسه (Android 7+)
        if (adhanTime > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setWhen(adhanTime)
                    .setContentText("متبقي على الأذان:");
        }

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID + prayer.hashCode(), builder.build());
        }

        // إضاءة الشاشة واهتزاز اجباري
        wakeScreenAndVibrate(context);
    }

    private void wakeScreenAndVibrate(Context context) {
        try {
            // 1. إضاءة الشاشة
            android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                @SuppressWarnings("deprecation")
                int flags = android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK |
                        android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP |
                        android.os.PowerManager.ON_AFTER_RELEASE;

                android.os.PowerManager.WakeLock wakeLock = pm.newWakeLock(flags, "SunnahPro:PreAdhanWakeLock");
                wakeLock.acquire(10000); // تنور 10 ثواني
            }

            // 2. اهتزاز مباشر
            android.os.Vibrator vibrator = (android.os.Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                long[] pattern = { 0, 500, 200, 500 };
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1));
                } else {
                    vibrator.vibrate(pattern, -1);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error waking screen/vibrating: " + e.getMessage());
        }
    }

    private void createNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "تنبيهات ما قبل الأذان",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("تنبيه قبل موعد الأذان بـ 10 دقائق");

            // تفعيل الاهتزاز في القناة
            channel.enableVibration(true);
            channel.setVibrationPattern(new long[] { 0, 500, 200, 500 });

            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null)
                nm.createNotificationChannel(channel);
        }
    }
}

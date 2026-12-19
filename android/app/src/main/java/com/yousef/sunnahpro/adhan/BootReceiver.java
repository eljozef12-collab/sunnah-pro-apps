package com.yousef.sunnahpro.adhan;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * BootReceiver — إعادة جدولة الأذان بعد إعادة تشغيل الموبايل
 * ────────────────────────────────────────────────────────────
 * المنبهات بتتمسح لما الموبايل يعمل restart.
 * الـ Receiver ده بيعيد جدولتها كلها من SharedPreferences.
 * بيشتغل أوفلاين — بيحسب المواقيت من المكتبة المحلية.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {

            Log.d(TAG, "📱 Device booted — rescheduling Adhan alarms");

            try {
                AdhanPreferences prefs = new AdhanPreferences(context);
                if (prefs.isAdhanEnabled()) {
                    AdhanScheduler.rescheduleAll(context);
                    Log.d(TAG, "✅ Adhan alarms rescheduled after boot");
                } else {
                    Log.d(TAG, "⚠️ Adhan is disabled — no alarms to schedule");
                }
            } catch (Exception e) {
                Log.e(TAG, "❌ Failed to reschedule after boot: " + e.getMessage());
            }
        }
    }
}

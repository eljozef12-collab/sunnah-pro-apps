package com.yousef.sunnahpro.adhan;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * AdhanReceiver — مستقبل منبه الأذان
 * ─────────────────────────────────────────
 * لما الوقت يحين، الأندرويد بيصحي الـ Receiver ده
 * وهو بيشغل AdhanService كـ Foreground Service.
 */
public class AdhanReceiver extends BroadcastReceiver {

    private static final String TAG = "AdhanReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String prayer = intent.getStringExtra("prayer");
        String alertType = intent.getStringExtra("alertType");

        if (prayer == null)
            prayer = "unknown";
        if (alertType == null)
            alertType = "adhan";

        Log.d(TAG, "🕌 Adhan alarm triggered for: " + prayer + " [" + alertType + "]");

        // شغل الخدمة الأمامية
        Intent serviceIntent = new Intent(context, AdhanService.class);
        serviceIntent.putExtra("prayer", prayer);
        serviceIntent.putExtra("alertType", alertType);
        serviceIntent.setAction("PLAY_ADHAN");

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Exception e) {
            Log.e(TAG, "❌ Failed to start AdhanService: " + e.getMessage());
        }

        // ── تشغيل شاشة الأذان مباشرة ──
        // AlarmManager gives us temporary privilege to start activities from the
        // background
        if (!"notification".equals(alertType)) {
            Intent activityIntent = new Intent(context, AdhanActivity.class);
            activityIntent.putExtra("prayer", prayer);
            activityIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try {
                context.startActivity(activityIntent);
            } catch (Exception e) {
                Log.e(TAG, "❌ Failed to start AdhanActivity directly: " + e.getMessage());
            }
        }

        // إعادة جدولة الأذان القادم (لبكرة)
        try {
            AdhanScheduler.rescheduleAll(context);
        } catch (Exception e) {
            Log.e(TAG, "❌ Failed to reschedule: " + e.getMessage());
        }
    }
}

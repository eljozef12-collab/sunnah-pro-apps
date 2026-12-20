package com.yousef.sunnahpro.adhan;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import com.batoulapps.adhan.CalculationMethod;
import com.batoulapps.adhan.CalculationParameters;
import com.batoulapps.adhan.Coordinates;
import com.batoulapps.adhan.Madhab;
import com.batoulapps.adhan.PrayerTimes;
import com.batoulapps.adhan.data.DateComponents;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * AdhanScheduler — جدولة منبهات الأذان
 * ─────────────────────────────────────────
 * بيستخدم AlarmManager لجدولة منبه دقيق لكل صلاة.
 * بيحسب المواقيت محلياً (أوفلاين) باستخدام مكتبة Adhan.
 * كل صلاة ليها Request Code مختلف عشان نقدر نلغيها لوحدها.
 */
public class AdhanScheduler {

    private static final String TAG = "AdhanScheduler";

    // Request codes لكل صلاة (منبه الأذان)
    public static final int RC_FAJR = 1001;
    public static final int RC_DHUHR = 1002;
    public static final int RC_ASR = 1003;
    public static final int RC_MAGHRIB = 1004;
    public static final int RC_ISHA = 1005;

    // Request codes للتنبيه المسبق (قبل 10 دقائق)
    public static final int RC_PRE_FAJR = 2001;
    public static final int RC_PRE_DHUHR = 2002;
    public static final int RC_PRE_ASR = 2003;
    public static final int RC_PRE_MAGHRIB = 2004;
    public static final int RC_PRE_ISHA = 2005;

    private static final Map<String, Integer> PRAYER_RC = new HashMap<>();
    private static final Map<String, Integer> PRE_PRAYER_RC = new HashMap<>();

    static {
        PRAYER_RC.put("fajr", RC_FAJR);
        PRAYER_RC.put("dhuhr", RC_DHUHR);
        PRAYER_RC.put("asr", RC_ASR);
        PRAYER_RC.put("maghrib", RC_MAGHRIB);
        PRAYER_RC.put("isha", RC_ISHA);

        PRE_PRAYER_RC.put("fajr", RC_PRE_FAJR);
        PRE_PRAYER_RC.put("dhuhr", RC_PRE_DHUHR);
        PRE_PRAYER_RC.put("asr", RC_PRE_ASR);
        PRE_PRAYER_RC.put("maghrib", RC_PRE_MAGHRIB);
        PRE_PRAYER_RC.put("isha", RC_PRE_ISHA);
    }

    // ■ خريطة طرق الحساب حسب كود الدولة
    private static final Map<String, CalculationMethod> COUNTRY_METHODS = new HashMap<>();

    static {
        COUNTRY_METHODS.put("EG", CalculationMethod.EGYPTIAN);
        COUNTRY_METHODS.put("SA", CalculationMethod.UMM_AL_QURA);
        COUNTRY_METHODS.put("AE", CalculationMethod.DUBAI);
        COUNTRY_METHODS.put("KW", CalculationMethod.KUWAIT);
        COUNTRY_METHODS.put("QA", CalculationMethod.QATAR);
        COUNTRY_METHODS.put("TR", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("PK", CalculationMethod.KARACHI);
        COUNTRY_METHODS.put("IN", CalculationMethod.KARACHI);
        COUNTRY_METHODS.put("BD", CalculationMethod.KARACHI);
        COUNTRY_METHODS.put("MY", CalculationMethod.SINGAPORE);
        COUNTRY_METHODS.put("SG", CalculationMethod.SINGAPORE);
        COUNTRY_METHODS.put("ID", CalculationMethod.SINGAPORE);
        COUNTRY_METHODS.put("US", CalculationMethod.NORTH_AMERICA);
        COUNTRY_METHODS.put("CA", CalculationMethod.NORTH_AMERICA);
        COUNTRY_METHODS.put("BH", CalculationMethod.UMM_AL_QURA);
        COUNTRY_METHODS.put("OM", CalculationMethod.UMM_AL_QURA);
        COUNTRY_METHODS.put("YE", CalculationMethod.UMM_AL_QURA);
        COUNTRY_METHODS.put("JO", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("LB", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("SY", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("IQ", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("LY", CalculationMethod.EGYPTIAN);
        COUNTRY_METHODS.put("SD", CalculationMethod.EGYPTIAN);
        COUNTRY_METHODS.put("MA", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("DZ", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("TN", CalculationMethod.MUSLIM_WORLD_LEAGUE);
        COUNTRY_METHODS.put("PS", CalculationMethod.MUSLIM_WORLD_LEAGUE);
    }

    // ══════════════════════════════════════════════════
    // إعادة جدولة كل المنبهات
    // ══════════════════════════════════════════════════
    public static void rescheduleAll(Context context) {
        AdhanPreferences prefs = new AdhanPreferences(context);

        if (!prefs.isAdhanEnabled()) {
            Log.d(TAG, "⚠️ Adhan is disabled — cancelling all alarms");
            cancelAll(context);
            return;
        }

        double lat = prefs.getLatitude();
        double lng = prefs.getLongitude();

        if (lat == 0 && lng == 0) {
            Log.e(TAG, "❌ No location saved — cannot schedule");
            return;
        }

        // حساب المواقيت محلياً (أوفلاين)
        Map<String, Date> times = calculatePrayerTimes(lat, lng, prefs.getCountryCode());

        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null)
            return;

        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.US);
        Date now = new Date();

        for (String prayer : AdhanPreferences.PRAYERS) {
            Date prayerDate = times.get(prayer);
            if (prayerDate == null)
                continue;

            // ── تحقق هل الصلاة مفعلة ──
            if (!prefs.isPrayerEnabled(prayer)) {
                cancelAlarm(context, alarmManager, PRAYER_RC.get(prayer));
                cancelAlarm(context, alarmManager, PRE_PRAYER_RC.get(prayer));
                Log.d(TAG, "⏸️ " + prayer + " is disabled — skipped");
                continue;
            }

            // ── لو نوع التنبيه "صامت" — ملناش دعوة ──
            String alertType = prefs.getAlertType(prayer);
            if ("silent".equals(alertType)) {
                cancelAlarm(context, alarmManager, PRAYER_RC.get(prayer));
                cancelAlarm(context, alarmManager, PRE_PRAYER_RC.get(prayer));
                Log.d(TAG, "🔇 " + prayer + " is silent — skipped");
                continue;
            }

            // ── لو الوقت فات النهارده — جدول لبكرة ──
            long triggerTime = prayerDate.getTime();
            if (triggerTime <= System.currentTimeMillis()) {
                // أضف 24 ساعة
                triggerTime += 24 * 60 * 60 * 1000L;
                Log.d(TAG, "⏩ " + prayer + " has passed today — scheduling for tomorrow");
            }

            // ── جدول منبه الأذان ──
            scheduleExactAlarm(context, alarmManager, triggerTime, prayer, alertType,
                    PRAYER_RC.get(prayer), false);
            Log.d(TAG, "⏰ Scheduled " + prayer + " at " + sdf.format(new Date(triggerTime))
                    + " [" + alertType + "]");

            // ── جدول التنبيه المسبق حسب اختيار المستخدم ──
            int preMins = prefs.getPreAdhanMinutes();
            if (prefs.isPreAdhanAlertEnabled() && preMins > 0) {
                long preTrigger = triggerTime - (preMins * 60 * 1000L);
                if (preTrigger > System.currentTimeMillis()) {
                    schedulePreAdhanAlarm(context, alarmManager, preTrigger, triggerTime, prayer,
                            PRE_PRAYER_RC.get(prayer));
                    Log.d(TAG, "🔔 Pre-alert for " + prayer + " at " + sdf.format(new Date(preTrigger)));
                }
            }
        }

        Log.d(TAG, "✅ All alarms rescheduled successfully");
    }

    // ══════════════════════════════════════════════════
    // حساب المواقيت أوفلاين
    // ══════════════════════════════════════════════════
    public static Map<String, Date> calculatePrayerTimes(double lat, double lng, String countryCode) {
        Coordinates coordinates = new Coordinates(lat, lng);
        DateComponents dateComponents = DateComponents.from(new Date());

        CalculationMethod method = COUNTRY_METHODS.getOrDefault(countryCode, CalculationMethod.MUSLIM_WORLD_LEAGUE);
        CalculationParameters params = method.getParameters();
        params.madhab = Madhab.SHAFI; // المذهب الشافعي (ممكن نخلي المستخدم يختار)

        PrayerTimes prayerTimes = new PrayerTimes(coordinates, dateComponents, params);

        Map<String, Date> times = new HashMap<>();
        times.put("fajr", prayerTimes.fajr);
        times.put("dhuhr", prayerTimes.dhuhr);
        times.put("asr", prayerTimes.asr);
        times.put("maghrib", prayerTimes.maghrib);
        times.put("isha", prayerTimes.isha);

        return times;
    }

    // ══════════════════════════════════════════════════
    // جدولة منبه دقيق
    // ══════════════════════════════════════════════════
    private static void scheduleExactAlarm(Context context, AlarmManager am,
            long triggerTime, String prayer, String alertType,
            int requestCode, boolean isPreAlert) {

        Intent intent = new Intent(context, AdhanReceiver.class);
        intent.putExtra("prayer", prayer);
        intent.putExtra("alertType", alertType);
        intent.setAction("com.yousef.sunnahpro.ADHAN_" + prayer.toUpperCase());

        PendingIntent pi = PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // أعلى أولوية منبه قانونية في أندرويد (setAlarmClock) — تتجاوز Doze mode
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                Intent showIntent = new Intent(context, com.yousef.sunnahpro.MainActivity.class);
                showIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                PendingIntent showPi = PendingIntent.getActivity(context, requestCode + 500, showIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(triggerTime, showPi);
                am.setAlarmClock(info, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerTime, pi);
            }
        } catch (SecurityException e) {
            Log.e(TAG, "❌ Cannot schedule AlarmClock: " + e.getMessage());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pi);
            }
        }
    }

    /** غفوة الأذان: يجدول منبه واحد بعد `minutes` دقيقة بأولوية AlarmClock. */
    public static void scheduleSnooze(Context context, int minutes, String prayer) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        int safeMins = Math.max(1, minutes);
        long triggerTime = System.currentTimeMillis() + (safeMins * 60 * 1000L);
        scheduleExactAlarm(context, am, triggerTime, prayer != null ? prayer : "dhuhr", "adhan", 9998, false);
        Log.d(TAG, "😴 Snoozed adhan for " + safeMins + " min");
    }

    // ── جدولة التنبيه المسبق ──
    private static void schedulePreAdhanAlarm(Context context, AlarmManager am,
            long triggerTime, long adhanTime, String prayer, int requestCode) {

        Intent intent = new Intent(context, PreAdhanReceiver.class);
        intent.putExtra("prayer", prayer);
        intent.putExtra("adhanTime", adhanTime);
        intent.setAction("com.yousef.sunnahpro.PRE_ADHAN_" + prayer.toUpperCase());

        PendingIntent pi = PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerTime, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pi);
        }
    }

    // ══════════════════════════════════════════════════
    // إلغاء المنبهات
    // ══════════════════════════════════════════════════
    private static void cancelAlarm(Context context, AlarmManager am, int requestCode) {
        Intent intent = new Intent(context, AdhanReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
    }

    public static void cancelAll(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null)
            return;

        for (int rc : PRAYER_RC.values())
            cancelAlarm(context, am, rc);
        for (int rc : PRE_PRAYER_RC.values())
            cancelAlarm(context, am, rc);

        Log.d(TAG, "🚫 All alarms cancelled");
    }
}

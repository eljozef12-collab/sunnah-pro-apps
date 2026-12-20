package com.yousef.sunnahpro.adhan;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

/**
 * AdhanPreferences — مركز تفضيلات الأذان
 * ─────────────────────────────────────────
 * بيحفظ كل إعدادات المستخدم في SharedPreferences:
 * - المواقيت + الموقع + المؤذن + الثيم + نوع التنبيه لكل صلاة
 */
public class AdhanPreferences {

    private static final String TAG = "AdhanPreferences";
    private static final String PREFS_NAME = "adhan_prefs";

    // مفاتيح الموقع
    private static final String KEY_LAT = "location_lat";
    private static final String KEY_LNG = "location_lng";
    private static final String KEY_COUNTRY_CODE = "country_code";
    private static final String KEY_COUNTRY_NAME = "country_name";
    private static final String KEY_CITY = "city_name";
    private static final String KEY_CALC_METHOD = "calc_method";

    // مفاتيح عامة
    private static final String KEY_SELECTED_MUADHIN = "selected_muadhin";
    private static final String KEY_SELECTED_THEME = "selected_theme";
    private static final String KEY_FAJR_SPECIAL_BG = "fajr_special_bg";
    private static final String KEY_ADHAN_ENABLED = "adhan_enabled";
    private static final String KEY_PRE_ADHAN_ALERT = "pre_adhan_alert";
    private static final String KEY_PRE_ADHAN_MINUTES = "pre_adhan_minutes";
    private static final String KEY_IQAMA_TIMER = "iqama_timer";
    private static final String KEY_VIBRATION = "vibration_enabled";

    // الصلوات
    public static final String[] PRAYERS = { "fajr", "dhuhr", "asr", "maghrib", "isha" };

    private final SharedPreferences prefs;

    public AdhanPreferences(Context context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ══════════════════════════════════════════════════
    // حفظ كل الإعدادات من JSON (من الفرونت)
    // ══════════════════════════════════════════════════
    public void saveFromJson(String configJson) {
        try {
            JSONObject config = new JSONObject(configJson);
            SharedPreferences.Editor editor = prefs.edit();

            // الأذان مفعل
            editor.putBoolean(KEY_ADHAN_ENABLED, true);

            // المواقيت
            if (config.has("prayerTimes")) {
                JSONObject times = config.getJSONObject("prayerTimes");
                for (String prayer : PRAYERS) {
                    if (times.has(prayer)) {
                        editor.putString("time_" + prayer, times.getString(prayer));
                    }
                }
            }

            // الموقع
            if (config.has("location")) {
                JSONObject loc = config.getJSONObject("location");
                if (loc.has("lat"))
                    editor.putFloat(KEY_LAT, (float) loc.getDouble("lat"));
                if (loc.has("lng"))
                    editor.putFloat(KEY_LNG, (float) loc.getDouble("lng"));
                if (loc.has("countryCode"))
                    editor.putString(KEY_COUNTRY_CODE, loc.getString("countryCode"));
                if (loc.has("country"))
                    editor.putString(KEY_COUNTRY_NAME, loc.getString("country"));
                if (loc.has("city"))
                    editor.putString(KEY_CITY, loc.getString("city"));
            }

            // المؤذن الافتراضي
            if (config.has("muadhin")) {
                editor.putString(KEY_SELECTED_MUADHIN, config.getString("muadhin"));
            }

            // الثيم + خلفية الفجر الخاصة
            if (config.has("theme")) {
                editor.putString(KEY_SELECTED_THEME, config.getString("theme"));
            }
            if (config.has("fajrSpecialBg")) {
                editor.putString(KEY_FAJR_SPECIAL_BG, config.getString("fajrSpecialBg"));
            }

            // إعدادات كل صلاة
            if (config.has("settings")) {
                JSONObject settings = config.getJSONObject("settings");
                for (String prayer : PRAYERS) {
                    if (settings.has(prayer)) {
                        JSONObject ps = settings.getJSONObject(prayer);
                        editor.putBoolean("enabled_" + prayer, ps.optBoolean("enabled", true));
                        if (ps.has("muadhin") && !ps.isNull("muadhin")) {
                            editor.putString("muadhin_" + prayer, ps.getString("muadhin"));
                        }
                        if (ps.has("alertType")) {
                            editor.putString("alertType_" + prayer, ps.getString("alertType"));
                        }
                        if (ps.has("offsetMinutes")) {
                            editor.putInt("offset_" + prayer, ps.optInt("offsetMinutes", 0));
                        }
                        if (ps.has("iqamaMinutes")) {
                            editor.putInt("iqama_" + prayer, ps.optInt("iqamaMinutes", "fajr".equals(prayer) ? 20 : 15));
                        }
                    }
                }
            }

            // خيارات عامة
            editor.putBoolean(KEY_PRE_ADHAN_ALERT, config.optBoolean("preAdhanAlert", false));
            editor.putInt(KEY_PRE_ADHAN_MINUTES, Math.max(0, config.optInt("preAdhanMinutes", 10)));
            editor.putBoolean(KEY_IQAMA_TIMER, config.optBoolean("iqamaTimer", false));
            editor.putBoolean(KEY_VIBRATION, config.optBoolean("vibration", true));

            // طريقة الحساب
            if (config.has("calcMethod")) {
                editor.putInt(KEY_CALC_METHOD, config.getInt("calcMethod"));
            }

            editor.apply();
            Log.d(TAG, "✅ Settings saved successfully");

        } catch (Exception e) {
            Log.e(TAG, "❌ Error saving settings: " + e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════
    // قراءة الإعدادات
    // ══════════════════════════════════════════════════

    public boolean isAdhanEnabled() {
        return prefs.getBoolean(KEY_ADHAN_ENABLED, false);
    }

    public double getLatitude() {
        return prefs.getFloat(KEY_LAT, 0f);
    }

    public double getLongitude() {
        return prefs.getFloat(KEY_LNG, 0f);
    }

    public String getCountryCode() {
        return prefs.getString(KEY_COUNTRY_CODE, "EG");
    }

    public int getCalcMethod() {
        return prefs.getInt(KEY_CALC_METHOD, 5); // 5 = Egyptian General Authority
    }

    public String getPrayerTime(String prayer) {
        return prefs.getString("time_" + prayer, null);
    }

    public boolean isPrayerEnabled(String prayer) {
        return prefs.getBoolean("enabled_" + prayer, true);
    }

    /** المؤذن لصلاة معينة — لو مخصصش يرجع الافتراضي */
    public String getMuadhinForPrayer(String prayer) {
        String custom = prefs.getString("muadhin_" + prayer, null);
        if (custom != null && !custom.isEmpty())
            return custom;
        return prefs.getString(KEY_SELECTED_MUADHIN, null);
    }

    public String getAlertType(String prayer) {
        return prefs.getString("alertType_" + prayer, "adhan");
    }

    public String getSelectedTheme() {
        return prefs.getString(KEY_SELECTED_THEME, "classic");
    }

    /** alias لـ getSelectedTheme */
    public String getTheme() {
        return getSelectedTheme();
    }

    public String getFajrSpecialBg() {
        return prefs.getString(KEY_FAJR_SPECIAL_BG, "none");
    }

    public boolean isPreAdhanAlertEnabled() {
        return prefs.getBoolean(KEY_PRE_ADHAN_ALERT, false);
    }

    public int getPreAdhanMinutes() {
        return Math.max(0, prefs.getInt(KEY_PRE_ADHAN_MINUTES, 10));
    }

    public int getPrayerOffsetMinutes(String prayer) {
        return prefs.getInt("offset_" + prayer, 0);
    }

    public int getPrayerIqamaMinutes(String prayer) {
        return prefs.getInt("iqama_" + prayer, "fajr".equals(prayer) ? 20 : 15);
    }

    public boolean isVibrationEnabled() {
        return prefs.getBoolean(KEY_VIBRATION, true);
    }

    public String getSelectedMuadhin() {
        return prefs.getString(KEY_SELECTED_MUADHIN, null);
    }

    /** إرجاع JSON بكل الإعدادات (للفرونت) */
    public String toJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("enabled", isAdhanEnabled());
            json.put("lat", getLatitude());
            json.put("lng", getLongitude());
            json.put("countryCode", getCountryCode());
            json.put("muadhin", getSelectedMuadhin());
            json.put("theme", getSelectedTheme());
            json.put("preAdhanAlert", isPreAdhanAlertEnabled());
            json.put("vibration", isVibrationEnabled());

            JSONObject times = new JSONObject();
            JSONObject settings = new JSONObject();
            for (String prayer : PRAYERS) {
                times.put(prayer, getPrayerTime(prayer));
                JSONObject ps = new JSONObject();
                ps.put("enabled", isPrayerEnabled(prayer));
                ps.put("muadhin", getMuadhinForPrayer(prayer));
                ps.put("alertType", getAlertType(prayer));
                settings.put(prayer, ps);
            }
            json.put("prayerTimes", times);
            json.put("settings", settings);

            return json.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}

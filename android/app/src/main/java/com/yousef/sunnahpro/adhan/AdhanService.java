package com.yousef.sunnahpro.adhan;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.yousef.sunnahpro.MainActivity;
import com.yousef.sunnahpro.R;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * AdhanService — خدمة تشغيل الأذان (Foreground Service)
 * ─────────────────────────────────────────────────────────
 * بتشغل صوت الأذان حتى لو الشاشة مقفولة.
 * بتعرض إشعار بأزرار (إيقاف / كتم).
 * بتصحي الشاشة وتعرض شاشة الأذان.
 */
public class AdhanService extends Service {

    private static final String TAG = "AdhanService";
    private static final String CHANNEL_ID = "adhan_channel";
    private static final int NOTIFICATION_ID = 5001;

    private MediaPlayer mediaPlayer;
    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;

    private static final Map<String, String> PRAYER_NAMES = new HashMap<>();

    static {
        PRAYER_NAMES.put("fajr", "الفجر");
        PRAYER_NAMES.put("dhuhr", "الظهر");
        PRAYER_NAMES.put("asr", "العصر");
        PRAYER_NAMES.put("maghrib", "المغرب");
        PRAYER_NAMES.put("isha", "العشاء");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String action = intent.getAction();

        // ── إيقاف الأذان ──
        if ("STOP_ADHAN".equals(action)) {
            Log.d(TAG, "⏹️ Stopping Adhan");
            stopAdhan();
            return START_NOT_STICKY;
        }

        // ── كتم الأذان ──
        if ("MUTE_ADHAN".equals(action)) {
            boolean isMuted = intent.getBooleanExtra("isMuted", true);
            if (mediaPlayer != null) {
                if (isMuted) {
                    mediaPlayer.setVolume(0f, 0f);
                } else {
                    mediaPlayer.setVolume(1f, 1f);
                }
            }
            return START_NOT_STICKY;
        }

        String prayer = intent.getStringExtra("prayer");
        String alertType = intent.getStringExtra("alertType");

        if (prayer == null)
            prayer = "unknown";
        if (alertType == null)
            alertType = "adhan";

        String prayerName = PRAYER_NAMES.getOrDefault(prayer, prayer);
        Log.d(TAG, "🕌 Starting Adhan for: " + prayerName + " [" + alertType + "]");

        // ── صحي الموبايل ──
        acquireWakeLock();

        // ── عرض الإشعار (مطلوب للـ Foreground Service) ──
        // في أندرويد 10+، الإشعار المرفق بـ setFullScreenIntent هو الطريقة الوحيدة لفتح
        // الشاشة
        Notification notification = buildNotification(prayer, prayerName);
        startForeground(NOTIFICATION_ID, notification);

        // ── لو تنبيه فقط (مش أذان كامل) ──
        if ("notification".equals(alertType)) {
            // هنعمل فقط اهتزاز + إشعار بدون صوت أذان
            vibrateIfEnabled();
            // بعد 5 ثواني أوقف الخدمة
            new android.os.Handler(getMainLooper()).postDelayed(this::stopAdhan, 5000);
            return START_NOT_STICKY;
        }

        // ── تشغيل صوت الأذان ──
        playAdhanAudio(prayer);

        // ── اهتزاز ──
        vibrateIfEnabled();

        return START_NOT_STICKY;
    }

    // ══════════════════════════════════════════════════
    // تشغيل صوت الأذان
    // ══════════════════════════════════════════════════
    private void playAdhanAudio(String prayer) {
        try {
            // إيقاف أي صوت قديم
            if (mediaPlayer != null) {
                mediaPlayer.release();
                mediaPlayer = null;
            }

            AdhanPreferences prefs = new AdhanPreferences(this);
            String muadhinId = prefs.getMuadhinForPrayer(prayer);

            mediaPlayer = new MediaPlayer();

            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM) // ده بيخلي الصوت يشتغل حتى في الصامت
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            mediaPlayer.setAudioAttributes(attrs);

            // طلب أولوية صوت حصرية مؤقتة لكتم/إيقاف أي صوت أو أذان آخر شغال
            requestExclusiveAudioFocus(attrs);

            // محاولة تشغيل الملف الصوتي
            boolean audioLoaded = false;

            // أولاً: جرب من الملفات المحلية
            if (muadhinId != null) {
                File localFile = new File(getFilesDir(),
                        "local_files/audio/azan/" + muadhinId + ".mp3");
                if (localFile.exists()) {
                    mediaPlayer.setDataSource(localFile.getAbsolutePath());
                    audioLoaded = true;
                    Log.d(TAG, "🎵 Playing from local: " + localFile.getName());
                }
            }

            // ثانياً: جرب من assets
            if (!audioLoaded && muadhinId != null) {
                try {
                    AssetFileDescriptor afd = getAssets().open(
                            "assets/audio/azan/" + muadhinId + ".mp3") != null
                                    ? getAssets().openFd("assets/audio/azan/" + muadhinId + ".mp3")
                                    : null;
                    if (afd != null) {
                        mediaPlayer.setDataSource(afd.getFileDescriptor(),
                                afd.getStartOffset(), afd.getLength());
                        afd.close();
                        audioLoaded = true;
                        Log.d(TAG, "🎵 Playing from assets: " + muadhinId);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Asset not found: " + muadhinId);
                }
            }

            // ثالثاً: ستريم من الإنترنت (Fallback)
            if (!audioLoaded && muadhinId != null) {
                try {
                    String url = "https://archive.org/download/Athan_Mawsoa_mp3/" + muadhinId + ".mp3";
                    mediaPlayer.setDataSource(url);
                    audioLoaded = true;
                    Log.d(TAG, "🎵 Streaming from internet: " + url);
                } catch (Exception e) {
                    Log.w(TAG, "❌ Could not stream from internet: " + e.getMessage());
                }
            }

            // رابعاً: النغمة الافتراضية للجهاز
            if (!audioLoaded) {
                try {
                    android.net.Uri defaultAlarmUri = android.media.RingtoneManager
                            .getDefaultUri(android.media.RingtoneManager.TYPE_ALARM);
                    mediaPlayer.setDataSource(this, defaultAlarmUri);
                    audioLoaded = true;
                    Log.d(TAG, "🎵 Playing system default alarm");
                } catch (Exception e) {
                    Log.e(TAG, "❌ No system default alarm found");
                }
            }

            if (audioLoaded) {
                // رفع الصوت للأقصى
                try {
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    if (am != null) {
                        int maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                        am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "⚠️ Could not change stream volume: " + e.getMessage());
                }

                mediaPlayer.setOnPreparedListener(mp -> mp.start());
                mediaPlayer.setOnCompletionListener(mp -> stopAdhan());
                mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                    Log.e(TAG, "MediaPlayer error: " + what);
                    stopAdhan();
                    return true;
                });
                mediaPlayer.prepareAsync();
            } else {
                Log.e(TAG, "❌ Could not load any audio file");
                // نوقف الخدمة بعد وقت قصير
                new android.os.Handler(getMainLooper()).postDelayed(this::stopAdhan, 3000);
            }

        } catch (Exception e) {
            Log.e(TAG, "❌ Error playing adhan: " + e.getMessage());
            stopAdhan();
        }
    }

    private Notification buildNotification(String prayer, String prayerName) {
        // زر إيقاف
        Intent stopIntent = new Intent(this, AdhanService.class);
        stopIntent.setAction("STOP_ADHAN");
        PendingIntent stopPi = PendingIntent.getService(this, 9999, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // فتح التطبيق
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 8888, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // ── تصريح الشاشة الكاملة (لفتح شاشة الأذان حتى والجهاز مغلق) ──
        Intent fullScreenIntent = new Intent(this, AdhanActivity.class);
        fullScreenIntent.putExtra("prayer", prayer);
        fullScreenIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent fullScreenPi = PendingIntent.getActivity(this, 1234, fullScreenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("🕌 حان وقت صلاة " + prayerName)
                .setContentText("اضغط لإيقاف الأذان")
                .setContentIntent(openPi)
                .setFullScreenIntent(fullScreenPi, true)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setAutoCancel(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_pause, "إيقاف", stopPi)
                .build();
    }

    // ══════════════════════════════════════════════════
    // اهتزاز
    // ══════════════════════════════════════════════════
    private void vibrateIfEnabled() {
        AdhanPreferences prefs = new AdhanPreferences(this);
        if (!prefs.isVibrationEnabled())
            return;

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    vm.getDefaultVibrator().vibrate(
                            VibrationEffect.createWaveform(new long[] { 0, 500, 300, 500, 300, 500 }, -1));
                }
            } else {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createWaveform(
                                new long[] { 0, 500, 300, 500, 300, 500 }, -1));
                    } else {
                        v.vibrate(new long[] { 0, 500, 300, 500, 300, 500 }, -1);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Vibration error: " + e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════
    // Wake Lock — صحي الموبايل
    // ══════════════════════════════════════════════════
    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                // إضاءة الشاشة + التشغيل فوق القفل
                @SuppressWarnings("deprecation")
                int flags = PowerManager.SCREEN_BRIGHT_WAKE_LOCK |
                        PowerManager.ACQUIRE_CAUSES_WAKEUP |
                        PowerManager.ON_AFTER_RELEASE;

                wakeLock = pm.newWakeLock(flags, "SunnahPro:AdhanWakeLock");
                wakeLock.acquire(5 * 60 * 1000L); // 5 دقائق كحد أقصى أو حتى يتم إيقاف الأذان
            }
        } catch (Exception e) {
            Log.w(TAG, "WakeLock error: " + e.getMessage());
        }
    }

    private void requestExclusiveAudioFocus(AudioAttributes attrs) {
        try {
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audioManager == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(focusChange -> {
                            if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                                stopAdhan();
                            }
                        })
                        .build();
                audioManager.requestAudioFocus(audioFocusRequest);
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_ALARM,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE);
            }
        } catch (Exception e) {
            Log.w(TAG, "AudioFocus request warning: " + e.getMessage());
        }
    }

    private void abandonExclusiveAudioFocus() {
        try {
            if (audioManager == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
                audioFocusRequest = null;
            } else {
                audioManager.abandonAudioFocus(null);
            }
        } catch (Exception e) {
            Log.w(TAG, "AudioFocus abandon warning: " + e.getMessage());
        }
    }

    // ══════════════════════════════════════════════════
    // إيقاف الأذان ──
    // ══════════════════════════════════════════════════
    private void stopAdhan() {
        abandonExclusiveAudioFocus();
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying())
                    mediaPlayer.stop();
                mediaPlayer.release();
            } catch (Exception e) {
                Log.w(TAG, "MediaPlayer release error");
            }
            mediaPlayer = null;
        }

        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception e) {
                Log.w(TAG, "WakeLock release error");
            }
        }

        // ── أبلغ شاشة الأذان إنها تقفل نفسها ──
        try {
            Intent closeIntent = new Intent("com.yousef.sunnahpro.CLOSE_ADHAN_SCREEN");
            closeIntent.setPackage(getPackageName());
            sendBroadcast(closeIntent);
            Log.d(TAG, "📤 Sent CLOSE_ADHAN_SCREEN broadcast");
        } catch (Exception e) {
            Log.w(TAG, "Failed to send close broadcast: " + e.getMessage());
        }

        stopForeground(true);
        stopSelf();
    }

    // ══════════════════════════════════════════════════
    // إنشاء قناة الإشعارات
    // ══════════════════════════════════════════════════
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "الأذان",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("إشعارات الأذان ومواقيت الصلاة");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            channel.setBypassDnd(true); // يتجاوز وضع عدم الإزعاج
            channel.enableVibration(true);

            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null)
                nm.createNotificationChannel(channel);
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopAdhan();
        super.onDestroy();
    }
}

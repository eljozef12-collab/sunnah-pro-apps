package com.yousef.sunnahpro.media;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;
import android.webkit.WebView;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import com.yousef.sunnahpro.MainActivity;
import com.yousef.sunnahpro.R;

import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native Foreground Media Service bridging WebView HTML5/HLS audio to Android's
 * MediaSessionCompat, lock screen, and notification shade controls (API 24–36).
 */
public class MediaPlaybackService extends Service {

    private static final String TAG = "MediaPlaybackService";
    private static final String CHANNEL_ID = "media_playback_channel";
    private static final int NOTIFICATION_ID = 6001;
    private static final String APP_ASSETS_PREFIX = "https://appassets.androidplatform.net/assets/";

    public static final String ACTION_UPDATE = "com.yousef.sunnahpro.media.UPDATE";
    public static final String ACTION_PLAY = "com.yousef.sunnahpro.media.PLAY";
    public static final String ACTION_PAUSE = "com.yousef.sunnahpro.media.PAUSE";
    public static final String ACTION_TOGGLE = "com.yousef.sunnahpro.media.TOGGLE";
    public static final String ACTION_NEXT = "com.yousef.sunnahpro.media.NEXT";
    public static final String ACTION_PREV = "com.yousef.sunnahpro.media.PREV";
    public static final String ACTION_STOP = "com.yousef.sunnahpro.media.STOP";

    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUBTITLE = "subtitle";
    public static final String EXTRA_ALBUM = "album";
    public static final String EXTRA_COVER_URL = "coverUrl";
    public static final String EXTRA_IS_PLAYING = "isPlaying";
    public static final String EXTRA_IS_LIVE = "isLive";
    public static final String EXTRA_HAS_QUEUE = "hasQueue";
    public static final String EXTRA_POSITION_MS = "positionMs";
    public static final String EXTRA_DURATION_MS = "durationMs";

    private static WeakReference<WebView> sWebViewRef = new WeakReference<>(null);

    public static void setWebView(@Nullable WebView webView) {
        sWebViewRef = new WeakReference<>(webView);
    }

    public static void clearWebView(@Nullable WebView webView) {
        WebView current = sWebViewRef.get();
        if (webView == null || current == webView) {
            sWebViewRef.clear();
        }
    }

    public static void stop(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, MediaPlaybackService.class);
            intent.setAction(ACTION_STOP);
            context.stopService(intent);
        } catch (Exception e) {
            Log.w(TAG, "stop failed: " + e.getMessage());
        }
    }

    private MediaSessionCompat mediaSession;
    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus = false;
    private boolean resumeOnFocusGain = false;
    private boolean noisyReceiverRegistered = false;
    private boolean foregroundStarted = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService artworkExecutor = Executors.newSingleThreadExecutor();

    private String currentTitle = "Sunnah Pro";
    private String currentSubtitle = "Sunnah Pro";
    private String currentAlbum = "Sunnah Pro";
    private String currentCoverUrl = "";
    private boolean currentIsPlaying = false;
    private boolean currentIsLive = false;
    private boolean currentHasQueue = false;
    private long currentPositionMs = 0L;
    private long currentDurationMs = 0L;

    private Bitmap defaultArtwork;
    private Bitmap currentArtwork;
    private String loadedArtworkUrl = "";

    private final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnFocusGain = false;
                hasAudioFocus = false;
                if (currentIsPlaying) {
                    currentIsPlaying = false;
                    releaseWakeLock();
                    updateSessionAndNotification();
                    dispatchJsAction("pause", null);
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (currentIsPlaying) {
                    resumeOnFocusGain = true;
                    currentIsPlaying = false;
                    releaseWakeLock();
                    updateSessionAndNotification();
                    dispatchJsAction("pause", null);
                }
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                hasAudioFocus = true;
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false;
                    currentIsPlaying = true;
                    acquireWakeLock();
                    updateSessionAndNotification();
                    dispatchJsAction("play", null);
                }
                break;
            default:
                break;
        }
    };

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()) && currentIsPlaying) {
                Log.d(TAG, "Headphones disconnected — pausing playback");
                resumeOnFocusGain = false;
                currentIsPlaying = false;
                releaseWakeLock();
                updateSessionAndNotification();
                dispatchJsAction("pause", null);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createNotificationChannel();
        defaultArtwork = decodeDefaultArtwork();
        currentArtwork = defaultArtwork;

        mediaSession = new MediaSessionCompat(this, "SunnahProMediaSession");
        mediaSession.setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        );
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                handleTransportAction(ACTION_PLAY);
            }

            @Override
            public void onPause() {
                handleTransportAction(ACTION_PAUSE);
            }

            @Override
            public void onSkipToNext() {
                handleTransportAction(ACTION_NEXT);
            }

            @Override
            public void onSkipToPrevious() {
                handleTransportAction(ACTION_PREV);
            }

            @Override
            public void onStop() {
                handleTransportAction(ACTION_STOP);
            }

            @Override
            public void onSeekTo(long pos) {
                if (currentIsLive || currentDurationMs <= 0L) return;
                long clamped = Math.max(0L, Math.min(pos, currentDurationMs));
                currentPositionMs = clamped;
                updateSessionAndNotification();
                dispatchJsAction("seek", clamped / 1000.0);
            }
        });
        mediaSession.setActive(true);

        IntentFilter noisyFilter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        try {
            ContextCompat.registerReceiver(this, noisyReceiver, noisyFilter, ContextCompat.RECEIVER_NOT_EXPORTED);
            noisyReceiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Failed registering noisy receiver: " + e.getMessage());
        }
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }

        String action = intent.getAction();
        if (action == null || ACTION_UPDATE.equals(action)) {
            applyUpdateIntent(intent);
            return START_NOT_STICKY;
        }

        handleTransportAction(action);
        return START_NOT_STICKY;
    }

    private void applyUpdateIntent(Intent intent) {
        String title = intent.getStringExtra(EXTRA_TITLE);
        String subtitle = intent.getStringExtra(EXTRA_SUBTITLE);
        String album = intent.getStringExtra(EXTRA_ALBUM);
        String coverUrl = intent.getStringExtra(EXTRA_COVER_URL);

        currentTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Sunnah Pro";
        currentSubtitle = (subtitle != null && !subtitle.trim().isEmpty()) ? subtitle.trim() : "Sunnah Pro";
        currentAlbum = (album != null && !album.trim().isEmpty()) ? album.trim() : "Sunnah Pro";
        currentCoverUrl = coverUrl != null ? coverUrl.trim() : "";
        currentIsPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, false);
        currentIsLive = intent.getBooleanExtra(EXTRA_IS_LIVE, false);
        currentHasQueue = intent.getBooleanExtra(EXTRA_HAS_QUEUE, false);
        currentPositionMs = Math.max(0L, intent.getLongExtra(EXTRA_POSITION_MS, 0L));
        currentDurationMs = Math.max(0L, intent.getLongExtra(EXTRA_DURATION_MS, 0L));

        if (currentIsPlaying) {
            resumeOnFocusGain = false;
            requestAudioFocus();
            acquireWakeLock();
        } else {
            releaseWakeLock();
        }

        maybeLoadArtwork(currentCoverUrl);
        updateSessionAndNotification();
    }

    private void handleTransportAction(String action) {
        switch (action) {
            case ACTION_PLAY:
                resumeOnFocusGain = false;
                currentIsPlaying = true;
                requestAudioFocus();
                acquireWakeLock();
                updateSessionAndNotification();
                dispatchJsAction("play", null);
                break;
            case ACTION_PAUSE:
                resumeOnFocusGain = false;
                currentIsPlaying = false;
                releaseWakeLock();
                updateSessionAndNotification();
                dispatchJsAction("pause", null);
                break;
            case ACTION_TOGGLE:
                if (currentIsPlaying) {
                    handleTransportAction(ACTION_PAUSE);
                } else {
                    handleTransportAction(ACTION_PLAY);
                }
                break;
            case ACTION_NEXT:
                dispatchJsAction("next", null);
                break;
            case ACTION_PREV:
                dispatchJsAction("prev", null);
                break;
            case ACTION_STOP:
                resumeOnFocusGain = false;
                currentIsPlaying = false;
                dispatchJsAction("stop", null);
                stopAndRemoveNotification();
                break;
            default:
                break;
        }
    }

    private void updateSessionAndNotification() {
        if (mediaSession == null) return;

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_STOP;
        if (currentHasQueue) {
            actions |= PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS;
        }
        if (!currentIsLive && currentDurationMs > 0L) {
            actions |= PlaybackStateCompat.ACTION_SEEK_TO;
        }

        int state = currentIsPlaying ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED;
        long pos = currentIsLive ? PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN : currentPositionMs;
        float speed = currentIsPlaying ? 1.0f : 0.0f;

        mediaSession.setPlaybackState(
                new PlaybackStateCompat.Builder()
                        .setActions(actions)
                        .setState(state, pos, speed)
                        .build()
        );

        MediaMetadataCompat.Builder meta = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentSubtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, currentAlbum)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentIsLive ? -1L : currentDurationMs);

        if (currentArtwork != null && !currentArtwork.isRecycled()) {
            meta.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, currentArtwork);
            meta.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, currentArtwork);
        }
        mediaSession.setMetadata(meta.build());

        Notification notification = buildNotification();
        if (!foregroundStarted || currentIsPlaying) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    );
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
                foregroundStarted = true;
            } catch (Exception e) {
                Log.e(TAG, "startForeground failed: " + e.getMessage());
                notifyManager(notification);
            }
        } else {
            notifyManager(notification);
        }
    }

    private Notification buildNotification() {
        Intent contentIntent = new Intent(this, MainActivity.class);
        contentIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setLargeIcon(currentArtwork)
                .setContentTitle(currentTitle)
                .setContentText(currentSubtitle)
                .setSubText(currentIsLive ? "بث مباشر" : currentAlbum)
                .setContentIntent(contentPi)
                .setDeleteIntent(servicePendingIntent(ACTION_STOP, 19))
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setShowWhen(false)
                .setOngoing(currentIsPlaying)
                .setOnlyAlertOnce(true)
                .setSilent(true);

        MediaStyle mediaStyle = new MediaStyle()
                .setMediaSession(mediaSession.getSessionToken())
                .setShowCancelButton(true)
                .setCancelButtonIntent(servicePendingIntent(ACTION_STOP, 20));

        if (currentHasQueue) {
            builder.addAction(
                    android.R.drawable.ic_media_previous,
                    "السابق",
                    servicePendingIntent(ACTION_PREV, 11)
            );
            builder.addAction(
                    currentIsPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    currentIsPlaying ? "إيقاف مؤقت" : "تشغيل",
                    servicePendingIntent(ACTION_TOGGLE, 12)
            );
            builder.addAction(
                    android.R.drawable.ic_media_next,
                    "التالي",
                    servicePendingIntent(ACTION_NEXT, 13)
            );
            builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "إغلاق",
                    servicePendingIntent(ACTION_STOP, 14)
            );
            mediaStyle.setShowActionsInCompactView(0, 1, 2);
        } else {
            builder.addAction(
                    currentIsPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    currentIsPlaying ? "إيقاف مؤقت" : "تشغيل",
                    servicePendingIntent(ACTION_TOGGLE, 12)
            );
            builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "إغلاق",
                    servicePendingIntent(ACTION_STOP, 14)
            );
            mediaStyle.setShowActionsInCompactView(0, 1);
        }

        builder.setStyle(mediaStyle);
        return builder.build();
    }

    private PendingIntent servicePendingIntent(String action, int requestCode) {
        Intent intent = new Intent(this, MediaPlaybackService.class);
        intent.setAction(action);
        return PendingIntent.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    private void notifyManager(Notification notification) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIFICATION_ID, notification);
            } catch (Exception e) {
                Log.w(TAG, "notify failed: " + e.getMessage());
            }
        }
    }

    private void maybeLoadArtwork(String url) {
        if (url == null || url.isEmpty()) {
            loadedArtworkUrl = "";
            currentArtwork = defaultArtwork;
            return;
        }
        if (url.equals(loadedArtworkUrl) && currentArtwork != null) {
            return;
        }
        loadedArtworkUrl = url;
        currentArtwork = defaultArtwork;

        final String requestedUrl = url;
        artworkExecutor.execute(() -> {
            Bitmap loaded = loadBitmapFromSource(requestedUrl);
            if (loaded != null) {
                mainHandler.post(() -> {
                    if (requestedUrl.equals(loadedArtworkUrl) && mediaSession != null) {
                        currentArtwork = loaded;
                        updateSessionAndNotification();
                    }
                });
            }
        });
    }

    @Nullable
    private Bitmap loadBitmapFromSource(String urlStr) {
        try {
            if (urlStr.startsWith(APP_ASSETS_PREFIX)) {
                String relative = urlStr.substring(APP_ASSETS_PREFIX.length());
                int q = relative.indexOf('?');
                if (q >= 0) relative = relative.substring(0, q);

                File hotFile = new File(new File(getFilesDir(), "www_updates"), relative);
                if (hotFile.exists() && hotFile.isFile()) {
                    return decodeScaledBitmap(BitmapFactory.decodeFile(hotFile.getAbsolutePath()));
                }
                try (InputStream is = getAssets().open(relative)) {
                    return decodeScaledBitmap(BitmapFactory.decodeStream(is));
                }
            }
            if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
                return null;
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setDoInput(true);
            conn.connect();
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                try (InputStream is = conn.getInputStream()) {
                    return decodeScaledBitmap(BitmapFactory.decodeStream(is));
                }
            }
            conn.disconnect();
        } catch (Exception e) {
            Log.d(TAG, "Artwork load skipped: " + e.getMessage());
        }
        return null;
    }

    @Nullable
    private Bitmap decodeDefaultArtwork() {
        try {
            Bitmap bmp = BitmapFactory.decodeResource(getResources(), R.drawable.playstore);
            if (bmp != null) return decodeScaledBitmap(bmp);
            return BitmapFactory.decodeResource(getResources(), R.mipmap.ic_launcher);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private Bitmap decodeScaledBitmap(@Nullable Bitmap src) {
        if (src == null) return null;
        final int maxSize = 512;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxSize && h <= maxSize) return src;
        float scale = Math.min((float) maxSize / w, (float) maxSize / h);
        return Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
    }

    private void dispatchJsAction(String action, @Nullable Double positionSec) {
        mainHandler.post(() -> {
            WebView wv = sWebViewRef.get();
            if (wv == null) return;
            String js = positionSec != null
                    ? "if(typeof window.onAndroidMediaAction==='function'){window.onAndroidMediaAction('" + action + "'," + positionSec + ");}"
                    : "if(typeof window.onAndroidMediaAction==='function'){window.onAndroidMediaAction('" + action + "');}";
            try {
                wv.evaluateJavascript(js, null);
            } catch (Exception e) {
                Log.w(TAG, "dispatchJsAction failed: " + e.getMessage());
            }
        });
    }

    private void requestAudioFocus() {
        if (audioManager == null || hasAudioFocus) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(focusListener, mainHandler)
                        .build();
                int res = audioManager.requestAudioFocus(audioFocusRequest);
                hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            } else {
                int res = audioManager.requestAudioFocus(
                        focusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN
                );
                hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            }
        } catch (Exception e) {
            Log.w(TAG, "requestAudioFocus failed: " + e.getMessage());
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Exception ignored) {
        }
        hasAudioFocus = false;
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SunnahPro:MediaPlaybackLock");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                // Safety timeout: 6 hours max continuous playback per acquire
                wakeLock.acquire(6L * 60L * 60L * 1000L);
            }
        } catch (Exception e) {
            Log.w(TAG, "acquireWakeLock failed: " + e.getMessage());
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void stopAndRemoveNotification() {
        releaseWakeLock();
        abandonAudioFocus();
        if (foregroundStarted) {
            try {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            } catch (Exception ignored) {
            }
            foregroundStarted = false;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIFICATION_ID);
        }
        stopSelf();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "تشغيل الصوتيات",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("أزرار التحكم في القرآن والإذاعة والبودكاست على شاشة القفل");
            channel.setShowBadge(false);
            channel.enableVibration(false);
            channel.setSound(null, null);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        stopAndRemoveNotification();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        releaseWakeLock();
        abandonAudioFocus();
        if (noisyReceiverRegistered) {
            try {
                unregisterReceiver(noisyReceiver);
            } catch (Exception ignored) {
            }
            noisyReceiverRegistered = false;
        }
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        artworkExecutor.shutdownNow();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

package com.yousef.sunnahpro;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;

/**
 * 🧭 CompassHelper — حساس البوصلة الأصلي
 * يقرأ بيانات المغناطيسية والتسارع ويحسب الاتجاه الحقيقي
 * ويبعتها للـ WebView كل ~50ms
 */
public class CompassHelper implements SensorEventListener {

    private static final String TAG = "CompassHelper";

    private final SensorManager sensorManager;
    private final Sensor accelerometer;
    private final Sensor magnetometer;
    private final WebView webView;
    private final Handler handler;

    private float[] gravity = null;
    private float[] geomagnetic = null;
    private float currentHeading = 0f;
    private boolean isRunning = false;

    // Low-pass filter alpha
    private static final float ALPHA = 0.15f;

    // Throttle: لا نبعت أكتر من 20 مرة في الثانية
    private long lastUpdateTime = 0;
    private static final long UPDATE_INTERVAL_MS = 50;

    public CompassHelper(Context context, WebView webView) {
        this.webView = webView;
        this.handler = new Handler(Looper.getMainLooper());
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);

        if (sensorManager != null) {
            this.accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            this.magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        } else {
            this.accelerometer = null;
            this.magnetometer = null;
        }
    }

    /**
     * بدء قراءة البوصلة
     */
    public boolean start() {
        if (isRunning)
            return true;

        if (sensorManager == null || accelerometer == null || magnetometer == null) {
            Log.e(TAG, "❌ Compass sensors not available");
            return false;
        }

        sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI);
        sensorManager.registerListener(this, magnetometer, SensorManager.SENSOR_DELAY_UI);
        isRunning = true;
        Log.d(TAG, "✅ Compass started");
        return true;
    }

    /**
     * إيقاف القراءة
     */
    public void stop() {
        if (!isRunning)
            return;

        sensorManager.unregisterListener(this);
        isRunning = false;
        Log.d(TAG, "🛑 Compass stopped");
    }

    /**
     * هل البوصلة شغالة؟
     */
    public boolean isRunning() {
        return isRunning;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            gravity = lowPass(event.values.clone(), gravity);
        } else if (event.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            geomagnetic = lowPass(event.values.clone(), geomagnetic);
        }

        if (gravity == null || geomagnetic == null)
            return;

        // Throttle
        long now = System.currentTimeMillis();
        if (now - lastUpdateTime < UPDATE_INTERVAL_MS)
            return;
        lastUpdateTime = now;

        float[] R = new float[9];
        float[] I = new float[9];

        boolean success = SensorManager.getRotationMatrix(R, I, gravity, geomagnetic);
        if (!success)
            return;

        float[] orientation = new float[3];
        SensorManager.getOrientation(R, orientation);

        // azimuth: الزاوية من الشمال المغناطيسي (بالراديان)
        float azimuthRad = orientation[0];
        float azimuthDeg = (float) Math.toDegrees(azimuthRad);
        azimuthDeg = (azimuthDeg + 360) % 360;

        // Smooth heading
        currentHeading = smoothAngle(currentHeading, azimuthDeg, ALPHA);

        // إرسال القيمة للـ WebView
        final float heading = currentHeading;
        handler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "if(window.updateCompassHeading) window.updateCompassHeading(" + heading + ");",
                        null);
            }
        });
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        if (sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            String accuracyStr;
            switch (accuracy) {
                case SensorManager.SENSOR_STATUS_ACCURACY_HIGH:
                    accuracyStr = "high";
                    break;
                case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM:
                    accuracyStr = "medium";
                    break;
                case SensorManager.SENSOR_STATUS_ACCURACY_LOW:
                    accuracyStr = "low";
                    break;
                default:
                    accuracyStr = "unreliable";
                    break;
            }

            handler.post(() -> {
                if (webView != null) {
                    webView.evaluateJavascript(
                            "if(window.onCompassAccuracy) window.onCompassAccuracy('" + accuracyStr + "');",
                            null);
                }
            });
        }
    }

    /**
     * Low-pass filter — تنعيم بيانات الحساس
     */
    private float[] lowPass(float[] input, float[] output) {
        if (output == null)
            return input;
        for (int i = 0; i < input.length; i++) {
            output[i] = output[i] + ALPHA * (input[i] - output[i]);
        }
        return output;
    }

    /**
     * Smooth angle — تنعيم الزاوية مع مراعاة القفزة عند 0/360
     */
    private float smoothAngle(float current, float target, float alpha) {
        float diff = target - current;
        // التعامل مع القفزة عند 0/360
        if (diff > 180)
            diff -= 360;
        if (diff < -180)
            diff += 360;
        float result = current + alpha * diff;
        return (result + 360) % 360;
    }
}

package com.yousef.sunnahpro;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;

public class UpdateWorker extends Worker {
    public UpdateWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        OkHttpClient client = new OkHttpClient();
        String radarUrl = "https://raw.githubusercontent.com/gtgtgtcd/sunnah_app/main/update/mopile.txt";
        String baseUrl = "https://raw.githubusercontent.com/gtgtgtcd/sunnah_app/main/latest/";

        try {
            // 1. فحص النسخة
            Request request = new Request.Builder().url(radarUrl).build();
            Response response = client.newCall(request).execute();
            if (!response.isSuccessful()) return Result.retry();

            JSONObject data = new JSONObject(response.body().string());
            String latestVersion = data.getString("latest_version");

            SharedPreferences prefs = getApplicationContext().getSharedPreferences("SunnahPrefs", Context.MODE_PRIVATE);
            String currentVersion = prefs.getString("app_version", "1.0.0");

            // 2. لو فيه جديد، "اشفط" الملفات
            if (!latestVersion.equals(currentVersion)) {
                org.json.JSONArray files = data.getJSONArray("files_to_sync");
                File updateDir = new File(getApplicationContext().getFilesDir(), "hot_update");

                for (int i = 0; i < files.length(); i++) {
                    String fileName = files.getString(i);
                    downloadAndSave(client, baseUrl + fileName, new File(updateDir, fileName));
                }

                // 3. سجل النسخة الجديدة في "الذاكرة الصلبة"
                prefs.edit().putString("app_version", latestVersion).apply();
                return Result.success();
            }
        } catch (Exception e) {
            return Result.retry(); // لو النت قطع، حاول تاني لوحدك يا بطل
        }
        return Result.success();
    }

    private void downloadAndSave(OkHttpClient client, String url, File targetFile) throws Exception {
        Request request = new Request.Builder().url(url).build();
        Response response = client.newCall(request).execute();
        if (response.isSuccessful()) {
            if (targetFile.getParentFile() != null) targetFile.getParentFile().mkdirs();
            FileOutputStream fos = new FileOutputStream(targetFile);
            fos.write(response.body().bytes());
            fos.close();
        }
    }
}

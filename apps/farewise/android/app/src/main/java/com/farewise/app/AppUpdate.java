package com.farewise.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Tells you when a newer Farewise is on the download link, the same way DriveTube does. Android does not let an app
 * from outside the Play Store update itself, so a tap opens the download and you confirm Install.
 */
final class AppUpdate {
    static final String APK_URL = "https://github.com/KSVasanth104/KSVasanth104/releases/download/farewise-latest/Farewise.apk";
    private static final long CHECK_EVERY = 12 * 3600_000L;
    private static final String CHANNEL = "app_update";

    private AppUpdate() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("update", Context.MODE_PRIVATE);
    }

    static boolean due(Context c) {
        return Math.abs(System.currentTimeMillis() - prefs(c).getLong("checked", 0)) >= CHECK_EVERY;
    }

    static boolean newer(Context c) {
        return prefs(c).getInt("latest", 0) > BuildConfig.VERSION_CODE;
    }

    /** True if the permission question was already shown once; remembers that it has been now. */
    static boolean askedToNotify(Context c) {
        boolean asked = prefs(c).getBoolean("asked", false);
        prefs(c).edit().putBoolean("asked", true).apply();
        return asked;
    }

    /** Checks twice a day in the background, when there is a connection. */
    static void schedule(Context c) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(1) != null) return;
        jobs.schedule(new JobInfo.Builder(1, new ComponentName(c, UpdateJob.class))
                .setPeriodic(CHECK_EVERY).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
    }

    /** Blocking. Returns false if the download page could not be read. Notifies once for each new build. */
    static boolean check(Context c) {
        int latest;
        try {
            Matcher m = Pattern.compile("versionCode (\\d+)").matcher(new JSONObject(read(BuildConfig.RELEASE_API)).optString("body"));
            if (!m.find()) return false;
            latest = Integer.parseInt(m.group(1));
        } catch (Exception e) {
            Log.w("AppUpdate", "check failed", e);
            return false;
        }
        SharedPreferences p = prefs(c);
        p.edit().putLong("checked", System.currentTimeMillis()).putInt("latest", latest).apply();
        if (latest > BuildConfig.VERSION_CODE && p.getInt("notified", 0) != latest) {
            p.edit().putInt("notified", latest).apply();
            tell(c);
        }
        return true;
    }

    private static String read(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(15000);
        h.setRequestProperty("User-Agent", "Farewise");
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            return out.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    private static void tell(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent tap = PendingIntent.getActivity(c, 9, new Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = "Tap to download, then open it and tap Install. Your settings and TomTom key stay.";
        nm.notify(88, new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_update).setColor(c.getColor(R.color.green))
                .setContentTitle("Farewise update available").setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(tap).setAutoCancel(true).build());
    }
}

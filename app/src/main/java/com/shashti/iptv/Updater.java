package com.shashti.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the app's own GitHub releases once a day for a newer build, downloads it in the
 * background and offers one tap to install. Nothing is ever installed silently.
 */
public final class Updater {
    private static final String API = "https://api.github.com/repos/mohamedgipril1792022-code/iptv-tv/releases";
    private static final long EVERY = 30L * 60 * 1000L;   // look again at most this often

    private Updater() { }

    public static void check(final Activity act) {
        final SharedPreferences p = act.getSharedPreferences("iptv", Activity.MODE_PRIVATE);
        if (System.currentTimeMillis() - p.getLong("upd_at", 0) < EVERY) return;
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String json = null;
            try { json = get(API); } catch (Exception ignored) { }
            if (json == null || json.isEmpty()) return;
            p.edit().putLong("upd_at", System.currentTimeMillis()).apply();
            final String apk = firstApk(json);
            final int remote = codeFrom(json);
            if (apk == null || remote <= 0 || remote <= myCode(act)) return;
            ui.post(() -> ask(act, apk, remote));
        }).start();
    }

    /** the manual "check for update" entry: ignores the timer */
    public static void checkNow(final Activity act) {
        final SharedPreferences p = act.getSharedPreferences("iptv", Activity.MODE_PRIVATE);
        p.edit().putLong("upd_at", 0).apply();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String json = null;
            try { json = get(API); } catch (Exception ignored) { }
            if (json == null || json.isEmpty()) {
                ui.post(() -> android.widget.Toast.makeText(act, "مش قادر يوصل لجيت هَب", android.widget.Toast.LENGTH_SHORT).show());
                return;
            }
            p.edit().putLong("upd_at", System.currentTimeMillis()).apply();
            final String apk = firstApk(json);
            final int remote = codeFrom(json);
            final int mine = myCode(act);
            ui.post(() -> {
                if (apk == null || remote <= 0) return;
                if (remote <= mine) {
                    android.widget.Toast.makeText(act, "إنت على آخر نسخة (" + mine + ")", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                ask(act, apk, remote);
            });
        }).start();
    }

    private static void ask(final Activity act, final String url, final int code) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("فيه نسخة جديدة — حدّث")
                .setMessage("النسخة " + code + " نزلت. التنزيل في الخلفية، وبعدها تأكيد التسطيب.")
                .setPositiveButton("تنزيل وتحديث", (d, w) -> download(act, url))
                .setNegativeButton("بعدين", null)
                .show();
    }

    private static void download(final Activity act, final String url) {
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            File dir = act.getExternalCacheDir();
            if (dir == null) dir = act.getCacheDir();   // some TV boxes have no external storage mounted
            File out = new File(dir, "update.apk");
            boolean ok = false;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(120000);
                c.setInstanceFollowRedirects(true);
                try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                }
                ok = out.length() > 1024 * 1024;
            } catch (Exception ignored) { }
            final boolean done = ok;
            ui.post(() -> {
                if (act.isFinishing()) return;
                if (!done) {
                    new AlertDialog.Builder(act).setMessage("التنزيل فشل. جرّب تاني بعدين.").setPositiveButton("تمام", null).show();
                    return;
                }
                install(act, out);
            });
        }).start();
    }

    private static void install(Activity act, File apk) {
        try {
            Uri u = FileProvider.getUriForFile(act, act.getPackageName() + ".files", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            new AlertDialog.Builder(act).setMessage("مش عارف يفتح شاشة التسطيب. جرّب تحديث يدوي.").setPositiveButton("تمام", null).show();
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = c.getInputStream()) {
            byte[] b = new byte[65536];
            StringBuilder sb = new StringBuilder();
            int n;
            while ((n = in.read(b)) > 0) sb.append(new String(b, 0, n, "UTF-8"));
            return sb.toString();
        }
    }

    private static String firstApk(String json) {
        Matcher m = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.apk)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static int codeFrom(String json) {
        Matcher m = Pattern.compile("code=(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static int myCode(Activity act) {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }
}

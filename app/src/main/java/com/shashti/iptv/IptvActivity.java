package com.shashti.iptv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** IPTV: a thin shell around web/iptv.html. The subscription is typed by the user and stays on this device. */
public class IptvActivity extends Activity {
    private static final String PAGE = "https://appassets.androidplatform.net/assets/iptv.html";
    private WebView web;
    private WebViewAssetLoader assets;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        assets = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        web = new WebView(this);
        Updater.check(this);
        setContentView(web, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowContentAccess(true);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return assets.shouldInterceptRequest(r.getUrl());
            }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl(PAGE);
    }

    @Override public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.iptvBack&&window.iptvBack())||'0'",
                v -> { if (v == null || !v.contains("1")) finish(); });
    }

    private void toast(final String m) {
        runOnUiThread(() -> android.widget.Toast.makeText(IptvActivity.this, m, android.widget.Toast.LENGTH_SHORT).show());
    }

    @Override protected void onResume() {
        super.onResume();
        try { Updater.check(this); } catch (Exception ignored) { }
    }

    @Override protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 77 || web == null) return;
        if (data != null && data.getBooleanExtra("fallback", false)) {
            final String u = data.getStringExtra("url");
            final String t = data.getStringExtra("title");
            web.post(() -> web.evaluateJavascript("window.iptvPlayerFallback&&window.iptvPlayerFallback("
                    + org.json.JSONObject.quote(u == null ? "" : u) + ","
                    + org.json.JSONObject.quote(t == null ? "" : t) + ")", null));
        } else {
            final String k = data == null ? null : data.getStringExtra("key");
            final String ttl = data == null ? null : data.getStringExtra("title");
            final long p = data == null ? 0 : data.getLongExtra("pos", 0);
            final long d = data == null ? 0 : data.getLongExtra("dur", 0);
            final String u = data == null ? null : data.getStringExtra("url");
            if (k != null && !k.isEmpty() && d > 0) {
                web.post(() -> web.evaluateJavascript("window.iptvProgress&&window.iptvProgress("
                        + org.json.JSONObject.quote(k) + ","
                        + org.json.JSONObject.quote(ttl == null ? "" : ttl) + ","
                        + p + "," + d + ","
                        + org.json.JSONObject.quote(u == null ? "" : u) + ")", null));
            }
            web.post(() -> web.evaluateJavascript("window.iptvPlayerClosed&&window.iptvPlayerClosed()", null));
        }
    }

    private class Bridge {
        @JavascriptInterface public boolean isTv() {
            return !getPackageManager().hasSystemFeature("android.hardware.touchscreen");
        }
        @JavascriptInterface public String iptvLoad() {
            return getSharedPreferences("iptv", MODE_PRIVATE).getString("c", "");
        }
        @JavascriptInterface public void iptvSave(String json) {
            if (json != null) getSharedPreferences("iptv", MODE_PRIVATE).edit().putString("c", json).apply();
        }
        @JavascriptInterface public void iptvClear() {
            getSharedPreferences("iptv", MODE_PRIVATE).edit().clear().apply();
        }
        @JavascriptInterface public void iptvMixed(final boolean on) {
            runOnUiThread(() -> { try {
                if (Build.VERSION.SDK_INT >= 21)
                    web.getSettings().setMixedContentMode(on ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            : WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            } catch (Exception ignored) { } });
        }
        @JavascriptInterface public void playNative(final String url, final String title) {
            playNativeAt(url, title, 0);
        }
        @JavascriptInterface public void playNative2(final String url, final String title, final double posMs, final String guide) {
            runOnUiThread(() -> {
                try {
                    android.content.Intent i = new android.content.Intent(IptvActivity.this, PlayerActivity.class);
                    i.putExtra("url", url == null ? "" : url);
                    i.putExtra("title", title == null ? "" : title);
                    i.putExtra("guide", guide == null ? "" : guide);
                    i.putExtra("pos", (long) posMs);
                    startActivityForResult(i, 77);
                } catch (Exception e) { toast("مش عارف يفتح المشغل الأصلي"); }
            });
        }
        @JavascriptInterface public void playNative3(final String url, final String title, final double posMs, final String guide, final String key) {
            runOnUiThread(() -> {
                try {
                    android.content.Intent i = new android.content.Intent(IptvActivity.this, PlayerActivity.class);
                    i.putExtra("url", url == null ? "" : url);
                    i.putExtra("title", title == null ? "" : title);
                    i.putExtra("guide", guide == null ? "" : guide);
                    i.putExtra("key", key == null ? "" : key);
                    i.putExtra("pos", (long) posMs);
                    startActivityForResult(i, 77);
                } catch (Exception e) { toast("مش عارف يفتح المشغل الأصلي"); }
            });
        }
        @JavascriptInterface public void playNativeAt(final String url, final String title, final double posMs) {
            runOnUiThread(() -> {
                try {
                    android.content.Intent i = new android.content.Intent(IptvActivity.this, PlayerActivity.class);
                    i.putExtra("url", url == null ? "" : url);
                    i.putExtra("title", title == null ? "" : title);
                    i.putExtra("pos", (long) posMs);
                    startActivityForResult(i, 77);
                } catch (Exception e) { toast("مش عارف يفتح المشغل الأصلي"); }
            });
        }
        @JavascriptInterface public void checkUpdate() {
            runOnUiThread(() -> Updater.checkNow(IptvActivity.this));
        }
        @JavascriptInterface public void iptvExit() { runOnUiThread(IptvActivity.this::finish); }
        private java.io.File backupFile() {
            java.io.File d = getExternalFilesDir(null);
            if (d == null) d = getFilesDir();
            return new java.io.File(d, "iptv-backup.json");
        }
        private String readAll(java.io.InputStream in) throws java.io.IOException {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        }
        /** backup the subscription + favourites to Downloads so it survives a reinstall */
        @JavascriptInterface public String iptvBackup(String json) {
            String s = json == null ? "" : json;
            String where = "";
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    android.content.ContentValues v = new android.content.ContentValues();
                    v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "iptv-backup.json");
                    v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json");
                    v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                    android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri != null) {
                        java.io.OutputStream os = getContentResolver().openOutputStream(uri);
                        if (os != null) { os.write(s.getBytes("UTF-8")); os.close(); where = "Downloads/iptv-backup.json"; }
                    }
                } catch (Exception ignored) { }
            }
            try {
                java.io.FileWriter w = new java.io.FileWriter(backupFile(), false);
                w.write(s); w.close();
                if (where.length() == 0) where = backupFile().getAbsolutePath();
            } catch (Exception e) { if (where.length() == 0) return ""; }
            return where;
        }
        @JavascriptInterface public String iptvRestore() {
            String out = "";
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    android.database.Cursor c = getContentResolver().query(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{android.provider.MediaStore.MediaColumns._ID},
                        android.provider.MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                        new String[]{"iptv-backup%"},
                        android.provider.MediaStore.MediaColumns.DATE_ADDED + " DESC");
                    if (c != null) {
                        if (c.moveToFirst()) {
                            android.net.Uri u = android.content.ContentUris.withAppendedId(
                                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                            java.io.InputStream in = getContentResolver().openInputStream(u);
                            if (in != null) { out = readAll(in); in.close(); }
                        }
                        c.close();
                    }
                } catch (Exception ignored) { }
            }
            if (out.length() == 0) {
                try {
                    java.io.File f = backupFile();
                    if (f.exists()) { java.io.FileInputStream in = new java.io.FileInputStream(f); out = readAll(in); in.close(); }
                } catch (Exception ignored) { }
            }
            return out;
        }
        @JavascriptInterface public void httpGet(final String url, final String id) {
            new Thread(() -> {
                int code = 0; String body = "";
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(20000); c.setReadTimeout(45000);
                    c.setRequestProperty("User-Agent", "IPTVSmarters/1.0 (Linux; Android)");
                    code = c.getResponseCode();
                    InputStream in = (code >= 400) ? c.getErrorStream() : c.getInputStream();
                    if (in != null) {
                        StringBuilder bo = new StringBuilder();
                        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                        String ln; int total = 0;
                        while ((ln = br.readLine()) != null) {
                            total += ln.length() + 1;
                            if (total > 26 * 1024 * 1024) break;
                            bo.append(ln).append('\n');
                        }
                        br.close(); body = bo.toString();
                    }
                    c.disconnect();
                } catch (Exception ignored) { }
                final int fc = code; final String fb = body;
                final String js = "window.__httpCb&&window.__httpCb(" + org.json.JSONObject.quote(id) + ","
                        + fc + "," + org.json.JSONObject.quote(fb) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }
    }
}

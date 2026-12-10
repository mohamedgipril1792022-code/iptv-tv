package com.shashti.iptv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

/**
 * The native player (ExoPlayer/Media3). The web page opens it for live channels and films.
 * OK = play/pause, arrows = 10s and keep seeking while held, MENU (or info) = stats, back = close.
 * The bottom bar (channel name, position, progress, controls) shows for 7s with the channel
 * guide the first time, then hides. If playback fails it offers the web player as a fallback.
 */
public class PlayerActivity extends Activity {
    private ExoPlayer player;
    private PlayerView view;
    private TextView stats, err, barTitle, barTime, barGuide;
    private LinearLayout bar;
    private TextView playPill;
    private SeekBar barSeek;
    private LinearLayout errBox;
    private Button webBtn;
    private boolean statsOn = false, guideShown = false;
    private String itemKey = "";   // the web page's key for this item, so progress can be saved on exit
    private boolean reported = false;
    private long showTargetUntil = 0;
    private boolean startChecked = false;   // keep showing the seek target until the player catches up
    private long dropped = 0, bandwidth = 0;
    private String url = "", title = "", guide = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    // arrows: one press = 10s, holding keeps seeking and speeds up a little
    private int seekDir = 0;
    private long seekTarget = 0, seekHoldFrom = 0;
    // audio / subtitle sheet
    private DefaultTrackSelector selector;
    private LinearLayout panel;
    private final java.util.List<TextView> panelRows = new java.util.ArrayList<>();
    private final java.util.List<Runnable> panelActions = new java.util.ArrayList<>();
    private int panelIdx = 0;
    private boolean panelOpen = false;
    private android.content.SharedPreferences prefs;
    private TextView firstPill;
    private LinearLayout volBox;
    private SeekBar volSeek;
    private TextView volLabel;
    private int aspect = 0;   // 0 fit, 1 fill(zoom), 2 stretch, 3 zoom-width
    private int bufMode = 0;  // 0 auto, 1 fast, 2 stable
    private TextView qualityPill;
    private int qualityH = 0;  // 0 = auto, else the video height the user picked for this stream

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        url = in.getStringExtra("url") == null ? "" : in.getStringExtra("url");
        title = in.getStringExtra("title") == null ? "" : in.getStringExtra("title");
        guide = in.getStringExtra("guide") == null ? "" : in.getStringExtra("guide");
        itemKey = in.getStringExtra("key") == null ? "" : in.getStringExtra("key");
        prefs = getSharedPreferences("iptv", MODE_PRIVATE);
        aspect = prefs.getInt("aspect", 0);
        if (prefs.getInt("aspectV", 0) < 2) {
            if (aspect == 1) aspect = 0;   // old «ملء الشاشة» is the new default, same zoom
            prefs.edit().putInt("aspect", aspect).putInt("aspectV", 2).apply();
        }
        bufMode = prefs.getInt("buf", 0);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        view = new PlayerView(this);
        view.setUseController(false);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setResizeMode(resizeModeFor(aspect));
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));

        // ONE row holds everything: buttons, position, progress line and the title side by side.
        // Nothing sits underneath it. In RTL the first child is the rightmost one.
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xE6000000);
        bar.setPadding(34, 12, 34, 14);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(bar, bp);

        bar.addView(pill("رجوع", v -> { setResult(RESULT_OK, new Intent()); finish(); }));
        firstPill = pill("\u23EA  ٣٠ ث", v -> jump(-30000));
        bar.addView(firstPill);
        playPill = pill("تشغيل / إيقاف", v -> togglePlay());
        playPill.setBackgroundColor(0xFF33D17F);
        playPill.setTextColor(0xFF06240F);
        bar.addView(playPill);
        bar.addView(pill("٣٠ ث  \u23E9", v -> jump(30000)));
        qualityPill = pill("\u2699 الجودة", v -> openQuality());
        qualityPill.setVisibility(View.GONE);   // shown only when the stream really carries more than one quality
        bar.addView(qualityPill);
        bar.addView(pill("المقاس", v -> openSettings()));
        bar.addView(pill("\uD83D\uDD0A الصوت", v -> toggleVol()));
        sleepPill = pill("\u23F1 النوم", v -> cycleSleep());
        bar.addView(sleepPill);

        barTime = new TextView(this);
        barTime.setTextColor(0xFFD5DBE1);
        barTime.setTextSize(15);
        barTime.setSingleLine(true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
        tp.setMargins(16, 0, 12, 0);
        bar.addView(barTime, tp);

        barSeek = new SeekBar(this);
        barSeek.setFocusable(false);
        barSeek.setEnabled(false);
        barSeek.setMax(1000);
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(0, -2, 1f);
        sp2.setMargins(0, 0, 14, 0);
        bar.addView(barSeek, sp2);

        barTitle = new TextView(this);
        barTitle.setTextColor(0xFFAEB9C3);
        barTitle.setTextSize(14);
        barTitle.setSingleLine(true);
        barTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        barTitle.setMaxWidth(200);
        bar.addView(barTitle, new LinearLayout.LayoutParams(-2, -2));

        // the first-show guide floats above the bar: it is not a second row inside it
        barGuide = new TextView(this);
        barGuide.setTextColor(0xFFFFD54F);
        barGuide.setTextSize(14);
        barGuide.setPadding(34, 6, 34, 6);
        barGuide.setVisibility(View.GONE);
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        gp.bottomMargin = 150;
        root.addView(barGuide, gp);

        // volume: the player's own level, adjusted with the remote from the single row
        volBox = new LinearLayout(this);
        volBox.setOrientation(LinearLayout.VERTICAL);
        volBox.setBackgroundColor(0xF20D1216);
        volBox.setPadding(30, 20, 30, 22);
        volBox.setVisibility(View.GONE);
        volLabel = new TextView(this);
        volLabel.setTextColor(Color.WHITE);
        volLabel.setTextSize(16);
        volBox.addView(volLabel);
        volSeek = new SeekBar(this);
        volSeek.setMax(100);
        volSeek.setFocusable(true);
        volSeek.setFocusableInTouchMode(true);
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                try { prefs.edit().putFloat("vol", Math.max(0, Math.min(100, value)) / 100f).apply(); } catch (Exception ignored) { }
                applyVol();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        volBox.addView(volSeek, new LinearLayout.LayoutParams(520, -2));
        FrameLayout.LayoutParams vbx = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        vbx.bottomMargin = 150;
        vbx.setMarginEnd(34);
        root.addView(volBox, vbx);

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xF2000000);
        panel.setPadding(34, 26, 34, 26);
        panel.setVisibility(View.GONE);
        ScrollView pscroll = new ScrollView(this);
        pscroll.addView(panel);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(620, -2, Gravity.CENTER);
        pscroll.setLayoutParams(pp);
        root.addView(pscroll);

        stats = new TextView(this);
        stats.setTextColor(0xFF9FE8F5);
        stats.setTextSize(14);
        stats.setBackgroundColor(0xCC000000);
        stats.setPadding(24, 14, 24, 14);
        stats.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        sp.leftMargin = 40;
        sp.topMargin = 34;
        root.addView(stats, sp);

        errBox = new LinearLayout(this);
        errBox.setOrientation(LinearLayout.VERTICAL);
        errBox.setGravity(Gravity.CENTER);
        errBox.setBackgroundColor(0xE6000000);
        errBox.setVisibility(View.GONE);
        err = new TextView(this);
        err.setTextColor(Color.WHITE);
        err.setTextSize(17);
        err.setGravity(Gravity.CENTER);
        err.setPadding(40, 30, 40, 30);
        errBox.addView(err);
        webBtn = new Button(this);
        webBtn.setText("جرّب مشغل الويب");
        webBtn.setOnClickListener(v -> toWeb());
        errBox.addView(webBtn);
        root.addView(errBox, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);

        // fast start: begin as soon as the first segment is ready, keep a small forward buffer,
        // and start the ABR low so a slow channel shows a picture straight away and climbs up.
        DefaultLoadControl.Builder lcb = new DefaultLoadControl.Builder();
        if (bufMode == 1) lcb.setBufferDurationsMs(8000, 20000, 500, 900);        // fast start
        else if (bufMode == 2) lcb.setBufferDurationsMs(25000, 90000, 2500, 3500); // high stability
        else lcb.setBufferDurationsMs(12000, 45000, 700, 1200);                    // auto
        DefaultLoadControl load = lcb.build();
        DefaultBandwidthMeter bw = new DefaultBandwidthMeter.Builder(this)
                .setInitialBitrateEstimate(220000)
                .build();
        selector = new DefaultTrackSelector(this);
        player = new ExoPlayer.Builder(this)
                .setLoadControl(load)
                .setBandwidthMeter(bw)
                .setTrackSelector(selector)
                .build();
        view.setPlayer(player);
        player.setHandleAudioBecomingNoisy(true);
        applyVol();   // the level the user set with the الصوت button

        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onDroppedVideoFrames(EventTime t, int n, long elapsedMs) { dropped += n; }
            @Override public void onBandwidthEstimate(EventTime t, int totalLoadTimeMs, long totalBytesLoaded, long bitrateEstimate) {
                if (bitrateEstimate > 0) bandwidth = bitrateEstimate;
            }
        });
        player.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(VideoSize s) { applyAspect(); }
            @Override public void onTracksChanged(Tracks t) { updateQualityPill(); }
            @Override public void onPlayerError(PlaybackException e) { if (retryAlt(e)) return; showError(e); }
            @Override public void onIsPlayingChanged(boolean playing) { keepAwake(playing); }
            @Override public void onPlaybackStateChanged(int st) {
                if (st == Player.STATE_READY) {
                    if (!startChecked) {
                        startChecked = true;
                        // a saved point at/after the end of this stream belongs to something else: start clean
                        long d0 = 0, p0 = 0;
                        try { d0 = player.getDuration(); } catch (Exception ignored) { }
                        try { p0 = player.getCurrentPosition(); } catch (Exception ignored) { }
                        if (d0 > 0 && p0 > d0 - 15000) {
                            try { player.seekTo(0); } catch (Exception ignored) { }
                            seekTarget = 0;
                        }
                    }
                    errBox.setVisibility(View.GONE);
                    applyAspect();
                    barOn(!guideShown);
                }
            }
        });

        long startPos = in.getLongExtra("pos", 0);
        altTry = 0;
        altUrl = url;
        try {
            MediaItem item = MediaItem.fromUri(url);
            player.setMediaItem(item);
            if (startPos > 1000) player.seekTo(startPos);
            player.setPlayWhenReady(true);
            player.prepare();
        } catch (Exception e) {
            showError(null);
        }

        barOn(true);
        ui.post(barTick);
        ui.post(statsTick);
    }

    private TextView pill(String text, View.OnClickListener on) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(13);
        t.setPadding(24, 10, 24, 10);
        t.setBackgroundColor(0x33FFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.setOnClickListener(on);
        t.setOnFocusChangeListener((v, has) -> {
            v.setBackgroundColor(has ? 0xFF1E88E5 : 0x33FFFFFF);
            if (v instanceof TextView) ((TextView) v).setTextColor(Color.WHITE);
            v.setScaleX(has ? 1.08f : 1f);
            v.setScaleY(has ? 1.08f : 1f);
            if (has) { ui.removeCallbacks(barOff); bar.setVisibility(View.VISIBLE); }
            else { ui.removeCallbacks(barOff); ui.postDelayed(barOff, 3000); }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMargins(8, 6, 8, 0);
        t.setLayoutParams(p);
        return t;
    }

    private void barOn(boolean withGuide) {
        if (bar == null) return;
        bar.setVisibility(View.VISIBLE);
        barTitle.setText(title);
        if (withGuide && !guideShown && !guide.isEmpty()) {
            barGuide.setText(guide);
            barGuide.setVisibility(View.VISIBLE);
            guideShown = true;
        }
        tickBar();
        ui.removeCallbacks(barOff);
        ui.postDelayed(barOff, 3000);
    }

    private final Runnable barOff = () -> {
        if (bar.hasFocus()) return;   // never hide the bar while the remote is on it
        bar.setVisibility(View.GONE);
        barGuide.setVisibility(View.GONE);
    };

    private String clock(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return String.format("%d:%02d", s / 60, s % 60);
    }

    private void tickBar() {
        if (player == null || bar.getVisibility() != View.VISIBLE) return;
        long pos = 0, dur = 0;
        boolean live = false;
        try { pos = player.getCurrentPosition(); } catch (Exception ignored) { }
        try { dur = player.getDuration(); } catch (Exception ignored) { }
        try { live = player.isCurrentMediaItemLive(); } catch (Exception ignored) { }
        // while seeking, show where the remote is taking us, not the position the player still reports
        boolean seeking = seekDir != 0 || System.currentTimeMillis() < showTargetUntil;
        long shown = seeking ? Math.max(0, seekTarget) : pos;
        barTime.setText(clock(shown) + (live || dur <= 0 ? "  •  مباشر" : " / " + clock(dur)));
        if (dur > 0) barSeek.setProgress((int) Math.min(1000, shown * 1000 / dur));
    }

    private final Runnable barTick = new Runnable() {
        @Override public void run() {
            tickBar();
            ui.postDelayed(this, 500);
        }
    };

    private void jump(long deltaMs) {
        if (player == null) return;
        long pos = 0;
        try { pos = player.getCurrentPosition(); } catch (Exception ignored) { }
        seekTarget = Math.max(0, pos + deltaMs);
        applySeekTarget();
        barOn(false);
    }

    private float vol() {
        float v = 1f;
        try { v = prefs.getFloat("vol", 1f); } catch (Exception ignored) { }
        return Math.max(0f, Math.min(1f, v));
    }

    private void applyVol() {
        float v = vol();
        try { if (player != null) player.setVolume(v); } catch (Exception ignored) { }
        if (volLabel != null) volLabel.setText("الصوت: " + Math.round(v * 100) + "٪  —  يمين/شمال بالريموت");
    }

    private void toggleVol() {
        if (volBox == null) return;
        if (volBox.getVisibility() == View.VISIBLE) { closeVol(); return; }
        try { volSeek.setProgress(Math.round(vol() * 100)); } catch (Exception ignored) { }
        applyVol();
        volBox.setVisibility(View.VISIBLE);
        try { volSeek.requestFocus(); } catch (Exception ignored) { }
        ui.removeCallbacks(barOff);
    }

    private void closeVol() {
        if (volBox != null) volBox.setVisibility(View.GONE);
        barOn(false);
    }

    private void togglePlay() {
        if (player == null) return;
        if (player.isPlaying()) player.pause(); else player.play();
        barOn(false);
    }

    private void toWeb() {
        Intent r = new Intent();
        r.putExtra("fallback", true);
        r.putExtra("url", url);
        r.putExtra("title", title);
        setResult(RESULT_OK, r);
        finish();
    }

    private final Runnable statsTick = new Runnable() {
        @Override public void run() {
            if (statsOn && player != null) stats.setText(statsText());
            ui.postDelayed(this, 1000);
        }
    };

    private String kbps(long bits) {
        if (bits <= 0) return "--";
        return String.valueOf(Math.round(bits / 1000.0)) + " kbps";
    }

    private String statsText() {
        String kind = url.contains(".m3u8") ? "HLS مباشر" : "ملف مباشر (ts/mp4)";
        String res = "--";
        try {
            VideoSize s = player.getVideoSize();
            if (s.width > 0 && s.height > 0) res = s.width + "×" + s.height;
        } catch (Exception ignored) { }
        long br = 0;
        try { if (player.getVideoFormat() != null) br = player.getVideoFormat().bitrate; } catch (Exception ignored) { }
        long buf = 0;
        try { buf = player.getBufferedPosition() - player.getCurrentPosition(); } catch (Exception ignored) { }
        return "المشغل: ExoPlayer (أصلي)\n"
                + "الطلب: " + kind + "\n"
                + "الدقة: " + res + "\n"
                + "البِت ريت: " + kbps(br) + "  •  التقدير: " + kbps(bandwidth) + "\n"
                + "إطارات مقطوعة: " + dropped + "\n"
                + "مخزّن: " + Math.max(0, buf / 1000) + " ثانية\n"
                + "الحالة: " + stateText();
    }

    private String stateText() {
        if (player == null) return "--";
        switch (player.getPlaybackState()) {
            case Player.STATE_IDLE: return "متوقف";
            case Player.STATE_BUFFERING: return "بيحمّل…";
            case Player.STATE_READY: return player.isPlaying() ? "شغّال" : "متوقف مؤقتًا";
            case Player.STATE_ENDED: return "خلص";
        }
        return "--";
    }

    /* A live provider can refuse one container and serve the other (m3u8 vs ts).
       Try the alternate form of the same channel before giving up, and say which
       HTTP status the server answered with so a provider block is easy to spot. */
    private int altTry = 0;
    private String altUrl = null;

    private String altUrlFor(String u, int n) {
        if (u == null || n <= 0 || u.indexOf("/live/") < 0) return null;
        String base = u, qs = "";
        int q = base.indexOf('?');
        if (q >= 0) { qs = base.substring(q); base = base.substring(0, q); }
        if (n == 1) {
            if (base.endsWith(".m3u8")) return base.substring(0, base.length() - 5) + ".ts" + qs;
            if (base.endsWith(".ts")) return base.substring(0, base.length() - 3) + ".m3u8" + qs;
            return base + ".ts" + qs;
        }
        if (n == 2) {
            int dot = base.lastIndexOf('.');
            int slash = base.lastIndexOf('/');
            if (dot > slash) return base.substring(0, dot) + qs;
        }
        return null;
    }

    private int httpStatusOf(Throwable t) {
        int guard = 0;
        while (t != null && guard++ < 12) {
            if ("InvalidResponseCodeException".equals(t.getClass().getSimpleName())) {
                try { return ((Integer) t.getClass().getField("responseCode").get(t)).intValue(); }
                catch (Exception ignored) { }
            }
            t = t.getCause();
        }
        return 0;
    }

    private boolean retryAlt(PlaybackException e) {
        if (e == null || player == null) return false;
        String nm = "";
        try { nm = e.getErrorCodeName(); } catch (Exception ignored) { }
        if (!"ERROR_CODE_IO_BAD_HTTP_STATUS".equals(nm)
                && !"ERROR_CODE_IO_FILE_NOT_FOUND".equals(nm)
                && !"ERROR_CODE_IO_UNSPECIFIED".equals(nm)) return false;
        if (altTry >= 2) return false;
        String cur = altUrl == null ? url : altUrl;
        String next = altUrlFor(cur, altTry + 1);
        if (next == null || next.equals(cur)) return false;
        altTry++;
        altUrl = next;
        try {
            player.setMediaItem(MediaItem.fromUri(next));
            player.setPlayWhenReady(true);
            player.prepare();
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /* ---------- sleep timer: cycle 15/30/45/60/90 minutes, then stop ---------- */
    private TextView sleepPill = null;
    private int sleepMin = 0;
    private final Runnable sleepFire = () -> {
        sleepMin = 0;
        try { if (player != null) player.pause(); } catch (Exception ignored) { }
        if (sleepPill != null) sleepPill.setText("\u23F1 النوم");
        try {
            android.widget.Toast.makeText(this, "مؤقت النوم خلص", android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception ignored) { }
        try { setResult(RESULT_OK, new Intent()); finish(); } catch (Exception ignored) { }
    };

    private void cycleSleep() {
        int[] steps = {0, 15, 30, 45, 60, 90};
        int i = 0;
        for (int k = 0; k < steps.length; k++) if (steps[k] == sleepMin) { i = k; break; }
        sleepMin = steps[(i + 1) % steps.length];
        ui.removeCallbacks(sleepFire);
        if (sleepMin > 0) ui.postDelayed(sleepFire, sleepMin * 60000L);
        if (sleepPill != null) sleepPill.setText(sleepMin > 0 ? ("\u23F1 " + sleepMin + " د") : "\u23F1 النوم");
        barOn(false);
    }

    private void showError(PlaybackException e) {
        errBox.setVisibility(View.VISIBLE);
        bar.setVisibility(View.GONE);
        int hs = httpStatusOf(e);
        String why = e == null ? "" : ("\n" + e.getErrorCodeName() + (hs > 0 ? ("  -  HTTP " + hs) : ""));
        err.setText("مش عارف يشغّل القناة على المشغل الأصلي" + why);
        try { webBtn.requestFocus(); } catch (Exception ignored) { }
    }

    private void toggleStats() {
        statsOn = !statsOn;
        stats.setVisibility(statsOn ? View.VISIBLE : View.GONE);
        if (statsOn) stats.setText(statsText());
    }

    private String langName(String code) {
        if (code == null || code.isEmpty() || "und".equals(code)) return "بدون لغة";
        switch (code.toLowerCase()) {
            case "ara": case "ar": return "عربي";
            case "eng": case "en": return "إنجليزي";
            case "fre": case "fra": case "fr": return "فرنسي";
            case "ger": case "deu": case "de": return "ألماني";
            case "spa": case "es": return "إسباني";
            case "ita": case "it": return "إيطالي";
            case "tur": case "tr": return "تركي";
            case "rus": case "ru": return "روسي";
            case "por": case "pt": return "برتغالي";
            case "hin": case "hi": return "هندي";
            case "urd": case "ur": return "أردو";
            case "per": case "fas": case "fa": return "فارسي";
            case "nld": case "dut": case "nl": return "هولندي";
            case "pol": case "pl": return "بولندي";
            case "swe": case "sv": return "سويدي";
            case "gre": case "ell": case "el": return "يوناني";
            case "heb": case "he": return "عبري";
            default: return code.toUpperCase();
        }
    }

    private String codecName(String mime) {
        if (mime == null) return "";
        String m = mime.toLowerCase();
        if (m.contains("mp4a")) return "AAC";
        if (m.contains("ac-3")) return "AC3";
        if (m.contains("eac3")) return "EAC3";
        if (m.contains("opus")) return "Opus";
        if (m.contains("mpeg")) return "MP3";
        if (m.contains("vtt") || m.contains("webvtt")) return "WebVTT";
        if (m.contains("ttml")) return "TTML";
        if (m.contains("subrip") || m.contains("srt")) return "SRT";
        if (m.contains("cea")) return "CC";
        return m.substring(m.indexOf('/') + 1).toUpperCase();
    }

    private TextView panelRow(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setPadding(18, 12, 18, 12);
        return t;
    }

    private void addPanelRow(String text, Runnable action) {
        TextView t = panelRow(text);
        panel.addView(t);
        panelRows.add(t);
        panelActions.add(action);
    }

    private void openPanel() {
        if (player == null) return;
        panel.removeAllViews();
        panelRows.clear();
        panelActions.clear();
        panel.addView(panelRow("الصوت"));
        boolean anyAudio = false;
        try {
            for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int i = 0; i < g.length; i++) {
                    if (!g.isTrackSupported(i)) continue;
                    anyAudio = true;
                    final TrackGroup tg = g.getMediaTrackGroup();
                    final int idx = i;
                    String label = "  " + langName(g.getTrackFormat(i).language) + "  ·  " + codecName(g.getTrackFormat(i).sampleMimeType);
                    addPanelRow(label, () -> pickTrack(tg, idx));
                }
            }
        } catch (Exception ignored) { }
        if (!anyAudio) panel.addView(panelRow("  مسار صوت واحد"));
        panel.addView(panelRow("الترجمة"));
        addPanelRow("  إيقاف", this::subtitlesOff);
        boolean anyText = false;
        try {
            for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_TEXT) continue;
                for (int i = 0; i < g.length; i++) {
                    if (!g.isTrackSupported(i)) continue;
                    anyText = true;
                    final TrackGroup tg = g.getMediaTrackGroup();
                    final int idx = i;
                    String label = "  " + langName(g.getTrackFormat(i).language) + "  ·  " + codecName(g.getTrackFormat(i).sampleMimeType);
                    addPanelRow(label, () -> pickTrack(tg, idx));
                }
            }
        } catch (Exception ignored) { }
        if (!anyText) panel.addView(panelRow("  القناة دي مفيش فيها ترجمة"));
        panelIdx = 0;
        panelOpen = true;
        panel.setVisibility(View.VISIBLE);
        try { view.requestFocus(); } catch (Exception ignored) { }
        highlightRow();
    }

    private void highlightRow() {
        for (int i = 0; i < panelRows.size(); i++) {
            TextView t = panelRows.get(i);
            boolean sel = (i == panelIdx);
            t.setBackgroundColor(sel ? 0xFF1E88E5 : 0x00000000);
            t.setTextColor(sel ? Color.WHITE : 0xFFCFD8DC);
        }
    }

    private void closePanel() {
        panelOpen = false;
        panel.setVisibility(View.GONE);
    }

    private void pickTrack(TrackGroup g, int idx) {
        try {
            androidx.media3.common.TrackSelectionParameters p = selector.getParameters().buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(new TrackSelectionOverride(g, idx))
                    .build();
            selector.setParameters(p);
        } catch (Exception ignored) { }
        closePanel();
        barOn(false);
    }

    /** the video qualities this stream really carries, highest first (empty or one entry = no picker) */
    private java.util.List<Integer> videoHeights() {
        java.util.LinkedHashSet<Integer> hs = new java.util.LinkedHashSet<>();
        try {
            for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                for (int i = 0; i < g.length; i++) {
                    if (!g.isTrackSupported(i)) continue;
                    int h = g.getTrackFormat(i).height;
                    if (h > 0) hs.add(h);
                }
            }
        } catch (Exception ignored) { }
        java.util.List<Integer> out = new java.util.ArrayList<>(hs);
        java.util.Collections.sort(out, java.util.Collections.reverseOrder());
        return out;
    }

    private void updateQualityPill() {
        if (qualityPill == null) return;
        java.util.List<Integer> hs = videoHeights();
        if (hs.size() < 2) {
            if (qualityPill.hasFocus() && firstPill != null) {
                bar.setVisibility(View.VISIBLE);
                firstPill.requestFocus();
            }
            qualityPill.setVisibility(View.GONE);
            return;
        }
        qualityPill.setText(qualityH > 0 ? ("الجودة " + qualityH + "p") : "الجودة");
        qualityPill.setVisibility(View.VISIBLE);
    }

    private void openQuality() {
        panel.removeAllViews();
        panelRows.clear();
        panelActions.clear();
        panel.addView(panelRow("الجودة"));
        final java.util.List<Integer> hs = videoHeights();
        if (hs.size() < 2) {
            panel.addView(panelRow("  القناة دي بجودة واحدة بس"));
        } else {
            addPanelRow((qualityH == 0 ? "● " : "○ ") + "تلقائي", () -> setQuality(0));
            for (final int h : hs) {
                addPanelRow((qualityH == h ? "● " : "○ ") + h + "p", () -> setQuality(h));
            }
        }
        panelIdx = 0;
        panelOpen = true;
        panel.setVisibility(View.VISIBLE);
        try { view.requestFocus(); } catch (Exception ignored) { }
        highlightRow();
    }

    /** pins the player to one real video track of this stream, or hands it back to auto */
    private void setQuality(int h) {
        qualityH = h;
        try {
            androidx.media3.common.TrackSelectionParameters.Builder b = selector.getParameters().buildUpon();
            if (h <= 0) {
                b.clearOverridesOfType(C.TRACK_TYPE_VIDEO);
            } else {
                boolean done = false;
                for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                    if (done) break;
                    if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
                    androidx.media3.common.TrackGroup tg = g.getMediaTrackGroup();
                    for (int i = 0; i < g.length; i++) {
                        if (!g.isTrackSupported(i)) continue;
                        if (tg.getFormat(i).height == h) {
                            b.setOverrideForType(new TrackSelectionOverride(tg, i));
                            done = true;
                            break;
                        }
                    }
                }
            }
            selector.setParameters(b.build());
        } catch (Exception ignored) { }
        closePanel();
        updateQualityPill();
        barOn(false);
    }

    private void subtitlesOff() {
        try {
            androidx.media3.common.TrackSelectionParameters p = selector.getParameters().buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build();
            selector.setParameters(p);
        } catch (Exception ignored) { }
        closePanel();
        barOn(false);
    }

    /** Media3's PlayerView refuses setResizeMode() once the view is attached, so drive the
     *  AspectRatioFrameLayout that actually lays the video out, and re-lay it immediately. */
    private void applyAspect() {
        int mode = resizeModeFor(aspect);
        try { view.setResizeMode(mode); } catch (Throwable ignored) { }
        AspectRatioFrameLayout ar = findAspect(view);
        if (ar != null) {
            try {
                ar.setResizeMode(mode);
                ar.requestLayout();
                ar.invalidate();
            } catch (Throwable ignored) { }
        }
        try { view.requestLayout(); view.invalidate(); } catch (Throwable ignored) { }
    }

    private AspectRatioFrameLayout findAspect(View v) {
        if (v instanceof AspectRatioFrameLayout) return (AspectRatioFrameLayout) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                AspectRatioFrameLayout f = findAspect(g.getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    private int resizeModeFor(int a) {
        switch (a) {
            case 1: return AspectRatioFrameLayout.RESIZE_MODE_FIT;    // original ratio, bars if needed
            case 2: return AspectRatioFrameLayout.RESIZE_MODE_FILL;   // stretch to fill
            case 3: return AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH; // zoom on width
            default: return AspectRatioFrameLayout.RESIZE_MODE_ZOOM;  // default: fill the screen, crop the overflow
        }
    }

    private String aspectName(int a) {
        switch (a) {
            case 1: return "أصلي — بدون قص";
            case 2: return "تمديد";
            case 3: return "تكبير";
            default: return "تلقائي — يملا الشاشة";
        }
    }

    private String bufName(int b) {
        switch (b) {
            case 1: return "سريع البدء";
            case 2: return "ثبات عالي";
            default: return "تلقائي";
        }
    }

    private void openSettings() {
        panel.removeAllViews();
        panelRows.clear();
        panelActions.clear();
        panel.addView(panelRow("المقاس"));
        final int[] sizes = {0, 1, 2, 3};
        for (int i = 0; i < sizes.length; i++) {
            final int a = sizes[i];
            addPanelRow((a == aspect ? "● " : "○ ") + aspectName(a), () -> setAspect(a));
        }
        panel.addView(panelRow("التخزين المؤقت (بيتطبق من القناة الجاية)"));
        final int[] bufs = {0, 1, 2};
        for (int i = 0; i < bufs.length; i++) {
            final int b = bufs[i];
            addPanelRow((b == bufMode ? "● " : "○ ") + bufName(b), () -> setBuf(b));
        }
        panel.addView(panelRow("السلك (Ethernet) أفضل من الواي فاي — بيقلل التقطيع"));
        panelIdx = 0;
        panelOpen = true;
        panel.setVisibility(View.VISIBLE);
        try { view.requestFocus(); } catch (Exception ignored) { }
        highlightRow();
    }

    private void setAspect(int a) {
        aspect = a;
        try { prefs.edit().putInt("aspect", a).apply(); } catch (Exception ignored) { }
        applyAspect();
        openSettings();
        barOn(false);
    }

    private void setBuf(int b) {
        bufMode = b;
        try { prefs.edit().putInt("buf", b).apply(); } catch (Exception ignored) { }
        openSettings();
        barOn(false);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int c = e.getKeyCode();
        // while the volume slider is open the remote belongs to it (left/right changes the level)
        if (volBox != null && volBox.getVisibility() == View.VISIBLE && volBox.hasFocus()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && c == KeyEvent.KEYCODE_BACK) { closeVol(); return true; }
            return super.dispatchKeyEvent(e);
        }
        // the bottom bar must never trap the remote: up (or back) always returns to the video
        if (e.getAction() == KeyEvent.ACTION_DOWN && !panelOpen && bar.hasFocus()
                && (c == KeyEvent.KEYCODE_DPAD_UP || c == KeyEvent.KEYCODE_BACK)) {
            leaveBar();
            return true;
        }
        boolean arrow = (c == KeyEvent.KEYCODE_DPAD_LEFT || c == KeyEvent.KEYCODE_DPAD_RIGHT);
        if (!arrow || (bar.hasFocus() && !panelOpen)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) endSeek();
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) beginSeek(c == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) { endSeek(); return true; }
        return true;
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (panelOpen) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) { if (panelIdx > 0) panelIdx--; highlightRow(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) { if (panelIdx < panelRows.size() - 1) panelIdx++; highlightRow(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                if (panelIdx < panelActions.size()) panelActions.get(panelIdx).run();
                return true;
            }
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (bar.hasFocus()) { leaveBar(); return true; }
            openPanel();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (firstPill != null) { bar.setVisibility(View.VISIBLE); firstPill.requestFocus(); ui.removeCallbacks(barOff); }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU || code == 166 || code == KeyEvent.KEYCODE_I) { toggleStats(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_SPACE) {
            togglePlay();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    /** hands the focus back from the bottom bar to the video, and lets the bar hide again */
    private void leaveBar() {
        try {
            view.setFocusable(true);
            view.setFocusableInTouchMode(true);
            view.requestFocus();
        } catch (Exception ignored) { }
        ui.removeCallbacks(barOff);
        ui.postDelayed(barOff, 3000);
    }

    private void beginSeek(int dir) {
        if (player == null) return;
        seekDir = dir;
        seekTarget = player.getCurrentPosition() + dir * 10000L;
        seekHoldFrom = System.currentTimeMillis();
        applySeekTarget();
        tickBar();
        ui.removeCallbacks(seekTick);
        ui.postDelayed(seekTick, 220);
    }

    private void applySeekTarget() {
        if (player == null) return;
        boolean live = false;
        long dur = 0;
        try { live = player.isCurrentMediaItemLive(); } catch (Exception ignored) { }
        try { dur = player.getDuration(); } catch (Exception ignored) { }
        long t = Math.max(0, seekTarget);
        if (!live && dur > 0 && t > dur - 1500) t = Math.max(0, dur - 1500);
        seekTarget = t;
        showTargetUntil = System.currentTimeMillis() + 1200;
        try { player.seekTo(t); } catch (Exception ignored) { }
        tickBar();
        barOn(false);
    }

    private final Runnable seekTick = new Runnable() {
        @Override public void run() {
            if (seekDir == 0 || player == null) return;
            long held = System.currentTimeMillis() - seekHoldFrom;
            if (held > 30000) { endSeek(); return; }
            // the longer he holds the arrow, the faster it scrubs
            long step;
            if (held > 5000) step = 180000;
            else if (held > 3000) step = 90000;
            else if (held > 1500) step = 40000;
            else if (held > 600) step = 15000;
            else step = 5000;
            seekTarget += seekDir * step;
            applySeekTarget();
            ui.postDelayed(this, 130);
        }
    };

    private void endSeek() {
        if (seekDir == 0) return;
        seekDir = 0;
        showTargetUntil = System.currentTimeMillis() + 1200;
        ui.removeCallbacks(seekTick);
        ui.removeCallbacks(barOff);
        ui.postDelayed(barOff, 2500);
    }

    @Override public void onBackPressed() {
        if (panelOpen) { closePanel(); return; }
        if (bar.hasFocus()) {
            try { view.requestFocus(); } catch (Exception ignored) { }
            ui.removeCallbacks(barOff);
            ui.postDelayed(barOff, 3000);
            return;
        }
        reportPosition();
        finish();
    }

    /** hands the position back to the web page so "continue watching" gets the real stopping point */
    private void reportPosition() {
        if (isFinishing() && reported) return;
        long pos = 0, dur = 0;
        try { if (player != null) pos = player.getCurrentPosition(); } catch (Exception ignored) { }
        try { if (player != null) dur = player.getDuration(); } catch (Exception ignored) { }
        reported = true;
        try {
            Intent out = new Intent();
            out.putExtra("key", itemKey);
            out.putExtra("title", title);
            out.putExtra("url", url);
            out.putExtra("pos", pos);
            out.putExtra("dur", dur);
            setResult(RESULT_OK, out);
        } catch (Exception ignored) { }
    }

    /** keeps the screen on while something is actually playing, so the TV box screensaver never kicks in */
    private void keepAwake(final boolean on) {
        runOnUiThread(() -> {
            try {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Exception ignored) { }
        });
    }

    @Override protected void onStop() {
        super.onStop();
        reportPosition();
        keepAwake(false);
        if (player != null) player.pause();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        keepAwake(false);
        ui.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
    }
}

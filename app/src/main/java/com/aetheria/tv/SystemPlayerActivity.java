package com.aetheria.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.DisplayMetrics;
import android.util.Rational;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

/**
 * Second player, used for files the main player cannot read (for example some large MKV files).
 * It uses Android's own media player, so it has the same dock, lock and menu, with these limits:
 * no playlist (Previous and Next are off), and the sound effects use the same settings as the main player.
 */
public class SystemPlayerActivity extends Activity {

    static final String EXTRA_URI = "uri";
    static final String EXTRA_POS = "pos";
    private static final String RESUME_PREFS = "aeth-resume";
    private static final String SOUND_PREFS = "aet_audio";
    private static final float[] SPEEDS = {0.5f, 1f, 1.25f, 1.5f, 2f};
    private static final int[] SKIP_SEC = {5, 10, 30};
    private static final String[] FIT_NAMES = {"Fit (whole picture)", "Fill (no black bars)"};
    private static final float[] BOOST = {1f, 1.5f, 2f};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private SurfaceView surface;
    private MediaPlayer mp;
    private ParcelFileDescriptor pfd;
    private Uri uri;
    private long startPos;
    private boolean prepared, scrubbing, menuOpen, locked, inPip;
    private int skipIdx = 1, speedIdx = 1, fitIdx = 0, rotIdx = 0, soundIdx = 0, eqIdx = 0;
    private int audioSel = -1, subSel = -1, openIdx = -1, menuSide;
    private long lastSave;

    private TextView loadingText, subText, posText, remText, playBtn, menuBtn, lockBtn;
    private SeekBar seek;
    private LinearLayout bottomPanel, dropPanel;
    private FrameLayout menuSquare;
    private ScrollView dropScroll;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            if (System.currentTimeMillis() - lastSave > 5000) savePosition();
            handler.postDelayed(this, 500);
        }
    };
    private final Runnable hideUi = new Runnable() {
        @Override
        public void run() {
            if (!menuOpen && mp != null && mp.isPlaying()) setUiVisible(false);
        }
    };
    private final Runnable hideMenuRun = new Runnable() {
        @Override
        public void run() {
            hideMenu();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        uri = Uri.parse(getIntent().getStringExtra(EXTRA_URI));
        startPos = getIntent().getLongExtra(EXTRA_POS, 0);
        SharedPreferences sp = getSharedPreferences(SOUND_PREFS, MODE_PRIVATE);
        skipIdx = sp.getInt("skipIdx", 1) % SKIP_SEC.length;
        soundIdx = sp.getInt("sound", 0);
        eqIdx = sp.getInt("eq", 0);
        SoundFx.preset = eqIdx;
        SoundFx.width = soundIdx == 1 ? 0.6f : soundIdx == 2 ? 1f : 0f;

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        setContentView(root);
        buildSurface();
        buildControls();
        openFile();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable glass() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x9A0B1424);
        g.setCornerRadius(dp(20));
        g.setStroke(dp(1), 0x66FFFFFF);
        return g;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private void buildSurface() {
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder h) {
                if (mp != null) mp.setDisplay(h);
            }

            @Override
            public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder h) {
                if (mp != null) mp.setDisplay(null);
            }
        });
        surface.setOnClickListener(v -> onScreenTap());
        subText = text("", 18, 0xFFFFFFFF);
        subText.setGravity(Gravity.CENTER);
        subText.setBackgroundColor(0x88000000);
        subText.setPadding(dp(8), dp(4), dp(8), dp(4));
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sl.bottomMargin = dp(170);
        root.addView(subText, sl);
    }

    private void buildControls() {
        lockBtn = text("🔓", 20, 0xFFFFFFFF);
        lockBtn.setBackground(glass());
        lockBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        lockBtn.setOnClickListener(v -> toggleLock());
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        ll.setMargins(dp(12), dp(12), dp(12), dp(12));
        root.addView(lockBtn, ll);

        bottomPanel = new LinearLayout(this);
        bottomPanel.setOrientation(LinearLayout.VERTICAL);
        bottomPanel.setPadding(dp(12), 0, dp(12), dp(10));

        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        posText = text("0:00", 12, 0xFFFFFFFF);
        remText = text("-0:00", 12, 0xFFFFFFFF);
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                scrubbing = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                scrubbing = false;
                if (prepared) mp.seekTo((int) ((long) sb.getProgress() * mp.getDuration() / 1000));
            }
        });
        line.addView(posText);
        line.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(remText);
        bottomPanel.addView(line);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setBackground(glass());
        dock.setPadding(dp(4), dp(6), dp(4), dp(6));
        String skip = SKIP_SEC[skipIdx] + " s";
        String[][] items = {{"⏮", "Previous"}, {"⏪", "-" + skip}, {"▶", "Play"}, {"⏩", "+" + skip},
                {"⏭", "Next"}, {"🔊", "Volume"}, {"⟳", "Rotate"}, {"⤓", "Minimize"}};
        for (int i = 0; i < items.length; i++) {
            final int which = i;
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView icon = text(items[i][0], 18, 0xFFFFFFFF);
            icon.setGravity(Gravity.CENTER);
            TextView note = text(items[i][1], 9, 0xFFBFD8E6);
            note.setGravity(Gravity.CENTER);
            col.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(30)));
            col.addView(note, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
            if (which == 2) playBtn = icon;
            col.setOnClickListener(v -> dockAction(which));
            dock.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        row.addView(dock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        menuBtn = text("☰", 22, 0xFFFFFFFF);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setBackground(glass());
        menuBtn.setOnClickListener(v -> toggleMenu());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(46), dp(46));
        mlp.leftMargin = dp(8);
        row.addView(menuBtn, mlp);
        bottomPanel.addView(row);
        root.addView(bottomPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        DisplayMetrics dm = getResources().getDisplayMetrics();
        menuSide = Math.min(dp(280), (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.72f));
        menuSquare = new FrameLayout(this);
        menuSquare.setBackground(glass());
        menuSquare.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        String[][] tiles = {{"🎭", "Sound"}, {"🎛", "Equalizer"}, {"🎙", "Clear voice"},
                {"⤢", "Fit"}, {"⏩", "Speed"}, {"🌐", "Language"}, {"💬", "Subtitles"},
                {"ℹ", "Info"}, {"✕", "Close"}};
        for (int r = 0; r < 3; r++) {
            LinearLayout rowL = new LinearLayout(this);
            for (int c = 0; c < 3; c++) {
                final int idx = r * 3 + c;
                TextView tile = text(tiles[idx][0] + "\n" + tiles[idx][1], 13, 0xFFFFFFFF);
                tile.setGravity(Gravity.CENTER);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0x33FFFFFF);
                bg.setCornerRadius(dp(14));
                tile.setBackground(bg);
                tile.setOnClickListener(v -> onTile(idx));
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                tl.setMargins(dp(4), dp(4), dp(4), dp(4));
                rowL.addView(tile, tl);
            }
            grid.addView(rowL, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        menuSquare.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        menuSquare.setVisibility(View.GONE);
        root.addView(menuSquare, new FrameLayout.LayoutParams(menuSide, menuSide, Gravity.BOTTOM | Gravity.END));

        dropScroll = new ScrollView(this);
        dropScroll.setBackground(glass());
        dropScroll.setPadding(dp(8), dp(8), dp(8), dp(8));
        dropScroll.setScrollbarFadingEnabled(false);
        dropPanel = new LinearLayout(this);
        dropPanel.setOrientation(LinearLayout.VERTICAL);
        dropScroll.addView(dropPanel);
        dropScroll.setVisibility(View.GONE);
        root.addView(dropScroll, new FrameLayout.LayoutParams(
                Math.min(dp(300), (int) (dm.widthPixels * 0.8f)), Math.min(dp(420), (int) (dm.heightPixels * 0.7f)),
                Gravity.CENTER));
    }

    private void openFile() {
        try {
            pfd = getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) throw new IOException("the phone gave no file");
            mp = new MediaPlayer();
            mp.setDataSource(pfd.getFileDescriptor());
            if (surface.getHolder().getSurface().isValid()) mp.setDisplay(surface.getHolder());
            mp.setOnVideoSizeChangedListener((p, w, h) -> applyFit());
            mp.setOnPreparedListener(p -> {
                prepared = true;
                applyFit();
                if (startPos > 5000) p.seekTo((int) startPos);
                p.start();
                SoundFx.sessionId = p.getAudioSessionId();
                SoundFx.apply();
                SoundFx.gain = BOOST[0];
                updatePlayBtn();
                setUiVisible(true);
                handler.post(tick);
            });
            mp.setOnCompletionListener(p -> updatePlayBtn());
            mp.setOnTimedTextListener((p, t) -> subText.setText(t != null && t.getText() != null ? t.getText() : ""));
            mp.setOnErrorListener((p, what, extra) -> true);   // no message
            mp.prepareAsync();
        } catch (IOException | RuntimeException e) {
            finish();   // no message: nothing else to try
        }
    }

    private void applyFit() {
        if (mp == null || surface == null) return;
        int w = mp.getVideoWidth(), h = mp.getVideoHeight();
        int pw = root.getWidth(), ph = root.getHeight();
        if (w <= 0 || h <= 0 || pw <= 0 || ph <= 0) return;
        float s = fitIdx == 0 ? Math.min(pw / (float) w, ph / (float) h) : Math.max(pw / (float) w, ph / (float) h);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(w * s), Math.round(h * s), Gravity.CENTER);
        surface.setLayoutParams(lp);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        root.post(this::applyFit);
    }

    private void onScreenTap() {
        if (menuOpen) {
            hideMenu();
            return;
        }
        if (locked) {
            // While locked, a tap shows the lock for 3 seconds only
            lockBtn.setVisibility(View.VISIBLE);
            handler.postDelayed(() -> lockBtn.setVisibility(View.GONE), 3000);
            return;
        }
        setUiVisible(!(bottomPanel.getVisibility() == View.VISIBLE));
    }

    /** Playing: the controls hide after 5 seconds. Paused: they stay until tapped. */
    private void setUiVisible(boolean on) {
        boolean show = on && !inPip;
        bottomPanel.setVisibility(show && !locked ? View.VISIBLE : View.GONE);
        lockBtn.setVisibility(show || locked ? View.VISIBLE : View.GONE);
        handler.removeCallbacks(hideUi);
        if (show && !menuOpen && mp != null && mp.isPlaying()) handler.postDelayed(hideUi, 5000);
    }

    private void toggleLock() {
        locked = !locked;
        lockBtn.setText(locked ? "🔒" : "🔓");
        if (locked) {
            hideMenu();
            bottomPanel.setVisibility(View.GONE);
        } else {
            setUiVisible(true);
        }
    }

    private void updatePlayBtn() {
        if (playBtn != null) playBtn.setText(mp != null && mp.isPlaying() ? "⏸" : "▶");
    }

    private void updateProgress() {
        if (!prepared || scrubbing) return;
        long dur = mp.getDuration(), pos = mp.getCurrentPosition();
        posText.setText(fmt(pos));
        if (dur > 0) {
            seek.setProgress((int) (pos * 1000 / dur));
            remText.setText("-" + fmt(Math.max(0, dur - pos)));
        }
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%d:%02d", m, sec);
    }

    private void dockAction(int which) {
        if (locked || !prepared) return;
        switch (which) {
            case 0:
            case 4:
                Toast.makeText(this, "No playlist in this player", Toast.LENGTH_SHORT).show();
                break;
            case 1:
                seekBy(-SKIP_SEC[skipIdx] * 1000);
                break;
            case 2:
                togglePlay();
                break;
            case 3:
                seekBy(SKIP_SEC[skipIdx] * 1000);
                break;
            case 5:
                Toast.makeText(this, "Use the side volume keys", Toast.LENGTH_SHORT).show();
                break;
            case 6:
                rotIdx = (rotIdx + 1) % 3;
                setRequestedOrientation(rotIdx == 0 ? ActivityInfo.SCREEN_ORIENTATION_SENSOR
                        : rotIdx == 1 ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                break;
            default:
                minimize();
                break;
        }
        setUiVisible(true);
    }

    private void togglePlay() {
        if (mp.isPlaying()) mp.pause();
        else mp.start();
        updatePlayBtn();
    }

    private void seekBy(int ms) {
        long dur = mp.getDuration();
        long pos = mp.getCurrentPosition() + ms;
        mp.seekTo((int) Math.max(0, dur > 0 ? Math.min(pos, dur) : pos));
    }

    private void minimize() {
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "Mini window needs Android 8 or newer", Toast.LENGTH_SHORT).show();
            return;
        }
        Rational ratio = new Rational(16, 9);
        try {
            int w = mp != null ? mp.getVideoWidth() : 0, h = mp != null ? mp.getVideoHeight() : 0;
            if (w > 0 && h > 0) {
                float r = w / (float) h;
                ratio = r > 2.38f ? new Rational(238, 100) : r < 0.42f ? new Rational(42, 100) : new Rational(w, h);
            }
            enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(ratio).build());
        } catch (RuntimeException e) {
            Toast.makeText(this, "Mini window could not start", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean on) {
        inPip = on;
        bottomPanel.setVisibility(on ? View.GONE : View.VISIBLE);
        lockBtn.setVisibility(on ? View.GONE : View.VISIBLE);
    }

    private void toggleMenu() {
        if (menuOpen) hideMenu();
        else showMenu();
    }

    private void showMenu() {
        if (locked) return;
        menuOpen = true;
        FrameLayout.LayoutParams sl = (FrameLayout.LayoutParams) menuSquare.getLayoutParams();
        sl.rightMargin = dp(12);
        sl.bottomMargin = (bottomPanel.getHeight() > 0 ? bottomPanel.getHeight() : dp(96)) + dp(10);
        menuSquare.setLayoutParams(sl);
        menuSquare.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideUi);
        scheduleMenuHide();
    }

    private void hideMenu() {
        menuOpen = false;
        menuSquare.setVisibility(View.GONE);
        dropScroll.setVisibility(View.GONE);
        openIdx = -1;
        handler.removeCallbacks(hideMenuRun);
        setUiVisible(true);
    }

    private void scheduleMenuHide() {
        handler.removeCallbacks(hideMenuRun);
        handler.postDelayed(hideMenuRun, 5000);
    }

    private void onTile(int idx) {
        scheduleMenuHide();
        if (idx == 8) {
            hideMenu();
            return;
        }
        if (idx == 7) {
            hideMenu();
            showInfo();
            return;
        }
        openIdx = idx;
        menuSquare.setVisibility(View.GONE);
        buildDropdown(idx);
        dropScroll.setVisibility(View.VISIBLE);
    }

    private void ddRow(String label, boolean selected, Runnable action) {
        TextView t = text(label, 14, 0xFFFFFFFF);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? 0x6638BDF8 : 0x33FFFFFF);
        bg.setCornerRadius(dp(10));
        t.setBackground(bg);
        t.setOnClickListener(v -> {
            action.run();
            scheduleMenuHide();
            if (openIdx >= 0) buildDropdown(openIdx);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        dropPanel.addView(t, lp);
    }

    private void ddHeader(String s) {
        TextView t = text(s, 12, 0xFFBFD8E6);
        t.setPadding(dp(4), dp(10), dp(4), dp(2));
        dropPanel.addView(t);
    }

    private void buildDropdown(int idx) {
        dropPanel.removeAllViews();
        SharedPreferences sp = getSharedPreferences(SOUND_PREFS, MODE_PRIVATE);
        switch (idx) {
            case 0: {   // Sound: mode and volume boost
                ddHeader("🔊 Sound mode");
                String[] names = {"Normal", "Surround", "360"};
                for (int k = 0; k < names.length; k++) {
                    final int pick = k;
                    ddRow((pick == soundIdx ? "✓ " : "    ") + names[k], pick == soundIdx, () -> {
                        soundIdx = pick;
                        SoundFx.width = pick == 1 ? 0.6f : pick == 2 ? 1f : 0f;
                        SoundFx.apply();
                        sp.edit().putInt("sound", pick).apply();
                    });
                }
                ddHeader("🔈 Volume boost");
                int bi = 0;
                for (int k = 0; k < BOOST.length; k++) if (Math.abs(SoundFx.gain - BOOST[k]) < 0.01f) bi = k;
                int cur = bi;
                ddRow("Boost: " + Math.round(BOOST[cur] * 100) + "% (tap to change)", false, () -> {
                    int next = (cur + 1) % BOOST.length;
                    SoundFx.gain = BOOST[next];
                    SoundFx.apply();
                });
                break;
            }
            case 1: {   // Equalizer
                for (int k = 0; k < SoundFx.PRESET_NAMES.length; k++) {
                    final int pick = k;
                    ddRow((pick == eqIdx ? "✓ " : "    ") + SoundFx.PRESET_NAMES[k], pick == eqIdx, () -> {
                        eqIdx = pick;
                        SoundFx.preset = pick;
                        SoundFx.apply();
                        sp.edit().putInt("eq", pick).apply();
                    });
                }
                break;
            }
            case 2: {   // Clear voice
                boolean on = SoundFx.amount > 0f;
                ddRow(on ? "🎙 Clear voice: On (tap to turn off)" : "🎙 Clear voice: Off (tap to turn on)", false, () -> {
                    SoundFx.amount = on ? 0f : 1f;
                    SoundFx.apply();
                    sp.edit().putFloat("clearAmount", SoundFx.amount).apply();
                });
                break;
            }
            case 3: {   // Fit
                for (int k = 0; k < FIT_NAMES.length; k++) {
                    final int pick = k;
                    ddRow((pick == fitIdx ? "✓ " : "    ") + FIT_NAMES[k], pick == fitIdx, () -> {
                        fitIdx = pick;
                        applyFit();
                    });
                }
                break;
            }
            case 4: {   // Speed
                for (int k = 0; k < SPEEDS.length; k++) {
                    final int pick = k;
                    ddRow((pick == speedIdx ? "✓ " : "    ") + SPEEDS[k] + "×", pick == speedIdx, () -> {
                        speedIdx = pick;
                        try {
                            mp.setPlaybackParams(new PlaybackParams().setSpeed(SPEEDS[pick]));
                        } catch (RuntimeException ignored) {
                        }
                    });
                }
                break;
            }
            case 5: {   // Audio language
                addTrackRows(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                break;
            }
            case 6: {   // Subtitles
                boolean off = subSel < 0;
                ddRow((off ? "✓ " : "    ") + "Off", off, () -> {
                    if (subSel >= 0) mp.deselectTrack(subSel);
                    subSel = -1;
                    subText.setText("");
                });
                addTrackRows(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
                break;
            }
            default:
                break;
        }
        dropScroll.setVisibility(View.VISIBLE);
    }

    private void addTrackRows(int type) {
        MediaPlayer.TrackInfo[] infos;
        try {
            infos = mp.getTrackInfo();
        } catch (RuntimeException e) {
            infos = new MediaPlayer.TrackInfo[0];
        }
        int n = 0;
        for (int i = 0; i < infos.length; i++) {
            if (infos[i].getTrackType() != type) continue;
            final int ti = i;
            String lang = infos[i].getLanguage();
            String name = lang == null || lang.isEmpty() || "und".equals(lang)
                    ? "Track " + (n + 1) : Locale.forLanguageTag(lang).getDisplayLanguage(Locale.getDefault());
            boolean sel = type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO ? audioSel == ti : subSel == ti;
            ddRow((sel ? "✓ " : "    ") + name, sel, () -> selectTrack(type, ti));
            n++;
        }
        if (n == 0) {
            ddRow(type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                    ? "No other audio tracks in this file" : "No subtitles built into this file", false, () -> { });
        }
    }

    private void selectTrack(int type, int idx) {
        try {
            if (type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                mp.selectTrack(idx);
                audioSel = idx;
            } else {
                if (subSel >= 0) mp.deselectTrack(subSel);
                mp.selectTrack(idx);
                subSel = idx;
            }
        } catch (RuntimeException e) {
            Toast.makeText(this, "This track cannot be chosen", Toast.LENGTH_SHORT).show();
        }
    }

    private void showInfo() {
        String size = "";
        if (pfd != null) size = "\nSize: " + (pfd.getStatSize() / (1024 * 1024)) + " MB";
        new AlertDialog.Builder(this)
                .setTitle("File properties")
                .setMessage("Name: " + uri.getLastPathSegment()
                        + "\nLength: " + (mp != null && prepared ? fmt(mp.getDuration()) : "-")
                        + "\nVideo: " + (mp != null ? mp.getVideoWidth() + " × " + mp.getVideoHeight() : "-")
                        + size + "\nPlayer: Android media player")
                .setPositiveButton("OK", null)
                .show();
    }

    private void savePosition() {
        lastSave = System.currentTimeMillis();
        if (mp == null || !prepared) return;
        long dur = mp.getDuration(), pos = mp.getCurrentPosition();
        SharedPreferences.Editor ed = getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).edit();
        if (dur > 0 && pos >= dur - 5000) ed.remove(uri.toString());
        else if (pos > 5000) ed.putLong(uri.toString(), pos);
        ed.apply();
    }

    @Override
    protected void onPause() {
        super.onPause();
        savePosition();
        if (mp != null && !inPip && mp.isPlaying()) mp.pause();
        updatePlayBtn();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        savePosition();
        SoundFx.sessionId = 0;
        if (mp != null) {
            try {
                mp.release();
            } catch (RuntimeException ignored) {
            }
            mp = null;
        }
        if (pfd != null) {
            try {
                pfd.close();
            } catch (IOException ignored) {
            }
        }
        super.onDestroy();
    }
}

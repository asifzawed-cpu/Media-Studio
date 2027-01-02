package com.aetheria.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.Manifest;
import android.content.ComponentName;
import android.text.InputType;
import android.widget.EditText;
import android.content.Context;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import android.app.PendingIntent;
import android.app.RemoteAction;
import android.graphics.drawable.Icon;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.media3.ui.PlayerView;
import java.util.ArrayList;
import java.util.Collections;
import android.content.res.AssetFileDescriptor;
import android.util.DisplayMetrics;
import android.widget.SeekBar;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Locale;

/**
 * Built-in video player (Media3 / ExoPlayer) for formats the WebView cannot play, such as MKV.
 *   swipe left/right  = back / forward 30 s (a longer swipe = 1 min)
 *   swipe up/down in the central 80% of the screen = brightness (left half) / volume (right half)
 *   ⏭ / 🔁 / 🔂 (next to the total time) = auto next, loop this folder, loop this file
 *   tap = show or hide controls
 *   🔒 = lock the screen (touch is ignored until 🔒 is tapped again)
 *   ⛶ / ▭ / ⇔ (next to the total time) = Fill / Fit / Stretch, one tap cycles
 *   ⧉ (top right) = minimize: video becomes a small window over other apps; audio keeps playing in the background
 *   ▶ / ❚❚ (centre) = play or pause
 *   ℹ  = file properties
 * Leaving the app while a video plays also minimizes it; tap the small window to return to full screen.
 */
public class PlayerActivity extends Activity {

    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_AUDIO = "audio";
    public static final String EXTRA_URIS = "uris";
    public static final String EXTRA_INDEX = "index";
    private static final String[] REPEAT_ICONS = {"⏭", "🔁", "🔂"};
    private static final String[] REPEAT_NAMES = {"Auto next: plays the next file", "Loop: repeats this folder", "Loop: repeats this file"};
    private static final int[] REPEAT_MODES = {Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE};

    private static final int[] FIT_MODES = {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_FILL
    };
    private static final String[] FIT_ICONS = {"⛶", "▭", "⇔"};
    private static final String[] FIT_NAMES = {"Fill screen", "Fit (original shape)", "Stretch"};
    private static final String[] ROT_ICONS = {"🔄", "⟷", "⬍"};
    private static final String[] ROT_NAMES = {"Auto rotate", "Landscape lock", "Portrait lock"};
    private static final int[] ROT_ORIENT = {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    };

    private Player player;
    private MediaController controller;
    private TextView centerBtn;
    private PlayerView playerView;
    private TextView hint;
    private TextView lockBtn;
    private TextView minBtn;
    private TextView infoBtn;
    private TextView fitBtn;
    private int fitIndex = 0;
    private TextView rotBtn;
    private int rotIdx = 0;
    private TextView repeatBtn;
    private int repeatIdx = 0;
    private String[] playlist;
    private int playIndex = 0;
    private boolean inPip = false;
    private static final String RESUME_PREFS = "aeth-resume";
    private static final long SAVE_EVERY_MS = 5000;
    private boolean lowBatteryWarned = false;
    private long resumeFrom = 0;
    private static final String PIP_ACTION = "com.aetheria.tv.PIP_ACTION";
    private static final int[] SKIP_SEC = {5, 10, 30};
    private int skipIdx = 1;                 // skip amount for the picture-in-picture buttons, default 10 s
    private LinearLayout resumeCard;
    private TextView resumeText;
    private final Runnable hideResume = new Runnable() {
        @Override
        public void run() {
            if (resumeCard != null) resumeCard.setVisibility(View.GONE);
        }
    };
    /** Buttons on the picture-in-picture window: back, play or pause, forward. */
    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (player == null) return;
            String which = intent.getStringExtra("which");
            if ("back".equals(which)) seekBy(-skipMs());
            else if ("fwd".equals(which)) seekBy(skipMs());
            else if ("play".equals(which)) {
                if (player.isPlaying()) player.pause();
                else player.play();
            }
            refreshPip();
        }
    };
    private final Runnable saveTicker = new Runnable() {
        @Override
        public void run() {
            savePosition();
            checkBattery();
            handler.postDelayed(this, SAVE_EVERY_MS);
        }
    };
    private final Runnable hideChipsRunnable = new Runnable() {
        @Override
        public void run() {
            if (!menuOpen) showChips(false);
        }
    };
    private AudioManager audio;
    private Uri mediaUri;
    private boolean locked = false;
    private boolean isAudio = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideHint = new Runnable() {
        @Override
        public void run() {
            hint.setVisibility(View.GONE);
        }
    };

    // gesture state
    private float downX, downY, startBright, startVol, startLevel;
    private LinearLayout volPop;
    private SwipeBar volBar, clearBar;
    private TextView volVal, volNote, clearBtn;
    private float lastClearAmount = 1f;
    // menu and stickers
    private FrameLayout stickerLayer;
    private TextView menuBtn, stickerToggleRow, stickerTimeRow, eqRow, soundRow;
    private LinearLayout menuPanel;
    private ScrollView menuScroll;
    private LinearLayout glassBar;
    // bottom panel, dock, menu square and dropdown, screen share
    private LinearLayout bottomPanel, dockRot, dropPanel;
    private TextView posText, remText, dockPlay;
    private SeekBar seek;
    private boolean uiVisible = true, menuOpen, scrubbing;
    private LinearLayout menuSquare;
    private ScrollView dropScroll;
    private int menuSide, openIdx = -1, playSpeedIdx = 1;
    private static final float[] SPEEDS = {0.5f, 1f, 1.25f, 1.5f, 2f};
    private ServerSocket shareServer;
    private volatile boolean sharing;
    private final List<String> shareList = new ArrayList<>();
    private TextView shareBtn;
    private TextView askBtn;
    private FrameLayout playerRoot;
    private android.view.View askSheet;
    private TextView titleText, clockText;   // file name and clock at the top; the clock toggles 12 / 24 hour
    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            handler.postDelayed(this, 15000);
        }
    };
    private boolean stickersOn = true, swallowTouch;
    private int stickerSecIdx = 1, eqIdx = 0, soundIdx = 0;
    private static final int[] STICKER_SEC = {3, 5, 10, 0};     // 0 = stay
    private static final String[] SOUND_NAMES = {"Normal", "Surround", "360"};
    private final Runnable hideMenuRun = new Runnable() {
        @Override
        public void run() {
            hideMenu();
        }
    };
    private float volumeLevel = 0.8f;   // the whole level, 0 to 3 (1 = 100%): the phone's volume up to 100%, then the boost
    private final Runnable hideVolPop = new Runnable() {
        @Override
        public void run() {
            volPop.setVisibility(View.GONE);
        }
    };
    private int maxVol = 1;
    private boolean moved;
    private int zone; // 1 = brightness, 2 = volume, 0 = none
    private String mode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemBars();

        playlist = getIntent().getStringArrayExtra(EXTRA_URIS);
        playIndex = getIntent().getIntExtra(EXTRA_INDEX, 0);
        String uriStr = getIntent().getStringExtra(EXTRA_URI);
        if (playlist != null && playlist.length > 0) {
            playIndex = Math.max(0, Math.min(playIndex, playlist.length - 1));
            uriStr = playlist[playIndex];
        }
        if (uriStr == null || uriStr.isEmpty()) {
            finish();
            return;
        }
        mediaUri = Uri.parse(uriStr);
        isAudio = getIntent().getBooleanExtra(EXTRA_AUDIO, false) || looksLikeAudio(mediaUri);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        maxVol = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        // Start at the last used volume, never below 20% (the first time: the phone's own volume)
        float lastVol = getSharedPreferences("aet_audio", MODE_PRIVATE).getFloat("volume",
                audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) maxVol);
        volumeLevel = Math.max(0.2f, Math.min(2f, lastVol));
        SoundFx.gain = Math.max(1f, volumeLevel);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(Math.min(1f, volumeLevel) * maxVol), 0);
        SoundFx.amount = getSharedPreferences("aet_audio", MODE_PRIVATE).getFloat("clearAmount", 0f);
        lastClearAmount = SoundFx.amount > 0 ? SoundFx.amount : 1f;
        WindowManager.LayoutParams startLp = getWindow().getAttributes();
        startLp.screenBrightness = 0.8f;
        getWindow().setAttributes(startLp);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 701);
        }

        FrameLayout root = new FrameLayout(this);
        playerRoot = root;

        playerView = new PlayerView(this);
        playerView.setControllerShowTimeoutMs(4000);
        playerView.setUseController(false);   // the bottom panel is ours now
        playerView.setResizeMode(FIT_MODES[fitIndex]);
        root.addView(playerView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        stickerLayer = new FrameLayout(this);   // movable stickers, above the picture
        root.addView(stickerLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // Child controls (play/pause, seek bar) still get their own taps; empty areas come here.
        playerView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                return onGesture(e);
            }
        });
        playerView.setControllerVisibilityListener(new PlayerView.ControllerVisibilityListener() {
            @Override
            public void onVisibilityChanged(int visibility) {
                handler.removeCallbacks(hideChipsRunnable);
                showChips(visibility == View.VISIBLE);
            }
        });
        applyAutoFit(getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT, false);

        hint = new TextView(this);
        hint.setTextColor(0xFFFFFFFF);
        hint.setTextSize(18);
        hint.setBackgroundColor(0x99000000);
        hint.setPadding(28, 14, 28, 14);
        hint.setVisibility(View.GONE);
        root.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        buildVolumePopup(root);
        buildMenu(root);

        lockBtn = makeChip("🔓", Gravity.TOP | Gravity.END);
        lockBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleLock();
            }
        });
        FrameLayout.LayoutParams lockLp = (FrameLayout.LayoutParams) lockBtn.getLayoutParams();
        lockLp.gravity = Gravity.TOP | Gravity.START;   // the lock sits in the top left corner
        lockLp.leftMargin = dp(12);
        lockLp.rightMargin = 0;
        root.addView(lockBtn);

        // ASRA question box for the player (next to the lock, top left)
        askBtn = makeChip("AI", Gravity.TOP | Gravity.END);
        askBtn.setOnClickListener(v -> showAskDialog());
        FrameLayout.LayoutParams askLp = (FrameLayout.LayoutParams) askBtn.getLayoutParams();
        askLp.gravity = Gravity.TOP | Gravity.END;
        askLp.setMargins(0, dp(24), dp(24), 0);   // top right
        root.addView(askBtn);

        // File name (top, between the corner buttons) and the clock under it
        titleText = new TextView(this);
        titleText.setText(displayNameOf(mediaUri));
        titleText.setSingleLine(true);
        titleText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        titleText.setTextColor(0xFFFFFFFF);
        titleText.setTextSize(15);
        titleText.setBackgroundColor(0x99000000);
        titleText.setPadding(20, 8, 20, 8);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        titleLp.setMargins(dp(96), dp(24), dp(110), 0);   // on the row with the lock, right of it
        titleText.setLayoutParams(titleLp);
        root.addView(titleText);

        clockText = new TextView(this);
        clockText.setTextColor(0xFFFFFFFF);
        clockText.setTextSize(15);
        clockText.setBackgroundColor(0x99000000);
        clockText.setPadding(20, 6, 20, 6);
        clockText.setOnClickListener(v -> toggleClockFormat());
        FrameLayout.LayoutParams clockLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        clockLp.setMargins(0, dp(84), 0, 0);   // centred under the title
        clockText.setLayoutParams(clockLp);
        root.addView(clockText);
        updateClock();
        handler.postDelayed(clockTick, 15000);

        minBtn = makeChip("⧉", Gravity.TOP | Gravity.END);   // minimize is in the glass bar
        minBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                minimizeOrBackground();
            }
        });

        infoBtn = makeChip("ℹ  Info", Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showProperties();
            }
        });
        // Big centre play / pause, one tap away (shown with the other icons)
        buildBottomUi(root);
        IntentFilter pf = new IntentFilter(PIP_ACTION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, pf, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, pf);
        showChips(true);

        setContentView(root);
        if (isAudio) {
            // Audio: same controls as video, without the picture-only options
            fitBtn.setVisibility(View.GONE);
            rotBtn.setVisibility(View.GONE);
            playerView.setBackgroundColor(0xFF0B1324);
        }

        connectToPlaybackService();
    }

    /** PlaybackService owns the player, so audio keeps playing with the screen off or the app closed. */
    private void connectToPlaybackService() {
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        var future = new MediaController.Builder(this, token).buildAsync();
        future.addListener(() -> {
            try {
                controller = future.get();
                onPlayerReady(controller);
            } catch (Exception e) {
                Toast.makeText(this, "Playback could not start", Toast.LENGTH_LONG).show();
                finish();
            }
        }, handler::post);
    }

    private void onPlayerReady(Player p) {
        player = p;
        playerView.setPlayer(player);
        applyRepeatMode();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) savePosition();
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                updateCenterButton();
                if (!isPlaying) {
                    savePosition();
                    showChips(true);                      // paused: stays until tapped
                }
                if (inPip) refreshPip();
                else if (uiVisible) showChips(true);      // playing: the 5 second timer restarts
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                // No message: the built-in player takes over from the same position
                if (!switchedEngine) {
                    switchedEngine = true;
                    openSystemPlayer();
                }
            }
        });
        // Resume where left off. If the service is already playing this file in the background, carry on.
        resumeFrom = getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).getLong(mediaUri.toString(), 0);
        MediaItem current = player.getCurrentMediaItem();
        boolean alreadyPlaying = current != null && mediaUri.toString().equals(current.mediaId);
        if (!alreadyPlaying) {
            List<MediaItem> items = new ArrayList<>();
            if (playlist != null) {
                for (String u : playlist) items.add(buildItem(u));
            } else {
                items.add(buildItem(mediaUri.toString()));
            }
            player.setMediaItems(items, playlist != null ? playIndex : 0, resumeFrom);
            player.prepare();
            player.play();
            if (resumeFrom > 5000) showResume(resumeFrom);
        }
        handler.postDelayed(saveTicker, SAVE_EVERY_MS);
        if (isAudio) showHint("🎵 " + queryDisplayName());
        updateCenterButton();
    }

    /** Adds the one-icon Fill / Fit / Stretch toggle right after the total time in the controller. */
    private void addFitButtonNextToTotalTime() {
        fitBtn = new TextView(this);
        fitBtn.setText(fitLabel());
        fitBtn.setTextSize(20);
        fitBtn.setTextColor(0xFFFFFFFF);
        fitBtn.setGravity(Gravity.CENTER);
        fitBtn.setPadding(18, 6, 18, 6);
        fitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fitIndex = (fitIndex + 1) % FIT_MODES.length;
                playerView.setResizeMode(FIT_MODES[fitIndex]);
                fitBtn.setText(fitLabel());
                showHint(FIT_NAMES[fitIndex]);
            }
        });
    }

    /** One-icon rotate: Auto, Landscape lock, Portrait lock. */
    private void addRotateButtonNextToTotalTime() {
        rotBtn = new TextView(this);
        rotBtn.setText(rotLabel());
        rotBtn.setTextSize(20);
        rotBtn.setTextColor(0xFFFFFFFF);
        rotBtn.setGravity(Gravity.CENTER);
        rotBtn.setPadding(18, 6, 18, 6);
        rotBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rotIdx = (rotIdx + 1) % ROT_ORIENT.length;
                setRequestedOrientation(ROT_ORIENT[rotIdx]);
                rotBtn.setText(rotLabel());
                showHint(ROT_NAMES[rotIdx]);
            }
        });
    }

    private String fitLabel() { return FIT_ICONS[fitIndex] + "  Fit: " + FIT_NAMES[fitIndex]; }
    private String rotLabel() { return ROT_ICONS[rotIdx] + "  " + ROT_NAMES[rotIdx]; }
    private String repeatLabel() { return REPEAT_ICONS[repeatIdx] + "  " + REPEAT_NAMES[repeatIdx]; }

    /** Old bottom-row helper (not used now). */
    private void addBottomTool(TextView v) {
        v.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        v.setTextSize(20);
        v.setPadding(18, 6, 18, 6);
        View duration = playerView.findViewById(androidx.media3.ui.R.id.exo_duration);
        if (duration != null && duration.getParent() instanceof ViewGroup) {
            ((ViewGroup) duration.getParent()).addView(v);
        }
    }

    /** Auto next (plays on through the folder), loop the folder, or loop this file. Remembered between opens. */
    private void addRepeatButtonNextToTotalTime() {
        repeatIdx = getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).getInt("repeat-mode", 0) % REPEAT_ICONS.length;
        repeatBtn = new TextView(this);
        repeatBtn.setText(repeatLabel());
        repeatBtn.setTextSize(20);
        repeatBtn.setTextColor(0xFFFFFFFF);
        repeatBtn.setGravity(Gravity.CENTER);
        repeatBtn.setPadding(18, 6, 18, 6);
        repeatBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                repeatIdx = (repeatIdx + 1) % REPEAT_ICONS.length;
                getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).edit().putInt("repeat-mode", repeatIdx).apply();
                applyRepeatMode();
                repeatBtn.setText(repeatLabel());
                showHint(REPEAT_NAMES[repeatIdx]);
            }
        });
    }

    private void applyRepeatMode() {
        if (player != null) player.setRepeatMode(REPEAT_MODES[repeatIdx]);
    }

    private boolean switchedEngine = false;

    /** Opens the file in the built-in player (Android's own media player) from the same position. */
    private void openSystemPlayer() {
        if (mediaUri == null) return;
        long pos = player != null ? Math.max(0, player.getCurrentPosition()) : 0;
        if (player != null) player.stop();
        Intent i = new Intent(this, SystemPlayerActivity.class)
                .putExtra(SystemPlayerActivity.EXTRA_URI, mediaUri.toString())
                .putExtra(SystemPlayerActivity.EXTRA_POS, pos);
        startActivity(i);
        finish();
    }

    private static MediaItem buildItem(String uri) {
        return new MediaItem.Builder().setUri(Uri.parse(uri)).setMediaId(uri).build();
    }

    private boolean looksLikeAudio(Uri uri) {
        try {
            String mime = getContentResolver().getType(uri);
            if (mime != null && mime.startsWith("audio/")) return true;
        } catch (Exception ignored) {
        }
        return uri.toString().contains("/audio/");
    }

    /** The file that is playing now (auto next moves it on). */
    private String currentId() {
        MediaItem cur = player != null ? player.getCurrentMediaItem() : null;
        return cur != null && cur.mediaId != null && !cur.mediaId.isEmpty() ? cur.mediaId : mediaUri.toString();
    }

    /** Portrait: Fit so the whole picture shows. Landscape: Fill. The fit icon can still change it. */
    private void applyAutoFit(boolean portrait, boolean announce) {
        fitIndex = portrait ? 1 : 0;
        if (playerView != null) playerView.setResizeMode(FIT_MODES[fitIndex]);
        if (fitBtn != null) fitBtn.setText(fitLabel());
        if (announce) showHint(FIT_NAMES[fitIndex]);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyAutoFit(newConfig.orientation == Configuration.ORIENTATION_PORTRAIT, true);
    }

    /** Shows or hides the controls (playing line, dock, lock, screen share). Playing: they hide after 5 seconds. Paused: they stay until tapped. */
    private void showChips(boolean on) {
        boolean show = on && !inPip;
        uiVisible = show;
        boolean ui = show && !locked;
        if (bottomPanel != null) bottomPanel.setVisibility(ui ? View.VISIBLE : View.GONE);
        if (askBtn != null) askBtn.setVisibility(ui ? View.VISIBLE : View.GONE);
        lockBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        if (titleText != null) titleText.setVisibility(show ? View.VISIBLE : View.GONE);
        if (clockText != null) clockText.setVisibility(show ? View.VISIBLE : View.GONE);
        handler.removeCallbacks(hideChipsRunnable);
        if (show && !menuOpen && player != null && player.isPlaying()) handler.postDelayed(hideChipsRunnable, 5000);
        if (!show && menuOpen) hideMenu();
    }

    private void updateCenterButton() {
        if (centerBtn != null) centerBtn.setText(player != null && player.isPlaying() ? "❚❚" : "▶");
        if (dockPlay != null) dockPlay.setText(player != null && player.isPlaying() ? "⏸" : "▶");
    }

    /** The file's name as the phone shows it (falls back to the last part of the address). */
    private String displayNameOf(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        }
        String seg = uri == null ? null : uri.getLastPathSegment();
        return seg == null || seg.isEmpty() ? "Video" : Uri.decode(seg);
    }

    private boolean clock24() {
        return getSharedPreferences("aet_player", MODE_PRIVATE).getBoolean("clock24", false);
    }

    private void updateClock() {
        if (clockText == null) return;
        clockText.setText(new java.text.SimpleDateFormat(clock24() ? "HH:mm" : "h:mm a", java.util.Locale.getDefault())
                .format(new java.util.Date()));
    }

    private void toggleClockFormat() {
        getSharedPreferences("aet_player", MODE_PRIVATE).edit().putBoolean("clock24", !clock24()).apply();
        updateClock();
    }

    private TextView makeChip(String text, int gravity) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(20);
        t.setTextColor(0xFFFFFFFF);
        t.setBackgroundColor(0x99000000);
        t.setGravity(Gravity.CENTER);
        t.setPadding(26, 14, 26, 14);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, gravity);
        lp.setMargins(24, 24, 24, 24);
        t.setLayoutParams(lp);
        return t;
    }

    private static float clampf(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Remembers the playback position for this file; forgets it once the video has finished. */
    private void savePosition() {
        if (player == null || mediaUri == null) return;
        try {
            long dur = player.getDuration();
            long pos = player.getCurrentPosition();
            SharedPreferences.Editor ed = getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).edit();
            if (dur > 0 && pos >= dur - 5000) ed.remove(currentId());
            else if (pos > 5000) ed.putLong(currentId(), pos);
            ed.apply();
        } catch (Exception ignored) {
        }
    }

    /** Saves the position and tells the viewer when the battery is low and not charging. */
    private void checkBattery() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            boolean charging = bm.isCharging();
            if (level > 0 && level <= 15 && !charging) {
                if (!lowBatteryWarned) {
                    lowBatteryWarned = true;
                    savePosition();
                    showHint("🔋 Battery low — position saved");
                }
            } else {
                lowBatteryWarned = false;
            }
        } catch (Exception ignored) {
        }
    }

    private static String formatTime(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    private void showHint(String text) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideHint);
        handler.postDelayed(hideHint, 1000);
    }

    private boolean onGesture(MotionEvent e) {
        if (swallowTouch) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) swallowTouch = false;
            return true;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && menuOpen) {
            hideMenu();                 // tap outside the menu: close it
            swallowTouch = true;
            return true;
        }
        View dv = getWindow().getDecorView();
        float w = Math.max(1, dv.getWidth());
        float h = Math.max(1, dv.getHeight());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (locked) return true;
                downX = e.getX();
                downY = e.getY();
                moved = false;
                mode = null;
                zone = gestureZone(downX, downY, w, h);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                startBright = lp.screenBrightness >= 0 ? lp.screenBrightness
                        : clampf(readSystemBrightness(), 0.01f, 1f);
                startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                startLevel = volumeLevel;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (locked) return true;
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (!moved && (Math.abs(dx) > 20 || Math.abs(dy) > 20)) moved = true;
                if (!moved) return true;
                if (mode == null) mode = Math.abs(dy) > Math.abs(dx) ? "vert" : "horiz";
                if ("vert".equals(mode)) {
                    float delta = (downY - e.getY()) / (h * 0.6f);   // swipe up = more
                    if (zone == 1) {
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.screenBrightness = clampf(startBright + delta, 0.01f, 1f);
                        getWindow().setAttributes(lp);
                        showHint("☀ Brightness " + Math.round(lp.screenBrightness * 100) + "%");
                    } else if (zone == 2) {
                        // 0 to 200%: the phone's volume goes first, then the boost above 100%
                        setVolumeLevel(clampf(startLevel + delta * 2f, 0f, 2f));
                        showVolume();
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (locked) {
                    showHint("🔒 Locked — tap 🔒 to unlock");
                    showChips(true);
                    handler.removeCallbacks(hideChipsRunnable);
                    handler.postDelayed(hideChipsRunnable, 3000);
                    return true;
                }
                if (!moved) {
                    // A tap anywhere on the screen pauses (controls stay, "Paused") or plays (controls hide, "Played")
                    if (player != null && player.isPlaying()) {
                        player.pause();
                        showHint("⏸ Paused");
                        showChips(true);
                    } else if (player != null) {
                        player.play();
                        showHint("▶ Played");
                        showChips(false);
                    }
                    return true;
                }
                if ("horiz".equals(mode)) {
                    float dx = e.getX() - downX;
                    float adx = Math.abs(dx);
                    if (adx >= w / 3f) seekBy(dx > 0 ? 60000 : -60000);
                    else if (adx >= 60) seekBy(dx > 0 ? 30000 : -30000);
                }
                return true;
            }
            default:
                return true;
        }
    }

    /** Level 0 to 3 (1 = 100%). Up to 100% the phone's volume moves; above it the phone is at its maximum and the boost grows. */
    private void setVolumeLevel(float level) {
        volumeLevel = level;
        if (level <= 1f) {
            SoundFx.gain = 1f;
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(level * maxVol), 0);
        } else {
            SoundFx.gain = level;
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0);
        }
        getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putFloat("volume", level).apply();
        SoundFx.apply();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static float soundWidth(int idx) {
        return idx == 1 ? 0.6f : idx == 2 ? 1f : 0f;
    }

    /** The bottom panel: the playing line (position left, remaining time right), the glass dock in the middle, and ☰ at the right. */
    private void buildBottomUi(FrameLayout root) {
        bottomPanel = new LinearLayout(this);
        bottomPanel.setOrientation(LinearLayout.VERTICAL);
        bottomPanel.setPadding(dp(12), 0, dp(12), dp(10));

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        posText = timeText("0:00");
        remText = timeText("-0:00");
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser && player != null && player.getDuration() > 0) {
                    posText.setText(formatTime(p * player.getDuration() / 1000));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                scrubbing = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                scrubbing = false;
                if (player != null && player.getDuration() > 0) {
                    player.seekTo(sb.getProgress() * player.getDuration() / 1000);
                }
            }
        });
        line.addView(posText);
        line.addView(seek, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(remText);
        bottomPanel.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER);
        dock.setBackground(glassPanel());
        dock.setElevation(dp(14));
        dock.setPadding(dp(4), dp(6), dp(4), dp(6));
        String[][] items = {{"⏮", "Previous"}, {"⏪", "-5 s"}, {"▶", "Play"}, {"⏩", "+15 s"},
                {"⏭", "Next"}, {"🔊", "Volume"}, {"⟳", "Rotate"}, {"⤓", "Minimize"}};
        for (int i = 0; i < items.length; i++) {
            final int which = i;
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView icon = new TextView(this);
            icon.setText(items[i][0]);
            icon.setTextSize(18);
            icon.setTextColor(0xFFFFFFFF);
            icon.setGravity(Gravity.CENTER);
            TextView note = new TextView(this);
            note.setText(items[i][1]);
            note.setTextSize(9);
            note.setTextColor(0xFFBFD8E6);
            note.setGravity(Gravity.CENTER);
            col.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(30)));
            col.addView(note, new LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT));
            if (which == 2) dockPlay = icon;
            if (which == 6) dockRot = col;
            col.setOnClickListener(v -> dockAction(which));
            dock.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        row.addView(dock, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        menuBtn = new TextView(this);
        menuBtn.setText("☰");
        menuBtn.setTextSize(22);
        menuBtn.setTextColor(0xFFFFFFFF);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setBackground(glassPanel());
        menuBtn.setOnClickListener(v -> toggleMenu());
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        mLp.leftMargin = dp(8);
        row.addView(menuBtn, mLp);
        bottomPanel.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (isAudio && dockRot != null) dockRot.setVisibility(View.GONE);
        root.addView(bottomPanel, new FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        handler.post(progressRun);
    }

    private TextView timeText(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(0xFFFFFFFF);
        t.setPadding(dp(6), 0, dp(6), 0);
        return t;
    }

    private final Runnable progressRun = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            handler.postDelayed(this, 500);
        }
    };

    /** The playing line: position on the left, remaining time on the right. */
    private void updateProgress() {
        if (player == null || seek == null || scrubbing) return;
        long dur = player.getDuration();
        long pos = player.getCurrentPosition();
        posText.setText(formatTime(pos));
        if (dur <= 0) {
            remText.setText("");
            return;
        }
        seek.setProgress((int) (pos * 1000 / dur));
        remText.setText("-" + formatTime(Math.max(0, dur - pos)));
    }

    /** The dock: previous, back 5 s, play or pause, forward 15 s, next, volume, rotate, minimize. */
    private void dockAction(int which) {
        if (locked || player == null) return;
        switch (which) {
            case 0:
                player.seekToPrevious();
                break;
            case 1:
                seekBy(-5000);
                break;
            case 2:
                if (player.isPlaying()) player.pause();
                else player.play();
                break;
            case 3:
                seekBy(15000);
                break;
            case 4:
                player.seekToNext();
                break;
            case 5:
                showVolume();
                break;
            case 6:
                if (rotBtn != null) rotBtn.performClick();
                break;
            default:
                minimizeOrBackground();
                break;
        }
        showChips(true);
    }

    private void toggleMenu() {
        if (menuOpen) hideMenu();
        else showMenu();
    }

    private void showMenu() {
        if (locked) {
            showHint("🔒 Locked — tap 🔒 to unlock");
            return;
        }
        menuOpen = true;
        FrameLayout.LayoutParams sl = (FrameLayout.LayoutParams) menuSquare.getLayoutParams();
        sl.rightMargin = dp(12);
        sl.bottomMargin = (bottomPanel != null && bottomPanel.getHeight() > 0 ? bottomPanel.getHeight() : dp(96)) + dp(10);
        menuSquare.setLayoutParams(sl);
        menuSquare.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideChipsRunnable);
        scheduleMenuHide();
    }

    private void hideMenu() {
        menuOpen = false;
        if (menuSquare != null) menuSquare.setVisibility(View.GONE);
        if (dropScroll != null) dropScroll.setVisibility(View.GONE);
        openIdx = -1;
        handler.removeCallbacks(hideMenuRun);
        if (uiVisible && player != null && player.isPlaying()) {
            handler.removeCallbacks(hideChipsRunnable);
            handler.postDelayed(hideChipsRunnable, 5000);
        }
    }

    /** The menu closes 5 seconds after the last touch, or on a tap outside. */
    private void scheduleMenuHide() {
        handler.removeCallbacks(hideMenuRun);
        handler.postDelayed(hideMenuRun, 5000);
    }

    /** The menu: a square of glass in the middle with nine tiles. A tile opens its dropdown beside the square. */
    private void buildMenu(FrameLayout root) {
        SharedPreferences sp = getSharedPreferences("aet_audio", MODE_PRIVATE);
        eqIdx = sp.getInt("eq", 0);
        soundIdx = sp.getInt("sound", 0);
        stickerSecIdx = sp.getInt("stickerSec", 1);
        stickersOn = sp.getBoolean("stickersOn", true);
        skipIdx = sp.getInt("skipIdx", 1) % SKIP_SEC.length;
        SoundFx.preset = eqIdx;
        SoundFx.width = soundWidth(soundIdx);

        addFitButtonNextToTotalTime();
        addRotateButtonNextToTotalTime();
        addRepeatButtonNextToTotalTime();

        DisplayMetrics dm = getResources().getDisplayMetrics();
        menuSide = Math.min(dp(280), (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.72f));
        menuSquare = new LinearLayout(this);
        menuSquare.setOrientation(LinearLayout.VERTICAL);
        menuSquare.setBackground(glassPanel());
        menuSquare.setPadding(dp(8), dp(8), dp(8), dp(8));
        menuSquare.setOnTouchListener((v, e) -> {
            scheduleMenuHide();
            return false;
        });
        String[][] tiles = {{"🎭", "Stickers"}, {"🎛", "Equalizer"}, {"🔊", "Sound"},
                {"🎙", "Clear voice"}, {"⤢", "Fit"}, {"🔁", "Repeat"}, {"⏩", "Speed"},
                {"ℹ", "Info"}, {"✕", "Close"}};
        for (int r = 0; r < 3; r++) {
            LinearLayout rowL = new LinearLayout(this);
            rowL.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final int idx = r * 3 + c;
                TextView tile = new TextView(this);
                tile.setText(tiles[idx][0] + "\n" + tiles[idx][1]);
                tile.setTextSize(13);
                tile.setTextColor(0xFFFFFFFF);
                tile.setGravity(Gravity.CENTER);
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(0x33FFFFFF);
                bg.setCornerRadius(dp(14));
                tile.setBackground(bg);
                tile.setOnClickListener(v -> onTile(idx));
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                tl.setMargins(dp(4), dp(4), dp(4), dp(4));
                rowL.addView(tile, tl);
            }
            menuSquare.addView(rowL, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        root.addView(menuSquare, new FrameLayout.LayoutParams(menuSide, menuSide, Gravity.BOTTOM | Gravity.END));
        menuSquare.setVisibility(View.GONE);

        dropScroll = new ScrollView(this);
        dropScroll.setScrollbarFadingEnabled(false);             // the scroll bar stays visible
        dropScroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        dropScroll.setBackground(glassPanel());
        dropScroll.setPadding(dp(8), dp(8), dp(8), dp(8));
        dropPanel = new LinearLayout(this);
        dropPanel.setOrientation(LinearLayout.VERTICAL);
        dropScroll.addView(dropPanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        dropScroll.setOnTouchListener((v, e) -> {
            scheduleMenuHide();
            return false;
        });
        root.addView(dropScroll, new FrameLayout.LayoutParams(dp(220), dp(200), Gravity.TOP | Gravity.START));
        dropScroll.setVisibility(View.GONE);
    }

    private void onTile(int idx) {
        scheduleMenuHide();
        if (idx == 8) {
            hideMenu();
            return;
        }
        if (idx == 7) {
            hideMenu();
            showProperties();
            return;
        }
        openIdx = idx;
        menuSquare.setVisibility(View.GONE);      // the option's panel replaces the square
        buildDropdown(idx);
        positionDropdown();
        dropScroll.setVisibility(View.VISIBLE);
    }

    /** The chosen option's panel pops in the middle of the screen. */
    private void positionDropdown() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int ddW = Math.min(dp(300), (int) (dm.widthPixels * 0.8f));
        int ddH = Math.min(dp(420), (int) (dm.heightPixels * 0.7f));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ddW, ddH, Gravity.CENTER);
        dropScroll.setLayoutParams(lp);
    }

    private void refreshDropdown() {
        if (openIdx >= 0) buildDropdown(openIdx);
    }

    private void ddRow(String text, boolean selected, Runnable action) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(0xFFFFFFFF);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(selected ? 0x6638BDF8 : 0x33FFFFFF);
        bg.setCornerRadius(dp(10));
        t.setBackground(bg);
        t.setOnClickListener(v -> {
            action.run();
            scheduleMenuHide();
            refreshDropdown();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        dropPanel.addView(t, lp);
    }

    private void ddEmoji(LinearLayout parent, String text, Runnable action) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(v -> {
            action.run();
            scheduleMenuHide();
        });
        parent.addView(t, new LinearLayout.LayoutParams(0, dp(44), 1f));
    }

    /** The rows of one dropdown. */
    private void ddHeader(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(0xFFBFD8E6);
        t.setPadding(dp(4), dp(10), dp(4), dp(2));
        dropPanel.addView(t, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** One row per audio or subtitle track the file has; the chosen one is ticked. */
    private void addTrackRows(int type) {
        int n = 0;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                final int ti = i;
                Format f = g.getTrackFormat(i);
                boolean sel = g.isTrackSelected(i);
                ddRow((sel ? "✓ " : "    ") + trackName(f, n, type), sel, () -> {
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), ti))
                            .build());
                });
                n++;
            }
        }
        if (n == 0) {
            ddRow(type == C.TRACK_TYPE_AUDIO ? "No other audio tracks in this file" : "No subtitles in this file",
                    false, () -> { });
        }
    }

    private String trackName(Format f, int n, int type) {
        String name;
        if (f.language != null && !f.language.isEmpty() && !"und".equals(f.language)) {
            name = Locale.forLanguageTag(f.language).getDisplayLanguage(Locale.getDefault());
        } else if (f.label != null && !f.label.isEmpty()) {
            name = f.label;
        } else {
            name = "Track " + (n + 1);
        }
        if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) name += " · " + f.channelCount + " ch";
        return name;
    }

    private void buildDropdown(int idx) {
        dropPanel.removeAllViews();
        switch (idx) {
            case 0: {   // Stickers
                LinearLayout emojis = new LinearLayout(this);
                emojis.setOrientation(LinearLayout.HORIZONTAL);
                String[] gifs = {"stickers/talk.gif", "stickers/dance.gif", "stickers/laugh.gif", "stickers/party.gif"};
                for (String g : gifs) {
                    ImageView iv = new ImageView(this);
                    iv.setImageDrawable(stickerDrawable(g));
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setOnClickListener(v -> {
                        addStickerImage(g);
                        scheduleMenuHide();
                    });
                    emojis.addView(iv, new LinearLayout.LayoutParams(0, dp(44), 1f));
                }
                ddEmoji(emojis, "🥂", () -> addSticker("🥂", false));
                ddEmoji(emojis, "💬", this::askText);
                dropPanel.addView(emojis, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                ddRow(stickersOn ? "✨ Stickers: On (tap to turn off)" : "✨ Stickers: Off (tap to turn on)", false, () -> {
                    stickersOn = !stickersOn;
                    if (!stickersOn) stickerLayer.removeAllViews();
                    getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putBoolean("stickersOn", stickersOn).apply();
                });
                int sec = STICKER_SEC[stickerSecIdx];
                ddRow("⏱ Hide after: " + (sec == 0 ? "stay" : sec + " s") + " (tap to change)", false, () -> {
                    stickerSecIdx = (stickerSecIdx + 1) % STICKER_SEC.length;
                    getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putInt("stickerSec", stickerSecIdx).apply();
                });
                ddRow("🧹 Remove all stickers", false, () -> stickerLayer.removeAllViews());
                break;
            }
            case 1: {   // Equalizer
                for (int k = 0; k < SoundFx.PRESET_NAMES.length; k++) {
                    final int pick = k;
                    ddRow((pick == eqIdx ? "✓ " : "    ") + SoundFx.PRESET_NAMES[pick], pick == eqIdx, () -> {
                        eqIdx = pick;
                        SoundFx.preset = pick;
                        SoundFx.apply();
                        getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putInt("eq", pick).apply();
                    });
                }
                break;
            }
            case 2: {   // Sound: sound mode, audio language, subtitles
                ddHeader("🔊 Sound mode");
                String[] names = {"Normal", "Surround", "360"};
                for (int k = 0; k < names.length; k++) {
                    final int pick = k;
                    ddRow((pick == soundIdx ? "✓ " : "    ") + names[pick], pick == soundIdx, () -> {
                        soundIdx = pick;
                        SoundFx.width = soundWidth(pick);
                        SoundFx.apply();
                        getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putInt("sound", pick).apply();
                    });
                }
                ddHeader("🌐 Audio language");
                addTrackRows(C.TRACK_TYPE_AUDIO);
                ddHeader("💬 Subtitles");
                boolean textOff = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
                ddRow((textOff ? "✓ " : "    ") + "Off", textOff, () -> player.setTrackSelectionParameters(
                        player.getTrackSelectionParameters().buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()));
                addTrackRows(C.TRACK_TYPE_TEXT);
                break;
            }
            case 3: {   // Clear voice: on or off, and the strength by swiping
                ddRow(SoundFx.amount > 0f ? "🎙 Clear voice: On (tap to turn off)"
                        : "🎙 Clear voice: Off (tap to turn on)", false, this::toggleClear);
                final TextView lbl = new TextView(this);
                lbl.setTextColor(0xFFFFFFFF);
                lbl.setTextSize(13);
                lbl.setGravity(Gravity.CENTER);
                lbl.setText("Strength: " + Math.round(SoundFx.amount * 100f) + "%");
                dropPanel.addView(lbl, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                SwipeBar bar = new SwipeBar(this, SwipeBar.HORIZONTAL, 1f, v -> {
                    setClearAmount(v);
                    lbl.setText("Strength: " + Math.round(v * 100f) + "%");
                    scheduleMenuHide();
                });
                bar.setValue(SoundFx.amount);
                LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(28));
                bl.topMargin = dp(6);
                dropPanel.addView(bar, bl);
                break;
            }
            case 4: {   // Fit
                if (isAudio) ddRow("Fit is for video only", false, () -> { });
                else ddRow(fitLabel(), false, () -> fitBtn.performClick());
                break;
            }
            case 5: {   // Repeat
                ddRow(repeatLabel(), false, () -> repeatBtn.performClick());
                break;
            }
            case 6: {   // Speed
                for (int k = 0; k < SPEEDS.length; k++) {
                    final int pick = k;
                    String label = SPEEDS[pick] + "×";
                    ddRow((pick == playSpeedIdx ? "✓ " : "    ") + label, pick == playSpeedIdx, () -> {
                        playSpeedIdx = pick;
                        if (player != null) player.setPlaybackSpeed(SPEEDS[pick]);
                    });
                }
                ddRow("⏱ Skip amount: " + SKIP_SEC[skipIdx] + " s (tap to change)", false, () -> {
                    skipIdx = (skipIdx + 1) % SKIP_SEC.length;
                    getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putInt("skipIdx", skipIdx).apply();
                    refreshPip();
                });
                break;
            }
            default:
                break;
        }
    }

    /** Screen share: starts a small web server here. Another phone on the same Wi-Fi or on this phone's hotspot opens the address in a browser. */
    /** ASRA question box for the player: asks the saved provider and shows the answer. */
    // ASRA question box for the player: a letter panel from the bottom, like the folder-level ASRA letter
    private void showAskDialog() {
        if (askSheet != null || playerRoot == null) return;
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        wrap.setBackgroundColor(0x00000000);   // see-through: a tap outside closes the panel
        wrap.setOnClickListener(v -> closeAskSheet());

        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xF2081422);
        bg.setStroke(dp(1), 0xFF00F0FF);
        bg.setCornerRadii(new float[]{dp(18), dp(18), dp(18), dp(18), 0, 0, 0, 0});
        box.setBackground(bg);
        box.setPadding(dp(16), dp(12), dp(16), dp(16));
        box.setClickable(true);   // taps inside the panel do not close it

        android.widget.LinearLayout head = new android.widget.LinearLayout(this);
        head.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("❔ ASRA");
        title.setTextColor(0xFF00F0FF);
        title.setTextSize(16);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        head.addView(title, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextColor(0xFFFFFFFF);
        close.setTextSize(18);
        close.setPadding(dp(12), dp(4), dp(4), dp(4));
        close.setOnClickListener(v -> closeAskSheet());
        head.addView(close);
        box.addView(head);

        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("Ask how to play, trim or share this video");
        input.setTextColor(0xFFFFFFFF);
        input.setHintTextColor(0x88FFFFFF);
        input.setSingleLine(true);
        box.addView(input);

        final TextView answer = new TextView(this);
        answer.setTextColor(0xFFDDF8FF);
        answer.setTextSize(14);
        answer.setPadding(dp(4), dp(10), dp(4), dp(4));
        android.widget.ScrollView answerScroll = new android.widget.ScrollView(this);
        answerScroll.addView(answer);
        box.addView(answerScroll, new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));

        // Suggestion chips: tap one to ask it
        android.widget.LinearLayout chips = new android.widget.LinearLayout(this);
        chips.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        String[] suggestions = {"How to play", "Trim", "Share to TV", "Speed", "Volume", "Brightness"};
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(this);
        for (String sug : suggestions) {
            TextView c = new TextView(this);
            c.setText(sug);
            c.setTextColor(0xFF00F0FF);
            c.setTextSize(13);
            c.setPadding(dp(12), dp(6), dp(12), dp(6));
            android.graphics.drawable.GradientDrawable cb = new android.graphics.drawable.GradientDrawable();
            cb.setCornerRadius(dp(14));
            cb.setStroke(dp(1), 0x9900F0FF);
            c.setBackground(cb);
            android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, dp(8), 0);
            c.setLayoutParams(clp);
            c.setOnClickListener(v -> { input.setText(sug); runAskSheet(sug, answer); });
            chips.addView(c);
        }
        chipScroll.addView(chips);
        box.addView(chipScroll);

        TextView send = new TextView(this);
        send.setText("Ask");
        send.setTextColor(0xFF00F0FF);
        send.setTextSize(15);
        send.setGravity(Gravity.CENTER);
        send.setPadding(dp(12), dp(10), dp(12), dp(10));
        android.graphics.drawable.GradientDrawable sb = new android.graphics.drawable.GradientDrawable();
        sb.setCornerRadius(dp(12));
        sb.setStroke(dp(1), 0xFF00F0FF);
        send.setBackground(sb);
        android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(8), 0, 0);
        send.setLayoutParams(slp);
        send.setOnClickListener(v -> runAskSheet(input.getText().toString().trim(), answer));
        box.addView(send);

        // Panel sits under the AI shift button, top right
        int panelW = Math.min(dp(300), getResources().getDisplayMetrics().widthPixels - dp(32));
        android.widget.FrameLayout.LayoutParams blp = new android.widget.FrameLayout.LayoutParams(
                panelW, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        blp.setMargins(0, dp(84), dp(16), 0);
        wrap.addView(box, blp);
        playerRoot.addView(wrap, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        askSheet = wrap;
    }

    private void closeAskSheet() {
        if (askSheet != null && playerRoot != null) playerRoot.removeView(askSheet);
        askSheet = null;
    }

    private void runAskSheet(String q, TextView answerView) {
        if (q == null || q.isEmpty()) { answerView.setText("Type a question first."); return; }
        answerView.setText("Thinking...");
        AsraAsk.ask(this, "Video player",
                "Plays one video or photo full screen. Chips at the top: lock, ASRA, and share to the TV. Tap the screen to show the controls. Speed, brightness, volume and the clock are in the controls.",
                q, text -> answerView.setText(text));
    }

    private void toggleShare() {
        if (locked) {
            showHint("🔒 Locked — tap 🔒 to unlock");
            return;
        }
        if (sharing) {
            showShareDialog();
            return;
        }
        try {
            shareServer = new ServerSocket(8080);
        } catch (IOException e) {
            try {
                shareServer = new ServerSocket(0);
            } catch (IOException e2) {
                showHint("Sharing could not start");
                return;
            }
        }
        shareList.clear();
        if (playlist != null) {
            for (String u : playlist) shareList.add(u);   // the whole folder list
        } else {
            shareList.add(currentId());
        }
        sharing = true;
        final ServerSocket server = shareServer;
        new Thread(() -> {
            while (sharing) {
                try {
                    final Socket sock = server.accept();
                    new Thread(() -> serveShare(sock)).start();
                } catch (IOException e) {
                    break;
                }
            }
        }).start();
        showShareDialog();
    }

    private void stopShare() {
        sharing = false;
        try {
            if (shareServer != null) shareServer.close();
        } catch (IOException ignored) {
        }
        shareServer = null;
    }

    private void showShareDialog() {
        StringBuilder sb = new StringBuilder();
        int port = shareServer != null ? shareServer.getLocalPort() : 8080;
        for (String ip : localAddresses()) {
            sb.append("http://").append(ip).append(':').append(port).append('\n');
        }
        if (sb.length() == 0) {
            sb.append("No Wi-Fi or hotspot address found. Connect to Wi-Fi, or turn on this phone's hotspot.\n");
        }
        new AlertDialog.Builder(this)
                .setTitle("Share this video")
                .setMessage("On another phone on the same Wi-Fi, or connected to this phone's hotspot, open this address in its browser. The whole folder list is shared; pick a file on the page:\n\n"
                        + sb + "\nKeep this screen open while it plays.")
                .setPositiveButton("Stop sharing", (d, w) -> {
                    stopShare();
                    showHint("Sharing stopped");
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress()) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void serveShare(Socket sock) {
        try (Socket s = sock) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String first = in.readLine();
            if (first == null) return;
            String range = null, line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
            }
            OutputStream out = s.getOutputStream();
            if (first.startsWith("GET /media")) {
                int idx = playIndex;
                int q = first.indexOf("i=");
                if (q > 0) {
                    try {
                        idx = Integer.parseInt(first.substring(q + 2).split("[^0-9]")[0]);
                    } catch (NumberFormatException ignored) {
                    }
                }
                sendMedia(out, range, idx);
            } else {
                sendSharePage(out);
            }
            out.flush();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void sendSharePage(OutputStream out) throws IOException {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < shareList.size(); i++) {
            String name = Uri.parse(shareList.get(i)).getLastPathSegment();
            if (name == null) name = "File " + (i + 1);
            name = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            list.append("<li><a href='/media?i=").append(i).append("' style='color:#38bdf8'>")
                    .append(i == playIndex ? "▶ " : "").append(name).append("</a></li>");
        }
        String body = "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Aetheria</title></head><body style='margin:0;background:#000;color:#fff;font-family:sans-serif'>"
                + "<video src='/media?i=" + playIndex + "' controls playsinline style='width:100%;max-height:60vh;background:#000'></video>"
                + "<ul style='list-style:none;padding:8px;margin:0'>" + list + "</ul></body></html>";
        byte[] b = body.getBytes("UTF-8");
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        out.write(b);
    }

    /** Sends the video, with byte ranges so the other phone can seek. */
    private void sendMedia(OutputStream out, String range, int idx) throws IOException {
        if (idx < 0 || idx >= shareList.size()) {
            out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".getBytes("UTF-8"));
            return;
        }
        Uri uri = Uri.parse(shareList.get(idx));
        long total = -1;
        try (AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (afd != null) total = afd.getLength();
        } catch (Exception ignored) {
        }
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = "video/mp4";
        long start = 0, end = total - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=") && total > 0) {
            String[] parts = range.substring(6).split("-", -1);
            try {
                if (!parts[0].isEmpty()) start = Long.parseLong(parts[0]);
                if (parts.length > 1 && !parts[1].isEmpty()) end = Long.parseLong(parts[1]);
            } catch (NumberFormatException ignored) {
            }
            if (end >= total) end = total - 1;
            partial = true;
        }
        long len = total > 0 ? end - start + 1 : -1;
        StringBuilder h = new StringBuilder();
        h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(mime).append("\r\nAccept-Ranges: bytes\r\nConnection: close\r\n");
        if (len > 0) h.append("Content-Length: ").append(len).append("\r\n");
        if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return;
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            byte[] buf = new byte[64 * 1024];
            long left = len > 0 ? len : Long.MAX_VALUE;
            int r;
            while (left > 0 && (r = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                out.write(buf, 0, r);
                left -= r;
            }
        }
    }

    private void askText() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("Write your sticker");
        new AlertDialog.Builder(this)
                .setTitle("Text sticker")
                .setView(input)
                .setPositiveButton("Add", (d, w) -> {
                    String t = input.getText().toString().trim();
                    if (!t.isEmpty()) addSticker("💬 " + t, true);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Places a sticker in the middle of the picture. It can be dragged, and it disappears after the set time. */
    private void addSticker(String label, boolean isText) {
        if (!stickersOn) {
            showHint("Turn stickers on in the menu");
            return;
        }
        final TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        if (isText) {
            t.setTextSize(18);
            t.setPadding(dp(12), dp(8), dp(12), dp(8));
            android.graphics.drawable.GradientDrawable bubble = new android.graphics.drawable.GradientDrawable();
            bubble.setColor(0xCC1E3A5F);
            bubble.setCornerRadius(dp(16));
            t.setBackground(bubble);
        } else {
            t.setTextSize(48);
        }
        stickerLayer.addView(t, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        attachSticker(t);
        int sec = STICKER_SEC[stickerSecIdx];
        if (sec > 0) t.postDelayed(() -> fadeOutSticker(t), sec * 1000L);
    }

    /** Animated GIF from the app's assets (animates on Android 9 and newer; a still frame before that). */
    private android.graphics.drawable.Drawable stickerDrawable(String asset) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                android.graphics.ImageDecoder.Source src = android.graphics.ImageDecoder.createSource(getAssets(), asset);
                android.graphics.drawable.Drawable d = android.graphics.ImageDecoder.decodeDrawable(src);
                if (d instanceof android.graphics.drawable.AnimatedImageDrawable) {
                    ((android.graphics.drawable.AnimatedImageDrawable) d).start();
                }
                return d;
            }
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeStream(getAssets().open(asset));
            return new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
        } catch (Exception e) {
            return null;
        }
    }

    private void addStickerImage(String asset) {
        if (!stickersOn) {
            showHint("Turn stickers on in the menu");
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(stickerDrawable(asset));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stickerLayer.addView(iv, new FrameLayout.LayoutParams(dp(120), dp(120), Gravity.CENTER));
        attachSticker(iv);
        int sec = STICKER_SEC[stickerSecIdx];
        if (sec > 0) iv.postDelayed(() -> fadeOutSticker(iv), sec * 1000L);
    }

    /** Cheers 🥂 tapped: celebration emojis fly out. */
    private void celebrate(View t) {
        String[] emo = {"🎉", "🎊", "🥳", "✨", "🎈", "🎉"};
        float cx = t.getX() + t.getWidth() / 2f;
        float cy = t.getY();
        for (int i = 0; i < emo.length; i++) {
            final TextView b = new TextView(this);
            b.setText(emo[i]);
            b.setTextSize(26);
            stickerLayer.addView(b, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.TOP));
            b.setX(cx - dp(12));
            b.setY(cy);
            double ang = Math.toRadians(-160 + i * (160.0 / (emo.length - 1)));
            float dx = (float) Math.cos(ang) * dp(90);
            float dy = (float) Math.sin(ang) * dp(90);
            b.animate().translationXBy(dx).translationYBy(dy).alpha(0f).setDuration(900)
                    .withEndAction(() -> {
                        if (b.getParent() == stickerLayer) stickerLayer.removeView(b);
                    })
                    .start();
        }
    }

    private void attachSticker(final View t) {
        t.setOnTouchListener(new View.OnTouchListener() {
            float dX, dY, downX, downY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (locked) return true;          // locked: stickers do not react
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dX = v.getX() - e.getRawX();
                        dY = v.getY() - e.getRawY();
                        downX = e.getRawX();
                        downY = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > dp(8)) moved = true;
                        if (moved) {
                            v.setX(e.getRawX() + dX);
                            v.setY(e.getRawY() + dY);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) popSticker(t);
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    /** Tap action: the sticker pops and a burst flies off, then it stays. */
    private void popSticker(final View t) {
        t.animate().scaleX(1.4f).scaleY(1.4f).setDuration(120)
                .withEndAction(() -> t.animate().scaleX(1f).scaleY(1f).setDuration(160).start())
                .start();
        if (t instanceof TextView && "🥂".equals(((TextView) t).getText().toString())) {
            celebrate(t);
            return;
        }
        final TextView burst = new TextView(this);
        burst.setText("💥");
        burst.setTextSize(28);
        stickerLayer.addView(burst, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.TOP));
        burst.setX(t.getX() + t.getWidth() / 3f);
        burst.setY(t.getY() - dp(10));
        burst.animate().translationYBy(-dp(60)).alpha(0f).setDuration(600)
                .withEndAction(() -> {
                    if (burst.getParent() == stickerLayer) stickerLayer.removeView(burst);
                })
                .start();
    }

    private void fadeOutSticker(final View t) {
        if (t.getParent() != stickerLayer) return;
        t.animate().alpha(0f).setDuration(300)
                .withEndAction(() -> {
                    if (t.getParent() == stickerLayer) stickerLayer.removeView(t);
                })
                .start();
    }

    /** Glass panel: translucent dark fill, soft white edge, rounded corners. */
    private android.graphics.drawable.GradientDrawable glassPanel() {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(0x9A0B1424);
        g.setCornerRadius(dp(20));
        g.setStroke(dp(1), 0x66FFFFFF);
        return g;
    }

    /** The volume popup (glass): a bar sized to the screen, 0 to 200%, green up to 100% and red above. */
    private void buildVolumePopup(FrameLayout root) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int popW = Math.min(dp(110), (int) (dm.widthPixels * 0.2f));
        int barH = Math.min(dp(190), (int) (dm.heightPixels * 0.26f));
        volPop = new LinearLayout(this);
        volPop.setOrientation(LinearLayout.VERTICAL);
        volPop.setGravity(Gravity.CENTER_HORIZONTAL);
        volPop.setBackground(glassPanel());
        volPop.setPadding(dp(8), dp(8), dp(8), dp(8));
        volVal = new TextView(this);
        volVal.setTextColor(0xFFFFFFFF);
        volVal.setTextSize(13);
        volVal.setTypeface(null, android.graphics.Typeface.BOLD);
        volPop.addView(volVal);
        volBar = new SwipeBar(this, SwipeBar.VERTICAL, 2f, new SwipeBar.Listener() {
            @Override
            public void onValue(float v) {
                setVolumeLevel(v);
                showVolume();
            }
        });
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(28), barH);
        barLp.topMargin = dp(6);
        barLp.bottomMargin = dp(4);
        volPop.addView(volBar, barLp);
        volNote = new TextView(this);
        volNote.setTextColor(0xFFBFD8E6);
        volNote.setTextSize(9);
        volNote.setGravity(Gravity.CENTER);
        volPop.addView(volNote, new LinearLayout.LayoutParams(popW - dp(16), LinearLayout.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams popLp = new FrameLayout.LayoutParams(
                popW, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        popLp.leftMargin = dp(10);     // on the left, so the right-side swipe stays clear
        root.addView(volPop, popLp);
        volPop.setVisibility(View.GONE);
    }

    private void setClearAmount(float v) {
        float a = Math.max(0f, Math.min(1f, v));
        SoundFx.amount = a;
        if (a > 0f) lastClearAmount = a;
        getSharedPreferences("aet_audio", MODE_PRIVATE).edit().putFloat("clearAmount", a).apply();
        SoundFx.apply();
    }

    private void toggleClear() {
        float a = SoundFx.amount;
        if (a > 0f) {
            lastClearAmount = a;
            setClearAmount(0f);
        } else {
            setClearAmount(lastClearAmount);
        }
    }

    /** Shows the volume popup and refreshes its numbers; it hides by itself after 1.8 seconds. */
    private void showVolume() {
        int pct = Math.round(volumeLevel * 100f);
        volVal.setText("🔊 " + pct + "%");
        volBar.setValue(volumeLevel);
        volNote.setText(volumeLevel > 1f ? "Red: boosted, may distort" : "Green: safe range");
        volPop.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideVolPop);
        handler.postDelayed(hideVolPop, 1800);
    }

    /** A bar you swipe. Vertical = volume (bottom third green, top two thirds red). Horizontal = clear voice strength (cyan).
     *  The % is drawn on the bar. */
    static final class SwipeBar extends View {
        interface Listener { void onValue(float v); }
        static final int VERTICAL = 0, HORIZONTAL = 1;
        private final int orientation;
        private final float max;
        private final Listener listener;
        private float value;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        SwipeBar(Context c, int orientation, float max, Listener l) {
            super(c);
            this.orientation = orientation;
            this.max = max;
            this.listener = l;
            text.setColor(0xFFFFFFFF);
            text.setTextSize(c.getResources().getDisplayMetrics().density * 12);
            text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        }

        void setValue(float v) {
            value = Math.max(0f, Math.min(max, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float frac = value / max;
            if (orientation == VERTICAL) {
                float rad = w / 2f;
                paint.setColor(0x33FFFFFF);
                rect.set(0, 0, w, h);
                c.drawRoundRect(rect, rad, rad, paint);
                float fillTop = h - frac * h;
                float oneTop = h - (1f / max) * h;          // level at 100%
                // green part: from the bottom up to 100%
                if (fillTop < h) {
                    paint.setColor(0xFF22C55E);
                    float gTop = Math.max(fillTop, oneTop);
                    if (gTop < h) { rect.set(0, gTop, w, h); c.drawRect(rect, paint); }
                }
                // red part: above 100%
                if (fillTop < oneTop) {
                    paint.setColor(0xFFEF4444);
                    rect.set(0, fillTop, w, oneTop);
                    c.drawRect(rect, paint);
                }
                // the % at the top of the fill
                String label = Math.round(value * 100f) + "%";
                float ty = Math.max(14 * d, fillTop - 6 * d);
                c.drawText(label, w / 2f - text.measureText(label) / 2f, ty, text);
            } else {
                float rad = h / 2f;
                paint.setColor(0x33FFFFFF);
                rect.set(0, 0, w, h);
                c.drawRoundRect(rect, rad, rad, paint);
                paint.setColor(0xFF38BDF8);
                rect.set(0, 0, Math.max(h, frac * w), h);
                c.drawRoundRect(rect, rad, rad, paint);
                String label = Math.round(value * 100f) + "%";
                c.drawText(label, w / 2f - text.measureText(label) / 2f, h / 2f + 4 * d, text);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float w = getWidth(), h = getHeight();
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                float v = orientation == VERTICAL
                        ? (1f - e.getY() / h) * max
                        : (e.getX() / w) * max;
                setValue(v);
                listener.onValue(value);
            }
            return true;
        }
    }

    /** Gestures work in the central 80% of the screen, both orientations. Left half = brightness, right half = volume. */
    private int gestureZone(float x, float y, float w, float h) {
        if (x < w * 0.1f || x > w * 0.9f || y < h * 0.1f || y > h * 0.9f) return 0;
        return x < w / 2f ? 1 : 2;
    }

    private float readSystemBrightness() {
        try {
            return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
        } catch (Exception ex) {
            return 0.5f;
        }
    }

    private void seekBy(long ms) {
        if (player == null) return;
        long dur = player.getDuration();
        long pos = player.getCurrentPosition() + ms;
        if (dur > 0) pos = Math.min(pos, dur);
        pos = Math.max(0, pos);
        player.seekTo(pos);
        showHint((ms > 0 ? "⏩ +" : "⏪ -") + (Math.abs(ms) >= 60000 ? "1 min" : "30 s"));
    }

    private void toggleControls() {
        showChips(!uiVisible);
    }

    private void toggleLock() {
        locked = !locked;
        if (locked) hideMenu();
        lockBtn.setText(locked ? "🔒" : "🔓");
        if (locked) {
            playerView.hideController();
            showHint("🔒 Screen locked");
        } else {
            showHint("🔓 Unlocked");
        }
    }

    /** Corner icon: video goes to a small window; audio just goes to the background and keeps playing. */
    private void minimizeOrBackground() {
        if (isAudio) moveTaskToBack(true);
        else enterMiniWindow();
    }

    /** Minimize to a small window over other apps. Tapping that window returns to full screen. */
    private void enterMiniWindow() {
        if (Build.VERSION.SDK_INT < 26) {
            showHint("Mini window needs Android 8 or newer");
            return;
        }
        if (!getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            showHint("This phone does not support the mini window");
            return;
        }
        try {
            enterPictureInPictureMode(pipParams());
        } catch (RuntimeException e) {
            showHint("Mini window could not start: " + e.getMessage());
            return;
        }
        // If the window does not open, the picture-in-picture switch for this app is probably off in phone settings
        handler.postDelayed(() -> {
            if (!inPip && !isFinishing()) {
                showHint("Mini window is off. Turn on Picture-in-picture for Aetheria in phone settings.");
            }
        }, 900);
    }

    private long skipMs() {
        return SKIP_SEC[skipIdx] * 1000L;
    }

    private android.util.Rational pipRatio() {
        android.util.Rational ratio = new android.util.Rational(16, 9);
        if (player != null) {
            VideoSize vs = player.getVideoSize();
            if (vs.width > 0 && vs.height > 0) {
                try {
                    ratio = new android.util.Rational(vs.width, vs.height);
                } catch (IllegalArgumentException ignored) {
                    ratio = new android.util.Rational(16, 9);
                }
            }
        }
        // Android rejects shapes outside 1:2.39 to 2.39:1, so very wide or very tall videos are limited to that
        float r = ratio.floatValue();
        if (r > 2.38f) ratio = new android.util.Rational(238, 100);
        else if (r < 0.42f) ratio = new android.util.Rational(42, 100);
        return ratio;
    }

    /** The picture-in-picture window: the video ratio, and three buttons (back, play or pause, forward). */
    private PictureInPictureParams pipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
        try {
            b.setAspectRatio(pipRatio());
        } catch (IllegalArgumentException e) {
            b.setAspectRatio(new android.util.Rational(16, 9));
        }
        if (Build.VERSION.SDK_INT >= 26) {
            String skip = SKIP_SEC[skipIdx] + " s";
            boolean playing = player != null && player.isPlaying();
            List<RemoteAction> acts = new ArrayList<>();
            acts.add(pipAction(android.R.drawable.ic_media_rew, "Back " + skip, "back"));
            acts.add(pipAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    playing ? "Pause" : "Play", "play"));
            acts.add(pipAction(android.R.drawable.ic_media_ff, "Forward " + skip, "fwd"));
            int max = getMaxNumPictureInPictureActions();
            b.setActions(acts.subList(0, Math.min(acts.size(), Math.max(1, max))));
        }
        return b.build();
    }

    private RemoteAction pipAction(int icon, String title, String which) {
        Intent i = new Intent(PIP_ACTION).setPackage(getPackageName()).putExtra("which", which);
        PendingIntent pi = PendingIntent.getBroadcast(this, which.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new RemoteAction(Icon.createWithResource(this, icon), title, title, pi);
    }

    /** Updates the picture-in-picture buttons (play or pause icon, skip amount). */
    private void refreshPip() {
        if (!inPip || Build.VERSION.SDK_INT < 26) return;
        try {
            setPictureInPictureParams(pipParams());
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** The resume choice: a glass card at the top. Resume is the default; Restart starts the file again. */
    private void showResume(long pos) {
        FrameLayout content = findViewById(android.R.id.content);
        if (resumeCard == null) {
            resumeCard = new LinearLayout(this);
            resumeCard.setOrientation(LinearLayout.HORIZONTAL);
            resumeCard.setGravity(Gravity.CENTER_VERTICAL);
            resumeCard.setBackground(glassPanel());
            resumeCard.setPadding(dp(14), dp(10), dp(8), dp(10));
            resumeText = new TextView(this);
            resumeText.setTextColor(0xFFFFFFFF);
            resumeText.setTextSize(14);
            resumeText.setOnClickListener(v -> resumeCard.setVisibility(View.GONE));
            resumeCard.addView(resumeText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView restart = new TextView(this);
            restart.setText("⟲ Restart");
            restart.setTextColor(0xFF38BDF8);
            restart.setTextSize(14);
            restart.setTypeface(null, android.graphics.Typeface.BOLD);
            restart.setPadding(dp(12), dp(6), dp(12), dp(6));
            restart.setOnClickListener(v -> {
                if (player != null) player.seekTo(0);
                resumeCard.setVisibility(View.GONE);
            });
            resumeCard.addView(restart);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = dp(70);
            content.addView(resumeCard, lp);
        }
        resumeText.setText("▶ Resume at " + formatTime(pos));
        resumeCard.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideResume);
        handler.postDelayed(hideResume, 8000);
    }

    /** Pressing Home while a video plays also minimizes it. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        savePosition();
        if (!isAudio && player != null && player.isPlaying()) enterMiniWindow();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        int vis = isInPictureInPictureMode ? View.GONE : View.VISIBLE;
        inPip = isInPictureInPictureMode;
        showChips(false);
        hint.setVisibility(View.GONE);
        if (isInPictureInPictureMode) {
            playerView.hideController();
        } else {
            locked = false;
            lockBtn.setText("🔓");
        }
    }

    private String queryDisplayName() {
        try (Cursor c = getContentResolver().query(mediaUri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (ni >= 0 && !c.isNull(ni)) return c.getString(ni);
            }
        } catch (Exception ignored) {
        }
        return "Audio";
    }

    private void showProperties() {
        String name = "—";
        long size = -1;
        try (Cursor c = getContentResolver().query(mediaUri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int si = c.getColumnIndex(OpenableColumns.SIZE);
                if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni);
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
            }
        } catch (Exception ignored) {
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(name).append('\n');
        try {
            String mime = getContentResolver().getType(mediaUri);
            if (mime != null) sb.append("Type: ").append(mime).append('\n');
        } catch (Exception ignored) {
        }
        if (size >= 0) {
            sb.append("Size: ").append(String.format(Locale.US, "%.2f MB (%d bytes)", size / 1048576.0, size)).append('\n');
        }
        if (player != null) {
            long dur = player.getDuration();
            if (dur > 0) {
                long s = dur / 1000;
                sb.append("Duration: ").append(String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)).append('\n');
            }
            VideoSize vs = player.getVideoSize();
            if (vs.width > 0 && vs.height > 0) {
                sb.append("Resolution: ").append(vs.width).append(" × ").append(vs.height).append('\n');
            }
        }
        sb.append("Location: ").append(mediaUri.toString());
        new AlertDialog.Builder(this)
                .setTitle("File properties")
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .show();
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    /** Pause video when the screen is hidden; a mini window keeps playing. Audio keeps playing in the background. */
    @Override
    protected void onStop() {
        super.onStop();
        savePosition();
        if (audio != null && volumeLevel <= 1f) {
            getSharedPreferences("aet_audio", MODE_PRIVATE).edit()
                    .putFloat("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) maxVol).apply();
        }
        if (player != null && !isAudio) player.pause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(clockTick);
        stopShare();
        try {
            unregisterReceiver(pipReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        handler.removeCallbacks(hideHint);
        handler.removeCallbacks(saveTicker);
        savePosition();
        if (isAudio && isFinishing() && player != null) player.stop();   // Back closes audio; Home keeps it playing
        if (playerView != null) playerView.setPlayer(null);
        if (controller != null) {
            controller.release();
            controller = null;
        }
        player = null;
        super.onDestroy();
    }
}

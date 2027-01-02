package com.aetheria.tv;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app media picker for CineFrame: the phone's own Photos, Videos and Audio folders,
 * shown as a glass pop-up with tick boxes. Returns the chosen files as content links.
 */
public class MediaPickActivity extends Activity {
    static final String EXTRA_KIND = "kind"; // "image", "video" or "audio"

    private static final int REQ_PERM = 7301;
    private static final int CYAN = 0xFF00F0FF;
    private static final int CARD = 0xEE0A1628;
    private static final int CHIP = 0x5500F0FF;

    static final class Item {
        final long id;
        final String kind, name, folder;
        final Uri uri;

        Item(long id, String kind, String name, String folder, Uri uri) {
            this.id = id;
            this.kind = kind;
            this.name = name;
            this.folder = folder;
            this.uri = uri;
        }
    }

    /** One grid cell, reused by the grid while it scrolls. */
    static final class Cell {
        FrameLayout box;
        ImageView img;
        TextView glyph, label, tick;
        Item item;
    }

    private final List<Item> all = new ArrayList<>();
    private final List<Item> shown = new ArrayList<>();
    private final LinkedHashMap<String, Item> chosen = new LinkedHashMap<>();
    private final Map<Long, Bitmap> thumbCache = new LinkedHashMap<Long, Bitmap>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Bitmap> e) {
            return size() > 120;
        }
    };
    private final ExecutorService worker = Executors.newFixedThreadPool(3);
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String kind = "image";
    private String folder = null; // null = all folders
    private int cell;
    private TextView countText, emptyText;
    private LinearLayout tabRow, folderRow;
    private GridView grid;
    private BaseAdapter adapter;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String k = getIntent() != null ? getIntent().getStringExtra(EXTRA_KIND) : null;
        if (k != null) kind = k;
        cell = (getResources().getDisplayMetrics().widthPixels - dp(64)) / 3;
        setContentView(buildUi());
        if (hasPermission()) loadKind();
        else requestPermissions(permissionsNeeded(), REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQ_PERM) loadKind();
    }

    @Override
    public void onBackPressed() {
        cancel();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    // ---------- permissions and data ----------

    private String[] permissionsNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            return new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO"};
        }
        return new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
    }

    private boolean hasPermission() {
        for (String p : permissionsNeeded()) {
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void loadKind() {
        if (!hasPermission()) {
            emptyText.setText("Allow access to photos, videos and music to see your folders.");
            emptyText.setVisibility(View.VISIBLE);
            return;
        }
        final String k = kind;
        worker.execute(() -> {
            final List<Item> rows = queryMedia(k);
            ui.post(() -> {
                if (!k.equals(kind)) return; // the tab changed while loading
                all.clear();
                all.addAll(rows);
                folder = null;
                buildFolderChips();
                refresh();
            });
        });
    }

    private List<Item> queryMedia(String k) {
        List<Item> out = new ArrayList<>();
        Uri base;
        if ("video".equals(k)) base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        else if ("audio".equals(k)) base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        else base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATA};
        try (Cursor c = getContentResolver().query(base, proj, null, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                String path = c.getString(2);
                String folderName = "Other";
                if (path != null) {
                    File parent = new File(path).getParentFile();
                    if (parent != null) folderName = parent.getName();
                }
                out.add(new Item(id, k, name == null ? "File" : name, folderName, ContentUris.withAppendedId(base, id)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private Bitmap loadThumb(Item it) {
        try {
            if ("image".equals(it.kind)) return MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), it.id, MediaStore.Images.Thumbnails.MINI_KIND, null);
            if ("video".equals(it.kind)) return MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), it.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
        } catch (Exception ignored) {
        }
        return null;
    }

    // ---------- list state ----------

    private void refresh() {
        shown.clear();
        for (Item it : all) {
            if (folder == null || folder.equals(it.folder)) shown.add(it);
        }
        adapter.notifyDataSetChanged();
        if (shown.isEmpty()) {
            emptyText.setText(hasPermission() ? "No " + kindName() + " found on this phone." : "Allow access to see your files.");
            emptyText.setVisibility(View.VISIBLE);
        } else {
            emptyText.setVisibility(View.GONE);
        }
        countText.setText(chosen.size() + " selected · tap to tick");
    }

    private String kindName() {
        if ("video".equals(kind)) return "videos";
        if ("audio".equals(kind)) return "audio files";
        return "photos";
    }

    private void buildFolderChips() {
        folderRow.removeAllViews();
        TreeMap<String, Integer> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Item it : all) {
            Integer n = counts.get(it.folder);
            counts.put(it.folder, n == null ? 1 : n + 1);
        }
        addChip("All · " + all.size(), null);
        for (Map.Entry<String, Integer> e : counts.entrySet()) addChip(e.getKey() + " · " + e.getValue(), e.getKey());
    }

    private void addChip(String label, final String key) {
        boolean on = Objects.equals(key, folder);
        TextView t = pill(label, on);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(6), 0);
        folderRow.addView(t, lp);
        t.setOnClickListener(v -> {
            folder = key;
            buildFolderChips();
            refresh();
        });
    }

    private void selectKind(String k) {
        if (k.equals(kind)) return;
        kind = k;
        all.clear();
        folder = null;
        refresh();
        styleTabs();
        loadKind();
    }

    private void styleTabs() {
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            TextView t = (TextView) tabRow.getChildAt(i);
            boolean on = kind.equals(t.getTag());
            styleTab(t, on);
        }
    }

    private void styleTab(TextView t, boolean on) {
        t.setBackground(pillBg(on ? CHIP : 0x00000000, on ? CYAN : 0x4400F0FF));
        t.setTextColor(on ? CYAN : 0xFF8FB9C7);
    }

    // ---------- selection ----------

    private void toggle(Item it) {
        String key = it.uri.toString();
        if (chosen.containsKey(key)) chosen.remove(key);
        else chosen.put(key, it);
        countText.setText(chosen.size() + " selected · tap to tick");
        adapter.notifyDataSetChanged();
    }

    private void done() {
        if (chosen.isEmpty()) {
            Toast.makeText(this, "Tick one or more files first", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData cd = null;
        for (Item it : chosen.values()) {
            if (cd == null) cd = ClipData.newUri(getContentResolver(), "media", it.uri);
            else cd.addItem(new ClipData.Item(it.uri));
        }
        Intent r = new Intent();
        r.setClipData(cd);
        r.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(RESULT_OK, r);
        finish();
    }

    private void cancel() {
        setResult(RESULT_CANCELED);
        finish();
    }

    // ---------- thumbnails ----------

    private void bindThumb(final Cell c, final Item it) {
        Bitmap b = thumbCache.get(it.id);
        if (b != null) {
            c.img.setImageBitmap(b);
            return;
        }
        c.img.setImageBitmap(null);
        if ("audio".equals(it.kind)) return;
        worker.execute(() -> {
            final Bitmap loaded = loadThumb(it);
            if (loaded == null) return;
            ui.post(() -> {
                thumbCache.put(it.id, loaded);
                if (c.item == it) c.img.setImageBitmap(loaded);
            });
        });
    }

    // ---------- UI ----------

    private FrameLayout buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xB0000000);
        root.setOnClickListener(v -> cancel());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pillBg(CARD, CYAN, 22));
        card.setElevation(dp(18));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setClickable(true);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        cardLp.setMargins(dp(12), dp(36), dp(12), dp(36));
        root.addView(card, cardLp);

        // Header: title and close
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("MEDIA · PICK");
        title.setTextColor(CYAN);
        title.setTextSize(15);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
        title.setLetterSpacing(0.18f);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = pill("✕", false);
        close.setOnClickListener(v -> cancel());
        head.addView(close);
        card.addView(head);

        // Tabs: Photos, Videos, Audio
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, dp(10), 0, dp(6));
        String[][] tabs = {{"image", "PHOTOS"}, {"video", "VIDEOS"}, {"audio", "AUDIO"}};
        for (String[] tab : tabs) {
            TextView t = pill(tab[1], kind.equals(tab[0]));
            t.setTag(tab[0]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(0, 0, dp(6), 0);
            tabRow.addView(t, lp);
            t.setOnClickListener(v -> selectKind(tab[0]));
        }
        card.addView(tabRow);

        // Folder chips, scroll sideways
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        folderRow = new LinearLayout(this);
        folderRow.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(folderRow);
        card.addView(hs);

        // Empty message
        emptyText = new TextView(this);
        emptyText.setTextColor(0xFF8FB9C7);
        emptyText.setTextSize(13);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setPadding(dp(8), dp(24), dp(8), dp(24));
        emptyText.setVisibility(View.GONE);
        card.addView(emptyText);

        // Grid of files, scrolls up and down
        adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int p) { return shown.get(p); }
            @Override public long getItemId(int p) { return shown.get(p).id; }

            @Override
            public View getView(int p, View convert, ViewGroup parent) {
                Cell c;
                if (convert == null) {
                    c = new Cell();
                    c.box = new FrameLayout(MediaPickActivity.this);
                    c.img = new ImageView(MediaPickActivity.this);
                    c.img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    c.glyph = new TextView(MediaPickActivity.this);
                    c.glyph.setText("♪");
                    c.glyph.setTextSize(30);
                    c.glyph.setTextColor(CYAN);
                    c.glyph.setGravity(Gravity.CENTER);
                    c.label = new TextView(MediaPickActivity.this);
                    c.label.setTextSize(10);
                    c.label.setTextColor(0xFFDFF8FF);
                    c.label.setSingleLine(true);
                    c.label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    c.label.setBackgroundColor(0xAA000000);
                    c.label.setPadding(dp(4), dp(2), dp(4), dp(2));
                    c.tick = new TextView(MediaPickActivity.this);
                    c.tick.setText("✓");
                    c.tick.setTextColor(0xFF000000);
                    c.tick.setTextSize(13);
                    c.tick.setGravity(Gravity.CENTER);
                    c.tick.setBackground(pillBg(CYAN, CYAN, 20));
                    c.box.addView(c.img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    c.box.addView(c.glyph, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    c.box.addView(c.label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
                    c.box.addView(c.tick, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END));
                    c.box.setLayoutParams(new AbsListView.LayoutParams(cell, cell));
                    c.box.setTag(c);
                    convert = c.box;
                } else {
                    c = (Cell) convert.getTag();
                }
                Item it = shown.get(p);
                c.item = it;
                boolean isAudio = "audio".equals(it.kind);
                c.glyph.setVisibility(isAudio ? View.VISIBLE : View.GONE);
                c.img.setVisibility(isAudio ? View.GONE : View.VISIBLE);
                c.label.setText(it.name);
                boolean sel = chosen.containsKey(it.uri.toString());
                c.tick.setVisibility(sel ? View.VISIBLE : View.GONE);
                c.box.setBackground(pillBg(0xFF0B1E30, sel ? CYAN : 0x6600F0FF, 12));
                bindThumb(c, it);
                return convert;
            }
        };
        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setVerticalSpacing(dp(6));
        grid.setHorizontalSpacing(dp(6));
        grid.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
        grid.setScrollbarFadingEnabled(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) toggle(shown.get(pos));
        });
        card.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Footer: count and Add
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, dp(10), 0, 0);
        countText = new TextView(this);
        countText.setTextColor(0xFF8FB9C7);
        countText.setTextSize(12);
        countText.setTypeface(android.graphics.Typeface.MONOSPACE);
        foot.addView(countText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = pill("ADD TO CINEFRAME", true);
        add.setOnClickListener(v -> done());
        foot.addView(add);
        card.addView(foot);

        styleTabs();
        return root;
    }

    // ---------- look ----------

    private TextView pill(String text, boolean on) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        t.setSingleLine(true);
        styleTab(t, on);
        return t;
    }

    private GradientDrawable pillBg(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp((int) radiusDp));
        if (stroke != 0x00000000) g.setStroke(dp(1), stroke);
        return g;
    }

    private GradientDrawable pillBg(int fill, int stroke) {
        return pillBg(fill, stroke, 14);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}

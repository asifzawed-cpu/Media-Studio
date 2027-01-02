package com.aetheria.tv;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** ZIP helpers: list, extract to a chosen folder, and compress selected files and folders. */
final class ArchiveOps {
    private ArchiveOps() {}

    /** Progress of the ZIP job that runs in the background; the gallery reads it every half second. */
    static final class Progress {
        static volatile String kind = "", state = "idle", message = "", dest = "", name = "";
        static volatile long done = 0, total = 0;
        static volatile int count = 0;

        static void begin(String k) {
            kind = k; state = "running"; message = ""; dest = ""; name = "";
            done = 0; total = 0; count = 0;
        }

        static void fail(Exception e) {
            message = e.getMessage() == null ? e.toString() : e.getMessage();
            state = "error";
        }
    }

    /** Copies and adds the bytes to the progress counter. */
    static void pump(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); Progress.done += n; }
    }

    private static long treeSize(File dir) {
        long s = 0;
        File[] kids = dir.listFiles();
        if (kids == null) return 0;
        for (File k : kids) s += k.isDirectory() ? treeSize(k) : (k.isFile() ? k.length() : 0);
        return s;
    }

    /** The file itself when the app can read it; otherwise a copy made in the app's cache. */
    static File workFile(Context ctx, String path, String uri, String cacheName) throws IOException {
        if (path != null && !path.isEmpty() && new File(path).canRead()) return new File(path);
        if (uri == null || uri.isEmpty()) throw new IOException("This file cannot be read");
        File dir = new File(ctx.getCacheDir(), "work");
        dir.mkdirs();
        File out = new File(dir, cacheName);
        try (InputStream in = ctx.getContentResolver().openInputStream(Uri.parse(uri));
             OutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new IOException("This file cannot be read");
            copy(in, os);
        }
        return out;
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    static JSONObject list(File zip) throws Exception {
        JSONArray arr = new JSONArray();
        long total = 0;
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                arr.put(new JSONObject().put("name", e.getName()).put("size", e.getSize()).put("dir", e.isDirectory()));
                if (!e.isDirectory() && e.getSize() > 0) total += e.getSize();
            }
        }
        return new JSONObject().put("entries", arr).put("size", total);
    }

    /** Folders the ZIP can be extracted into: its own folder, its subfolders, and the top-level folders. */
    static JSONObject destinations(File here) throws Exception {
        JSONArray arr = new JSONArray();
        Set<String> seen = new HashSet<>();
        File root = Environment.getExternalStorageDirectory();
        if (here != null && here.isDirectory()) {
            add(arr, seen, "Same folder (" + here.getName() + ")", here);
            for (File d : subdirs(here)) add(arr, seen, "↳ " + d.getName(), d);
        }
        for (File d : subdirs(root)) add(arr, seen, d.getName(), d);
        if (arr.length() == 0) add(arr, seen, "Download", new File(root, "Download"));
        return new JSONObject().put("folders", arr);
    }

    private static void add(JSONArray arr, Set<String> seen, String label, File f) throws Exception {
        if (!seen.add(f.getPath())) return;
        arr.put(new JSONObject().put("label", label).put("path", f.getPath()));
    }

    private static List<File> subdirs(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir == null ? null : dir.listFiles();
        if (kids == null) return out;
        Arrays.sort(kids);
        for (File k : kids) {
            if (k.isDirectory() && !k.getName().startsWith(".") && !k.getName().equals("Android") && out.size() < 150) out.add(k);
        }
        return out;
    }

    static JSONObject extract(Context ctx, File zip, File dest) throws Exception {
        dest.mkdirs();
        String base = dest.getCanonicalPath() + File.separator;
        long total = 0;
        try (ZipFile zf = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (!e.isDirectory() && e.getSize() > 0) total += e.getSize();
            }
        }
        Progress.total = total;
        Progress.dest = dest.getPath();
        List<String> paths = new ArrayList<>();
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                File out = new File(dest, e.getName());
                // Refuse entries that would land outside the chosen folder
                if (!out.getCanonicalPath().startsWith(base)) continue;
                if (e.isDirectory()) { out.mkdirs(); continue; }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) { pump(zin, os); }
                paths.add(out.getPath());
                Progress.count = paths.size();
            }
        }
        if (!paths.isEmpty()) MediaScannerConnection.scanFile(ctx, paths.toArray(new String[0]), null, null);
        Progress.done = total;
        Progress.state = "done";
        return new JSONObject().put("count", paths.size()).put("dest", dest.getPath());
    }

    static JSONObject zipSelection(Context ctx, JSONArray items, File outDir, String name) throws Exception {
        String clean = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (clean.isEmpty()) clean = "Archive";
        if (!clean.toLowerCase(Locale.ROOT).endsWith(".zip")) clean += ".zip";
        outDir.mkdirs();
        File out = new File(outDir, clean);
        for (int k = 2; out.exists(); k++) out = new File(outDir, stem(clean) + " (" + k + ").zip");
        String outCanon = out.getCanonicalPath();
        Set<String> used = new HashSet<>();
        int count = 0;
        long total = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            File f = new File(it.optString("path", ""));
            if (it.optBoolean("folder")) total += treeSize(f);
            else if (f.isFile()) total += f.length();
        }
        Progress.total = total;
        Progress.dest = outDir.getPath();
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                String iname = it.optString("name", "item");
                String path = it.optString("path", "");
                if (it.optBoolean("folder")) {
                    File dir = new File(path);
                    if (dir.isDirectory()) count += addTree(z, used, dir, iname, outCanon);
                } else {
                    InputStream in = null;
                    try {
                        if (!path.isEmpty() && new File(path).isFile()) in = new FileInputStream(path);
                        else if (!it.optString("uri", "").isEmpty()) in = ctx.getContentResolver().openInputStream(Uri.parse(it.getString("uri")));
                        if (in == null) continue;
                        put(z, used, iname, in);
                        count++;
                    } finally {
                        if (in != null) in.close();
                    }
                }
            }
        }
        if (count == 0) {
            out.delete();
            throw new IOException("Nothing to compress");
        }
        Progress.name = out.getName();
        Progress.count = count;
        Progress.done = total;
        Progress.state = "done";
        return new JSONObject().put("path", out.getPath()).put("name", out.getName()).put("count", count);
    }

    private static int addTree(ZipOutputStream z, Set<String> used, File dir, String prefix, String outCanon) throws IOException {
        int n = 0;
        File[] kids = dir.listFiles();
        if (kids == null) return 0;
        for (File k : kids) {
            if (k.getCanonicalPath().equals(outCanon)) continue;
            if (k.isDirectory()) {
                n += addTree(z, used, k, prefix + "/" + k.getName(), outCanon);
            } else if (k.isFile()) {
                try (InputStream in = new FileInputStream(k)) { put(z, used, prefix + "/" + k.getName(), in); }
                n++;
            }
        }
        return n;
    }

    private static void put(ZipOutputStream z, Set<String> used, String entry, InputStream in) throws IOException {
        int dot = entry.lastIndexOf('.'), slash = entry.lastIndexOf('/');
        String stem = dot > slash ? entry.substring(0, dot) : entry;
        String ext = dot > slash ? entry.substring(dot) : "";
        String n = entry;
        for (int k = 2; used.contains(n); k++) n = stem + " (" + k + ")" + ext;
        used.add(n);
        z.putNextEntry(new ZipEntry(n));
        pump(in, z);
        z.closeEntry();
    }

    private static String stem(String n) {
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }
}

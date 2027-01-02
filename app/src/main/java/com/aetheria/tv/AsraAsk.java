package com.aetheria.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Question box for native screens (the Player). Reads the same provider and key
 * that ASRA saves on the web side, mirrored into this app's private preferences
 * by the AndroidAsk bridge. Keys stay on the phone.
 */
public final class AsraAsk {

    public interface Callback {
        void done(String text);
    }

    private static final String PREFS = "asra_native";
    private static final String KEY = "cfg";

    private AsraAsk() {}

    public static void saveCfg(Context c, String json) {
        if (json == null) return;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json).apply();
    }

    public static String loadCfg(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString(KEY, "{}");
    }

    /** Runs the question on a background thread and returns the text on the UI thread. */
    public static void ask(final Context c, final String feature, final String hint,
                           final String question, final Callback cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String out;
            try {
                out = call(loadCfg(c), feature, hint, question);
            } catch (Exception e) {
                out = "Could not get an answer: " + e.getMessage();
            }
            final String res = out;
            h.post(() -> cb.done(res));
        }).start();
    }

    static String call(String cfgJson, String feature, String hint, String q) throws Exception {
        JSONObject cfg = new JSONObject(cfgJson);
        String provider = cfg.optString("provider", "gemini");
        String system = "You are ASRA, the help assistant for the Aetheria media app. The user is on: "
                + feature + ". " + hint
                + " Answer in 1 to 3 short plain sentences. Then give up to 3 suggested changes,"
                + " one per line, each starting with 'Edit: '.";

        if ("claude".equals(provider)) {
            JSONObject keys = cfg.optJSONObject("keys");
            String key = keys == null ? "" : keys.optString("claude", "");
            if (key.isEmpty()) return "Add your Claude key in ASRA Settings first.";
            JSONObject body = new JSONObject()
                    .put("model", cfg.optString("model", "claude-haiku-5-5"))
                    .put("max_tokens", 280)
                    .put("system", system)
                    .put("messages", new JSONArray().put(new JSONObject()
                            .put("role", "user").put("content", q)));
            String resp = post("https://api.anthropic.com/v1/messages", body.toString(),
                    new String[][]{
                            {"content-type", "application/json"},
                            {"x-api-key", key},
                            {"anthropic-version", "2023-06-01"}});
            JSONArray content = new JSONObject(resp).getJSONArray("content");
            return content.getJSONObject(0).optString("text", "").trim();
        }

        String key = cfg.optString("apiKey", "");
        if (key.isEmpty()) return "Add your Gemini key in ASRA Settings first.";
        String model = cfg.optString("model", "");
        if (!model.startsWith("gemini")) model = "gemini-2.5-flash";
        JSONObject body = new JSONObject()
                .put("system_instruction", new JSONObject().put("parts",
                        new JSONArray().put(new JSONObject().put("text", system))))
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("role", "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", q)))));
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model
                + ":generateContent?key=" + URLEncoder.encode(key, "UTF-8");
        String resp = post(url, body.toString(), new String[][]{{"content-type", "application/json"}});
        JSONArray parts = new JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text", ""));
        return sb.toString().trim();
    }

    private static String post(String url, String json, String[][] headers) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestMethod("POST");
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setDoOutput(true);
        for (String[] hd : headers) con.setRequestProperty(hd[0], hd[1]);
        try (OutputStream os = con.getOutputStream()) {
            os.write(json.getBytes("UTF-8"));
        }
        int code = con.getResponseCode();
        InputStream is = code >= 400 ? con.getErrorStream() : con.getInputStream();
        if (is == null) throw new IOException("HTTP " + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        if (code >= 400) throw new IOException("HTTP " + code);
        return sb.toString();
    }

    /** Bridge for the web pages: load and save the mirrored settings. */
    public static final class Bridge {
        private final Context c;

        public Bridge(Context c) {
            this.c = c;
        }

        @JavascriptInterface
        public String load() {
            return loadCfg(c);
        }

        @JavascriptInterface
        public void save(String json) {
            saveCfg(c, json);
        }

        /** Opens an installed app whose name matches what was said. Returns false when none matches. */
        @JavascriptInterface
        public boolean openApp(String name) {
            String want = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
            if (want.isEmpty()) return false;
            try {
                android.content.pm.PackageManager pm = c.getPackageManager();
                android.content.Intent main = new android.content.Intent(android.content.Intent.ACTION_MAIN);
                main.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
                for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                    String label = String.valueOf(ri.loadLabel(pm)).toLowerCase(java.util.Locale.ROOT);
                    if (label.equals(want) || label.contains(want)) {
                        android.content.Intent launch = pm.getLaunchIntentForPackage(ri.activityInfo.packageName);
                        if (launch == null) continue;
                        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        c.startActivity(launch);
                        return true;
                    }
                }
            } catch (Exception e) {
                return false;
            }
            return false;
        }

        /**
         * Network call made by the phone itself (no browser CORS limit), used for Sybil.
         * Returns {"status":code,"body":text} or {"error":message}. Runs off the UI thread.
         */
        @JavascriptInterface
        public String request(String method, String url, String authKey, String body) {
            HttpURLConnection con = null;
            try {
                con = (HttpURLConnection) new URL(url).openConnection();
                con.setRequestMethod("POST".equals(method) ? "POST" : "GET");
                con.setConnectTimeout(15000);
                con.setReadTimeout(60000);
                con.setRequestProperty("Accept", "application/json");
                if (authKey != null && !authKey.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + authKey);
                if (body != null && !body.isEmpty()) {
                    con.setDoOutput(true);
                    con.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream os = con.getOutputStream()) {
                        os.write(body.getBytes("UTF-8"));
                    }
                }
                int code = con.getResponseCode();
                InputStream is = code >= 400 ? con.getErrorStream() : con.getInputStream();
                StringBuilder sb = new StringBuilder();
                if (is != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                }
                return new JSONObject().put("status", code).put("body", sb.toString()).toString();
            } catch (Exception e) {
                return "{\"error\":\"" + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}";
            } finally {
                if (con != null) con.disconnect();
            }
        }

        // ----- Reference folders (ASRA RAG): folders, their text files, saving reports -----
        private static final String[] RAG_EXT = {".txt", ".md", ".csv", ".json", ".html", ".htm", ".pdf", ".docx"};

        /** Subfolders of a folder (the phone's storage root when empty): [{name, path}]. */
        @JavascriptInterface
        public String listDirs(String path) {
            File dir = (path == null || path.isEmpty()) ? android.os.Environment.getExternalStorageDirectory() : new File(path);
            JSONArray out = new JSONArray();
            File[] kids = dir.listFiles();
            if (kids != null) {
                java.util.Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File k : kids) {
                    if (!k.isDirectory() || k.getName().startsWith(".") || k.getName().equals("Android")) continue;
                    try {
                        out.put(new JSONObject().put("name", k.getName()).put("path", k.getAbsolutePath()));
                    } catch (Exception ignored) {
                    }
                }
            }
            return out.toString();
        }

        /** Readable text files under a folder, including all subfolders: [{name, path, text}]. */
        @JavascriptInterface
        public String readFolderText(String folder) {
            JSONArray out = new JSONArray();
            PDFBoxResourceLoader.init(c);
            if (folder != null && !folder.isEmpty()) collectText(new File(folder), 0, out);
            return out.toString();
        }

        private void collectText(File dir, int depth, JSONArray out) {
            File[] kids = dir.listFiles();
            if (kids == null || depth > 40) return;   // all subfolders (the depth cap only stops symlink loops)
            for (File k : kids) {
                String n = k.getName();
                if (n.startsWith(".")) continue;
                if (k.isDirectory()) {
                    collectText(k, depth + 1, out);
                    continue;
                }
                String low = n.toLowerCase(java.util.Locale.ROOT);
                boolean ok = false;
                for (String e : RAG_EXT) if (low.endsWith(e)) ok = true;
                if (!ok || k.length() > 30L * 1024 * 1024) continue;
                try {
                    String text = extractText(k, low);
                    if (text == null || text.trim().isEmpty()) continue;
                    if (text.length() > 60000) text = text.substring(0, 60000);
                    out.put(new JSONObject().put("name", n).put("path", k.getAbsolutePath()).put("text", text));
                } catch (Exception ignored) {
                }
            }
        }

        /** Plain text of one file: text formats as they are, PDF and Word (.docx) by their text layers. */
        private String extractText(File k, String low) throws Exception {
            if (low.endsWith(".pdf")) {
                try (FileInputStream in = new FileInputStream(k); PDDocument doc = PDDocument.load(in)) {
                    return new PDFTextStripper().getText(doc);
                }
            }
            if (low.endsWith(".docx")) {
                try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(k)) {
                    java.util.zip.ZipEntry e = z.getEntry("word/document.xml");
                    if (e == null) return "";
                    String xml = readAll(z.getInputStream(e));
                    StringBuilder sb = new StringBuilder();
                    java.util.regex.Matcher pm = java.util.regex.Pattern.compile("<w:p[ >].*?</w:p>", java.util.regex.Pattern.DOTALL).matcher(xml);
                    java.util.regex.Pattern tp = java.util.regex.Pattern.compile("<w:t[^>]*>([^<]*)</w:t>");
                    while (pm.find()) {
                        java.util.regex.Matcher tm = tp.matcher(pm.group());
                        while (tm.find()) sb.append(unescapeXml(tm.group(1)));
                        sb.append("\n");
                    }
                    return sb.toString();
                }
            }
            return readAll(new FileInputStream(k));
        }

        private static String readAll(InputStream in) throws IOException {
            try (InputStream is = in) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = is.read(buf)) > 0) bos.write(buf, 0, r);
                return new String(bos.toByteArray(), "UTF-8");
            }
        }

        private static String unescapeXml(String s) {
            return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
        }

        /** The phone's current wallpaper as a small JPEG data link, or "" when it cannot be read. */
        @JavascriptInterface
        public String wallpaper() {
            try {
                android.graphics.drawable.Drawable d = android.app.WallpaperManager.getInstance(c).getDrawable();
                if (d == null) return "";
                int w = 480;
                int iw = Math.max(1, d.getIntrinsicWidth()), ih = Math.max(1, d.getIntrinsicHeight());
                int h = Math.max(1, Math.round(w * (float) ih / iw));
                android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
                d.setBounds(0, 0, w, h);
                d.draw(cv);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, bos);
                return "data:image/jpeg;base64," + android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (Throwable t) {
                return "";
            }
        }

        /** Saves base64 content as Downloads/Aetheria Reports/name. Returns the saved path, or "" on failure. */
        @JavascriptInterface
        public String saveReport(String name, String base64) {
            try {
                File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Aetheria Reports");
                if (!dir.exists() && !dir.mkdirs()) return "";
                String safe = (name == null || name.isEmpty() ? "report" : name).replaceAll("[^A-Za-z0-9 ._-]", "_");
                File f = new File(dir, safe);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(android.util.Base64.decode(base64, android.util.Base64.DEFAULT));
                }
                android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()}, null, null);
                return f.getAbsolutePath();
            } catch (Exception e) {
                return "";
            }
        }

        /** A Word (.docx) file built from plain text: one paragraph per line, '#' lines bold. Returns base64. */
        @JavascriptInterface
        public String docxBase64(String text) {
            try {
                StringBuilder body = new StringBuilder();
                for (String line : String.valueOf(text).split("\n")) {
                    String t = line.trim();
                    boolean head = t.startsWith("#");
                    if (head) t = t.replaceFirst("^#+\\s*", "");
                    body.append("<w:p><w:r>").append(head ? "<w:rPr><w:b/></w:rPr>" : "")
                        .append("<w:t xml:space=\"preserve\">").append(xmlEsc(t)).append("</w:t></w:r></w:p>");
                }
                String doc = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>"
                        + body + "<w:sectPr/></w:body></w:document>";
                String types = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                        + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                        + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                        + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>";
                String rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>";
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ZipOutputStream zip = new ZipOutputStream(bos);
                zipPut(zip, "[Content_Types].xml", types);
                zipPut(zip, "_rels/.rels", rels);
                zipPut(zip, "word/document.xml", doc);
                zip.close();
                return android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        private static void zipPut(ZipOutputStream z, String name, String content) throws IOException {
            z.putNextEntry(new ZipEntry(name));
            z.write(content.getBytes("UTF-8"));
            z.closeEntry();
        }

        private static String xmlEsc(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        }
    }
}

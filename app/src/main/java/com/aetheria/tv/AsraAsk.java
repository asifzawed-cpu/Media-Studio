package com.aetheria.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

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
    }
}

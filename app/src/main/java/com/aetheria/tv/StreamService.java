package com.aetheria.tv;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.text.TextUtils;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shares the phone's storage over the same Wi-Fi or hotspot, so the TV's browser can open it.
 * Runs as a foreground service: it keeps going with the screen off, and its notification has a Stop button.
 * Every link carries a random key. Hidden folders and files (such as the app's bin) are never shared.
 */
public class StreamService extends Service {
    static final int PORT = 8765;
    static final String ACTION_START = "com.aetheria.tv.STREAM_START";
    static final String ACTION_STOP = "com.aetheria.tv.STREAM_STOP";
    static final String CHANNEL = "aetheria_stream";
    static final int NOTE_ID = 4471;
    static final int PERM_REQ = 4472;

    private static volatile boolean running = false;
    private static volatile ServerSocket server;
    private static volatile String token = "";
    private static volatile String host = "";
    private static volatile String lastError = "";

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifiLock;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopStreaming();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) startStreaming();
        // Must call startForeground right away when started as a foreground service, even if the start failed
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTE_ID, n);
        if (!running) {
            stopForeground(true);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopStreaming();
        super.onDestroy();
    }

    private synchronized void startStreaming() {
        if (running) return;
        try {
            token = makeToken();
            ServerSocket s = new ServerSocket(PORT);   // all interfaces: Wi-Fi and the phone's hotspot
            server = s;
            host = lanAddress();
            running = true;
            lastError = "";
            acquireLocks();
            Thread t = new Thread(() -> acceptLoop(s), "aeth-stream");
            t.setDaemon(true);
            t.start();
        } catch (IOException e) {
            running = false;
            host = "";
            token = "";
            lastError = "Could not open port " + PORT + ". Close other sharing apps and try again.";
        }
    }

    private synchronized void stopStreaming() {
        running = false;
        ServerSocket s = server;
        server = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        host = "";
        token = "";
        releaseLocks();
    }

    /** Keeps the CPU and Wi-Fi awake while streaming, so the TV keeps loading with the screen off. */
    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && (wake == null || !wake.isHeld())) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aetheria:stream");
                wake.acquire();
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && (wifiLock == null || !wifiLock.isHeld())) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "aetheria:stream");
                wifiLock.acquire();
            }
        } catch (RuntimeException ignored) { }
    }

    private void releaseLocks() {
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (RuntimeException ignored) { }
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (RuntimeException ignored) { }
    }

    private static void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                final Socket c = s.accept();
                Thread t = new Thread(() -> handle(c), "aeth-req");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                break;
            }
        }
    }

    private static void handle(Socket sock) {
        try {
            sock.setSoTimeout(20000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = sock.getOutputStream();
            String first = in.readLine();
            if (first == null) return;
            String range = null;
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                if (h.regionMatches(true, 0, "Range:", 0, 6)) range = h.substring(6).trim();
            }
            String[] req = first.split(" ");
            if (req.length < 2) return;
            boolean head = "HEAD".equals(req[0]);
            if (!"GET".equals(req[0]) && !head) {
                sendText(out, 405, "Method Not Allowed", "text/plain", "Only GET".getBytes(StandardCharsets.UTF_8), false);
                return;
            }
            String target = req[1];
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) query = target.substring(q + 1);
            Map<String, String> params = parseQuery(query);
            String key = params.get("k");
            if (key == null || token.isEmpty() || !token.equals(key)) {
                sendText(out, 403, "Forbidden", "text/html; charset=utf-8",
                        plain("Open the link shown in Media Studio on your phone.").getBytes(StandardCharsets.UTF_8), head);
                return;
            }
            File root = Environment.getExternalStorageDirectory().getCanonicalFile();
            File f = resolve(root, params.get("p"));
            if (f == null || !f.exists()) {
                sendText(out, 404, "Not Found", "text/html; charset=utf-8",
                        plain("Not found.").getBytes(StandardCharsets.UTF_8), head);
                return;
            }
            if (f.isDirectory()) {
                sendText(out, 200, "OK", "text/html; charset=utf-8",
                        listing(root, f, key).getBytes(StandardCharsets.UTF_8), head);
                return;
            }
            sendFile(out, f, range, head);
        } catch (IOException ignored) {
            // the TV closed the connection; nothing to do
        } finally {
            try { sock.close(); } catch (IOException ignored) { }
        }
    }

    /** The file or folder inside the phone's storage, or null when it is outside it or hidden (such as the bin). */
    private static File resolve(File root, String rel) throws IOException {
        File f = (rel == null || rel.isEmpty()) ? root : new File(root, rel).getCanonicalFile();
        if (!f.equals(root) && !f.getPath().startsWith(root.getPath() + "/")) return null;
        String inside = f.equals(root) ? "" : f.getPath().substring(root.getPath().length() + 1);
        if (!inside.isEmpty()) {
            for (String seg : inside.split("/")) {
                if (seg.startsWith(".")) return null;
            }
        }
        return f;
    }

    private static String listing(File root, File dir, String key) {
        String cur = dir.equals(root) ? "" : dir.getPath().substring(root.getPath().length() + 1);
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html><head><meta charset=utf-8>")
         .append("<meta name=viewport content='width=device-width,initial-scale=1'><title>Media Studio</title>")
         .append("<style>body{margin:0;padding:18px;background:#050811;color:#eef6ff;font:20px system-ui,sans-serif}")
         .append("h2{color:#f6e7b4;font-size:22px;word-break:break-all}")
         .append("a{display:block;color:#5ee7ff;padding:14px 10px;border-bottom:1px solid #1d2a44;text-decoration:none;word-break:break-all}")
         .append("small{color:#9cb3d1}</style></head><body>");
        b.append("<h2>").append(TextUtils.htmlEncode(cur.isEmpty() ? "Phone storage" : cur)).append("</h2>");
        if (!cur.isEmpty()) {
            int slash = cur.lastIndexOf('/');
            b.append(link(slash < 0 ? "" : cur.substring(0, slash), key, "⬆ Up", ""));
        }
        File[] kids = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (kids != null) {
            for (File k : kids) {
                if (!k.getName().startsWith(".")) list.add(k);
            }
        }
        Collections.sort(list, (a, c) -> {
            if (a.isDirectory() != c.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(c.getName());
        });
        for (File k : list) {
            String rel = (cur.isEmpty() ? "" : cur + "/") + k.getName();
            String label = (k.isDirectory() ? "📁 " : "📄 ") + k.getName();
            b.append(link(rel, key, label, k.isDirectory() ? "" : fmtSize(k.length())));
        }
        if (list.isEmpty()) b.append("<small>Empty folder</small>");
        b.append("</body></html>");
        return b.toString();
    }

    private static String link(String rel, String key, String label, String meta) {
        String href = "/?k=" + enc(key) + "&p=" + enc(rel);
        return "<a href=\"" + href + "\">" + TextUtils.htmlEncode(label)
                + (meta.isEmpty() ? "" : " <small>" + meta + "</small>") + "</a>";
    }

    private static String plain(String msg) {
        return "<!doctype html><meta charset=utf-8><body style='font:20px sans-serif;background:#050811;color:#eef6ff;padding:18px'>"
                + TextUtils.htmlEncode(msg) + "</body>";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    private static String fmtSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024L * 1024) return (b / 1024) + " KB";
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        for (String pair : q.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            try {
                String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), "UTF-8");
                String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                m.put(k, v);
            } catch (Exception ignored) { }
        }
        return m;
    }

    /** Sends a file, with Range support so the TV can play video and seek. */
    private static void sendFile(OutputStream out, File f, String range, boolean head) throws IOException {
        long len = f.length();
        if (len == 0) {
            sendText(out, 200, "OK", "application/octet-stream", new byte[0], head);
            return;
        }
        long start = 0;
        long end = len - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String[] se = range.substring(6).split("-", -1);
                if (se[0].isEmpty()) {
                    start = Math.max(0, len - Long.parseLong(se[1]));
                } else {
                    start = Long.parseLong(se[0]);
                    if (se.length > 1 && !se[1].isEmpty()) end = Math.min(Long.parseLong(se[1]), len - 1);
                }
                partial = true;
            } catch (RuntimeException e) {
                partial = false;
                start = 0;
                end = len - 1;
            }
        }
        if (start > end || start >= len) {
            sendText(out, 416, "Range Not Satisfiable", "text/plain", new byte[0], head);
            return;
        }
        String name = f.getName();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.US) : "";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime == null) mime = "application/octet-stream";
        long n = end - start + 1;
        StringBuilder hd = new StringBuilder();
        hd.append("HTTP/1.1 ").append(partial ? "206 Partial Content" : "200 OK").append("\r\n")
          .append("Content-Type: ").append(mime).append("\r\n")
          .append("Content-Length: ").append(n).append("\r\n")
          .append("Accept-Ranges: bytes\r\n")
          .append("Connection: close\r\n");
        if (partial) {
            hd.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        }
        hd.append("\r\n");
        out.write(hd.toString().getBytes(StandardCharsets.UTF_8));
        if (head) {
            out.flush();
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(start);
            byte[] buf = new byte[64 * 1024];
            long left = n;
            while (left > 0) {
                int r = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (r < 0) break;
                out.write(buf, 0, r);
                left -= r;
            }
        }
        out.flush();
    }

    private static void sendText(OutputStream out, int code, String reason, String type, byte[] body, boolean head) throws IOException {
        String hd = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(hd.getBytes(StandardCharsets.UTF_8));
        if (!head) out.write(body);
        out.flush();
    }

    private static String makeToken() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    /** The phone's own address on Wi-Fi or the hotspot (a private 192.168 / 10 / 172 address when there is one). */
    private static String lanAddress() {
        String best = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (a.isSiteLocalAddress()) return ip;
                        if (best == null) best = ip;
                    }
                }
            }
        } catch (Exception ignored) { }
        return best == null ? "0.0.0.0" : best;
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, StreamService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = running ? "Streaming on http://" + host + ":" + PORT + " · tap to open the app"
                : (lastError.isEmpty() ? "Starting…" : lastError);
        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Phone storage streaming", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            nb = new Notification.Builder(this, CHANNEL);
        } else {
            nb = new Notification.Builder(this);
        }
        nb.setSmallIcon(R.mipmap.ic_launcher)
          .setContentTitle("Streaming phone storage to TV")
          .setContentText(text)
          .setContentIntent(open)
          .setOngoing(true)
          .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop streaming", stop);
        return nb.build();
    }

    /** Called from the web page (AndroidStream.start / stop / status). Runs on a background thread. */
    public static class Bridge {
        private final Activity activity;

        public Bridge(Activity activity) {
            this.activity = activity;
        }

        @JavascriptInterface
        public String start() {
            try {
                if (Build.VERSION.SDK_INT >= 33
                        && activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    // Without it the Stop button cannot show, so ask once (the service still runs)
                    activity.runOnUiThread(() -> activity.requestPermissions(
                            new String[]{"android.permission.POST_NOTIFICATIONS"}, PERM_REQ));
                }
                Intent i = new Intent(activity, StreamService.class).setAction(ACTION_START);
                if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(i);
                else activity.startService(i);
            } catch (RuntimeException e) {
                lastError = "Could not start streaming: " + e.getMessage();
            }
            return status();
        }

        @JavascriptInterface
        public String stop() {
            try {
                activity.startService(new Intent(activity, StreamService.class).setAction(ACTION_STOP));
            } catch (RuntimeException ignored) { }
            return status();
        }

        @JavascriptInterface
        public String status() {
            try {
                JSONObject o = new JSONObject();
                o.put("running", running);
                o.put("url", running ? "http://" + host + ":" + PORT + "/?k=" + token : "");
                o.put("error", lastError);
                return o.toString();
            } catch (Exception e) {
                return "{\"running\":false,\"url\":\"\",\"error\":\"\"}";
            }
        }
    }
}

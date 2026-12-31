package com.aetheria.tv;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.Gravity;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;

import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

/**
 * Create video: the CineFrame Studio page (assets/studio/cineframe.html) inside the app.
 * Photos, videos and audio are picked with the phone's picker; exported files are written to
 * Download/Media Studio Pro/Created.
 */
public class CreateActivity extends Activity {
    private static final int REQ_FILE = 4101;
    private static final int REQ_MIC = 4102;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingMic;
    private TtsBridge ttsBridge;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        web.addJavascriptInterface(new AetheriaSave(), "AetheriaSave");
        web.addJavascriptInterface(new AsraAsk.Bridge(this), "AndroidAsk");
        ttsBridge = new TtsBridge();
        web.addJavascriptInterface(ttsBridge, "AetheriaTts");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    // Document picker: it reliably returns the chosen files, several at once
                    String[] acc = params.getAcceptTypes();
                    String mime = (acc != null && acc.length == 1 && acc[0] != null && !acc[0].isEmpty()) ? acc[0] : "*/*";
                    android.content.Intent pick = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    pick.setType(mime);
                    pick.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true);
                    pick.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if (pick.resolveActivity(getPackageManager()) == null) pick = params.createIntent();
                    pick.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(pick, REQ_FILE);
                    notifyPage("picker opened");
                } catch (ActivityNotFoundException e) {
                    fileCallback.onReceiveValue(null);
                    fileCallback = null;
                    notifyPage("no app can pick files");
                    Toast.makeText(CreateActivity.this, "No app can pick files", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // Voice-over recording asks for the microphone
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(request.getResources());
                } else {
                    pendingMic = request;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                }
            }
        });

        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        Button close = new Button(this);
        close.setText("✕");
        close.setTextColor(0xFFFFFFFF);
        close.setBackgroundColor(0x99000000);
        close.setOnClickListener(v -> finish());
        int size = dp(36);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(12), dp(24));
        root.addView(close, lp);
        setContentView(root);

        final String cineCmd = getIntent() != null ? getIntent().getStringExtra("cine_cmd") : null;
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                // ASRA asked for a CineFrame action: run it once the page is ready
                if (cineCmd != null && cineCmd.startsWith("{")) {
                    v.evaluateJavascript("window.cineCommand && window.cineCommand(" + cineCmd + ")", null);
                }
            }
        });
        web.loadUrl("file:///android_asset/studio/cineframe.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            Uri[] picked = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            // Some pickers send the files in a different field: read them directly
            if ((picked == null || picked.length == 0) && resultCode == RESULT_OK && data != null) {
                java.util.ArrayList<Uri> list = new java.util.ArrayList<>();
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++) list.add(data.getClipData().getItemAt(i).getUri());
                } else if (data.getData() != null) {
                    list.add(data.getData());
                }
                if (!list.isEmpty()) picked = list.toArray(new Uri[0]);
            }
            int n = picked == null ? 0 : picked.length;
            String dataState = data == null ? "no data" : (data.getClipData() != null ? "clip " + data.getClipData().getItemCount() : (data.getData() != null ? "one file" : "empty"));
            if (fileCallback == null) notifyPage("picker returned " + n + " file(s), but the page had no request");
            else notifyPage("picker returned " + n + " file(s) (" + dataState + ")");
            if (fileCallback != null) {
                fileCallback.onReceiveValue(picked);
                fileCallback = null;
            }
        }
    }

    /** Shows a short native status line on the studio page, so each step of a pick is visible. */
    private void notifyPage(String message) {
        String js = "if (window.onNativePick) window.onNativePick('" + message.replace("'", " ") + "');";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_MIC && pendingMic != null) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (ok) pendingMic.grant(pendingMic.getResources());
            else pendingMic.deny();
            if (!ok) Toast.makeText(this, "Allow the microphone to record a voice-over", Toast.LENGTH_SHORT).show();
            pendingMic = null;
        }
    }

    /** Saves the page's files into Download/Media Studio Pro/Created, in chunks so large videos fit. */
    public class AetheriaSave {
        private File dir() {
            return new File(Environment.getExternalStorageDirectory(), "Download/Media Studio Pro/Created");
        }

        @JavascriptInterface
        public boolean writeChunk(String name, String base64, boolean append) {
            try {
                if (name == null || !name.matches("[A-Za-z0-9 _.()-]{1,120}")) return false;
                File d = dir();
                d.mkdirs();
                byte[] bytes = android.util.Base64.decode(base64 == null ? "" : base64, android.util.Base64.DEFAULT);
                try (FileOutputStream out = new FileOutputStream(new File(d, name), append)) {
                    out.write(bytes);
                }
                return true;
            } catch (IOException | IllegalArgumentException e) {
                return false;
            }
        }

        @JavascriptInterface
        public void finish(String name) {
            File f = new File(dir(), name);
            if (f.isFile()) MediaScannerConnection.scanFile(CreateActivity.this, new String[]{f.getAbsolutePath()}, null, null);
        }
    }

    /** Narration: the phone's own voice writes a WAV file, which is sent back to the page as base64. */
    public class TtsBridge {
        private TextToSpeech tts;
        private String pendingText, pendingId;

        @JavascriptInterface
        public void synthesize(final String text, final String id) {
            runOnUiThread(() -> {
                pendingText = text == null ? "" : text;
                pendingId = id;
                if (tts == null) {
                    tts = new TextToSpeech(CreateActivity.this, status -> {
                        if (status == TextToSpeech.SUCCESS) {
                            tts.setLanguage(java.util.Locale.getDefault());
                            speakToFile();
                        } else {
                            replyTts(pendingId, false, null);
                        }
                    });
                } else {
                    speakToFile();
                }
            });
        }

        private void speakToFile() {
            final String id = pendingId;
            final String text = pendingText;
            final File out = new File(getCacheDir(), "narration-" + System.currentTimeMillis() + ".wav");
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {}
                @Override public void onDone(String utteranceId) { replyTts(id, true, out); }
                @Override public void onError(String utteranceId) { replyTts(id, false, out); }
            });
            int r = tts.synthesizeToFile(text, null, out, "narration");
            if (r != TextToSpeech.SUCCESS) replyTts(id, false, out);
        }

        private void replyTts(String id, boolean ok, File file) {
            String b64 = "";
            if (ok && file != null && file.isFile()) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
                    byte[] bytes = new byte[(int) file.length()];
                    in.readFully(bytes);
                    b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
                } catch (IOException e) {
                    ok = false;
                }
            }
            if (file != null) file.delete();
            final String js = "window.onNativeTts && window.onNativeTts('" + id + "'," + ok + ",'" + b64 + "');";
            runOnUiThread(() -> web.evaluateJavascript(js, null));
        }

        void shutdown() {
            if (tts != null) { tts.shutdown(); tts = null; }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        if (ttsBridge != null) ttsBridge.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        finish();
    }
}

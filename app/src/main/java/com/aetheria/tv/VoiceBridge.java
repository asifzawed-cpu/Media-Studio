package com.aetheria.tv;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Native speech for the JARVIS assistant (window.AndroidVoice).
 * The Android WebView has no Web Speech API, so the page cannot listen or speak on its own.
 * Results go back to the page through window.__jarvisVoice(event, requestId, text).
 */
public class VoiceBridge {

    static final int REQ_MIC = 417;

    private final Activity act;
    private final WebView web;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private SpeechRecognizer rec = null;

    VoiceBridge(Activity act, WebView web) {
        this.act = act;
        this.web = web;
        tts = new TextToSpeech(act, status -> {
            ttsReady = status == TextToSpeech.SUCCESS;
            if (ttsReady) {
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { emit("speechstart", id, ""); }
                    @Override public void onDone(String id) { emit("speechdone", id, ""); }
                    @Override public void onError(String id) { emit("speechdone", id, ""); }
                });
            }
        });
    }

    // ---------- calls from the page ----------

    @JavascriptInterface
    public boolean available() {
        return SpeechRecognizer.isRecognitionAvailable(act);
    }

    @JavascriptInterface
    public boolean hasMic() {
        return act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @JavascriptInterface
    public void requestMic() {
        act.runOnUiThread(() -> {
            if (hasMic()) {
                emit("mic", "", "granted");
            } else {
                act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            }
        });
    }

    /** Called by MainActivity after the system microphone prompt. */
    void onMicResult(boolean granted) {
        emit("mic", "", granted ? "granted" : "denied");
    }

    @JavascriptInterface
    public void listen(final String lang, final String reqId) {
        act.runOnUiThread(() -> startListen(lang, reqId));
    }

    @JavascriptInterface
    public void stopListen() {
        act.runOnUiThread(this::stopRec);
    }

    @JavascriptInterface
    public void speak(final String text, final String lang, final String reqId) {
        act.runOnUiThread(() -> {
            if (!ttsReady || tts == null) {
                emit("error", reqId, "unavailable");
                emit("speechdone", reqId, "");
                return;
            }
            Locale loc = Locale.forLanguageTag((lang == null || lang.isEmpty()) ? "en-IN" : lang);
            int r = tts.setLanguage(loc);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.US);
            }
            tts.speak(text == null ? "" : text, TextToSpeech.QUEUE_FLUSH, null, reqId);
        });
    }

    @JavascriptInterface
    public void stopSpeak() {
        act.runOnUiThread(() -> {
            if (tts != null) tts.stop();
        });
    }

    // ---------- speech recognition (must run on the UI thread) ----------

    private int netRetry = 0;
    private boolean preferOffline = true;   // switches to online recognition once when the offline pack is missing

    private void startListen(final String lang, final String reqId) {
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            emit("error", reqId, "unavailable");
            emit("end", reqId, "");
            return;
        }
        if (!hasMic()) {
            emit("error", reqId, "not-allowed");
            emit("end", reqId, "");
            return;
        }
        stopRec();
        rec = SpeechRecognizer.createSpeechRecognizer(act);
        rec.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { emit("listening", reqId, ""); }
            @Override public void onBeginningOfSpeech() { emit("hearing", reqId, ""); }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int eventType, Bundle params) { }

            @Override
            public void onPartialResults(Bundle partial) {
                ArrayList<String> l = partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (l != null && !l.isEmpty()) emit("partial", reqId, l.get(0));
            }

            @Override
            public void onResults(Bundle results) {
                ArrayList<String> l = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                netRetry = 0;
                emit("final", reqId, (l == null || l.isEmpty()) ? "" : l.get(0));
                emit("end", reqId, "");
            }

            @Override
            public void onError(int error) {
                String name = errorName(error);
                if ("language".equals(name) && preferOffline) {
                    // No offline pack for this language on the phone: try the online recogniser once
                    preferOffline = false;
                    act.runOnUiThread(() -> startListen(lang, reqId));
                    return;
                }
                preferOffline = true;
                if ("network".equals(name) && netRetry < 1) {
                    netRetry++;
                    act.runOnUiThread(() -> startListen(lang, reqId));
                    return;
                }
                netRetry = 0;
                emit("error", reqId, name);
                emit("end", reqId, "");
            }
        });

        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, (lang == null || lang.isEmpty()) ? "en-IN" : lang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline);
        rec.startListening(i);
    }

    /** Maps Android recogniser errors to the names the web speech code already handles. */
    private static String errorName(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "no-speech";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "not-allowed";
            case SpeechRecognizer.ERROR_AUDIO:
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "busy";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
                return "network";
            case SpeechRecognizer.ERROR_CLIENT:
                return "aborted";
            case 10: // ERROR_TOO_MANY_REQUESTS
            case 11: // ERROR_SERVER_DISCONNECTED
                return "network";
            case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
            case 13: // ERROR_LANGUAGE_UNAVAILABLE
                return "language";
            default:
                return "unknown";
        }
    }

    private void stopRec() {
        if (rec != null) {
            try { rec.cancel(); } catch (Exception ignored) { }
            try { rec.destroy(); } catch (Exception ignored) { }
            rec = null;
        }
    }

    void shutdown() {
        stopRec();
        if (tts != null) {
            try { tts.shutdown(); } catch (Exception ignored) { }
            tts = null;
        }
    }

    // ---------- events to the page ----------

    private void emit(String event, String reqId, String text) {
        String js = "window.__jarvisVoice && window.__jarvisVoice("
                + JSONObject.quote(event) + ","
                + JSONObject.quote(reqId == null ? "" : reqId) + ","
                + JSONObject.quote(text == null ? "" : text) + ")";
        web.post(() -> web.evaluateJavascript(js, null));
    }
}

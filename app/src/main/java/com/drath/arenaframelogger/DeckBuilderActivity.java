package com.drath.arenaframelogger;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Deck builder: a local web page (assets/deckbuilder.html) in a WebView. The page keeps the
 * collection, decks and a card-data cache through the Android bridge below (stored as files in
 * the app's private storage), and looks cards up on Scryfall.
 */
public class DeckBuilderActivity extends Activity {

    private static final String TAG = "DeckBuilder";
    private static final int REQ_FILE = 7;
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        web.setBackgroundColor(0xFF141012);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Choose a file"), REQ_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/deckbuilder.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || fileCallback == null) return;
        Uri u = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
        fileCallback.onReceiveValue(u == null ? null : new Uri[]{u});
        fileCallback = null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Let the page close its own panels first.
        web.evaluateJavascript("window.onBack ? String(window.onBack()) : 'false'", r -> {
            if (!"\"true\"".equals(r)) DeckBuilderActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private File store(String key) {
        String safe = key.replaceAll("[^A-Za-z0-9_-]", "_");
        return new File(getFilesDir(), "deckbuilder_" + safe + ".json");
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = i.read(buf)) > 0) b.write(buf, 0, r);
            return b.toString("UTF-8");
        }
    }

    private void callJs(String fn, String id, int status, String body) {
        String js = "window." + fn + " && window." + fn + "(" + JSONObject.quote(id) + "," + status + ","
                + JSONObject.quote(body == null ? "" : body) + ")";
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
    }

    /** Methods the page can call as Android.name(...). They run on a background thread. */
    private class Bridge {

        @JavascriptInterface
        public String load(String key) {
            File f = store(key);
            if (!f.exists()) return "";
            try {
                return readAll(new FileInputStream(f));
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean save(String key, String value) {
            File f = store(key);
            File tmp = new File(f.getPath() + ".tmp");
            try (OutputStream os = new FileOutputStream(tmp)) {
                os.write(value.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                return false;
            }
            return tmp.renameTo(f);
        }

        @JavascriptInterface
        public String asset(String name) {
            try {
                return readAll(getAssets().open(name));
            } catch (Exception e) {
                return "";
            }
        }

        /** POSTs a body to Scryfall's /cards/collection; answers via window.__sf(id, status, text). */
        @JavascriptInterface
        public void scryfall(String id, String body) {
            new Thread(() -> {
                int code = 0;
                String text = "";
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL("https://api.scryfall.com/cards/collection").openConnection();
                    h.setRequestMethod("POST");
                    h.setDoOutput(true);
                    h.setConnectTimeout(20000);
                    h.setReadTimeout(30000);
                    h.setRequestProperty("Content-Type", "application/json");
                    h.setRequestProperty("Accept", "application/json");
                    h.setRequestProperty("User-Agent", "ArenaLogger/0.6");
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    h.setFixedLengthStreamingMode(b.length);
                    try (OutputStream os = h.getOutputStream()) { os.write(b); }
                    code = h.getResponseCode();
                    text = readAll(code >= 400 ? h.getErrorStream() : h.getInputStream());
                    h.disconnect();
                } catch (Exception e) {
                    Log.w(TAG, "scryfall failed", e);
                    text = String.valueOf(e.getMessage());
                }
                callJs("__sf", id, code, text);
            }).start();
        }

        @JavascriptInterface
        public void copy(String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = getSystemService(ClipboardManager.class);
                cm.setPrimaryClip(ClipData.newPlainText("Arena deck", text));
                Toast.makeText(DeckBuilderActivity.this, "Copied. In Arena: Decks → Import.", Toast.LENGTH_LONG).show();
            });
        }

        @JavascriptInterface
        public void toast(String text) {
            runOnUiThread(() -> Toast.makeText(DeckBuilderActivity.this, text, Toast.LENGTH_SHORT).show());
        }
    }
}

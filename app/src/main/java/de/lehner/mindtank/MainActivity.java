package de.lehner.mindtank;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity {
  private static final int MIC_REQ = 11;
  private static final int FILE_REQ = 12;
  private static final String REPO = "lehnerde1986-collab/mindtank";

  private static java.lang.ref.WeakReference<MainActivity> offen = new java.lang.ref.WeakReference<>(null);
  static void neuerEingang() { MainActivity a = offen.get(); if (a != null) a.ui.post(a::eingangHolen); }
  private void eingangHolen() { if (web != null) web.evaluateJavascript("window.mtEingang&&window.mtEingang()", null); }
  @Override protected void onResume() { super.onResume(); offen = new java.lang.ref.WeakReference<>(this); eingangHolen(); }

  private WebView web;
  private FrameLayout root;
  private final Handler ui = new Handler(Looper.getMainLooper());

  private SpeechRecognizer recognizer;
  private boolean listening = false;
  private String pendingLang = null;

  private TextToSpeech tts;
  private boolean ttsReady = false;

  private ValueCallback<Uri[]> fileCallback;

  private long downloadId = -1;
  private File downloadFile;
  private BroadcastReceiver downloadReceiver;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    WindowInsetsControllerCompat bars = new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
    bars.setAppearanceLightStatusBars(!night);
    bars.setAppearanceLightNavigationBars(!night);

    root = new FrameLayout(this);
    root.setBackgroundColor(ContextCompat.getColor(this, R.color.bg));
    web = new WebView(this);
    web.setBackgroundColor(ContextCompat.getColor(this, R.color.bg));
    root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    setContentView(root);

    // Ränder für Statusleiste, Navigationsleiste und Tastatur, damit nichts verdeckt wird
    ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
      Insets s = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
      Insets k = insets.getInsets(WindowInsetsCompat.Type.ime());
      v.setPadding(s.left, s.top, s.right, Math.max(s.bottom, k.bottom));
      return WindowInsetsCompat.CONSUMED;
    });

    WebSettings ws = web.getSettings();
    ws.setJavaScriptEnabled(true);
    ws.setDomStorageEnabled(true);
    ws.setDatabaseEnabled(true);
    ws.setMediaPlaybackRequiresUserGesture(false);
    ws.setAllowFileAccess(false);
    ws.setAllowContentAccess(true);
    ws.setSupportZoom(false);
    ws.setTextZoom(100);

    final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
        .addPathHandler("/bilder/", new WebViewAssetLoader.InternalStoragePathHandler(this, Eingang.bilder(this)))
        .build();
    web.setWebViewClient(new WebViewClient() {
      @Override
      public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        return loader.shouldInterceptRequest(request.getUrl());
      }
      @Override
      public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        Uri u = request.getUrl();
        if ("appassets.androidplatform.net".equals(u.getHost())) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
        return true;
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override
      public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        fileCallback = cb;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try { startActivityForResult(Intent.createChooser(i, "Sicherung wählen"), FILE_REQ); }
        catch (Exception e) { fileCallback = null; return false; }
        return true;
      }
    });
    web.addJavascriptInterface(new Bridge(), "Android");
    web.loadUrl("https://appassets.androidplatform.net/assets/index.html");

    tts = new TextToSpeech(this, status -> {
      if (status == TextToSpeech.SUCCESS) {
        tts.setLanguage(Locale.GERMANY);
        ttsReady = true;
      }
    });

    ui.postDelayed(this::checkUpdate, 2500);
  }

  // ---------- Brücke zur App-Oberfläche ----------
  private class Bridge {
    @JavascriptInterface public void srStart(String lang) { ui.post(() -> startListening(lang)); }
    @JavascriptInterface public void srStop() { ui.post(MainActivity.this::stopListening); }
    @JavascriptInterface public void speak(String text) {
      if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mt");
    }
    @JavascriptInterface public void stopSpeak() { if (ttsReady) tts.stop(); }
    @JavascriptInterface public void vibrate(int ms) {
      try {
        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (v != null) v.vibrate(VibrationEffect.createOneShot(Math.max(10, ms), VibrationEffect.DEFAULT_AMPLITUDE));
      } catch (Exception ignored) { }
    }
    @JavascriptInterface public boolean copy(String text) {
      try {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("Mind Tank", text));
        return true;
      } catch (Exception e) { return false; }
    }
    @JavascriptInterface public boolean saveFile(String name, String data) {
      try {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
        cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (u == null) return false;
        try (OutputStream o = getContentResolver().openOutputStream(u)) {
          if (o == null) return false;
          o.write(data.getBytes(StandardCharsets.UTF_8));
        }
        return true;
      } catch (Exception e) { return false; }
    }
    @JavascriptInterface public String eingang() { return Eingang.wartend(MainActivity.this); }
    @JavascriptInterface public void eingangFertig(String datei) {
      if (datei != null && datei.matches("[a-zA-Z0-9-]+\\.json")) new File(Eingang.ordner(MainActivity.this, "eingang"), datei).delete();
    }
    @JavascriptInterface public void tanks(String json) {
      try { Eingang.schreib(new File(getFilesDir(), "tanks.json"), json); } catch (Exception ignored) { }
    }
    @JavascriptInterface public void offen(String json) {
      try { Eingang.schreib(new File(getFilesDir(), "offen.json"), json); } catch (Exception ignored) { }
    }
    /** Räumt Bilder weg, die zu keiner Idee mehr gehören. Frische bleiben, falls die Idee noch unterwegs ist. */
    @JavascriptInterface public void bilderBehalten(String json) {
      try {
        JSONArray a = new JSONArray(json);
        java.util.HashSet<String> da = new java.util.HashSet<>();
        for (int i = 0; i < a.length(); i++) da.add(a.getString(i));
        File[] l = Eingang.bilder(MainActivity.this).listFiles();
        if (l != null) for (File f : l) if (!da.contains(f.getName()) && System.currentTimeMillis() - f.lastModified() > 86400000L) f.delete();
      } catch (Exception ignored) { }
    }
    @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }
  }

  private void js(String type, String text) {
    ui.post(() -> web.evaluateJavascript("window.__sr&&window.__sr(" + JSONObject.quote(type) + "," + JSONObject.quote(text == null ? "" : text) + ")", null));
  }

  // ---------- Spracherkennung (Google über Android) ----------
  private void startListening(String lang) {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      pendingLang = lang;
      requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQ);
      return;
    }
    if (!SpeechRecognizer.isRecognitionAvailable(this)) {
      js("error", "service-not-allowed");
      js("end", "");
      return;
    }
    if (recognizer == null) {
      recognizer = SpeechRecognizer.createSpeechRecognizer(this);
      recognizer.setRecognitionListener(listener);
    }
    Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang == null || lang.isEmpty() ? "de-DE" : lang);
    i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
    i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
    i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L);
    i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
    listening = true;
    try { recognizer.startListening(i); }
    catch (Exception e) { endSession(); }
  }

  private void stopListening() {
    if (recognizer != null && listening) {
      try { recognizer.stopListening(); } catch (Exception e) { endSession(); }
    } else {
      js("end", "");
    }
  }

  private void endSession() {
    if (listening) {
      listening = false;
      js("end", "");
    }
  }

  private final RecognitionListener listener = new RecognitionListener() {
    @Override public void onReadyForSpeech(Bundle b) { }
    @Override public void onBeginningOfSpeech() { }
    @Override public void onRmsChanged(float v) { }
    @Override public void onBufferReceived(byte[] bytes) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onEvent(int t, Bundle b) { }
    @Override public void onPartialResults(Bundle b) {
      ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) js("partial", r.get(0));
    }
    @Override public void onResults(Bundle b) {
      ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) js("final", r.get(0));
      endSession();
    }
    @Override public void onError(int error) {
      if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) js("error", "not-allowed");
      else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
          || error == SpeechRecognizer.ERROR_SERVER) js("error", "network");
      if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
        try { recognizer.destroy(); } catch (Exception ignored) { }
        recognizer = null;
      }
      // kurze Pause, damit ein Neustart nicht sofort wieder auf "beschäftigt" läuft
      ui.postDelayed(MainActivity.this::endSession, 150);
    }
  };

  @Override
  public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
    super.onRequestPermissionsResult(code, perms, results);
    if (code != MIC_REQ) return;
    if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
      String l = pendingLang; pendingLang = null;
      startListening(l);
    } else {
      pendingLang = null;
      js("error", "not-allowed");
      js("end", "");
    }
  }

  // ---------- Datei wählen (Sicherung importieren) ----------
  @Override
  protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code == FILE_REQ && fileCallback != null) {
      Uri[] r = (result == RESULT_OK && data != null && data.getData() != null) ? new Uri[]{data.getData()} : null;
      fileCallback.onReceiveValue(r);
      fileCallback = null;
    }
  }

  // ---------- Zurück-Taste ----------
  @Override
  public void onBackPressed() {
    web.evaluateJavascript("(window.mtBack&&window.mtBack())?1:0", v -> {
      if (!"1".equals(v)) MainActivity.super.onBackPressed();
    });
  }

  // ---------- Automatische Updates über GitHub ----------
  private void checkUpdate() {
    new Thread(() -> {
      try {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + REPO + "/releases/latest").openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        if (c.getResponseCode() != 200) return;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
          String line;
          while ((line = br.readLine()) != null) sb.append(line);
        }
        JSONObject j = new JSONObject(sb.toString());
        String digits = j.optString("tag_name", "").replaceAll("\\D", "");
        if (digits.isEmpty()) return;
        int latest = Integer.parseInt(digits);
        if (latest <= BuildConfig.VERSION_CODE) return;
        JSONArray assets = j.optJSONArray("assets");
        String url = null;
        if (assets != null) for (int i = 0; i < assets.length(); i++) {
          JSONObject a = assets.getJSONObject(i);
          if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break; }
        }
        if (url == null) return;
        final String u = url;
        ui.post(() -> askUpdate(latest, u));
      } catch (Exception ignored) { }
    }).start();
  }

  private void askUpdate(int version, String url) {
    if (isFinishing() || isDestroyed()) return;
    new AlertDialog.Builder(this)
        .setTitle("Neue Version")
        .setMessage("Mind Tank 1." + version + " ist da. Jetzt aktualisieren?\nDeine Ideen bleiben erhalten.")
        .setPositiveButton("Aktualisieren", (d, w) -> download(version, url))
        .setNegativeButton("Später", null)
        .show();
  }

  private void download(int version, String url) {
    try {
      File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
      downloadFile = new File(dir, "MindTank-" + version + ".apk");
      if (downloadFile.exists()) downloadFile.delete();
      DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
      DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
      r.setTitle("Mind Tank Update");
      r.setMimeType("application/vnd.android.package-archive");
      r.setDestinationUri(Uri.fromFile(downloadFile));
      r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
      if (downloadReceiver == null) {
        downloadReceiver = new BroadcastReceiver() {
          @Override public void onReceive(Context ctx, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id == downloadId) install();
          }
        };
        ContextCompat.registerReceiver(this, downloadReceiver,
            new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED);
      }
      downloadId = dm.enqueue(r);
      Toast.makeText(this, "Update wird geladen …", Toast.LENGTH_SHORT).show();
    } catch (Exception e) {
      Toast.makeText(this, "Update konnte nicht geladen werden", Toast.LENGTH_LONG).show();
    }
  }

  private void install() {
    try {
      if (downloadFile == null || !downloadFile.exists()) return;
      Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", downloadFile);
      Intent i = new Intent(Intent.ACTION_VIEW);
      i.setDataAndType(uri, "application/vnd.android.package-archive");
      i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(i);
    } catch (Exception e) {
      Toast.makeText(this, "Installation konnte nicht gestartet werden", Toast.LENGTH_LONG).show();
    }
  }

  @Override
  protected void onDestroy() {
    try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) { }
    try { if (tts != null) tts.shutdown(); } catch (Exception ignored) { }
    try { if (downloadReceiver != null) unregisterReceiver(downloadReceiver); } catch (Exception ignored) { }
    if (web != null) web.destroy();
    super.onDestroy();
  }
}

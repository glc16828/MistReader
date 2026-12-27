package cn.mist.reader;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.zip.*;
import org.json.*;

public class Main extends Activity {
  WebView w;
  String origin = "https://reader.invalid/";
  int kind;
  boolean useVolume, fullscreen, darkTheme;
  LensEffect effect;
  boolean lensDisabled;
  SharedPreferences prefs;
  boolean allowLens;

  @Override
  protected void onResume() {
    super.onResume();
    boolean reduce = prefs.getBoolean("reduce", false);
    allowLens = !reduce && prefs.getBoolean("lens", true);
    if (!allowLens && effect != null && Build.VERSION.SDK_INT >= 33) w.setRenderEffect(null);
    js("window.refreshAppearance && window.refreshAppearance()");
  }

  void applyBars() {
    int c = fullscreen ? 0xff090a0e : darkTheme ? 0xff101115 : 0xfffafafa;
    getWindow().setStatusBarColor(c);
    getWindow().setNavigationBarColor(c);
    int icons =
        darkTheme
            ? 0
            : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            fullscreen
                ? View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : icons);
  }

  @Override
  public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    if (focused && fullscreen) applyBars();
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    int code = event.getKeyCode();
    if (useVolume && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) {
      if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
        js(
            "window.volumeStep && window.volumeStep("
                + (code == KeyEvent.KEYCODE_VOLUME_DOWN ? 1 : -1)
                + ")");
      return true;
    }
    return super.dispatchKeyEvent(event);
  }

  // Keep newer framework types isolated from devices below API 33.
  @android.annotation.TargetApi(33)
  static final class LensEffect {
    private final android.graphics.RuntimeShader shader;

    LensEffect(Activity a) throws IOException {
      try (InputStream stream = a.getAssets().open("lens.agsl");
          Scanner scanner = new Scanner(stream, "UTF-8")) {
        shader = new android.graphics.RuntimeShader(scanner.useDelimiter("\\A").next());
      }
    }

    void draw(WebView view, float x, float y, float width, float height) {
      if (width <= 0 || height <= 0) {
        view.setRenderEffect(null);
        return;
      }
      shader.setFloatUniform(
          "bounds",
          x * view.getWidth(),
          y * view.getHeight(),
          width * view.getWidth(),
          height * view.getHeight());
      view.setRenderEffect(
          android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "surfaceImage"));
    }
  }

  public void onCreate(Bundle b) {
    super.onCreate(b);
    prefs = getSharedPreferences("display", MODE_PRIVATE);
    w = new WebView(this);
    setContentView(w);
    WebSettings s = w.getSettings();
    s.setJavaScriptEnabled(true);
    s.setBuiltInZoomControls(true);
    s.setDisplayZoomControls(false);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    w.getSettings().setAllowFileAccessFromFileURLs(false);
    w.getSettings().setAllowUniversalAccessFromFileURLs(false);
    w.addJavascriptInterface(new Bridge(), "Mist");
    w.setWebChromeClient(new WebChromeClient());
    w.setWebViewClient(
        new WebViewClient() {
          public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return true;
          }

          public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            String p = u.getPath();
            try {
              if (!u.toString().startsWith(origin)) throw new IOException();
              if (p.equals("/rules")) {
                FileInputStream rules = openFileInput("rules");
                deleteFile("rules");
                return response("text/plain", rules);
              }
              if (p.equals("/get") || p.equals("/img")) return get(u, p.equals("/img"));
              if (p.matches("/local/[0-9]+/[0-9]+"))
                return response(
                    "image/jpeg", new FileInputStream(new File(getFilesDir(), p.substring(7))));
              if (!p.matches("/[a-z0-9.]+")) throw new IOException();
              return response(
                  p.endsWith(".html")
                      ? "text/html"
                      : p.endsWith(".js")
                          ? "application/javascript"
                          : p.endsWith(".css")
                              ? "text/css"
                              : p.endsWith(".jpg") ? "image/jpeg" : "application/octet-stream",
                  getAssets().open(p.substring(1)));
            } catch (Exception e) {
              WebResourceResponse a =
                  response("text/plain", new ByteArrayInputStream(e.toString().getBytes()));
              a.setStatusCodeAndReasonPhrase(502, "Error");
              return a;
            }
          }
        });
    w.loadUrl(origin + "index.html");
  }

  public void onBackPressed() {
    w.evaluateJavascript(
        "back() ",
        v -> {
          if (!"true".equals(v)) finish();
        });
  }

  public class Bridge {
    @JavascriptInterface
    public boolean reduceMotion() {
      return prefs.getBoolean("reduce", false);
    }

    @JavascriptInterface
    public void settings() {
      runOnUiThread(
          () ->
              startActivity(
                  new Intent(Main.this, SettingsActivity.class).putExtra("dark", darkTheme)));
    }

    @JavascriptInterface
    public void feedback() {
      if (prefs.getBoolean("touch", false))
        runOnUiThread(
            () -> w.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY));
    }

    @JavascriptInterface
    public void theme(boolean dark) {
      runOnUiThread(
          () -> {
            darkTheme = dark;
            applyBars();
          });
    }

    @JavascriptInterface
    public void volumeEnabled(boolean enabled) {
      runOnUiThread(() -> useVolume = enabled);
    }

    @JavascriptInterface
    public void immersive(boolean enabled) {
      runOnUiThread(
          () -> {
            fullscreen = enabled && prefs.getBoolean("immersive", true);
            w.setKeepScreenOn(enabled && prefs.getBoolean("awake", false));
            applyBars();
          });
    }

    @JavascriptInterface
    public void lens(float x, float y, float width, float height) {
      if (Build.VERSION.SDK_INT < 33) return;
      runOnUiThread(
          () -> {
            if (!allowLens || lensDisabled || !w.isHardwareAccelerated() || isDestroyed()) return;
            try {
              if (effect == null) {
                if (width <= 0 || height <= 0) return;
                effect = new LensEffect(Main.this);
              }
              effect.draw(w, x, y, width, height);
            } catch (RuntimeException | IOException e) {
              lensDisabled = true;
              w.setRenderEffect(null);
            }
          });
    }

    @JavascriptInterface
    public void choose(int n) {
      runOnUiThread(
          () -> {
            kind = n;
            Intent i =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(n == 2 ? "image/*" : "*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, n == 2);
            startActivityForResult(i, 1);
          });
    }

    @JavascriptInterface
    public void remove(String id) {
      if (id.matches("[0-9]+")) clear(new File(getFilesDir(), id));
    }
  }

  void clear(File d) {
    File[] fs = d.listFiles();
    if (fs != null) for (File f : fs) f.delete();
    d.delete();
  }

  WebResourceResponse response(String type, InputStream stream) {
    return new WebResourceResponse(type, "UTF-8", stream);
  }

  byte[] read(InputStream in, int max) throws Exception {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    byte[] buf = new byte[16384];
    int n;
    while ((n = in.read(buf)) != -1) {
      if (o.size() + n > max) throw new IOException("文件过大");
      o.write(buf, 0, n);
    }
    return o.toByteArray();
  }

  String unpack(byte[] a, String cs) throws Exception {
    String t = new String(a, cs).replace("\uFEFF", "").trim();
    if (t.startsWith("{") || t.startsWith("[") || t.startsWith("<")) return t;
    if (t.startsWith("eJ")
        || t.startsWith("eN")
        || t.startsWith("H4s")
        || t.startsWith("W3")
        || t.startsWith("ey")) {
      byte[] b = android.util.Base64.decode(t, 0);
      InputStream z = new ByteArrayInputStream(b);
      if (b[0] == 120) z = new InflaterInputStream(z);
      else if (b[0] == 31) z = new GZIPInputStream(z);
      return new String(read(z, 24000000), "UTF-8");
    }
    return t;
  }

  WebResourceResponse get(Uri u, boolean img) throws Exception {
    URL url = new URL(u.getQueryParameter("url"));
    for (int hop = 0; hop < 6; hop++) {
      if (!Arrays.asList("http", "https").contains(url.getProtocol()) || url.getUserInfo() != null)
        throw new IOException();
      for (InetAddress a : InetAddress.getAllByName(url.getHost()))
        if (a.isAnyLocalAddress()
            || a.isLoopbackAddress()
            || a.isLinkLocalAddress()
            || a.isSiteLocalAddress()
            || a.isMulticastAddress()
            || (a.getAddress().length == 16 && (a.getAddress()[0] & 254) == 252))
          throw new IOException("仅支持公网");
      HttpURLConnection h = (HttpURLConnection) url.openConnection();
      h.setInstanceFollowRedirects(false);
      h.setConnectTimeout(9000);
      h.setReadTimeout(14000);
      h.setRequestProperty(
          "User-Agent",
          "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0"
              + " Mobile Safari/537.36");
      String ref = u.getQueryParameter("ref");
      if (ref != null && ref.startsWith("http") && ref.indexOf(10) < 0 && ref.indexOf(13) < 0)
        h.setRequestProperty("Referer", ref);
      int code = h.getResponseCode();
      if (code >= 300 && code < 400) {
        url = new URL(url, h.getHeaderField("Location"));
        h.disconnect();
        continue;
      }
      if (code != 200) {
        h.disconnect();
        throw new IOException("HTTP " + code);
      }
      String type = String.valueOf(h.getContentType()).toLowerCase(Locale.US);
      if (img)
        return response(
            type.startsWith("image/") ? type.split(";")[0] : "image/jpeg", h.getInputStream());
      try (InputStream in = h.getInputStream()) {
        String t = unpack(read(in, 12000000), type.contains("gb") ? "GB18030" : "UTF-8");
        WebResourceResponse res =
            response("text/plain", new ByteArrayInputStream(t.getBytes("UTF-8")));
        res.setResponseHeaders(Collections.singletonMap("X-Base", url.toExternalForm()));
        return res;
      }
    }
    throw new IOException("重定向过多");
  }

  String name(Uri u) {
    try (android.database.Cursor c = getContentResolver().query(u, null, null, null, null)) {
      if (c.moveToFirst()) return c.getString(c.getColumnIndexOrThrow("_display_name"));
    } catch (Exception ignored) {
    }
    return "本地漫画";
  }

  void js(String s) {
    runOnUiThread(() -> w.evaluateJavascript(s, null));
  }

  long total;

  synchronized void load(Intent data, int mode) {
    String id = String.valueOf(System.currentTimeMillis());
    File dir = new File(getFilesDir(), id);
    try {
      if (mode == 0) {
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
          String t = unpack(read(in, 12000000), "UTF-8");
          try (FileOutputStream out = openFileOutput("rules", 0)) {
            out.write(t.getBytes("UTF-8"));
          }
          js("importFile()");
        }
        return;
      }
      dir.mkdir();
      total = 0;
      TreeMap<String, Integer> files = new TreeMap<>();
      String title;
      if (mode == 1) {
        Uri u = data.getData();
        title = name(u).replaceFirst("(?i)\\.(zip|cbz)$", "");
        try (ZipInputStream z =
            new ZipInputStream(
                new BufferedInputStream(getContentResolver().openInputStream(u)),
                java.nio.charset.Charset.forName("GB18030"))) {
          ZipEntry e;
          while ((e = z.getNextEntry()) != null) {
            String n = e.getName();
            if (total > 900000000) throw new IOException("请拆分文件");
            if (!n.startsWith("__MACOSX") && n.matches("(?i).*\\.(png|jpe?g|webp|gif|avif)$"))
              save(dir, files, n, z);
            else if (!e.isDirectory()) total += read(z, 16000000).length;
          }
        }
      } else {
        ClipData list = data.getClipData();
        int size = list == null ? 1 : list.getItemCount();
        title = "相册 · " + size + " 页";
        for (int i = 0; i < size; i++) {
          Uri u = list == null ? data.getData() : list.getItemAt(i).getUri();
          try (InputStream in = getContentResolver().openInputStream(u)) {
            save(dir, files, name(u), in);
          }
        }
      }
      if (files.isEmpty()) throw new IOException("没有找到图片");
      JSONArray pages = new JSONArray();
      for (String n : files.keySet()) pages.put(new JSONArray().put(n).put(files.get(n)));
      js("localBook('" + id + "'," + JSONObject.quote(title) + "," + pages + ")");
    } catch (Exception e) {
      clear(dir);
      js("toast(" + JSONObject.quote("导入失败 " + e.getMessage()) + ")");
    }
  }

  void save(File dir, TreeMap<String, Integer> files, String n, InputStream in) throws Exception {
    int i = files.size();
    if (i >= 3000 || total > 900000000) throw new IOException("请拆分文件");
    byte[] buffer = new byte[32768];
    int bytes = 0, nRead;
    try (FileOutputStream out = new FileOutputStream(new File(dir, "" + i))) {
      while ((nRead = in.read(buffer)) != -1) {
        bytes += nRead;
        total += nRead;
        if (bytes > 32000000 || total > 900000000) throw new IOException("请拆分文件或压缩图片");
        out.write(buffer, 0, nRead);
      }
    }
    files.put(n + "#" + i, i);
  }

  protected void onActivityResult(int a, int r, Intent data) {
    super.onActivityResult(a, r, data);
    if (r == RESULT_OK && data != null) {
      int m = kind;
      js("toast('正在导入…')");
      new Thread(() -> load(data, m)).start();
    }
  }
}

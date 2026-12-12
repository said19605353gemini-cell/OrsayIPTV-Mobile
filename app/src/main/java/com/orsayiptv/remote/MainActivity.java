package com.orsayiptv.remote;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK_M3U = 4102;
    private static final String PREFS_NAME = "orsay_iptv_prefs";
    private static final String DEFAULT_SERVER_URL = "http://127.0.0.1:8787";
    private static final String DEFAULT_PC_URL = "http://192.168.1.6:8787";
    private static final String DEFAULT_TV_IP = "192.168.1.9";

    private WebView webView;
    private SharedPreferences prefs;
    private LocalBridgeServer localServer;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        localServer = new LocalBridgeServer(this);
        localServer.start();

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF09111E);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new OrsayBridge(), "OrsayAndroid");

        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
        if (localServer != null) {
            localServer.stop();
        }
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_M3U && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            executor.execute(() -> {
                try {
                    String displayName = queryFileName(uri);
                    byte[] bytes = readUriBytes(uri, 4 * 1024 * 1024);
                    String nameB64 = Base64.encodeToString(displayName.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    String bodyB64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
                    runOnUiThread(() -> {
                        if (webView != null) {
                            webView.evaluateJavascript(
                                "window.onAndroidM3uPicked('" + nameB64 + "','" + bodyB64 + "');",
                                null
                            );
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(() -> Toast.makeText(
                        MainActivity.this,
                        "Dosya okunamadi: " + e.getMessage(),
                        Toast.LENGTH_LONG
                    ).show());
                }
            });
        }
    }

    private String queryFileName(Uri uri) {
        String name = "telefon_liste.m3u";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.getString(idx) != null) {
                    name = c.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private byte[] readUriBytes(Uri uri, int maxBytes) throws Exception {
        try (InputStream is = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (is == null) {
                throw new IllegalStateException("Dosya akisi acilamadi");
            }
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                if (total + n > maxBytes) {
                    throw new IllegalStateException("Dosya 4 MB sinirini asiyor");
                }
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        }
    }

    private String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    public class OrsayBridge {

        @JavascriptInterface
        public String getServerUrl() {
            return prefs.getString("server_url", DEFAULT_SERVER_URL);
        }

        @JavascriptInterface
        public void setServerUrl(String url) {
            if (url != null && !url.trim().isEmpty()) {
                prefs.edit().putString("server_url", url.trim()).apply();
            }
        }

        @JavascriptInterface
        public String getPcUrl() {
            return prefs.getString("pc_url", DEFAULT_PC_URL);
        }

        @JavascriptInterface
        public void setPcUrl(String url) {
            if (url != null && !url.trim().isEmpty()) {
                prefs.edit().putString("pc_url", url.trim()).apply();
            }
        }

        @JavascriptInterface
        public String getPhoneIp() {
            return LocalBridgeServer.getPhoneIp();
        }

        @JavascriptInterface
        public String getTvIp() {
            return prefs.getString("tv_ip", DEFAULT_TV_IP);
        }

        @JavascriptInterface
        public void setTvIp(String ip) {
            if (ip != null && !ip.trim().isEmpty()) {
                prefs.edit().putString("tv_ip", ip.trim()).apply();
            }
        }

        @JavascriptInterface
        public void pickM3uFile() {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                startActivityForResult(intent, REQ_PICK_M3U);
            });
        }

        @JavascriptInterface
        public void showToast(final String msg) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void httpAsync(final String reqId, final String method, final String urlStr, final String jsonBody) {
            executor.execute(() -> {
                int code = 0;
                String respText = "";
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(urlStr);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(12000);
                    conn.setRequestMethod(method);
                    if ("POST".equalsIgnoreCase(method)) {
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                        byte[] payload = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(payload);
                        }
                    }
                    code = conn.getResponseCode();
                    InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                    if (is != null) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = is.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                        }
                        respText = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                        is.close();
                    }
                } catch (Exception e) {
                    String errMsg = e.getMessage() != null ? e.getMessage().replace("\"", "'") : "Baglanti hatasi";
                    respText = "{\"ok\":false,\"error\":\"" + errMsg + "\"}";
                } finally {
                    if (conn != null) conn.disconnect();
                }

                final int finalCode = code;
                final String b64 = Base64.encodeToString(respText.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                            "window.onAndroidHttpResult('" + reqId + "'," + finalCode + ",'" + b64 + "');",
                            null
                        );
                    }
                });
            });
        }

        @JavascriptInterface
        public void directUpnpAsync(final String reqId, final String tvIp, final String action, final String argVal) {
            executor.execute(() -> {
                String path = "/smp_13_";
                String urn = "urn:schemas-upnp-org:service:RenderingControl:1";
                String soapActionName;
                String innerXml;

                if ("setVolume".equals(action)) {
                    soapActionName = "SetVolume";
                    innerXml = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>" + escapeXml(argVal) + "</DesiredVolume>";
                } else if ("setMute".equals(action)) {
                    soapActionName = "SetMute";
                    innerXml = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>" + ("1".equals(argVal) ? "1" : "0") + "</DesiredMute>";
                } else if ("dlnaPlay".equals(action)) {
                    path = "/smp_19_";
                    urn = "urn:schemas-upnp-org:service:AVTransport:1";
                    soapActionName = "SetAVTransportURI";
                    innerXml = "<InstanceID>0</InstanceID><CurrentURI>" + escapeXml(argVal) + "</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>";
                } else {
                    soapActionName = "GetVolume";
                    innerXml = "<InstanceID>0</InstanceID><Channel>Master</Channel>";
                }

                String envelope =
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                    "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                    "<s:Body><u:" + soapActionName + " xmlns:u=\"" + urn + "\">" + innerXml + "</u:" + soapActionName + "></s:Body></s:Envelope>";

                int status = sendSoap(tvIp, 7676, path, urn, soapActionName, envelope);
                if (status == 200 && "dlnaPlay".equals(action)) {
                    String playEnv =
                        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                        "<s:Body><u:Play xmlns:u=\"" + urn + "\"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play></s:Body></s:Envelope>";
                    status = sendSoap(tvIp, 7676, path, urn, "Play", playEnv);
                }
                final int finalStatus = status;
                final String msg = Base64.encodeToString(
                    ("{\"ok\":" + (finalStatus >= 200 && finalStatus < 300) + ",\"status\":" + finalStatus + "}").getBytes(StandardCharsets.UTF_8),
                    Base64.NO_WRAP
                );
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                            "window.onAndroidHttpResult('" + reqId + "'," + finalStatus + ",'" + msg + "');",
                            null
                        );
                    }
                });
            });
        }

        private int sendSoap(String tvIp, int port, String path, String urn, String action, String body) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + tvIp + ":" + port + path);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(4500);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
                conn.setRequestProperty("SOAPACTION", "\"" + urn + "#" + action + "\"");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
                return conn.getResponseCode();
            } catch (Exception e) {
                return 0;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }
}

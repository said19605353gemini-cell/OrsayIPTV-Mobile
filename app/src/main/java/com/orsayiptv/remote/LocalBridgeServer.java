package com.orsayiptv.remote;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LocalBridgeServer {

    public static final int PORT = 8787;

    private final File listsDir;
    private final File labelsFile;
    private final ExecutorService workers = Executors.newCachedThreadPool();

    private ServerSocket serverSocket;
    private volatile boolean running = false;

    private final Object stateLock = new Object();
    private JSONObject tvState = null;
    private long tvLastSeenMs = 0;
    private String tvRemoteIp = "";
    private final List<JSONObject> commandQueue = new ArrayList<>();

    public LocalBridgeServer(Context ctx) {
        this.listsDir = new File(ctx.getFilesDir(), "lists");
        if (!this.listsDir.exists()) {
            this.listsDir.mkdirs();
        }
        this.labelsFile = new File(this.listsDir, "labels.json");
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        Thread acceptThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", PORT));
                while (running && serverSocket != null && !serverSocket.isClosed()) {
                    final Socket sock = serverSocket.accept();
                    workers.execute(() -> handleClient(sock));
                }
            } catch (Exception ignored) {
            }
        }, "OrsayLocalHttp");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (Exception ignored) {
        }
        workers.shutdownNow();
    }

    public static String getPhoneIp() {
        String fallback = "";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null) {
                            if (ip.startsWith("192.168.")) {
                                return ip;
                            }
                            if (fallback.isEmpty()) {
                                fallback = ip;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback.isEmpty() ? "127.0.0.1" : fallback;
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(10000);
            InputStream is = sock.getInputStream();
            OutputStream os = sock.getOutputStream();

            String rawHeader = readHeaderBlock(is);
            if (rawHeader == null || rawHeader.isEmpty()) {
                sock.close();
                return;
            }

            String[] headerLines = rawHeader.split("\r\n");
            String[] reqParts = headerLines[0].split(" ");
            if (reqParts.length < 2) {
                sock.close();
                return;
            }
            String method = reqParts[0].toUpperCase(Locale.US);
            String fullUrl = reqParts[1];
            String path = fullUrl;
            int qIdx = fullUrl.indexOf('?');
            if (qIdx >= 0) {
                path = fullUrl.substring(0, qIdx);
            }

            int contentLength = 0;
            for (int i = 1; i < headerLines.length; i++) {
                int c = headerLines[i].indexOf(':');
                if (c > 0) {
                    String k = headerLines[i].substring(0, c).trim().toLowerCase(Locale.US);
                    String v = headerLines[i].substring(c + 1).trim();
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Integer.parseInt(v);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            String bodyText = "";
            if (contentLength > 0 && contentLength <= 5 * 1024 * 1024) {
                byte[] bodyBytes = readExact(is, contentLength);
                bodyText = new String(bodyBytes, StandardCharsets.UTF_8);
            }

            String remoteIp = "";
            if (sock.getInetAddress() != null) {
                remoteIp = sock.getInetAddress().getHostAddress();
            }

            routeRequest(os, method, path, bodyText, remoteIp);
            os.flush();
        } catch (Exception ignored) {
        } finally {
            try {
                sock.close();
            } catch (Exception ignored2) {
            }
        }
    }

    private void routeRequest(OutputStream os, String method, String path, String bodyText, String remoteIp) throws Exception {
        if ("OPTIONS".equals(method)) {
            writeResponse(os, 204, "text/plain; charset=utf-8", new byte[0]);
            return;
        }

        if ("GET".equals(method) && "/api/ping".equals(path)) {
            JSONObject obj = new JSONObject();
            obj.put("ok", true);
            obj.put("role", "orsay-remote");
            obj.put("mode", "android");
            obj.put("port", PORT);
            obj.put("ip", getPhoneIp());
            writeJson(os, 200, obj);
            return;
        }

        if ("POST".equals(method) && "/api/tv/heartbeat".equals(path)) {
            JSONArray cmdsOut = new JSONArray();
            synchronized (stateLock) {
                if (bodyText != null && !bodyText.isEmpty()) {
                    try {
                        tvState = new JSONObject(bodyText);
                    } catch (Exception ignored) {
                    }
                }
                tvLastSeenMs = System.currentTimeMillis();
                tvRemoteIp = remoteIp;
                for (JSONObject c : commandQueue) {
                    cmdsOut.put(c);
                }
                commandQueue.clear();
            }
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("commands", cmdsOut);
            writeJson(os, 200, res);
            return;
        }

        if ("GET".equals(method) && "/api/status".equals(path)) {
            JSONObject res = new JSONObject();
            synchronized (stateLock) {
                Long ago = tvLastSeenMs > 0 ? ((System.currentTimeMillis() - tvLastSeenMs) / 1000L) : null;
                boolean online = (ago != null && ago <= 6L);
                res.put("tvOnline", online);
                res.put("lastSeenAgoSec", ago == null ? JSONObject.NULL : ago);
                res.put("tvIp", (tvRemoteIp != null && !tvRemoteIp.isEmpty()) ? tvRemoteIp : "192.168.1.9");
                res.put("defaultTvIp", "192.168.1.9");
                res.put("tvState", tvState == null ? JSONObject.NULL : tvState);
            }
            res.put("phoneIp", getPhoneIp());
            res.put("port", PORT);
            res.put("mode", "android");
            writeJson(os, 200, res);
            return;
        }

        if ("POST".equals(method) && "/api/command".equals(path)) {
            JSONObject cmd;
            try {
                cmd = new JSONObject(bodyText);
            } catch (Exception e) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Gecersiz JSON");
                writeJson(os, 400, err);
                return;
            }
            if (!cmd.has("type")) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Komut type eksik");
                writeJson(os, 400, err);
                return;
            }
            int qLen;
            synchronized (stateLock) {
                commandQueue.add(cmd);
                qLen = commandQueue.size();
            }
            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("queueLength", qLen);
            writeJson(os, 200, ok);
            return;
        }

        if ("GET".equals(method) && "/api/lists".equals(path)) {
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("lists", buildSavedLists());
            res.put("usbDrives", new JSONArray());
            writeJson(os, 200, res);
            return;
        }

        if ("GET".equals(method) && path.startsWith("/lists/")) {
            String rawName = URLDecoder.decode(path.substring("/lists/".length()), "UTF-8");
            String safeName = new File(rawName).getName();
            File f = new File(listsDir, safeName);
            if (!safeName.isEmpty() && f.exists() && f.isFile()) {
                byte[] data = readFileBytes(f);
                writeResponse(os, 200, "audio/x-mpegurl; charset=utf-8", data);
            } else {
                writeResponse(os, 404, "text/plain; charset=utf-8", "Liste bulunamadi".getBytes(StandardCharsets.UTF_8));
            }
            return;
        }

        if ("POST".equals(method) && "/api/list/upload".equals(path)) {
            JSONObject reqJson;
            try {
                reqJson = new JSONObject(bodyText);
            } catch (Exception e) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Gecersiz JSON");
                writeJson(os, 400, err);
                return;
            }
            String label = reqJson.optString("name", "").trim();
            String origFilename = reqJson.optString("filename", "").trim();
            String content = reqJson.optString("content", "").trim();
            String remoteUrl = reqJson.optString("url", "").trim();
            boolean openNow = reqJson.optBoolean("openNow", false);

            if (content.isEmpty() && !remoteUrl.isEmpty()) {
                try {
                    content = downloadRemoteText(remoteUrl, 0);
                } catch (Exception e) {
                    JSONObject err = new JSONObject();
                    err.put("ok", false);
                    err.put("error", "URL indirilemedi: " + (e.getMessage() != null ? e.getMessage() : "Hata"));
                    writeJson(os, 400, err);
                    return;
                }
            }

            int chCount = countChannels(content);
            if (chCount <= 0) {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("error", "Gecerli yayin linki bulunamadi (http:// veya .m3u8 icermeli).");
                writeJson(os, 400, err);
                return;
            }

            if (label.isEmpty()) {
                if (!origFilename.isEmpty()) {
                    label = origFilename.replaceAll("(?i)\\.(m3u8?|txt)$", "").replaceAll("[_-]+", " ").trim();
                } else {
                    label = "Telefon Liste";
                }
            }

            String safeFile = sanitizeSlug(!origFilename.isEmpty() ? origFilename : label) + ".m3u";
            File outFile = new File(listsDir, safeFile);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
            }
            saveLabelMapping(safeFile, label);

            String phoneIp = getPhoneIp();
            String listUrl = "http://" + phoneIp + ":" + PORT + "/lists/" + URLEncoder.encode(safeFile, "UTF-8").replace("+", "%20");

            JSONObject addBoxCmd = new JSONObject();
            addBoxCmd.put("type", "ADD_BOX");
            addBoxCmd.put("label", label);
            addBoxCmd.put("filename", safeFile);
            addBoxCmd.put("badge", "TEL");
            addBoxCmd.put("url", listUrl);
            addBoxCmd.put("content", content);
            addBoxCmd.put("openNow", openNow);

            synchronized (stateLock) {
                commandQueue.add(addBoxCmd);
            }

            JSONObject ok = new JSONObject();
            ok.put("ok", true);
            ok.put("label", label);
            ok.put("filename", safeFile);
            ok.put("channelCount", chCount);
            ok.put("phoneSaved", true);
            ok.put("usbSaved", false);
            ok.put("listUrl", listUrl);
            writeJson(os, 200, ok);
            return;
        }

        JSONObject notFound = new JSONObject();
        notFound.put("ok", false);
        notFound.put("error", "Bulunamadi");
        writeJson(os, 404, notFound);
    }

    private JSONArray buildSavedLists() {
        JSONArray arr = new JSONArray();
        Map<String, String> labels = loadLabelMappings();
        String phoneIp = getPhoneIp();
        File[] files = listsDir.listFiles();
        if (files == null) {
            return arr;
        }
        int idx = 1;
        for (File f : files) {
            String n = f.getName();
            if (!f.isFile() || (!n.toLowerCase(Locale.US).endsWith(".m3u") && !n.toLowerCase(Locale.US).endsWith(".m3u8"))) {
                continue;
            }
            try {
                JSONObject item = new JSONObject();
                String lbl = labels.containsKey(n) ? labels.get(n) : n.replaceAll("(?i)\\.(m3u8?)$", "").replaceAll("[_-]+", " ");
                item.put("id", "tel_" + (idx++));
                item.put("label", lbl);
                item.put("badge", "TEL");
                item.put("url", "http://" + phoneIp + ":" + PORT + "/lists/" + URLEncoder.encode(n, "UTF-8").replace("+", "%20"));
                arr.put(item);
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    private Map<String, String> loadLabelMappings() {
        Map<String, String> map = new HashMap<>();
        if (!labelsFile.exists()) {
            return map;
        }
        try {
            String txt = new String(readFileBytes(labelsFile), StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(txt);
            JSONArray keys = obj.names();
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    String k = keys.getString(i);
                    map.put(k, obj.optString(k, k));
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private void saveLabelMapping(String filename, String label) {
        try {
            Map<String, String> map = loadLabelMappings();
            map.put(filename, label);
            JSONObject obj = new JSONObject(map);
            try (FileOutputStream fos = new FileOutputStream(labelsFile)) {
                fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static String sanitizeSlug(String raw) {
        if (raw == null) raw = "Liste";
        String s = raw
                .replace("ç", "c").replace("Ç", "C")
                .replace("ğ", "g").replace("Ğ", "G")
                .replace("ı", "i").replace("İ", "I")
                .replace("ö", "o").replace("Ö", "O")
                .replace("ş", "s").replace("Ş", "S")
                .replace("ü", "u").replace("Ü", "U");
        s = s.replaceAll("(?i)\\.(m3u8?|txt)$", "")
                .replaceAll("[^A-Za-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        return s.isEmpty() ? ("Liste_" + System.currentTimeMillis()) : s;
    }

    private static int countChannels(String txt) {
        if (txt == null) return 0;
        String[] lines = txt.split("\\r?\\n");
        int count = 0;
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            String low = t.toLowerCase(Locale.US);
            if (low.startsWith("http://") || low.startsWith("https://") || low.startsWith("rtmp://") || low.contains(".m3u8") || low.contains(".ts")) {
                count++;
            }
        }
        return count;
    }

    private static String downloadRemoteText(String targetUrl, int hops) throws Exception {
        if (hops > 4 || (!targetUrl.toLowerCase(Locale.US).startsWith("http://") && !targetUrl.toLowerCase(Locale.US).startsWith("https://"))) {
            throw new IllegalArgumentException("Gecersiz URL");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl).openConnection();
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", "OrsayIPTV-Mobile/1.0");
        int code = conn.getResponseCode();
        if (code >= 300 && code < 400) {
            String loc = conn.getHeaderField("Location");
            conn.disconnect();
            if (loc != null && !loc.isEmpty()) {
                URL next = new URL(new URL(targetUrl), loc);
                return downloadRemoteText(next.toString(), hops + 1);
            }
        }
        if (code < 200 || code >= 300) {
            conn.disconnect();
            throw new IllegalStateException("HTTP " + code);
        }
        try (InputStream is = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static String readHeaderBlock(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int prev3 = 0, prev2 = 0, prev1 = 0, b;
        while ((b = is.read()) != -1) {
            bos.write(b);
            if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') {
                return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
            }
            prev3 = prev2;
            prev2 = prev1;
            prev1 = b;
            if (bos.size() > 32768) {
                break;
            }
        }
        return null;
    }

    private static byte[] readExact(InputStream is, int len) throws Exception {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = is.read(buf, off, len - off);
            if (n <= 0) break;
            off += n;
        }
        if (off < len) {
            byte[] trimmed = new byte[off];
            System.arraycopy(buf, 0, trimmed, 0, off);
            return trimmed;
        }
        return buf;
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static void writeJson(OutputStream os, int status, JSONObject obj) throws Exception {
        writeResponse(os, status, "application/json; charset=utf-8", obj.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void writeResponse(OutputStream os, int status, String contentType, byte[] body) throws Exception {
        String reason = (status == 200) ? "OK" : (status == 204 ? "No Content" : (status == 400 ? "Bad Request" : "Not Found"));
        String headers =
            "HTTP/1.1 " + status + " " + reason + "\r\n" +
            "Content-Type: " + contentType + "\r\n" +
            "Content-Length: " + body.length + "\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Content-Type, X-Requested-With\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n";
        os.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        if (body.length > 0) {
            os.write(body);
        }
    }
}

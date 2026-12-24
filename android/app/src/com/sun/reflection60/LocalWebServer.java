package com.sun.reflection60;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal HTTP/1.1 server on 127.0.0.1 for the bundled 14-day reflection page.
 * Implements the subset of phone/server.py that the page needs: /, /api/config,
 * /api/role, /api/status, /api/data (GET + POST with plan lock).
 */
public final class LocalWebServer {
    private static final int MAX_BODY = 24_000_000;
    private static final long MAX_DATA_FILE = 24_000_000L;
    private final Context ctx;
    private final File dataFile;
    private final File dailyFile;
    private final Object dataLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService workers;
    private int port = -1;
    private volatile String apiToken = "";

    public LocalWebServer(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.dataFile = new File(this.ctx.getFilesDir(), "data.json");
        this.dailyFile = new File(this.ctx.getFilesDir(), "daily_tasks.json");
    }

    public int getPort() { return port; }

    /** Per-launch random token; only handed to the app's own WebView via the URL fragment. */
    public String getToken() { return apiToken; }

    private static String newToken() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return sb.toString();
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) return;
        apiToken = newToken();
        try {
            ensureRoundInitialized();
        } catch (IOException e) {
            running.set(false);
            throw e;
        }
        ServerSocket bound = null;
        try {
            for (int p = 8765; p <= 8775; p++) {
                try {
                    bound = bind(p);
                    break;
                } catch (BindException ignored) {
                } catch (IOException e) {
                    // keep trying neighboring ports, then fall back to an ephemeral port
                }
            }
            if (bound == null) bound = bind(0);
        } catch (IOException e) {
            running.set(false);
            throw e;
        }
        serverSocket = bound;
        port = bound.getLocalPort();
        workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "reflection-http-worker");
            t.setDaemon(true);
            return t;
        });
        acceptThread = new Thread(new Runnable() {
            @Override public void run() {
                while (running.get()) {
                    try {
                        final Socket s = serverSocket.accept();
                        workers.execute(new Runnable() {
                            @Override public void run() { handle(s); }
                        });
                    } catch (IOException e) {
                        if (!running.get()) break;
                    } catch (Exception ignored) { }
                }
            }
        }, "reflection-http-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    /** First launch (or legacy upgrade) sets/archives rounds before the page can load. */
    private void ensureRoundInitialized() throws IOException {
        synchronized (dataLock) {
            JSONObject prev;
            try {
                prev = loadDataStrict(dataFile);
            } catch (DataLoadException e) {
                // Never treat an unreadable/oversized data.json as empty: abort startup instead of overwriting it.
                throw new IOException("data.json " + e.code + ": " + e.getMessage());
            }
            try {
                JSONObject next = RoundMeta.ensureInitialized(prev, LocalDate.now());
                if (next != prev) {
                    byte[] encoded = next.toString().getBytes(StandardCharsets.UTF_8);
                    if (encoded.length > MAX_DATA_FILE) throw new IOException("data too large");
                    backupDataFile(dataFile);
                    atomicWrite(dataFile, encoded);
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("round init failed: " + e.getMessage());
            }
        }
    }

    private ServerSocket bind(int p) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), p), 64);
        return ss;
    }

    public void stop() {
        running.set(false);
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        if (workers != null) workers.shutdownNow();
    }

    private static final class Request {
        final String method, path;
        final Map<String, String> headers = new HashMap<>();
        final byte[] body;
        Request(String method, String path, byte[] body) {
            this.method = method; this.path = path; this.body = body;
        }
    }

    private static final class Response {
        final int code;
        final String contentType;
        final byte[] body;
        Response(int code, String contentType, byte[] body) {
            this.code = code; this.contentType = contentType; this.body = body;
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) {
                writeResponse(out, new Response(400, "text/plain; charset=utf-8",
                        "bad request".getBytes(StandardCharsets.UTF_8)), false);
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            String path = target;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            Map<String, String> headers = new HashMap<>();
            for (int i = 0; i < 100; i++) {
                String h = readLine(in);
                if (h == null || h.isEmpty()) break;
                int c = h.indexOf(':');
                if (c > 0) headers.put(h.substring(0, c).trim().toLowerCase(Locale.ROOT),
                        h.substring(c + 1).trim());
            }
            int length = 0;
            String cl = headers.get("content-length");
            if (cl != null) {
                try { length = Integer.parseInt(cl.trim()); }
                catch (NumberFormatException e) { length = -1; }
            }
            if (length < 0 || length > MAX_BODY) {
                writeResponse(out, new Response(413, "application/json; charset=utf-8",
                        "{\"error\":\"too large\"}".getBytes(StandardCharsets.UTF_8)), false);
                return;
            }
            byte[] body = new byte[length];
            int off = 0;
            while (off < length) {
                int r = in.read(body, off, length - off);
                if (r < 0) break;
                off += r;
            }
            if (off != length) {
                writeResponse(out, new Response(400, "application/json; charset=utf-8",
                        "{\"error\":\"bad json\"}".getBytes(StandardCharsets.UTF_8)), false);
                return;
            }
            Request req = new Request(method, path, body);
            req.headers.putAll(headers);
            Response resp = route(req);
            writeResponse(out, resp, "HEAD".equals(method));
        } catch (Exception ignored) {
        } finally {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private Response route(Request req) {
        try {
            if (!isLocalHostHeader(req.headers.get("host"))) {
                return new Response(403, "application/json; charset=utf-8",
                        "{\"error\":\"forbidden host\"}".getBytes(StandardCharsets.UTF_8));
            }
            if (req.path.startsWith("/api/") && !tokenOk(req)) {
                return new Response(401, "application/json; charset=utf-8",
                        "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8));
            }
            boolean get = "GET".equals(req.method) || "HEAD".equals(req.method);
            if (get) {
                if ("/".equals(req.path) || "/index.html".equals(req.path)) {
                    return new Response(200, "text/html; charset=utf-8", readAsset("web/index.html"));
                }
                if ("/api/role".equals(req.path)) {
                    JSONObject o = new JSONObject();
                    o.put("role", "phone");
                    return json(200, o);
                }
                if ("/api/config".equals(req.path)) {
                    JSONObject data;
                    synchronized (dataLock) {
                        try { data = loadDataStrict(dataFile); }
                        catch (DataLoadException e) { return dataErrorResponse(e); }
                    }
                    RoundMeta.Round round = RoundMeta.active(data);
                    JSONArray hist = data.optJSONArray("_history");
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("start", round.start.toString());
                    o.put("days", round.days);
                    o.put("round", round.no);
                    o.put("historyCount", hist == null ? 0 : hist.length());
                    o.put("hasHistory", hist != null && hist.length() > 0);
                    return json(200, o);
                }
                if ("/api/status".equals(req.path)) {
                    JSONObject data;
                    synchronized (dataLock) {
                        try { data = loadDataStrict(dataFile); }
                        catch (DataLoadException e) { return dataErrorResponse(e); }
                    }
                    JSONObject daily = loadJsonLenient(dailyFile);
                    return json(200, RestWindows.statusPayload(LocalDate.now(), LocalTime.now(), data, daily));
                }
                if (req.path.startsWith("/api/data")) {
                    byte[] raw;
                    synchronized (dataLock) {
                        try {
                            raw = readDataBytesStrict(dataFile);
                            if (raw != null) parseDataStrict(raw);
                        } catch (DataLoadException e) {
                            return dataErrorResponse(e);
                        }
                    }
                    if (raw == null) raw = "{}".getBytes(StandardCharsets.UTF_8);
                    return new Response(200, "application/json; charset=utf-8", raw);
                }
                return new Response(404, "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8));
            }
            if ("POST".equals(req.method)) {
                if ("/api/round/next".equals(req.path)) {
                    Response rejected = checkPostRequest(req);
                    if (rejected != null) return rejected;
                    JSONObject reqBody;
                    try {
                        String bodyText = new String(req.body, StandardCharsets.UTF_8).trim();
                        reqBody = bodyText.isEmpty() ? new JSONObject() : new JSONObject(bodyText);
                    } catch (Exception e) {
                        return json(400, new JSONObject().put("error", "bad json"));
                    }
                    JSONObject nextState;
                    synchronized (dataLock) {
                        JSONObject prev;
                        try { prev = loadDataStrict(dataFile); }
                        catch (DataLoadException e) { return dataErrorResponse(e); }
                        if (roundMismatch(prev, reqBody.optJSONObject("_round"))) {
                            return json(409, new JSONObject().put("error", "round_changed")
                                    .put("message", "轮次已变更，请刷新页面"));
                        }
                        try {
                            nextState = RoundMeta.startNextRound(prev, LocalDate.now(),
                                    java.time.LocalDateTime.now().withNano(0).toString());
                            byte[] encoded = nextState.toString().getBytes(StandardCharsets.UTF_8);
                            if (encoded.length > MAX_DATA_FILE) {
                                return json(413, new JSONObject().put("error", "data_too_large")
                                        .put("message", "数据过大，未能开始下一轮"));
                            }
                            backupDataFile(dataFile);
                            atomicWrite(dataFile, encoded);
                        } catch (IOException e) {
                            return json(500, new JSONObject().put("ok", false));
                        } catch (Exception e) {
                            return json(500, new JSONObject().put("ok", false));
                        }
                    }
                    JSONObject out = new JSONObject();
                    out.put("ok", true);
                    out.put("state", nextState);
                    return json(200, out);
                }
                if (!req.path.startsWith("/api/data")) {
                    return new Response(404, "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8));
                }
                Response rejected = checkPostRequest(req);
                if (rejected != null) return rejected;
                JSONObject next;
                try {
                    next = new JSONObject(new String(req.body, StandardCharsets.UTF_8));
                } catch (Exception e) {
                    return json(400, new JSONObject().put("error", "bad json"));
                }
                JSONObject clientRound = next.optJSONObject("_round");
                synchronized (dataLock) {
                    JSONObject prev;
                    try { prev = loadDataStrict(dataFile); }
                    catch (DataLoadException e) { return dataErrorResponse(e); }
                    // A save from a stale page (old round) must not overwrite the new round's data.
                    if (roundMismatch(prev, clientRound)) {
                        return json(409, new JSONObject().put("error", "round_changed")
                                .put("message", "轮次已变更，请刷新页面"));
                    }
                    // Round metadata is server-owned; normal saves must never wipe or rewrite it.
                    next.remove("_round");
                    next.remove("_history");
                    if (prev.has("_round")) next.put("_round", prev.get("_round"));
                    if (prev.has("_history")) next.put("_history", prev.get("_history"));
                    try {
                        PlanLock.checkPlanLock(prev, next);
                    } catch (PlanLock.LockedException e) {
                        JSONObject err = new JSONObject();
                        err.put("error", "locked");
                        err.put("message", "计划已锁定，不能修改");
                        err.put("detail", e.getMessage());
                        return json(409, err);
                    }
                    try {
                        byte[] encoded = next.toString().getBytes(StandardCharsets.UTF_8);
                        if (encoded.length > MAX_DATA_FILE) {
                            return json(413, new JSONObject().put("error", "data_too_large")
                                    .put("message", "数据过大，未能保存"));
                        }
                        atomicWrite(dataFile, encoded);
                    } catch (IOException e) {
                        return json(500, new JSONObject().put("ok", false));
                    }
                }
                return json(200, new JSONObject().put("ok", true));
            }
            return new Response(404, "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            try {
                return json(500, new JSONObject().put("ok", false));
            } catch (Exception ex) {
                return new Response(500, "text/plain; charset=utf-8", "error".getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private boolean tokenOk(Request req) {
        String provided = req.headers.get("x-reflection-token");
        String expected = apiToken;
        if (provided == null || expected == null || expected.isEmpty()) return false;
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    /** Rejects DNS-rebinding / non-loopback Host headers on every request. */
    private static boolean isLocalHostHeader(String host) {
        if (host == null) return false;
        host = host.trim().toLowerCase(Locale.ROOT);
        String name, portPart;
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            if (end < 0) return false;
            name = host.substring(0, end + 1);
            portPart = host.substring(end + 1);
        } else {
            int c = host.indexOf(':');
            name = c >= 0 ? host.substring(0, c) : host;
            portPart = c >= 0 ? host.substring(c) : "";
        }
        if (!("127.0.0.1".equals(name) || "localhost".equals(name) || "[::1]".equals(name))) {
            return false;
        }
        if (portPart.isEmpty()) return true;
        if (portPart.charAt(0) != ':' || portPart.length() < 2 || portPart.length() > 6) return false;
        for (int i = 1; i < portPart.length(); i++) {
            char ch = portPart.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /** Same local-origin guard as phone/server.py: reject cross-site browser POSTs. */
    private static Response checkPostRequest(Request req) throws Exception {
        String ctype = req.headers.getOrDefault("content-type", "");
        int semi = ctype.indexOf(';');
        if (semi >= 0) ctype = ctype.substring(0, semi);
        if (!"application/json".equals(ctype.trim().toLowerCase(Locale.ROOT))) {
            return new Response(415, "application/json; charset=utf-8",
                    "{\"error\":\"need application/json\"}".getBytes(StandardCharsets.UTF_8));
        }
        String site = req.headers.getOrDefault("sec-fetch-site", "").toLowerCase(Locale.ROOT);
        if ("cross-site".equals(site) || "same-site".equals(site)) {
            return new Response(403, "application/json; charset=utf-8",
                    "{\"error\":\"forbidden origin\"}".getBytes(StandardCharsets.UTF_8));
        }
        String origin = req.headers.get("origin");
        if (origin != null && !origin.isEmpty()) {
            String authority = null, hostName = null;
            try {
                java.net.URI u = java.net.URI.create(origin);
                authority = u.getRawAuthority();
                hostName = u.getHost();
            } catch (Exception ignored) { }
            String host = req.headers.getOrDefault("host", "");
            boolean local = "127.0.0.1".equals(hostName) || "localhost".equalsIgnoreCase(hostName)
                    || "::1".equals(hostName) || "[::1]".equals(hostName);
            if (authority == null || hostName == null || !local
                    || !authority.equalsIgnoreCase(host)) {
                return new Response(403, "application/json; charset=utf-8",
                        "{\"error\":\"forbidden origin\"}".getBytes(StandardCharsets.UTF_8));
            }
        }
        return null;
    }

    private static Response json(int code, JSONObject obj) {
        return new Response(code, "application/json; charset=utf-8",
                obj.toString().getBytes(StandardCharsets.UTF_8));
    }

    private byte[] readAsset(String path) throws IOException {
        try (InputStream is = ctx.getAssets().open(path)) {
            return readAll(is, 4_000_000);
        }
    }

    private static byte[] readAll(InputStream is, long limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        long total = 0;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new IOException("asset too large");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static final class DataLoadException extends Exception {
        final String code;
        DataLoadException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static Response dataErrorResponse(DataLoadException e) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", false);
        o.put("error", e.code);
        o.put("message", "data_corrupt".equals(e.code) || "data_unreadable".equals(e.code)
                ? "数据文件无法读取，已停止操作以保护原有数据" : "数据文件过大，已停止操作以保护原有数据");
        return json(500, o);
    }

    /** Strict data.json read: missing file is empty state; corrupt/oversized/unreadable throws. */
    private static byte[] readDataBytesStrict(File f) throws DataLoadException {
        if (!f.exists()) return null;
        if (!f.isFile()) throw new DataLoadException("data_unreadable", "not a regular file");
        if (f.length() > MAX_DATA_FILE) throw new DataLoadException("data_too_large", "file too large");
        try (InputStream is = new FileInputStream(f)) {
            byte[] raw = readAll(is, MAX_DATA_FILE);
            if (raw.length == 0) throw new DataLoadException("data_corrupt", "empty file");
            return raw;
        } catch (IOException e) {
            throw new DataLoadException("data_unreadable", e.getMessage());
        }
    }

    private static JSONObject parseDataStrict(byte[] raw) throws DataLoadException {
        try {
            return new JSONObject(new String(raw, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new DataLoadException("data_corrupt", e.getMessage());
        }
    }

    private static JSONObject loadDataStrict(File f) throws DataLoadException {
        byte[] raw = readDataBytesStrict(f);
        if (raw == null) return new JSONObject();
        return parseDataStrict(raw);
    }

    /** Non-critical small sidecar files (daily_tasks.json) stay tolerant. */
    private static JSONObject loadJsonLenient(File f) {
        if (!f.exists() || !f.isFile()) return new JSONObject();
        try (InputStream is = new FileInputStream(f)) {
            byte[] raw = readAll(is, 4_000_000);
            return new JSONObject(new String(raw, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** True when the page posted _round metadata missing or not matching the server's active round. */
    private static boolean roundMismatch(JSONObject prev, JSONObject clientRound) {
        JSONObject server = prev == null ? null : prev.optJSONObject("_round");
        if (server == null) return false;
        String sStart = server.optString("start", "");
        int sNo = server.optInt("no", -1);
        int sDays = server.optInt("days", -1);
        // Malformed server _round mirrors Python: treat as no active round rather than locking saves.
        if (sStart.isEmpty() || sNo < 1 || sDays < 1) return false;
        if (clientRound == null) return true;
        try {
            String cStart = clientRound.optString("start", "");
            int cNo = clientRound.optInt("no", -1);
            int cDays = clientRound.optInt("days", -1);
            return !sStart.equals(cStart) || sNo != cNo || sDays != cDays;
        } catch (Exception e) {
            return true;
        }
    }

    /** Copies data.json to data.json.bak before round transitions so a bad write can be recovered. */
    private static void backupDataFile(File f) {
        if (!f.exists() || !f.isFile()) return;
        File parent = f.getParentFile();
        if (parent == null) return;
        File tmp = new File(parent, f.getName() + ".bak.tmp-" + System.nanoTime());
        try {
            Files.copy(f.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp.toPath(), new File(parent, f.getName() + ".bak").toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp.toPath(), new File(parent, f.getName() + ".bak").toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static void atomicWrite(File target, byte[] raw) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp-" + System.nanoTime());
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(raw);
            fos.flush();
            try { fos.getFD().sync(); } catch (IOException ignored) { }
        }
        try {
            Files.move(tmp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 16384) throw new IOException("line too long");
        }
        if (!any) return null;
        return bos.toString("UTF-8");
    }

    private static void writeResponse(OutputStream out, Response r, boolean headOnly) throws IOException {
        String reason;
        switch (r.code) {
            case 200: reason = "OK"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 409: reason = "Conflict"; break;
            case 413: reason = "Payload Too Large"; break;
            case 415: reason = "Unsupported Media Type"; break;
            default: reason = "Error"; break;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(r.code).append(' ').append(reason).append("\r\n");
        sb.append("Content-Type: ").append(r.contentType).append("\r\n");
        sb.append("Content-Length: ").append(r.body.length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("X-Content-Type-Options: nosniff\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly && r.body.length > 0) out.write(r.body);
        out.flush();
    }
}

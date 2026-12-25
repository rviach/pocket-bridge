package dev.codexpocket.bridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.app.KeyguardManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.Environment;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

public final class BridgeService extends Service {
    public static final int PORT = 47654;
    private static final String CHANNEL_ID = "bridge";
    private static final int NOTIFICATION_ID = 47564;
    private static final int MAX_BODY = 100 * 1024 * 1024;
    private static volatile boolean running;

    private volatile boolean stopped;
    private ServerSocket serverSocket;
    private Thread serverThread;

    static boolean isRunning() {
        return running;
    }

    static String getToken(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        String token = prefs.getString("token", null);
        if (token != null && !token.isEmpty()) return token;
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        token = Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        prefs.edit().putString("token", token).apply();
        return token;
    }

    private static final class Response {
        final int status;
        final String contentType;
        final byte[] body;

        Response(int status, String contentType, byte[] body) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
        }

        static Response json(int status, JSONObject value) {
            return new Response(status, "application/json; charset=utf-8", value.toString().getBytes(StandardCharsets.UTF_8));
        }

        static Response json(JSONObject value) {
            return json(200, value);
        }

        static Response error(int status, String message) {
            JSONObject value = new JSONObject();
            try { value.put("ok", false).put("error", message == null ? "error" : message); } catch (Exception ignored) {}
            return json(status, value);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Pocket Bridge", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Local automation bridge");
            manager.createNotificationChannel(channel);
        }
        getToken(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try { startInForeground(); } catch (Exception ignored) {}
        startServer();
        return START_STICKY;
    }

    private void startInForeground() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Pocket Bridge active")
            .setContentText("http://127.0.0.1:" + PORT)
            .setContentIntent(pending)
            .setOngoing(true);
        Notification notification = builder.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void startServer() {
        if (serverThread != null && serverThread.isAlive()) return;
        stopped = false;
        serverThread = new Thread(() -> {
            try {
                ServerSocket socket = new ServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress("127.0.0.1", PORT), 16);
                serverSocket = socket;
                running = true;
                while (!stopped && !socket.isClosed()) {
                    Socket client = socket.accept();
                    Thread worker = new Thread(() -> handleClient(client), "bridge-client");
                    worker.setDaemon(true);
                    worker.start();
                }
            } catch (Exception ignored) {
            } finally {
                running = false;
                try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
                serverSocket = null;
            }
        }, "bridge-server");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    @Override public void onDestroy() {
        stopped = true;
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private void handleClient(Socket client) {
        try {
            client.setSoTimeout(30000);
            InputStream input = client.getInputStream();
            OutputStream output = client.getOutputStream();
            String requestLine = readLine(input);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeResponse(output, Response.error(400, "Bad request"));
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String path = parts[1];
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    line.substring(colon + 1).trim());
            }
            int contentLength = 0;
            try { contentLength = Integer.parseInt(headers.getOrDefault("content-length", "0")); }
            catch (Exception ignored) {}
            if (contentLength < 0 || contentLength > MAX_BODY) {
                writeResponse(output, Response.error(413, "Request body too large"));
                return;
            }
            byte[] body = new byte[contentLength];
            int read = 0;
            while (read < contentLength) {
                int count = input.read(body, read, contentLength - read);
                if (count < 0) break;
                read += count;
            }
            Response response;
            try {
                String auth = headers.getOrDefault("authorization", "");
                boolean authed = auth.equals("Bearer " + getToken(this));
                if (!authed && !(method.equals("GET") && path.equals("/health"))) {
                    response = Response.error(401, "Unauthorized: send Authorization: Bearer <token>");
                } else {
                    response = route(method, path, body);
                }
            } catch (Throwable error) {
                response = Response.error(500, error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            }
            writeResponse(output, response);
        } catch (Throwable ignored) {
        } finally {
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') break;
            if (value != '\r') out.write(value);
            if (out.size() > 16384) throw new IOException("Header line too long");
        }
        if (value == -1 && out.size() == 0) return null;
        return out.toString("UTF-8");
    }

    private static void writeResponse(OutputStream output, Response response) throws IOException {
        String headers = "HTTP/1.1 " + response.status + " " + statusText(response.status) + "\r\n" +
            "Content-Type: " + response.contentType + "\r\n" +
            "Content-Length: " + response.body.length + "\r\n" +
            "Connection: close\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        output.write(response.body);
        output.flush();
    }

    private static String statusText(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 413: return "Payload Too Large";
            case 503: return "Service Unavailable";
            default: return "Error";
        }
    }

    private Response route(String method, String path, byte[] body) throws Exception {
        if (method.equals("GET") && path.equals("/health")) {
            JSONObject out = baseOk();
            out.put("accessibility", PocketAccessibilityService.isEnabled(this));
            out.put("storage", Environment.isExternalStorageManager());
            out.put("installPermission", getPackageManager().canRequestPackageInstalls());
            out.put("installStatus", getSharedPreferences("bridge", MODE_PRIVATE).getString("install_status", "none"));
            return Response.json(out);
        }
        if (method.equals("GET") && path.equals("/ui/tree")) {
            PocketAccessibilityService service = PocketAccessibilityService.get();
            if (service == null) return Response.error(503, "Accessibility service is not enabled");
            return Response.json(service.dumpTree());
        }
        if (method.equals("GET") && path.equals("/screenshot")) {
            PocketAccessibilityService service = PocketAccessibilityService.get();
            if (service == null) return Response.error(503, "Accessibility service is not enabled");
            byte[] png = service.screenshotPng();
            return new Response(200, "image/png", png);
        }
        if (method.equals("GET") && path.equals("/apps")) {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> applications = pm.getInstalledApplications(0);
            List<String[]> rows = new ArrayList<>();
            for (ApplicationInfo app : applications) {
                String label = String.valueOf(pm.getApplicationLabel(app));
                boolean launchable = pm.getLaunchIntentForPackage(app.packageName) != null;
                rows.add(new String[]{label, app.packageName, launchable ? "1" : "0"});
            }
            Collections.sort(rows, (left, right) -> left[0].compareToIgnoreCase(right[0]));
            JSONArray apps = new JSONArray();
            for (String[] row : rows) {
                apps.put(new JSONObject().put("label", row[0]).put("package", row[1]).put("launchable", row[2].equals("1")));
            }
            return Response.json(baseOk().put("apps", apps));
        }
        if (method.equals("GET") && path.equals("/install/status")) {
            return Response.json(baseOk().put("status",
                getSharedPreferences("bridge", MODE_PRIVATE).getString("install_status", "none")));
        }
        if (method.equals("GET") && path.equals("/device/state")) {
            return Response.json(deviceState());
        }
        if (method.equals("GET") && path.equals("/shizuku/status")) {
            return Response.json(shizukuStatus());
        }
        if (!method.equals("POST")) return Response.error(404, "Unknown endpoint");
        JSONObject json = body.length == 0 ? new JSONObject() : new JSONObject(new String(body, StandardCharsets.UTF_8));

        if (path.equals("/ui/tap")) {
            PocketAccessibilityService service = requireAccessibility();
            boolean ok = service.tap((float) json.getDouble("x"), (float) json.getDouble("y"));
            return Response.json(baseOk().put("ok", ok));
        }
        if (path.equals("/ui/swipe")) {
            PocketAccessibilityService service = requireAccessibility();
            boolean ok = service.swipe(
                (float) json.getDouble("x1"), (float) json.getDouble("y1"),
                (float) json.getDouble("x2"), (float) json.getDouble("y2"),
                json.optLong("duration", 300L));
            return Response.json(baseOk().put("ok", ok));
        }
        if (path.equals("/ui/text")) {
            PocketAccessibilityService service = requireAccessibility();
            boolean ok = service.setText(json.optString("text", ""));
            return Response.json(baseOk().put("ok", ok));
        }
        if (path.equals("/ui/key")) {
            PocketAccessibilityService service = requireAccessibility();
            boolean ok = service.key(json.optString("key", ""));
            return Response.json(baseOk().put("ok", ok));
        }
        if (path.equals("/ui/clickText")) {
            PocketAccessibilityService service = requireAccessibility();
            return Response.json(service.clickText(json.optString("text", ""), json.optBoolean("exact", false),
                json.optString("package", "")));
        }
        if (path.equals("/device/wake") || path.equals("/device/unlock")) {
            boolean dismiss = path.equals("/device/unlock");
            Intent wake = new Intent(this, WakeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(wake);
            if (dismiss) {
                try { Thread.sleep(700); } catch (InterruptedException ignored) {}
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked() && !km.isDeviceSecure()) {
                    PocketAccessibilityService service = PocketAccessibilityService.get();
                    if (service != null) {
                        try { service.swipe(540f, 2100f, 540f, 500f, 300L); } catch (Exception ignored) {}
                    }
                }
            }
            try { Thread.sleep(dismiss ? 350 : 250); } catch (InterruptedException ignored) {}
            return Response.json(deviceState());
        }
        if (path.equals("/shizuku/request")) {
            JSONObject state = shizukuStatus();
            if (!state.optBoolean("running")) return Response.error(503, "Shizuku is not running");
            if (!state.optBoolean("authorized")) {
                Shizuku.requestPermission(9771);
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
            return Response.json(shizukuStatus().put("requested", true));
        }
        if (path.equals("/shell")) {
            String command = json.optString("command", "");
            if (command.isEmpty()) return Response.error(400, "command is required");
            if (!Shizuku.pingBinder()) return Response.error(503, "Shizuku is not running");
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return Response.error(403, "Shizuku permission not granted");
            }
            return Response.json(runShell(command, json.optLong("timeout", 120000L)));
        }
        if (path.equals("/apps/apk")) {
            String pkg = json.optString("package", "");
            if (pkg.isEmpty()) return Response.error(400, "package is required");
            ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
            File source = new File(info.sourceDir);
            if (!source.isFile()) return Response.error(404, "APK not found for " + pkg);
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloads.exists()) downloads.mkdirs();
            String safe = pkg.replaceAll("[^A-Za-z0-9._-]", "_");
            JSONArray paths = new JSONArray();
            File base = new File(downloads, safe + "-base.apk");
            copyFile(source, base);
            paths.put(base.getAbsolutePath());
            String[] splits = info.splitSourceDirs;
            if (splits != null) {
                for (int i = 0; i < splits.length; i++) {
                    File split = new File(splits[i]);
                    if (!split.isFile()) continue;
                    File splitOut = new File(downloads, safe + "-split-" + i + ".apk");
                    copyFile(split, splitOut);
                    paths.put(splitOut.getAbsolutePath());
                }
            }
            return Response.json(baseOk().put("package", pkg).put("path", base.getAbsolutePath())
                .put("size", base.length()).put("files", paths));
        }
        if (path.equals("/clipboard/set")) {
            String text = json.optString("text", "");
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return Response.error(503, "Clipboard unavailable");
            clipboard.setPrimaryClip(ClipData.newPlainText("pocket", text));
            return Response.json(baseOk().put("ok", true).put("length", text.length()));
        }
        if (path.equals("/clipboard/get")) {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null || !clipboard.hasPrimaryClip() || clipboard.getPrimaryClip() == null) {
                return Response.json(baseOk().put("text", ""));
            }
            CharSequence text = clipboard.getPrimaryClip().getItemAt(0).coerceToText(this);
            return Response.json(baseOk().put("text", text == null ? "" : text.toString()));
        }
        if (path.equals("/apps/launch")) {
            String pkg = json.optString("package", "");
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) return Response.error(404, "No launch intent for package " + pkg);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
            return Response.json(baseOk().put("ok", true));
        }
        if (path.equals("/open")) {
            String url = json.optString("url", "");
            if (url.isEmpty()) return Response.error(400, "url is required");
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return Response.json(baseOk().put("ok", true));
        }
        if (path.equals("/fs/list")) {
            File file = resolveExternalPath(json.optString("path", "/sdcard"));
            if (!file.exists()) return Response.error(404, "Not found: " + file.getAbsolutePath());
            if (!file.isDirectory()) return Response.error(400, "Not a directory: " + file.getAbsolutePath());
            File[] children = file.listFiles();
            if (children == null) children = new File[0];
            List<File> list = new ArrayList<>();
            Collections.addAll(list, children);
            Collections.sort(list, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            JSONArray items = new JSONArray();
            for (File child : list) {
                items.put(new JSONObject()
                    .put("name", child.getName())
                    .put("path", child.getAbsolutePath())
                    .put("dir", child.isDirectory())
                    .put("size", child.isFile() ? child.length() : 0));
            }
            return Response.json(baseOk().put("path", file.getAbsolutePath()).put("items", items));
        }
        if (path.equals("/fs/read")) {
            File file = resolveExternalPath(json.optString("path", ""));
            if (!file.isFile()) return Response.error(404, "File not found");
            long total = file.length();
            long offset = Math.max(0L, json.optLong("offset", 0L));
            if (offset > total) return Response.error(400, "offset is past end of file");
            long length = json.optLong("length", 0L);
            if (length <= 0) length = total - offset;
            length = Math.min(length, total - offset);
            if (length > 25L * 1024L * 1024L) return Response.error(413, "Chunk too large (max 25 MB)");
            byte[] data = new byte[(int) length];
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(offset);
                raf.readFully(data);
            }
            return Response.json(baseOk().put("path", file.getAbsolutePath())
                .put("offset", offset).put("total", total).put("size", data.length)
                .put("base64", Base64.encodeToString(data, Base64.NO_WRAP)));
        }
        if (path.equals("/fs/write")) {
            File file = resolveExternalPath(json.optString("path", ""));
            byte[] data;
            if (json.has("base64")) data = Base64.decode(json.getString("base64"), Base64.DEFAULT);
            else data = json.optString("text", "").getBytes(StandardCharsets.UTF_8);
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(data);
            }
            return Response.json(baseOk().put("path", file.getAbsolutePath()).put("size", data.length));
        }
        if (path.equals("/fs/delete")) {
            File file = resolveExternalPath(json.optString("path", ""));
            if (!file.exists()) return Response.error(404, "Not found");
            deleteRecursive(file);
            return Response.json(baseOk().put("ok", true));
        }
        if (path.equals("/install")) {
            File apk;
            if (json.has("url") && !json.optString("url", "").isEmpty()) {
                apk = downloadFile(json.getString("url"));
            } else {
                apk = resolveExternalPath(json.optString("path", ""));
            }
            if (!apk.isFile()) return Response.error(404, "APK not found");
            try {
                JSONObject sz = shizukuStatus();
                if (sz.optBoolean("running") && sz.optBoolean("authorized")) {
                    String tmp = "/data/local/tmp/pocket-install-" + System.currentTimeMillis() + ".apk";
                    String command = "cp " + shellQuote(apk.getAbsolutePath()) + " " + shellQuote(tmp)
                        + " && pm install -r " + shellQuote(tmp) + "; rc=$?; rm -f " + shellQuote(tmp) + "; exit $rc";
                    JSONObject result = runShell(command, 120000L);
                    String stdout = result.optString("stdout", "");
                    String stderr = result.optString("stderr", "");
                    if (result.optInt("exit", -1) == 0 && stdout.contains("Success")) {
                        getSharedPreferences("bridge", MODE_PRIVATE).edit().putString("install_status", "success").apply();
                        return Response.json(baseOk().put("ok", true).put("status", "installed_silently")
                            .put("size", apk.length()).put("stdout", stdout.trim()));
                    }
                    if (result.optInt("exit", -1) == 0 || stderr.contains("INSTALL_FAILED")) {
                        return Response.error(500, (stderr.isEmpty() ? stdout : stderr).trim());
                    }
                }
            } catch (Throwable ignored) {}
            boolean autoConfirm = json.optBoolean("autoConfirm", true);
            if (autoConfirm) {
                JSONObject state = deviceState();
                if (!state.optBoolean("ready")) {
                    try {
                        startActivity(new Intent(this, WakeActivity.class).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                        Thread.sleep(900);
                    } catch (Exception ignored) {}
                }
            }
            installApk(apk, autoConfirm);
            return Response.json(baseOk().put("ok", true).put("status", "install requested").put("size", apk.length()));
        }
        return Response.error(404, "Unknown endpoint: " + path);
    }

    private JSONObject shizukuStatus() throws Exception {
        JSONObject out = baseOk();
        boolean installed = false;
        try {
            getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
            installed = true;
        } catch (Exception ignored) {}
        boolean running = false;
        boolean authorized = false;
        int uid = -1;
        int version = -1;
        try {
            running = Shizuku.pingBinder();
            if (running) {
                authorized = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
                try { uid = Shizuku.getUid(); } catch (Throwable ignored) {}
                try { version = Shizuku.getVersion(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        out.put("installed", installed);
        out.put("running", running);
        out.put("authorized", authorized);
        out.put("uid", uid);
        out.put("shizukuVersion", version);
        return out;
    }

    private JSONObject runShell(String command, long timeoutMs) throws Exception {
        JSONObject out = baseOk();
        java.lang.reflect.Method newProcess = Shizuku.class.getDeclaredMethod(
            "newProcess", String[].class, String[].class, String.class);
        newProcess.setAccessible(true);
        ShizukuRemoteProcess process = (ShizukuRemoteProcess) newProcess.invoke(
            null, new String[]{"/system/bin/sh", "-c", command}, null, null);
        try { process.getOutputStream().close(); } catch (Throwable ignored) {}
        final byte[][] stdout = new byte[1][];
        final byte[][] stderr = new byte[1][];
        Thread outThread = new Thread(() -> {
            try { stdout[0] = drainLimited(process.getInputStream(), 1024 * 1024); }
            catch (Throwable ignored) { stdout[0] = new byte[0]; }
        }, "shell-stdout");
        Thread errThread = new Thread(() -> {
            try { stderr[0] = drainLimited(process.getErrorStream(), 512 * 1024); }
            catch (Throwable ignored) { stderr[0] = new byte[0]; }
        }, "shell-stderr");
        outThread.setDaemon(true);
        errThread.setDaemon(true);
        outThread.start();
        errThread.start();
        boolean finished = process.waitForTimeout(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
        if (!finished) {
            try { process.destroy(); } catch (Throwable ignored) {}
            outThread.join(1000);
            errThread.join(1000);
            out.put("exit", -1);
            out.put("stdout", stdout[0] == null ? "" : new String(stdout[0], StandardCharsets.UTF_8));
            out.put("stderr", "Command timed out");
            return out;
        }
        int exit = process.exitValue();
        outThread.join(2000);
        errThread.join(2000);
        out.put("exit", exit);
        out.put("stdout", stdout[0] == null ? "" : new String(stdout[0], StandardCharsets.UTF_8));
        out.put("stderr", stderr[0] == null ? "" : new String(stderr[0], StandardCharsets.UTF_8));
        return out;
    }

    private static byte[] drainLimited(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (total < limit) {
                int take = Math.min(count, limit - total);
                output.write(buffer, 0, take);
                total += take;
            }
        }
        return output.toByteArray();
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private JSONObject baseOk() throws Exception {
        return new JSONObject().put("ok", true).put("version", "0.6.3");
    }

    private JSONObject deviceState() throws Exception {
        JSONObject out = baseOk();
        PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        KeyguardManager keyguard = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        boolean screenOn = power != null && power.isInteractive();
        boolean locked = keyguard != null && keyguard.isKeyguardLocked();
        boolean secure = keyguard != null && keyguard.isDeviceSecure();
        out.put("screenOn", screenOn);
        out.put("keyguardLocked", locked);
        out.put("deviceSecure", secure);
        out.put("ready", screenOn && !locked);
        return out;
    }

    private PocketAccessibilityService requireAccessibility() throws Exception {
        PocketAccessibilityService service = PocketAccessibilityService.get();
        if (service == null) throw new IllegalStateException("Accessibility service is not enabled");
        return service;
    }

    private File resolveExternalPath(String path) throws Exception {
        File root = Environment.getExternalStorageDirectory();
        String rootPath = root.getCanonicalPath();
        String value = path == null ? "" : path.trim();
        if (value.isEmpty()) value = root.getAbsolutePath();
        if (value.equals("/sdcard")) value = root.getAbsolutePath();
        else if (value.startsWith("/sdcard/")) value = root.getAbsolutePath() + value.substring("/sdcard".length());
        File file = new File(value);
        if (!file.isAbsolute()) file = new File(root, value);
        file = file.getCanonicalFile();
        String canonical = file.getCanonicalPath();
        if (!canonical.equals(rootPath) && !canonical.startsWith(rootPath + File.separator)) {
            throw new SecurityException("Path must be inside shared storage: " + rootPath);
        }
        return file;
    }

    private static void copyFile(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent != null) parent.mkdirs();
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }

    private static byte[] readFileBytes(File file) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static void deleteRecursive(File file) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursive(child);
        }
        if (!file.delete()) throw new IOException("Could not delete " + file.getAbsolutePath());
    }

    private File downloadFile(String url) throws Exception {
        File destination = new File(getCacheDir(), "pocket-install.apk");
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(120000);
        connection.setRequestProperty("User-Agent", "PocketBridge/0.1");
        connection.setRequestProperty("Accept", "application/octet-stream, */*");
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("Download failed: HTTP " + code);
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[65536];
                int count;
                long total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > 200L * 1024L * 1024L) throw new IOException("APK too large");
                    output.write(buffer, 0, count);
                }
            }
        } finally {
            connection.disconnect();
        }
        return destination;
    }

    private void installApk(File apk, boolean autoConfirm) throws Exception {
        if (!getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {}
            throw new IllegalStateException("Install permission not granted: enable 'Install unknown apps' for Pocket Bridge and retry");
        }
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        try {
            try (FileInputStream input = new FileInputStream(apk);
                 OutputStream output = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                session.fsync(output);
            }
            Intent resultIntent = new Intent(this, InstallResultReceiver.class).setAction(InstallResultReceiver.ACTION_RESULT);
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, resultIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
        } finally {
            session.close();
        }
        getSharedPreferences("bridge", MODE_PRIVATE).edit().putString("install_status", "pending").apply();
        if (autoConfirm) {
            PocketAccessibilityService service = PocketAccessibilityService.get();
            if (service != null) service.startAutoConfirmInstall();
        }
    }
}

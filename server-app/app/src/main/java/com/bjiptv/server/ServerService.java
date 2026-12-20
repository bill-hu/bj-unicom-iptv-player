package com.bjiptv.server;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 常驻前台服务：释放内置二进制与网页，拉起本地 Go 服务端并守护。 */
public class ServerService extends Service {

    public static final String ACTION_START = "com.bjiptv.server.START_SERVICE";
    public static final String ACTION_STOP = "com.bjiptv.server.STOP_SERVICE";

    private static final String TAG = "BJServer";
    // 公共 APK 下载目录：adb/文件管理器可写入，服务端从中提供 /apk/ 下载。
    // 换 APK 只需覆盖此目录里的文件，服务端零改动、无需重启。
    private static final String APK_DIR = "/sdcard/Download/bjiptv-apk";
    private static final String CHANNEL_ID = "bjiptv_server";
    private static final StringBuilder LOG_BUF = new StringBuilder();
    private static volatile boolean running = false;
    private static volatile String lastError = "";

    private Process proc;
    private volatile boolean stopping = false;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.MulticastLock multicastLock;

    public static boolean isRunning() { return running; }
    public static String getLog() { return LOG_BUF.toString(); }
    public static String getLastError() { return lastError; }

    @Override
    public void onCreate() {
        super.onCreate();
        showNotification();
        acquireWakeLock();
        acquireMulticastLock();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        startServer();
        // 被系统杀掉后自动重建（intent 为 null 时同样走 startServer）
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private synchronized void startServer() {
        if (running && proc != null) return;
        stopping = false;
        lastError = "";
        showNotification();

        try {
            File base = getFilesDir();
            extractAssets(base);

            File bin = new File(base, "iptv-server");
            if (!bin.setExecutable(true, false)) {
                throw new IOException("无法给服务端二进制加执行权限");
            }

            SharedPreferences p = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
            int port = p.getInt(MainActivity.KEY_PORT, 8088);
            String iface = p.getString(MainActivity.KEY_IFACE, "eth0");

            // 确保公共 APK 目录存在（首次启动 / 被清理后自动重建）
            try {
                File apkDir = new File(APK_DIR);
                if (!apkDir.exists()) apkDir.mkdirs();
            } catch (Exception ignored) { }

            ProcessBuilder pb;
            if (iface == null || iface.trim().isEmpty()) {
                pb = new ProcessBuilder(bin.getAbsolutePath(),
                        "-m3u", new File(base, "bj.m3u").getAbsolutePath(),
                        "-port", String.valueOf(port),
                        "-apkdir", APK_DIR);
            } else {
                pb = new ProcessBuilder(bin.getAbsolutePath(),
                        "-m3u", new File(base, "bj.m3u").getAbsolutePath(),
                        "-port", String.valueOf(port),
                        "-iface", iface.trim(),
                        "-apkdir", APK_DIR);
            }
            // Go 的网页目录是相对路径 web/，必须把工作目录设为资源释放目录
            pb.directory(base);
            pb.redirectErrorStream(true);
            proc = pb.start();
            running = true;
            appendLog("服务端已启动：port=" + port + " iface=" + iface);

            Thread logThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) appendLog(line);
                } catch (IOException ignored) { }
            }, "server-log");
            logThread.setDaemon(true);
            logThread.start();

            Thread guard = new Thread(() -> {
                try {
                    int code = proc.waitFor();
                    synchronized (ServerService.this) {
                        if (stopping) return;
                        running = false;
                        appendLog("服务端意外退出(code=" + code + ")，3 秒后重启");
                    }
                    Thread.sleep(3000);
                    synchronized (ServerService.this) {
                        if (!stopping) startServer();
                    }
                } catch (InterruptedException ignored) { }
            }, "server-guard");
            guard.setDaemon(true);
            guard.start();

        } catch (Exception e) {
            running = false;
            lastError = e.toString();
            appendLog("启动失败：" + e);
            Log.e(TAG, "startServer failed", e);
        }
    }

    private void shutdown() {
        stopping = true;
        running = false;
        if (proc != null) {
            proc.destroy();
            proc = null;
        }
        releaseWakeLock();
        releaseMulticastLock();
        stopForeground(true);
        stopSelf();
    }

    private void extractAssets(File base) throws IOException {
        copyAsset("iptv-server", new File(base, "iptv-server"));
        copyAsset("bj.m3u", new File(base, "bj.m3u"));
        File web = new File(base, "web");
        if (!web.exists() && !web.mkdirs()) throw new IOException("无法创建 web 目录");
        copyAsset("web/index.html", new File(web, "index.html"));
        copyAsset("web/player.html", new File(web, "player.html"));
        copyAsset("web/mpegts.min.js", new File(web, "mpegts.min.js"));
    }

    private void copyAsset(String asset, File dest) throws IOException {
        try (InputStream in = getAssets().open(asset);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static synchronized void appendLog(String s) {
        LOG_BUF.append(s).append('\n');
        if (LOG_BUF.length() > 8000) LOG_BUF.delete(0, LOG_BUF.length() - 8000);
    }

    private void acquireWakeLock() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null) return;
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bjiptv:server");
        try { wakeLock.acquire(); } catch (Exception ignored) { }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) { }
        }
        wakeLock = null;
    }

    private void acquireMulticastLock() {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wm == null) return;
        try {
            multicastLock = wm.createMulticastLock("bjiptv_server");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        } catch (Exception ignored) { }
    }

    private void releaseMulticastLock() {
        if (multicastLock != null && multicastLock.isHeld()) {
            try { multicastLock.release(); } catch (Exception ignored) { }
        }
        multicastLock = null;
    }

    private void showNotification() {
        Intent ni = new Intent(this, MainActivity.class);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) fl |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, ni, fl);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "IPTV服务端", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        Notification n = builder
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("IPTV 服务端运行中")
                .setContentText("组播转 HTTP 点播服务")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try { startForeground(1, n); } catch (Exception ignored) { }
    }
}

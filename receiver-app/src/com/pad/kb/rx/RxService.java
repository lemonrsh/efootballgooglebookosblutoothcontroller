package com.pad.kb.rx;
import android.app.*;
import android.content.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;

/* Foreground service that launches Daemon as root via KernelSU (su) and tracks its status. */
public class RxService extends Service {
    static final int PORT = 4242;
    static RxService me;
    static String state = "Stopped";
    static String detail = "Tap START to enable Wi-Fi keyboard (requires KernelSU root)";
    static boolean active;
    static Runnable ui;

    final Handler main = new Handler(Looper.getMainLooper());
    java.lang.Process proc;
    BufferedWriter toProc;
    WifiManager.WifiLock wifiLock;
    volatile boolean stopping;

    public IBinder onBind(Intent i) { return null; }
    public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    static String localIps() {
        StringBuilder sb = new StringBuilder();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a instanceof Inet4Address) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        return sb.length() > 0 ? sb.toString() : "No network IP";
    }

    static String safeModel() {
        String m = Build.MODEL;
        if (m == null || m.isEmpty()) return "Googlebook";
        m = m.replaceAll("[^A-Za-z0-9 -]", "").trim();
        if (m.isEmpty()) return "Googlebook";
        return m.replace(' ', '_');
    }

    public void onCreate() {
        me = this;
        stopping = false;
        active = true;
        update("Starting...", "Requesting KernelSU root access");
        startForeground(1, buildNotice(state + " - " + localIps()));
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "efootball:rx");
                wifiLock.acquire();
            }
        } catch (Exception ignored) {}
        launch();
    }

    Notification buildNotice(String text) {
        Notification.Builder b = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 26) try {
            Class<?> c = Class.forName("android.app.NotificationChannel");
            Object ch = c.getConstructor(String.class, CharSequence.class, int.class).newInstance("rx", "Wi-Fi keyboard receiver", 2);
            NotificationManager.class.getMethod("createNotificationChannel", c).invoke(getSystemService(NOTIFICATION_SERVICE), ch);
            Notification.Builder.class.getMethod("setChannelId", String.class).invoke(b, "rx");
        } catch (Exception e) { throw new RuntimeException(e); }
        return b.setSmallIcon(android.R.drawable.presence_online)
            .setContentTitle("Efootball Wi-Fi Receiver")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, Main.class), 0x04000000))
            .build();
    }

    void update(final String st, final String dt) {
        state = st;
        detail = dt;
        main.post(new Runnable() {
            public void run() {
                if (me == RxService.this) {
                    NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                    if (nm != null) nm.notify(1, buildNotice(st + " - " + localIps()));
                }
                if (ui != null) ui.run();
            }
        });
    }

    void launch() {
        final String apk = getApplicationInfo().sourceDir;
        final String cmd = "CLASSPATH='" + apk.replace("'", "'\\''") + "' /system/bin/app_process /system/bin com.pad.kb.rx.Daemon " + PORT + " " + safeModel() + " 2>&1";
        new Thread(new Runnable() {
            public void run() {
                try {
                    proc = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                    toProc = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream()));
                    BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                    String line;
                    String lastErr = null;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("READY:")) {
                            update("Active", "Waiting for phone on port " + PORT);
                        } else if (line.startsWith("CONN:")) {
                            String[] parts = line.split(":");
                            String ip = parts.length >= 2 ? parts[1] : "";
                            String cnt = parts.length >= 3 ? " (" + parts[2] + " packets)" : "";
                            update("Connected", "Receiving from " + ip + cnt);
                        } else if (line.equals("IDLE")) {
                            update("Active", "Controller idle; waiting on port " + PORT);
                        } else if (line.startsWith("ERR:")) {
                            lastErr = line.substring(4);
                            update("Error", lastErr);
                        } else if (!line.equals("STOPPED") && line.trim().length() > 0) {
                            lastErr = line;
                        }
                    }
                    int code = proc.waitFor();
                    if (!stopping) {
                        active = false;
                        update("Error", lastErr != null ? lastErr : "Stopped (exit " + code + "). Check KernelSU root grant.");
                        main.post(new Runnable() { public void run() { stopSelf(); } });
                    }
                } catch (Exception e) {
                    if (!stopping) {
                        active = false;
                        update("Error", "Could not run su: " + e.getMessage());
                        main.post(new Runnable() { public void run() { stopSelf(); } });
                    }
                }
            }
        }, "su-daemon").start();
    }

    public void onDestroy() {
        stopping = true;
        active = false;
        me = null;
        if (toProc != null) {
            try { toProc.write("quit\n"); toProc.flush(); toProc.close(); } catch (Exception ignored) {}
        }
        final java.lang.Process p = proc;
        if (p != null) {
            new Thread(new Runnable() {
                public void run() {
                    try { Thread.sleep(250); } catch (Exception ignored) {}
                    p.destroy();
                }
            }).start();
        }
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (!state.equals("Error")) update("Stopped", "Tap START to enable Wi-Fi keyboard");
        super.onDestroy();
    }
}

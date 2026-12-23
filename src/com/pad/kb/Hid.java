package com.pad.kb;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.Executor;

/* Foreground service that owns the Bluetooth HID and same-network Wi-Fi UDP connections. */
public class Hid extends Service {
    static final int WIFI_PORT = 4242;
    static final byte[] PING = {'E','F','P','I','N','G'};
    static final String PONG = "EFPONG:";

    static Hid me;
    static String status = "Starting...";
    static Runnable ui;
    static final byte[] report = new byte[8];
    /* Touch mode: five multitouch contacts (stick + four buttons), 6 bytes each
       (contact id, tip-switch flag, X LE, Y LE; 0..10000), always all five in
       every report. No contact-count field: hid-multitouch treats a count as
       accurate and drops every contact after that many, which would kill
       lone right-side button taps. Sent as Bluetooth HID report 2 and as
       Wi-Fi packet type 0x02; the receivers turn it into a virtual touchscreen. */
    static final int TOUCH_LEN = 30, TOUCH_CONTACTS = 5;
    static final byte[] touchReport = new byte[TOUCH_LEN];
    static final int[] TOUCH_CONTACT_ITEMS = {
        0x05,0x0D, 0x09,0x51, 0x15,0x00, 0x25,0x04, 0x75,0x08, 0x95,0x01, 0x81,0x02,
        0x09,0x42, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x01, 0x81,0x02,
        0x75,0x07, 0x95,0x01, 0x81,0x03,
        0x05,0x01, 0x09,0x30, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02,
        0x09,0x31, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02 };

    /* Digitizer (touchscreen) collection, report ID 2. Appended after the
       keyboard collection so one Bluetooth HID device is both. */
    static byte[] touchDesc() {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int[] head = {0x05,0x0D, 0x09,0x04, 0xA1,0x01, 0x85,0x02};
            for (int v : head) o.write(v);
            for (int c = 0; c < TOUCH_CONTACTS; c++) for (int v : TOUCH_CONTACT_ITEMS) o.write(v);
            int[] tail = {0xC0};
            for (int v : tail) o.write(v);
            return o.toByteArray();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /* all contacts up, each keeping its own contact identifier */
    static byte[] zeroTouchReport() {
        byte[] z = new byte[TOUCH_LEN];
        for (int s = 0; s < TOUCH_CONTACTS; s++) z[s * 6] = (byte) s;
        return z;
    }

    BluetoothAdapter bt;
    BluetoothHidDevice hid;
    BluetoothDevice host;
    String btStatus = "Starting...";
    boolean closed;

    final Handler main = new Handler(Looper.getMainLooper());
    HandlerThread udpThread;
    Handler udpH;
    DatagramSocket udp;
    volatile InetAddress wifiHost;
    volatile int wifiPort = WIFI_PORT;
    volatile String wifiAddr, wifiName;
    volatile boolean wifiVerified;
    final byte[] lastWifi = new byte[8];
    volatile byte[] lastWifiPayload;   // last keyboard (8) or touch (TOUCH_LEN) payload, for keep-alives
    volatile byte wifiType = 1;
    volatile boolean touchActive;
    final Map<String, String> found = Collections.synchronizedMap(new LinkedHashMap<String, String>());
    int seq;
    Runnable retryWifi, keepWifi;

    static int[] desc = {
        0x05,0x01, 0x09,0x06, 0xA1,0x01, 0x85,0x01,
        0x05,0x07, 0x19,0xE0, 0x29,0xE7, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x08, 0x81,0x02,
        0x95,0x01, 0x75,0x08, 0x81,0x01,
        0x95,0x06, 0x75,0x08, 0x15,0x00, 0x25,0x65, 0x19,0x00, 0x29,0x65, 0x81,0x00,
        0xC0 };

    public IBinder onBind(Intent i) { return null; }
    public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    public void onCreate() {
        me = this;
        notice();
        startUdp();
        bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null || !bt.isEnabled()) { btStatus = "Bluetooth off. Tap WIFI to connect"; refreshStatus(); return; }
        boolean ok = bt.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            public void onServiceConnected(int profile, BluetoothProfile p) { register((BluetoothHidDevice) p); }
            public void onServiceDisconnected(int profile) { hid = null; host = null; btStatus = "Bluetooth service stopped"; refreshStatus(); }
        }, 19);
        if (!ok) { btStatus = "No Bluetooth HID. Tap WIFI to connect"; refreshStatus(); }
    }

    void notice() {
        Notification.Builder b = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 26) try {
            Class<?> c = Class.forName("android.app.NotificationChannel");
            Object ch = c.getConstructor(String.class, CharSequence.class, int.class).newInstance("pad", "Gamepad connection", 2);
            NotificationManager.class.getMethod("createNotificationChannel", c).invoke(getSystemService(NOTIFICATION_SERVICE), ch);
            Notification.Builder.class.getMethod("setChannelId", String.class).invoke(b, "pad");
        } catch (Exception e) { throw new RuntimeException(e); }
        b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("Efootball Google book controller is running").setOngoing(true)
         .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, Main.class), 0x04000000));
        startForeground(1, b.build());
    }

    void refreshStatus() {
        String s;
        String w = wifiHost == null ? null : ((wifiName != null && !wifiName.isEmpty() ? wifiName + " (" + wifiAddr + ")" : wifiAddr) + (wifiVerified ? "" : " (waiting)"));
        if (host != null && w != null) s = "BT: " + host.getName() + " | Wi-Fi: " + w;
        else if (w != null) s = "Wi-Fi: " + w;
        else if (host != null) s = "Connected to " + host.getName();
        else s = btStatus;
        status = s;
        main.post(new Runnable() { public void run() { if (ui != null) ui.run(); } });
    }

    void startUdp() {
        udpThread = new HandlerThread("udp");
        udpThread.start();
        udpH = new Handler(udpThread.getLooper());
        udpH.post(new Runnable() {
            public void run() {
                try {
                    udp = new DatagramSocket();
                    udp.setBroadcast(true);
                    startRecv();
                } catch (Exception e) {
                    btStatus = "Wi-Fi socket error: " + e.getMessage();
                    refreshStatus();
                }
            }
        });
    }

    void startRecv() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[256];
                while (!closed && udp != null && !udp.isClosed()) {
                    try {
                        DatagramPacket pk = new DatagramPacket(buf, buf.length);
                        udp.receive(pk);
                        String msg = new String(pk.getData(), pk.getOffset(), pk.getLength(), "UTF-8");
                        if (!msg.startsWith(PONG)) continue;
                        String ip = pk.getAddress().getHostAddress();
                        String nm = msg.substring(PONG.length()).trim();
                        if (nm.isEmpty()) nm = ip;
                        found.put(ip + ":" + pk.getPort(), nm);
                        if (wifiHost != null && pk.getAddress().equals(wifiHost) && pk.getPort() == wifiPort) {
                            boolean changed = !wifiVerified || !nm.equals(wifiName);
                            wifiVerified = true;
                            wifiName = nm;
                            getSharedPreferences("p", 0).edit().putString("wifi_name", nm).apply();
                            if (changed) refreshStatus();
                        }
                    } catch (Exception ignored) {
                        if (closed) break;
                    }
                }
            }
        }, "udp-recv");
        t.setDaemon(true);
        t.start();
    }

    interface DiscoverListener { void onFound(ArrayList<String[]> list); }

    void discover(final DiscoverListener cb) {
        found.clear();
        final String saved = getSharedPreferences("p", 0).getString("wifi_ip", null);
        if (udpH == null) { main.post(new Runnable() { public void run() { cb.onFound(new ArrayList<String[]>()); } }); return; }
        udpH.post(new Runnable() {
            public void run() {
                if (udp == null || udp.isClosed()) return;
                Set<InetAddress> targets = new LinkedHashSet<InetAddress>();
                try { targets.add(InetAddress.getByName("255.255.255.255")); } catch (Exception ignored) {}
                try {
                    Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
                    while (ifs != null && ifs.hasMoreElements()) {
                        NetworkInterface ni = ifs.nextElement();
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                            InetAddress bc = ia.getBroadcast();
                            if (bc != null) targets.add(bc);
                        }
                    }
                } catch (Exception ignored) {}
                if (saved != null && !saved.isEmpty()) try {
                    targets.add(InetAddress.getByName(parseHost(saved)));
                } catch (Exception ignored) {}
                int port = saved != null ? parsePort(saved) : WIFI_PORT;
                for (InetAddress a : targets) {
                    try { udp.send(new DatagramPacket(PING, PING.length, a, port)); } catch (Exception ignored) {}
                }
            }
        });
        main.postDelayed(new Runnable() {
            public void run() {
                ArrayList<String[]> out = new ArrayList<String[]>();
                synchronized (found) {
                    for (Map.Entry<String, String> en : found.entrySet()) out.add(new String[]{en.getKey(), en.getValue()});
                }
                cb.onFound(out);
            }
        }, 850);
    }

    static String parseHost(String s) {
        s = s.trim();
        int c = s.lastIndexOf(':');
        return c > 0 ? s.substring(0, c).trim() : s;
    }

    static int parsePort(String s) {
        s = s.trim();
        int c = s.lastIndexOf(':');
        if (c > 0) try {
            int p = Integer.parseInt(s.substring(c + 1).trim());
            if (p > 0 && p <= 65535) return p;
        } catch (Exception ignored) {}
        return WIFI_PORT;
    }

    void connectWifi(final String addr, final String label) {
        if (udpH == null) return;
        final String hostStr = parseHost(addr);
        final int port = parsePort(addr);
        final String key = hostStr + ":" + port;
        udpH.post(new Runnable() {
            public void run() {
                try {
                    InetAddress ia = InetAddress.getByName(hostStr);
                    wifiHost = ia;
                    wifiPort = port;
                    wifiAddr = key;
                    wifiName = label != null ? label : "";
                    wifiVerified = false;
                    getSharedPreferences("p", 0).edit().putString("wifi_ip", key).putString("wifi_name", wifiName).apply();
                    if (udp != null && !udp.isClosed()) {
                        udp.send(new DatagramPacket(PING, PING.length, ia, port));
                        lastWifiPayload = new byte[8]; wifiType = 1; touchActive = false;
                        sendPacket(lastWifiPayload, true);
                    }
                    scheduleKeep();
                    refreshStatus();
                } catch (Exception e) {
                    wifiHost = null; wifiAddr = null; wifiVerified = false;
                    btStatus = "Bad Wi-Fi address: " + hostStr;
                    refreshStatus();
                }
            }
        });
    }

    void disconnectWifi() {
        if (udpH == null) return;
        udpH.post(new Runnable() {
            public void run() {
                if (retryWifi != null) { udpH.removeCallbacks(retryWifi); retryWifi = null; }
                if (keepWifi != null) { udpH.removeCallbacks(keepWifi); keepWifi = null; }
                if (wifiHost != null && udp != null && !udp.isClosed()) sendZeros();
                wifiHost = null; wifiAddr = null; wifiName = null; wifiVerified = false;
                Arrays.fill(lastWifi, (byte) 0);
                lastWifiPayload = null; wifiType = 1; touchActive = false;
                refreshStatus();
            }
        });
    }

    void sendPacket(byte[] r, boolean bump) { sendTyped((byte) 0x01, r, bump); }

    void sendTyped(byte type, byte[] r, boolean bump) {
        InetAddress ia = wifiHost;
        if (ia == null || udp == null || udp.isClosed()) return;
        if (bump) seq = (seq + 1) & 0xFFFF;
        final int s = seq;
        byte[] pk = new byte[4 + r.length];
        pk[0] = (byte) 0xEF; pk[1] = type;
        pk[2] = (byte) (s >> 8); pk[3] = (byte) s;
        System.arraycopy(r, 0, pk, 4, r.length);
        try { udp.send(new DatagramPacket(pk, pk.length, ia, wifiPort)); } catch (Exception ignored) {}
    }

    /* release everything, whichever mode was sending (udp thread only) */
    void sendZeros() {
        sendTyped((byte) 0x01, new byte[8], true);   // bump: receivers drop replays of the last sequence number
        sendTyped((byte) 0x02, zeroTouchReport(), true);
    }

    static boolean anyDown(byte[] r) {
        for (int i = 0; i < 8; i++) if (r[i] != 0) return true;
        return false;
    }

    void scheduleKeep() {
        if (keepWifi != null) udpH.removeCallbacks(keepWifi);
        keepWifi = new Runnable() {
            public void run() {
                if (closed || wifiHost == null) return;
                if (lastWifiPayload != null) sendTyped(wifiType, lastWifiPayload, true);
                else sendPacket(lastWifi, true);
                udpH.postDelayed(this, anyDown(lastWifi) || touchActive ? 150 : 1000);
            }
        };
        udpH.postDelayed(keepWifi, anyDown(lastWifi) ? 150 : 1000);
    }

    void register(BluetoothHidDevice h) {
        hid = h;
        byte[] td = touchDesc();
        byte[] d = new byte[desc.length + td.length];   // keyboard (report 1) + touchscreen (report 2)
        for (int i = 0; i < desc.length; i++) d[i] = (byte) desc[i];
        for (int i = 0; i < td.length; i++) d[desc.length + i] = td[i];
        Executor ex = new Executor() { public void execute(Runnable r) { main.post(r); } };
        hid.registerApp(new BluetoothHidDeviceAppSdpSettings("Efootball Google book controller", "Phone keyboard", "pad", (byte) 0x40, d),
            null, null, ex, new BluetoothHidDevice.Callback() {
                public void onAppStatusChanged(BluetoothDevice dev, boolean reg) {
                    if (closed) return;
                    btStatus = reg ? "Ready. Tap PAIR, CONNECT, or WIFI" : "Not registered. Hold EXIT and reopen";
                    refreshStatus();
                    if (reg) reconnect();
                }
                public void onConnectionStateChanged(BluetoothDevice dev, int state) {
                    if (state == 2) {
                        host = dev; btStatus = "Connected to " + dev.getName();
                        getSharedPreferences("p", 0).edit().putString("host", dev.getAddress()).apply();
                        refreshStatus();
                    } else if (state == 0) {
                        host = null; btStatus = "Disconnected. Retrying...";
                        refreshStatus();
                        main.postDelayed(new Runnable() { public void run() { reconnect(); } }, 3000);
                    }
                }
                public void onGetReport(BluetoothDevice dev, byte type, byte id, int size) {
                    if (hid != null) hid.replyReport(dev, type, id, report);
                }
            });
    }

    void reconnect() {
        String a = getSharedPreferences("p", 0).getString("host", null);
        if (!closed && hid != null && host == null && a != null) hid.connect(bt.getRemoteDevice(a));
    }

    void send() {
        if (hid != null && host != null) hid.sendReport(host, 1, report);
        if (wifiHost != null && udpH != null) {
            final byte[] copy = report.clone();
            udpH.post(new Runnable() {
                public void run() {
                    if (wifiHost == null || udp == null || udp.isClosed()) return;
                    System.arraycopy(copy, 0, lastWifi, 0, 8);
                    lastWifiPayload = copy; wifiType = 1; touchActive = false;
                    sendPacket(copy, true);
                    if (retryWifi != null) udpH.removeCallbacks(retryWifi);
                    retryWifi = new Runnable() {
                        public void run() { sendPacket(copy, false); }  // resend same seq once against a dropped UDP packet
                    };
                    udpH.postDelayed(retryWifi, 10);
                    scheduleKeep();
                }
            });
        }
    }

    void sendTouch() {
        if (hid != null && host != null) hid.sendReport(host, 2, touchReport);
        if (wifiHost != null && udpH != null) {
            final byte[] copy = touchReport.clone();
            udpH.post(new Runnable() {
                public void run() {
                    if (wifiHost == null || udp == null || udp.isClosed()) return;
                    lastWifiPayload = copy; wifiType = 2;
                    touchActive = false;
                    for (int s = 0; s < TOUCH_CONTACTS; s++) touchActive |= copy[s * 6 + 1] != 0;
                    sendTyped((byte) 0x02, copy, true);
                    if (retryWifi != null) udpH.removeCallbacks(retryWifi);
                    retryWifi = new Runnable() {
                        public void run() { sendTyped((byte) 0x02, copy, false); }
                    };
                    udpH.postDelayed(retryWifi, 10);
                    scheduleKeep();
                }
            });
        }
    }

    public void onDestroy() {
        closed = true; me = null;
        main.removeCallbacksAndMessages(null);
        if (udpH != null) {
            udpH.post(new Runnable() {
                public void run() {
                    if (retryWifi != null) udpH.removeCallbacks(retryWifi);
                    if (keepWifi != null) udpH.removeCallbacks(keepWifi);
                    if (wifiHost != null && udp != null && !udp.isClosed()) sendZeros();
                    if (udp != null) udp.close();
                    if (udpThread != null) udpThread.quitSafely();
                }
            });
        }
        if (hid != null) { hid.unregisterApp(); bt.closeProfileProxy(19, hid); }
    }
}

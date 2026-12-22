package com.pad.kb;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.Executor;

/* Foreground service that owns the Bluetooth connection, so it survives leaving the screen. */
public class Hid extends Service {
    static Hid me;
    static String status = "Starting...";
    static Runnable ui;
    static final byte[] report = new byte[8];
    BluetoothAdapter bt;
    BluetoothHidDevice hid;
    BluetoothDevice host;
    boolean closed;
    final Handler main = new Handler(Looper.getMainLooper());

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
        bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null || !bt.isEnabled()) { say("Turn Bluetooth on, then hold EXIT and reopen"); return; }
        boolean ok = bt.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            public void onServiceConnected(int profile, BluetoothProfile p) { register((BluetoothHidDevice) p); }
            public void onServiceDisconnected(int profile) { hid = null; host = null; say("Bluetooth service stopped"); }
        }, 19);
        if (!ok) say("This phone does not support Bluetooth keyboard mode");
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

    void say(String s) { status = s; main.post(new Runnable() { public void run() { if (ui != null) ui.run(); } }); }

    void register(BluetoothHidDevice h) {
        hid = h;
        byte[] d = new byte[desc.length];
        for (int i = 0; i < d.length; i++) d[i] = (byte) desc[i];
        Executor ex = new Executor() { public void execute(Runnable r) { main.post(r); } };
        hid.registerApp(new BluetoothHidDeviceAppSdpSettings("Efootball Google book controller", "Phone keyboard", "pad", (byte) 0x40, d),
            null, null, ex, new BluetoothHidDevice.Callback() {
                public void onAppStatusChanged(BluetoothDevice dev, boolean reg) {
                    if (closed) return;
                    say(reg ? "Ready. Tap PAIR or CONNECT" : "Not registered. Hold EXIT and reopen");
                    if (reg) reconnect();
                }
                public void onConnectionStateChanged(BluetoothDevice dev, int state) {
                    if (state == 2) {
                        host = dev; say("Connected to " + dev.getName());
                        getSharedPreferences("p", 0).edit().putString("host", dev.getAddress()).apply();
                    } else if (state == 0) {
                        host = null; say("Disconnected. Retrying...");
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

    void send() { if (hid != null && host != null) hid.sendReport(host, 1, report); }

    public void onDestroy() {
        closed = true; me = null;
        main.removeCallbacksAndMessages(null);
        if (hid != null) { hid.unregisterApp(); bt.closeProfileProxy(19, hid); }
    }
}

package com.pad.kb.rx;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.Arrays;

/*
 * Root daemon run via: su -c "CLASSPATH=<apk> /system/bin/app_process /system/bin com.pad.kb.rx.Daemon <port> <name>"
 * Creates a virtual HID keyboard through /dev/uhid (pure read/write, no ioctl or native library needed)
 * and forwards 8-byte keyboard reports received over UDP.
 */
public class Daemon {
    static final int UHID_EVENT_SIZE = 4380;
    static final int UHID_DESTROY = 1, UHID_GET_REPORT = 9, UHID_GET_REPORT_REPLY = 10;
    static final int UHID_CREATE2 = 11, UHID_INPUT2 = 12, UHID_SET_REPORT = 13, UHID_SET_REPORT_REPLY = 14;
    static final int BUS_BLUETOOTH = 0x05;
    static final int UHID_INPUT_REPORT = 2;
    static final byte[] PING = {'E','F','P','I','N','G'};
    static final int DEAD_MS = 3000;

    static final byte[] DESC = {
        (byte)0x05,(byte)0x01, (byte)0x09,(byte)0x06, (byte)0xA1,(byte)0x01, (byte)0x85,(byte)0x01,
        (byte)0x05,(byte)0x07, (byte)0x19,(byte)0xE0, (byte)0x29,(byte)0xE7, (byte)0x15,(byte)0x00,
        (byte)0x25,(byte)0x01, (byte)0x75,(byte)0x01, (byte)0x95,(byte)0x08, (byte)0x81,(byte)0x02,
        (byte)0x95,(byte)0x01, (byte)0x75,(byte)0x08, (byte)0x81,(byte)0x01,
        (byte)0x95,(byte)0x06, (byte)0x75,(byte)0x08, (byte)0x15,(byte)0x00, (byte)0x25,(byte)0x65,
        (byte)0x19,(byte)0x00, (byte)0x29,(byte)0x65, (byte)0x81,(byte)0x00,
        (byte)0xC0
    };

    /* Touch mode: a second virtual device, a 5-contact touchscreen (report 2,
       31-byte reports), fed by Wi-Fi packet type 0x02. Same descriptor the
       phone registers over Bluetooth. */
    static final int TOUCH_LEN = 31, TOUCH_CONTACTS = 5;
    static final int[] TOUCH_CONTACT_ITEMS = {
        0x05,0x0D, 0x09,0x51, 0x15,0x00, 0x25,0x04, 0x75,0x08, 0x95,0x01, 0x81,0x02,
        0x09,0x42, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x01, 0x81,0x02,
        0x09,0x32, 0x15,0x00, 0x25,0x01, 0x75,0x01, 0x95,0x01, 0x81,0x02,
        0x75,0x06, 0x95,0x01, 0x81,0x03,
        0x05,0x01, 0x09,0x30, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02,
        0x09,0x31, 0x16,0x00,0x00, 0x26,0x10,0x27, 0x75,0x10, 0x95,0x01, 0x81,0x02 };

    static byte[] touchDesc() {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int[] head = {0x05,0x0D, 0x09,0x04, 0xA1,0x01, 0x85,0x02};
            for (int v : head) o.write(v);
            for (int c = 0; c < TOUCH_CONTACTS; c++) for (int v : TOUCH_CONTACT_ITEMS) o.write(v);
            int[] tail = {0x05,0x0D, 0x09,0x54, 0x15,0x00, 0x25,0x05, 0x75,0x08, 0x95,0x01, 0x81,0x02, 0xC0};
            for (int v : tail) o.write(v);
            return o.toByteArray();
        } catch (IOException e) { throw new RuntimeException(e); }
    }

    static byte[] zeroTouch() {
        byte[] z = new byte[TOUCH_LEN];
        for (int s = 0; s < TOUCH_CONTACTS; s++) z[s * 6] = (byte) s;
        return z;
    }

    static final Object writeLock = new Object();
    static volatile boolean running = true;
    static final byte[] lastReport = new byte[8];
    static final byte[] lastTouchReport = zeroTouch();
    static RandomAccessFile uhid, uhidTouch;
    static DatagramSocket sock;

    static void putAscii(byte[] buf, int off, int max, String s) {
        byte[] b;
        try { b = s.getBytes("UTF-8"); } catch (Exception e) { b = new byte[0]; }
        int n = Math.min(b.length, max - 1);
        System.arraycopy(b, 0, buf, off, n);
    }

    static byte[] buildCreate2(String name, byte[] desc) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, UHID_CREATE2);
        putAscii(buf, 4, 128, name);
        putAscii(buf, 132, 64, "wifi");
        putAscii(buf, 196, 64, "efootball-wifi-1");
        bb.putShort(260, (short) desc.length);
        bb.putShort(262, (short) BUS_BLUETOOTH);
        bb.putInt(264, 0x1234);
        bb.putInt(268, 0x5678);
        bb.putInt(272, 1);
        bb.putInt(276, 0);
        System.arraycopy(desc, 0, buf, 280, desc.length);
        return buf;
    }

    static byte[] buildInput2(byte[] report) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, UHID_INPUT2);
        bb.putShort(4, (short) 9);
        buf[6] = 1; // Report ID 1 matches 0x85, 0x01 in DESC
        System.arraycopy(report, 0, buf, 7, 8);
        return buf;
    }

    static byte[] buildTouchInput2(byte[] report) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, UHID_INPUT2);
        bb.putShort(4, (short) (TOUCH_LEN + 1));
        buf[6] = 2; // Report ID 2 matches 0x85, 0x02 in the touch descriptor
        System.arraycopy(report, 0, buf, 7, TOUCH_LEN);
        return buf;
    }

    static byte[] buildGetReportReply(int id, int rnum, int rtype, byte[] report, int reportId) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, UHID_GET_REPORT_REPLY);
        bb.putInt(4, id);
        if (rtype == UHID_INPUT_REPORT && (rnum == reportId || rnum == 0)) {
            bb.putShort(8, (short) 0);
            bb.putShort(10, (short) (report.length + 1));
            buf[12] = (byte) reportId;
            System.arraycopy(report, 0, buf, 13, report.length);
        } else {
            bb.putShort(8, (short) 5); // EIO
        }
        return buf;
    }

    static byte[] buildSetReportReply(int id, short err) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, UHID_SET_REPORT_REPLY);
        bb.putInt(4, id);
        bb.putShort(8, err);
        return buf;
    }

    static byte[] buildDestroy() {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).putInt(0, UHID_DESTROY);
        return buf;
    }

    static boolean anyDown(byte[] r) {
        for (int i = 0; i < 8; i++) if (r[i] != 0) return true;
        return false;
    }

    static boolean isPing(byte[] data, int off, int len) {
        if (len != PING.length) return false;
        for (int i = 0; i < PING.length; i++) if (data[off + i] != PING[i]) return false;
        return true;
    }

    static boolean isReport(byte[] data, int off, int len) {
        return len == 12 && data[off] == (byte) 0xEF && data[off + 1] == 0x01;
    }

    static boolean isTouchReport(byte[] data, int off, int len) {
        return len == 4 + TOUCH_LEN && data[off] == (byte) 0xEF && data[off + 1] == 0x02;
    }

    static int readSeq(byte[] data, int off) {
        return ((data[off + 2] & 0xFF) << 8) | (data[off + 3] & 0xFF);
    }

    static boolean seqNewer(int seq, int lastSeq) {
        short diff = (short) ((seq - lastSeq) & 0xFFFF);
        return diff > 0;
    }

    static void emit(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static void writeEvent(RandomAccessFile dev, byte[] ev) throws IOException {
        synchronized (writeLock) {
            if (dev != null) dev.write(ev);
        }
    }

    static void sendReport(byte[] r) throws IOException {
        boolean same;
        synchronized (lastReport) {
            same = Arrays.equals(r, lastReport);
            if (!same) System.arraycopy(r, 0, lastReport, 0, 8);
        }
        if (!same) writeEvent(uhid, buildInput2(r));
    }

    static void sendTouchReport(byte[] r) throws IOException {
        boolean same;
        synchronized (lastTouchReport) {
            same = Arrays.equals(r, lastTouchReport);
            if (!same) System.arraycopy(r, 0, lastTouchReport, 0, TOUCH_LEN);
        }
        if (!same) writeEvent(uhidTouch, buildTouchInput2(r));
    }

    static void startUhidReader(final RandomAccessFile dev, final boolean touch) throws IOException {
        final FileInputStream in = new FileInputStream(dev.getFD());
        final int reportId = touch ? 2 : 1;
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[UHID_EVENT_SIZE];
                while (running) {
                    try {
                        int n = in.read(buf);
                        if (n < 4) continue;
                        ByteBuffer bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN);
                        int type = bb.getInt(0);
                        if (type == UHID_GET_REPORT && n >= 10) {
                            int id = bb.getInt(4);
                            int rnum = buf[8] & 0xFF;
                            int rtype = buf[9] & 0xFF;
                            byte[] snap;
                            if (touch) { synchronized (lastTouchReport) { snap = lastTouchReport.clone(); } }
                            else { synchronized (lastReport) { snap = lastReport.clone(); } }
                            writeEvent(dev, buildGetReportReply(id, rnum, rtype, snap, reportId));
                        } else if (type == UHID_SET_REPORT && n >= 8) {
                            int id = bb.getInt(4);
                            writeEvent(dev, buildSetReportReply(id, (short) 0));
                        }
                    } catch (IOException e) {
                        break;
                    }
                }
            }
        }, touch ? "uhid-read-touch" : "uhid-read");
        t.setDaemon(true);
        t.start();
    }

    static void startStdinWatcher() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.trim().equalsIgnoreCase("quit")) break;
                    }
                } catch (Exception ignored) {}
                running = false;
                if (sock != null) sock.close();
            }
        }, "stdin-watch");
        t.setDaemon(true);
        t.start();
    }

    public static void main(String[] args) {
        int port = 4242;
        String name = "Googlebook";
        if (args.length >= 1) try { port = Integer.parseInt(args[0]); } catch (Exception ignored) {}
        if (args.length >= 2 && args[1].length() > 0) name = args[1].replace('_', ' ');
        byte[] pong;
        try { pong = ("EFPONG:" + name).getBytes("UTF-8"); } catch (Exception e) { pong = "EFPONG:Googlebook".getBytes(); }

        try {
            File dev = new File("/dev/uhid");
            if (!dev.exists()) { emit("ERR:/dev/uhid not found"); System.exit(2); }
            uhid = new RandomAccessFile(dev, "rw");
            writeEvent(uhid, buildCreate2("Efootball Wi-Fi Controller", DESC));
            startUhidReader(uhid, false);
            uhidTouch = new RandomAccessFile(dev, "rw");
            writeEvent(uhidTouch, buildCreate2("Efootball Wi-Fi Touchscreen", touchDesc()));
            startUhidReader(uhidTouch, true);

            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.setBroadcast(true);
            sock.bind(new InetSocketAddress("0.0.0.0", port));
            sock.setSoTimeout(500);
            startStdinWatcher();

            emit("READY:" + port);

            byte[] buf = new byte[256];
            byte[] rep = new byte[8];
            byte[] repT = new byte[TOUCH_LEN];
            String lastSender = null;
            int lastSeq = -1;
            long lastRx = 0, events = 0;
            boolean connected = false;

            while (running) {
                try {
                    DatagramPacket pk = new DatagramPacket(buf, buf.length);
                    sock.receive(pk);
                    int off = pk.getOffset(), len = pk.getLength();
                    if (isPing(buf, off, len)) {
                        sock.send(new DatagramPacket(pong, pong.length, pk.getAddress(), pk.getPort()));
                        continue;
                    }
                    boolean touch = isTouchReport(buf, off, len);
                    if (!touch && !isReport(buf, off, len)) continue;
                    String sender = pk.getAddress().getHostAddress();
                    long now = System.currentTimeMillis();
                    int seq = readSeq(buf, off);
                    if (sender.equals(lastSender) && now - lastRx < 2000 && !seqNewer(seq, lastSeq)) continue;
                    lastSender = sender; lastSeq = seq; lastRx = now;
                    if (touch) {
                        System.arraycopy(buf, off + 4, repT, 0, TOUCH_LEN);
                        sendTouchReport(repT);
                    } else {
                        System.arraycopy(buf, off + 4, rep, 0, 8);
                        sendReport(rep);
                    }
                    events++;
                    if (!connected) { connected = true; emit("CONN:" + sender); }
                    else if (events % 20 == 0) emit("CONN:" + sender + ":" + events);
                } catch (SocketTimeoutException e) {
                    long now = System.currentTimeMillis();
                    if (connected && now - lastRx > DEAD_MS) {
                        sendReport(new byte[8]);
                        sendTouchReport(zeroTouch());
                        connected = false;
                        lastSender = null;
                        emit("IDLE");
                    }
                }
            }
        } catch (Exception e) {
            if (running) emit("ERR:" + e.getMessage());
        } finally {
            try { sendReport(new byte[8]); } catch (Exception ignored) {}
            try { sendTouchReport(zeroTouch()); } catch (Exception ignored) {}
            try { writeEvent(uhid, buildDestroy()); } catch (Exception ignored) {}
            try { writeEvent(uhidTouch, buildDestroy()); } catch (Exception ignored) {}
            if (sock != null) sock.close();
            try { if (uhidTouch != null) uhidTouch.close(); } catch (Exception ignored) {}
            try { if (uhid != null) uhid.close(); } catch (Exception ignored) {}
            emit("STOPPED");
            System.exit(0);
        }
    }
}

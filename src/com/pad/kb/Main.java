package com.pad.kb;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.graphics.*;
import android.media.AudioAttributes;
import android.os.*;
import android.util.SparseIntArray;
import android.view.*;

public class Main extends Activity {
    Pad pad;
    public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        pad = new Pad(this);
        setContentView(pad);
        startService(new Intent(this, Hid.class));
    }
    protected void onResume() {
        super.onResume(); full();
        Hid.ui = new Runnable() { public void run() { pad.invalidate(); } };
        pad.invalidate();
    }
    protected void onPause() { pad.reset(); Hid.ui = null; super.onPause(); }
    public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) full(); else pad.reset(); }
    public void onBackPressed() { moveTaskToBack(true); }
    void full() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
    void pair() {
        Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120);
        startActivity(i);
    }
    void connect() {
        final Hid s = Hid.me;
        if (s == null || s.hid == null) return;
        final java.util.ArrayList<BluetoothDevice> l = new java.util.ArrayList<BluetoothDevice>(s.bt.getBondedDevices());
        String[] n = new String[l.size()];
        for (int i = 0; i < n.length; i++) n[i] = l.get(i).getName();
        new AlertDialog.Builder(this).setTitle("Connect to").setItems(n, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { if (s.hid != null) s.hid.connect(l.get(w)); }
        }).show();
    }
    void wifi() {
        final Hid s = Hid.me;
        if (s == null) return;
        final boolean[] cancelled = {false};
        final AlertDialog wait = new AlertDialog.Builder(this).setTitle("Wi-Fi connect").setMessage("Searching on this network...").setCancelable(true)
            .setOnCancelListener(new DialogInterface.OnCancelListener() { public void onCancel(DialogInterface d) { cancelled[0] = true; } }).show();
        s.discover(new Hid.DiscoverListener() {
            public void onFound(final java.util.ArrayList<String[]> found) {
                if (isFinishing() || cancelled[0]) return;
                try { wait.dismiss(); } catch (Exception ignored) {}
                final String saved = s.getSharedPreferences("p", 0).getString("wifi_ip", null);
                final String savedName = s.getSharedPreferences("p", 0).getString("wifi_name", "");
                final java.util.ArrayList<String> labels = new java.util.ArrayList<String>();
                final java.util.ArrayList<String> addrs = new java.util.ArrayList<String>();
                final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
                for (String[] f : found) {
                    labels.add(f[1] + " (" + f[0] + ")");
                    addrs.add(f[0]);
                    names.add(f[1]);
                }
                if (saved != null && !addrs.contains(saved)) {
                    labels.add("Last: " + (savedName.isEmpty() ? saved : savedName + " (" + saved + ")"));
                    addrs.add(saved);
                    names.add(savedName);
                }
                final int manualIdx = labels.size();
                labels.add("Enter IP address...");
                final int discIdx = s.wifiHost != null ? labels.size() : -1;
                if (discIdx >= 0) labels.add("Disconnect Wi-Fi");
                new AlertDialog.Builder(Main.this).setTitle("Wi-Fi connect")
                    .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            if (w == manualIdx) askWifiIp(saved);
                            else if (w == discIdx) s.disconnectWifi();
                            else s.connectWifi(addrs.get(w), names.get(w));
                        }
                    }).show();
            }
        });
    }
    void askWifiIp(String def) {
        final Hid s = Hid.me;
        if (s == null) return;
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setHint("e.g. 192.168.1.42");
        if (def != null) et.setText(def.endsWith(":" + Hid.WIFI_PORT) ? def.substring(0, def.lastIndexOf(':')) : def);
        new AlertDialog.Builder(this).setTitle("Receiver IP address").setView(et)
            .setPositiveButton("Connect", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String v = et.getText().toString().trim();
                    if (!v.isEmpty()) s.connectWifi(v, "");
                }
            }).setNegativeButton("Cancel", null).show();
    }

    /* a finger on the mouse half */
    static class Tap { float startX, startY, lastX, lastY; long time; boolean moved; }

    class Pad extends View {
        // 0..3 joystick up/left/down/right, 4..7 buttons, 8..11 direction pad
        final String[] label = {"Stick up","Stick left","Stick down","Stick right","Pass","Through","Dash","Clear","▲","◀","▼","▶",
            "Pass up","Pass left","Pass down","Pass right","Through up","Through left","Through down","Through right",
            "Dash up","Dash left","Dash down","Dash right","Clear up","Clear left","Clear down","Clear right"};
        final int[] key = {26,4,22,7, 12,18,44,13, 82,80,81,79,
            82,80,81,79, 82,80,81,79, 82,80,81,79, 82,80,81,79};
        // movable groups: 0 joystick, 1..4 buttons, 5 direction pad
        final float[][] pos = {{.17f,.67f},{.75f,.79f},{.775f,.51f},{.905f,.75f},{.905f,.45f},{-1f,-1f}};
        final float[] size = {1,1,1,1,1,1};
        final String[] keyName = new String[85];
        final int[] codes;
        final SharedPreferences sp = getSharedPreferences("layout2", 0);
        final SparseIntArray owner = new SparseIntArray(); // pointer -> group
        final SparseIntArray held = new SparseIntArray();  // pointer -> mask of controls
        final Paint p = new Paint(1);
        final RectF oval = new RectF();
        final Vibrator vib = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        final Runnable[] lift = new Runnable[5]; // per button: pending release of its keys
        final long[] leftT = new long[5];        // per button: when the last finger left
        final float[] leftX = new float[5], leftY = new float[5];
        final boolean[] mute = new boolean[85];  // keys to leave out of the next report
        Runnable press; int pressId, pressTool = -1; String hint;   // long press on a tool
        final byte[] sent = new byte[8];
        static final float INNER = .43f;   // center circle for the main key
        static final float RING_IN = .60f; // inner edge of the arrow ring; between INNER and RING_IN is empty space
        static final float REACH = 1.15f, STICK_REACH = 1.3f; // controls also accept touches slightly outside their edge
        static final int DROP_MS = 25;   // a finger back this soon never really left: the screen lost it for a moment
        static final int LONG_MS = 500;  // EDIT and EXIT need a long press, so a stray touch cannot stop a match
        // vibration levels 0 (off) to 5: phones that cannot vary the strength still get a longer pulse
        final int[] BUZZ_MS = {0, 20, 30, 40, 55, 75}, BUZZ_AMP = {0, 90, 150, 255, 255, 255};
        static final int NORMAL = 3;
        final int[] vibe = {NORMAL, NORMAL, NORMAL, NORMAL, NORMAL}; // level of each group
        /* TOUCH mode: the left stick still sends its keys (W A S D); the right half
           is a touchpad that moves the mouse, and a tap clicks */
        boolean touchMode;
        final android.util.SparseArray<Tap> pads = new android.util.SparseArray<Tap>();   // pointer -> finger on the mouse half
        int mover = -1;              // the pointer that moves the mouse
        float restX, restY;          // movement smaller than one mouse step, kept for the next event
        Runnable clickUp;            // pending release of the mouse button
        static final int TAP_MS = 250, CLICK_MS = 40;
        static final float SLOP_DP = 10, SPEED = 1.6f;   // a tap may wobble this far; mouse steps per dp
        // untagged short pulses count as touch feedback and are dropped when that system setting is off
        final AudioAttributes buzzType = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build();
        int alpha, selected = 0; boolean edit, fresh; float kx, ky, downX, downY;

        Pad(Context c) {
            super(c);
            for (int i = 0; i < 26; i++) keyName[4+i] = "" + (char) ('A'+i);
            for (int i = 0; i < 10; i++) keyName[30+i] = "" + ((i+1) % 10);
            String[] more = {"Enter","Esc","Backspace","Tab","Space"};
            for (int i = 0; i < 5; i++) keyName[40+i] = more[i];
            keyName[79] = "Right"; keyName[80] = "Left"; keyName[81] = "Down"; keyName[82] = "Up";
            keyName[0] = "None"; keyName[83] = "Ctrl"; keyName[84] = "Shift";
            int n = 0; for (String s : keyName) if (s != null) n++;
            codes = new int[n]; n = 0;
            for (int i = 0; i < keyName.length; i++) if (keyName[i] != null) codes[n++] = i;
            alpha = sp.getInt("alpha", 220);
            for (int i = 0; i < key.length; i++) key[i] = sp.getInt("k" + i, key[i]);
            for (int g = 0; g < 5; g++) {
                pos[g][0] = sp.getFloat("x" + g, pos[g][0]); pos[g][1] = sp.getFloat("y" + g, pos[g][1]);
                size[g] = sp.getFloat("s" + g, 1);
                vibe[g] = sp.getInt("v" + g, NORMAL);
            }
            touchMode = sp.getBoolean("touch", false);
        }
        void save() {
            SharedPreferences.Editor e = sp.edit().putInt("alpha", alpha).putBoolean("touch", touchMode);
            for (int i = 0; i < key.length; i++) e.putInt("k" + i, key[i]);
            for (int g = 0; g < 5; g++) e.putFloat("x" + g, pos[g][0]).putFloat("y" + g, pos[g][1]).putFloat("s" + g, size[g]).putInt("v" + g, vibe[g]);
            e.apply();
        }
        float rad(int g) { return getHeight() * (g == 0 ? .21f : g == 3 ? .135f : .118f) * size[g]; }
        void buzz(int level) {
            if (level > 0) vib.vibrate(VibrationEffect.createOneShot(BUZZ_MS[level], BUZZ_AMP[level]), buzzType);
        }
        void circle(Canvas c, float x, float y, float r, int col) {
            p.setColor(col); p.setAlpha(alpha); c.drawCircle(x, y, r, p);
        }
        /* text size, reduced if needed so that s is no wider than max */
        float fit(String s, float sz, float max) {
            p.setTextSize(sz);
            return Math.min(sz, sz * max / p.measureText(s));
        }
        void text(Canvas c, String s, float x, float y, float sz) {
            p.setColor(Color.WHITE); p.setTextSize(sz); c.drawText(s, x, y + sz/3, p);
        }
        final int[] DX = {0,-1,0,1}, DY = {-1,0,1,0}, ARC = {225,135,45,-45};
        int arrow(int g, int d) { return 12 + (g-1)*4 + d; }
        int side(float dx, float dy) { return Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? 1 : 3) : (dy < 0 ? 0 : 2); }
        int mask() { int m = 0; for (int i = 0; i < held.size(); i++) m |= held.valueAt(i); return m; }
        final String[] tools = {"EDIT","PAIR","CONNECT","WIFI","MODE","EXIT","SIZE -","SIZE +","VIBE -","VIBE +","FADE","RESET"};
        float toolX(int i) { return getWidth() * (.050f + (edit ? .90f / (tools.length - 1) : .090f) * i); }
        float toolW() { return Math.min(getHeight() * .085f, getWidth() * .042f); }   // half the width of a tool
        int toolCount() { return edit ? tools.length : 6; }
        int firstTool() { return touchMode ? 1 : 0; }   // TOUCH mode has nothing to EDIT

        protected void onDraw(Canvas c) {
            int h = getHeight(), m = mask();
            int w = getWidth();
            for (int k = 0; k < 10; k++) {
                p.setStyle(Paint.Style.FILL); p.setColor(k % 2 == 0 ? 0xFF2F7D2B : 0xFF2A7227);
                c.drawRect(k*w/10f, 0, (k+1)*w/10f, h, p);
            }
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(h*(touchMode ? .012f : .006f)); p.setColor(touchMode ? 0xCCFFFFFF : 0x66FFFFFF);
            c.drawLine(w/2f, 0, w/2f, h, p); if (!touchMode) c.drawCircle(w/2f, h*.55f, h*.22f, p); p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER); p.setFakeBoldText(true);
            if (touchMode) {
                text(c, "MOUSE", w*.75f, h*.52f, h*.07f);
                text(c, "tap = click, double tap = double click", w*.75f, h*.61f, h*.038f);
            }
            for (int g = 0; g < (touchMode ? 1 : 5); g++) {
                float x = pos[g][0]*w, y = pos[g][1]*h, r = rad(g);
                if (edit && g == selected) circle(c, x, y, r*1.12f, 0xFFF2C230);
                if (g == 0) {
                    boolean touching = !edit && owner.indexOfValue(0) >= 0;
                    float tx = x + (touching ? kx : 0)*r*.62f, ty = y + (touching ? ky : 0)*r*.62f;
                    p.setColor(0x80000000); c.drawCircle(x, y, r, p);
                    circle(c, tx, ty, r*.47f, 0xFFE8ECE8); circle(c, tx, ty, r*.27f, 0xFFFFFFFF);
                    if (edit) for (int i = 0; i < 4; i++)
                        text(c, keyName[key[i]], x + new int[]{0,-1,0,1}[i]*r*.75f, y + new int[]{-1,0,1,0}[i]*r*.75f, r*.17f);
                } else {
                    int i = g + 3;
                    boolean on = (m >> i & 1) != 0;
                    float ringMid = r * (RING_IN + 1f) * .5f;
                    // outer round arrow ring, separated from the center main button by empty space
                    p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.BUTT);
                    oval.set(x - ringMid, y - ringMid, x + ringMid, y + ringMid);
                    p.setStrokeWidth(r * (.94f - RING_IN));
                    for (int d = 0; d < 4; d++) {
                        p.setColor((m >> arrow(g, d) & 1) != 0 ? 0xFF2E9DFF : 0xFF1F5B35); p.setAlpha(alpha);
                        c.drawArc(oval, ARC[d], 90, false, p);
                    }
                    p.setColor(0xFF9FC7A6); p.setAlpha(alpha);
                    p.setStrokeWidth(r * .03f);
                    c.drawCircle(x, y, r * (RING_IN + .015f), p);
                    c.drawCircle(x, y, r * .985f, p);
                    float r1 = r * (RING_IN + .03f), r2 = r * .97f;
                    p.setStrokeWidth(r * .02f);
                    for (int sx = -1; sx <= 1; sx += 2)
                        for (int sy = -1; sy <= 1; sy += 2)
                            c.drawLine(x + sx*r1*.7071f, y + sy*r1*.7071f, x + sx*r2*.7071f, y + sy*r2*.7071f, p);
                    // inner main button
                    p.setColor(on ? 0xFFB9F2CD : 0xFF9FC7A6); p.setAlpha(alpha);
                    p.setStrokeWidth(r * .035f);
                    c.drawCircle(x, y, r * (INNER - .0175f), p);
                    p.setStyle(Paint.Style.FILL);
                    circle(c, x, y, r * (INNER - .035f), on ? 0xFF55C283 : 0xFF2F7D4C);
                    text(c, label[i], x, y - r*.06f, fit(label[i], r*.20f, r*.68f));
                    String sub = keyName[key[i]];
                    text(c, sub, x, y + r*.17f, fit(sub, r*.15f, r*.54f));
                    for (int d = 0; d < 4; d++) {
                        int k = arrow(g, d);
                        String s = key[k] == 42 ? "Bksp" : keyName[key[k]];   // the full name does not fit the ring
                        text(c, s, x + DX[d]*ringMid, y + DY[d]*ringMid, fit(s, r*.15f, r*(DX[d] == 0 ? .55f : .30f)));
                    }
                }
            }
            for (int i = firstTool(); i < toolCount(); i++) {
                p.setColor(i == 0 && edit || i == pressTool ? 0xFFB58900 : 0xAA000000);
                c.drawRoundRect(new RectF(toolX(i) - toolW(), h*.02f, toolX(i) + toolW(), h*.11f), 12, 12, p);
                String t = i == 0 && edit ? "DONE" : i == 4 ? (touchMode ? "TOUCH" : "KEYS") : tools[i];
                text(c, t, toolX(i), h*.065f, fit(t, toolW()*.36f, toolW()*1.75f));
            }
            text(c, edit ? "Tap to select, tap again to change key, drag to move" : hint != null ? hint : Hid.status, getWidth()/2f, h*.17f, h*.038f);
            if (edit) text(c, (selected == 0 ? "Joystick" : label[selected + 3]) + " vibration: " + (vibe[selected] == 0 ? "OFF" : vibe[selected]*20 + "%"), getWidth()/2f, h*.23f, h*.042f);
        }

        void tool(int i) {
            if (i == 0) { reset(); edit = !edit; if (!edit) save(); }
            else if (i == 1) pair();
            else if (i == 2) connect();
            else if (i == 3) wifi();
            else if (i == 4) {
                reset();                        // release everything in the old mode first
                touchMode = !touchMode; edit = false; save();
                say(touchMode ? "TOUCH mode: left stick = WASD, right half = mouse" : "KEYS mode");
            }
            else if (i == 5) { reset(); stopService(new Intent(Main.this, Hid.class)); finish(); }
            else if (i == 6) size[selected] = Math.max(.6f, size[selected] - .1f);
            else if (i == 7) size[selected] = Math.min(1.6f, size[selected] + .1f);
            else if (i == 8 || i == 9) {
                vibe[selected] = Math.max(0, Math.min(5, vibe[selected] + (i == 8 ? -1 : 1)));
                buzz(vibe[selected]); save();   // feel the new level
            }
            else if (i == 10) alpha = alpha <= 100 ? 255 : alpha - 40;
            else { sp.edit().clear().apply(); edit = false; recreate(); }
        }
        void assign(final int i) {
            String[] n = new String[codes.length];
            for (int k = 0; k < n.length; k++) n[k] = keyName[codes[k]];
            new AlertDialog.Builder(Main.this).setTitle("Key for " + label[i]).setItems(n, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { key[i] = codes[w]; save(); invalidate(); }
            }).show();
        }
        int hit(float x, float y) {
            int best = -1; double near = 9;
            for (int g = 4; g >= 0; g--) {
                double d = Math.hypot(x - pos[g][0]*getWidth(), y - pos[g][1]*getHeight()) / rad(g);
                if (d <= (g == 0 ? STICK_REACH : REACH) && d < near) { best = g; near = d; }
            }
            return best;
        }
        /* which controls a finger on group g is pressing */
        int controls(int g, float x, float y) {
            float r = rad(g), dx = (x - pos[g][0]*getWidth())/r, dy = (y - pos[g][1]*getHeight())/r;
            float d = (float) Math.hypot(dx, dy);
            if (g >= 1 && g <= 4) {
                if (d <= INNER) return 1 << (g + 3);
                if (d >= RING_IN) return 1 << arrow(g, side(dx, dy));
                return 0;                                       // empty gap between main button and arrow ring
            }
            if (g == 0) {
                if (d > 1) { dx /= d; dy /= d; }
                kx = dx; ky = dy;
                return (dy < -.35f ? 1 : 0) | (dx < -.35f ? 2 : 0) | (dy > .35f ? 4 : 0) | (dx > .35f ? 8 : 0);
            }
            if (d < .15f) return 0;
            return Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? 1 << 9 : 1 << 11) : (dy < 0 ? 1 << 8 : 1 << 10);
        }
        boolean isDown(int k) {
            if (k == 83 || k == 84) return (sent[0] & (k == 83 ? 1 : 2)) != 0;
            for (int j = 2; j < 8; j++) if (k != 0 && sent[j] == (byte) k) return true;
            return false;
        }
        void set(int id, int m) {
            if ((m & ~held.get(id)) != 0) buzz(vibe[owner.get(id)]);
            int added = m & ~mask();
            boolean again = false;
            for (int i = 0; i < key.length; i++)
                if ((added >> i & 1) != 0 && isDown(key[i])) again = mute[key[i]] = true;
            held.put(id, m);
            if (again) {   // another control already holds this key: release it briefly so it counts as a new press
                send();
                java.util.Arrays.fill(mute, false);
            }
        }

        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked(), i = e.getActionIndex(), id = e.getPointerId(i);
            float x = e.getX(i), y = e.getY(i);
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
                for (int t = firstTool(); t < toolCount(); t++)
                    if (Math.abs(x - toolX(t)) < toolW() && y < getHeight()*.13f) {
                        if (t == 5 || t == 0 && !edit) { longPress(t, id); invalidate(); return true; }
                        if (t != 8 && t != 9) buzz(NORMAL); tool(t); invalidate(); return true;
                    }
                int g = hit(x, y);
                if (touchMode && g != 0) {                  // only the stick is shown; the rest of the right half is the mouse
                    g = -1;
                    if (x >= getWidth() / 2f) padDown(e, id, x, y);
                }
                if (g >= 0) {
                    if (touchMode) buzz(vibe[0]);
                    owner.put(id, g);
                    if (edit) { fresh = selected != g; selected = g; downX = x; downY = y; buzz(vibe[g]); }
                    else {
                        requestUnbufferedDispatch(e);
                        if (g > 0) {
                            if (lift[g] != null && e.getEventTime() - leftT[g] <= DROP_MS
                                    && Math.hypot(x - leftX[g], y - leftY[g]) < rad(g)*.35f
                                    && controls(g, x, y) == held.get(100 + g)) {
                                removeCallbacks(lift[g]); lift[g] = null;       // same touch: carry on without a new press
                                held.put(id, held.get(100 + g)); held.delete(100 + g);
                            } else if (lift[g] != null) {
                                removeCallbacks(lift[g]); lift[g].run();
                            }
                        }
                        set(id, controls(g, x, y));
                    }
                }
            }
            if (press != null) {
                int k = e.findPointerIndex(pressId);
                boolean off = k < 0 || Math.abs(e.getX(k) - toolX(pressTool)) > toolW() || e.getY(k) > getHeight()*.13f;
                boolean up = id == pressId && (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP);
                if (up) say("Hold " + tools[pressTool] + " to use it");
                if (up || off || a == MotionEvent.ACTION_CANCEL) cancelPress();
            }
            if (touchMode) padEvent(e, a, id);
            if (edit) {
                int g = owner.get(id, -1);
                if (g >= 0) {
                    boolean moved = Math.hypot(x - downX, y - downY) > 20;
                    if (a == MotionEvent.ACTION_MOVE && moved) { pos[g][0] = x/getWidth(); pos[g][1] = y/getHeight(); downX = downY = -999; }
                    if (a == MotionEvent.ACTION_UP) {
                        if (!moved && downX >= 0 && !fresh) {
                            if (g >= 1 && g <= 4) {
                                float dx = x - pos[g][0]*getWidth(), dy = y - pos[g][1]*getHeight();
                                double d = Math.hypot(dx, dy) / rad(g);
                                if (d <= INNER) assign(g + 3);
                                else if (d >= RING_IN) assign(arrow(g, side(dx, dy)));
                            }
                            else {
                                float dx = x - pos[g][0]*getWidth(), dy = y - pos[g][1]*getHeight();
                                int d = Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? 1 : 3) : (dy < 0 ? 0 : 2);
                                assign((g == 0 ? 0 : 8) + d);
                            }
                        }
                        save();
                    }
                }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_CANCEL) owner.delete(id);
            } else {
                if (a == MotionEvent.ACTION_MOVE)
                    for (int k = 0; k < e.getPointerCount(); k++) {
                        int pid = e.getPointerId(k), g = owner.get(pid, -1);
                        if (g >= 0) set(pid, controls(g, e.getX(k), e.getY(k)));
                    }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) {
                    int g = owner.get(id, -1);
                    if (touchMode && g == 0) buzz(vibe[0] - 1);       // lighter pulse on release
                    if (g > 0 && held.get(id) != 0) {
                        leftT[g] = e.getEventTime(); leftX[g] = x; leftY[g] = y;
                        linger(g, held.get(id), DROP_MS);
                    }
                    owner.delete(id); held.delete(id);
                }
                if (a == MotionEvent.ACTION_CANCEL) reset();
                send();
            }
            invalidate();
            return true;
        }
        /* TOUCH mode: a finger lands on the mouse half */
        void padDown(MotionEvent e, int id, float x, float y) {
            Tap t = new Tap();
            t.startX = t.lastX = x; t.startY = t.lastY = y; t.time = e.getEventTime();
            pads.put(id, t);
            if (mover < 0) { mover = id; restX = restY = 0; }
            requestUnbufferedDispatch(e);
            buzz(vibe[1]);                                    // right half uses the Pass button's strength
        }
        void padEvent(MotionEvent e, int a, int id) {
            float density = getResources().getDisplayMetrics().density;
            for (int k = 0; k < e.getPointerCount(); k++) {
                int pid = e.getPointerId(k);
                Tap t = pads.get(pid);
                if (t == null) continue;
                float x = e.getX(k), y = e.getY(k);
                if (!t.moved && Math.hypot(x - t.startX, y - t.startY) > SLOP_DP * density) {
                    t.moved = true; t.lastX = x; t.lastY = y;   // start from here, so the pointer does not jump
                }
                if (t.moved && pid == mover) {
                    restX += (x - t.lastX) / density * SPEED; restY += (y - t.lastY) / density * SPEED;
                    move((int) restX, (int) restY);
                    restX -= (int) restX; restY -= (int) restY;
                    t.lastX = x; t.lastY = y;
                }
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) {
                Tap t = pads.get(id);
                if (t == null) return;
                pads.delete(id);
                if (id == mover) mover = -1;
                buzz(vibe[1] - 1);
                if (!t.moved && e.getEventTime() - t.time <= TAP_MS) click();
            }
        }
        void mouse(int buttons, int dx, int dy) {
            Hid.mouseReport[0] = (byte) buttons; Hid.mouseReport[1] = (byte) dx; Hid.mouseReport[2] = (byte) dy;
            if (Hid.me != null) Hid.me.sendMouse();
        }
        /* a report holds at most 127 steps each way, so a fast swipe is sent in pieces */
        void move(int dx, int dy) {
            while (dx != 0 || dy != 0) {
                int x = Math.max(-127, Math.min(127, dx)), y = Math.max(-127, Math.min(127, dy));
                mouse(clickUp != null ? 1 : 0, x, y);
                dx -= x; dy -= y;
            }
        }
        /* press and release the left button; two quick taps make a double click */
        void click() {
            release();
            mouse(1, 0, 0);
            clickUp = new Runnable() { public void run() { clickUp = null; mouse(0, 0, 0); } };
            postDelayed(clickUp, CLICK_MS);
        }
        void release() {
            if (clickUp == null) return;
            removeCallbacks(clickUp); clickUp.run();
        }
        /* keep a button's keys down a little longer after the finger has left */
        void linger(final int g, int m, long ms) {
            if (lift[g] != null) removeCallbacks(lift[g]);
            held.put(100 + g, m);
            lift[g] = new Runnable() { public void run() { lift[g] = null; held.delete(100 + g); send(); invalidate(); } };
            postDelayed(lift[g], ms);
        }
        void longPress(final int t, int id) {
            cancelPress();
            pressTool = t; pressId = id;
            press = new Runnable() { public void run() { press = null; pressTool = -1; buzz(NORMAL); tool(t); invalidate(); } };
            postDelayed(press, LONG_MS);
        }
        void cancelPress() { if (press != null) removeCallbacks(press); press = null; pressTool = -1; }
        void say(final String s) {
            hint = s;
            postDelayed(new Runnable() { public void run() { if (hint == s) { hint = null; invalidate(); } } }, 1500);
        }
        void reset() {
            cancelPress();
            for (int g = 1; g < 5; g++) if (lift[g] != null) { removeCallbacks(lift[g]); lift[g] = null; }
            release(); pads.clear(); mover = -1; owner.clear(); held.clear(); kx = ky = 0; send(); invalidate();
        }
        void send() {
            byte[] q = Hid.report;
            java.util.Arrays.fill(q, (byte) 0);
            int m = mask(), n = 2;
            for (int i = 0; i < key.length; i++) {
                if ((m >> i & 1) == 0 || key[i] == 0 || mute[key[i]]) continue;
                if (key[i] == 83) q[0] |= 1;
                else if (key[i] == 84) q[0] |= 2;
                else if (n < 8) {
                    boolean dup = false;
                    for (int j = 2; j < n; j++) dup |= q[j] == (byte) key[i];
                    if (!dup) q[n++] = (byte) key[i];
                }
            }
            if (Hid.me != null && !java.util.Arrays.equals(q, sent)) {   // only send changes, so nothing queues up
                System.arraycopy(q, 0, sent, 0, 8);
                Hid.me.send();
            }
        }
    }
}

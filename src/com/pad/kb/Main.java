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
        final Vibrator vib = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        final android.util.SparseArray<Swipe> swipes = new android.util.SparseArray<Swipe>(); // pointer -> its swipe
        final android.util.SparseArray<Runnable> waits = new android.util.SparseArray<Runnable>(); // pointer -> pending main key hold
        final Runnable[] lift = new Runnable[5]; // per button: pending release of its keys
        final Swipe[] left = new Swipe[5];       // per button: the finger that left last
        final boolean[] mute = new boolean[85];  // keys to leave out of the next report
        Runnable press; int pressId, pressTool = -1; String hint;   // long press on a tool
        final java.util.ArrayList<float[]> trail = new java.util.ArrayList<float[]>(); // x, y, time, pointer
        final byte[] sent = new byte[8];
        static final int TRAIL_MS = 220;
        static final float INNER = .62f; // inner circle of a button; in edit mode, tapping outside it picks an arrow
        static final float REACH = 1.15f, STICK_REACH = 1.3f; // controls also accept touches slightly outside their edge
        // swipe distances, in button radii
        static final float FLICK = .32f; // quick movement that counts as a swipe
        static final float DRAG = .5f;   // slow movement that counts as a swipe, or a turn to another arrow
        static final int FOLLOW_MS = 150; // how fast the reference point follows the finger, so slow drift is ignored
        static final int DRAG_MS = 1000; // slow swipes count only this long after landing, so a wandering thumb is ignored
        static final int DROP_MS = 25;   // a finger back this soon never really left: the screen lost it for a moment
        static final int LONG_MS = 500;  // EDIT and EXIT need a long press, so a stray touch cannot stop a match
        static final int HOLD_MS = 50;   // a tap or arrow stays pressed at least this long, so the game sees it
        static final int TAP_MS = 120;   // wait briefly before sending a button's main key, so a swipe sends only its arrow
        // vibration levels 0 (off) to 5: phones that cannot vary the strength still get a longer pulse
        final int[] BUZZ_MS = {0, 20, 30, 40, 55, 75}, BUZZ_AMP = {0, 90, 150, 255, 255, 255};
        static final int NORMAL = 3;
        final int[] vibe = {NORMAL, NORMAL, NORMAL, NORMAL, NORMAL}; // level of each group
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
        }
        void save() {
            SharedPreferences.Editor e = sp.edit().putInt("alpha", alpha);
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
        final int[] DX = {0,-1,0,1}, DY = {-1,0,1,0};
        int arrow(int g, int d) { return 12 + (g-1)*4 + d; }
        int side(float dx, float dy) { return Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? 1 : 3) : (dy < 0 ? 0 : 2); }
        int mask() { int m = 0; for (int i = 0; i < held.size(); i++) m |= held.valueAt(i); return m; }
        final String[] tools = {"EDIT","PAIR","CONNECT","EXIT","SIZE -","SIZE +","VIBE -","VIBE +","FADE","RESET"};
        float toolX(int i) { return getWidth() * (.055f + .099f * i); }
        float toolW() { return Math.min(getHeight() * .085f, getWidth() * .046f); }   // half the width of a tool
        int toolCount() { return edit ? tools.length : 4; }

        protected void onDraw(Canvas c) {
            int h = getHeight(), m = mask();
            int w = getWidth();
            for (int k = 0; k < 10; k++) {
                p.setStyle(Paint.Style.FILL); p.setColor(k % 2 == 0 ? 0xFF2F7D2B : 0xFF2A7227);
                c.drawRect(k*w/10f, 0, (k+1)*w/10f, h, p);
            }
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(h*.006f); p.setColor(0x66FFFFFF);
            c.drawLine(w/2f, 0, w/2f, h, p); c.drawCircle(w/2f, h*.55f, h*.22f, p); p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER); p.setFakeBoldText(true);
            for (int g = 0; g < 5; g++) {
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
                    circle(c, x, y, r, on ? 0xFF7FD6A0 : 0xFF9FC7A6);
                    circle(c, x, y, r*.95f, on ? 0xFF3FA66A : 0xFF1F5B35);
                    circle(c, x, y, r*INNER, on ? 0xFFB9F2CD : 0xFF9FC7A6);
                    circle(c, x, y, r*(INNER - .04f), on ? 0xFF55C283 : 0xFF2F7D4C);
                    text(c, label[i], x, y - r*.05f, r*.24f);
                    text(c, keyName[key[i]], x, y + r*.29f, r*.18f);
                    for (int d = 0; d < 4; d++) {
                        int k = arrow(g, d);
                        float ax = x + DX[d]*r*.79f, ay = y + DY[d]*r*.79f;
                        if ((m >> k & 1) != 0) circle(c, ax, ay, r*.17f, 0xFF2E9DFF);
                        String s = key[k] == 42 ? "Bksp" : keyName[key[k]];   // the full name does not fit the ring
                        text(c, s, ax, ay, fit(s, r*.17f, r*(DX[d] == 0 ? .7f : .4f)));
                    }
                }
            }
            drawTrail(c);
            for (int i = 0; i < toolCount(); i++) {
                p.setColor(i == 0 && edit || i == pressTool ? 0xFFB58900 : 0xAA000000);
                c.drawRoundRect(new RectF(toolX(i) - toolW(), h*.02f, toolX(i) + toolW(), h*.11f), 12, 12, p);
                text(c, i == 0 && edit ? "DONE" : tools[i], toolX(i), h*.065f, toolW()*.36f);
            }
            text(c, edit ? "Tap to select, tap again to change key, drag to move" : hint != null ? hint : Hid.status, getWidth()/2f, h*.17f, h*.038f);
            if (edit) text(c, (selected == 0 ? "Joystick" : label[selected + 3]) + " vibration: " + (vibe[selected] == 0 ? "OFF" : vibe[selected]*20 + "%"), getWidth()/2f, h*.23f, h*.042f);
        }

        void point(float x, float y, int id) {
            trail.add(new float[]{x, y, SystemClock.uptimeMillis() % 1000000, id});
        }
        void drawTrail(Canvas c) {
            float now = SystemClock.uptimeMillis() % 1000000;
            for (int i = trail.size() - 1; i >= 0; i--) {
                float age = now - trail.get(i)[2];
                if (age > TRAIL_MS || age < 0) trail.remove(i);
            }
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < trail.size(); i++) {
                float[] a = trail.get(i);
                for (int j = i - 1; j >= 0; j--) {          // join to the previous point of the same finger
                    float[] b = trail.get(j);
                    if (b[3] != a[3]) continue;
                    float life = Math.max(0, 1 - (now - a[2]) / TRAIL_MS);
                    p.setColor(Color.argb((int) (220 * life), 140, 235, 255));
                    p.setStrokeWidth(getHeight() * .045f * life);
                    c.drawLine(b[0], b[1], a[0], a[1], p);
                    break;
                }
            }
            if (!trail.isEmpty()) postInvalidateOnAnimation();
        }

        void tool(int i) {
            if (i == 0) { reset(); edit = !edit; if (!edit) save(); }
            else if (i == 1) pair();
            else if (i == 2) connect();
            else if (i == 3) { reset(); stopService(new Intent(Main.this, Hid.class)); finish(); }
            else if (i == 4) size[selected] = Math.max(.6f, size[selected] - .1f);
            else if (i == 5) size[selected] = Math.min(1.6f, size[selected] + .1f);
            else if (i == 6 || i == 7) {
                vibe[selected] = Math.max(0, Math.min(5, vibe[selected] + (i == 6 ? -1 : 1)));
                buzz(vibe[selected]); save();   // feel the new level
            }
            else if (i == 8) alpha = alpha <= 100 ? 255 : alpha - 40;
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
        /* follows one finger on a button and works out which arrow it is swiping to */
        class Swipe {
            final float sx, sy, r;       // where the finger landed, button radius
            float ax, ay, px, py;        // reference point, previous finger position
            long t, since;               // time of the previous position, time the arrow was pressed
            final long began;
            int dir = -1;
            boolean main;                // true once the button's main key has been sent by a hold or tap
            Swipe(float x, float y, float r, long t) { sx = ax = px = x; sy = ay = py = y; this.r = r; this.t = began = t; }
            void move(float x, float y, long now, boolean up) {
                float k = 1 - (float) Math.exp(-Math.max(0, now - t) / (float) FOLLOW_MS);
                ax += (px - ax)*k; ay += (py - ay)*k;
                px = x; py = y; t = now;
                float dx = x - ax, dy = y - ay;
                double d = Math.hypot(dx, dy);
                if (dir < 0) {
                    if (d < r*FLICK) { dx = x - sx; dy = y - sy; d = Math.hypot(dx, dy); if (d < r*DRAG || now - began > DRAG_MS) return; }
                    if (!clear(dx, dy) && d < r*DRAG && !up) return;   // diagonal so far: wait for a clearer direction
                } else if (d < r*DRAG || !clear(dx, dy) || side(dx, dy) == dir) return;
                dir = side(dx, dy); since = now; ax = x; ay = y;
            }
            boolean clear(float dx, float dy) {
                float a = Math.abs(dx), b = Math.abs(dy);
                return Math.max(a, b) > 1.3f*Math.min(a, b);
            }
        }
        /* which controls a finger on group g is pressing */
        int controls(int id, int g, float x, float y) {
            float r = rad(g), dx = (x - pos[g][0]*getWidth())/r, dy = (y - pos[g][1]*getHeight())/r;
            if (g >= 1 && g <= 4) {
                Swipe s = swipes.get(id);
                if (s == null) return 0;
                if (s.dir >= 0) return 1 << arrow(g, s.dir);  // swiping sends only the arrow, replacing the main key if held
                return s.main ? 1 << (g + 3) : 0;              // main key waits for tap lift or hold timer
            }
            float d = (float) Math.hypot(dx, dy);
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
                for (int t = 0; t < toolCount(); t++)
                    if (Math.abs(x - toolX(t)) < toolW() && y < getHeight()*.13f) {
                        if (t == 3 || t == 0 && !edit) { longPress(t, id); invalidate(); return true; }
                        if (t != 6 && t != 7) buzz(NORMAL); tool(t); invalidate(); return true;
                    }
                int g = hit(x, y);
                if (g >= 0) {
                    owner.put(id, g);
                    if (edit) { fresh = selected != g; selected = g; downX = x; downY = y; buzz(vibe[g]); }
                    else {
                        requestUnbufferedDispatch(e);
                        if (g > 0) {
                            trail.clear(); point(x, y, id);
                            Swipe s = left[g];
                            if (lift[g] != null && e.getEventTime() - s.t <= DROP_MS && Math.hypot(x - s.px, y - s.py) < s.r*DRAG) {
                                removeCallbacks(lift[g]); lift[g] = null;       // same touch: carry on without a new press
                                held.put(id, held.get(100 + g)); held.delete(100 + g);
                                s.move(x, y, e.getEventTime(), false);
                            } else {
                                if (lift[g] != null) { removeCallbacks(lift[g]); lift[g].run(); }
                                s = new Swipe(x, y, rad(g), e.getEventTime());
                                waitHold(id, g, s);
                            }
                            swipes.put(id, s);
                        }
                        set(id, controls(id, g, x, y));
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
            if (edit) {
                int g = owner.get(id, -1);
                if (g >= 0) {
                    boolean moved = Math.hypot(x - downX, y - downY) > 20;
                    if (a == MotionEvent.ACTION_MOVE && moved) { pos[g][0] = x/getWidth(); pos[g][1] = y/getHeight(); downX = downY = -999; }
                    if (a == MotionEvent.ACTION_UP) {
                        if (!moved && downX >= 0 && !fresh) {
                            if (g >= 1 && g <= 4) {
                                float dx = x - pos[g][0]*getWidth(), dy = y - pos[g][1]*getHeight();
                                assign(Math.hypot(dx, dy) > rad(g)*INNER ? arrow(g, side(dx, dy)) : g + 3);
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
                        if (g > 0) {
                            Swipe s = swipes.get(pid);
                            for (int h = 0; h < e.getHistorySize(); h++) {
                                float hx = e.getHistoricalX(k, h), hy = e.getHistoricalY(k, h);
                                point(hx, hy, pid);
                                if (s != null) s.move(hx, hy, e.getHistoricalEventTime(h), false);
                            }
                            point(e.getX(k), e.getY(k), pid);
                            if (s != null) {
                                s.move(e.getX(k), e.getY(k), e.getEventTime(), false);
                                if (s.dir >= 0) cancelWait(pid);
                            }
                        }
                        if (g >= 0) set(pid, controls(pid, g, e.getX(k), e.getY(k)));
                    }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) {
                    int g = owner.get(id, -1);
                    Swipe s = swipes.get(id);
                    cancelWait(id);
                    if (g > 0 && s != null) {
                        s.move(x, y, e.getEventTime(), true);   // catch very quick flicks
                        boolean tap = s.dir < 0 && !s.main;
                        if (tap) s.main = true;                 // quick tap: send the main key on lift
                        set(id, controls(id, g, x, y)); send();
                        left[g] = s;
                        long hold = tap ? HOLD_MS : s.dir < 0 ? 0 : HOLD_MS - (e.getEventTime() - s.since);
                        linger(g, held.get(id), Math.max(DROP_MS, hold));
                    }
                    owner.delete(id); held.delete(id); swipes.delete(id);
                }
                if (a == MotionEvent.ACTION_CANCEL) reset();
                send();
            }
            invalidate();
            return true;
        }
        /* wait briefly before sending a button's main key, so swiping sends only its arrow */
        void waitHold(final int id, final int g, final Swipe s) {
            cancelWait(id);
            Runnable r = new Runnable() {
                public void run() {
                    waits.delete(id);
                    if (edit || swipes.get(id) != s || owner.get(id, -1) != g || s.dir >= 0) return;
                    s.main = true;
                    set(id, controls(id, g, s.px, s.py)); send(); invalidate();
                }
            };
            waits.put(id, r);
            postDelayed(r, TAP_MS);
        }
        void cancelWait(int id) {
            Runnable r = waits.get(id);
            if (r != null) { removeCallbacks(r); waits.delete(id); }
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
            for (int k = 0; k < waits.size(); k++) removeCallbacks(waits.valueAt(k));
            waits.clear();
            for (int g = 1; g < 5; g++) if (lift[g] != null) { removeCallbacks(lift[g]); lift[g] = null; }
            swipes.clear(); owner.clear(); held.clear(); kx = ky = 0; send(); invalidate();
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

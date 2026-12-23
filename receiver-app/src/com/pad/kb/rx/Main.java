package com.pad.kb.rx;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;

public class Main extends Activity {
    TextView tvState, tvDetail, tvIp;
    Button btnToggle;

    public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF1A3A24);
        int pad = 48;
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Efootball Wi-Fi Receiver");
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        tvState = new TextView(this);
        tvState.setTextSize(22);
        tvState.setTypeface(null, Typeface.BOLD);
        tvState.setGravity(Gravity.CENTER);
        tvState.setPadding(0, 28, 0, 8);
        root.addView(tvState);

        tvDetail = new TextView(this);
        tvDetail.setTextColor(0xFFD5EBD9);
        tvDetail.setTextSize(16);
        tvDetail.setGravity(Gravity.CENTER);
        tvDetail.setPadding(0, 0, 0, 20);
        root.addView(tvDetail);

        tvIp = new TextView(this);
        tvIp.setTextColor(0xFF7FD6A0);
        tvIp.setTextSize(18);
        tvIp.setTypeface(Typeface.MONOSPACE);
        tvIp.setGravity(Gravity.CENTER);
        tvIp.setPadding(0, 0, 0, 32);
        root.addView(tvIp);

        btnToggle = new Button(this);
        btnToggle.setTextSize(18);
        btnToggle.setPadding(64, 24, 64, 24);
        btnToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (RxService.active) stopService(new Intent(Main.this, RxService.class));
                else startService(new Intent(Main.this, RxService.class));
                render();
            }
        });
        root.addView(btnToggle);

        TextView note = new TextView(this);
        note.setText("Needs KernelSU root and /dev/uhid.\nCreates a virtual keyboard + touchscreen.\nOn your phone controller, tap WIFI and pick this device.");
        note.setTextColor(0xFFA0C2A8);
        note.setTextSize(14);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, 28, 0, 0);
        root.addView(note);

        setContentView(root);
    }

    void render() {
        tvState.setText(RxService.state);
        int col = RxService.state.equals("Connected") ? 0xFF2E9DFF
            : RxService.state.equals("Active") ? 0xFF7FD6A0
            : RxService.state.equals("Error") ? 0xFFFF6B6B
            : 0xFFF2C230;
        tvState.setTextColor(col);
        tvDetail.setText(RxService.detail);
        tvIp.setText("IP: " + RxService.localIps() + "  |  Port: " + RxService.PORT);
        btnToggle.setText(RxService.active ? "STOP" : "START");
    }

    protected void onResume() {
        super.onResume();
        RxService.ui = new Runnable() { public void run() { render(); } };
        render();
    }

    protected void onPause() {
        RxService.ui = null;
        super.onPause();
    }
}

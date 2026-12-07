package com.eso.termuxconnector;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final class ToggleItem {
        final String key;
        final String title;
        final String subtitle;
        final boolean defVal;

        ToggleItem(String key, String title, String subtitle, boolean defVal) {
            this.key = key;
            this.title = title;
            this.subtitle = subtitle;
            this.defVal = defVal;
        }
    }

    private static final ToggleItem[] ITEMS = new ToggleItem[]{
            new ToggleItem(
                    ConnectorPrefs.KEY_ENABLED,
                    "In-App Socket Bridge (\\0eso_conn_<pkg>)",
                    "Aktifkan server IPC di dalam app target (VIEW_DUMP, CLICK, SET_TEXT, WEBVIEW_EVAL, START_ACTIVITY, PREFS_GET)",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_ANTI_OBSCURED,
                    "Bypass FLAG_WINDOW_IS_OBSCURED",
                    "Hapus flag overlay agar app target tidak menolak klik saat ada floating VD/overlay",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_GBOARD_SPOOF,
                    "Spoof Keyboard Gboard Official",
                    "Sembunyikan keyboard Termux & laporkan Gboard system IME ke app target",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_NET_SNIFF,
                    "In-Memory Network Sniffer",
                    "Rekam endpoint HTTP/OkHttp3 di dalam app target (baca via perintah NET_LOGS)",
                    false),
            new ToggleItem(
                    ConnectorPrefs.KEY_NO_SECURE,
                    "Bypass FLAG_SECURE (Per-App)",
                    "Hapus FLAG_SECURE Window & SurfaceView di dalam app target (bebas screenshot/VD)",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_BIO_BYPASS,
                    "Bypass Biometric / Fingerprint (Per-App)",
                    "Lewati prompt sidik jari non-crypto di app yang dicentang di scope Vector",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_FORCE_FOCUS,
                    "Force WindowFocus & Screen Interactive",
                    "Pastikan app tetap aktif di Virtual Display (--headless) & SCREEN_STEALTH tanpa pause",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_TOAST_CAPTURE,
                    "In-App Toast Interceptor (TOAST_LOGS)",
                    "Tangkap teks Toast/notif singkat langsung ke socket \\0eso_conn_<pkg>",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_STEALTH_ENV,
                    "Anti-Accessibility, Anti-ADB & Anti-Root",
                    "Sembunyikan status Accessibility, ADB, Dev Options, dan jalur root/Magisk/KSU dari app target",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_WEBVIEW_DEBUG,
                    "Force WebView DevTools Debugging",
                    "Paksa WebView.setWebContentsDebuggingEnabled(true) untuk inspeksi & kontrol akurat",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_NO_ANIM,
                    "Animasi 0ms Per-App (Turbo)",
                    "Matikan durasi animasi ValueAnimator khusus di dalam app target agar transisi instan",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_INSTALLER_SPOOF,
                    "Spoof Installer Play Store",
                    "Laporkan app target terpasang dari com.android.vending (Play Store)",
                    true),
            new ToggleItem(
                    ConnectorPrefs.KEY_SSL_UNPIN,
                    "Universal SSL Unpinning (Per-App)",
                    "Bypass OkHttp CertificatePinner, Conscrypt TrustManager, & WebView SSL error (khusus MITM)",
                    false)
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView header = new TextView(this);
        header.setText("Termux Connector");
        header.setTextColor(Color.WHITE);
        header.setTextSize(22f);
        root.addView(header);

        TextView sub = new TextView(this);
        sub.setText("Modul bridge in-app (0% risiko sistem). Centang app target yang ingin dikontrol di Vector.");
        sub.setTextColor(Color.parseColor("#8B949E"));
        sub.setTextSize(13f);
        sub.setPadding(0, pad / 4, 0, pad);
        root.addView(sub);

        for (ToggleItem item : ITEMS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, pad / 2, 0, pad / 2);

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            textCol.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView title = new TextView(this);
            title.setText(item.title);
            title.setTextColor(Color.WHITE);
            title.setTextSize(16f);
            textCol.addView(title);

            TextView desc = new TextView(this);
            desc.setText(item.subtitle);
            desc.setTextColor(Color.parseColor("#8B949E"));
            desc.setTextSize(12f);
            textCol.addView(desc);

            Switch sw = new Switch(this);
            sw.setChecked(ConnectorPrefs.isEnabled(this, item.key, item.defVal));
            sw.setOnCheckedChangeListener((btn, isChecked) -> {
                if (!ConnectorPrefs.setEnabled(this, item.key, isChecked)) {
                    Toast.makeText(this, "Gagal menyimpan " + item.key, Toast.LENGTH_SHORT).show();
                }
            });

            row.addView(textCol);
            row.addView(sw);
            root.addView(row);
        }

        TextView guide = new TextView(this);
        guide.setText("\nPerintah Socket (\\0eso_conn_<pkg>):\n"
                + "  PING | TOP_ACTIVITY | GET_INTENT | BACK\n"
                + "  VIEW_DUMP | VIEW_SCREENSHOT | VIEW_WAIT <id|teks> [ms]\n"
                + "  VIEW_CLICK / VIEW_LONG_CLICK <idx|id|teks>\n"
                + "  VIEW_SET_TEXT <idx|id>|<teks> | FORCE_FOCUS\n"
                + "  VIEW_SCROLL [idx|id] <down|up>\n"
                + "  TOUCH <x> <y> | SWIPE <x1> <y1> <x2> <y2> [ms]\n"
                + "  INPUT_TEXT <teks> | PASTE <teks> | KEY_EVENT <code>\n"
                + "  WEBVIEW_INFO | WEBVIEW_EVAL <js>\n"
                + "  WEBVIEW_LOAD <url> | WEBVIEW_COOKIES [url]\n"
                + "  START_ACTIVITY <cls> | OPEN_URI <uri>\n"
                + "  PREFS_GET [name] | PREFS_SET <n>|<k>|<t>|<v>\n"
                + "  NET_LOGS | NET_CLEAR");
        guide.setTextColor(Color.parseColor("#79C0FF"));
        guide.setTextSize(12f);
        root.addView(guide);

        scroll.addView(root);
        setContentView(scroll);
    }
}

package com.perki.tellyfinder;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Enumeration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Same APK for both devices: on the receiver (DTV installed) it runs the helper server;
 * on a phone it is a viewer that opens the receiver's Finder page.
 */
public class MainActivity extends Activity {
    private final Handler h = new Handler();
    private TextView tv, status;
    private EditText ip;
    private WebView web;
    private SharedPreferences sp;

    private final Runnable tick = new Runnable() {
        public void run() { refreshBox(); h.postDelayed(this, 1000); }
    };

    private boolean isBox() {
        try {
            getPackageManager().getPackageInfo(FinderCore.DTV_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("tf", MODE_PRIVATE);
        if (isBox()) buildBox(); else buildPhone();
    }

    // ---------------------------------------------------------------- receiver mode
    private boolean boxMode;

    private void buildBox() {
        boxMode = true;
        tv = new TextView(this);
        tv.setTextSize(26);
        tv.setPadding(48, 48, 48, 48);
        tv.setTextColor(0xFFE8F1FA);
        tv.setBackgroundColor(0xFF081424);
        tv.setGravity(Gravity.END);
        setContentView(tv);
        startService(new Intent(this, FinderService.class));
    }

    @Override protected void onResume() { super.onResume(); if (boxMode) h.post(tick); }
    @Override protected void onPause() { h.removeCallbacks(tick); super.onPause(); }

    private void refreshBox() {
        FinderCore c = FinderCore.get(this);
        String a = firstIp();
        tv.setText("TellyFinder\n\nافتح من الهاتف:\nhttp://" + (a == null ? "?" : a) + ":" + MiniHttp.PORT
                + "\n\nالخدمة: " + (c.isConnected() ? "متصل" : "غير متصل")
                + "\n" + c.lastError());
    }

    // ---------------------------------------------------------------- phone mode
    private void buildPhone() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF081424);
        root.setPadding(16, 16, 16, 16);

        LinearLayout row = new LinearLayout(this);
        ip = new EditText(this);
        ip.setHint("192.168.1.195");
        ip.setTextColor(0xFFE8F1FA);
        ip.setHintTextColor(0xFF7F95AB);
        ip.setSingleLine(true);
        ip.setInputType(InputType.TYPE_CLASS_TEXT);
        ip.setText(sp.getString("ip", ""));
        row.addView(ip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button go = new Button(this);
        go.setText("اتصال");
        go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { connect(); } });
        row.addView(go);
        Button find = new Button(this);
        find.setText("بحث");
        find.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { scan(); } });
        row.addView(find);
        root.addView(row);

        status = new TextView(this);
        status.setTextColor(0xFFA9C3DC);
        status.setPadding(4, 8, 4, 8);
        status.setText("اكتب عنوان الجهاز أو اضغط «بحث»");
        root.addView(status);

        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        ws.setMediaPlaybackRequiresUserGesture(false);
        web.setBackgroundColor(0xFF081424);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) { status.setText("تم الاتصال: " + url); }
            @Override public void onReceivedError(WebView v, int code, String desc, String url) {
                status.setText("تعذّر الوصول إلى الجهاز. تأكد أن الهاتف والجهاز على نفس الشبكة وأن TellyFinder يعمل عليه.");
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        if (ip.getText().length() > 0) connect();
    }

    private void connect() {
        String a = ip.getText().toString().trim();
        if (a.length() == 0) { status.setText("اكتب عنوان الجهاز أو اضغط «بحث»"); return; }
        if (a.indexOf(':') < 0) a = a + ":" + MiniHttp.PORT;
        sp.edit().putString("ip", a).apply();
        status.setText("جارٍ الاتصال بـ " + a);
        web.loadUrl("http://" + a + "/");
    }

    private void scan() {
        final String base = subnetBase();
        if (base == null) { status.setText("لا توجد شبكة Wi-Fi. اتصل بنفس شبكة الجهاز."); return; }
        status.setText("جارٍ البحث في " + base + "x ...");
        new Thread(new Runnable() {
            public void run() {
                final AtomicReference<String> found = new AtomicReference<String>();
                ExecutorService ex = Executors.newFixedThreadPool(48);
                for (int i = 1; i < 255; i++) {
                    final String host = base + i;
                    ex.execute(new Runnable() {
                        public void run() {
                            Socket s = new Socket();
                            try {
                                s.connect(new InetSocketAddress(host, MiniHttp.PORT), 500);
                                found.compareAndSet(null, host);
                            } catch (Exception ignore) {
                            } finally { try { s.close(); } catch (Exception ignore) { } }
                        }
                    });
                }
                ex.shutdown();
                try { ex.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException ignore) { }
                final String r = found.get();
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (r == null) { status.setText("لم أجد الجهاز. تأكد أن TellyFinder مفتوح عليه، أو اكتب العنوان يدويًا."); }
                        else { ip.setText(r); connect(); }
                    }
                });
            }
        }).start();
    }

    // ---------------------------------------------------------------- helpers
    /** Best site-local IPv4 of this device (prefers Wi-Fi / Ethernet over mobile data). */
    private String firstIp() {
        String any = null;
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            while (e.hasMoreElements()) {
                NetworkInterface n = e.nextElement();
                Enumeration<InetAddress> ad = n.getInetAddresses();
                while (ad.hasMoreElements()) {
                    InetAddress a = ad.nextElement();
                    if (a.isLoopbackAddress() || !(a instanceof Inet4Address)) continue;
                    String nm = n.getName();
                    if (nm.startsWith("wlan") || nm.startsWith("eth")) return a.getHostAddress();
                    if (any == null) any = a.getHostAddress();
                }
            }
        } catch (Exception ignore) { }
        return any;
    }

    private String subnetBase() {
        String a = firstIp();
        if (a == null) return null;
        int i = a.lastIndexOf('.');
        return i < 0 ? null : a.substring(0, i + 1);
    }
}

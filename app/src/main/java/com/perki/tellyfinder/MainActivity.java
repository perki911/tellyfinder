package com.perki.tellyfinder;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.widget.TextView;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

public class MainActivity extends Activity {
    private TextView tv;
    private final Handler h = new Handler();
    private final Runnable tick = new Runnable() {
        public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        tv = new TextView(this);
        tv.setTextSize(26);
        tv.setPadding(48, 48, 48, 48);
        tv.setTextColor(0xFFE8F1FA);
        tv.setBackgroundColor(0xFF081424);
        tv.setGravity(Gravity.END);
        setContentView(tv);
        startService(new Intent(this, FinderService.class));
    }

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { h.removeCallbacks(tick); super.onPause(); }

    private String localIp() {
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            while (e.hasMoreElements()) {
                Enumeration<InetAddress> ad = e.nextElement().getInetAddresses();
                while (ad.hasMoreElements()) {
                    InetAddress a = ad.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) return a.getHostAddress();
                }
            }
        } catch (Exception ignore) { }
        return "?";
    }

    private void refresh() {
        FinderCore c = FinderCore.get(this);
        tv.setText("TellyFinder\n\nافتح من الهاتف:\nhttp://" + localIp() + ":" + MiniHttp.PORT
                + "\n\nالخدمة: " + (c.isConnected() ? "متصل" : "غير متصل")
                + "\n" + c.lastError());
    }
}

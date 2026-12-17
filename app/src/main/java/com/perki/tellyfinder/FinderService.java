package com.perki.tellyfinder;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class FinderService extends Service {
    private MiniHttp http;

    @Override public void onCreate() {
        super.onCreate();
        FinderCore core = FinderCore.get(this);
        core.start();
        http = new MiniHttp(this, core);
        new Thread(http, "finder-http").start();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) { return START_STICKY; }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onDestroy() { if (http != null) http.stop(); super.onDestroy(); }
}

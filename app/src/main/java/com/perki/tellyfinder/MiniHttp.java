package com.perki.tellyfinder;

import android.content.Context;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny HTTP server: serves the Finder page and a few JSON endpoints, LAN clients only. */
public class MiniHttp implements Runnable {
    static final int PORT = 8765;
    private final Context ctx;
    private final FinderCore core;
    private ServerSocket ss;
    private volatile boolean running = true;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    MiniHttp(Context c, FinderCore core) { this.ctx = c; this.core = core; }

    public void run() {
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(PORT));
        } catch (IOException e) { core.log("http bind failed: " + e); return; }
        core.log("http listening on " + PORT);
        while (running) {
            try {
                final Socket s = ss.accept();
                pool.execute(new Runnable() { public void run() { handle(s); } });
            } catch (IOException e) { if (running) core.log("accept: " + e); }
        }
    }

    void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (IOException ignore) { }
        pool.shutdownNow();
    }

    private static int num(Map<String, String> q, String k, int d) {
        try { return Integer.parseInt(q.get(k)); } catch (Exception e) { return d; }
    }

    private static Map<String, String> parse(String qs) {
        Map<String, String> m = new HashMap<String, String>();
        for (String kv : qs.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            try { m.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), "UTF-8")); }
            catch (Exception ignore) { }
        }
        return m;
    }

    private byte[] asset(String name) throws IOException {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    private static byte[] utf8(String s) {
        try { return s.getBytes("UTF-8"); } catch (Exception e) { return new byte[0]; }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            InetAddress a = s.getInetAddress();
            if (!(a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress())) return;
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = r.readLine();
            if (line == null) return;
            String h;
            boolean tf = false;
            while ((h = r.readLine()) != null && h.length() > 0) {
                if (h.toLowerCase().startsWith("x-tf:")) tf = true;
            }
            String[] parts = line.split(" ");
            String target = parts.length > 1 ? parts[1] : "/";
            String path = target, qs = "";
            int qi = target.indexOf('?');
            if (qi >= 0) { path = target.substring(0, qi); qs = target.substring(qi + 1); }
            Map<String, String> q = parse(qs);
            String type = "application/json; charset=utf-8";
            byte[] body;
            if (path.equals("/") || path.equals("/index.html")) {
                type = "text/html; charset=utf-8";
                body = asset("index.html");
            } else if (path.equals("/api/status")) {
                body = utf8(core.statusJson());
            } else if (path.equals("/api/sats")) {
                body = utf8(core.satsJson());
            } else if (path.equals("/api/tps")) {
                body = utf8(core.tpsJson(num(q, "sat", 1)));
            } else if (path.equals("/api/backups")) {
                body = utf8(core.backupsJson());
            } else if (path.startsWith("/api/tp/") || path.equals("/api/backup") || path.equals("/api/restore")) {
                if (!tf) {
                    body = utf8("{\"ok\":false,\"error\":\"missing header\"}");
                } else if (path.equals("/api/tp/add")) {
                    body = utf8(core.tpAdd(num(q, "sat", 1), num(q, "freq", 0), num(q, "sr", 0), num(q, "pol", 0)));
                } else if (path.equals("/api/tp/edit")) {
                    body = utf8(core.tpEdit(num(q, "id", -1), num(q, "freq", 0), num(q, "sr", 0), num(q, "pol", 0)));
                } else if (path.equals("/api/tp/del")) {
                    body = utf8(core.tpDel(num(q, "id", -1)));
                } else if (path.equals("/api/tp/delsat")) {
                    body = utf8(core.tpDelSat(num(q, "sat", -1)));
                } else if (path.equals("/api/backup")) {
                    body = utf8(core.backup(FinderCore.newBackupPath()));
                } else if (path.equals("/api/restore")) {
                    body = utf8(core.restore(q.get("path")));
                } else {
                    write(s, 404, "text/plain", utf8("not found"));
                    return;
                }
            } else if (path.equals("/api/lock")) {
                body = utf8(core.lock(num(q, "sat", 1), num(q, "freq", 0), num(q, "sr", 0), num(q, "pol", 0)));
            } else if (path.equals("/api/log")) {
                type = "text/plain; charset=utf-8";
                body = utf8(core.logText());
            } else {
                write(s, 404, "text/plain", utf8("not found"));
                return;
            }
            write(s, 200, type, body);
        } catch (Throwable ignore) {
        } finally {
            try { s.close(); } catch (IOException ignore) { }
        }
    }

    private void write(Socket s, int code, String type, byte[] body) throws IOException {
        OutputStream o = s.getOutputStream();
        String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : code == 403 ? " Forbidden" : " Not Found") + "\r\n"
                + "Content-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        o.write(utf8(head));
        o.write(body);
        o.flush();
    }
}

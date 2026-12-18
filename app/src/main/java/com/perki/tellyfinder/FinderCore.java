package com.perki.tellyfinder;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.net.Uri;
import android.os.IBinder;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;

/** Talks to Amlogic TVService using the classes of the installed DTV app (loaded by reflection). */
public class FinderCore {
    static final String DTV_PKG = "com.streambus.DTVPlayer";
    private static FinderCore inst;

    static synchronized FinderCore get(Context c) {
        if (inst == null) inst = new FinderCore(c.getApplicationContext());
        return inst;
    }

    private final Context app;
    private Context dtvCtx;
    private ClassLoader loader;
    private Class<?> svcCls, paramsCls;
    private volatile Object svc;
    private boolean started;
    private volatile String lastError = "";
    private final ArrayList<String> log = new ArrayList<String>();

    private FinderCore(Context c) { app = c; }

    synchronized void log(String s) {
        log.add(s);
        while (log.size() > 60) log.remove(0);
    }

    synchronized String logText() {
        StringBuilder b = new StringBuilder();
        for (String s : log) b.append(s).append('\n');
        return b.toString();
    }

    String lastError() { return lastError; }
    boolean isConnected() { return svc != null; }

    private void fail(String where, Throwable t) {
        Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
        lastError = where + ": " + c;
        log(lastError);
    }

    static String q(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch == '\n') b.append("\\n");
            else if (ch < 32) b.append(' ');
            else b.append(ch);
        }
        return b.append('"').toString();
    }

    private final ServiceConnection conn = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
            try {
                Class<?> stub = loader.loadClass("com.amlogic.tvservice.ITVService$Stub");
                svc = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
                lastError = "";
                log("connected to TVService");
            } catch (Throwable t) { fail("asInterface", t); }
        }
        public void onServiceDisconnected(ComponentName n) {
            svc = null;
            log("TVService disconnected");
        }
    };

    synchronized void start() {
        if (started) return;
        try {
            dtvCtx = app.createPackageContext(DTV_PKG,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            loader = dtvCtx.getClassLoader();
            svcCls = loader.loadClass("com.amlogic.tvservice.ITVService");
            paramsCls = loader.loadClass("com.amlogic.tvutil.TVChannelParams");
            Intent i = new Intent("com.amlogic.tvservice.TVService");
            i.setPackage("com.amlogic.tvservice");
            boolean ok = app.bindService(i, conn, Context.BIND_AUTO_CREATE);
            log("bindService=" + ok);
            started = true;
        } catch (Throwable t) { fail("start", t); }
    }

    private int callInt(String name) {
        Object s = svc;
        if (s == null) return -1;
        try {
            return ((Number) svcCls.getMethod(name).invoke(s)).intValue();
        } catch (Throwable t) { fail(name, t); return -1; }
    }

    String statusJson() {
        int st = callInt("getFrontendStatus");
        int sg = callInt("getFrontendSignalStrength");
        int sn = callInt("getFrontendSNR");
        int be = callInt("getFrontendBER");
        boolean locked = st >= 0 && (st & 0x10) != 0;
        return "{\"connected\":" + (svc != null) + ",\"status\":" + st + ",\"strength\":" + sg
                + ",\"snr\":" + sn + ",\"ber\":" + be + ",\"locked\":" + locked
                + ",\"error\":" + q(lastError) + "}";
    }

    private String bad(String msg) { return "{\"ok\":false,\"error\":" + q(msg) + "}"; }

    /** freq in MHz, sr in kSym/s, pol 0=H 1=V (the app multiplies by 1000, as DTV does). */
    String lock(int sat, int freqMHz, int srKs, int pol) {
        Object s = svc;
        if (s == null) return bad("TVService not connected");
        if (freqMHz < 3000 || freqMHz > 14000) return bad("freq out of range");
        if (srKs < 1000 || srKs > 60000) return bad("symbol rate out of range");
        if (pol != 0 && pol != 1) return bad("pol must be 0 or 1");
        try {
            Method f = paramsCls.getMethod("dvbsParams", Context.class,
                    int.class, int.class, int.class, int.class);
            Object p = f.invoke(null, dtvCtx, freqMHz * 1000, srKs * 1000, sat, pol);
            svcCls.getMethod("lock", paramsCls).invoke(s, p);
            log("lock sat=" + sat + " f=" + freqMHz + " sr=" + srKs + " pol=" + pol);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("lock", t); return bad(lastError); }
    }

    // ---- Database access: plain SQL through DTV's data provider (no DTV classes, so no native libs) ----
    private static final Uri RD = Uri.parse("content://com.amlogic.tv.tvdataprovider/rd_db");
    private static final Uri WR = Uri.parse("content://com.amlogic.tv.tvdataprovider/wr_db");

    private Cursor rd(String sql) { return app.getContentResolver().query(RD, null, sql, null, null); }

    private void wr(String sql) {
        Cursor c = app.getContentResolver().query(WR, null, sql, null, null);
        if (c != null) c.close();
    }

    private static int col(Cursor c, String name) { return c.getColumnIndex(name); }

    String satsJson() {
        Cursor c = null;
        try {
            c = rd("select * from sat_para_table");
            if (c == null) return bad("data provider returned nothing");
            int ci = col(c, "db_id"), cn = col(c, "sat_name");
            StringBuilder b = new StringBuilder("{\"ok\":true,\"sats\":[");
            boolean first = true;
            while (c.moveToNext()) {
                if (!first) b.append(',');
                first = false;
                b.append("{\"id\":").append(ci >= 0 ? c.getInt(ci) : 0)
                        .append(",\"name\":").append(q(cn >= 0 ? c.getString(cn) : "")).append('}');
            }
            return b.append("]}").toString();
        } catch (Throwable t) {
            fail("sats", t);
            return "{\"ok\":false,\"sats\":[],\"error\":" + q(lastError) + "}";
        } finally { if (c != null) c.close(); }
    }

    /** All transponders DTV saved for a satellite. freq in MHz, sr in kSym/s. */
    String tpsJson(int sat) {
        Cursor c = null;
        try {
            c = rd("select * from ts_table where db_sat_para_id = " + sat + " order by freq");
            if (c == null) return bad("data provider returned nothing");
            int ci = col(c, "db_id"), cf = col(c, "freq"), cs = col(c, "symb"), cp = col(c, "polar");
            StringBuilder b = new StringBuilder("{\"ok\":true,\"tps\":[");
            boolean first = true;
            while (c.moveToNext()) {
                if (!first) b.append(',');
                first = false;
                b.append("{\"id\":").append(c.getInt(ci)).append(",\"f\":").append(c.getInt(cf) / 1000)
                        .append(",\"sr\":").append(c.getInt(cs) / 1000).append(",\"pol\":").append(c.getInt(cp)).append('}');
            }
            return b.append("]}").toString();
        } catch (Throwable t) {
            fail("tps", t);
            return "{\"ok\":false,\"tps\":[],\"error\":" + q(lastError) + "}";
        } finally { if (c != null) c.close(); }
    }

    private String checkTp(int freqMHz, int srKs, int pol) {
        if (freqMHz < 3000 || freqMHz > 14000) return "freq out of range";
        if (srKs < 1000 || srKs > 60000) return "symbol rate out of range";
        if (pol != 0 && pol != 1) return "pol must be 0 or 1";
        return null;
    }

    /** Add a transponder the same way DTV does: update it if it exists, otherwise insert a row. */
    String tpAdd(int sat, int freqMHz, int srKs, int pol) {
        String e = checkTp(freqMHz, srKs, pol);
        if (e != null) return bad(e);
        if (paramsCls == null) return bad("not started");
        Cursor c = null;
        try {
            Object p = paramsCls.getMethod("dvbsParams", Context.class, int.class, int.class, int.class, int.class)
                    .invoke(null, dtvCtx, freqMHz * 1000, srKs * 1000, sat, pol);
            int mode = ((Number) paramsCls.getMethod("getMode").invoke(p)).intValue();
            int mod = ((Number) paramsCls.getMethod("getModulation").invoke(p)).intValue();
            int f = freqMHz * 1000, sr = srKs * 1000;
            c = rd("select db_id from ts_table where src = " + mode + " and freq = " + f
                    + " and db_sat_para_id = " + sat + " and polar = " + pol);
            if (c != null && c.moveToFirst()) {
                wr("update ts_table set symb=" + sr + ", mod=" + mod + " where db_id = " + c.getInt(0));
            } else {
                wr("insert into ts_table(src,freq,db_sat_para_id,polar,db_net_id,ts_id,symb,mod,bw,snr,ber,strength,std,aud_mode,flags) values("
                        + mode + "," + f + "," + sat + "," + pol + ",-1,65535," + sr + "," + mod + ",0,0,0,0,0,0,0)");
            }
            log("tp add sat=" + sat + " " + freqMHz + "/" + pol + "/" + srKs);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpAdd", t); return bad(lastError); }
        finally { if (c != null) c.close(); }
    }

    String tpEdit(int id, int freqMHz, int srKs, int pol) {
        String e = checkTp(freqMHz, srKs, pol);
        if (e != null) return bad(e);
        if (id < 0) return bad("bad id");
        try {
            wr("update ts_table set freq=" + (freqMHz * 1000) + ", symb=" + (srKs * 1000)
                    + ", polar=" + pol + " where db_id = " + id);
            log("tp edit id=" + id + " " + freqMHz + "/" + pol + "/" + srKs);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpEdit", t); return bad(lastError); }
    }

    String tpDel(int id) {
        if (id < 0) return bad("bad id");
        try {
            wr("delete from ts_table where db_id = " + id);
            log("tp del id=" + id);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpDel", t); return bad(lastError); }
    }

    String tpDelSat(int sat) {
        if (sat < 0) return bad("bad satellite");
        try {
            wr("delete from ts_table where db_sat_para_id = " + sat);
            log("tp del all sat=" + sat);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpDelSat", t); return bad(lastError); }
    }

    private static final String BK_DIR = "/sdcard/";
    private static boolean okBackupPath(String p) {
        return p != null && p.startsWith(BK_DIR + "tellyfinder_") && p.endsWith(".xml")
                && p.indexOf("..") < 0 && p.indexOf('/', BK_DIR.length()) < 0;
    }

    static String newBackupPath() {
        return BK_DIR + "tellyfinder_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                java.util.Locale.US).format(new java.util.Date()) + ".xml";
    }

    /** Asks TVService to export the satellite/transponder database to an XML file. */
    String backup(String path) {
        Object s = svc;
        if (s == null) return bad("TVService not connected");
        if (!okBackupPath(path)) return bad("backup path must be /sdcard/tellyfinder_*.xml");
        try {
            svcCls.getMethod("exportDatabase", String.class).invoke(s, path);
            log("exportDatabase " + path);
            return "{\"ok\":true,\"path\":" + q(path) + "}";
        } catch (Throwable t) { fail("backup", t); return bad(lastError); }
    }

    /** Asks TVService to load a backup XML back into the database (same call DTV uses for factory defaults). */
    String restore(String path) {
        Object s = svc;
        if (s == null) return bad("TVService not connected");
        if (!okBackupPath(path)) return bad("backup path must be /sdcard/tellyfinder_*.xml");
        if (!new java.io.File(path).exists()) return bad("file not found");
        try {
            svcCls.getMethod("importDatabase", String.class).invoke(s, path);
            log("importDatabase " + path);
            return "{\"ok\":true,\"path\":" + q(path) + "}";
        } catch (Throwable t) { fail("restore", t); return bad(lastError); }
    }

    String backupsJson() {
        StringBuilder b = new StringBuilder("{\"ok\":true,\"files\":[");
        java.io.File[] fs = new java.io.File(BK_DIR).listFiles();
        boolean first = true;
        if (fs != null) {
            java.util.Arrays.sort(fs, new java.util.Comparator<java.io.File>() {
                public int compare(java.io.File a, java.io.File c) { return c.getName().compareTo(a.getName()); }
            });
            for (java.io.File f : fs) {
                if (!okBackupPath(f.getPath())) continue;
                if (!first) b.append(',');
                first = false;
                b.append("{\"name\":").append(q(f.getName())).append(",\"path\":").append(q(f.getPath()))
                        .append(",\"size\":").append(f.length()).append('}');
            }
        }
        return b.append("]}").toString();
    }
}

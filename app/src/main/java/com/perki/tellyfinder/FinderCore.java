package com.perki.tellyfinder;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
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
    private Class<?> svcCls, paramsCls, satCls;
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
            satCls = loader.loadClass("com.amlogic.tvutil.TVSatellite");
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

    String satsJson() {
        if (satCls == null) return "{\"ok\":false,\"sats\":[],\"error\":" + q(lastError) + "}";
        try {
            Object arr = satCls.getMethod("tvSatelliteList", Context.class).invoke(null, dtvCtx);
            int n = arr == null ? 0 : Array.getLength(arr);
            Method gid = satCls.getMethod("getSatelliteId");
            Method gnm = satCls.getMethod("getSatelliteName");
            Method lon = satCls.getMethod("selectLongitudeBySatID", Context.class, int.class);
            StringBuilder b = new StringBuilder("{\"ok\":true,\"sats\":[");
            for (int i = 0; i < n; i++) {
                Object x = Array.get(arr, i);
                int id = ((Number) gid.invoke(x)).intValue();
                String nm = String.valueOf(gnm.invoke(x));
                double lo = 0;
                try { lo = ((Number) lon.invoke(null, dtvCtx, id)).doubleValue(); } catch (Throwable ignore) { }
                if (Double.isNaN(lo) || Double.isInfinite(lo)) lo = 0;
                if (i > 0) b.append(',');
                b.append("{\"id\":").append(id).append(",\"name\":").append(q(nm))
                        .append(",\"lon\":").append(lo).append('}');
            }
            return b.append("]}").toString();
        } catch (Throwable t) {
            fail("sats", t);
            return "{\"ok\":false,\"sats\":[],\"error\":" + q(lastError) + "}";
        }
    }

    /** All transponders DTV saved for a satellite (table ts_table). freq in MHz, sr in kSym/s. */
    String tpsJson(int sat) {
        if (loader == null) return "{\"ok\":false,\"tps\":[],\"error\":" + q(lastError) + "}";
        try {
            Class<?> chCls = loader.loadClass("com.amlogic.tvutil.TVChannel");
            Object arr = chCls.getMethod("tvChannelList", Context.class, int.class).invoke(null, dtvCtx, sat);
            int n = arr == null ? 0 : Array.getLength(arr);
            Method gi = chCls.getMethod("getID");
            Method gp = chCls.getMethod("getParams");
            Method gf = paramsCls.getMethod("getFrequency");
            Method gs = paramsCls.getMethod("getSymbolRate");
            Method go = paramsCls.getMethod("getPolarisation");
            StringBuilder b = new StringBuilder("{\"ok\":true,\"tps\":[");
            boolean first = true;
            for (int i = 0; i < n; i++) {
                Object ch = Array.get(arr, i);
                Object p = gp.invoke(ch);
                if (p == null) continue;
                int id = ((Number) gi.invoke(ch)).intValue();
                int f = ((Number) gf.invoke(p)).intValue() / 1000;
                int sr = ((Number) gs.invoke(p)).intValue() / 1000;
                int po = ((Number) go.invoke(p)).intValue();
                if (!first) b.append(',');
                first = false;
                b.append("{\"id\":").append(id).append(",\"f\":").append(f)
                        .append(",\"sr\":").append(sr).append(",\"pol\":").append(po).append('}');
            }
            return b.append("]}").toString();
        } catch (Throwable t) {
            fail("tps", t);
            return "{\"ok\":false,\"tps\":[],\"error\":" + q(lastError) + "}";
        }
    }

    private String checkTp(int freqMHz, int srKs, int pol) {
        if (freqMHz < 3000 || freqMHz > 14000) return "freq out of range";
        if (srKs < 1000 || srKs > 60000) return "symbol rate out of range";
        if (pol != 0 && pol != 1) return "pol must be 0 or 1";
        return null;
    }

    private Object tvChannelById(Class<?> chCls, int id) throws Exception {
        return chCls.getMethod("selectByID", Context.class, int.class).invoke(null, dtvCtx, id);
    }

    /** Add a transponder (DTV's own constructor inserts it, or updates it if it already exists). */
    String tpAdd(int sat, int freqMHz, int srKs, int pol) {
        String e = checkTp(freqMHz, srKs, pol);
        if (e != null) return bad(e);
        if (loader == null) return bad("not started");
        try {
            Class<?> chCls = loader.loadClass("com.amlogic.tvutil.TVChannel");
            Object p = paramsCls.getMethod("dvbsParams", Context.class, int.class, int.class, int.class, int.class)
                    .invoke(null, dtvCtx, freqMHz * 1000, srKs * 1000, sat, pol);
            chCls.getConstructor(Context.class, paramsCls).newInstance(dtvCtx, p);
            log("tp add sat=" + sat + " " + freqMHz + "/" + pol + "/" + srKs);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpAdd", t); return bad(lastError); }
    }

    String tpEdit(int id, int freqMHz, int srKs, int pol) {
        String e = checkTp(freqMHz, srKs, pol);
        if (e != null) return bad(e);
        if (loader == null) return bad("not started");
        try {
            Class<?> chCls = loader.loadClass("com.amlogic.tvutil.TVChannel");
            Object ch = tvChannelById(chCls, id);
            if (ch == null) return bad("transponder not found");
            chCls.getMethod("setFrequency", int.class).invoke(ch, freqMHz * 1000);
            chCls.getMethod("setSymbolRate", int.class).invoke(ch, srKs * 1000);
            chCls.getMethod("setPolarisation", int.class).invoke(ch, pol);
            log("tp edit id=" + id + " " + freqMHz + "/" + pol + "/" + srKs);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpEdit", t); return bad(lastError); }
    }

    String tpDel(int id) {
        if (loader == null) return bad("not started");
        try {
            Class<?> chCls = loader.loadClass("com.amlogic.tvutil.TVChannel");
            Object ch = tvChannelById(chCls, id);
            if (ch == null) return bad("transponder not found");
            chCls.getMethod("tvChannelDel", Context.class).invoke(ch, dtvCtx);
            log("tp del id=" + id);
            return "{\"ok\":true}";
        } catch (Throwable t) { fail("tpDel", t); return bad(lastError); }
    }

    String tpDelSat(int sat) {
        if (loader == null) return bad("not started");
        try {
            Class<?> chCls = loader.loadClass("com.amlogic.tvutil.TVChannel");
            chCls.getMethod("tvChannelDelBySatID", Context.class, int.class).invoke(null, dtvCtx, sat);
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

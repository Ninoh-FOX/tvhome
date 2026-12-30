package local.tv.home;

import android.content.*;
import android.net.wifi.p2p.*;
import android.os.*;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Anuncia la tele como pantalla Miracast. No corre en la app: lo lanza app_process con los permisos de adb,
 * solo mientras el modo espejo esta abierto. Al cortarse la conexion adb muere y Android retira el anuncio.
 */
public final class P2pHelper {
    static final String NAME = "SmartTV";
    private static void out(String s) { System.out.println("@" + s); System.out.flush(); }

    static final class Shell extends ContextWrapper {
        Shell(Context c) { super(c); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public Context getApplicationContext() { return this; }
        @Override public AttributionSource getAttributionSource() { return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build(); }
    }
    interface Step { void run(WifiP2pManager.ActionListener l); }

    private static WifiP2pManager m; private static WifiP2pManager.Channel ch; private static Handler h; private static String last = "";

    public static void main(String[] a) {
        try {
            Looper.prepareMainLooper(); h = new Handler(Looper.getMainLooper());
            Class<?> at = Class.forName("android.app.ActivityThread"); Object t = at.getMethod("systemMain").invoke(null);
            Context c = new Shell((Context) at.getMethod("getSystemContext").invoke(t));
            m = (WifiP2pManager) c.getSystemService(Context.WIFI_P2P_SERVICE);
            ch = m.initialize(c, Looper.getMainLooper(), () -> { out("ERR canal"); System.exit(1); });
            final boolean off = a.length > 0 && a[0].equals("off");
            // primero se quita el grupo que hubiera dejado otra app
            step(l -> m.removeGroup(ch, l), 0, ok -> h.postDelayed(off ? P2pHelper::off : P2pHelper::announce, off ? 300 : 900));
            Looper.loop();
        } catch (Throwable e) { out("ERR " + e); System.exit(1); }
    }
    interface Done { void done(int why); }
    private static void step(Step s, int tries, Done d) {
        s.run(new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { d.done(-1); }
            @Override public void onFailure(int r) { if (tries > 0) h.postDelayed(() -> step(s, tries - 1, d), 900); else d.done(r); } });
    }
    /** Deja de anunciar la tele como pantalla. */
    private static void off() {
        WifiP2pWfdInfo w = new WifiP2pWfdInfo(); w.setEnabled(false);
        step(l -> m.setWfdInfo(ch, w, l), 2, r -> { out(r < 0 ? "OFF" : "ERR off " + r); System.exit(0); });
    }
    private static void announce() {
        WifiP2pWfdInfo w = new WifiP2pWfdInfo();
        w.setEnabled(true); w.setDeviceType(WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK); w.setSessionAvailable(true);
        w.setControlPort(7236); w.setMaxThroughput(50);
        try { Method n = WifiP2pManager.class.getMethod("setDeviceName", WifiP2pManager.Channel.class, String.class, WifiP2pManager.ActionListener.class);
            n.invoke(m, ch, NAME, null); } catch (Exception e) { out("LOG nombre " + e); }
        step(l -> m.setWfdInfo(ch, w, l), 4, r -> {
            if (r >= 0) { out("ERR wfd " + r); System.exit(1); }
            step(l -> m.createGroup(ch, l), 6, g -> {
                if (g >= 0) { out("ERR grupo " + g); System.exit(1); }
                poll();
            });
        });
    }
    private static String who, addr; private static int same;
    private static void poll() {
        m.requestGroupInfo(ch, g -> {
            String now = ""; if (g == null || g.getClientList().isEmpty()) { who = addr = null; same = 0; }
            if (g != null) {
                now = "READY " + g.getFrequency();
                for (WifiP2pDevice d : g.getClientList()) {
                    String ip = same > 5 && d.deviceAddress.equals(who) ? addr : ip(g.getInterface()); // ya estable: no se vuelve a preguntar
                    if (ip != null && ip.equals(addr) && d.deviceAddress.equals(who)) same++; else same = 0; addr = ip; who = d.deviceAddress; WifiP2pWfdInfo w = d.getWfdInfo();
                    if (ip != null) now = "CLIENT " + ip + " " + (w != null && w.getControlPort() > 0 ? w.getControlPort() : 7236) + " " + d.deviceName;
                    else now = "JOIN " + d.deviceName;
                }
            }
            if (!now.isEmpty() && !now.equals(last)) out(last = now);
            h.postDelayed(P2pHelper::poll, 700);
        });
    }
    private static String ip(String dev) {
        if (dev == null) return null; java.lang.Process p = null;
        try {
            p = new ProcessBuilder("ip", "-4", "neigh", "show", "dev", dev).start(); String r = null;
            try (BufferedReader b = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String s; (s = b.readLine()) != null; ) if (s.contains("lladdr") && !s.contains("FAILED")) r = s.split(" ")[0]; }
            return r;
        } catch (IOException e) { return null; } finally { if (p != null) p.destroy(); }
    }
}

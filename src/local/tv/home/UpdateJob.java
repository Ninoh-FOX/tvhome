package local.tv.home;

import android.app.job.*;
import android.content.*;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.net.*;

/**
 * Play Store solo actualiza con el aparato inactivo, y esta tele se apaga del todo: nunca llega a estarlo.
 * Dos veces al dia, con la tele encendida, se lanzan por adb local los trabajos que Play tiene esperando a eso.
 */
public class UpdateJob extends JobService {
    static final String ADB = "adb_wifi_enabled"; static final int PORT = 5555, ID = 1;
    static final String CMD = "for j in $(dumpsys jobscheduler com.android.vending | awk '/^  JOB #u0a/{split($2,a,\"/\");id=a[2];sub(\":\",\"\",id)}"
            + " /Required constraints:/&&/ IDLE/&&id!=\"\"{print id;id=\"\"}'); do cmd jobscheduler run -f -u 0 com.android.vending $j; done";
    /** Pide a cada app que vuelva a publicar sus sugerencias; YouTube lo hace con su propio trabajo. */
    static final String LISTS = "for p in $(cmd package query-receivers --brief -a android.media.tv.action.INITIALIZE_PROGRAMS"
            + " | grep / | cut -d/ -f1 | sort -u); do am broadcast -a android.media.tv.action.INITIALIZE_PROGRAMS -p $p >/dev/null; echo $p; done;" // el eco evita el limite de 15 s sin respuesta
            + " cmd jobscheduler run -f com.google.android.youtube.tv 1";
    /** Salvapantallas. Nunca con el modo espejo abierto, aunque se pidiera un momento antes. */
    static synchronized void dream(Context c) throws Exception { if (!MirrorActivity.open) shell(c, "service call dreams 1", false); }

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(ID) != null) return;
        js.schedule(new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class)).setPersisted(true)
                .setPeriodic(12 * 3600000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build());
    }

    private volatile Thread th;
    @Override public boolean onStartJob(final JobParameters p) {
        th = new Thread(() -> {
            boolean again = false;
            try {
                // recien encendida la tele, dejar que arranque tranquila
                long wait = 240000 - SystemClock.elapsedRealtime(); if (wait > 0) Thread.sleep(wait);
                Log.i(Model.TAG, "actualizaciones: " + shell(this, LISTS + "; " + CMD, false).replace('\n', ' '));
                getSharedPreferences("home", 0).edit().putLong("updates", System.currentTimeMillis()).apply();
            } catch (InterruptedException e) { return; }
            catch (Exception e) { Log.w(Model.TAG, "actualizaciones", e); again = true; }
            if (th == Thread.currentThread()) jobFinished(p, again); // si no, Android ya lo dio por parado
        }, "actualizar");
        th.start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters p) { Thread t = th; th = null; if (t != null) t.interrupt(); return true; }

    private static boolean open() {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress("127.0.0.1", PORT), 1000); return true; }
        catch (java.io.IOException e) { return false; }
    }
    /** Abre la depuracion solo lo que dura la orden y la deja como estaba. */
    static synchronized String shell(Context c, String cmd, boolean pair) throws Exception { return run(c, cmd, pair, new Socket(), null, null); }
    static final Object STREAM = new Object();
    /** Orden larga: entrega lineas hasta que se cierre el socket; pase lo que pase, despues ejecuta "after". De una en una. */
    static void stream(Context c, String cmd, Socket s, java.util.function.Consumer<String> lines, String after) throws Exception { synchronized (STREAM) { if (s.isClosed()) return;
        c.getSharedPreferences("home", 0).edit().putBoolean("cast", true).commit(); // por si la app muriera a medias
        run(c, cmd, false, s, lines, after); } }
    // La orden corta y la larga pueden coincidir: la depuracion se cierra al acabar la ultima, no la que la abrio
    private static final Object GATE = new Object(); private static int users; private static boolean opened;
    // La marca "adb" guarda en que arranque de la tele se abrio: si la app muere a medias, la siguiente orden la cierra. Con otro arranque ya no es nuestra
    private static int boot(Context c) { return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -2); }
    static boolean left(Context c) { synchronized (GATE) { return !opened && c.getSharedPreferences("home", 0).getInt("adb", -1) == boot(c); } }
    private static String run(Context c, String cmd, boolean pair, Socket sock, java.util.function.Consumer<String> lines, String after) throws Exception {
        ContentResolver cr = c.getContentResolver();
        synchronized (GATE) { users++; if (left(c)) opened = true; }
        try {
            if (!open()) {
                synchronized (GATE) { if (Settings.Global.getInt(cr, ADB, 0) == 0) { c.getSharedPreferences("home", 0).edit().putInt("adb", boot(c)).commit();
                    try { Settings.Global.putInt(cr, ADB, 1); opened = true; } catch (RuntimeException e) { c.getSharedPreferences("home", 0).edit().remove("adb").commit(); throw e; } } }
                long t = SystemClock.elapsedRealtime() + 30000;
                while (!open()) { if (SystemClock.elapsedRealtime() > t) throw new java.io.IOException("adb no abre"); Thread.sleep(500); }
            }
            AdbKey key = AdbKey.load(new File(c.getFilesDir(), "adbkey"));
            try { return AdbClient.shell(PORT, key, cmd, pair, sock, lines); }
            finally { if (after != null) { String r = AdbClient.shell(PORT, key, after, false); Log.i(Model.TAG, "despues: " + r); if (r.contains("@OFF")) c.getSharedPreferences("home", 0).edit().remove("cast").apply(); } }
        } finally { synchronized (GATE) { if (--users == 0 && opened) { opened = false; Settings.Global.putInt(cr, ADB, 0); c.getSharedPreferences("home", 0).edit().remove("adb").commit();
                for (int i = 0; i < 20 && open(); i++) SystemClock.sleep(100); /* que la siguiente orden no lo pille cerrandose */ } } }
    }
}

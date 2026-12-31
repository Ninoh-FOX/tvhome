package local.tv.home;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.database.ContentObserver;
import android.media.tv.*;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.*;
import android.widget.Toast;
import java.util.*;

public class HomeActivity extends Activity {
    Model model; Images images; HomeView view;
    private final Handler h = new Handler(Looper.getMainLooper());
    private HandlerThread bg; private Handler work;
    volatile boolean started; private volatile boolean asking; private boolean seen; int starts; // veces que se ha vuelto a Inicio
    private final Runnable reload = () -> { if (started) load(); };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // una sola copia: si ya hay una abierta y esto no viene del boton de inicio, se vuelve a ella
        HomeActivity o = only; boolean home = getIntent() != null && getIntent().hasCategory(Intent.CATEGORY_HOME);
        if (o != null && o != this && !o.isFinishing() && !o.isDestroyed()) {
            if (!home) { dup = true; go(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)); finishAndRemoveTask(); return; }
            o.finishAndRemoveTask();
        }
        only = this;
        model = new Model(this);
        images = new Images(getApplicationContext(), () -> view.imageArrived());
        state = Net.of(this);
        view = new HomeView(this);
        setContentView(view);
        view.requestFocus();
        bg = new HandlerThread("datos", android.os.Process.THREAD_PRIORITY_BACKGROUND); bg.start();
        work = new Handler(bg.getLooper());

        IntentFilter p = new IntentFilter();
        p.addAction(Intent.ACTION_PACKAGE_ADDED); p.addAction(Intent.ACTION_PACKAGE_REMOVED);
        p.addAction(Intent.ACTION_PACKAGE_CHANGED); p.addAction(Intent.ACTION_PACKAGE_REPLACED); p.addDataScheme("package");
        registerReceiver(rx, p);
        // Apps instaladas en el USB: aparecen al montarse y desaparecen al quitarlo
        IntentFilter x = new IntentFilter(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE);
        x.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE); x.addAction(Intent.ACTION_TIME_TICK);
        x.addAction(Intent.ACTION_TIME_CHANGED); x.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(rx, x);
        try { getContentResolver().registerContentObserver(Uri.parse("content://android.media.tv"), true, obs); }
        catch (Exception e) { Log.w(Model.TAG, "observer", e); }
        try { ((TvInputManager) getSystemService(TV_INPUT_SERVICE)).registerCallback(tvcb, h); } catch (Exception e) { Log.w(Model.TAG, "tif", e); }
        try { ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).registerDefaultNetworkCallback(net, h); }
        catch (Exception e) { Log.w(Model.TAG, "red", e); }
        try { UpdateJob.schedule(this); } catch (Exception e) { Log.w(Model.TAG, "job", e); }
        apps(); pair(getIntent());
    }
    /** Solo al instalar: am start ... --ez pair true pide en pantalla autorizar la clave adb propia. */
    private void pair(Intent i) {
        if (i == null || !i.getBooleanExtra("pair", false)) return; i.removeExtra("pair");
        new Thread(() -> { try { Log.i(Model.TAG, "pair: " + UpdateJob.shell(this, "id", true)); } catch (Exception e) { Log.w(Model.TAG, "pair", e); } }).start();
    }
    private final BroadcastReceiver rx = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) {
        String a = String.valueOf(i.getAction());
        if (a.startsWith("android.intent.action.TIME")) { view.zone(); if (started) view.invalidate(); } else soon(500);
    } };
    private final ContentObserver obs = new ContentObserver(h) { @Override public void onChange(boolean s) { if (started) soon(4000); } };
    private final TvInputManager.TvInputCallback tvcb = new TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String id, int s) { soon(500); }
        @Override public void onInputAdded(String id) { soon(500); }
        @Override public void onInputRemoved(String id) { soon(500); } };
    private final ConnectivityManager.NetworkCallback net = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { images.retry(); if (started) view.invalidate(); }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities k) { net(k); }
        @Override public void onLost(Network n) { net(null); } };
    Net state; private boolean told;
    /** Avisa, tambien dentro de una app, si la red se pierde mas de 4 s y cuando vuelve. */
    private void net(NetworkCapabilities k) {
        if (state.set(k) && started) view.invalidate();
        h.removeCallbacks(lost);
        if (!state.on) { if (!told) h.postDelayed(lost, 4000); }
        else if (told && state.internet) { told = false; say("Conexión recuperada"); }
    }
    private final Runnable lost = () -> { told = true; say("Se ha perdido la conexión Wi-Fi"); };

    /** Fuera de Inicio no hace falta: al volver siempre se recarga. */
    void soon(long ms) { if (!started) return; h.removeCallbacks(reload); h.postDelayed(reload, ms); }
    private void load() {
        work.post(() -> {
            try { final Model.Page[] p = model.load(); h.post(() -> { if (!isDestroyed()) view.setPages(p); });
                if (started) model.netflix.fetch(() -> soon(0));
                if (started && !asking && model.recs.due()) { asking = true; // en su hilo: puede tardar medio minuto y las recargas no deben esperarle
                    new Thread(() -> { try { model.recs.fetch(); } catch (Throwable t) { Log.e(Model.TAG, "anime", t); } finally { asking = false; } soon(0); }, "anime").start(); } }
            catch (Throwable t) { Log.e(Model.TAG, "load", t); }
        });
    }
    @Override protected void onStart() { super.onStart(); if (dup) return; MirrorActivity.cleanup(this); noTimeout(); started = true; starts++; images.resume(); if (seen) soon(300); else { seen = true; load(); } } // la primera, directa: un aviso no la puede aplazar
    @Override protected void onStop() {
        super.onStop(); if (dup) return; started = false; h.removeCallbacks(reload); images.pause(); view.dropBackdrop();
    }
    @Override protected void onDestroy() {
        super.onDestroy(); if (dup) return;
        if (only == this) only = null;
        unregisterReceiver(rx); getContentResolver().unregisterContentObserver(obs);
        try { ((TvInputManager) getSystemService(TV_INPUT_SERVICE)).unregisterCallback(tvcb); } catch (Exception e) { }
        try { ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(net); } catch (Exception e) { }
        h.removeCallbacks(reload); h.removeCallbacks(lost); images.close(); bg.quitSafely();
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); view.goHome(); apps(); pair(i); }
    /** Boton de aplicaciones del mando. */
    private static HomeActivity only; private boolean dup;
    static volatile long appsAt;
    private void apps() { if (appsAt != 0 && SystemClock.elapsedRealtime() - appsAt < 5000) view.goApps(); appsAt = 0; }
    @Override public void onBackPressed() { view.back(); }

    // ---- salvapantallas: solo con Inicio delante y sin tocar el mando. El de Android se deja sin plazo, porque saltaria tambien en las apps
    private static final long IDLE = 30 * 60000L;
    /** La tele devuelve a veces este plazo al de fabrica (2 h) y entonces Android lo lanzaria sobre las apps, el HDMI o AirPlay. */
    private void noTimeout() {
        if (Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 0) == Integer.MAX_VALUE) return;
        final Context c = getApplicationContext();
        new Thread(() -> { try { UpdateJob.shell(c, "settings put system screen_off_timeout " + Integer.MAX_VALUE, false); Log.i(Model.TAG, "salvapantallas: plazo de Android quitado"); }
            catch (Exception e) { Log.w(Model.TAG, "salvapantallas", e); } }).start();
    }
    private final Runnable idle = () -> new Thread(() -> { try { UpdateJob.dream(getApplicationContext()); }
        catch (Exception e) { Log.w(Model.TAG, "salvapantallas", e); } }).start();
    private void idle(boolean on) { h.removeCallbacks(idle); if (on) h.postDelayed(idle, IDLE); }
    @Override protected void onResume() { super.onResume(); if (!dup) idle(true); }
    @Override protected void onPause() { super.onPause(); idle(false); }
    @Override public void onUserInteraction() { super.onUserInteraction(); if (!dup) idle(true); }

    // ---- lanzar cosas
    boolean go(Intent i) {
        try { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); return true; }
        catch (Exception e) { Log.w(Model.TAG, "no abre " + i, e); return false; }
    }
    void say(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    void open(Model.App a) {
        if (a.input != null) { openInput(a.input); return; }
        if (!go(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setComponent(a.cn)
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))) say("No se puede abrir " + a.label);
    }
    void openInput(String id) {
        model.sp.edit().putString("input", id).apply();
        if (!go(new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(id)))) say("No se puede abrir la entrada");
    }
    /** Entra en el HDMI y cambia un instante de modo de imagen para que la tele vuelva a cargar todo el perfil. */
    void refreshInput(final String id) {
        openInput(id); final int n = starts;
        h.postDelayed(() -> { if (!started && n == starts) PanelActivity.reapply(getApplicationContext()); }, 4000); // si ya se ha vuelto a Inicio, no
    }
    /** El enlace lo escribe otra app: solo se permite que abra esa misma app. */
    void open(Model.Card k) {
        try {
            Intent i = Intent.parseUri(k.intent, Intent.URI_INTENT_SCHEME);
            i.setSelector(null); i.setClipData(null);
            i.setFlags(i.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
            if (i.getComponent() != null && !k.pkg.equals(i.getComponent().getPackageName())) i.setComponent(null);
            i.setPackage(k.pkg);
            if (go(i)) return;
        } catch (Exception e) { Log.w(Model.TAG, "enlace", e); }
        open(k.app);
    }
    void settings() { if (!go(new Intent(this, PanelActivity.class))) say("No se pueden abrir los ajustes"); }
    void accounts() { if (!go(new Intent(Settings.ACTION_SYNC_SETTINGS))) go(new Intent(Settings.ACTION_SETTINGS)); }
    void ambient() {
        new Thread(() -> { try { UpdateJob.dream(this); }
            catch (Exception e) { Log.w(Model.TAG, "salvapantallas", e); h.post(() -> say("El salvapantallas no está disponible")); } }).start();
    }
    /** Reinicio o apagado completo, no suspension. Al apagarse se corta la conexion: ese error no cuenta. */
    void power(boolean reboot) {
        say(reboot ? "Reiniciando…" : "Apagando…");
        new Thread(() -> { try { UpdateJob.shell(this, reboot ? "svc power reboot" : "svc power shutdown", false); }
            catch (Exception e) { Log.w(Model.TAG, "apagar", e); h.postDelayed(() -> say(reboot ? "No se ha podido reiniciar" : "No se ha podido apagar"), 8000); } }).start();
    }
    void info(Model.App a) { go(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.pkg, null))); }
    void uninstall(Model.App a) { go(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", a.pkg, null))); }
}

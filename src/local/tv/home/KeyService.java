package local.tv.home;

import android.accessibilityservice.AccessibilityService;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * El firmware manda el boton de ajustes al inicio de Google. Con el desactivado, lo atiende este servicio:
 * pulsacion corta, panel de accesos; larga, ajustes de imagen. Lo mismo pasa con los botones de perfil, TV en vivo
 * y aplicaciones. No recibe eventos ni contenido de pantalla.
 */
public class KeyService extends AccessibilityService {
    private final Handler h = new Handler(Looper.getMainLooper()); private boolean longDone;
    private final Runnable hold = () -> { longDone = true; picture(this); };

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
    @Override protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_ALL_APPS || k == KeyEvent.KEYCODE_GUIDE || k == KeyEvent.KEYCODE_PROFILE_SWITCH) {
            if (googleOn()) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) { Log.i(Model.TAG, "boton " + k); button(k); }
            return true;
        }
        // el mando de esta tele manda el codigo 498 (panel de Google TV), no KEYCODE_SETTINGS
        if ((k != KeyEvent.KEYCODE_SETTINGS && k != KeyEvent.KEYCODE_NOTIFICATION && e.getScanCode() != 498) || googleOn()) return false;
        if (e.getRepeatCount() == 0) Log.i(Model.TAG, "boton de ajustes " + k + "/" + e.getScanCode() + " " + e.getAction());

        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) { longDone = false; h.removeCallbacks(hold); h.postDelayed(hold, 600); }
        if (e.getAction() == KeyEvent.ACTION_UP) { h.removeCallbacks(hold); if (!longDone && !e.isCanceled()) start(this, new Intent(this, PanelActivity.class)); }
        return true;
    }
    @Override public void onDestroy() { h.removeCallbacks(hold); super.onDestroy(); }
    private void button(int k) {
        if (k == KeyEvent.KEYCODE_ALL_APPS) { // como el boton de inicio, para no abrir una segunda copia
            HomeActivity.appsAt = SystemClock.elapsedRealtime(); performGlobalAction(GLOBAL_ACTION_HOME);
        }
        else if (k == KeyEvent.KEYCODE_PROFILE_SWITCH) { if (!start(this, new Intent(Settings.ACTION_SYNC_SETTINGS))) start(this, new Intent(Settings.ACTION_SETTINGS)); }
        else { Intent i = getPackageManager().getLeanbackLaunchIntentForPackage("com.mediatek.wwtv.tvcenter"); if (i != null) start(this, i); }
    }
    private boolean googleOn() { // si se vuelve al inicio de Google, el boton es suyo
        try { return getPackageManager().getApplicationInfo("com.google.android.apps.tv.launcherx", 0).enabled; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }
    static void picture(Context c) {
        if (!start(c, new Intent(Settings.ACTION_DISPLAY_SETTINGS))) start(c, new Intent(Settings.ACTION_SETTINGS));
    }
    private static boolean start(Context c, Intent i) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | (i.getComponent() == null ? Intent.FLAG_ACTIVITY_CLEAR_TASK : 0))); return true; }
        catch (Exception e) { Log.w(Model.TAG, "ajustes", e); return false; }
    }
}

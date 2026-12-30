package local.tv.home;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.*;
import java.util.*;

/** Panel lateral de accesos rapidos, por encima de lo que haya en pantalla. */
public class PanelActivity extends Activity {
    static final class Item { int icon; String name, sub; Runnable run; Drawable d; }
    private final List<Item> items = new ArrayList<>(); private Net net; private Panel v;
    private final Handler h = new Handler(Looper.getMainLooper());
    private ConnectivityManager.NetworkCallback cb;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); net = Net.of(this);
        add(0, "Red y Wi-Fi", null, () -> go(Settings.ACTION_WIFI_SETTINGS));
        add(R.drawable.ic_picture, "Imagen", "Modo, brillo y color", () -> go(Settings.ACTION_DISPLAY_SETTINGS));
        add(R.drawable.ic_refresh, "Reaplicar imagen", "Si la consola se ve con otros tonos", () -> reapply(getApplicationContext()));
        add(R.drawable.ic_sound, "Sonido", null, () -> go(Settings.ACTION_SOUND_SETTINGS));
        add(R.drawable.ic_input, "Entradas", null, () -> go("com.android.tv.action.VIEW_INPUTS"));
        add(R.drawable.ic_mirror, "Modo espejo", "Ver el móvil en la tele", () -> startActivity(new Intent(this, MirrorActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        add(R.drawable.ic_apps, "Aplicaciones", null, () -> go(Settings.ACTION_APPLICATION_SETTINGS));
        add(R.drawable.ic_ambient, "Salvapantallas", null, () -> { final Context c = getApplicationContext();
            new Thread(() -> { try { UpdateJob.shell(c, UpdateJob.DREAM, false); } catch (Exception e) { Log.w(Model.TAG, "salvapantallas", e); } }).start(); });
        add(R.drawable.ic_settings, "Todos los ajustes", null, () -> go(Settings.ACTION_SETTINGS));
        setContentView(v = new Panel(this)); v.requestFocus();
    }
    private void add(int icon, String n, String s, Runnable r) {
        Item i = new Item(); i.icon = icon; i.name = n; i.sub = s; i.run = r; if (icon != 0) i.d = getDrawable(icon).mutate(); items.add(i);
    }
    private void go(String action) {
        Intent i = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        List<android.content.pm.ResolveInfo> l = getPackageManager().queryIntentActivities(i, 0);
        // hay acciones con dos pantallas: se elige la primera para que no pregunte
        if (!l.isEmpty()) i.setClassName(l.get(0).activityInfo.packageName, l.get(0).activityInfo.name);
        // y que no reaparezca la ultima pantalla de ajustes que quedo abierta
        if (!l.isEmpty() && l.get(0).activityInfo.packageName.equals("com.android.tv.settings")) i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try { startActivity(i); }
        catch (Exception e) { Log.w(Model.TAG, "panel " + action, e); }
    }
    /** Cambia un instante de modo de imagen en la entrada actual para que la tele recargue el perfil. */
    private static boolean applying; // dos seguidas tomarian por bueno el modo provisional
    static void reapply(Context c) {
        if (applying) return;
        final ContentResolver cr = c.getContentResolver(); final String K = "picture_mode";
        final int was = Settings.Global.getInt(cr, K, -1); if (was < 0) return;
        try { Settings.Global.putInt(cr, K, was == 1 ? 2 : 1); } catch (SecurityException e) { return; }
        applying = true;
        new Handler(Looper.getMainLooper()).postDelayed(() -> { applying = false; Settings.Global.putInt(cr, K, was); }, 1200);
    }
    @Override protected void onStart() {
        super.onStart();
        cb = new ConnectivityManager.NetworkCallback() {
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities k) { if (net.set(k)) v.invalidate(); }
            @Override public void onLost(Network n) { if (net.set(null)) v.invalidate(); } };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(cb, h);
    }
    @Override protected void onStop() { super.onStop(); getSystemService(ConnectivityManager.class).unregisterNetworkCallback(cb); finish(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); finish(); } // otra pulsacion lo cierra
    @Override public void finish() { super.finish(); overridePendingTransition(0, 0); }

    final class Panel extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG); private final RectF r = new RectF();
        private final Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private int ix; private long t0, at; private String hour, day;
        Panel(Context c) { super(c); setFocusable(true); setFocusableInTouchMode(true); setDefaultFocusHighlightEnabled(false); }
        @Override public boolean onKeyDown(int k, KeyEvent e) {
            int was = ix;
            if (k == KeyEvent.KEYCODE_DPAD_UP) ix = Math.max(0, ix - 1);
            else if (k == KeyEvent.KEYCODE_DPAD_DOWN) ix = Math.min(items.size() - 1, ix + 1);
            else if (k == KeyEvent.KEYCODE_DPAD_LEFT) { finish(); return true; }
            else if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) { if (e.getRepeatCount() == 0) { Sounds.ok(this); Runnable q = items.get(ix).run; finish(); q.run(); } return true; }
            else return super.onKeyDown(k, e);
            if (ix != was) Sounds.move(this, k);
            invalidate(); return true;
        }
        private void text(Canvas c, String s, float x, float y, float size, int col, boolean m) {
            p.setShader(null); p.setTypeface(m ? med : Typeface.DEFAULT); p.setTextSize(size); p.setColor(col); c.drawText(s, x, y, p);
        }
        @Override protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis(); if (t0 == 0) t0 = now;
            float f = Math.min(1, (now - t0) / 160f), e = 1 - (1 - f) * (1 - f);
            float s = getWidth() / 1280f; c.scale(s, s);
            p.setShader(null); p.setColor((int) (0x80 * e) << 24); c.drawRect(0, 0, 1280, 720, p);
            c.translate((1 - e) * 420, 0);
            p.setColor(0xFF1E2023); r.set(850, 20, 1260, 700); c.drawRoundRect(r, 28, 28, p);
            long min = System.currentTimeMillis() / 60000;
            if (min != at) { at = min; Date d = new Date(); hour = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(d); day = new java.text.SimpleDateFormat("EEEE, d 'de' MMMM", new Locale("es")).format(d); }
            text(c, hour, 882, 78, 34, 0xFFE8EAED, true);
            text(c, day, 984, 75, 17, 0xFF9AA0A6, false);
            for (int i = 0; i < items.size(); i++) {
                Item q = items.get(i); float y = 102 + i * 65; boolean o = i == ix; String sub = i == 0 ? net.toString() : q.sub;
                if (o) { p.setColor(0xFFF1F3F4); r.set(866, y, 1244, y + 60); c.drawRoundRect(r, 30, 30, p); }
                int col = o ? 0xFF202124 : 0xFFE8EAED;
                if (i == 0) net.draw(c, p, r, 904, y + 40, col);
                else { q.d.setTint(col); q.d.setBounds(891, (int) y + 17, 917, (int) y + 43); q.d.draw(c); }
                text(c, q.name, 942, sub == null ? y + 37 : y + 27, 19, col, true);
                if (sub != null) text(c, sub, 942, y + 48, 14.5f, o ? 0xFF5F6368 : 0xFF9AA0A6, false);
            }
            if (f < 1) postInvalidateOnAnimation();
        }
    }
}

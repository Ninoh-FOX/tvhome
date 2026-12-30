package local.tv.home;

import android.content.Context;
import android.graphics.*;
import android.net.*;

/** Estado de la red: no usa el nombre del Wi-Fi, que obligaria a pedir permiso de ubicacion. */
final class Net {
    boolean on, internet, wifi; int level; // level 0..3
    static Net of(Context c) {
        ConnectivityManager m = c.getSystemService(ConnectivityManager.class);
        Net n = new Net(); Network w = m.getActiveNetwork();
        n.set(w == null ? null : m.getNetworkCapabilities(w)); return n;
    }
    /** Devuelve true si cambia algo visible. */
    boolean set(NetworkCapabilities k) {
        boolean o = on, i = internet, w = wifi; int l = level;
        on = k != null; internet = on && k.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        wifi = !on || k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        int s = on ? k.getSignalStrength() : -127;
        level = !on ? 0 : !wifi || s == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED || s >= -62 ? 3 : s >= -74 ? 2 : 1;
        return o != on || i != internet || w != wifi || l != level;
    }
    @Override public String toString() {
        return !on ? "Sin conexión" : !internet ? "Conectado, sin internet" : !wifi ? "Conectado por cable"
                : "Conectado · señal " + (level == 3 ? "buena" : level == 2 ? "media" : "débil");
    }
    /** Abanico de Wi-Fi de unos 26 px; (x, y) es la punta de abajo. */
    void draw(Canvas c, Paint p, RectF r, float x, float y, int col) {
        int warn = 0xFFFDD663; p.setShader(null);
        for (int i = 1; i <= 3; i++) {
            float q = i * 6.2f; p.setColor(on && i <= level ? (internet ? col : warn) : (col & 0xFFFFFF) | 0x50000000);
            r.set(x - q, y - q, x + q, y + q);
            if (i == 1) c.drawArc(r, -135, 90, true, p);
            else { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3.4f); c.drawArc(r, -135, 90, false, p); p.setStyle(Paint.Style.FILL); }
        }
        if (!on) { p.setColor(warn); p.setStrokeWidth(3); c.drawLine(x - 11, y - 19, x + 11, y + 2, p); }
        else if (!internet) { p.setColor(warn); c.drawRect(x + 12, y - 12, x + 15, y - 4, p); c.drawRect(x + 12, y - 2, x + 15, y + 1, p); }
        p.setAlpha(255); // el pincel es compartido
    }
}

package local.tv.home;

import android.content.*;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

/**
 * Netflix publica sus fichas sin decir si son serie o pelicula. Su pagina publica si lo dice: se mira una vez por
 * titulo y se guarda. Solo se envia a Netflix el numero de una ficha que ella misma ha publicado.
 */
final class Netflix {
    private static final Pattern ID = Pattern.compile("netflix\\.com/title/(\\d+)"), TYPE = Pattern.compile("\"@type\":\"(Movie|TVSeries)\"");
    private final SharedPreferences sp; private final Set<String> todo = new LinkedHashSet<>(); private volatile boolean busy;
    Netflix(Context c) { sp = c.getSharedPreferences("netflix", 0); }

    /** 's' serie, 'm' pelicula, 0 si aun no se sabe. */
    synchronized char type(String intent) {
        Matcher m = ID.matcher(intent); if (!m.find()) return 0;
        String v = sp.getString(m.group(1), ""); if (v.equals("s") || v.equals("m")) return v.charAt(0);
        long t = 0; try { t = Long.parseLong(v); } catch (NumberFormatException e) { }
        if (!busy && Math.abs(System.currentTimeMillis() - t) > Model.DAY) todo.add(m.group(1));
        return 0;
    }
    /** Consulta lo pendiente, de uno en uno, y avisa si ha averiguado algo. */
    void fetch(Runnable done) {
        final List<String> l; synchronized (this) { if (busy || todo.isEmpty()) return; busy = true; l = new ArrayList<>(todo); todo.clear(); }
        new Thread(() -> {
            int n = 0;
            for (String id : l) try { char t = look(id); if (t != 0) n++; sp.edit().putString(id, t != 0 ? String.valueOf(t) : "" + System.currentTimeMillis()).apply(); }
                catch (IOException e) { Log.w(Model.TAG, "netflix", e); break; }
            busy = false; Log.i(Model.TAG, "netflix: " + n + " de " + l.size()); if (n > 0) done.run();
        }, "netflix").start();
    }
    private static char look(String id) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL("https://www.netflix.com/title/" + id).openConnection();
        h.setConnectTimeout(10000); h.setReadTimeout(15000); h.setRequestProperty("User-Agent", "Mozilla/5.0");
        try {
            if (h.getResponseCode() != 200) return 0;
            byte[] b = new byte[16384]; String tail = ""; int total = 0;
            try (InputStream in = h.getInputStream()) { // se corta en cuanto aparece
                for (int n; (n = in.read(b)) > 0 && total < 3 << 20; total += n) {
                    String s = tail + new String(b, 0, n, "ISO-8859-1"); Matcher m = TYPE.matcher(s);
                    if (m.find()) return m.group(1).equals("Movie") ? 'm' : 's';
                    tail = s.substring(Math.max(0, s.length() - 30));
                }
            }
            return 0;
        } finally { h.disconnect(); }
    }
}

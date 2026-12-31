package local.tv.home;

import android.content.*;
import android.util.Log;
import java.util.*;
import local.tv.home.Model.*;
import org.json.*;

/**
 * Recuerda por que episodio va cada serie, para avisar cuando sale el siguiente: las apps la dan por terminada
 * hasta entonces y, al publicarlo, a veces conservan la fecha y la posicion del episodio anterior.
 * i enlace, s temporada, e episodio, w ultimo visionado, p posicion, x posicion heredada del episodio anterior,
 * d desde cuando no queda nada pendiente, n cuando se detecto el nuevo (1: lo dice la app, sin fecha), q/r lo mismo para los canales.
 */
final class Episodes {
    static final int NEXT = 1, NEW = 2, PLANNED = 3; // watch_next_type de Android
    private static final long PAUSE = 12 * 3600000L; private static final int MAX = 200;
    private final SharedPreferences sp; private JSONObject all; private String was; private final Set<String> now = new HashSet<>();
    Episodes(SharedPreferences s) { sp = s; }

    void begin() { was = sp.getString("all", "{}"); now.clear(); try { all = new JSONObject(was); } catch (JSONException e) { all = new JSONObject(); } }
    private static String id(Card k) { return k.pkg + "|" + k.titleId(); }

    /** Mayor que cero si la ficha es de un episodio posterior al guardado. */
    private static int compare(JSONObject o, Card k) {
        int s = o.optInt("s"), e = o.optInt("e");
        if (e > 0 && k.number > 0) return s > 0 && k.season > 0 && s != k.season ? k.season - s : k.number - e;
        return k.intent.equals(o.optString("i")) ? 0 : k.when >= o.optLong("w") ? 1 : -1;
    }
    private static boolean following(JSONObject o, Card k) {
        int s = o.optInt("s"), e = o.optInt("e"); if (e <= 0 || k.number <= 0) return false;
        return s > 0 && k.season > 0 && s != k.season ? k.season == s + 1 && k.number == 1 : k.number == e + 1;
    }

    /** Una ficha de "Seguir viendo": corrige su progreso y marca si es un episodio nuevo. */
    void see(Card k, int type, long pos, long t) {
        if (type == PLANNED && pos <= 0) k.planned = true; // guardado para otro dia: no dice que guste
        boolean later = k.number > 1 || k.season > 1;
        if (pos <= 0 && type != PLANNED && (type == NEXT || type == NEW || k.series && later)) k.progress = -1; // pendiente, no abandonado
        if (!k.series || type == PLANNED) return;
        try {
            JSONObject o = all.optJSONObject(id(k)); now.add(id(k));
            if (o == null) { all.put(id(k), o = new JSONObject()); o.put("n", type == NEW && k.progress <= .95f ? 1 : 0); }
            else {
                int c = compare(o, k); long w = o.optLong("w"), d = o.optLong("d");
                if (c < 0 && k.when <= w) return; // un episodio anterior que la app aun no ha retirado
                if (c > 0) {
                    boolean old = pos > 0 && pos == o.optLong("p"), fresh = (pos <= 0 || old)
                            && (type == NEW || k.when <= w && t - w > PAUSE || d > 0 && t - d > PAUSE && following(o, k));
                    o.put("x", old ? pos : 0).put("n", fresh ? t : 0).put("d", 0);
                } else if (c < 0 || pos > 0 && pos != o.optLong("x")) o.put("x", 0).put("n", 0); // ya lo esta viendo
            }
            if (pos > 0 && pos == o.optLong("x")) k.progress = -1;
            o.put("i", k.intent).put("s", k.season).put("e", k.number).put("p", pos).put("w", Math.max(k.when, o.optLong("w")));
            if (k.progress <= .95f) o.put("d", 0); else if (o.optLong("d") == 0) o.put("d", t);
            k.since = o.optLong("n"); k.fresh = k.since > 0;
        } catch (JSONException e) { Log.w(Model.TAG, "episodios", e); }
    }

    /** Series al dia cuyo siguiente episodio solo aparece, de momento, en los canales de su app. */
    List<Card> fromChannels(Collection<Row> rows, long t) {
        List<Card> l = new ArrayList<>(); Set<String> had = new HashSet<>();
        try {
            for (Iterator<String> i = all.keys(); i.hasNext(); ) { // lo que ya no esta en "Seguir viendo" se da por visto
                String id = i.next(); JSONObject o = all.optJSONObject(id); if (o != null && !now.contains(id) && o.optLong("d") == 0) o.put("d", t); }
            for (Row r : rows) for (Card k : r.cards) {
                if (!k.series || k.number <= 0) continue;
                JSONObject o = all.optJSONObject(id(k)); if (o == null || o.optLong("d") == 0 || !following(o, k) || !had.add(id(k))) continue;
                if (o.optInt("q") != k.number) o.put("q", k.number).put("r", t);
                Card n = k.copy(); n.resume = n.fresh = true; n.when = n.since = o.optLong("r"); l.add(n);
            }
        } catch (JSONException e) { Log.w(Model.TAG, "episodios", e); }
        return l;
    }

    void end() {
        if (all.length() > MAX) {
            List<String> l = new ArrayList<>(); for (Iterator<String> i = all.keys(); i.hasNext(); ) l.add(i.next());
            l.sort((a, b) -> Long.compare(all.optJSONObject(b).optLong("w"), all.optJSONObject(a).optLong("w")));
            for (String s : l.subList(MAX, l.size())) all.remove(s);
        }
        String s = all.toString(); if (!s.equals(was)) sp.edit().putString("all", s).apply();
        all = null; was = null; now.clear();
    }
}

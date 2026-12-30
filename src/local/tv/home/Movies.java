package local.tv.home;

import android.content.*;
import android.util.Log;
import java.util.*;
import local.tv.home.Model.*;
import org.json.*;

/** "Porque has visto..." de peliculas: compara tema y sinopsis con lo que publican las apps. Todo dentro de la tele. */
final class Movies {
    private static final String[] THEMES = { // raices sin acentos, en espanol y en ingles
        "terror|horror|aterra|escalofri|sobrenatural|supernatural|fantasma|ghost|demoni|demon|exorcis|poseid|posesion|possess|maldi|curse|embruj|haunt|espirit|bruja|witch|zombi|vampir|siniestr|pesadilla|nightmare|macabr|secta|asesino en serie|serial killer|slasher|sangrient|criatura|monstruo|monster",
        "ciencia ficcion|sci-fi|science fiction|espacial|galaxi|alien|extraterrestre|robot|futur|androide|planeta|apocalip|distop",
        "comedia|comedy|divertid|hilarante|risas|humor|gracios|alocad",
        "romance|romantic|amor|enamor|love|boda|wedding",
        "crimen|crime|policia|police|detective|inspector|investiga|asesinat|murder|mafia|narco|atraco|robo |ladron|heist",
        "accion|action|explosi|mercenari|agente|espia|spy|venganza|revenge|combate|persecucion|secuestr|kidnap",
        "guerra|war |soldado|soldier|militar|batalla|battle|nazi",
        "animacion|animated|dibujos|infantil|familiar|family|magic|aventura|adventure|princes",
        "documental|documentary|historia real|true story|true events|hechos reales|biograf"};
    private final SharedPreferences sp;
    Movies(Context c) { sp = c.getSharedPreferences("movies", 0); }

    private static final String[][] WORDS = new String[THEMES.length][]; static { for (int i = 0; i < WORDS.length; i++) WORDS[i] = THEMES[i].split("\\|"); }
    static String text(Card k) { return k.title + " " + (k.desc == null ? "" : k.desc) + " " + (k.meta == null ? "" : k.meta); }
    static String flat(String s) {
        return Model.MARKS.matcher(java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD)).replaceAll("") + " ";
    }
    private static float[] themes(String text) {
        String s = flat(text); float[] v = new float[THEMES.length];
        for (int i = 0; i < v.length; i++) for (String w : WORDS[i]) if (s.contains(w)) v[i]++;
        return v;
    }
    private static float cos(float[] a, float[] b) {
        float d = 0, x = 0, y = 0; for (int i = 0; i < a.length; i++) { d += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i]; }
        return x == 0 || y == 0 ? 0 : d / (float) Math.sqrt(x * y);
    }

    /** Recuerda las 30 ultimas peliculas empezadas, aunque la app las quite luego de Seguir viendo. */
    private List<JSONObject> history(List<Card> seen, Map<String, String> texts) {
        Map<String, JSONObject> m = new LinkedHashMap<>(); String was = sp.getString("hist", "[]");
        try {
            JSONArray a = new JSONArray(was); for (int i = 0; i < a.length(); i++) m.put(flat(a.getJSONObject(i).getString("t")), a.getJSONObject(i));
            for (Card k : seen) {
                if (!k.movie || k.when <= 0) continue;
                String x = text(k), pub = texts.get(flat(k.title));
                if (pub != null && pub.length() > x.length()) x = pub; // muchas apps no ponen sinopsis en Seguir viendo
                JSONObject o = m.get(flat(k.title));
                if (o != null && o.getString("x").length() > x.length()) x = o.getString("x");
                m.put(flat(k.title), new JSONObject().put("t", k.title).put("x", x).put("w", o == null ? k.when : Math.max(k.when, o.optLong("w"))));
            }
        } catch (JSONException e) { Log.w(Model.TAG, "peliculas", e); }
        List<JSONObject> l = new ArrayList<>(m.values()); Collections.sort(l, (a, b) -> Long.compare(b.optLong("w"), a.optLong("w")));
        if (l.size() > 30) l = new ArrayList<>(l.subList(0, 30));
        String now = new JSONArray(l).toString(); if (!now.equals(was)) sp.edit().putString("hist", now).apply();
        return l;
    }

    /** Hasta tres filas; sin parecido suficiente no se inventa ninguna. */
    List<Row> rows(List<Card> seen, List<Row> src, Map<String, String> texts) {
        LinkedHashMap<String, Card> pool = new LinkedHashMap<>();
        for (Row r : src) for (Card k : r.cards) if (k.movie && !k.pkg.equals(Recs.CR) && !k.pkg.startsWith("com.google.android.youtube")) {
            String f = flat(k.title); if (pool.containsKey(f)) continue; pool.put(f, k); texts.put(f, text(k)); }
        List<JSONObject> h = history(seen, texts); for (JSONObject o : h) pool.remove(flat(o.optString("t")));
        Map<String, Integer> df = new HashMap<>(); for (Card k : pool.values()) for (String w : k.words) df.merge(w, 1, Integer::sum);
        Map<String, float[]> vec = new HashMap<>(); for (String f : pool.keySet()) vec.put(f, themes(texts.get(f)));
        List<Row> out = new ArrayList<>(); Set<Card> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int s = 0; s < h.size() && s < 12 && out.size() < 3; s++) {
            String t = h.get(s).optString("t"), x = h.get(s).optString("x"); float[] th = themes(x); Set<String> ws = Model.words(x);
            final Map<Card, Float> pts = new IdentityHashMap<>(); List<Card> l = new ArrayList<>();
            for (Map.Entry<String, Card> e : pool.entrySet()) {
                Card k = e.getValue(); if (used.contains(k)) continue;
                float c = cos(th, vec.get(e.getKey())); if (c < .5f) continue;
                for (String w : ws) if (k.words.contains(w)) c += .3f / df.get(w);
                pts.put(k, c); l.add(k);
            }
            if (l.size() < 4) continue;
            Collections.sort(l, (a, b) -> Float.compare(pts.get(b), pts.get(a)));
            Row r = new Row(); r.title = "Porque has visto " + t;
            for (Card k : l) if (r.cards.size() < 12) { used.add(k); Card n = k.copy(); n.why = r.title; r.cards.add(n); }
            out.add(r);
        }
        return out;
    }
}

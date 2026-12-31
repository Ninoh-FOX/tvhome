package local.tv.home;

import android.content.*;
import android.util.Log;
import java.util.*;
import local.tv.home.Model.*;
import org.json.*;

/** "Porque has visto..." de películas y series: compara tema y sinopsis con lo que publican las apps. Todo dentro de la tele. */
final class Movies {
    private static final String[] THEMES = { // raices sin acentos, en espanol y en ingles
        "terror|horror|aterra|escalofri|sobrenatural|supernatural|fantasma|ghost|demoni|demon|exorcis|poseid|posesion|possess|maldi|curse|embruj|haunt|espirit|bruja|witch|zombi|vampir|siniestr|pesadilla|nightmare|macabr|secta|asesino en serie|serial killer|slasher|sangrient|criatura|monstruo|monster",
        "ciencia ficcion|sci-fi|sci_fi|science fiction|espacial|galaxi|alien|extraterrestre|robot|futur|androide|planeta|apocalip|distop",
        "comedia|comedy|divertid|hilarante|risas|humor|gracios|alocad",
        "romance|romantic|amor|enamor|love|boda|wedding",
        "crimen|crime|policia|police|detective|inspector|investiga|asesinat|murder|mafia|narco|atraco|robo |ladron|heist",
        "accion|action|explosi|mercenari|agente|espia|spy|venganza|revenge|combate|persecucion|secuestr|kidnap",
        "guerra|war |soldado|soldier|militar|batalla|battle|nazi",
        "animacion|animated|animation|anime|dibujos",
        "infantil|familiar|family|children|kids",
        "fantasia|fantasy|magia|magic|hechiz|dragon|dungeon|isekai|reencarna|princes|elfo",
        "aventura|adventure|expedicion|tesoro|pirata",
        "suspense|thriller|misterio|mystery|enigma|desapari|secreto",
        "deport|sports|futbol|baloncesto|torneo|voleibol",
        "instituto|escolar|estudiante|school|adolescen|universidad|juvenil",
        "documental|documentary|historia real|true story|true events|hechos reales|biograf"};
    private final SharedPreferences sp;
    Movies(Context c) { sp = c.getSharedPreferences("movies", 0); }

    private static final String[][] WORDS = new String[THEMES.length][]; static { for (int i = 0; i < WORDS.length; i++) WORDS[i] = THEMES[i].split("\\|"); }
    static String text(Card k) { return k.title + " " + (k.desc == null ? "" : k.desc.substring(0, Math.min(600, k.desc.length()))) + " " + (k.genre == null ? "" : k.genre) + " " + (k.meta == null ? "" : k.meta); }
    static String flat(String s) {
        return Model.MARKS.matcher(java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD)).replaceAll("") + " ";
    }
    private static float[] themes(String s) {
        float[] v = new float[THEMES.length];
        for (int i = 0; i < v.length; i++) for (String w : WORDS[i]) if (s.contains(w)) v[i]++;
        return v;
    }
    private static float cos(float[] a, float[] b) {
        float d = 0, x = 0, y = 0; for (int i = 0; i < a.length; i++) { d += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i]; }
        return x == 0 || y == 0 ? 0 : d / (float) Math.sqrt(x * y);
    }

    /** Recuerda hasta 30 títulos de cada tipo, aunque la app los quite luego de Seguir viendo. */
    private List<JSONObject> history(List<Card> seen, Map<String, String> texts, boolean series) {
        Map<String, JSONObject> m = new LinkedHashMap<>(); String key = series ? "series" : "hist"; String was = sp.getString(key, "[]");
        try {
            JSONArray a = new JSONArray(was); for (int i = 0; i < a.length(); i++) m.put(flat(a.getJSONObject(i).getString("t")), a.getJSONObject(i));
            for (Card k : seen) {
                if (!(series ? k.series : k.movie) || k.when <= 0 || k.planned || (k.progress >= 0 && k.progress < .1f)) continue;
                String x = text(k), pub = texts.get(flat(k.title));
                if (pub != null && pub.length() > x.length()) x = pub; // muchas apps no ponen sinopsis en Seguir viendo
                JSONObject o = m.get(flat(k.title));
                if (o != null && o.getString("x").length() > x.length()) x = o.getString("x");
                if (o != null && k.when < o.optLong("w")) continue;
                m.put(flat(k.title), new JSONObject().put("progress", k.number > 1 || k.season > 1 ? 1 : k.progress).put("t", k.title).put("x", x).put("w", o == null ? k.when : Math.max(k.when, o.optLong("w"))));
            }
        } catch (JSONException e) { Log.w(Model.TAG, "peliculas", e); }
        List<JSONObject> l = new ArrayList<>(m.values()); Collections.sort(l, (a, b) -> Long.compare(b.optLong("w"), a.optLong("w")));
        if (l.size() > 30) l = new ArrayList<>(l.subList(0, 30));
        String now = new JSONArray(l).toString(); if (!now.equals(was)) sp.edit().putString(key, now).apply();
        return l;
    }

    List<Row> rows(List<Card> seen, List<Row> src, Map<String, String> texts, boolean series) {
        return similar(history(seen, texts, series), src, series, System.currentTimeMillis());
    }

    /** Cada título visto aporta al perfil de su tipo. La fila individual exige una coincidencia más fuerte. */
    static List<Row> similar(List<JSONObject> h, List<Row> src, boolean series, long now) {
        List<Row> out = new ArrayList<>();
        if (h.isEmpty()) return out;
        Set<String> watched = new HashSet<>(), used = new HashSet<>();
        for (JSONObject o : h) watched.add(Model.titleKey(o.optString("t")));
        // Solo mientras se calcula la fila. Las fichas de la interfaz no retienen palabras ni vectores.
        int count = Math.min(8, h.size());
        List<Set<String>> terms = new ArrayList<>();
        Set<String> vocabulary = new HashSet<>();
        float[][] profiles = new float[count][];
        double[] weights = new double[count];
        double weight = 0;
        for (int i = 0; i < count; i++) {
            JSONObject seed = h.get(i);
            String x = flat(seed.optString("x"));
            profiles[i] = themes(x);
            terms.add(Model.words(x, null));
            vocabulary.addAll(terms.get(i));
            double age = Math.max(0, now - seed.optLong("w")) / (double) Model.DAY;
            double progress = seed.optDouble("progress", -1);
            weights[i] = Math.pow(.5, age / 45) * (progress < 0 ? .7 : .2 + .8 * Math.min(1, progress * 1.5));
            weight += weights[i];
        }
        Map<String, Integer> df = new HashMap<>();
        List<Candidate> pool = new ArrayList<>();
        for (Row r : src) if (!r.fixed) for (Card k : r.cards) {
            if (!(series ? k.series : k.movie) || k.pkg.startsWith("com.google.android.youtube")) continue;
            if (watched.contains(k.titleId())) { k.watched = true; continue; }
            Candidate c = new Candidate(k, vocabulary);
            pool.add(c);
            for (String word : c.matches) df.merge(word, 1, Integer::sum);
        }
        List<Candidate> matches = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            matches.clear();
            for (Candidate c : pool) {
                float words = 0;
                for (String w : c.matches) if (terms.get(i).contains(w)) words += .45f / (float) Math.sqrt(df.get(w));
                c.score = cos(profiles[i], c.vector) + Math.min(1f, words);
                c.card.score += (c.card.movie && c.card.series ? 1 : 2) * weights[i] * c.score / Math.max(1, weight);
                if (out.size() < 3 && weights[i] >= .12 && c.score >= .65f) matches.add(c);
            }
            if (matches.size() < 4) continue;
            matches.sort((a, b) -> Float.compare(b.score, a.score));
            Row r = new Row(); r.title = "Porque has visto " + h.get(i).optString("t");
            Set<String> added = new HashSet<>();
            for (Candidate c : matches) {
                String id = c.card.titleId();
                if (used.contains(id) || !added.add(id)) continue;
                Card n = c.card.copy(); n.why = r.title; n.score = c.score * (float) weights[i];
                r.cards.add(n);
                if (r.cards.size() == 12) break;
            }
            if (r.cards.size() >= 4) { used.addAll(added); out.add(r); }
        }
        return out;
    }

    private static final class Candidate {
        final Card card;
        final float[] vector;
        final String[] matches;
        float score;

        Candidate(Card card, Set<String> vocabulary) {
            this.card = card;
            String x = flat(text(card));
            vector = themes(x);
            matches = Model.words(x, vocabulary).toArray(new String[0]);
        }
    }
}

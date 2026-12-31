package local.tv.home;

import android.content.*;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import local.tv.home.Model.*;
import org.json.*;

/**
 * Recomendaciones de anime segun lo que se ve en Crunchyroll, que en la tele solo publica "Mas popular".
 * Las estadisticas (episodios, minutos, fechas) se quedan en la tele. A AniList solo van los titulos.
 * La tabla res/raw/crunchyroll.tsv (AniList, enlace antiguo, id de serie) sale de Wikidata.
 */
final class Recs {
    static final String CR = "com.crunchyroll.crunchyroid";
    static final String TOP_ROW = "Recomendado para ti";
    private static final long HOUR = 3600000L; private static final int TOP = 12;
    private final Context c; private final SharedPreferences sp; private final File file;
    private Map<String, String> byId, bySlug;
    Recs(Context c) { this.c = c; sp = c.getSharedPreferences("anime", 0); file = new File(c.getFilesDir(), "recs.json"); }

    // ---- estadisticas
    private JSONObject hist() { try { return new JSONObject(sp.getString("hist", "{}")); } catch (JSONException e) { return new JSONObject(); } }

    /** Se llama con cada lectura de la tele: suma el episodio nuevo o los minutos avanzados. */
    void learn(String title, String intent, int season, int episode, long pos, long dur, long when) {
        try {
            JSONObject h = hist(), t = h.optJSONObject(title);
            if (t == null) { // primera vez: el numero de episodio dice cuanto se lleva visto
                h.put(title, t = new JSONObject());
                t.put("eps", Math.max(1, Math.min(60, Math.max(0, season - 1) * 12 + episode))).put("min", pos / 60000);
            } else if (when <= t.optLong("last")) return;
            else if (!intent.equals(t.optString("ep"))) { t.put("eps", t.optInt("eps") + 1); t.put("min", t.optLong("min") + pos / 60000); }
            else t.put("min", t.optLong("min") + Math.max(0, pos - t.optLong("pos")) / 60000);
            t.put("ep", intent).put("pos", pos).put("dur", dur).put("last", when);
            sp.edit().putString("hist", h.toString()).apply();
        } catch (JSONException e) { Log.w(Model.TAG, "historial", e); }
    }
    /** Titulos de mas a menos peso: cuanto se ha visto y hace cuanto; lo abandonado al empezar casi no cuenta. */
    private LinkedHashMap<String, Double> weights() {
        final JSONObject h = hist(); final Map<String, Double> w = new HashMap<>(); long now = System.currentTimeMillis();
        for (Iterator<String> i = h.keys(); i.hasNext(); ) {
            String k = i.next(); JSONObject t = h.optJSONObject(k); if (t == null) continue;
            double days = Math.max(0, now - t.optLong("last")) / (double) Model.DAY, seen = t.optLong("dur") > 0 ? t.optLong("pos") / (double) t.optLong("dur") : 1;
            double v = Math.log(1 + t.optInt("eps") + t.optLong("min") / 24.0) * (.35 + .65 * Math.pow(.5, days / 45));
            if (t.optInt("eps") <= 1 && seen < .35 && days > 7) v *= .2;
            w.put(k, v);
        }
        List<String> l = new ArrayList<>(w.keySet()); Collections.sort(l, (a, b) -> Double.compare(w.get(b), w.get(a)));
        LinkedHashMap<String, Double> o = new LinkedHashMap<>(); for (String k : l) if (o.size() < TOP) o.put(k, w.get(k));
        return o;
    }

    // ---- consulta
    private static final int FMT = 4;
    /** Una vez al dia; si falla, se reintenta como mucho cada hora. */
    boolean due() { // FMT sube cuando cambia lo que se guarda, para no esperar un dia
        long now = System.currentTimeMillis(), age = now - sp.getLong("at", 0), tried = now - sp.getLong("tried", 0);
        return !(tried >= 0 && tried < HOUR && sp.getInt("triedFmt", 0) == FMT) && (age < 0 || age > 24 * HOUR || sp.getInt("fmt", 0) < FMT) && hist().length() > 0;
    }
    synchronized void fetch() {
        sp.edit().putLong("tried", System.currentTimeMillis()).putInt("triedFmt", FMT).apply();
        LinkedHashMap<String, Double> w = weights();
        try {
            StringBuilder v = new StringBuilder(), q = new StringBuilder(); JSONObject vars = new JSONObject(); int n = 0;
            for (String k : w.keySet()) {
                v.append(n > 0 ? "," : "").append("$s").append(n).append(":String");
                q.append(" a").append(n).append(":Page(perPage:1){media(search:$s").append(n).append(",type:ANIME,sort:SEARCH_MATCH){id genres externalLinks{site url}"
                        + " recommendations(sort:RATING_DESC,perPage:20){nodes{mediaRecommendation{id format isAdult title{romaji english}"
                        + " description(asHtml:false) genres seasonYear episodes duration trailer{site id} coverImage{extraLarge} externalLinks{site url}}}}}}");
                vars.put("s" + n++, k);
            }
            byte[] body = new JSONObject().put("query", "query(" + v + "){" + q + "}").put("variables", vars).toString().getBytes("UTF-8");
            HttpURLConnection h = (HttpURLConnection) new URL("https://graphql.anilist.co").openConnection();
            h.setConnectTimeout(10000); h.setReadTimeout(20000); h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json"); h.setRequestProperty("Accept", "application/json");
            JSONObject data;
            try {
                try (OutputStream o = h.getOutputStream()) { o.write(body); }
                if (h.getResponseCode() != 200) throw new IOException("AniList " + h.getResponseCode());
                try (InputStream in = h.getInputStream()) { data = new JSONObject(new String(Images.read(in), "UTF-8")).getJSONObject("data"); }
            } finally { h.disconnect(); }
            JSONObject out = score(w, data);
            File t = new File(file.getPath() + ".tmp");
            try (OutputStream o = new FileOutputStream(t)) { o.write(out.toString().getBytes("UTF-8")); }
            if (!t.renameTo(file)) throw new IOException("no se guarda");
            sp.edit().putLong("at", System.currentTimeMillis()).putInt("fmt", FMT).remove("for").apply();
            Log.i(Model.TAG, "recomendaciones: " + out.getJSONArray("items").length() + " de " + n + " titulos");
        } catch (Exception e) { Log.w(Model.TAG, "recomendaciones", e); }
        finally { byId = bySlug = null; } // la tabla solo hace falta aqui
    }

    private static final Pattern NEW = Pattern.compile("/series/([A-Z0-9]{6,12})"), OLD = Pattern.compile("crunchyroll\\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?([a-z0-9-]+)/?$");
    /** Id de la serie en Crunchyroll, o null si no se puede abrir directamente. */
    private String crId(JSONObject m) {
        JSONArray l = m.optJSONArray("externalLinks"); boolean on = false; String slug = null;
        for (int i = 0; l != null && i < l.length(); i++) {
            JSONObject x = l.optJSONObject(i); if (x == null || !"Crunchyroll".equals(x.optString("site"))) continue;
            on = true; Matcher a = NEW.matcher(x.optString("url")), b = OLD.matcher(x.optString("url"));
            if (a.find()) return a.group(1); if (b.find()) slug = b.group(1);
        }
        if (!on) return null; // AniList no lo situa en Crunchyroll
        if (byId == null) {
            byId = new HashMap<>(); bySlug = new HashMap<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getResources().openRawResource(R.raw.crunchyroll)))) {
                for (String s; (s = r.readLine()) != null; ) { String[] p = s.split("\t"); if (p.length < 3) continue;
                    if (!p[0].isEmpty()) byId.put(p[0], p[2]); if (!p[1].isEmpty()) bySlug.put(p[1], p[2]); }
            } catch (IOException e) { Log.w(Model.TAG, "tabla", e); }
        }
        String s = slug == null ? null : bySlug.get(slug); return s != null ? s : byId.get("" + m.optInt("id"));
    }

    private JSONObject score(LinkedHashMap<String, Double> w, JSONObject data) throws JSONException {
        Map<String, Double> genre = new HashMap<>(); Set<String> seenCr = new HashSet<>(); Set<Integer> seenId = new HashSet<>();
        List<String> names = new ArrayList<>(w.keySet()); double max = 0;
        JSONObject[] med = new JSONObject[names.size()];
        for (int i = 0; i < med.length; i++) {
            JSONObject pg = data.optJSONObject("a" + i); JSONArray a = pg == null ? null : pg.optJSONArray("media");
            if (a == null || a.length() == 0) continue;
            JSONObject m = med[i] = a.optJSONObject(0); if (m == null) continue; seenId.add(m.optInt("id")); String cr = crId(m); if (cr != null) seenCr.add(cr);
            JSONArray g = m.optJSONArray("genres");
            for (int j = 0; g != null && j < g.length(); j++) max = Math.max(max, genre.merge(g.getString(j), w.get(names.get(i)), Double::sum));
        }
        Set<String> all = new HashSet<>(); for (Iterator<String> i = hist().keys(); i.hasNext(); ) all.add(norm(i.next()));
        Map<String, JSONObject> best = new LinkedHashMap<>();
        for (int i = 0; i < med.length; i++) {
            JSONObject rec = med[i] == null ? null : med[i].optJSONObject("recommendations"); JSONArray l = rec == null ? null : rec.optJSONArray("nodes");
            for (int j = 0; l != null && j < l.length(); j++) {
                JSONObject node = l.optJSONObject(j), m = node == null ? null : node.optJSONObject("mediaRecommendation"); if (m == null || m.optBoolean("isAdult")) continue;
                String f = m.optString("format"); if (!f.equals("TV") && !f.equals("ONA") && !f.equals("TV_SHORT")) continue;
                String cr = crId(m); if (cr == null || seenCr.contains(cr) || seenId.contains(m.optInt("id"))) continue;
                JSONObject t = m.optJSONObject("title"); if (t == null) continue; String name = t.isNull("english") ? t.optString("romaji") : t.optString("english");
                if (all.contains(norm(name)) || all.contains(norm(t.optString("romaji")))) continue;
                double like = 0; JSONArray g = m.optJSONArray("genres");
                for (int q = 0; g != null && q < g.length(); q++) { Double x = genre.get(g.getString(q)); if (x != null) like += x / max; }
                if (g != null && g.length() > 0) like /= g.length();
                double pts = w.get(names.get(i)) / (1 + j * .12) * (.6 + .8 * like);
                JSONObject o = best.get(cr);
                if (o == null) {
                    // apaisadas primero y el cartel solo como reserva; bannerImage no: es una tira de 1900x400
                    JSONObject v = m.optJSONObject("trailer"), cov = m.optJSONObject("coverImage"); String img = Images.art(cr) + (v != null && "youtube".equals(v.optString("site")) && !v.isNull("id") ? " https://i.ytimg.com/vi/" + v.optString("id") + "/hqdefault.jpg" : "")
                            + (cov == null || cov.isNull("extraLarge") ? "" : " " + cov.optString("extraLarge"));
                    best.put(cr, o = new JSONObject().put("cr", cr).put("title", name).put("romaji", t.optString("romaji")).put("image", img).put("score", 0).put("from", new JSONObject())
                            .put("desc", m.isNull("description") ? "" : m.optString("description").replaceAll("<[^>]*>", "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'").replaceAll("\\s*\\n\\s*", "\n").trim())
                            .put("genres", g == null ? "" : g.join(", ").replace("\"", "")).put("year", m.optInt("seasonYear")).put("eps", m.optInt("episodes")));
                }
                JSONObject fr = o.getJSONObject("from"); double had = fr.optDouble(names.get(i), 0); // dos temporadas de la misma serie cuentan una vez
                if (pts > had) { o.put("score", o.getDouble("score") - had + pts); fr.put(names.get(i), pts); }
            }
        }
        List<JSONObject> s = new ArrayList<>(best.values()); Collections.sort(s, (a, b) -> Double.compare(b.optDouble("score"), a.optDouble("score")));
        return new JSONObject().put("seeds", new JSONArray(names)).put("items", new JSONArray(s));
    }
    private static final Pattern NORM = Pattern.compile("[^\\p{L}\\p{N}]");
    private static String norm(String s) { return NORM.matcher(s.toLowerCase(Locale.ROOT)).replaceAll(""); }

    // ---- filas
    /** Con menos series confirmadas que estas, se completa con el catalogo general. */
    private static final int ENOUGH = 8;
    /** "Recomendado para ti" y hasta tres "Porque has visto...", sin repetir series entre ellas. */
    List<Row> rows(App app, Model md, Collection<Row> channels) {
        List<Row> out = new ArrayList<>(); if (!file.exists()) return out;
        try {
            JSONObject d; try (InputStream in = new FileInputStream(file)) { d = new JSONObject(new String(Images.read(in), "UTF-8")); }
            JSONArray it = d.getJSONArray("items"), seeds = d.getJSONArray("seeds"); Set<String> hidden = new HashSet<>();
            JSONObject h = hist(); for (Iterator<String> i = h.keys(); i.hasNext(); ) hidden.add(norm(i.next())); // ya empezadas
            // Lo que Crunchyroll publica en esta tele esta en el catalogo del pais, con su idioma: va primero, y si basta, solo eso.
            // AniList no sabe de paises, asi que el resto puede incluir alguna serie que aqui no este.
            Map<String, Card> local = new HashMap<>(); for (Row r : channels) if (r.app == app) for (Card k : r.cards) index(local, k);
            Set<String> no = md.noSet(), used = new HashSet<>(); List<JSONObject> l = new ArrayList<>(), rest = new ArrayList<>();
            for (int i = 0; i < it.length(); i++) {
                JSONObject o = it.getJSONObject(i); Card k = match(local, o);
                if (hidden.contains(norm(o.getString("title"))) || hidden.contains(norm(o.optString("romaji"))) || k != null && hidden.contains(norm(k.title)) || hid(no, app, o)) continue;
                (k != null ? l : rest).add(o);
            }
            int sure = l.size(); if (sure < ENOUGH) l.addAll(rest);
            Log.i(Model.TAG, "anime: " + sure + " confirmadas en la tele, " + rest.size() + " sin confirmar" + (sure < ENOUGH ? ", se usan todas" : ""));
            Row top = new Row(); top.app = app; top.fixed = true; top.title = app.label + " · " + TOP_ROW;
            int max = sure < ENOUGH ? 15 : Math.min(15, Math.max(ENOUGH, sure / 2)); // el resto, para las filas por serie
            for (JSONObject o : l) {
                if (top.cards.size() >= max) break;
                JSONObject f = o.getJSONObject("from"); String why = null;
                for (Iterator<String> k = f.keys(); k.hasNext(); ) { String q = k.next(); if (why == null || f.getDouble(q) > f.getDouble(why)) why = q; }
                add(top, o, app, local, why); used.add(o.getString("cr"));
            }
            if (!top.cards.isEmpty()) out.add(top);
            for (int s = 0; s < seeds.length() && out.size() < 4; s++) {
                final String seed = seeds.getString(s); List<JSONObject> m = new ArrayList<>();
                for (JSONObject o : l) if (o.getJSONObject("from").has(seed) && !used.contains(o.getString("cr"))) m.add(o);
                if (m.size() < 4) continue;
                Collections.sort(m, (a, b) -> Double.compare(b.optJSONObject("from").optDouble(seed), a.optJSONObject("from").optDouble(seed)));
                Row r = new Row(); r.app = app; r.title = "Porque has visto " + seed;
                for (JSONObject o : m) if (r.cards.size() < 15) { add(r, o, app, local, seed); used.add(o.getString("cr")); }
                out.add(r);
            }
        } catch (Exception e) { Log.w(Model.TAG, "filas anime", e); }
        return out;
    }
    private static final Pattern ID = Pattern.compile("/series/([A-Z0-9]{6,12})\\b|series\\?id=([A-Z0-9]{6,12})\\b");
    static void index(Map<String, Card> local, Card k) {
        Matcher m = ID.matcher(k.intent); if (m.find()) local.putIfAbsent("id:" + (m.group(1) != null ? m.group(1) : m.group(2)), k);
        else local.putIfAbsent(k.titleId(), k);
    }
    static Card match(Map<String, Card> local, JSONObject o) {
        Card k = local.get("id:" + o.optString("cr")); if (k == null) k = local.get(Model.titleKey(o.optString("title")));
        String r = o.optString("romaji"); return k != null || r.isEmpty() ? k : local.get(Model.titleKey(r));
    }
    /** La ficha de la app si la hay; si no, una con los datos de AniList. */
    private static void add(Row r, JSONObject o, App app, Map<String, Card> local, String why) throws JSONException {
        Card m = match(local, o), k = m == null ? card(o, app, why) : m.copy();
        if (m != null) { k.series = true; k.movie = false; k.why = "Porque has visto " + why; if (k.image == null || k.image.isEmpty()) k.image = o.getString("image"); }
        k.score = 1.5f - r.cards.size() * .05f; r.cards.add(k);
    }
    private static String link(JSONObject o) throws JSONException { return "crunchyroll://series?id=" + o.getString("cr"); }
    private static boolean hid(Set<String> no, App app, JSONObject o) throws JSONException { return Model.unwanted(no, app.pkg, o.getString("title"), link(o)); }
    private static Card card(JSONObject o, App app, String why) throws JSONException {
        Card k = new Card(); k.app = app; k.pkg = app.pkg; k.title = o.getString("title"); k.image = o.getString("image");
        k.intent = link(o); k.key = k.pkg + "|" + k.intent + "|r"; k.series = true; k.type = 1;
        k.why = "Porque has visto " + why; k.desc = o.getString("desc"); k.sub = k.desc;
        List<String> m = new ArrayList<>(); if (o.optInt("year") > 0) m.add("" + o.optInt("year"));
        if (o.optInt("eps") > 0) m.add(o.optInt("eps") + " episodios"); if (!o.optString("genres").isEmpty()) m.add(o.optString("genres"));
        k.meta = String.join("  ·  ", m); return k;
    }
}

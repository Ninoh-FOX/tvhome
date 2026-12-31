package local.tv.home;

import java.util.*;
import local.tv.home.Model.*;
import org.json.JSONObject;

public class RankingTest {
    static Card card(String title, String word) {
        Card c = new Card(); c.pkg = "app"; c.title = title; c.desc = word;
        c.series = true; c.when = System.currentTimeMillis();
        return c;
    }
    public static void main(String[] args) throws Exception {
        Map<String, Card> catalog = new HashMap<>();
        Card es = card("Título local", "magia");
        es.intent = "crunchyroll://series?id=G12345678";
        es.desc = "Sinopsis en castellano";
        Recs.index(catalog, es);
        JSONObject item = new JSONObject().put("title", "Título local").put("cr", "G99999999");
        assert Recs.match(catalog, item) == null;
        item.put("cr", "G12345678").put("title", "Other title");
        assert Recs.match(catalog, item) == es;
        Card alt = card("Otro anime", "magia"); alt.intent = "app://other";
        Recs.index(catalog, alt);
        assert Recs.match(catalog, item.put("cr", "G99999999").put("romaji", "Otro Anime")) == alt;

        Card a = card("Terminada", "magia"), b = card("Abandonada", "drama");
        a.progress = 1; b.progress = .02f;
        Row row = new Row();
        Card x = card("Serie A", "drama"), y = card("Serie B", "magia");
        row.cards.addAll(Arrays.asList(x, y, card("¡Términada!", "otro")));
        Model.rank(List.of(row), List.of(b, a), new HashMap<>());
        assert row.cards.size() == 2;
        long now = System.currentTimeMillis();
        JSONObject seed = new JSONObject().put("t", a.title).put("x", "magia").put("w", now).put("progress", 1);
        JSONObject abandoned = new JSONObject().put("t", b.title).put("x", "drama").put("w", now).put("progress", .02);
        y.desc = "Un viaje de magia"; x.desc = "drama";
        Movies.similar(List.of(abandoned, seed), List.of(row), true, now);
        assert y.score > x.score;
        Card prime = card("Aventura", "magia"), netflix = card("Dragones", "magia"), movie = card("Largometraje", "magia");
        prime.pkg = "com.amazon.amazonvideo.livingroom"; netflix.pkg = "com.netflix.ninja";
        prime.desc = netflix.desc = movie.desc = "Magia y fantasía"; movie.series = false; movie.movie = true;
        Row pr = new Row(), nf = new Row(), other = new Row();
        pr.app = new App(); nf.app = new App(); other.app = new App();
        pr.cards.add(prime); nf.cards.add(netflix); other.cards.add(movie);
        List<Row> channels = List.of(other, pr, nf);
        for (int i = 0; i < 3; i++) { Card m = card("Magia " + i, "Magia y fantasía"); m.pkg = "app"; nf.cards.add(m); }
        Card both = card("Sin clasificar", "Magia y fantasía"); both.movie = true; nf.cards.add(both);
        List<Row> why = Movies.similar(List.of(seed), channels, true, now); Movies.similar(List.of(seed), channels, false, now);
        assert why.size() == 1 && why.get(0).cards.size() == 6 && movie.score > 0;
        assert both.score < netflix.score * 1.3f : both.score + " " + netflix.score; // cuenta una sola vez
        Page page = new Page(); Model.addMix(page, "Qué ver", channels, 0);
        List<Card> mixed = page.rows.get(0).cards;
        assert mixed.size() == 7 && mixed.containsAll(List.of(prime, netflix, movie));
        // YouTube: publica clips; conserva su orden, entra en "Que ver" y pesa segun su uso
        App yt = new App(); yt.pkg = "com.google.android.youtube.tv"; yt.share = .6f; Row y1 = new Row(); y1.app = yt;
        for (int i = 0; i < 20; i++) { Card v = card("Video " + i, i == 15 ? "magia" : "cocina"); v.series = false; v.pkg = yt.pkg; v.app = yt; y1.cards.add(v); }
        Model.rank(List.of(y1), List.of(a), new HashMap<>()); assert y1.cards.get(15).score > y1.cards.get(14).score && y1.cards.get(0).score > y1.cards.get(1).score;
        Page q = new Page(); prime.app = pr.app; Model.addMix(q, "Qué ver", List.of(pr, y1), 0);
        assert q.rows.get(0).cards.stream().filter(k -> k.app == yt).count() == 12;
        System.out.println("Recomendaciones OK");
    }
}

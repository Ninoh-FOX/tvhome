package local.tv.home;

import android.app.usage.*;
import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.util.Log;
import java.util.*;

/** Datos del inicio: apps instaladas, "Seguir viendo" y sugerencias que publican las propias apps. */
final class Model {
    static final String TAG = "TvHome";
    static final long DAY = 86400000L;
    /** Una app sin abrir en este tiempo no aparece en "Que ver". */
    static final long USED_WINDOW = 30 * DAY;

    static final int APP_COLS = 5; // imagenes por fila en Aplicaciones

    static final class App {
        String pkg, label; ComponentName cn; Bitmap icon, banner; boolean hasBanner; long lastUsed, used; float share; /* tiempo de uso y parte del total */ boolean system, hidden; String input; /* id de entrada HDMI, si lo es */
    }
    static final class Card implements Cloneable {
        String why; // "Porque has visto..."
        Card copy() { try { return (Card) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
        String key, pkg, title, sub, image, intent; int type; float progress = -1; long when, since; App app;
        String desc, episode, meta, genre, normalized;
        String titleId() { if (normalized == null) normalized = titleKey(title); return normalized; }
        boolean movie, series, resume, watched, fresh, planned; int season, number; float score; int pos; // puesto que le da la app
    }
    static final class Row {
        static final int CARDS = 0, APPS = 1;
        int kind; String title; App app; List<Card> cards = new ArrayList<>(); List<App> apps = new ArrayList<>();
        int size() { return kind == CARDS ? cards.size() : apps.size(); }
        boolean fixed; // ya viene ordenada
        int focus; float off; // seleccion y desplazamiento horizontal
        String id() { return kind + "|" + title; }
    }
    static final class Page { List<Row> rows = new ArrayList<>(); boolean hero; }

    final Context c; final SharedPreferences sp;
    private final Map<String, App> iconCache = new HashMap<>();
    final Recs recs; final Movies movies; private final Episodes episodes; final Netflix netflix;
    Model(Context c) { this.c = c; recs = new Recs(c); movies = new Movies(c); episodes = new Episodes(c.getSharedPreferences("episodes", 0)); netflix = new Netflix(c); sp = c.getSharedPreferences("home", 0); }

    /** Paginas: 0 inicio, 1 peliculas, 2 series, 3 aplicaciones. Se llama fuera del hilo principal. */
    synchronized Page[] load() {
        List<App> all = apps();
        Map<String, App> by = new HashMap<>();
        for (App a : all) by.put(a.pkg, a);
        long now = System.currentTimeMillis(), used = 0;
        boolean usageOk = false;
        for (App a : all) { if (a.lastUsed > 0) usageOk = true; used += a.used; }
        for (App a : all) a.share = used > 0 ? a.used / (float) used : 0;

        List<Card> next = new ArrayList<>(); episodes.begin();
        LinkedHashMap<Long, Row> chans = new LinkedHashMap<>();
        boolean read = false; try { next = watchNext(by, now); read = true; } catch (Exception e) { Log.w(TAG, "watch_next", e); }
        try { chans = previews(by); } catch (Exception e) { Log.w(TAG, "preview", e); }
        if (read) {
            Set<String> gone = sp.getStringSet("gone", Collections.<String>emptySet());
            for (Card k : episodes.fromChannels(chans.values(), now)) if (!gone.contains(k.key + "@" + k.when)) next.add(k);
            Collections.sort(next, (x, y) -> Long.compare(Math.max(y.when, y.since), Math.max(x.when, x.since))); // lo recien publicado, delante
            episodes.end();
        }
        colsOf = null; Map<String, String> texts = new HashMap<>(); rank(chans.values(), seen, texts);
        Log.i(TAG, "listas:" + stamp);
        List<Row> anime = new ArrayList<>(); // filas "Porque has visto...": van en Series
        if (by.containsKey(Recs.CR)) {
            anime = recs.rows(by.get(Recs.CR), this, chans.values());
            if (!anime.isEmpty() && anime.get(0).title.endsWith(Recs.TOP_ROW)) { // por delante de "Mas popular"
                LinkedHashMap<Long, Row> all2 = new LinkedHashMap<>(); all2.put(-1L, anime.remove(0)); all2.putAll(chans); chans = all2;
            }
        }

        // Solo apps usadas hace poco; las ultimas usadas primero
        List<Row> rows = new ArrayList<>();
        for (Row r : chans.values()) if (!r.cards.isEmpty()
                && (!usageOk || now - r.app.lastUsed < USED_WINDOW)) rows.add(r);
        final Map<Row, Integer> order = new IdentityHashMap<>();
        for (Row r : rows) order.put(r, order.size());
        Collections.sort(rows, (a, b) -> a.app == b.app ? order.get(a) - order.get(b)
                : a.app.lastUsed != b.app.lastUsed ? Long.compare(b.app.lastUsed, a.app.lastUsed)
                : a.app.pkg.compareTo(b.app.pkg));

        App cr = by.get(Recs.CR); if (cr == null || usageOk && now - cr.lastUsed >= USED_WINDOW) anime.clear();
        List<Row> films = movies.rows(seen, rows, texts, false);
        List<Row> series = movies.rows(seen, rows, texts, true);
        Set<String> reasons = new HashSet<>();
        for (Row r : anime) reasons.add(r.title);
        for (Row r : series) if (reasons.add(r.title)) anime.add(r);
        for (Row r : rows) if (!r.fixed) r.cards.sort((a, b) -> Float.compare(b.score, a.score));
        List<Row> mixed = mix(rows, anime, films);
        Page home = new Page(), mov = new Page(), ser = new Page(), ap = new Page();
        home.hero = mov.hero = ser.hero = true;
        addMix(home, "Qué ver en tus aplicaciones", mixed, 0);
        Row mine = new Row(); mine.kind = Row.APPS; mine.title = "Tus aplicaciones";
        // un solo acceso HDMI: el ultimo usado; si no hay, el primero con senal
        List<App> in = inputs(false); String lastIn = sp.getString("input", "");
        App hd = in.isEmpty() ? null : in.get(0);
        for (App i : in) if (i.input.equals(lastIn)) hd = i;
        if (hd != null) mine.apps.add(hd);
        for (App a : all) if (!a.hidden) mine.apps.add(a);
        home.rows.add(mine);
        addCards(home, "Seguir viendo", next, 0);
        for (Row r : rows) { // las filas de Inicio, cortas; el mezclado y las pestanas usan todo
            Row f = new Row(); f.title = r.title; f.app = r.app;
            f.cards.addAll(r.cards.subList(0, Math.min(25, r.cards.size()))); home.rows.add(f);
        }

        for (int t = 1; t <= 2; t++) {
            Page p = t == 1 ? mov : ser;
            addMix(p, t == 1 ? "Películas en tus aplicaciones" : "Series en tus aplicaciones", mixed, t);
            addCards(p, "Seguir viendo", next, t);
            p.rows.addAll(t == 1 ? films : anime);
            for (Row r : rows) {
                Row f = new Row(); f.title = r.title; f.app = r.app;
                for (Card k : r.cards) if (match(k, t) && f.cards.size() < 40) f.cards.add(k);
                if (!f.cards.isEmpty()) p.rows.add(f);
            }
        }
        for (int i = 0; i < all.size(); i += APP_COLS) {
            Row r = new Row(); r.kind = Row.APPS; r.title = i == 0 ? "Todas las aplicaciones" : "";
            r.apps.addAll(all.subList(i, Math.min(all.size(), i + APP_COLS)));
            ap.rows.add(r);
        }
        return new Page[]{home, mov, ser, ap};
    }

    private static boolean match(Card k, int t) { return t == 0 || (t == 1 ? k.movie : k.series); }

    private static void addCards(Page p, String title, List<Card> src, int t) {
        Row r = new Row(); r.title = title;
        for (Card k : src) if (match(k, t) && r.cards.size() < 20) r.cards.add(k);
        if (!r.cards.isEmpty()) p.rows.add(r);
    }

    /** Ordenar una vez por app para reutilizar la mezcla en las tres pestañas. */
    private static List<Row> mix(List<Row> rows, List<Row> anime, List<Row> films) {
        LinkedHashMap<App, Row> out = new LinkedHashMap<>();
        for (Row r : rows) {
            Row o = out.computeIfAbsent(r.app, app -> new Row());
            o.app = r.app; for (Card k : r.cards) if (!k.watched) o.cards.add(k); // lo ya visto sigue en su fila, pero no se recomienda
        }
        for (List<Row> group : Arrays.asList(anime, films)) for (Row r : group) {
            for (int i = 0; i < Math.min(6, r.cards.size()); i++) {
                Card k = r.cards.get(i);
                Row o = out.get(k.app);
                if (o != null && !k.watched) o.cards.add(k);
            }
        }
        for (Row o : out.values()) o.cards.sort((a, b) -> Float.compare(affinity(b), affinity(a)));
        return new ArrayList<>(out.values());
    }

    /** Parecido con lo visto, mas el tiempo que se dedica a cada app (0 a 1). */
    static float affinity(Card k) { return k.score + (k.why != null ? .35f : 0f) + (k.app == null ? 0 : k.app.share); }

    /** Una sugerencia por app y vuelta, empezando por las más afines. */
    static void addMix(Page p, String title, List<Row> rows, int t) {
        LinkedHashMap<App, List<Card>> per = new LinkedHashMap<>();
        for (Row r : rows) for (Card k : r.cards) if (match(k, t)) {
            List<Card> l = per.get(r.app);
            if (l == null) per.put(r.app, l = new ArrayList<>());
            l.add(k);
        }
        Row m = new Row(); m.title = title;
        Set<String> seen = new HashSet<>();
        // Empieza por lo mas afin; una de cada cuatro es lo mas destacado de la app, para variar
        Map<List<Card>, List<Card>> top = new IdentityHashMap<>(); Map<List<Card>, int[]> at = new IdentityHashMap<>();
        for (List<Card> l : per.values()) {
            List<Card> o = new ArrayList<>(); for (Card k : l) if (k.why == null) o.add(k);
            Collections.sort(o, (a, b) -> a.pos - b.pos); top.put(l, o); at.put(l, new int[2]);
        }
        List<List<Card>> ordered = new ArrayList<>(per.values());
        ordered.sort((a, b) -> Float.compare(affinity(b.get(0)), affinity(a.get(0))));
        for (int i = 0; i < 12; i++) for (List<Card> l : ordered) {
            if (m.cards.size() >= 40) break;
            int w = i % 4 == 3 ? 1 : 0; boolean ok = false;
            for (int go = 0; go < 2 && !ok; go++, w = 1 - w) { // si una fuente se acaba, sigue la otra
                List<Card> from = w == 1 ? top.get(l) : l; int[] n = at.get(l);
                while (n[w] < from.size() && !ok) { Card k = from.get(n[w]++); if (seen.add(k.titleId())) { m.cards.add(k); ok = true; } }
            }
        }
        if (!m.cards.isEmpty()) p.rows.add(m);
    }

    private static final java.util.regex.Pattern SEPARATOR = java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+");
    static String titleKey(String title) {
        String flat = Movies.flat(title).trim();
        String key = SEPARATOR.matcher(flat).replaceAll(" ").trim();
        return key.isEmpty() ? flat : key;
    }

    // ---- entradas HDMI
    /** all=false: solo las que tienen algo conectado. */
    List<App> inputs(boolean all) {
        List<App> l = new ArrayList<>();
        try {
            android.media.tv.TvInputManager tm = (android.media.tv.TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
            for (android.media.tv.TvInputInfo i : tm.getTvInputList()) {
                if (!i.isPassthroughInput() || i.isHidden(c)) continue;
                int st = tm.getInputState(i.getId());
                if (!all && (i.getType() != android.media.tv.TvInputInfo.TYPE_HDMI
                        || st == android.media.tv.TvInputManager.INPUT_STATE_DISCONNECTED)) continue;
                App a = new App(); a.input = i.getId(); a.pkg = "input:" + a.input; a.system = true;
                CharSequence n = i.loadCustomLabel(c); if (n == null || n.length() == 0) n = i.loadLabel(c);
                a.label = String.valueOf(n);
                a.icon = inputIcon(); a.lastUsed = st == android.media.tv.TvInputManager.INPUT_STATE_CONNECTED ? 1 : 0;
                l.add(a);
            }
        } catch (Exception e) { Log.w(TAG, "inputs", e); }
        Collections.sort(l, (x, y) -> x.lastUsed != y.lastUsed && !all ? Long.compare(y.lastUsed, x.lastUsed) : x.label.compareTo(y.label));
        return l;
    }
    private volatile Bitmap inIcon; // sin el cerrojo de load(): lo pide tambien la pantalla
    private Bitmap inputIcon() {
        if (inIcon != null) return inIcon;
        Bitmap b = Bitmap.createBitmap(116, 116, Bitmap.Config.ARGB_8888); Canvas v = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(0xFF2B5CB8); v.drawCircle(58, 58, 58, p);
        Drawable d = c.getDrawable(R.drawable.ic_input).mutate(); d.setTint(0xFFFFFFFF); d.setBounds(30, 30, 86, 86); d.draw(v);
        return inIcon = b;
    }

    // ---- apps
    private List<App> apps() {
        PackageManager pm = c.getPackageManager();
        Map<String, UsageStats> use = new HashMap<>();
        try {
            long now = System.currentTimeMillis();
            use = ((UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE))
                    .queryAndAggregateUsageStats(now - USED_WINDOW, now);
        } catch (Exception e) { Log.w(TAG, "usage", e); }
        Set<String> hidden = hiddenSet();
        LinkedHashMap<String, App> out = new LinkedHashMap<>();
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                String pkg = ri.activityInfo.packageName;
                if (out.containsKey(pkg) || pkg.equals(c.getPackageName()) || pkg.equals("com.android.tv.settings")) continue;
                String ver = "";
                try { ver = "" + pm.getPackageInfo(pkg, 0).lastUpdateTime; } catch (Exception e) { continue; }
                App a = iconCache.get(pkg + ver);
                if (a == null) {
                    a = new App(); a.pkg = pkg;
                    a.label = String.valueOf(ri.loadLabel(pm));
                    a.cn = new ComponentName(pkg, ri.activityInfo.name);
                    a.system = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    a.icon = icon(pm, ri); banner(pm, ri, a);
                    iconCache.put(pkg + ver, a);
                }
                UsageStats u = use.get(pkg);
                a.lastUsed = u == null ? 0 : u.getLastTimeUsed(); a.used = u == null ? 0 : u.getTotalTimeInForeground();
                if (a.lastUsed < DAY * 365) a.lastUsed = 0;
                a.hidden = hidden.contains(pkg);
                out.put(pkg, a);
            }
        }
        iconCache.values().retainAll(new HashSet<>(out.values())); // fuera iconos de versiones viejas y apps quitadas
        // Orden: el guardado por el usuario; lo nuevo, al final
        List<App> res = new ArrayList<>();
        for (String s : sp.getString("order", DEFAULT_ORDER).split(",")) { App a = out.remove(s); if (a != null) res.add(a); }
        res.addAll(out.values());
        return res;
    }
    static final String DEFAULT_ORDER = "com.amazon.amazonvideo.livingroom,com.netflix.ninja,com.google.android.youtube.tv,"
            + "com.mediatek.wwtv.tvcenter,com.homwee.mmp.fileexplorer,com.skyshowtime.skyshowtime.google,tv.pluto.android,"
            + "com.antena3.atresplayer.tv,com.esaba.downloader,com.crunchyroll.crunchyroid,org.xbmc.kodi,tv.galgo.animebox,"
            + "com.koriki.mirror,com.android.vending";

    /** Icono circular de 116 px: el adaptable si existe; si no, el icono sobre fondo de su color. */
    private Bitmap icon(PackageManager pm, ResolveInfo ri) {
        final int S = 116;
        Bitmap b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Path circle = new Path(); circle.addCircle(S / 2f, S / 2f, S / 2f, Path.Direction.CW);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        try {
            Drawable d = ri.activityInfo.applicationInfo.loadIcon(pm);
            Bitmap sq = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
            Canvas q = new Canvas(sq);
            if (d instanceof AdaptiveIconDrawable) {
                AdaptiveIconDrawable ad = (AdaptiveIconDrawable) d;
                int e = S / 4; // la zona visible es 72/108
                for (Drawable l : new Drawable[]{ad.getBackground(), ad.getForeground()})
                    if (l != null) { l.setBounds(-e, -e, S + e, S + e); l.draw(q); }
            } else {
                float w = S * .72f;
                Bitmap t = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
                d.setBounds(0, 0, 48, 48); d.draw(new Canvas(t));
                int corner = t.getPixel(4, 24); t.recycle();
                if (Color.alpha(corner) > 240) { q.drawColor(corner); w = S; } else q.drawColor(0xFFFFFFFF);
                d.setBounds((int) ((S - w) / 2), (int) ((S - w) / 2), (int) ((S + w) / 2), (int) ((S + w) / 2));
                d.draw(q);
            }
            p.setShader(new BitmapShader(sq, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        } catch (Throwable e) { p.setColor(0xFF3C4043); }
        cv.drawPath(circle, p);
        return b;
    }

    /** Imagen apaisada de Aplicaciones: el banner de la app; si no trae, su icono sobre un fondo de su color. */
    private static void banner(PackageManager pm, ResolveInfo ri, App a) {
        final int W = 320, H = 180;
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); Canvas q = new Canvas(b);
        try {
            Drawable d = ri.activityInfo.loadBanner(pm);
            if (d == null) d = ri.activityInfo.applicationInfo.loadBanner(pm);
            float iw = d == null ? 0 : d.getIntrinsicWidth(), ih = d == null ? 0 : d.getIntrinsicHeight(); if (iw <= 0 || ih <= 0) { iw = W; ih = H; }
            if (d instanceof AdaptiveIconDrawable || iw / ih < 1.2f) d = null; // han puesto el icono como banner
            if (d != null) {
                q.drawColor(0xFF2A2C30); // por si tiene transparencias
                float sx = W / iw, sy = H / ih, big = Math.max(sx, sy), min = Math.min(sx, sy);
                float s = big / min < 1.05f ? big : min; // casi 16:9 se recorta; lo demas cabe entero
                int w = Math.round(iw * s), h = Math.round(ih * s), x = (W - w) / 2, y = (H - h) / 2;
                d.setBounds(x, y, x + w, y + h); d.draw(q);
                if (w < W || h < H) { q.drawColor(b.getPixel(x + 2, y + 2)); d.draw(q); } // los lados, del color de la imagen
                a.hasBanner = true;
            }
        } catch (Throwable e) { Log.w(TAG, "banner " + a.pkg, e); }
        if (!a.hasBanner) {
            q = new Canvas(b); // el otro puede haber quedado recortado por un fallo a medias
            long R = 0, G = 0, B = 0, n = 0;
            for (int y = 4; y < a.icon.getHeight(); y += 8) for (int x = 4; x < a.icon.getWidth(); x += 8) {
                int v = a.icon.getPixel(x, y); if (Color.alpha(v) < 200) continue;
                R += Color.red(v); G += Color.green(v); B += Color.blue(v); n++;
            }
            q.drawColor(n == 0 ? 0xFF2A2C30 : Color.rgb(Math.max(36, (int) (R * .45f / n)), Math.max(36, (int) (G * .45f / n)), Math.max(36, (int) (B * .45f / n))));
            q.drawBitmap(a.icon, null, new Rect(W / 2 - 58, H / 2 - 58, W / 2 + 58, H / 2 + 58), new Paint(Paint.FILTER_BITMAP_FLAG));
        }
        Bitmap o = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); // esquinas ya redondeadas
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setShader(new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(o).drawRoundRect(0, 0, W, H, 22, 22, p);
        p.setShader(null); b.recycle(); a.banner = o;
    }

    // ---- contenido publicado por las apps
    // buscar una columna por nombre recorre toda la lista: se hace una vez por consulta. Solo se usa dentro de load()
    private Cursor colsOf; private final Map<String, Integer> cols = new HashMap<>();
    private int col(Cursor q, String k) { if (colsOf != q) { colsOf = q; cols.clear(); } Integer i = cols.get(k); if (i == null) cols.put(k, i = q.getColumnIndex(k)); return i; }
    private String s(Cursor q, String k) { int i = col(q, k); return i < 0 ? null : q.getString(i); }
    private long n(Cursor q, String k) { int i = col(q, k); return i < 0 || q.isNull(i) ? 0 : q.getLong(i); }

    private static int num(String s) { try { return s == null ? 0 : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return 0; } }

    private Card card(Cursor q, Map<String, App> by) {
        App a = by.get(s(q, "package_name"));
        if (a == null) return null;
        Card k = new Card(); k.app = a; k.pkg = a.pkg;
        k.title = s(q, "title"); k.intent = s(q, "intent_uri");
        if (k.title == null || k.intent == null) return null;
        k.sub = s(q, "short_description");
        String ep = s(q, "episode_title");
        if (ep != null && !ep.isEmpty()) k.sub = ep;
        k.episode = ep;
        String ld = s(q, "long_description"), sd = s(q, "short_description");
        k.desc = ld != null && ld.length() > (sd == null ? 0 : sd.length()) ? ld : sd;
        List<String> mt = new ArrayList<>();
        String se = s(q, "season_display_number"), en = s(q, "episode_display_number");
        k.season = num(se); k.number = num(en);
        if (se != null && !se.isEmpty()) mt.add("Temporada " + se);
        if (en != null && !en.isEmpty()) mt.add("Episodio " + en);
        long du = n(q, "duration_millis") / 60000;
        if (du > 0) mt.add(du >= 60 ? du / 60 + " h " + du % 60 + " min" : du + " min");
        for (String f : new String[]{"release_date", "genre", "content_rating"}) {
            String v = s(q, f); if (v == null || v.isEmpty()) continue;
            mt.add(f.equals("release_date") && v.length() > 4 ? v.substring(0, 4) : f.equals("content_rating") ? v.substring(v.lastIndexOf('/') + 1) : v);
        }
        k.meta = String.join("  ·  ", mt);
        k.image = s(q, "poster_art_uri"); if (k.image == null || k.image.isEmpty()) k.image = s(q, "thumbnail_uri");
        k.type = (int) n(q, "type");
        k.series = k.type >= 1 && k.type <= 3; k.movie = k.type == 0;
        // SkyShowtime marca todo como serie; el enlace dice lo que es
        if (k.pkg.startsWith("com.skyshowtime")) { k.series = k.intent.contains("SERIES"); k.movie = !k.series; }
        k.key = k.pkg + "|" + k.intent;
        k.genre = s(q, "canonical_genre");
        return k;
    }

    private static final Set<String> COMMON = new HashSet<>(Arrays.asList(("null sobre desde hasta entre cuando donde mientras "
            + "despues antes todos todas nuevo nueva nuevos nuevas hacer tiene tienen puede pueden vida mundo serie series pelicula "
            + "hace horas dias semana semanas meses years their there which while after before about where these those other from with "
            + "that this into they them have been will when world life series season episode temporada episodio capitulo").split(" ")));
    static final java.util.regex.Pattern MARKS = java.util.regex.Pattern.compile("\\p{M}"), WORD = java.util.regex.Pattern.compile("[a-z0-9]{4,}");
    // Texto ya normalizado. Evitar crear una cadena por cada palabra corta.
    static Set<String> words(String flat, Set<String> vocabulary) {
        Set<String> result = new HashSet<>();
        java.util.regex.Matcher m = WORD.matcher(flat);
        while (m.find()) {
            String w = m.group();
            if (vocabulary == null ? !COMMON.contains(w) : vocabulary.contains(w)) result.add(w);
        }
        return result;
    }

    /** Excluir lo visto y puntuar los clips. Movies se ocupa de películas y series. */
    static void rank(Collection<Row> rows, List<Card> seen, Map<String, String> texts) {
        Set<String> titles = new HashSet<>();
        Map<String, Float> interests = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Card k : seen) {
            if (!titles.add(k.titleId()) || k.planned || titles.size() > 15) continue;
            double days = k.when <= 0 ? 30 : Math.max(0, now - k.when) / (double) DAY;
            float weight = (float) Math.pow(.5, days / 30);
            if (k.progress >= 0) weight *= .15f + .85f * Math.min(1f, k.progress * 2);
            for (String word : words(Movies.flat(Movies.text(k)), null)) interests.merge(word, weight, Float::sum);
        }
        Map<Card, Set<String>> clips = new HashMap<>();
        Map<String, Integer> df = new HashMap<>();
        for (Row r : rows) {
            for (Iterator<Card> i = r.cards.iterator(); i.hasNext(); ) { Card k = i.next();
                if (titles.contains(k.titleId())) { i.remove(); texts.putIfAbsent(Movies.flat(k.title), Movies.text(k)); } } // ya esta en Seguir viendo; su sinopsis sirve para comparar
            for (int n = 0; n < r.cards.size(); n++) {
                Card k = r.cards.get(n); k.pos = n; k.score = -Math.min(n, 30) * .01f; // a igualdad, el orden que propone la app
                if (k.series || k.movie || interests.isEmpty()) continue;
                Set<String> matches = words(Movies.flat(Movies.text(k)), interests.keySet());
                if (matches.isEmpty()) continue;
                clips.put(k, matches);
                for (String w : matches) df.merge(w, 1, Integer::sum);
            }
        }
        // YouTube y otros clips: su app ya los ordena a la medida del usuario; las palabras solo afinan
        for (Map.Entry<Card, Set<String>> e : clips.entrySet()) {
            float s = 0; for (String w : e.getValue()) s += interests.get(w) / df.get(w);
            e.getKey().score += Math.min(.3f, s);
        }
    }

    private List<Card> watchNext(Map<String, App> by, long now) {
        Set<String> gone = sp.getStringSet("gone", Collections.<String>emptySet());
        List<Card> l = new ArrayList<>(), all = seen; all.clear();
        try (Cursor q = c.getContentResolver().query(Uri.parse("content://android.media.tv/watch_next_program"), null, null, null, null)) {
            while (q != null && q.moveToNext()) {
                if (n(q, "browsable") == 0) continue;
                Card k = card(q, by); if (k == null) continue;
                k.when = n(q, "last_engagement_time_utc_millis");
                long dur = n(q, "duration_millis"), pos = n(q, "last_playback_position_millis");
                if (dur > 0) k.progress = Math.min(1f, pos / (float) dur);
                all.add(k);
                if (k.pkg.equals(Recs.CR)) recs.learn(k.title, k.intent, k.season, k.number, pos, dur, k.when);
                episodes.see(k, (int) n(q, "watch_next_type"), pos, now);
                if (k.progress > .95f || gone.contains(k.key + "@" + k.when)) continue; // ya visto o quitado
                k.resume = true; l.add(k);
            }
        }
        Collections.sort(all, (x, y) -> Long.compare(y.when, x.when));
        return l;
    }
    /** Todo lo visto, tambien lo terminado: sirve para afinar las sugerencias. */
    private static final java.util.regex.Pattern SERIES = java.util.regex.Pattern.compile(
            "new\\.?(season|episode)|(?<!en )\\b(mini)?series?\\b|temporada|episodio", java.util.regex.Pattern.CASE_INSENSITIVE);
    /** "Una serie de sucesos extranos" no es una serie. */
    private static final java.util.regex.Pattern UNA = java.util.regex.Pattern.compile("\\buna serie de (?!aventuras|dibujos|zombis|vampiros|superh|abogados|m[eé]dicos|polic)(\\p{L}+ )?\\p{L}+s\\b", java.util.regex.Pattern.CASE_INSENSITIVE);
    private String stamp = "";
    private final List<Card> seen = new ArrayList<>();

    private LinkedHashMap<Long, Row> previews(Map<String, App> by) {
        LinkedHashMap<Long, Row> m = new LinkedHashMap<>();
        Set<String> no = noSet(); TreeMap<String, long[]> st = new TreeMap<>(); // app -> numero de fichas e id mas alto: si sube, ha publicado de nuevo
        try (Cursor q = c.getContentResolver().query(Uri.parse("content://android.media.tv/channel"),
                new String[]{"_id", "package_name", "type", "display_name"}, null, null, null)) {
            while (q != null && q.moveToNext()) {
                App a = by.get(q.getString(1));
                if (a == null || !"TYPE_PREVIEW".equals(q.getString(2))) continue;
                Row r = new Row(); r.app = a; String d = q.getString(3);
                // de YouTube solo lo personal: ni tendencias ni promocion de Music
                if (a.pkg.equals("com.google.android.youtube.tv") && ("Tendencias".equals(d) || "YouTube Music".equals(d))) continue;
                r.title = d == null || d.equals(a.label) || d.equals("Featured Content") ? a.label : a.label + " · " + d;
                m.put(q.getLong(0), r);
            }
        }
        try (Cursor q = c.getContentResolver().query(Uri.parse("content://android.media.tv/preview_program"), null, null, null, null)) {
            while (q != null && q.moveToNext()) {
                long[] z = st.computeIfAbsent(String.valueOf(s(q, "package_name")), x -> new long[2]);
                z[0]++; z[1] = Math.max(z[1], n(q, "_id"));
                Row r = m.get(n(q, "channel_id"));
                if (r == null || r.cards.size() >= 150 || n(q, "browsable") == 0) continue;
                Card k = card(q, by); if (k == null || unwanted(no, k.pkg, k.title, k.intent)) continue;
                // Netflix marca todo como episodio y Prime como clip: se deduce por las marcas y la descripcion
                boolean nf = k.pkg.equals("com.netflix.ninja"), pv = k.pkg.startsWith("com.amazon.amazonvideo");
                if (nf || pv) {
                    boolean ser = SERIES.matcher(k.intent + " " + k.title + " " + UNA.matcher(String.valueOf(s(q, "short_description"))).replaceAll(" ")).find();
                    char t = nf ? netflix.type(k.intent) : 0; // lo que dice Netflix manda; mientras no se sepa, en las dos
                    k.movie = t != 0 ? t == 'm' : !ser; k.series = t != 0 ? t == 's' : ser || nf;
                }
                r.cards.add(k);
            }
        }
        stamp = ""; for (Map.Entry<String, long[]> e : st.entrySet()) stamp += " " + e.getKey() + "=" + e.getValue()[0] + "/" + e.getValue()[1];
        return m;
    }

    // ---- preferencias
    /** "No me interesa": se guarda por titulo y, en Crunchyroll, tambien por serie (el titulo cambia de una lista a otra). */
    private static String[] ids(String pkg, String title, String intent) {
        String t = pkg + "|" + title.trim().toLowerCase(Locale.ROOT);
        return pkg.equals(Recs.CR) ? new String[]{t, pkg + "|" + intent} : new String[]{t};
    }
    Set<String> noSet() { return sp.getStringSet("no", Collections.<String>emptySet()); }
    boolean unwanted(Card k) { return unwanted(noSet(), k.pkg, k.title, k.intent); }
    static boolean unwanted(Set<String> no, String pkg, String title, String intent) { if (no.isEmpty()) return false; for (String i : ids(pkg, title, intent)) if (no.contains(i)) return true; return false; }
    int unwantedCount() { return sp.getInt("noN", 0); }
    void reject(Card k) {
        if (unwanted(k)) return;
        Set<String> no = new HashSet<>(noSet()); no.addAll(Arrays.asList(ids(k.pkg, k.title, k.intent)));
        sp.edit().putStringSet("no", no).putInt("noN", unwantedCount() + 1).apply();
    }
    void restoreRejected() { sp.edit().remove("no").remove("noN").apply(); }

    /** La TV por antena viene oculta de serie: sigue en "Aplicaciones". */
    private Set<String> hiddenSet() {
        return sp.getStringSet("hidden", Collections.singleton("com.mediatek.wwtv.tvcenter"));
    }
    void hide(App a, boolean h) {
        Set<String> s = new HashSet<>(hiddenSet());
        if (h) s.add(a.pkg); else s.remove(a.pkg);
        sp.edit().putStringSet("hidden", s).apply();
    }
    void dismiss(Card k) {
        Set<String> s = new HashSet<>(sp.getStringSet("gone", Collections.<String>emptySet()));
        s.add(k.key + "@" + k.when);
        sp.edit().putStringSet("gone", s).apply();
    }
    void saveOrder(List<App> l) {
        StringBuilder b = new StringBuilder(); Set<String> had = new HashSet<>();
        for (App a : l) { if (a.input != null) continue; b.append(a.pkg).append(','); had.add(a.pkg); }
        for (String p : sp.getString("order", DEFAULT_ORDER).split(",")) if (!had.contains(p)) b.append(p).append(',');
        sp.edit().putString("order", b.toString()).apply();
    }
}

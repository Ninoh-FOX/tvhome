package local.tv.home;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.*;
import android.view.*;
import java.util.*;
import local.tv.home.Model.*;

/** Todo el inicio se dibuja en una sola vista, en un lienzo de 1280x720. En reposo no repinta nada. */
final class HomeView extends View {
    private static final int BG = 0xFF111214, TXT = 0xFFE8EAED, DIM = 0xFF9AA0A6;
    private static final float LEFT = 77;
    private static final String[] TABS = {"Inicio", "Películas", "Series", "Aplicaciones"};
    // Barra: 0 perfil, 1 buscar, 2..5 pestanas, 6 entradas, 7 salvapantallas, 8 ajustes
    private static final int NBAR = 9;

    private final HomeActivity a;
    private Page[] pages = {new Page(), new Page(), new Page(), new Page()};
    private boolean loaded;
    private int tab = 0, row = 0; private boolean bar, title; private int barIx = 1; // title: foco en "Mas informacion" del titulo grande
    private float scroll; private final float[] barX = new float[NBAR], barW = new float[NBAR];
    private final Map<Object, Float> zoom = new IdentityHashMap<>();
    private long last; private boolean moving;
    // fondo
    private Card hero; private Images.Img back, prev; private long backAt, heroSince;
    // menu
    private List<String> menu; private List<Runnable> acts; private String menuTitle; private int menuIx;
    private Card detail; private float dScroll, dTo, dMax; // ficha a pantalla completa
    private App moveApp; private boolean longDone, okDown;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), sh = new Paint(p);
    private final TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL), med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF(), r2 = new RectF();
    private final Drawable icPerson, icInput, icAmb, icSet, icPow; private Bitmap avatar;
    private final LinearGradient gLeft, gBottom;
    private final java.text.SimpleDateFormat clock = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault());

    HomeView(HomeActivity c) {
        super(c); a = c; setFocusable(true); setFocusableInTouchMode(true); setDefaultFocusHighlightEnabled(false);
        icInput = c.getDrawable(R.drawable.ic_input).mutate(); icPerson = c.getDrawable(R.drawable.ic_person);
        icAmb = c.getDrawable(R.drawable.ic_ambient).mutate(); icSet = c.getDrawable(R.drawable.ic_settings).mutate(); icPow = c.getDrawable(R.drawable.ic_power).mutate();
        int id = getResources().getIdentifier("avatar", "drawable", c.getPackageName());
        if (id != 0) avatar = BitmapFactory.decodeResource(getResources(), id, noScale());
        gLeft = new LinearGradient(0, 0, 900, 0, 0xE6111214, 0x00111214, Shader.TileMode.CLAMP);
        gBottom = new LinearGradient(0, 260, 0, 720, 0x00111214, 0xF0111214, Shader.TileMode.CLAMP);
    }
    private static BitmapFactory.Options noScale() { BitmapFactory.Options o = new BitmapFactory.Options(); o.inScaled = false; return o; }

    // ---- datos
    void setPages(Page[] n) {
        if (moveApp != null) return; // no cambiar el orden mientras se mueve
        for (int i = 0; i < 4; i++) for (Row x : n[i].rows) for (Row o : pages[i].rows)
            if (x.kind == Row.APPS ? o.kind == x.kind && o.title.equals(x.title) && !x.title.isEmpty() : o.id().equals(x.id())) {
                x.focus = Math.max(0, Math.min(o.focus, x.size() - 1)); x.off = o.off;
                if (x.kind == Row.CARDS && o.focus < o.cards.size()) { // conserva la caratula elegida
                    String k = o.cards.get(o.focus).key; x.focus = 0;
                    if (o.focus > 0) for (int j = 0; j < x.cards.size(); j++) if (x.cards.get(j).key.equals(k)) { x.focus = j; break; }
                }
            }
        // las filas de Aplicaciones sin titulo solo se distinguen por su puesto
        for (int j = 1; j < Math.min(n[3].rows.size(), pages[3].rows.size()); j++) { Row x = n[3].rows.get(j), o = pages[3].rows.get(j); x.focus = Math.max(0, Math.min(o.focus, x.size() - 1)); x.off = o.off; }
        String was = !bar && tab != 3 && row < rows().size() ? rows().get(row).id() : null;
        pages = n; zoom.clear();
        if (was != null) for (int i = 0; i < rows().size(); i++) if (rows().get(i).id().equals(was)) { row = i; break; }
        row = Math.max(0, Math.min(row, rows().size() - 1));
        if (!hasHero()) title = false;
        loaded = true; pickHero(); invalidate();
    }
    private List<Row> rows() { return pages[tab].rows; }
    private boolean hasHero() { return pages[tab].hero && !rows().isEmpty() && rows().get(0).kind == Row.CARDS; }
    void imageArrived() { pickBack(); invalidate(); }
    void dropBackdrop() { removeCallbacks(late); back = prev = null; }
    private long hourAt = -1; private String hour;
    void zone() { hourAt = -1; clock.setTimeZone(TimeZone.getDefault()); }

    void goHome() { closeMenu(); endMove(); tab = 0; row = 0; bar = title = false; barIx = 1; for (Row x : rows()) x.focus = 0; pickHero(); invalidate(); }
    void goApps() { tab = 3; row = 0; scroll = 0; pickHero(); invalidate(); }
    void back() {
        if (menu != null) { closeMenu(); invalidate(); return; }
        if (moveApp != null) { endMove(); invalidate(); return; }
        if (title) { title = false; invalidate(); return; }
        if (!bar) { if (row > 0) row = 0; else { bar = true; barIx = 1 + tab; } } else { goHome(); return; }
        pickHero(); invalidate();
    }

    // ---- mando
    @Override public boolean onKeyDown(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (e.getRepeatCount() == 0) { okDown = true; longDone = false; }
            else if (okDown && !longDone && e.isLongPress()) { longDone = true; hold(); invalidate(); }
            return true;
        }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) { hold(); invalidate(); return true; }
        int dx = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        if (dx == 0 && dy == 0) return super.onKeyDown(k, e);
        String was = where(); move(dx, dy); if (!was.equals(where())) Sounds.move(this, k);
        pickHero(); invalidate();
        return true;
    }
    @Override public boolean onKeyUp(int k, KeyEvent e) {
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (okDown && !longDone && !e.isCanceled()) { Sounds.ok(this); click(); }
            okDown = false; invalidate(); return true;
        }
        return super.onKeyUp(k, e);
    }
    /** Lo que esta elegido: si una tecla no lo cambia, no suena. */
    private String where() {
        int f = row < rows().size() ? rows().get(row).focus : 0;
        return tab + " " + row + " " + f + " " + bar + " " + barIx + " " + title + " " + menuIx + " " + dTo;
    }
    private void move(int dx, int dy) {
        if (detail != null) { menuIx = Math.max(0, Math.min(menu.size() - 1, menuIx + dx)); dTo = Math.max(0, Math.min(dMax, dTo + dy * 84)); return; }
        if (menu != null) { menuIx = Math.max(0, Math.min(menu.size() - 1, menuIx + dy)); return; }
        if (moveApp != null) {
            Row x = rows().get(row); int n = x.focus + dx;
            if (dx != 0 && n >= 0 && n < x.apps.size() && x.apps.get(n).input == null) { Collections.swap(x.apps, x.focus, n); x.focus = n; }
            return;
        }
        if (bar) {
            if (dy > 0 && !rows().isEmpty()) { bar = false; row = 0; }
            int n = barIx + dx;
            if (dx != 0 && n >= 0 && n < NBAR) {
                barIx = n;
                if (n >= 1 && n <= 4 && tab != n - 1) { tab = n - 1; row = 0; scroll = 0; }
            }
            return;
        }
        if (rows().isEmpty()) { bar = true; title = false; barIx = 1 + tab; return; }
        if (title) { // izquierda y derecha pasan de un titulo a otro sin bajar
            Row x = rows().get(0); x.focus = Math.max(0, Math.min(x.size() - 1, x.focus + dx));
            if (dy != 0) title = false;
            if (dy < 0) { bar = true; barIx = 1 + tab; }
            return;
        }
        Row x = rows().get(row);
        if (dx != 0) x.focus = Math.max(0, Math.min(x.size() - 1, x.focus + dx));
        if (dy < 0) { if (row == 0 && hasHero()) title = true; else if (row == 0) { bar = true; barIx = 1 + tab; } else row--; }
        if (dy > 0 && row < rows().size() - 1) {
            row++;
            if (tab == 3) rows().get(row).focus = Math.min(x.focus, rows().get(row).size() - 1);
        }
        if (dy < 0 && tab == 3 && !bar) rows().get(row).focus = x.focus;
    }
    private void click() {
        if (menu != null) { Runnable q = acts.get(menuIx); closeMenu(); q.run(); return; }
        if (moveApp != null) { endMove(); return; }
        if (bar) {
            switch (barIx) {
                case 0: a.accounts(); break;
                case 5: inputs(); break; case 6: a.ambient(); break; case 7: a.settings(); break; case 8: power(); break;
                default: if (!rows().isEmpty()) { bar = false; row = 0; }
            }
            return;
        }
        if (row >= rows().size()) return;
        if (title) { if (hero != null) info(hero); return; }
        Row x = rows().get(row);
        if (x.focus >= x.size()) return;
        if (x.kind == Row.APPS) a.open(x.apps.get(x.focus)); else a.open(x.cards.get(x.focus));
    }
    /** Pulsacion larga: opciones. */
    private void hold() {
        if (bar || menu != null || moveApp != null || row >= rows().size()) return;
        final Row x = rows().get(row); if (x.focus >= x.size()) return;
        if (x.kind == Row.APPS) {
            final App q = x.apps.get(x.focus); openMenu(q.label);
            if (q.input != null) { add("Reaplicar imagen", () -> a.refreshInput(q.input)); add("Ajustes de imagen", () -> { a.openInput(q.input); final int n = a.starts; postDelayed(() -> { if (!a.started && n == a.starts) KeyService.picture(a); }, 2500); }); add("Todas las entradas", this::inputs); return; }
            if (tab == 0) add("Mover", () -> { moveApp = q; });
            add(q.hidden ? "Mostrar en Inicio" : "Ocultar de Inicio", () -> { a.model.hide(q, !q.hidden); a.soon(0); });
            add("Información", () -> a.info(q));
            if (!q.system) add("Desinstalar", () -> a.uninstall(q));
        } else {
            info(x.cards.get(x.focus));
        }
    }
    /** Ficha con toda la informacion, sin entrar en la app. */
    private void info(final Card q) {
        openMenu(q.title); detail = q; dScroll = dTo = dMax = 0;
        add(!q.resume ? "Ver en " + q.app.label : q.progress > .01f ? "Reanudar" : "Ver", () -> a.open(q));
        add("Abrir " + q.app.label, () -> a.open(q.app));
        if (q.resume) add("Quitar de Seguir viendo", () -> { a.model.dismiss(q); a.soon(0); });
        else {
            add("No me interesa", () -> { a.model.reject(q); a.soon(0); });
            int n = a.model.unwantedCount(); if (n > 0) add("Recuperar ocultas (" + n + ")", () -> { a.model.restoreRejected(); a.soon(0); });
        }
    }
    /** Pide confirmacion, con "Cancelar" elegido. */
    private void power() { openMenu("¿Apagar la tele?"); add("Cancelar", () -> { }); add("Apagar del todo", () -> a.power(false)); add("Reiniciar", () -> a.power(true)); }
    private void inputs() {
        openMenu("Entradas");
        for (final App i : a.model.inputs(true)) add(i.label, () -> a.openInput(i.input));
        if (menu.isEmpty()) closeMenu();
    }
    private void openMenu(String s) { menu = new ArrayList<>(); acts = new ArrayList<>(); menuIx = 0; menuTitle = s; }
    private void add(String s, Runnable q) { menu.add(s); acts.add(q); }
    private void closeMenu() { detail = null; menu = null; acts = null; }
    private void endMove() { if (moveApp != null) { moveApp = null; a.model.saveOrder(rows().get(row).apps); a.soon(0); } }

    // ---- fondo
    private void pickHero() {
        Card n = null;
        if (hasHero() && (bar || row == 0)) { Row x = rows().get(0); if (x.focus < x.size()) n = x.cards.get(x.focus); }
        if (n != null && (hero == null || !hero.key.equals(n.key))) heroSince = SystemClock.uptimeMillis();
        if (n != null) hero = n; else if (!hasHero()) hero = null;
        pickBack();
    }
    private final Runnable late = () -> { pickBack(); invalidate(); };
    private void pickBack() {
        if (hero == null) { back = prev = null; return; }
        if (!bar && row > 0) { removeCallbacks(late); return; } // no se ve: al volver arriba se pide
        long w = heroSince + 250 - SystemClock.uptimeMillis(); // no descarga fondos mientras se pasa deprisa
        removeCallbacks(late);
        if (w > 0) { postDelayed(late, w); return; }
        Images.Img i = a.images.get(hero.image, 960, 540);
        if (i != null && i != back) { prev = back; back = i; backAt = SystemClock.uptimeMillis(); }
    }

    // ---- dibujo
    private float ease(float v, float to, float k) {
        float n = v + (to - v) * k;
        if (Math.abs(to - n) < .004f * Math.max(1, Math.abs(to) * .1f)) return to;
        moving = true; return n;
    }
    private float zoomOf(Object o, boolean f, float k) {
        Float v = zoom.get(o); float n = ease(v == null ? 0 : v, f ? 1 : 0, k);
        if (n == 0) zoom.remove(o); else zoom.put(o, n);
        return n;
    }
    private float rowH(Row x, float f, boolean hero0, float sc) {
        if (tab == 3) return x.title.isEmpty() ? 168 : 215;
        if (x.kind == Row.APPS) return x.title.isEmpty() ? 172 : 247;
        if (hero0) return 165 + 65 * sc;
        return 225 + 79 * f;
    }

    @Override protected void onDraw(Canvas c) {
        p.setAlpha(255); long now = SystemClock.uptimeMillis();
        float dt = Math.min(50, now - last); last = now;
        float k = 1 - (float) Math.exp(-dt / 75f), kz = 1 - (float) Math.exp(-dt / 60f);
        moving = false;
        c.save(); float s = getWidth() / 1280f; c.scale(s, s);
        c.drawColor(BG);
        if (detail != null) { drawDetail(c, k); c.restore(); if (moving) postInvalidateOnAnimation(); return; } // tapa todo lo demas
        List<Row> rs = rows(); boolean hh = hasHero();
        float top = hh ? 404 : 169;
        // posicion de cada fila
        float[] ys = new float[rs.size()], fz = new float[rs.size()];
        float y = top; float hs = hh ? zoomOf(TABS, !bar && row > 0, k) : 0, target = 0;
        for (int i = 0; i < rs.size(); i++) { fz[i] = zoomOf(rs.get(i), !bar && !title && i == row, k); ys[i] = y; y += rowH(rs.get(i), fz[i], hh && i == 0, hs); }
        if (!bar && row > 0 && row < rs.size()) { // destino con la fila ya abierta, para no perseguir un blanco movil
            float yy = top; for (int i = 0; i < row; i++) yy += rowH(rs.get(i), 0, hh && i == 0, 1);
            target = yy - 112;
        }
        scroll = ease(scroll, target, k);

        drawBack(c, now, hh ? 1 - hs : 0);
        if (hh && hs < 1) drawHero(c, 1 - hs);
        for (int i = 0; i < rs.size(); i++) {
            float yy = ys[i] - scroll;
            if (yy > 740 || yy < -320) continue;
            drawRow(c, rs.get(i), yy, !bar && !title && i == row, fz[i], hh && i == 0, k, kz);
        }
        if (rs.isEmpty()) text(c, loaded ? "Tus aplicaciones no ofrecen nada en este apartado" : "Cargando…", LEFT, 200, 24, DIM, reg, 1000);
        drawBar(c, -scroll);
        if (menu != null) drawMenu(c);
        if (moveApp != null) { p.setShader(null); p.setColor(0xF0303134); r.set(440, 640, 840, 696); c.drawRoundRect(r, 28, 28, p);
            center(c, "Izquierda y derecha para mover · OK para dejar", 640, 675, 17, TXT, reg, 380); }
        c.restore();
        if (moving) postInvalidateOnAnimation();
    }

    private void drawBack(Canvas c, long now, float al) {
        if (al <= 0 || back == null) { prev = null; return; }
        float f = Math.min(1, (now - backAt) / 350f); if (f < 1) moving = true; else prev = null;
        for (int i = 0; i < 2; i++) {
            Images.Img b = i == 0 ? prev : back; if (b == null) continue;
            p.setShader(null); p.setColor(0xFF000000); p.setAlpha((int) (225 * al * (i == 0 ? 1 : f)));
            r.set(0, 0, 1280, 720); c.drawBitmap(b.b, null, r, p);
        }
        p.setColor(0xFF000000); p.setAlpha((int) (255 * al));
        p.setShader(gLeft); c.drawRect(0, 0, 900, 720, p);
        p.setShader(gBottom); c.drawRect(0, 260, 1280, 720, p);
        p.setShader(null); p.setAlpha(255);
    }
    private String heroFor; private StaticLayout heroLay; // titulo largo ya compuesto
    private void drawHero(Canvas c, float al) {
        if (hero == null) return;
        c.save(); c.translate(0, -scroll);
        int A = (int) (255 * al) << 24;
        p.setAlpha((int) (255 * al)); r.set(LEFT, 192, LEFT + 32, 224); c.drawBitmap(hero.app.icon, null, r, p); p.setAlpha(255);
        text(c, hero.app.label, LEFT + 44, 215, 20, A | 0xE8EAED, med, 500);
        float bx = LEFT + 44 + t.measureText(hero.app.label) + 22; // boton del titulo
        t.setTextSize(16.5f); float bw = t.measureText("Más información") + 36;
        p.setColor(title ? 0xFFF1F3F4 : 0x3DFFFFFF); p.setAlpha((int) ((title ? 255 : 61) * al));
        r.set(bx, 189, bx + bw, 227); c.drawRoundRect(r, 19, 19, p); p.setAlpha(255);
        center(c, "Más información", bx + bw / 2, 214, 16.5f, A | (title ? 0x202124 : 0xE8EAED), med, 300);
        t.setTypeface(reg); t.setTextSize(58);
        float w = t.measureText(hero.title);
        if (w <= 760) text(c, hero.title, LEFT, 297, 58, A | 0xF1F5FF, reg, 760);
        else {
            if (!hero.title.equals(heroFor)) { heroFor = hero.title; TextPaint q = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG); q.setTypeface(reg); q.setTextSize(38);
                heroLay = StaticLayout.Builder.obtain(heroFor, 0, heroFor.length(), q, 720).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build(); }
            StaticLayout l = heroLay; l.getPaint().setColor(A | 0xF1F5FF);
            c.save(); c.translate(LEFT, 312 - l.getHeight()); l.draw(c); c.restore();
        }
        String hs = hero.why == null ? hero.sub : hero.sub == null || hero.sub.isEmpty() ? hero.why : hero.why + "  ·  " + hero.sub;
        if (hs != null) text(c, hs.replace('\n', ' '), LEFT, 351, 20, A | 0xDADCE0, reg, 760);
        c.restore();
    }

    private void drawRow(Canvas c, Row x, float y, boolean on, float f, boolean small, float k, float kz) {
        if (x.title.length() > 0) {
            float tx = LEFT;
            if (x.app != null) { p.setShader(null); p.setAlpha(255); r.set(LEFT, y - 14, LEFT + 28, y + 14); c.drawBitmap(x.app.icon, null, r, p); tx += 40; }
            text(c, x.title, tx, y + 8, 24, mix(DIM, TXT, f), reg, 1000);
        }
        boolean apps = x.kind == Row.APPS, wide = apps && tab == 3;
        float w = wide ? 204 : apps ? 100 : small ? 204 : 261, h = wide ? 115 : apps ? 100 : small ? 115 : 147, pitch = wide ? 230.5f : apps ? 121 : small ? 231 : 288;
        float cy = y + (small ? 32 : 47), n = x.size();
        if (x.title.isEmpty()) cy = y;
        // la seleccion se queda a la izquierda, como en Google TV
        float to = wide ? 0 : apps ? Math.max(0, x.focus - 8) * pitch : Math.min(x.focus, Math.max(0, n - 4)) * pitch;
        x.off = ease(x.off, to, k);
        for (int pass = 0; pass < 2; pass++) for (int i = 0; i < n; i++) {
            boolean sel = i == x.focus;
            if (sel != (pass == 1)) continue; // la elegida, encima
            float cx = LEFT + i * pitch - x.off;
            if (cx > 1300 || cx < -w - 40) continue;
            Object o = apps ? x.apps.get(i) : x.cards.get(i);
            // la misma caratula puede salir en dos filas: solo crece en la suya
            boolean fz = sel && on;
            float z = fz || (sel && f > 0) ? zoomOf(key(x, i), fz, kz) : zoomOf(key(x, i), false, kz);
            if (wide) drawBanner(c, (App) o, cx, cy, w, h, z);
            else if (apps) drawApp(c, (App) o, cx, cy, z, f); else drawCard(c, (Card) o, cx, cy, w, h, z, f, small, x.app == null);
        }
    }
    private final Map<Row, Object[]> keys = new WeakHashMap<>();
    private Object key(Row x, int i) {
        Object[] q = keys.get(x);
        if (q == null || q.length < x.size()) { q = new Object[x.size()]; for (int j = 0; j < q.length; j++) q[j] = new Object(); keys.put(x, q); }
        return q[i];
    }

    private void drawApp(Canvas c, App q, float x, float y, float z, float f) {
        float rad = 50 + 7 * z, mx = x + 50, my = y + 50;
        if (z > 0) { p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(0xFFDADCE0);
            p.setAlpha((int) (200 * z)); c.drawCircle(mx, my, rad + 4, p); p.setStyle(Paint.Style.FILL); }
        p.setShader(null); p.setColor(0xFF000000); p.setAlpha(q.hidden ? 90 : 255);
        r.set(mx - rad, my - rad, mx + rad, my + rad); c.drawBitmap(q.icon, null, r, p); p.setAlpha(255);
        float la = f;
        if (la > 0) center(c, q.label, mx, y + 132, 16, ((int) (255 * la) << 24) | (mix(DIM, TXT, z) & 0xFFFFFF), z > .5f ? med : reg, 116);
    }

    /** Aplicaciones: imagen apaisada; el nombre sale en la elegida, y siempre en las que no traen imagen propia. */
    private void drawBanner(Canvas c, App q, float x, float y, float w, float h, float z) {
        float dx = 8 * z, dy = dx * h / w;
        r.set(x - dx, y - dy, x + w + dx, y + h + dy);
        p.setShader(null); p.setColor(0xFF000000); p.setAlpha(q.hidden ? 90 : 255); c.drawBitmap(q.banner, null, r, p); p.setAlpha(255);
        if (z > 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(0xFFDADCE0); p.setAlpha((int) (210 * z));
            r2.set(r); r2.inset(-4, -4); c.drawRoundRect(r2, 18, 18, p); p.setStyle(Paint.Style.FILL); p.setAlpha(255); }
        float la = q.hasBanner ? z : 1;
        if (la > 0) center(c, q.label, x + w / 2, y + h + 31, 16, ((int) (255 * la) << 24) | (mix(DIM, TXT, z) & 0xFFFFFF), z > .5f ? med : reg, w);
    }

    private void drawCard(Canvas c, Card q, float x, float y, float w, float h, float z, float f, boolean small, boolean mixed) {
        float g = small ? 6 : 13; float dx = g * z, dy = dx * h / w;
        r.set(x - dx, y - dy, x + w + dx, y + h + dy);
        float rad = small ? 14 : 18;
        Images.Img i = a.images.get(q.image, 288, 162);
        if (i != null) {
            if (z > 0) { p.setShader(null); p.setColor(i.tint); p.setAlpha((int) (60 * z)); RectF o = r2; o.set(r); o.inset(-10, -10); c.drawRoundRect(o, rad + 10, rad + 10, p); }
            // se escala el lienzo y no el shader: tocar su matriz obliga a crearlo de nuevo en cada fotograma
            float sx = r.width() / i.b.getWidth(), sy = r.height() / i.b.getHeight();
            c.save(); c.translate(r.left, r.top); c.scale(sx, sy); r2.set(0, 0, i.b.getWidth(), i.b.getHeight());
            sh.setShader(i.s); c.drawRoundRect(r2, rad / sx, rad / sy, sh); c.restore();
        } else {
            p.setShader(null); p.setColor(0xFF2A2C30); c.drawRoundRect(r, rad, rad, p);
            center(c, q.title, r.centerX(), r.centerY() + 6, 16, DIM, reg, w - 24);
        }
        if (z > 0) { p.setShader(null); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(0xFFDADCE0); p.setAlpha((int) (210 * z));
            RectF o = r2; o.set(r); o.inset(-4, -4); c.drawRoundRect(o, rad + 4, rad + 4, p); p.setStyle(Paint.Style.FILL); p.setAlpha(255); }
        if (q.resume && !small) {
            p.setShader(null); p.setColor(0xB0202124); RectF o = r2; o.set(r.left + 13, r.bottom - 50, r.left + 118, r.bottom - 26);
            c.drawRoundRect(o, 8, 8, p); center(c, q.fresh ? "NUEVO" : q.progress > 0.01f ? "REANUDAR" : "SIGUIENTE", o.centerX(), o.centerY() + 5, 12, TXT, med, 100);
            if (q.progress >= 0) {
                p.setColor(0x80FFFFFF); o.set(r.left + 16, r.bottom - 19, r.right - 16, r.bottom - 14); c.drawRoundRect(o, 3, 3, p);
                p.setColor(0xFFFFFFFF); o.right = o.left + Math.max(3, o.width() * q.progress); c.drawRoundRect(o, 3, 3, p);
            }
        }
        if (mixed && q.app.icon != null) { // de que app es; en las filas de una sola app ya lo dice el titulo
            float d = small ? 28 : 32, bx = r.right - d - 11, by = r.bottom - d - (q.resume && !small ? 27 : 10); RectF o = r2;
            p.setShader(null); p.setColor(0xB0000000); c.drawCircle(bx + d / 2, by + d / 2, d / 2 + 2.5f, p);
            p.setColor(0xFFFFFFFF); o.set(bx, by, bx + d, by + d); c.drawBitmap(q.app.icon, null, o, p);
        }
        if (!small && z > 0.02f) {
            int A = (int) (255 * z) << 24;
            text(c, q.title, x, y + h + 32, 17, A | 0xE8EAED, med, w + 10);
            String s = q.resume ? q.fresh ? "Nuevo episodio" + (q.number > 0 ? " " + q.number : "") + "  ·  " + q.app.label : q.app.label : q.why != null ? q.why : q.sub;
            if (s != null) text(c, s.replace('\n', ' '), x, y + h + 56, 15, A | 0x9AA0A6, reg, w + 10);
        }
    }

    private void drawBar(Canvas c, float dy) {
        if (dy < -120) return;
        c.save(); c.translate(0, dy);
        p.setShader(null);
        // perfil
        p.setAlpha(255); if (avatar != null) { r.set(77, 46, 129, 98); c.drawBitmap(avatar, null, r, p); }
        else { p.setColor(0xFF5F6368); c.drawCircle(103, 72, 26, p); p.setColor(-1); icPerson.setBounds(87, 56, 119, 88); icPerson.draw(c); }
        barX[0] = 77; barW[0] = 52;
        if (bar && barIx == 0) { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(TXT); c.drawCircle(103, 72, 29, p); p.setStyle(Paint.Style.FILL); }
        // medidas
        t.setTypeface(med); t.setTextSize(20.5f);
        float x = 151;
        for (int i = 0; i < 4; i++) { barX[1 + i] = x; barW[1 + i] = t.measureText(TABS[i]) + 42; x += barW[1 + i]; }
        float end = x + 4;
        p.setColor(0x2EFFFFFF); r.set(147, 43, end, 102); c.drawRoundRect(r, 30, 30, p);
        float x2 = end + 16;
        r.set(x2, 43, x2 + 220, 102); c.drawRoundRect(r, 30, 30, p);
        for (int i = 0; i < 4; i++) { barX[5 + i] = x2 + 6 + i * 52; barW[5 + i] = 52; }
        for (int i = 1; i < NBAR; i++) {
            boolean f = bar && barIx == i, cur = i == 1 + tab;
            if (f || (cur && !bar) || cur) {
                p.setColor(f ? 0xFFF1F3F4 : cur && !bar ? 0xFFD3E3F5 : 0x40FFFFFF);
                r.set(barX[i], 48, barX[i] + barW[i], 97); c.drawRoundRect(r, 25, 25, p);
            }
            int col = f || (cur && !bar) ? 0xFF202124 : TXT;
            if (i >= 1 && i <= 4) center(c, TABS[i - 1], barX[i] + barW[i] / 2, 79, 20.5f, col, med, 300);
            else {
                Drawable d = i == 5 ? icInput : i == 6 ? icAmb : i == 7 ? icSet : icPow;
                int mx = (int) (barX[i] + barW[i] / 2); d.setTint(col); d.setBounds(mx - 12, 60, mx + 12, 84); d.draw(c);
            }
        }
        // reloj
        long min = System.currentTimeMillis() / 60000; if (min != hourAt) { hourAt = min; hour = clock.format(new Date()); } String h = hour;
        t.setTypeface(med); t.setTextSize(22); float gw = t.measureText("Google TV"), hw = t.measureText(h);
        text(c, "Google TV", 1202 - gw, 80, 22, 0xFFBDC1C6, med, 200);
        p.setColor(0xFFBDC1C6); c.drawRect(1202 - gw - 15, 64, 1202 - gw - 13, 81, p);
        float hx = 1202 - gw - 28 - hw; text(c, h, hx, 80, 22, 0xFFBDC1C6, med, 200);
        a.state.draw(c, p, r, hx - 32, 81, 0xFFBDC1C6);
        if (!a.state.on) { t.setTextSize(17); text(c, "Sin red", hx - 54 - t.measureText("Sin red"), 79, 17, 0xFFFDD663, med, 100); }
        c.restore();
    }

    private void drawDetail(Canvas c, float k) {
        Card q = detail;
        Images.Img i = a.images.get(q.image, 960, 540); if (i == null) i = a.images.get(q.image, 288, 162);
        p.setShader(null); p.setColor(0xFF000000);
        if (i != null) { p.setAlpha(150); r.set(0, 0, 1280, 720); c.drawBitmap(i.b, null, r, p); }
        p.setAlpha(255); p.setShader(gLeft); c.drawRect(0, 0, 900, 720, p); p.setShader(gBottom); c.drawRect(0, 260, 1280, 720, p); p.setShader(null);
        r.set(LEFT, 64, LEFT + 36, 100); c.drawBitmap(q.app.icon, null, r, p);
        text(c, q.app.label, LEFT + 50, 90, 21, TXT, med, 600);
        float y = 124;
        StaticLayout l = lay(0, q.title, 46, 0xFFF1F5FF, 1000, 2); c.save(); c.translate(LEFT, y); l.draw(c); c.restore(); y += l.getHeight() + 34;
        if (q.episode != null && !q.episode.isEmpty()) { text(c, q.episode, LEFT, y, 23, TXT, med, 1000); y += 36; }
        if (q.why != null) { text(c, q.why, LEFT, y, 20, 0xFF8AB4F8, med, 1000); y += 34; }
        if (!q.meta.isEmpty()) { text(c, q.meta, LEFT, y, 19, 0xFFBDC1C6, reg, 1000); y += 34; }
        if (q.resume && q.progress >= 0) {
            p.setColor(0x60FFFFFF); r.set(LEFT, y - 12, LEFT + 420, y - 7); c.drawRoundRect(r, 3, 3, p);
            p.setColor(0xFFFFFFFF); r.right = LEFT + Math.max(4, 420 * q.progress); c.drawRoundRect(r, 3, 3, p);
            text(c, Math.round(q.progress * 100) + " % visto", LEFT + 440, y - 3, 17, 0xFFBDC1C6, reg, 200); y += 24;
        }
        boolean none = q.desc == null || q.desc.trim().isEmpty(); y -= 6;
        l = lay(1, none ? "La aplicación no facilita descripción de este contenido." : q.desc.trim(), 22, none ? DIM : 0xFFDADCE0, 860, 200);
        float room = 600 - y; dMax = Math.max(0, l.getHeight() - room); dScroll = ease(dScroll, Math.min(dTo, dMax), k);
        c.save(); c.clipRect(0, y, 1280, y + room); c.translate(LEFT, y - dScroll); l.draw(c); c.restore();
        if (dMax > 0) { // barra: hay mas texto arriba o abajo
            float h = room * room / l.getHeight(); p.setColor(0x80FFFFFF);
            float t0 = y + (room - h) * dScroll / dMax; r.set(LEFT + 880, t0, LEFT + 884, t0 + h); c.drawRoundRect(r, 2, 2, p);
        }
        float x = LEFT;
        for (int n = 0; n < menu.size(); n++) {
            t.setTypeface(med); t.setTextSize(19); float w = t.measureText(menu.get(n)) + 56; boolean f = n == menuIx;
            p.setColor(f ? 0xFFF1F3F4 : 0x33FFFFFF); r.set(x, 624, x + w, 676); c.drawRoundRect(r, 26, 26, p);
            center(c, menu.get(n), x + w / 2, 657, 19, f ? 0xFF202124 : TXT, med, w); x += w + 16;
        }
    }
    private final StaticLayout[] lays = new StaticLayout[2]; private final String[] laid = new String[2]; // titulo y texto de la ficha, para no componerlos en cada fotograma
    private StaticLayout lay(int slot, String s, float size, int col, int w, int max) {
        if (s.equals(laid[slot])) return lays[slot]; laid[slot] = s;
        TextPaint q = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG); q.setTypeface(reg); q.setTextSize(size); q.setColor(col);
        return lays[slot] = StaticLayout.Builder.obtain(s, 0, s.length(), q, w).setMaxLines(max).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(4, 1).build();
    }

    private void drawMenu(Canvas c) {
        p.setShader(null); p.setColor(0x99000000); c.drawRect(0, 0, 1280, 720, p);
        float h = 90 + menu.size() * 56, y = Math.max(20, (720 - h) / 2);
        p.setColor(0xFF2A2C30); r.set(440, y, 840, y + h); c.drawRoundRect(r, 28, 28, p);
        text(c, menuTitle, 472, y + 48, 22, TXT, med, 336);
        for (int i = 0; i < menu.size(); i++) {
            float t0 = y + 70 + i * 56; boolean f = i == menuIx;
            if (f) { p.setColor(0xFFF1F3F4); r.set(456, t0, 824, t0 + 52); c.drawRoundRect(r, 26, 26, p); }
            text(c, menu.get(i), 480, t0 + 33, 19, f ? 0xFF202124 : TXT, reg, 320);
        }
    }

    private void text(Canvas c, String s, float x, float y, float size, int col, Typeface f, float max) {
        t.setTypeface(f); t.setTextSize(size); t.setColor(col); t.setTextAlign(Paint.Align.LEFT);
        if (t.measureText(s) > max) s = TextUtils.ellipsize(s, t, max, TextUtils.TruncateAt.END).toString();
        c.drawText(s, x, y, t);
    }
    private void center(Canvas c, String s, float x, float y, float size, int col, Typeface f, float max) {
        t.setTypeface(f); t.setTextSize(size); t.setColor(col);
        if (t.measureText(s) > max) s = TextUtils.ellipsize(s, t, max, TextUtils.TruncateAt.END).toString();
        t.setTextAlign(Paint.Align.CENTER); c.drawText(s, x, y, t); t.setTextAlign(Paint.Align.LEFT);
    }
    private static int mix(int a, int b, float f) {
        int o = 0; for (int s = 0; s < 32; s += 8) { int x = a >>> s & 255, y = b >>> s & 255; o |= Math.round(x + (y - x) * f) << s; } return o;
    }
}

package local.tv.home;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;
import java.net.Socket;

/** Modo espejo. Nada queda en marcha fuera de esta pantalla: al salir se retira el anuncio y se apaga lo encendido. */
public class MirrorActivity extends Activity implements SurfaceHolder.Callback {
    private static final int CHOOSE = 0, PREPARE = 1, WAIT = 2, JOIN = 3, PLAY = 4, FAIL = 5;
    static final String IOS = "com.homwee.multiscreenshare", IOS2 = "com.homwee.mmp.screenshare";
    private final Handler h = new Handler(Looper.getMainLooper());
    private int state = CHOOSE, ix; private String why = "", phone = "";
    private SurfaceView video; private Screen ui; private Surface surface; private Socket adb; private Miracast cast; private boolean over; private String peer; private volatile int gen, quit = -1; // quit: ultima sesion cancelada con Atras; gen: sesion actual; los avisos de una anterior no cuentan
    private final Runnable late = () -> fail("Nadie se ha conectado en 5 minutos");

    static volatile boolean open; // con el espejo abierto no hay salvapantallas
    @Override protected void onStart() { super.onStart(); open = true; }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout f = new FrameLayout(this); f.setBackgroundColor(0xFF000000);
        video = new SurfaceView(this); video.getHolder().addCallback(this); f.addView(video); f.addView(ui = new Screen(this)); setContentView(f); ui.requestFocus();
    }
    @Override public void surfaceCreated(SurfaceHolder s) { surface = s.getSurface(); }
    @Override public void surfaceChanged(SurfaceHolder s, int f, int w, int t) { }
    @Override public void surfaceDestroyed(SurfaceHolder s) { surface = null; }
    @Override protected void onStop() { super.onStop(); open = false; end(); finish(); }
    @Override protected void onDestroy() { end(); super.onDestroy(); }
    @Override public void onBackPressed() {
        if (state == CHOOSE || state == PLAY) { finish(); return; }
        quit = gen; end(); over = false; to(CHOOSE);
    }
    private void to(int s) { state = s; ui.setVisibility(s == PLAY ? View.INVISIBLE : View.VISIBLE); ui.t0 = SystemClock.uptimeMillis(); ui.invalidate(); }
    private void fail(String s) { if (over || state == FAIL) return; end(); why = s; to(FAIL); }
    private synchronized void end() {
        over = true; gen++; peer = null; gone = false; h.removeCallbacks(late);
        if (cast != null) { cast.stop(); cast = null; }
        final Socket a = adb; adb = null; if (a != null) new Thread(() -> { try { a.close(); } catch (Exception e) { } }).start();
    }

    // ---- Android: receptor propio
    /** Sesiones de Android sin terminar de apagarse; es de la app, no de la pantalla. */
    private static final java.util.concurrent.atomic.AtomicInteger live = new java.util.concurrent.atomic.AtomicInteger();
    private static String helper(Context c, String arg) { return "CLASSPATH=" + c.getApplicationInfo().sourceDir + " exec app_process / local.tv.home.P2pHelper" + arg; }
    private void android() {
        over = false; to(PREPARE); h.postDelayed(late, 300000);
        final Socket s = adb = new Socket(); final Context c = getApplicationContext(); live.incrementAndGet();
        new Thread(() -> {
            String err = "El receptor se ha cerrado";
            try { UpdateJob.stream(c, helper(c, ""), s, l -> h.post(() -> { if (adb == s) line(l); }), helper(c, " off")); }
            catch (Exception e) { if (!s.isClosed()) Log.w(Model.TAG, "espejo", e); err = "No se ha podido encender el receptor"; }
            finally { live.decrementAndGet(); }
            final String m = err; h.post(() -> helperGone(s, m));
        }, "espejo").start();
    }
    private boolean gone; // el movil conectado ha salido de la red de la tele
    /** Suelta la conexion con el movil sin dejar de anunciar la tele. */
    private void drop() { gen++; gone = false; peer = null; h.removeCallbacks(late); if (cast != null) { cast.stop(); cast = null; } }
    /** Sin adb no hay anuncio, pero si el movil sigue enviando no se corta: se espera a que deje de llegar. */
    private void helperGone(Socket s, String m) {
        if (adb != s) return;
        if (state == PLAY && cast != null && cast.alive()) h.postDelayed(() -> helperGone(s, m), 2000); else fail(m);
    }
    private void line(String l) {
        Log.i(Model.TAG, "espejo " + l); String[] p = l.split(" ", 4);
        switch (p[0]) {
            case "@READY": // sin moviles: si habia uno, se ha caido. Con la imagen puesta se espera a que vuelva o a que control() lo de por perdido
                gone = cast != null; if (gone && state == JOIN) { drop(); h.postDelayed(late, 300000); }
                if (state == PREPARE || state == JOIN) to(WAIT); break;
            case "@JOIN": phone = l.length() > 6 ? l.substring(6) : "tu móvil"; if (state != PLAY) to(JOIN); break;
            case "@CLIENT":
                if (gone) { // ha vuelto: la conexion anterior ya no sirve, y necesita un momento para soltar la pantalla
                    drop(); to(JOIN); final int n = gen; h.postDelayed(() -> { if (n == gen) line(l); }, 1500); return; }
                if (p.length < 3 || cast != null || p[1].equals(peer)) return;
                peer = p[1]; phone = p.length > 3 ? p[3] : "tu móvil"; to(JOIN); h.removeCallbacks(late);
                if (surface == null) { fail("No hay dónde mostrar la imagen"); return; }
                final int g = gen; cast = new Miracast(p[1], Integer.parseInt(p[2]), surface, new Miracast.Events() {
                    @Override public void playing() { h.post(() -> { if (g == gen) to(PLAY); }); }
                    @Override public void ended(String s) { h.post(() -> { if (g != gen) return; if ("fin".equals(s)) finish(); else fail("No se ha podido mostrar el móvil: " + s); }); } });
                cast.start(); break;
            case "@ERR": fail("La tele no ha podido anunciarse (" + (l.length() > 5 ? l.substring(5) : "") + ")"); break;
        }
    }

    // ---- iPhone: AirPlay de la app de la tele, encendida solo mientras se usa
    private void iphone() {
        over = false; to(PREPARE); final Context c = getApplicationContext(); final int g = gen;
        new Thread(() -> { String r; try { synchronized (UpdateJob.class) { // la marca y la orden, juntas: cleanup() no puede colarse en medio
                if (g != gen) return; c.getSharedPreferences("home", 0).edit().putBoolean("ios", true).commit();
                r = UpdateJob.shell(c, "pm enable " + IOS2 + "; pm enable " + IOS + "; sleep 1; am start -n " + IOS + "/.MainActivity", false);
                if (quit >= g) { iosOff(c); return; } } } catch (Exception e) { r = "Error " + e; }
            final String x = r; h.post(() -> { if (g == gen && x.contains("Error")) fail("No se ha podido abrir AirPlay"); }); }).start();
    }
    private static void iosOff(Context a) throws Exception {
        String r = UpdateJob.shell(a, "pm disable-user --user 0 " + IOS + "; pm disable-user --user 0 " + IOS2, false);
        Log.i(Model.TAG, "AirPlay apagado: " + r.replace('\n', ' ')); if (r.contains("disabled")) a.getSharedPreferences("home", 0).edit().remove("ios").commit();
    }
    /** Al volver a Inicio se apaga lo que encendio iphone(), o lo que quedara de android() o de adb si la app murio. Las esperas, fuera del hilo de la pantalla. */
    static void cleanup(Context c) {
        final Context a = c.getApplicationContext(); final SharedPreferences sp = a.getSharedPreferences("home", 0);
        if (!sp.getBoolean("ios", false) && !sp.contains("adb") && (live.get() > 0 || !sp.getBoolean("cast", false))) return;
        new Thread(() -> { try {
            synchronized (UpdateJob.class) { if (sp.getBoolean("ios", false)) iosOff(a); }
            synchronized (UpdateJob.STREAM) { // con el espejo en marcha no se toca; y si se abre ahora, espera a que esto acabe
                if (live.get() == 0 && sp.getBoolean("cast", false)) {
                    String r = UpdateJob.shell(a, helper(a, " off"), false); Log.i(Model.TAG, "espejo apagado: " + r.replace('\n', ' ')); if (r.contains("@OFF")) sp.edit().remove("cast").apply(); } }
            if (UpdateJob.left(a)) UpdateJob.shell(a, "true", false); // run() la cierra al acabar
        } catch (Exception e) { Log.w(Model.TAG, "espejo", e); } }).start();
    }

    final class Screen extends View {
        long t0; private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private final RectF r = new RectF();
        private final Typeface med = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        private final String[][] kinds = {{"Android y Samsung", "Smart View, Transmitir, Pantalla inalámbrica. Sin instalar nada"}, {"iPhone y iPad", "Duplicar pantalla (AirPlay)"}};
        Screen(Context c) { super(c); setFocusable(true); setFocusableInTouchMode(true); setDefaultFocusHighlightEnabled(false); }
        @Override public boolean onKeyDown(int k, KeyEvent e) {
            boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER;
            int was = ix; if (ok && e.getRepeatCount() == 0 && (state == CHOOSE || state == FAIL)) Sounds.ok(this);
            if (state == CHOOSE && k == KeyEvent.KEYCODE_DPAD_UP) ix = 0; else if (state == CHOOSE && k == KeyEvent.KEYCODE_DPAD_DOWN) ix = 1;
            else if (ok && e.getRepeatCount() == 0 && state == CHOOSE) { if (ix == 0) android(); else iphone(); }
            else if (ok && e.getRepeatCount() == 0 && state == FAIL) to(CHOOSE);
            else return super.onKeyDown(k, e);
            if (ix != was) Sounds.move(this, k);
            invalidate(); return true;
        }
        private void text(Canvas c, String s, float x, float y, float size, int col, boolean m) {
            p.setTypeface(m ? med : Typeface.DEFAULT); p.setTextSize(size); p.setColor(col); c.drawText(s, x, y, p);
        }
        @Override protected void onDraw(Canvas c) {
            float s = getWidth() / 1280f; c.scale(s, s); c.drawColor(0xFF111214);
            if (state == CHOOSE) {
                text(c, "Modo espejo", 160, 170, 46, 0xFFF1F3F4, true); text(c, "¿Qué móvil quieres ver en la tele?", 160, 214, 22, 0xFF9AA0A6, false);
                for (int i = 0; i < kinds.length; i++) { float y = 270 + i * 124; boolean f = i == ix;
                    p.setColor(f ? 0xFFF1F3F4 : 0xFF1E2023); r.set(160, y, 900, y + 104); c.drawRoundRect(r, 28, 28, p);
                    text(c, kinds[i][0], 196, y + 48, 27, f ? 0xFF202124 : 0xFFE8EAED, true); text(c, kinds[i][1], 196, y + 80, 18.5f, f ? 0xFF5F6368 : 0xFF9AA0A6, false); }
                return;
            }
            if (state == FAIL) {
                text(c, "No ha funcionado", 160, 250, 44, 0xFFF1F3F4, true); text(c, why, 160, 306, 23, 0xFFFDD663, false);
                text(c, "OK para volver a intentarlo  ·  Atrás para salir", 160, 366, 21, 0xFF9AA0A6, false); return;
            }
            long now = SystemClock.uptimeMillis();
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(7); p.setStrokeCap(Paint.Cap.ROUND); r.set(162, 116, 226, 180);
            p.setColor(0xFF303134); c.drawOval(r, p); p.setColor(0xFF8AB4F8); c.drawArc(r, now % 1200 * .3f, 90, false, p); p.setStyle(Paint.Style.FILL);
            String[] l; String head;
            if (state == PREPARE) { head = "Preparando…"; l = new String[]{"Encendiendo el receptor de la tele"}; }
            else if (state == JOIN) { head = "Conectando con " + phone + "…"; l = new String[]{"Si la tele pregunta, acepta con el mando", "Puede tardar unos segundos"}; }
            else { head = "Esperando a tu móvil"; l = new String[]{"1.  Enciende el Wi-Fi del móvil", "2.  Samsung: panel rápido  ›  Smart View", "     Otros: Ajustes  ›  Transmitir, o Pantalla inalámbrica", "3.  Elige  " + P2pHelper.NAME, "4.  Acepta la conexión en la tele con el mando"}; }
            text(c, head, 258, 164, 42, 0xFFF1F3F4, true);
            for (int i = 0; i < l.length; i++) text(c, l[i], 258, 236 + i * 46, 25, 0xFFBDC1C6, false);
            text(c, "Atrás para cancelar", 258, 640, 19, 0xFF9AA0A6, false);
            postInvalidateDelayed(33);
        }
    }
}

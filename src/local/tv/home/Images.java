package local.tv.home;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.LruCache;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Descarga, cache en disco (40 MB) y en memoria (RGB_565) de las caratulas. */
final class Images {
    static final long DISK = 40L << 20; static final int MAX = 6 << 20;
    static final class Img { Bitmap b; BitmapShader s; int tint; long at; }
    private final LruCache<String, Img> mem = new LruCache<String, Img>(12 << 20) {
        @Override protected int sizeOf(String k, Img v) { return v.b.getAllocationByteCount(); } };
    private final Set<String> busy = new HashSet<>();
    private final Map<String, Long> failed = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File dir; private final Context c; private final Runnable changed;
    private final LinkedBlockingDeque<Runnable> q = new LinkedBlockingDeque<Runnable>() { @Override public boolean offer(Runnable r) { return offerFirst(r); } };
    private static final int PENDING = 40; // mas de lo que cabe en pantalla; lo mas viejo ya paso
    private static final class Task implements Runnable { final String k; final Runnable r; Task(String k, Runnable r) { this.k = k; this.r = r; } @Override public void run() { r.run(); } }
    /** El ultimo pedido va primero: lo que se ve ahora importa mas que lo que ya paso. */
    private final ThreadPoolExecutor ex = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            q,
            r -> new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "img"));

    Images(Context c, Runnable changed) {
        this.c = c; this.changed = changed; ex.allowCoreThreadTimeOut(true);
        dir = new File(c.getCacheDir(), "img"); dir.mkdirs();
        ex.execute(this::prune);
    }

    /** Devuelve la imagen si esta en memoria; si no, la pide y avisa cuando llegue. */
    Img get(final String url, final int w, final int h) {
        if (paused || url == null || url.isEmpty()) return null;
        final String k = w + "|" + url;
        Img i = mem.get(k);
        if (i != null) return i;
        Long f = failed.get(k);
        if (f != null && SystemClock.elapsedRealtime() - f < 60000) return null;
        if (!busy.add(k)) return null;
        while (q.size() >= PENDING) { Runnable o = q.pollLast(); if (o instanceof Task) busy.remove(((Task) o).k); }
        final int g = gen;
        ex.execute(new Task(k, () -> {
            Img r = null; final boolean skipped = paused;
            try { if (!skipped) r = load(url, w, h); } catch (Throwable t) { android.util.Log.w(Model.TAG, "imagen " + Uri.parse(url).getHost() + " " + t); }
            final Img done = r;
            main.post(() -> {
                busy.remove(k); if (skipped && !paused) { changed.run(); return; } if (paused) return; // fuera de Inicio no se vuelve a llenar la memoria
                if (done != null) { done.at = SystemClock.uptimeMillis(); mem.put(k, done); failed.remove(k); }
                else if (g == gen) failed.put(k, SystemClock.elapsedRealtime());
                changed.run();
            });
        }));
        return null;
    }

    private volatile boolean paused;
    void pause() { paused = true; mem.evictAll(); }
    void resume() { paused = false; retry(); }
    void close() { pause(); ex.shutdownNow(); }
    private int gen; // un fallo de antes de recuperar la red no cuenta
    void retry() { gen++; failed.clear(); }

    private Img load(String url, int w, int h) throws Exception {
        byte[] d = null;
        for (String one : url.split(" ")) { // puede traer varias direcciones, por orden de preferencia
            for (String u : w > 600 ? big(one) : new String[]{one}) {
                try { d = bytes(u); if (d != null && u.startsWith(ART) && filler(u, d)) d = null; if (d != null) break; }
                catch (IOException e) { d = null; /* siguiente tamano o direccion */ }
            }
            if (d != null) break;
        }
        if (d == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(d, 0, d.length, o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = 1;
        while (o.outWidth / (o.inSampleSize * 2) >= w && o.outHeight / (o.inSampleSize * 2) >= h) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false; o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap s = BitmapFactory.decodeByteArray(d, 0, d.length, o);
        if (s == null) return null;
        float shape = s.getWidth() * (float) h / (s.getHeight() * (float) w);
        if (shape < .7f || shape > 1.43f) return img(whole(s, w, h)); // cartel vertical o banda ancha: recortado no se reconoceria
        // recorte centrado; YouTube entrega 4:3 con bandas y asi desaparecen
        float sc = Math.max(w / (float) s.getWidth(), h / (float) s.getHeight());
        int tw = w, th = h;
        if (sc > 1) { tw = Math.round(w / sc); th = Math.round(h / sc); sc = 1; }
        Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565);
        Matrix m = new Matrix(); m.setScale(sc, sc);
        m.postTranslate((tw - s.getWidth() * sc) / 2, (th - s.getHeight() * sc) / 2);
        new Canvas(b).drawBitmap(s, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        s.recycle(); return img(b);
    }
    /** La imagen entera sobre una copia difuminada de si misma; en los fondos va a la derecha, lejos del texto. */
    private static Bitmap whole(Bitmap s, int w, int h) {
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG); float sw = s.getWidth(), sh = s.getHeight(), k = Math.max(16 / sw, 9 / sh);
        Bitmap mid = Bitmap.createScaledBitmap(s, Math.max(1, Math.round(sw / 8)), Math.max(1, Math.round(sh / 8)), true), tiny = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888);
        new Canvas(tiny).drawBitmap(mid, null, new RectF(8 - sw * k / 2, 4.5f - sh * k / 2, 8 + sw * k / 2, 4.5f + sh * k / 2), p);
        for (int i = 0; i < 2; i++) { // cada ida y vuelta de tamano suaviza los cuadros
            Bitmap half = Bitmap.createScaledBitmap(tiny, 7, 4, true), up = Bitmap.createScaledBitmap(half, 32, 18, true); half.recycle(); tiny.recycle(); tiny = up; }
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565); Canvas c = new Canvas(b);
        c.drawBitmap(tiny, null, new RectF(0, 0, w, h), p); c.drawColor(0x66000000);
        float f = Math.min(w / sw, h / sh), x = (w - sw * f) * (w > 600 ? .92f : .5f), y = (h - sh * f) / 2;
        c.drawBitmap(s, null, new RectF(x, y, x + sw * f, y + sh * f), p);
        if (mid != s) mid.recycle(); tiny.recycle(); s.recycle(); return b;
    }
    private static Img img(Bitmap b) {
        Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
        Img i = new Img(); i.b = b; i.s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); i.tint = one.getPixel(0, 0) | 0xFF000000;
        b.prepareToDraw();
        return i;
    }

    /** Dibujo apaisado de cada serie en Crunchyroll. Las que no tienen devuelven un relleno naranja, el mismo que NO_ART. */
    private static final String ART = "https://imgsrv.crunchyroll.com/cdn-cgi/image/", NO_ART = "GRVD1337R";
    static String art(String id) { return ART + "fit=cover,format=jpeg,quality=85,width=600/keyart/" + id + "-backdrop_wide"; }

    private final Map<String, byte[]> fill = new ConcurrentHashMap<>(); // uno por tamano
    private boolean filler(String u, byte[] d) throws Exception {
        try { String k = u.replaceAll("/keyart/[A-Z0-9]+-", "/keyart/" + NO_ART + "-"); byte[] x = fill.get(k); if (x == null) fill.put(k, x = bytes(k)); return Arrays.equals(d, x); }
        catch (IOException e) { return false; } // sin poder comparar, vale la que hay
    }

    /** Versiones grandes para el fondo, con la original como reserva. */
    private static String[] big(String u) {
        if (u.contains("i.ytimg.com/")) { String hi = u.replaceAll("/[a-z0-9]*default\\.jpg.*", "/maxresdefault.jpg"); return hi.equals(u) ? new String[]{u} : new String[]{hi, u}; }
        if (u.startsWith(ART)) return new String[]{u.replace("width=600/", "width=1600/"), u};
        if (u.contains("/thumbnail/600x338/")) return new String[]{u.replace("/600x338/", "/1200x675/"), u};
        return new String[]{u};
    }

    private byte[] bytes(String u) throws Exception {
        Uri uri = Uri.parse(u); String sch = String.valueOf(uri.getScheme());
        if (sch.equals("content") || sch.equals("android.resource"))
            try (InputStream in = c.getContentResolver().openInputStream(uri)) { return in == null ? null : read(in); }
        if (sch.equals("http")) u = "https" + u.substring(4); else if (!sch.equals("https")) return null;
        StringBuilder n = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(u.getBytes("UTF-8"))) n.append(String.format("%02x", x));
        File f = new File(dir, n.toString());
        if (f.length() > 0) { f.setLastModified(System.currentTimeMillis()); try { byte[] d = java.nio.file.Files.readAllBytes(f.toPath()); if (image(d)) return d; f.delete(); } catch (IOException e) { /* borrada entre medias: se descarga */ } }
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(8000); h.setReadTimeout(10000);
        try {
            if (h.getResponseCode() != 200) throw new FileNotFoundException("" + h.getResponseCode());
            byte[] d; try (InputStream in = h.getInputStream()) { d = read(in); }
            if (!image(d)) throw new IOException("no es una imagen"); // una pagina de aviso no se guarda
            try { // "Borrar cache" en los ajustes se lleva tambien la carpeta; y sin poder guardar, la imagen se ve igual
                dir.mkdirs(); File t = File.createTempFile("img", ".tmp", dir);
                try (OutputStream o = new FileOutputStream(t)) { o.write(d); } catch (IOException e) { t.delete(); throw e; }
                if (!t.renameTo(f)) t.delete(); else if (saved.incrementAndGet() % 100 == 0) prune();
            } catch (IOException e) { android.util.Log.w(Model.TAG, "cache de imagenes", e); }
            return d;
        } finally { h.disconnect(); }
    }
    private static boolean image(byte[] d) { BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(d, 0, d.length, o); return o.outWidth > 0; }
    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384]; int n;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > MAX) throw new IOException("grande"); }
        return o.toByteArray();
    }
    private final java.util.concurrent.atomic.AtomicInteger saved = new java.util.concurrent.atomic.AtomicInteger();
    private synchronized void prune() {
        File[] l = dir.listFiles(); if (l == null) return;
        // las fechas se leen una vez: el otro hilo las cambia, y ordenar con valores que se mueven lanza una excepcion
        Map<File, Long> at = new HashMap<>(); for (File f : l) at.put(f, f.lastModified());
        Arrays.sort(l, (a, b) -> Long.compare(at.get(b), at.get(a)));
        long t = 0; for (File f : l) { t += f.length(); if (t > DISK || f.getName().endsWith(".tmp") && System.currentTimeMillis() - f.lastModified() > 600000) f.delete(); }
    }
}

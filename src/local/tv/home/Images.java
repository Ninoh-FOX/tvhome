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
    static final class Img { Bitmap b; int tint; long at; }
    private final LruCache<String, Img> mem = new LruCache<String, Img>(12 << 20) {
        @Override protected int sizeOf(String k, Img v) { return v.b.getAllocationByteCount(); } };
    private final Set<String> busy = new HashSet<>();
    private final Map<String, Long> failed = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File dir; private final Context c; private final Runnable changed;
    /** El ultimo pedido va primero: lo que se ve ahora importa mas que lo que ya paso. */
    private final ThreadPoolExecutor ex = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS,
            new LinkedBlockingDeque<Runnable>() { @Override public boolean offer(Runnable r) { return offerFirst(r); } },
            r -> new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "img"));

    Images(Context c, Runnable changed) {
        this.c = c; this.changed = changed; ex.allowCoreThreadTimeOut(true);
        dir = new File(c.getCacheDir(), "img"); dir.mkdirs();
        ex.execute(this::prune);
    }

    /** Devuelve la imagen si esta en memoria; si no, la pide y avisa cuando llegue. */
    Img get(final String url, final int w, final int h) {
        if (url == null || url.isEmpty()) return null;
        final String k = w + "|" + url;
        Img i = mem.get(k);
        if (i != null) return i;
        Long f = failed.get(k);
        if (f != null && SystemClock.elapsedRealtime() - f < 60000) return null;
        if (busy.add(k)) ex.execute(() -> {
            Img r = null;
            try { r = load(url, w, h); } catch (Throwable t) { android.util.Log.w(Model.TAG, "imagen " + Uri.parse(url).getHost() + " " + t); }
            final Img done = r;
            main.post(() -> {
                busy.remove(k);
                if (done != null) { done.at = SystemClock.uptimeMillis(); mem.put(k, done); failed.remove(k); }
                else failed.put(k, SystemClock.elapsedRealtime());
                changed.run();
            });
        });
        return null;
    }

    void trim(int bytes) { mem.trimToSize(bytes); }
    void retry() { failed.clear(); }

    private Img load(String url, int w, int h) throws Exception {
        byte[] d = null;
        for (String u : w > 600 ? big(url) : new String[]{url}) {
            try { d = bytes(u); if (d != null) break; } catch (FileNotFoundException e) { /* siguiente tamano */ }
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
        // recorte centrado; YouTube entrega 4:3 con bandas y asi desaparecen
        float sc = Math.max(w / (float) s.getWidth(), h / (float) s.getHeight());
        int tw = w, th = h;
        if (sc > 1) { tw = Math.round(w / sc); th = Math.round(h / sc); sc = 1; }
        Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565);
        Matrix m = new Matrix(); m.setScale(sc, sc);
        m.postTranslate((tw - s.getWidth() * sc) / 2, (th - s.getHeight() * sc) / 2);
        new Canvas(b).drawBitmap(s, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        s.recycle();
        Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
        Img i = new Img(); i.b = b; i.tint = one.getPixel(0, 0) | 0xFF000000;
        b.prepareToDraw();
        return i;
    }

    /** Versiones grandes para el fondo, con la original como reserva. */
    private static String[] big(String u) {
        if (u.contains("i.ytimg.com/")) return new String[]{u.replaceAll("/[a-z0-9]*default\\.jpg.*", "/maxresdefault.jpg"), u};
        if (u.contains("/thumbnail/600x338/")) return new String[]{u.replace("/600x338/", "/1200x675/"), u};
        return new String[]{u};
    }

    private byte[] bytes(String u) throws Exception {
        Uri uri = Uri.parse(u); String sch = String.valueOf(uri.getScheme());
        if (sch.equals("content") || sch.equals("android.resource"))
            try (InputStream in = c.getContentResolver().openInputStream(uri)) { return read(in); }
        if (sch.equals("http")) u = "https" + u.substring(4); else if (!sch.equals("https")) return null;
        StringBuilder n = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(u.getBytes("UTF-8"))) n.append(String.format("%02x", x));
        File f = new File(dir, n.toString());
        if (f.length() > 0) { f.setLastModified(System.currentTimeMillis()); try (InputStream in = new FileInputStream(f)) { return read(in); } }
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(8000); h.setReadTimeout(10000);
        try {
            if (h.getResponseCode() != 200) throw new FileNotFoundException("" + h.getResponseCode());
            byte[] d; try (InputStream in = h.getInputStream()) { d = read(in); }
            File t = File.createTempFile("img", ".tmp", dir);
            try (OutputStream o = new FileOutputStream(t)) { o.write(d); }
            if (!t.renameTo(f)) t.delete();
            return d;
        } finally { h.disconnect(); }
    }
    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384]; int n;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > MAX) throw new IOException("grande"); }
        return o.toByteArray();
    }
    private void prune() {
        File[] l = dir.listFiles(); if (l == null) return;
        Arrays.sort(l, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long t = 0; for (File f : l) { t += f.length(); if (t > DISK || f.getName().endsWith(".tmp")) f.delete(); }
    }
}

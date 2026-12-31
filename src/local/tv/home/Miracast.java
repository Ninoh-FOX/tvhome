package local.tv.home;

import android.media.*;
import android.util.Log;
import android.view.Surface;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Receptor Miracast: negocia por RTSP con el movil, que envia H.264 y sonido en MPEG-TS sobre RTP. */
final class Miracast {
    interface Events { void playing(); void ended(String why); }
    private static final int RTP = 19000;
    private final String host; private final int port; private final Surface surface; private final Events ev;
    private volatile boolean stop, shown; private volatile Socket sock; private volatile DatagramSocket udp; private volatile OutputStream out;
    private int cseq = 0; private final Map<Integer, String> sent = new java.util.concurrent.ConcurrentHashMap<>(); private volatile String url, session; private volatile long idrAt;
    private volatile long lastRtp; private static final int CHECK = 15000, PATIENCE = 75000;

    Miracast(String host, int port, Surface s, Events e) { this.host = host; this.port = port; surface = s; ev = e; }
    void start() { new Thread(this::control, "miracast").start(); }
    void stop() {
        stop = true; DatagramSocket u = udp; if (u != null) u.close(); // el puerto queda libre ya, aunque el movil no conteste a la despedida
        new Thread(() -> { try { if (session != null) request("TEARDOWN", url, "Session: " + session + "\r\n", ""); } catch (IOException e) { }
            close(); }).start();
    }
    private void close() { try { if (sock != null) sock.close(); } catch (IOException e) { } if (udp != null) udp.close(); }

    // ---- RTSP
    static final class Msg { String first; Map<String, String> head = new HashMap<>(); String body = ""; }
    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) { if (c < 0) throw new EOFException(); if (c != '\r') b.append((char) c); if (b.length() > 8192) throw new IOException("linea"); }
        return b.toString();
    }
    private static Msg read(InputStream in) throws IOException {
        Msg m = new Msg(); do m.first = line(in); while (m.first.isEmpty());
        for (String s; !(s = line(in)).isEmpty(); ) { int i = s.indexOf(':'); if (i > 0) m.head.put(s.substring(0, i).trim().toLowerCase(Locale.ROOT), s.substring(i + 1).trim()); }
        int n = 0; try { n = Integer.parseInt(m.head.getOrDefault("content-length", "0")); } catch (NumberFormatException e) { }
        if (n < 0 || n > 65536) throw new IOException("cuerpo " + n);
        byte[] b = new byte[n]; new DataInputStream(in).readFully(b); m.body = new String(b, "UTF-8"); return m;
    }
    private synchronized void write(String s) throws IOException { if (out == null) return; out.write(s.getBytes("UTF-8")); out.flush(); }
    private synchronized void request(String verb, String uri, String head, String body) throws IOException {
        int n = ++cseq; sent.put(n, verb);
        write(verb + " " + uri + " RTSP/1.0\r\nCSeq: " + n + "\r\n" + head
                + (body.isEmpty() ? "" : "Content-Type: text/parameters\r\nContent-Length: " + body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + "\r\n") + "\r\n" + body);
    }
    private void reply(Msg m, String head, String body) throws IOException {
        write("RTSP/1.0 200 OK\r\nCSeq: " + m.head.get("cseq") + "\r\n" + head
                + (body.isEmpty() ? "" : "Content-Type: text/parameters\r\nContent-Length: " + body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + "\r\n") + "\r\n" + body);
    }
    /** Lo que admite esta tele. 720p30/60, 1080p30 y 480p60. */
    private static String cap(String k) {
        switch (k) {
            case "wfd_video_formats": return "38 00 01 08 000000E1 00000000 00000000 00 0000 0000 00 none none, 02 08 000000E1 00000000 00000000 00 0000 0000 00 none none";
            case "wfd_audio_codecs": return "LPCM 00000002 00";
            case "wfd_client_rtp_ports": return "RTP/AVP/UDP;unicast " + RTP + " 0 mode=play";
            case "wfd_connector_type": return "05";
            case "wfd_idr_request_capability": return "1";
            default: return "none";
        }
    }
    private void control() {
        String why = null; Thread rx = null;
        try {
            for (int i = 0; sock == null; i++) {
                if (stop) return;
                Socket s = new Socket();
                try { s.connect(new InetSocketAddress(host, port), 2000); sock = s; }
                catch (IOException e) { s.close(); if (stop || i > 14) throw new IOException("el móvil no responde"); Thread.sleep(500); }
            }
            if (stop) { close(); return; }
            sock.setTcpNoDelay(true); sock.setSoTimeout(CHECK);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream()); out = sock.getOutputStream();
            DatagramSocket u = new DatagramSocket(null); udp = u; u.bind(new InetSocketAddress(RTP)); udp.setReceiveBufferSize(2 << 20); udp.setSoTimeout(500);
            rx = new Thread(this::receive, "miracast-rtp"); rx.setPriority(Thread.MAX_PRIORITY); rx.start();
            int quiet = 0;
            while (!stop) {
                // El silencio entre mensajes no es un corte: si llega video se sigue, y si no, se pregunta al movil antes de rendirse
                in.mark(1);
                try { if (in.read() < 0) throw new EOFException(); }
                catch (SocketTimeoutException e) {
                    if (session != null && alive()) { quiet = 0; continue; }
                    if ((quiet += CHECK) >= PATIENCE) throw e;
                    if (session != null) request("OPTIONS", "*", "Require: org.wfa.wfd1.0\r\n", "");
                    continue;
                }
                in.reset(); quiet = 0; sock.setSoTimeout(PATIENCE); // un mensaje a medias no se puede retomar: se espera entero
                Msg m = read(in); sock.setSoTimeout(CHECK); if (!m.first.startsWith("RTSP/1.0 200")) Log.i(Model.TAG, "wfd < " + m.first + " | " + m.body.trim().replace("\r\n", " / "));
                if (m.first.startsWith("RTSP/")) answer(m); else if (!handle(m)) { why = "fin"; break; }
            }
        } catch (SocketTimeoutException e) { why = "se ha perdido la conexión"; }
        catch (EOFException e) { why = shown ? "fin" : "el móvil ha cancelado"; Log.i(Model.TAG, "wfd: el móvil ha cerrado la conexión"); }
        catch (Exception e) { why = shown ? "fin" : String.valueOf(e.getMessage()); if (!stop) Log.w(Model.TAG, "wfd", e); }
        boolean asked = stop; stop = true; close(); Log.i(Model.TAG, "wfd control: " + (asked ? "cerrado desde la tele" : why));
        if (rx != null) try { rx.join(3000); } catch (InterruptedException e) { }
        if (!asked) ev.ended(why);
    }
    /** Ha llegado imagen o sonido en los ultimos segundos. */
    boolean alive() { long l = lastRtp; return l != 0 && System.nanoTime() - l < 5_000_000_000L; }
    private void answer(Msg m) throws IOException {
        int n = -1; try { n = Integer.parseInt(m.head.getOrDefault("cseq", "-1")); } catch (NumberFormatException e) { }
        String verb = sent.remove(n); if (verb == null) return;
        if (!m.first.contains(" 200")) { if (verb.equals("SETUP") || verb.equals("PLAY")) throw new IOException("el móvil rechaza " + verb); return; }
        if (verb.equals("SETUP")) { session = m.head.getOrDefault("session", "").split(";")[0].trim(); request("PLAY", url, "Session: " + session + "\r\n", ""); }
    }
    private boolean handle(Msg m) throws IOException {
        String verb = m.first.split(" ")[0];
        if (verb.equals("OPTIONS")) {
            reply(m, "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n", "");
            request("OPTIONS", "*", "Require: org.wfa.wfd1.0\r\n", "");
        } else if (verb.equals("GET_PARAMETER")) {
            StringBuilder b = new StringBuilder();
            for (String k : m.body.split("\r?\n")) { k = k.trim(); if (!k.isEmpty()) b.append(k).append(": ").append(cap(k)).append("\r\n"); }
            reply(m, "", b.toString());
        } else if (verb.equals("SET_PARAMETER")) {
            String trig = null;
            for (String s : m.body.split("\r?\n")) { int i = s.indexOf(':'); if (i < 0) continue; String k = s.substring(0, i).trim(), v = s.substring(i + 1).trim();
                if (k.equals("wfd_presentation_URL")) url = v.split(" ")[0]; else if (k.equals("wfd_trigger_method")) trig = v; }
            reply(m, "", "");
            if (url == null || !url.startsWith("rtsp://")) url = "rtsp://" + host + "/wfd1.0/streamid=0";
            if ("SETUP".equals(trig)) request("SETUP", url, "Transport: RTP/AVP/UDP;unicast;client_port=" + RTP + "\r\n", "");
            else if ("PLAY".equals(trig) || "PAUSE".equals(trig)) request(trig, url, "Session: " + session + "\r\n", "");
            else if ("TEARDOWN".equals(trig)) { request("TEARDOWN", url, "Session: " + session + "\r\n", ""); return false; }
        } else { reply(m, "", ""); if (verb.equals("TEARDOWN")) return false; }
        return true;
    }
    /** Pide una imagen completa cuando se pierden datos, como mucho una vez por segundo. */
    private void refresh() {
        long now = System.currentTimeMillis(); if (now - idrAt < 1000 || session == null) return; idrAt = now;
        new Thread(() -> { try { request("SET_PARAMETER", "rtsp://localhost/wfd1.0", "Session: " + session + "\r\n", "wfd_idr_request\r\n"); } catch (IOException e) { } }).start();
    }

    // ---- RTP y MPEG-TS
    private final byte[][] wait = new byte[128][]; private final long[] came = new long[128]; private int next = -1, held;
    private static final long GAP = 35_000_000L; // lo que se espera un paquete que falta
    private void receive() {
        byte[] b = new byte[65536]; DatagramPacket p = new DatagramPacket(b, b.length); boolean waiting = false;
        try {
            while (!stop) {
                if (held > 0) expire(System.nanoTime());
                if (waiting != held > 0) udp.setSoTimeout((waiting = held > 0) ? 10 : 500);
                p.setLength(b.length);
                try { udp.receive(p); } catch (SocketTimeoutException e) { continue; }
                int n = p.getLength(); if (n < 13 || (b[0] & 0xC0) != 0x80 || (b[1] & 0x7F) != 33) continue;
                int seq = (b[2] & 255) << 8 | b[3] & 255, off = 12 + (b[0] & 15) * 4;
                if ((b[0] & 16) != 0 && n > off + 4) off += 4 + ((b[off + 2] & 255) << 8 | b[off + 3] & 255) * 4;
                if (off >= n) continue;
                packet(b, off, n, seq, lastRtp = System.nanoTime());
            }
        } catch (IOException | RuntimeException e) { if (!stop) { Log.w(Model.TAG, "rtp", e); close(); } } // sin recepcion no hay espejo: control() termina y avisa
        finally { release(); }
    }
    void packet(byte[] b, int off, int n, int seq, long now) {
        if (next < 0) next = seq;
        int d = (short) (seq - next);
        if (d < 0 && d > -1000) return; // repetido o tarde; mas atras es que el movil ha vuelto a numerar
        if (d < 0 || d >= 128) { Arrays.fill(wait, null); held = 0; next = seq; d = 0; lost(); }
        if (d == 0) { ts(b, off, n); next = next + 1 & 65535; drain(); }
        else if (wait[seq & 127] == null) { held++; came[seq & 127] = now; wait[seq & 127] = Arrays.copyOfRange(b, off, n); expire(now); }
    }
    /** Da por perdido cada hueco cuando vence su propia espera o si ya hay demasiado detras. */
    void expire(long now) {
        while (held > 0) {
            int k = next; while (wait[k & 127] == null) k = k + 1 & 65535;
            if (held <= 24 && now - came[k & 127] < GAP) return;
            next = k; lost(); drain();
        }
    }
    private void drain() { for (byte[] w; (w = wait[next & 127]) != null; next = next + 1 & 65535) { wait[next & 127] = null; held--; ts(w, 0, w.length); } }
    private int lost, busy;
    private void lost() { lost++; video.n = audio.n = 0; video.on = audio.on = false; refresh(); }

    static final class Pes { byte[] b = new byte[1 << 18]; int n, pid = -1, want; boolean on; }
    private final Pes video = new Pes(), audio = new Pes(); private int pmt = -1, audioType;
    private void ts(byte[] b, int i, int end) {
        for (; i + 188 <= end; i += 188) {
            if (b[i] != 0x47) return;
            boolean first = (b[i + 1] & 0x40) != 0; int pid = (b[i + 1] & 0x1F) << 8 | b[i + 2] & 255, af = b[i + 3] >> 4 & 3, o = i + 4, e = i + 188;
            if ((af & 1) == 0) continue; if ((af & 2) != 0) o += 1 + (b[o] & 255); if (o >= e) continue;
            if (pid == 0 && first) { int a = o + 1 + (b[o] & 255); if (a + 8 > e || b[a] != 0) continue;
                int z = Math.min(e, a + 3 + ((b[a + 1] & 15) << 8 | b[a + 2] & 255) - 4); for (int t = a + 8; t + 4 <= z; t += 4) if (((b[t] & 255) << 8 | b[t + 1] & 255) != 0) { pmt = (b[t + 2] & 0x1F) << 8 | b[t + 3] & 255; break; } }
            else if (pid == pmt && first) table(b, o + 1 + (b[o] & 255), e);
            else if (pid == video.pid) pes(video, b, o, e, first);
            else if (pid == audio.pid) pes(audio, b, o, e, first);
        }
    }
    private void table(byte[] b, int t, int e) {
        if (t + 12 > e || b[t] != 2) return;
        int stopAt = Math.min(e, t + 3 + ((b[t + 1] & 15) << 8 | b[t + 2] & 255) - 4), o = t + 12 + ((b[t + 10] & 15) << 8 | b[t + 11] & 255);
        for (; o + 5 <= stopAt; o += 5 + ((b[o + 3] & 15) << 8 | b[o + 4] & 255)) {
            int type = b[o] & 255, pid = (b[o + 1] & 0x1F) << 8 | b[o + 2] & 255;
            if (type == 0x1B) video.pid = pid; else if (type == 0x83 || type == 0x0F) { audio.pid = pid; audioType = type; }
        }
    }
    private void pes(Pes p, byte[] b, int o, int e, boolean first) {
        if (first) { flush(p); p.on = true; p.want = e - o > 6 ? (b[o + 4] & 255) << 8 | b[o + 5] & 255 : 0; if (p.want > 0) p.want += 6; }
        if (!p.on) return;
        int n = e - o; if (p.n + n > p.b.length) { if (p.b.length >= 4 << 20) { p.n = 0; p.on = false; return; } p.b = Arrays.copyOf(p.b, p.b.length * 2); }
        System.arraycopy(b, o, p.b, p.n, n); p.n += n;
        if (p.want > 0 && p.n >= p.want) flush(p);
    }
    private void flush(Pes p) {
        int n = p.n; p.n = 0; boolean on = p.on; p.on = false;
        if (!on || n < 10 || p.b[0] != 0 || p.b[1] != 0 || p.b[2] != 1) return;
        int o = 9 + (p.b[8] & 255); if (p.want > 0) n = Math.min(n, p.want); if (o >= n) return;
        try { if (p == video) later(p.b, o, n - o); else sound(p.b, o, n - o); } catch (RuntimeException | IOException e) { Log.w(Model.TAG, "sonido", e); if (p == audio) dropAudio(); }
    }

    // ---- espera comun
    // La tele reparte una sola radio entre el router y el movil, y los datos llegan a tirones. El sonido guarda un colchon
    // de "cushion" ms, que crece si aun asi se corta, y la imagen se retrasa lo mismo para que vayan a la par.
    private volatile int cushion = 240; private static final int MAX_CUSHION = 400;
    private static final class Frame { byte[] b = new byte[1 << 16]; int n; long due; }
    private final java.util.concurrent.ArrayBlockingQueue<Frame> free = new java.util.concurrent.ArrayBlockingQueue<>(32); // para no crear una matriz por fotograma
    private final java.util.concurrent.LinkedBlockingDeque<Frame> queue = new java.util.concurrent.LinkedBlockingDeque<>();
    private long base = Long.MIN_VALUE; private Thread show;
    /** Hora de llegada sin tirones: la menor diferencia vista entre el reloj de la tele y la marca de tiempo del movil. */
    private long smooth(byte[] b, long now) {
        if ((b[7] & 0x80) == 0 || (b[8] & 255) < 5) return now;
        long pts = ((b[9] & 14L) << 29 | (b[10] & 255L) << 22 | (b[11] & 254L) << 14 | (b[12] & 255L) << 7 | (b[13] & 254L) >> 1) * 100 / 9, d = now - pts;
        if (base == Long.MIN_VALUE || Math.abs(d - base) > 1000000) base = d; else base = Math.min(base + 20, d);
        return pts + base;
    }
    private void later(byte[] b, int o, int n) {
        Frame f = free.poll(); if (f == null) f = new Frame(); f.due = smooth(b, System.nanoTime() / 1000) + cushion * 1000L; if (f.b.length < n) f.b = new byte[n + n / 4]; System.arraycopy(b, o, f.b, 0, n); f.n = n;
        if (queue.size() > 120) { queue.clear(); refresh(); }
        queue.add(f);
        if (show == null) { show = new Thread(this::show, "miracast-imagen"); show.setPriority(Thread.MAX_PRIORITY); show.start(); }
    }
    private void show() {
        try {
            while (!stop) {
                Frame f = queue.poll(5, java.util.concurrent.TimeUnit.MILLISECONDS);
                try {
                    if (f != null) {
                        for (long w; !stop && (w = f.due - System.nanoTime() / 1000) > 0; ) if (ready) paint(Math.min(10000, w)); else Thread.sleep(Math.min(5, w / 1000 + 1)); // la espera acaba en cuanto hay imagen
                        if (!stop) frame(f.b, 0, f.n);
                        free.offer(f);
                    }
                    if (ready) paint(0);
                } catch (RuntimeException | IOException e) { if (!stop) Log.w(Model.TAG, "imagen", e); dropVideo(); } // al salir, la superficie puede desaparecer antes
            }
        } catch (InterruptedException e) { }
        finally { dropVideo(); }
    }

    // ---- imagen
    private MediaCodec vc; private boolean ready; private final MediaCodec.BufferInfo vi = new MediaCodec.BufferInfo(); private int frames;
    private static boolean has(byte[] b, int o, int n, int type) {
        for (int i = o; i + 3 < o + n && i < o + 4096; i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && (b[i + 3] & 31) == type) return true;
        return false;
    }
    private void frame(byte[] b, int o, int n) throws IOException {
        if (!ready) {
            if (!has(b, o, n, 7)) { refresh(); return; }
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", 1920, 1080);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 << 20); f.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (android.os.Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            vc = MediaCodec.createDecoderByType("video/avc"); vc.configure(f, surface, null, 0); vc.start(); ready = true;
        }
        paint(0); int i = vc.dequeueInputBuffer(10000); if (i < 0) { paint(0); i = vc.dequeueInputBuffer(10000); } // con la salida llena no acepta mas
        if (i >= 0) { ByteBuffer q = vc.getInputBuffer(i); q.clear(); if (n > q.remaining()) { vc.queueInputBuffer(i, 0, 0, 0, 0); return; } q.put(b, o, n); vc.queueInputBuffer(i, 0, n, System.nanoTime() / 1000, 0); }
        else { busy++; refresh(); }
    }
    private void paint(long us) {
        for (int x; (x = vc.dequeueOutputBuffer(vi, us)) != MediaCodec.INFO_TRY_AGAIN_LATER; us = 0) if (x >= 0) {
            vc.releaseOutputBuffer(x, true); frames++;
            if (!shown) { shown = true; Log.i(Model.TAG, "wfd imagen " + vc.getOutputFormat()); ev.playing(); }
        }
    }
    private void dropVideo() { ready = false; if (vc != null) { try { vc.release(); } catch (Exception e) { } vc = null; } }

    // ---- sonido
    private AudioTrack at; private MediaCodec ac; private final MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
    private int peak, pcm, soundLog;
    /** Volumen maximo recibido, para distinguir en el registro un movil que envia silencio de un fallo de la tele. */
    private void level(ByteBuffer q, int o, int n) {
        for (int i = o + 1; i < o + n; i += 32) peak = Math.max(peak, Math.abs((int) q.get(i))); // byte alto de una muestra de cada 16
        pcm += n; if (pcm >= 192000 * 10 && soundLog < 60) { soundLog++; Log.i(Model.TAG, "wfd sonido tipo " + Integer.toHexString(audioType) + ", pico " + peak + "/128, cortes " + cuts + ", colchon " + cushion + " ms"); pcm = peak = 0; }
    }
    private long written; private boolean playing, skip; private int cuts;
    /** Suena solo con el colchon lleno; si se vacia, espera a llenarlo otra vez en vez de seguir a trompicones. */
    private void play(ByteBuffer q, int n) {
        level(q, q.position(), n);
        int have = (int) ((written - (at.getPlaybackHeadPosition() & 0xFFFFFFFFL)) / 48); // ms sin sonar
        if (playing && have <= 0) { playing = false; at.pause(); cuts++; cushion = Math.min(MAX_CUSHION, cushion + 40); }
        // demasiado retraso acumulado: se descarta hasta volver al colchon
        if (have > cushion + 200) skip = true; else if (have <= cushion) skip = false;
        if (skip) return;
        int w = at.write(q, n, AudioTrack.WRITE_NON_BLOCKING); if (w > 0) { written += w / 4; have += w / 192; }
        if (!playing && have >= cushion) { at.play(); playing = true; }
    }
    private void sound(byte[] b, int o, int n) throws IOException {
        if (at == null) {
            int min = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            at = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(Math.max(min, 48 * 4 * (MAX_CUSHION + 300))).build();
            if (android.os.Build.VERSION.SDK_INT >= 31) at.setStartThresholdInFrames(1); // si no, espera a tener lleno todo el bufer
        }
        if (audioType == 0x83) { // LPCM: cabecera de 4 bytes y muestras al reves
            o += 4; n = (n - 4) & ~3; if (n <= 0) return;
            for (int i = o; i < o + n; i += 2) { byte x = b[i]; b[i] = b[i + 1]; b[i + 1] = x; }
            play(ByteBuffer.wrap(b, o, n), n); return;
        }
        if (ac == null) {
            MediaFormat f = MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 2); f.setInteger(MediaFormat.KEY_IS_ADTS, 1);
            f.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{0x11, (byte) 0x90}));
            ac = MediaCodec.createDecoderByType("audio/mp4a-latm"); ac.configure(f, null, null, 0); ac.start();
        }
        for (int e = o + n; o + 7 < e && (b[o] & 255) == 0xFF; ) { // un PES puede traer varias tramas ADTS
            int len = (b[o + 3] & 3) << 11 | (b[o + 4] & 255) << 3 | (b[o + 5] & 255) >> 5; if (len < 7 || o + len > e) break;
            int i = ac.dequeueInputBuffer(5000); if (i >= 0) { ByteBuffer q = ac.getInputBuffer(i); q.clear(); q.put(b, o, len); ac.queueInputBuffer(i, 0, len, System.nanoTime() / 1000, 0); }
            o += len;
        }
        for (int x; (x = ac.dequeueOutputBuffer(ai, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) if (x >= 0) { ByteBuffer q = ac.getOutputBuffer(x); play(q, ai.size); ac.releaseOutputBuffer(x, false); }
    }
    private void dropAudio() {
        if (ac != null) { try { ac.release(); } catch (Exception e) { } ac = null; }
        if (at != null) { try { at.release(); } catch (Exception e) { } at = null; } playing = skip = false; written = 0;
    }
    private void release() {
        if (show != null) try { show.join(1000); } catch (InterruptedException e) { }
        Log.i(Model.TAG, "wfd fin, cortes de sonido " + cuts + ", colchon " + cushion + " ms, imagenes " + frames + ", cortes de red " + lost + ", decodificador ocupado " + busy);
        dropAudio();
    }
}

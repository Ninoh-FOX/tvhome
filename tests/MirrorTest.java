package local.tv.home;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;

public class MirrorTest {
    static int value(Miracast m, String field) throws Exception {
        java.lang.reflect.Field f = Miracast.class.getDeclaredField(field);
        f.setAccessible(true);
        return f.getInt(m);
    }
    static void packets() throws Exception {
        Miracast m = new Miracast("", 0, null, null);
        byte[] b = new byte[188];
        m.packet(b, 0, b.length, 65534, 1);
        m.packet(b, 0, b.length, 0, 2);
        m.packet(b, 0, b.length, 0, 3);
        assert value(m, "held") == 1;
        m.packet(b, 0, b.length, 65535, 4);
        assert value(m, "next") == 1 && value(m, "lost") == 0;
        m.packet(b, 0, b.length, 2, 5);
        m.packet(b, 0, b.length, 4, 6);
        m.expire(35_000_004);
        assert value(m, "held") == 2;
        m.expire(35_000_005); // cada hueco tiene su propia espera
        assert value(m, "next") == 3 && value(m, "lost") == 1;
        m.expire(35_000_006);
        assert value(m, "next") == 5 && value(m, "lost") == 2;
        assert !m.alive();
    }

    public static void main(String[] args) throws Exception {
        packets();
        System.out.println("RTP OK");
        if (args.length == 0) return;
        session(args[0]);
        System.out.println("RTSP " + args[0] + " OK");
    }
    /** video: llegan datos sin mensajes. quieta: a los 5 s no llega nada, pero el movil contesta. muda: ni eso, y debe cortarse. */
    static void session(String mode) throws Exception {
        InetAddress ip = InetAddress.getByName("127.0.0.1");
        CompletableFuture<String> end = new CompletableFuture<>();
        try (ServerSocket server = new ServerSocket(0, 1, ip); DatagramSocket udp = new DatagramSocket(0, ip)) {
            server.setSoTimeout(5000);
            Miracast m = new Miracast(ip.getHostAddress(), server.getLocalPort(), null, new Miracast.Events() {
                public void playing() { throw new AssertionError(); }
                public void ended(String s) { end.complete(s); }
            });
            m.start();
            try (Socket s = server.accept()) {
                s.setSoTimeout(5000);
                PrintWriter w = new PrintWriter(s.getOutputStream(), true);
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream()));
                String body = "wfd_trigger_method: SETUP\r\n";
                w.printf("SET_PARAMETER * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: %d\r\n\r\n%s", body.length(), body);
                message(r, "RTSP/1.0 200");
                message(r, "SETUP");
                w.printf("RTSP/1.0 200 OK\r\nCSeq: 1\r\nSession: test\r\n\r\n");
                message(r, "PLAY");
                w.printf("RTSP/1.0 200 OK\r\nCSeq: 2\r\n\r\n");
                byte[] b = new byte[200];
                b[0] = (byte) 128; b[1] = 33; b[12] = 0x47; b[13] = 31; b[14] = -1; b[15] = 16;
                int cseq = 3, last = mode.equals("muda") ? 100 : 95;
                for (int i = 0; i < last && !end.isDone(); i++) {
                    b[3] = (byte) i;
                    if (mode.equals("video") || i < 5) udp.send(new DatagramPacket(b, b.length, ip, 19000));
                    if (mode.equals("quieta") && r.ready()) { message(r, "OPTIONS"); w.printf("RTSP/1.0 200 OK\r\nCSeq: %d\r\n\r\n", cseq++); }
                    Thread.sleep(1000);
                }
                if (mode.equals("muda")) { assert end.isDone() && end.get().contains("perdido"); return; }
                assert !end.isDone();
                while (r.ready()) message(r, "OPTIONS");
                w.printf("TEARDOWN * RTSP/1.0\r\nCSeq: 3\r\n\r\n");
                message(r, "RTSP/1.0 200");
                assert "fin".equals(end.get(5, TimeUnit.SECONDS));
            } finally { m.stop(); }
        }
    }
    static void message(BufferedReader r, String prefix) throws IOException {
        String line = r.readLine();
        if (line == null || !line.startsWith(prefix)) throw new IOException("Esperaba " + prefix + ", llegó " + line);
        while (!r.readLine().isEmpty()) { }
    }
}

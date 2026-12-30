package local.tv.home;

import java.io.*;
import java.net.*;
import java.nio.*;

/** Cliente adb minimo, solo contra 127.0.0.1. */
final class AdbClient {
    static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257;

    static final class Msg { int cmd, a0, a1; byte[] data; }

    static void send(OutputStream o, int cmd, int a0, int a1, byte[] d) throws IOException {
        int sum = 0;
        for (byte x : d) sum += x & 0xff;
        ByteBuffer b = ByteBuffer.allocate(24 + d.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(d.length).putInt(sum).putInt(~cmd).put(d);
        o.write(b.array());
        o.flush();
    }

    /** Se junta byte a byte y se convierte al final: una letra con acento puede llegar partida en dos mensajes. */
    private static String utf(String raw) throws IOException { return new String(raw.getBytes("ISO-8859-1"), "UTF-8").trim(); }

    static Msg recv(DataInputStream in) throws IOException {
        byte[] h = new byte[24];
        in.readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = b.getInt(); m.a0 = b.getInt(); m.a1 = b.getInt();
        int len = b.getInt();
        if (len < 0 || len > 262144) throw new IOException("longitud invalida " + len);
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    static String shell(int port, AdbKey key, String cmd, boolean pair) throws Exception { return shell(port, key, cmd, pair, new Socket(), null); }
    /** Con "lines" entrega cada linea segun llega, sin limite de tiempo; cerrar el socket termina la orden. */
    static String shell(int port, AdbKey key, String cmd, boolean pair, Socket sock, java.util.function.Consumer<String> lines) throws Exception {
        try (Socket s = sock) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(15000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream o = s.getOutputStream();
            send(o, CNXN, 0x01000000, 4096, "host::tvhome\0".getBytes("UTF-8"));
            boolean signed = false;
            while (true) {
                Msg m = recv(in);
                if (m.cmd == CNXN) break;
                if (m.cmd != AUTH || m.a0 != 1) throw new IOException("respuesta inesperada " + Integer.toHexString(m.cmd));
                if (!signed) { signed = true; send(o, AUTH, 2, 0, key.sign(m.data)); continue; }
                if (!pair) throw new IOException("clave no autorizada");
                s.setSoTimeout(90000);
                String pub = android.util.Base64.encodeToString(key.publicBlob(), android.util.Base64.NO_WRAP);
                send(o, AUTH, 3, 0, (pub + " tvhome@tv\0").getBytes("UTF-8"));
                pair = false;
            }
            send(o, OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes("UTF-8"));
            StringBuilder out = new StringBuilder(); if (lines != null) s.setSoTimeout(0);
            while (true) {
                Msg m = recv(in);
                if (m.cmd == WRTE) { out.append(new String(m.data, "ISO-8859-1")); send(o, OKAY, 1, m.a0, new byte[0]);
                    if (lines != null) for (int i; (i = out.indexOf("\n")) >= 0; out.delete(0, i + 1)) { String l = utf(out.substring(0, i)); if (l.startsWith("@")) lines.accept(l); else if (!l.isEmpty()) android.util.Log.i(Model.TAG, "adb " + l); } }
                else if (m.cmd == CLSE) { send(o, CLSE, 1, m.a0, new byte[0]); return utf(out.toString()); }
            }
        }
    }
}

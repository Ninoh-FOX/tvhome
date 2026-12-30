package local.tv.home;

import java.io.*;
import java.math.BigInteger;
import java.nio.*;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.PKCS8EncodedKeySpec;
import javax.crypto.Cipher;

/** Clave RSA 2048 propia, en el almacenamiento privado de la app. */
final class AdbKey {
    final RSAPrivateCrtKey priv;
    AdbKey(RSAPrivateCrtKey k) { priv = k; }

    static synchronized AdbKey load(File f) throws Exception {
        if (f.exists()) {
            byte[] b = new byte[(int) f.length()];
            try (DataInputStream in = new DataInputStream(new FileInputStream(f))) { in.readFully(b); }
            try { return fromPkcs8(b); } catch (GeneralSecurityException e) { android.util.Log.w(Model.TAG, "clave adb rota, se crea otra", e); }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        RSAPrivateCrtKey k = (RSAPrivateCrtKey) g.generateKeyPair().getPrivate();
        File t = new File(f.getPath() + ".tmp"); // un corte a medias no debe dejar una clave rota
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(k.getEncoded()); o.getFD().sync(); }
        if (!t.renameTo(f)) throw new IOException("no se guarda la clave");
        return new AdbKey(k);
    }

    static AdbKey fromPkcs8(byte[] b) throws Exception {
        return new AdbKey((RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(b)));
    }

    /** El token de 20 bytes se firma como si fuera un SHA-1 ya calculado. */
    byte[] sign(byte[] token) throws Exception {
        byte[] prefix = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, priv);
        c.update(prefix);
        return c.doFinal(token);
    }

    /** Estructura RSAPublicKey de Android (mincrypt), sin base64. */
    byte[] publicBlob() {
        int words = 64;
        BigInteger n = priv.getModulus(), r32 = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(r32.subtract(n.modInverse(r32)).intValue());
        putLe(b, n, words);
        putLe(b, BigInteger.ONE.shiftLeft(4096).mod(n), words);
        b.putInt(priv.getPublicExponent().intValue());
        return b.array();
    }

    private static void putLe(ByteBuffer b, BigInteger v, int words) {
        for (int i = 0; i < words; i++) b.putInt(v.shiftRight(32 * i).intValue());
    }
}

package local.tv.home;

import android.media.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;

/**
 * Sonidos de navegacion propios. Van como multimedia porque esta tele tiene No molestar en "solo alarmas", que calla
 * los sonidos de interfaz de Android. Siguen el volumen y el ajuste "Sonidos del sistema".
 */
final class Sounds {
    private static final int HZ = 48000;
    private static AudioTrack move, ok;

    private static Handler h; // fuera del hilo de la pantalla: hablar con el servicio de sonido puede tardar

    static void move(View v, int key) { post(v, MOVE); }
    static void ok(View v) { post(v, OK); }
    private static final Runnable MOVE = () -> play(true), OK = () -> play(false);
    private static void post(View v, Runnable r) {
        if (Settings.System.getInt(v.getContext().getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, 1) == 0) return;
        if (h == null) { HandlerThread t = new HandlerThread("sonidos"); t.start(); h = new Handler(t.getLooper()); }
        h.removeCallbacks(r); h.post(r);
    }
    private static void play(boolean m) {
        try {
            if (m && move == null) move = tone(520, 520, 45, .013); if (!m && ok == null) ok = tone(520, 780, 90, .016);
            AudioTrack t = m ? move : ok; if (t.getPlayState() != AudioTrack.PLAYSTATE_STOPPED) t.stop(); t.reloadStaticData(); t.play();
        } catch (RuntimeException e) { android.util.Log.w(Model.TAG, "sonido", e); AudioTrack t = m ? move : ok; if (m) move = null; else ok = null; if (t != null) t.release(); }
    }
    /** Nota breve que se apaga sola; con dos tonos, el segundo entra a la mitad. */
    private static AudioTrack tone(double a, double b, int ms, double vol) {
        int n = HZ * ms / 1000; short[] s = new short[n]; double ph = 0;
        for (int i = 0; i < n; i++) {
            ph += 2 * Math.PI * (i < n / 2 ? a : b) / HZ;
            double env = Math.min(1, i / (HZ * .004)) * Math.exp(-3.0 * i / n) * Math.min(1, (n - i) / (HZ * .008));
            s[i] = (short) (32767 * vol * env * (Math.sin(ph) + .25 * Math.sin(2 * ph)) / 1.25);
        }
        AudioTrack t = new AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(HZ).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).build();
        t.write(s, 0, n); return t;
    }
}

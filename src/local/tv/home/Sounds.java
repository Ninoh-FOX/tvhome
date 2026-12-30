package local.tv.home;

import android.view.*;

/** Sonidos de navegacion de Android: siguen el volumen y el ajuste "Sonidos del sistema" de la tele. */
final class Sounds {
    static void move(View v, int key) {
        v.playSoundEffect(key == KeyEvent.KEYCODE_DPAD_LEFT ? SoundEffectConstants.NAVIGATION_LEFT : key == KeyEvent.KEYCODE_DPAD_RIGHT ? SoundEffectConstants.NAVIGATION_RIGHT
                : key == KeyEvent.KEYCODE_DPAD_UP ? SoundEffectConstants.NAVIGATION_UP : SoundEffectConstants.NAVIGATION_DOWN);
    }
    static void ok(View v) { v.playSoundEffect(SoundEffectConstants.CLICK); }
}

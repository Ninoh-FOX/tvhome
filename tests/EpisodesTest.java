package local.tv.home;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.*;
import local.tv.home.Model.*;

public class EpisodesTest {
    static final long H = 3600000L, DAY = 24 * H, T0 = 1_700_000_000_000L; static final long LEN = 24 * 60000L;
    static SharedPreferences prefs() {
        Map<String, Object> m = new HashMap<>(); ClassLoader l = EpisodesTest.class.getClassLoader();
        Object ed = Proxy.newProxyInstance(l, new Class[]{SharedPreferences.Editor.class}, (p, f, a) -> { if (f.getName().equals("putString")) m.put((String) a[0], a[1]); return f.getReturnType() == void.class ? null : p; });
        return (SharedPreferences) Proxy.newProxyInstance(l, new Class[]{SharedPreferences.class}, (p, f, a) -> f.getName().equals("edit") ? ed : m.getOrDefault(a[0], a[1]));
    }
    static Card ep(int n, long pos, long when) {
        Card k = new Card(); k.pkg = Recs.CR; k.title = "Black Clover"; k.intent = "cr://watch/" + n; k.key = k.intent; k.number = n; k.series = true; k.when = when; k.progress = pos / (float) LEN; return k;
    }
    /** Una lectura completa de la tele. */
    static List<Card> scan(Episodes e, long t, int type, long pos, Row chan, Card... l) {
        e.begin(); for (Card k : l) e.see(k, type, pos, t);
        List<Card> r = e.fromChannels(chan == null ? List.of() : List.of(chan), t); e.end(); return r;
    }
    public static void main(String[] args) {
        // 171 terminado; una semana despues la app cambia a 172 y conserva fecha y posicion antiguas
        Episodes e = new Episodes(prefs()); Card k = ep(171, LEN, T0); scan(e, T0 + H, 0, LEN, null, k); assert k.progress > .95f && !k.fresh;
        k = ep(172, LEN, T0); scan(e, T0 + 7 * DAY, 0, LEN, null, k); assert k.fresh && k.progress < 0 && k.since == T0 + 7 * DAY;
        k = ep(172, LEN, T0); scan(e, T0 + 8 * DAY, 0, LEN, null, k); assert k.fresh && k.progress < 0 && k.since == T0 + 7 * DAY; // sigue pendiente
        k = ep(172, LEN / 2, T0 + 8 * DAY); scan(e, T0 + 8 * DAY + H, 0, LEN / 2, null, k); assert !k.fresh && k.progress == .5f; // ya lo esta viendo
        k = ep(172, LEN, T0 + 8 * DAY + 1); scan(e, T0 + 8 * DAY + 2 * H, 0, LEN, null, k); assert !k.fresh && k.progress > .95f; // terminado
        // la app lo quita al terminar y lo publica con fecha nueva y sin empezar
        e = new Episodes(prefs()); scan(e, T0, 0, LEN / 2, null, ep(171, LEN / 2, T0)); scan(e, T0 + H, 0, 0, null);
        k = ep(172, 0, T0 + 7 * DAY); scan(e, T0 + 7 * DAY, 1, 0, null, k); assert k.fresh && k.progress < 0;
        // maraton: el siguiente sale al momento y no es una novedad, pero si esta pendiente
        e = new Episodes(prefs()); scan(e, T0, 0, LEN / 2, null, ep(5, LEN / 2, T0)); k = ep(6, 0, T0 + H); scan(e, T0 + H, 1, 0, null, k); assert !k.fresh && k.progress < 0;
        // dos episodios a la vez no se pisan entre lecturas
        e = new Episodes(prefs()); scan(e, T0, 0, LEN, null, ep(171, LEN, T0)); long first = 0;
        for (int i = 7; i < 10; i++) { k = ep(172, 0, T0 - 1); scan(e, T0 + i * DAY, 2, 0, null, k); if (first == 0) first = k.since; assert k.fresh && k.since == first; Card o = ep(171, LEN, T0);
            e.begin(); e.see(o, 0, LEN, T0 + i * DAY); e.see(k, 2, 0, T0 + i * DAY); e.end(); assert k.since == first && !o.fresh; }
        // solo aparece en el canal de la app: el 172 si; el 180 o el propio 171, no
        e = new Episodes(prefs()); scan(e, T0, 0, LEN, null, ep(171, LEN, T0)); Row c = new Row(); c.cards.addAll(List.of(ep(180, 0, 0), ep(171, 0, 0), ep(172, 0, 0)));
        List<Card> n = scan(e, T0 + 7 * DAY, 0, LEN, c, ep(171, LEN, T0)); assert n.size() == 1 && n.get(0).number == 172 && n.get(0).fresh && n.get(0).resume;
        long at = n.get(0).when; n = scan(e, T0 + 8 * DAY, 0, LEN, c, ep(171, LEN, T0)); assert n.get(0).when == at;
        // lo guardado para otro dia no cuenta como visto
        k = ep(1, 0, T0); scan(new Episodes(prefs()), T0, 3, 0, null, k); assert k.planned && !k.fresh;
        System.out.println("Episodios OK");
    }
}

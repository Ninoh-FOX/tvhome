# Inicio TV

Pantalla de inicio para Android TV: ligera, sin publicidad y sin nada en marcha que no se esté usando.
Pensada para teles modestas (probada en una con Android 14, MediaTek mt5867 y 1,4 GB de RAM).

## Qué hace

- **Inicio, Películas, Series y Aplicaciones**, con lo que publican las apps instaladas y «Seguir viendo».
- **Recomendaciones** según lo que has visto. Las de anime salen de AniList; las de películas se calculan en la tele.
- **Modo espejo**: receptor Miracast propio para ver un móvil Android en la tele (Smart View, Transmitir, Pantalla inalámbrica) sin instalar nada en él. Solo funciona mientras está abierto.
- **Panel de ajustes** rápido, entradas HDMI, salvapantallas y apagado o reinicio completos.
- **Salvapantallas solo en Inicio**, a los 30 minutos sin tocar el mando (`IDLE` en `HomeActivity`). Para que Android no lo lance dentro de las apps: `adb shell settings put system screen_off_timeout 2147483647`.
- **Botones del mando** (ajustes, TV en vivo, aplicaciones, perfil) atendidos por un servicio de accesibilidad que no lee la pantalla.

Una sola app en Java, sin bibliotecas externas: unos 170 KB.

## Consumo medido

| | Google TV | Inicio TV |
|---|---|---|
| Memoria media | 130 MB (101 + 29) | 44 MB |
| Pico de memoria | 129 MB y 46 MB (uno por proceso) | 102 MB |

Medias de `procstats` en la misma tele, en momentos distintos y sin igualar el uso. En reposo, el proceso usa un 0,02 % de CPU.

## Compilar e instalar

Hace falta un JDK, `zip`, `adb` y el SDK de Android con `build-tools/35.0.1` y `platforms/android-35`, en `../android-toolchain` o donde diga `ANDROID_TOOLCHAIN`.

```sh
./build.sh                 # genera tvhome.apk; la primera vez crea tu clave de firma
./deploy.sh ip:puerto      # compila, instala y da los permisos por adb
```

Guarda `sign.jks` y `sign.pass`: sin ellos no podrás actualizar la app sin desinstalarla antes.

Para que el botón de inicio abra esta app hay que desactivar el launcher de Google:

```sh
adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
adb shell pm enable com.google.android.apps.tv.launcherx     # para volver atrás
```

Para poner tu imagen de perfil, guárdala redonda y con fondo transparente en `res/drawable-nodpi/avatar.png` antes de compilar. Sin ella sale un icono genérico.

## A tener en cuenta

- Algunas funciones (espejo, actualizaciones) usan la depuración inalámbrica de la propia tele, contra `127.0.0.1`. La clave se crea en la tele y no sale de ella.
- Sin el launcher de Google, el Asistente puede no abrir los títulos que busca.
- La opción de iPhone usa la app AirPlay de algunos fabricantes (`com.homwee.*`) y no se ha probado con un iPhone.
- Los vídeos protegidos no se ven por el modo espejo.
- Conexiones que hace la app: AniList (títulos vistos en Crunchyroll), Netflix (número de los títulos que ella misma sugiere) y las carátulas de cada app.

## Cómo se eligen las sugerencias

- **Seguir viendo** avisa cuando sale el siguiente episodio de una serie que llevas al día: vuelve al principio de la fila con la marca «NUEVO». Depende de que la app lo publique en Android TV.
- **Qué ver** compara géneros y sinopsis con lo que has visto y da más peso a las apps que más usas. Las que no abres en 30 días no salen. YouTube conserva su propio orden, que ya es personal.
- **Porque has visto** funciona con películas y series, y guarda en la tele hasta 30 títulos de cada tipo. Lo que dejas antes del 10 % no cuenta, salvo que sea una serie ya empezada.
- **Anime**: primero lo que Crunchyroll publica en esta tele. Si son menos de 8 series, se completa con AniList, que no distingue países: puede salir alguna que no esté en el tuyo.

## Pruebas

Después de compilar, `sh tests/run.sh`. Necesita `org.json:json:20250517` en `$ANDROID_TOOLCHAIN/json.jar`. Con `video`, `quieta` o `muda` simula además una sesión de espejo de minuto y medio (usa el puerto UDP 19000).

Si el espejo se corta, `adb logcat -d -s TvHome` dice el motivo en la línea `wfd control`.

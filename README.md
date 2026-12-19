# ReplayX — Instant Replay universal para Android

App nativa, ligera, gratuita y de código abierto (MIT) que mantiene un **búfer circular de pantalla** y guarda
los últimos minutos (5 por defecto) en un MP4 con un atajo, sin abrir la app. Sin internet, sin anuncios, sin
telemetría, sin cuentas (el manifiesto no declara el permiso INTERNET).

Kotlin · Jetpack Compose · MediaProjection · MediaCodec (H.264 hardware + AAC) · MediaMuxer · TileService ·
AccessibilityService (opcional) · Foreground Service.

## Compilar el APK

**Opción A — GitHub Actions (sin instalar nada):** sube esta carpeta a un repositorio tuyo (*Add file → Upload files*
o `git push`); el workflow `.github/workflows/build.yml` ejecuta primero las pruebas JVM y después compila. El APK queda
en *Actions → (última ejecución) → Artifacts → ReplayX-apk* (debug y release + SHA-256), instalable con «orígenes desconocidos».

**Opción B — Android Studio:** *File → Open* esta carpeta → *Build → Build APK(s)*. (Android Studio genera el
Gradle wrapper. Requiere JDK 17 y Android SDK 35.)

**Opción C — terminal:** con Gradle 8.9 y SDK instalado: `gradle :app:assembleRelease`
→ `app/build/outputs/apk/release/app-release.apk` (firmado con la clave debug, optimizado con R8).

## Uso
1. Abre ReplayX, ajusta calidad/audio y pulsa **Iniciar grabación** (Android pedirá permiso de captura).
2. Añade el mosaico **ReplayX** a Ajustes rápidos: un toque inicia, otro detiene.
3. Guarda con: botón flotante, volumen + y − a la vez, o teclas de mando/gatillos (si envían teclas), o la
   acción «Guardar clip» de la notificación.
4. Los clips quedan en `Movies/ReplayX` y en la galería de la app.
5. **Diagnóstico:** el botón «Compartir informe de diagnóstico» genera un texto (codificadores, refresco, permisos, FPS medidos) que compartes tú donde quieras; no se envía nada por sí solo.

## Cómo funciona el búfer
El codificador H.264 (hardware) genera un fotograma clave por segundo. Las muestras codificadas se escriben, sin
recodificar, en segmentos de ~5 s dentro de `cacheDir` (no en RAM). Cuando los segmentos restantes ya cubren la
ventana, se borra el más antiguo. Al guardar se congelan los segmentos (la grabación continúa) y se mezclan con
`MediaMuxer` empezando en un fotograma clave: **no hay unión de MP4**, así que no se pierde vídeo, y se pueden
guardar clips consecutivos. Un clip dura la ventana menos ≤1 s (el corte cae en un fotograma clave).

## Limitaciones reales (no se prometen compatibilidades que Android no da)
- **Consentimiento en cada inicio:** Android 14+ invalida el permiso de captura tras cada sesión. El tile abre
  un diálogo del sistema cada vez que inicias; elige «Pantalla completa». Contenido marcado como seguro
  (FLAG_SECURE: banca, DRM) sale en negro.
- **Audio interno:** requiere Android 10+ y que la app capturada lo permita; juegos/apps que lo bloquean salen sin audio.
- **Rotación:** al girar la pantalla cambia la resolución; un clip solo contiene el tramo posterior al último giro.
- **Límite de FPS (mecanismo real):** la pantalla pasa por una canalización OpenGL (`GlFrameLimiter`) y un limitador
  (`FrameLimiter`) decide qué fotogramas se codifican; los demás se descartan y nunca llegan al codificador. Se miden y
  muestran los FPS de pantalla → codificados. Con la pantalla estática se re-presenta el último fotograma a 1 fps
  («latido») y se pide un fotograma clave, para que el búfer siempre tenga keyframes recientes; fuera de eso no se
  duplica nada. Coste: un paso de GPU extra (consumo por medir en teléfono).
- **Volumen + y −:** vía AccessibilityService (`onKeyEvent`). Activación manual por el usuario; Android 13+ puede
  exigir «Permitir ajustes restringidos» en apps instaladas fuera de la tienda. Algunos fabricantes matan o
  limitan el servicio. Mientras se graba, el botón de volumen suelto responde con ~150 ms de retraso.
- **Gatillos REDMAGIC:** son sensores táctiles que Game Space traduce a toques en pantalla (solo en juegos en
  horizontal); **no son KeyEvents** y ninguna API pública permite saber que se pulsaron. El «Modo detectar
  teclas» comprueba qué envía realmente tu dispositivo. Los mandos con teclas (L1/R1/L2/R2) sí funcionan.
- **Botón flotante:** aparece en las grabaciones. Opacidad máx. 80 % (Android 12+ bloquea toques bajo overlays más opacos).
- **minSdk 29** (Android 10): necesario para audio interno y MediaStore moderno.

## Pruebas
`tests/run_tests.sh` (Kotlin 2.0.20 sobre JVM; descarga kotlinc si hace falta) ejecuta 73 pruebas de la lógica pura:
búfer circular (ventana real de 5 min con guardados concurrentes), limitador de FPS (24–144 Hz), combo de volumen/gatillos
con reloj falso, estados del tile y parada coordinada. El resultado de la última ejecución está en `tests/RESULTADOS.txt`.
**Captura, codificadores, MediaMuxer, servicio, tile, accesibilidad y botón flotante solo compilan contra la API 34 y
deben validarse en un teléfono.** Ver `REPORTE.md`.

## Licencia
MIT — ver `LICENSE`.

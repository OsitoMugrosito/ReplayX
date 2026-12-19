# ReplayX — informe de la segunda revisión

Estado honesto: **el APK NO se ha compilado** (el entorno donde se desarrolló bloquea el SDK de Android y Maven), así que
no se afirma que funcione. Lo único verificado de verdad son las pruebas de lógica en JVM.

## 1. Pruebas superadas (73/73, Kotlin 2.0.20 + JDK 21, `tests/RESULTADOS.txt`)
| Módulo | Qué se comprobó |
|---|---|
| RingBuffer | sin keyframe no se escribe; disco acotado; ficheros == segmentos; clip empieza en keyframe con t=0; tiempos monótonos; pre-roll (clip ≥ ventana, ≤ +1 s); 1.er audio a ≤25 ms del inicio del vídeo; formatos presentes; `scan` coincide con lo leído; los segmentos retenidos sobreviven mientras se graba y se borran al `release`; clips consecutivos; rotación (solo última época; muestras tardías ignoradas); `clear()` no permite recrear segmentos; pantalla estática (latido 1 fps) |
| Ventana real 5 min | 12 min de contenido a 40 fps (+audio) con 146 guardados concurrentes: clip final **300,98 s**, disco ≤ 76 MB (tope 79), 0 errores, todos los clips válidos |
| FrameLimiter | fuentes 24/30/45/50/60/72/90/120/144 Hz con límites 30/40/60 (±0,6 ms de jitter): FPS efectivo dentro de ±4 % del objetivo; fuente más lenta que el límite pasa íntegra sin duplicar; pausa de 3 s y reanudación; sin ráfagas |
| VolumeCombo / TriggerCombo | toque breve, mantener pulsado, combo en ambos órdenes, teclas separadas >150 ms, repetir tras combo, tecla no registrada no se consume, `reset`, dos combos seguidos; gatillos L1+R1 |
| Tile (modelo) | detenido / grabando / iniciando; toques ignorados mientras inicia; caducidad a 20 s |
| StopCoordinator | parar sin guardados, parar con 2 guardados en curso (espera), rechazo de guardados nuevos, 8 hilos concurrentes → un solo cierre |

## 2. Compila contra android.jar (API 34) pero NO se ha ejecutado
`Recorder` (MediaProjection, MediaCodec vídeo/audio, AudioRecord), `GlFrameLimiter` (EGL/OpenGL), `ClipSaver` (MediaMuxer,
MediaStore), `RecorderService`, `QuickTile`, `CaptureActivity`, `KeyService`, `FloatingButton`, `Caps`, `Prefs`.
Compilar solo demuestra que los tipos y firmas son correctos, **no** que funcionen.
## 3. Ni compilado ni ejecutado
`MainActivity` (Jetpack Compose: sin bibliotecas disponibles), configuración Gradle/AGP/R8, el APK.

## 4. Cambios de esta revisión (por punto)
1. **FPS:** `GlFrameLimiter` + `FrameLimiter` (límite real, medición en pantalla, sin duplicados salvo latido de 1 fps con pantalla estática). Se quitó `max-fps-to-encoder`.
2. **RingBuffer/ClipSaver:** clip empieza en el último keyframe ≤ (fin − ventana); PTS rebasados con un único origen; pista de audio solo si hay audio (evita fallo de `MediaMuxer.stop()`); `muxer.release()` siempre; si falla se borra la entrada de MediaStore; comprobación de espacio libre; PTS de audio estrictamente crecientes; alineación de reloj si el de la pantalla difiere de `System.nanoTime()`.
3. **5 minutos con grabación activa:** probado a nivel de búfer (ver tabla). Corregido: antes el clip podía quedar hasta ~1 s corto y, con pantalla estática, sin vídeo.
4. **`addLast`:** no pude reproducir el error (compilaba con Kotlin 2.0.20/JDK 21). Aun así `ArrayDeque` se sustituyó por `ArrayList` (evita choques con `List.removeFirst/addLast` de JDK 21/Android 15). **Si aún falla, envíame el texto exacto del error.**
5. **QuickTile:** estado «Iniciando…», ignora doble toque, reconcilia estado obsoleto, se refresca al iniciar/parar/cancelar/fallar y cuando el sistema detiene la proyección.
6. **KeyService:** lógica extraída y probada; ya no consume repeticiones de teclas que no registró; reinicia estado al desconectarse/interrumpirse/dejar de grabar.
7. **RecorderService:** `startForeground` inmediato; parada que espera a los guardados en curso antes de borrar la caché; `closed` en el búfer; sin servicios huérfanos por intents sueltos; limpieza de la proyección si falla el arranque; degradación si Android 14 rechaza el tipo micrófono.
8. **Android 14+:** `FOREGROUND_SERVICE_MEDIA_PROJECTION/MICROPHONE` y tipos en el manifiesto; `startForeground` tras el consentimiento y antes de `getMediaProjection`; `registerCallback` antes de crear el VirtualDisplay; un solo VirtualDisplay (rotación con `setSurface/resize`); `MediaProjectionConfig` pantalla completa; micrófono solo si hay `RECORD_AUDIO`; la Activity transparente permanece ~1,2 s si hay micrófono (restricción «en uso»); `POST_NOTIFICATIONS`.
- **Error real hallado al revisar la integración:** en `GlFrameLimiter` el `init` leía propiedades aún sin inicializar (habría fallado al iniciar). Corregido.

## 5. Pendiente de probar en un teléfono (checklist)
- [ ] Tras instalar: pulsar «Compartir informe de diagnóstico» (módulo `Diagnostics`, compila pero no se ha ejecutado) y enviarlo junto con los resultados.
- [ ] El APK compila en GitHub Actions (Compose incluido) y se instala.
- [ ] Tile: iniciar, detener, estado correcto con la app cerrada, con el diálogo cancelado y tras detener desde la barra del sistema.
- [ ] Android 14+: diálogo de captura, notificación, micrófono, sin crash de servicio.
- [ ] FPS medidos en pantalla ≈ 40 con pantalla a 60/90/120 Hz; consumo de batería/GPU/temperatura vs. sin GL.
- [ ] Un clip de 5 min real: se reproduce en la galería, duración correcta, `ffprobe -show_streams` sin errores.
- [ ] Sincronía A/V (aplauso frente a la cámara o contador en pantalla); audio interno con distintas apps/juegos.
- [ ] Guardar con la grabación activa varias veces seguidas; detener durante un guardado.
- [ ] Rotación horizontal/vertical con un juego.
- [ ] Volumen + / −: combo, y volumen normal con ~150 ms de retraso; fabricante concreto.
- [ ] Modo «detectar teclas» con tu dispositivo (REDMAGIC: se espera que los gatillos no aparezcan).
- [ ] Botón flotante sobre un juego: arrastrar, ocultar, no bloquear controles.
- [ ] RAM/almacenamiento: caché ≈ ventana × bitrate; se borra al detener.

## 6. Limitaciones reales
Ver `README.md` (consentimiento de captura en cada inicio en Android 14+, `FLAG_SECURE`, audio interno bloqueable por apps,
resolución cambia al rotar, gatillos táctiles del REDMAGIC indetectables, accesibilidad según fabricante, botón flotante
visible en las grabaciones, minSdk 29). Añadidas: el latido de 1 fps con pantalla estática; el paso GL extra.

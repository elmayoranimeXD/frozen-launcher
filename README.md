# Frost Launcher

Launcher Android ligero, fluido (60 fps) y minimalista pensado para teléfonos de gama baja. Construido en **Kotlin puro con Vistas nativas (`RecyclerView`, `ViewBinding`, Material 3)** sin Jetpack Compose, con `minSdk 26`.

---

## Arquitectura (v1)

- **Task única + Fragmentos reutilizables sobre una sola ventana**:
  - `MainActivity` (`launchMode="singleTask"`, `CATEGORY_HOME`) hospeda en una sola ventana el escritorio de carpetas, el cajón deslizable (`AppDrawerFragment` reutilizado como instancia única mediante `show`/`hide`) y los ajustes (`SettingsFragment`).
  - `LauncherTrampolineActivity` (`Theme.NoDisplay`, `noHistory="true"`) recibe `CATEGORY_LAUNCHER`, redirige a `MainActivity` y se cierra al instante para evitar tareas duplicadas.
  - Desenfoque real `Window.setBackgroundBlurRadius` en Android 12+ (con capa translúcida como fallback).
  - ViewHolders estáticos sin capturar Fragment/Activity/Adapter (listeners asignables leídos al hacer clic y limpiados en `onViewRecycled` / `onDestroyView`), despacho de acciones vía `LauncherViewModel` y detección automática de fugas con **LeakCanary** solo en `debugImplementation`.
- **Rendimiento en gama baja (modelo precargado estilo Lawnchair/Launcher3)**:
  - `AppIconCache`: caché en disco **WebP** al tamaño exacto (`52dp`) con iconos ya aplanados (`AdaptiveIconDrawable` incluidos) + índice persistente de **color dominante** por app.
  - Precarga al arrancar en un hilo de baja prioridad (`THREAD_PRIORITY_BACKGROUND`) a RAM con **`Bitmap.Config.HARDWARE`** (subida directa de texturas a GPU sin tirones en el primer dibujado): primero ~30 apps iniciales del cajón y después en lotes de 20 notificando por lote.
  - Mientras un icono aún no está en RAM, se muestra un placeholder redondeado con su **color dominante** (nunca un hueco vacío), eliminando reglas de pausa en scroll rápido y cancelaciones al reciclar. En `LauncherApps.Callback` solo se actualiza o elimina el icono del paquete afectado.
  - Listas virtualizadas a 60 fps: `RecyclerView` + `DiffUtil` + `setHasStableIds(true)` + `setHasFixedSize(true)` + `RecycledViewPool` compartido entre Cajón y Carpetas.
  - **Ajustes virtualizados (`ConcatAdapter`)**: elimina `NestedScrollView` para reciclar listas de 200+ apps en auto-suspensión sin consultar `PackageManager` por fila, con buscador y edición múltiple por lotes.
- **Sistema local de reportes de errores y Modo Seguro**:
  - `CrashReporter`: captura excepciones no controladas (`Thread.setDefaultUncaughtExceptionHandler` + `CoroutineExceptionHandler` global) y consulta `ActivityManager.getHistoricalProcessExitReasons` en Android 11+ (crashes, ANR, OOM y fallos nativos).
  - Guarda reportes locales en `getExternalFilesDir("logs")` (máx. 10 archivos, ~200 KB c/u) con dispositivo, Android, memoria `Runtime`, último `onTrimMemory`, stack trace completo e historial circular de las últimas 50 acciones. Sin tráfico de red.
  - Sección **Reportes de errores** en Ajustes (ver, compartir con `FileProvider` + `ACTION_SEND` y borrar), aviso tras fallo previo y **protección anti-bucle** (activa Modo Seguro sin precarga ni servicios opcionales si hay > 3 cierres en < 1 min).
- **Persistencia local**:
  - **Jetpack DataStore**: preferencias de tema, blur, háptica, motor Root/Shizuku, método por defecto (`Congelar` o `Suspender`), temporizador global y permiso de apps de sistema.
  - **Room (`frost_launcher.db`)**: catálogo de apps visibles (`app_entries`), tabla persistente de apps congeladas (`frozen_apps` con nombre, icono reducido en PNG, carpeta, posición, categoría, modo y regla de re-congelado), carpetas (`folders`), correcciones manuales (`classifier_overrides`) y alarmas pendientes (`pending_suspends`).
  - La vista mostrada en escritorio, carpetas, cajón y buscador es siempre la **unión** de `app_entries` y `frozen_apps`, manteniendo visibles las apps congeladas aunque Android las oculte de `LauncherApps`.
- **Organización automática por capas (`AppClassifier`)**:
  - Interfaz desacoplada lista para sustituirse en el futuro por un motor nativo en **Rust vía JNI**.
  - Capas: (0) Correcciones manuales del usuario -> (a) `ApplicationInfo.category` -> (b) `assets/known_packages.json` -> (c) Palabras clave bilingües (ES/EN).
  - Solo crea carpetas automáticas con **3 o más apps** (incluyendo las congeladas); el resto va a **Otros**. Incluye **Reorganizar todo** con vista previa y **Deshacer**.
- **Congelado y suspensión (`CommandExecutor` + `SuspensionManager`)**:
  - `RootExecutor` (`RootPackageService` persistente vía `libsu` `RootService` + fallback `Shell.cmd`), `ShizukuExecutor` (llamadas Binder directas a `IPackageManager` / `IActivityManager` mediante `ShizukuBinderWrapper` + `UserService` AIDL como alternativa) y `NoneExecutor` (aviso claro, sin fallos silenciosos). Ambos canales se pre-calientan y mantienen abiertos desde el arranque del launcher.
  - **Congelar (por defecto)**: guarda nombre e icono reducido antes del comando y deshabilita + detiene la app (`setApplicationEnabledSetting` + `forceStopPackage`, o `pm disable-user --user 0` + `am force-stop` como alternativa). Al tocar, lanza al instante una animación de escala desde el icono, habilita vía Binder directo sin sondeo previo y ejecuta `startActivity` de inmediato (reintentando cada 60 ms solo si `getLaunchIntentForPackage` aún devuelve `null`). Incluye trazas `FrostTiming` solo en `BuildConfig.DEBUG`.
  - **Suspender (opcional global o por app)**: `setPackagesSuspendedAsUser` vía Binder directo o `pm suspend` / `pm unsuspend`.
  - **Detección inteligente en `LauncherApps.Callback`**: comprueba con `getApplicationInfo(..., MATCH_DISABLED_COMPONENTS)` para no borrar apps congeladas y solo eliminar paquetes realmente desinstalados.
  - **Importar apps deshabilitadas**: detecta apps con `enabled == false` y actividad lanzable no presentes en `frozen_apps`, tanto manualmente en Ajustes como en recuperación inicial tras borrar datos.
  - **Lista de bloqueo protegida** (`SafetyBlocklist`) y botón de emergencia **Reactivar todas** (en Home, Ajustes y acceso directo del sistema).

---

## Arquitectura (v2)

- **Gesto continuo de cajón en pantalla principal (`SwipeUpHomeLayout`)**:
  - Arrastrar hacia arriba desde el espacio vacío o el dock abre `AppDrawerFragment` siguiendo al dedo con umbrales de progreso (`>= 25%`) y velocidad (`VelocityTracker`).
  - Cede el control automáticamente cuando `rvFolders` puede seguir haciendo scroll hacia abajo (`canScrollVertically(1)`) y no interfiere con toques ni pulsación larga; conserva el botón de acceso rápido.
- **Motor de temas v1 (`.zip` solo datos, nunca código)**:
  - Esquema versionado y documentado en [`docs/THEME_SCHEMA.md`](docs/THEME_SCHEMA.md) (`schemaVersion = 1`): modo (`light`/`dark`/`auto`), colores (`accent`, `surface`, `text`, `scrim` fijos o `"wallpaper"`), transparencia (`dock`, `drawer`, `settings`, `folders` de `0` opaco a `1` transparente), desenfoque (`enabled`, `maxRadiusPx`), esquinas (`iconCornerRadiusDp`, `folderCornerRadiusDp`, `dockCornerRadiusDp`), tipografía (`fontFile` `.ttf/.otf`, `textScale`), animaciones/perfil e imagen de fondo opcional (`.webp/.png/.jpg`).
  - Importación desde selector del sistema (`ACTION_OPEN_DOCUMENT`), **diálogo de vista previa antes de aplicar**, listado de temas instalados (**Aplicar**, **Exportar**, **Borrar**), acción **"Exportar actual"** y temas por defecto Claro/Oscuro integrados en `assets/themes/`.
  - Validación estricta: máx. 8 MB por ZIP, 24 entradas, protección anti *zip-slip*, rechazo de ejecutables, imagen de fondo muestreada con `inSampleSize` + `RGB_565` bajo presupuesto de `<= 4 MB` en RAM, ajuste automático de rangos, campos desconocidos ignorados y reversión automática al tema por defecto + registro en `CrashReporter` si un tema falla.
- **Colores reales del fondo de pantalla (`WallpaperColorResolver`)**:
  - Usa `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)` y `OnColorsChangedListener` (API 27+) junto con `DynamicColors` en Android 12+ para actualizar la paleta en vivo al cambiar el wallpaper.
- **Escala de texto y perfiles de rendimiento**:
  - Control deslizante en Ajustes para el tamaño del texto de iconos en escritorio/cajón (`0.75x .. 1.50x`), persistido en DataStore.
  - Perfiles **Ligero**, **Equilibrado** y **Completo** en Ajustes: **Ligero** fuerza desenfoque OFF, acorta duraciones y desactiva animadores de `RecyclerView`. Incluye `VisualEffectsHook` sin asignaciones ni hilos activos para futuros efectos (parallax / partículas).
- **Medición de memoria PSS**:
  - Exposición en tiempo real en Ajustes (`Debug.getPss()`) y registro en cabeceras de `CrashReporter`.

---

## Arquitectura (v3a)

- **Escritorio con cuadrícula multi-página y huecos libres**:
  - `DesktopGridPageView` (`ViewGroup` nativo por página que posiciona hijos `DesktopTileView` directamente por `(column, row)`, sin layouts de fila/columna anidados) + `DesktopPagerView` (instancia y mantiene adjunta solo la página visible en reposo) + `PageIndicatorView`.
  - Tamaño configurable en Ajustes (**3–6 columnas × 4–8 filas**, `4×6` por defecto) y persistencia por elemento en Room (`desktop_items`, `FrostDatabase` v3 con `MIGRATION_2_3`). Si el usuario reduce la cuadrícula, `relocateOutOfBoundsDesktopItems` reubica automáticamente los elementos que quedaron fuera sin perder ninguno.
  - Dock fijo inferior (`homeDockBar`) con el botón/gesto continuo hacia el cajón de apps.
- **Arrastre libre, zonas superiores y menú contextual**:
  - `DragHostFrameLayout` + `DesktopDragController`: mantener pulsado inicia el modo arrastre; si se suelta sin mover más allá de `touchSlop`, abre el menú contextual. Al acercarse a los bordes izquierdo/derecho cambia de página (e incluso añade una página temporal al final). Zona superior **Quitar del escritorio** (mantiene la app en el cajón) y **Opciones**.
  - Soltar `App + App` crea carpeta nueva en la celda destino con nombre sugerido por categoría; `App -> Carpeta` la introduce dentro; `Carpeta -> Carpeta` fusiona ambas.
- **Carpetas `1×1` y capa translúcida integrada (`FolderOverlayController`)**:
  - Carpeta cerrada = celda `1×1` con `FolderPreviewDrawable` 2×2 pintado directamente en `Canvas`.
  - Carpeta abierta = capa translúcida dentro de `MainActivity` (`overlay_open_folder`), con título editable, botón **Añadir iconos** (`FolderAddIconsDialogHelper`, casillas múltiples + buscador + **"Ocultar iconos que ya están en carpetas"**), soporte completo para **apps congeladas** y arrastre hacia fuera de la tarjeta al escritorio.
  - Invariante automático: 1 icono restante disuelve la carpeta a app individual en su celda; 0 iconos la eliminan.
- **Organización opcional ("Organizar en carpetas")**:
  - El escritorio manual nunca se sobrescribe al arrancar; el botón **Organizar en carpetas** actúa solo bajo petición con vista previa y **Deshacer** completo. En el primer arranque tras actualizar de v1/v2 a v3a, migra todas las carpetas, apps congeladas y overrides existentes sin perder nada.

## Arquitectura (v3b)

- **Carpeta flotante translúcida y animada (`FolderOverlayController`)**:
  - Ventana flotante con animación de expansión (`scale` + `fade`) desde las coordenadas del icono de origen en el escritorio, transparencia (`transparency.folders`), radio (`shapes.floatingFolderCornerRadiusDp`) y borde configurables en el tema.
  - Desenfoque de fondo controlado por el tema y el perfil de rendimiento (`BlurHelper`): en **Ligero** aplica solo un velo oscuro; en **Equilibrado** aplica desenfoque fijo únicamente al terminar la animación de apertura; en **Completo** anima el radio de `RenderEffect` sobre `homeContent` hasta el desenfoque final. Se cierra tocando fuera, con Atrás o con gesto predictivo de volver (`OnBackPressedCallback`).
- **Redimensionable y con ordenación propia**:
  - Presets **Pequeño**, **Mediano**, **Grande** más un **asa en la esquina inferior derecha** para redimensionar arrastrando (persistido por carpeta en Room, `FrostDatabase` v4 `MIGRATION_3_4`, con límites mínimos/máximos y scroll interno en `RecyclerView` para carpetas con 50+ apps).
  - Orden por carpeta: **Manual** (reordenamiento directo arrastrando dentro de la carpeta), **Alfabético (A–Z)** o **Más usados** (por `launchCount` y `lastUsedTimestamp`), conservando el título editable, **Añadir iconos** y **"Ocultar iconos que ya están en carpetas"**.
- **Carpetas minimizadas multicelda (`1×1`, `2×1`, `2×2`)**:
  - `DesktopGridPageView`, `FolderPreviewDrawable`, `DesktopDragController` y `LauncherRepository` soportan bloques `1×1` (vista previa 2×2), `2×1` (3×2 / 4×1 hasta 6 iconos) y `2×2` (3×3 hasta 9 iconos grandes), con detección de colisiones y reubicación automática al cambiar tamaños o cuadrícula.
  - Personalizable globalmente en Ajustes (tamaño minimizado por defecto y escala del texto del nombre de carpetas `75%–150%`) y anulable por carpeta.

### Medición de memoria PSS en TECNO KJ6 (Android 13)
En Ajustes (`Memoria PSS del proceso`) se muestra `Debug.getPss()` en vivo, o vía ADB tras pasar un ciclo completo (abrir/cerrar carpeta 30 veces, redimensionar con asa y presets, arrastrar, añadir/redimensionar widgets y abrir el editor Markdown):
```bash
adb shell dumpsys meminfo com.aistudio.frostlauncher.xk92mq
```

---

## Arquitectura (v3c)

- **Sistema de widgets propios nativos (sin `AppWidgetHost`)**:
  - Mantener pulsado un espacio vacío en `DesktopGridPageView` abre el selector **Widgets** para colocar bloques multicelda en huecos libres, moverlos entre celdas/páginas (`DesktopDragController`), redimensionarlos en escritorio con asa en esquina (`DesktopWidgetView`) y guardar tipo, posición, tamaño y configuración JSON en `desktop_items` (`FrostDatabase` v5 `MIGRATION_4_5`).
- **Widget Reloj (`4×2`)**:
  - Hora grande (`TextClock`), fecha y frase personalizable editable con diálogo propio.
- **Widget Notas (`Markdown`, `2×2` / `4×2`)**:
  - Parser propio y ligero en tiempo lineal `MarkdownSpannableParser` sobre `SpannableStringBuilder` (sin `WebView` ni librerías externas) compatible con `#`/`##`/`###`, `**negrita**`, `*cursiva*`, `- lista`, `> cita` y `` `código` `` / bloques ```. Tocar abre el editor a pantalla completa (`NoteEditorOverlayController`) dentro de `MainActivity`.
- **Widget Rendimiento (`2×2`)**:
  - **Batería**: `%`, estado de carga y corriente en `mA` normalizada (`BATTERY_PROPERTY_CURRENT_NOW`, `"—"` si no está disponible o es `0`).
  - **RAM libre**: barra de progreso y valor formateado vía `ActivityManager.MemoryInfo`.
  - **RAM liberada hoy**: lectura real de PSS del paquete justo antes de detener la app (`/proc/<pid>/smaps_rollup` o `dumpsys meminfo`) al congelar/suspender con Root o Shizuku, acumulada por día (`YYYY-MM-DD`); sin Root/Shizuku muestra `"—"`. Sin estadísticas inventadas.
- **Estilo cristal (`GlassCardDrawable` + `BlurHelper.applyGlassSurface`)**:
  - Aplicado en dock, píldoras/barra de búsqueda, widgets propios y ventanas/tarjetas de carpetas: relleno translúcido, radio del tema, borde degradado con brillo superior izquierdo y sombra suave sin `RenderEffect` por elemento.
  - Nuevos campos opcionales en `theme.json` (`schemaVersion = 1`): `widgets.style` / `widgetStyle`, `colors.glassBorder`, `transparency.widgets`, `shapes.widgetCornerRadiusDp`, `shapes.glassBorderWidthDp`, `shapes.glassGlow` y `shapes.glassShadowAlpha`.
- **Temporizador único compartido (`SharedWidgetTicker`)**:
  - Un único `Handler` cada 10 s activo únicamente cuando la pantalla está encendida (`PowerManager.isInteractive` + `ACTION_SCREEN_ON`/`OFF`) y el escritorio está visible, sin animaciones continuas.

---

## Roadmap por versiones

### v1.0 – v3b
- [x] Pantalla principal (`HOME`), ventana única (`singleTask`), caché `Bitmap.Config.HARDWARE`, tabla `frozen_apps`, Binder directo Shizuku/`libsu`, reporte local de errores, Modo Seguro, gesto de cajón, temas `.zip` (`schemaVersion = 1`), perfiles de rendimiento, cuadrícula multi-página, arrastre libre y carpetas flotantes translúcidas redimensionables.

### v3c (Actual)
- [x] Sistema de widgets propios multicelda en escritorio con asa de redimensionado y persistencia JSON.
- [x] Widget Reloj (`4×2`), Widget Notas Markdown (`MarkdownSpannableParser` + editor a pantalla completa) y Widget Rendimiento (`BatteryManager` + `MemoryInfo` + PSS real pre-detención).
- [x] Estilo cristal en dock, widgets y carpetas + temporizador único compartido de 10 s solo con pantalla encendida y escritorio visible.



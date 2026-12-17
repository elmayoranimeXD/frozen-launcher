# Frost Launcher — Esquema de Temas (`schemaVersion: 1`)

Un tema de **Frost Launcher** es un archivo `.zip` que contiene únicamente datos (`theme.json` y recursos opcionales como imágenes y fuentes). **Nunca** contiene ni ejecuta código.

## Estructura del archivo ZIP

```text
mi_tema.zip
├── theme.json              (obligatorio, <= 128 KB)
├── background.webp         (opcional, .webp / .png / .jpg, <= 20 MB; optimizada a WebP resolución pantalla)
└── fonts/
    └── mi_fuente.ttf       (opcional, .ttf / .otf, <= 2 MB)
```

### Límites y validación de seguridad
- **Tamaño máximo del ZIP**: `24 MB` (`24 * 1024 * 1024` bytes descomprimidos).
- **Número máximo de entradas en el ZIP**: `24`.
- **Rutas permitidas**: rutas relativas seguras (sin `..`, sin `/` inicial, sin `\`).
- **Extensiones permitidas**: `.json` (solo `theme.json`), `.webp`, `.png`, `.jpg`, `.jpeg`, `.ttf`, `.otf`.
- **Imágenes de fondo**: archivo `<= 20 MB`, cualquier relación de aspecto hasta `16384 px` por lado y `120 MP`; se inspeccionan dimensiones primero (`inJustDecodeBounds`), se decodifica a resolución de pantalla (sin ampliar el origen, techo `2880 px`) en `ARGB_8888` cumpliendo `<= 16 MB` en RAM (subida a `Bitmap.Config.HARDWARE` y filtrado bilineal en pantalla) y se guarda copia diaria WebP (calidad `92`).
- **Campos desconocidos**: se ignoran generando una advertencia no bloqueante para mantener compatibilidad hacia delante.
- **Recuperación automática ante fallos**: si un tema está corrupto o provoca un cierre, Frost Launcher revierte automáticamente al tema por defecto y guarda la incidencia en `Android/data/.../logs`.

## Campos de `theme.json`

| Campo | Tipo | Rango / Valores | Descripción |
| --- | --- | --- | --- |
| `schemaVersion` | `Int` | `1` | Versión del esquema soportada. |
| `id` | `String` | Opcional (`[a-z0-9_-]`, máx. 48) | Identificador único del tema. |
| `name` | `String` | Máx. 64 caracteres | Nombre visible en la lista y vista previa. |
| `version` | `String` | Máx. 32 caracteres | Versión del tema (ej. `"1.0.0"`). |
| `mode` | `String` | `"light"`, `"dark"`, `"auto"` | Modo base del tema (`light`/`dark`/`auto`). |
| `colors.accent` | `String` | `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | Color de acento principal. |
| `colors.surface` | `String` | `"wallpaper"` o hex | Color base de tarjetas, dock y fondos translúcidos. |
| `colors.text` | `String` | `"wallpaper"` o hex | Color principal de texto e iconos. |
| `colors.scrim` | `String` | `"wallpaper"` o hex | Color del velo sobre el fondo de pantalla (alfa `0..140`, escalado por *Intensidad del velo*, máx. `+10` adaptativo arriba/abajo). |
| `colors.folderBorder` *(opcional)* | `String` | `"wallpaper"` o hex | Color del borde de la carpeta flotante y minimizada. |
| `colors.glassBorder` *(opcional)* | `String` | `"wallpaper"` o hex | Color del borde cristalino con degradado y brillo superior izquierdo. |
| `colors.appBarTint` *(opcional)* | `String` | `"wallpaper"` o hex | Tinte opcional del widget Barra de apps (liquid glass azul). |
| `transparency.dock` | `Float` | `0.0` .. `1.0` | Transparencia del dock / barras (`0` = opaco, `1` = totalmente transparente). |
| `transparency.drawer` | `Float` | `0.0` .. `1.0` | Transparencia del fondo del cajón de apps. |
| `transparency.settings` | `Float` | `0.0` .. `1.0` | Transparencia del fondo de Ajustes y sus tarjetas. |
| `transparency.folders` | `Float` | `0.0` .. `1.0` | Transparencia de tarjetas y ventana flotante de carpetas. |
| `transparency.widgets` *(opcional)* | `Float` | `0.0` .. `1.0` | Transparencia específica de los widgets propios (si falta, usa `folders`). |
| `blur.enabled` | `Boolean` | `true` / `false` | Activa o desactiva el desenfoque (anulado en perfil **Ligero**). |
| `blur.maxRadiusPx` | `Int` | `0` .. `80` | Radio máximo de desenfoque en píxeles (Android 12+). |
| `shapes.iconCornerRadiusDp` | `Float` | `0.0` .. `28.0` | Radio de esquina de los iconos de apps en dp. |
| `shapes.folderCornerRadiusDp` | `Float` | `0.0` .. `36.0` | Radio de esquina de carpetas minimizadas y tarjetas. |
| `shapes.floatingFolderCornerRadiusDp` *(opcional)* | `Float` | `0.0` .. `36.0` | Radio específico de la ventana de carpeta flotante (si falta, usa `folderCornerRadiusDp`). |
| `shapes.widgetCornerRadiusDp` *(opcional)* | `Float` | `0.0` .. `36.0` | Radio específico de los widgets propios (si falta, usa `folderCornerRadiusDp`). |
| `shapes.appBarCornerRadiusDp` *(opcional)* | `Float` | `0.0` .. `36.0` | Radio específico del widget Barra de apps (si falta, hereda `widgetCornerRadiusDp`). |
| `shapes.folderBorderWidthDp` *(opcional)* | `Float` | `0.0` .. `4.0` | Grosor del borde en carpeta flotante y minimizada (por defecto `1.2`). |
| `shapes.glassBorderWidthDp` *(opcional)* | `Float` | `0.0` .. `4.0` | Grosor del borde cristal en dock, widgets y carpetas (por defecto `1.25`). |
| `shapes.glassGlow` *(opcional)* | `Float` | `0.0` .. `1.0` | Intensidad del brillo superior izquierdo del estilo cristal (por defecto `0.55`). |
| `shapes.glassShadowAlpha` *(opcional)* | `Float` | `0.0` .. `1.0` | Opacidad de la sombra suave de cristal en Android 9+ (por defecto `0.26`). |
| `shapes.dockCornerRadiusDp` | `Float` | `0.0` .. `36.0` | Radio de esquina de la barra inferior y píldoras en dp. |
| `widgets.style` *(o `widgetStyle`, opcional)* | `String` | `"glass"`, `"solid"`, `"minimal"` | Estilo visual para widgets propios, dock y carpetas flotantes (por defecto `"glass"`). |
| `typography.fontFile` | `String?` | `null` o ruta `.ttf`/`.otf` | Fuente opcional incluida en el ZIP. |
| `typography.textScale` | `Float` | `0.75` .. `1.50` | Escala de tamaño del texto de iconos en escritorio y cajón. |
| `animations.profile` | `String` | `"light"`, `"balanced"`, `"full"` | Perfil de rendimiento/animación sugerido por el tema. |
| `animations.drawerDurationMs` | `Int` | `0` .. `600` | Duración base al abrir/cerrar el cajón (ms). |
| `animations.folderDurationMs` | `Int` | `0` .. `600` | Duración base al abrir una carpeta (ms). |
| `animations.folderOpenStyle` *(opcional)* | `String` | `"expand"`, `"spring"`, `"fade"` | Estilo de animación de apertura de carpeta flotante. |
| `animations.folderOpenDurationMs` *(opcional)* | `Int` | `0` .. `600` | Duración específica de la carpeta flotante (si falta, usa `folderDurationMs`). |
| `animations.launchDurationMs` | `Int` | `0` .. `600` | Duración base de la animación de apertura de app (ms). |
| `background.imageFile` | `String?` | `null` o ruta imagen | Imagen opcional de fondo dentro del ZIP (optimizada internamente a `background.webp`). |
| `background.scaleType` | `String` | `"centerCrop"` \| `"fitCenter"` | Escalado de la imagen de fondo opcional. |
| `background.focusX` *(opcional)* | `Float` | `0.0` .. `1.0` | Punto focal horizontal en `centerCrop` (`0.0` izquierda, `0.5` centro, `1.0` derecha). |
| `background.focusY` *(opcional)* | `Float` | `0.0` .. `1.0` | Punto focal vertical en `centerCrop` (`0.0` arriba, `0.5` centro, `1.0` abajo). |
| `icons.glassGrain` *(opcional)* | `Float` | `0.0` .. `0.08` | Opacidad del grano sutil monocromo en superficies de cristal (`0.03` por defecto; `0.0` en perfil Ligero). |

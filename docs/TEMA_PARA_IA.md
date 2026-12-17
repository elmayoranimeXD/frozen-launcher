# Frost Launcher — Guía Oficial de Temas para IA (`schemaVersion: 1`)

Este documento describe con exactitud el motor real de temas de **Frost Launcher** para que cualquier usuario o inteligencia artificial (Gemini, ChatGPT, Claude, etc.) pueda diseñar, generar, validar e importar temas compatibles sin errores.

---

## 1. ¿Qué es un tema de Frost Launcher?

Un tema de **Frost Launcher** es un paquete de configuración visual compuesto **únicamente por datos estáticos**:
- Un archivo obligatorio `theme.json` con la definición de colores, transparencias, desenfoque, formas, estilo cristal, tipografía y animaciones.
- Recursos multimedia opcionales: una imagen de fondo y/o una fuente tipográfica.

**Regla estricta de seguridad:** un tema **nunca contiene ni ejecuta código**. Frost Launcher rechaza automáticamente cualquier paquete que incluya archivos ejecutables, scripts o binarios (`.dex`, `.jar`, `.so`, `.apk`, `.sh`, `.js`, etc.).

También es posible importar un tema **sin ZIP**, pegando directamente el contenido de `theme.json` en Ajustes > Temas > **Pegar JSON**, y elegir opcionalmente una imagen de fondo aparte desde el selector de archivos del sistema.

---

## 2. Estructura del ZIP y rutas permitidas

El archivo `.zip` puede importarse desde **Ajustes > Temas > Importar .zip**.

```text
mi_tema.zip
├── theme.json              (obligatorio en la raíz, máx. 128 KB)
├── background.webp         (opcional, nombre libre en ruta relativa; máx. 20 MB, se optimiza a WebP)
└── fonts/
    └── mi_fuente.ttf       (opcional, nombre libre en ruta relativa; máx. 2 MB)
```

### Reglas de nombres y rutas de archivos
- `theme.json` debe estar **exactamente en la raíz del ZIP** (`theme.json`).
- Las rutas de `background.imageFile` y `typography.fontFile` deben ser **rutas relativas simples** dentro del ZIP (por ejemplo `"background.webp"`, `"assets/fondo.jpg"`, `"fonts/inter.ttf"`).
- **Prohibido (rechazo inmediato por seguridad):**
  - Rutas con `..` (path traversal / Zip Slip).
  - Rutas que empiecen por `/`.
  - Rutas que contengan barras invertidas `\`.
  - Caracteres de control en nombres de archivo o rutas.
- **Extensiones permitidas en el ZIP:**
  - `.json` (solo `theme.json` se procesa como definición del tema; otros `.json` auxiliares no ejecutables se omiten).
  - Imágenes: `.webp`, `.png`, `.jpg`, `.jpeg`.
  - Fuentes: `.ttf`, `.otf`.
- Se omiten automáticamente metadatos inofensivos de empaquetadores (`__MACOSX/`, `.DS_Store`), pero **cualquier otra extensión distinta** provoca el rechazo inmediato del paquete.

---

## 3. `schemaVersion` y compatibilidad

- `schemaVersion` es **obligatorio** y debe ser exactamente el entero `1`.
- Cualquier valor distinto de `1` (o ausencia del campo) es un **error bloqueante** que impide importar el tema.
- **Compatibilidad hacia delante (campos desconocidos):** cualquier clave desconocida en `theme.json` (en la raíz o en secciones) **se ignora y genera una advertencia no bloqueante**, permitiendo importar el tema sin romperlo.
- **Ajuste automático de rangos:** los valores numéricos fuera del rango permitido en `theme.json` **se ajustan (`clamp`) al mínimo o máximo válido** y generan una **advertencia clara** en el informe de validación.

---

## 4. Todos los campos admitidos en `theme.json`

A continuación se listan todos los campos reales leídos por `ThemeJsonCodec.kt` y `FrostThemeModels.kt`:

### 4.1. Metadatos en la raíz

| Campo | Tipo | Obligatorio | Rango / Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `schemaVersion` | `Int` | **Sí** | `1` | *(obligatorio)* | Versión del esquema soportada por el motor. |
| `id` | `String` | No | `[a-z0-9_-]`, máx. `48` caracteres | Derivado de `name` | Identificador interno limpio (minúsculas y guiones bajos). |
| `name` | `String` | **Sí** | Texto no vacío, máx. `64` caracteres | *(obligatorio)* | Nombre visible en la lista, vista previa y barra de deshacer. |
| `version` | `String` | No | Texto máx. `32` caracteres | `"1.0.0"` | Versión legible del tema. |
| `mode` | `String` | No | `"light"`, `"dark"`, `"auto"` | `"auto"` | Modo base (`light` claro, `dark` oscuro, `auto` sigue el sistema). También acepta alias internos `"system"`, `"claro"`, `"oscuro"`, `"automatico"`. |
| `widgetStyle` | `String` | No | `"glass"`, `"solid"`, `"minimal"` | `"glass"` | Alias en raíz equivalente a `widgets.style` (tiene prioridad `widgets.style` si ambos existen). |

### 4.2. Colores (`colors`)

Todos los colores aceptan:
- `"wallpaper"` (o `"from_wallpaper"`, `"desde_fondo"`): toma dinámicamente el color extraído del fondo de pantalla actual (`WallpaperColorResolver`).
- Color fijo hexadecimal `#RRGGBB` (opaco) o `#AARRGGBB` (con canal alfa).

Si falta algún campo obligatorio de paleta o un color tiene sintaxis inválida, se usa `"wallpaper"` (generando advertencia si el texto era inválido).

| Campo | Tipo | Obligatorio | Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `colors.accent` | `String` | No | `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `"wallpaper"` | Color de acento principal (iconos activos, controles, barras de progreso, indicadores). |
| `colors.surface` | `String` | No | `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `"wallpaper"` | Color base de superficies translúcidas (cajón, ajustes, dock, tarjetas y widgets). |
| `colors.text` | `String` | No | `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `"wallpaper"` | Color principal de textos y tintes de iconos. |
| `colors.scrim` | `String` | No | `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `"wallpaper"` | Color del velo sobre el fondo de pantalla (admite alfa desde `0` hasta `140`, escalado por **Intensidad del velo** —`25%` por defecto— más un refuerzo adaptativo máx. `+10` tras reloj y dock). |
| `colors.folderBorder` | `String?` | No | `null`, `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `null` | Color opcional del borde en carpetas minimizadas y abiertas. Si es `null`, usa un contorno derivado de `text`. |
| `colors.glassBorder` | `String?` | No | `null`, `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `null` | Color opcional del borde luminoso cristal en dock, widgets y carpeta abierta. Si es `null`, se calcula según el modo claro/oscuro y `accent`. |
| `colors.appBarTint` | `String?` | No | `null`, `"wallpaper"` o `#RRGGBB` / `#AARRGGBB` | `null` | Tinte opcional para el widget **Barra de apps** (liquid glass azul por defecto si es `null`). |

### 4.3. Transparencias (`transparency`)

En Frost Launcher la transparencia sigue la escala: **`0.0` = totalmente opaco** (`alpha = 255`) y **`1.0` = totalmente transparente** (`alpha = 0`). Fórmula real: `alpha = ((1.0 - transparency) * 255).toInt()`.

| Campo | Tipo | Obligatorio | Rango permitido | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `transparency.dock` | `Float` | No | `0.0` .. `1.0` | `0.18` | Transparencia de la barra de búsqueda superior, píldoras rápidas y dock inferior. |
| `transparency.drawer` | `Float` | No | `0.0` .. `1.0` | `0.24` | Transparencia del velo/fondo del cajón de aplicaciones. |
| `transparency.settings` | `Float` | No | `0.0` .. `1.0` | `0.16` | Transparencia del fondo y tarjetas de Ajustes. |
| `transparency.folders` | `Float` | No | `0.0` .. `1.0` | `0.20` | Transparencia de la ventana de carpeta flotante y tarjetas. |
| `transparency.widgets` | `Float?` | No | `null` o `0.0` .. `1.0` | `null` (hereda `folders`) | Transparencia específica de los widgets propios del escritorio. |

### 4.4. Desenfoque (`blur`)

El desenfoque nativo de ventana y contenido requiere **Android 12+** (en Android 8–11 se usa solo la capa translúcida del tema).

| Campo | Tipo | Obligatorio | Rango permitido | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `blur.enabled` | `Boolean` | No | `true` / `false` | `true` | Habilita o deshabilita el desenfoque (anulado a `false` si el perfil es `light`). |
| `blur.maxRadiusPx` | `Int` | No | `0` .. `80` | `56` | Radio máximo de desenfoque en píxeles (limitado a `48` px en perfil `balanced`). |

### 4.5. Formas, radios y estilo cristal (`shapes`)

| Campo | Tipo | Obligatorio | Rango permitido | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `shapes.iconCornerRadiusDp` | `Float` | No | `0.0` .. `28.0` | `14.0` | Radio de esquina de los iconos de apps y contenedores de icono en dp. |
| `shapes.folderCornerRadiusDp` | `Float` | No | `0.0` .. `36.0` | `24.0` | Radio de esquina general de carpetas minimizadas y tarjetas. |
| `shapes.dockCornerRadiusDp` | `Float` | No | `0.0` .. `36.0` | `26.0` | Radio de esquina del dock, barra de búsqueda y botones/píldoras del inicio. |
| `shapes.floatingFolderCornerRadiusDp` | `Float?` | No | `null` o `0.0` .. `36.0` | `null` (hereda `folderCornerRadiusDp`) | Radio de esquina específico de la ventana flotante de carpeta abierta. |
| `shapes.widgetCornerRadiusDp` | `Float?` | No | `null` o `0.0` .. `36.0` | `null` (hereda `folderCornerRadiusDp`) | Radio de esquina específico de los widgets propios. |
| `shapes.appBarCornerRadiusDp` | `Float?` | No | `null` o `0.0` .. `36.0` | `null` (hereda `widgetCornerRadiusDp`) | Radio de esquina específico del widget **Barra de apps**. |
| `shapes.folderBorderWidthDp` | `Float` | No | `0.0` .. `4.0` | `1.2` | Grosor del borde en carpetas minimizadas y ventana de carpeta flotante (dp). |
| `shapes.glassBorderWidthDp` | `Float` | No | `0.0` .. `4.0` | `1.25` | Grosor del trazo cristalino en dock, widgets y carpetas (dp). |
| `shapes.glassGlow` | `Float` | No | `0.0` .. `1.0` | `0.55` | Intensidad del reflejo/brillo superior izquierdo en `GlassCardDrawable`. |
| `shapes.glassShadowAlpha` | `Float` | No | `0.0` .. `1.0` | `0.26` | Opacidad de la sombra ambiente y puntual de tarjetas de cristal (Android 9+). |

### 4.6. Estilo de widgets y contenedores (`widgets`)

| Campo | Tipo | Obligatorio | Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `widgets.style` | `String` | No | `"glass"`, `"solid"`, `"minimal"` | `"glass"` | Controla cómo `GlassCardDrawable` y `BlurHelper.applyGlassSurface` dibujan widgets propios, dock y carpetas flotantes: `"glass"` añade degradado translúcido + reflejo + borde luminoso; `"solid"` usa relleno sólido más opaco y borde uniforme discreto; `"minimal"` reduce relleno, reflejo y elevación al mínimo. |

### 4.7. Tipografía (`typography`)

| Campo | Tipo | Obligatorio | Rango / Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `typography.fontFile` | `String?` | No | `null` o ruta relativa `.ttf` / `.otf` | `null` | Fuente personalizada dentro del ZIP (se valida cabecera binaria TrueType/OpenType antes de cargar). |
| `typography.textScale` | `Float` | No | `0.75` .. `1.50` | `1.0` | Escala multiplicadora de texto en escritorio, cajón y widgets. |

### 4.8. Animaciones y perfil de rendimiento (`animations`)

| Campo | Tipo | Obligatorio | Rango / Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `animations.profile` | `String` | No | `"light"`, `"balanced"`, `"full"` | `"balanced"` | Perfil sugerido por el tema (ver sección de perfiles abajo). |
| `animations.drawerDurationMs` | `Int` | No | `0` .. `600` | `220` | Duración base al abrir/cerrar el cajón de apps (ms). |
| `animations.folderDurationMs` | `Int` | No | `0` .. `600` | `190` | Duración base al abrir/cerrar carpetas (ms). |
| `animations.launchDurationMs` | `Int` | No | `0` .. `600` | `200` | Duración base de la animación de lanzamiento de apps (ms). |
| `animations.folderOpenStyle` | `String` | No | `"expand"`, `"spring"`, `"fade"` | `"expand"` | Estilo de animación al expandir la carpeta flotante desde su icono. |
| `animations.folderOpenDurationMs` | `Int?` | No | `null` o `0` .. `600` | `null` (hereda `folderDurationMs`) | Duración específica de apertura de carpeta flotante (ms). |

### 4.9. Fondo opcional (`background`)

| Campo | Tipo | Obligatorio | Valores permitidos | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `background.imageFile` | `String?` | No | `null` o ruta `.webp`/`.png`/`.jpg`/`.jpeg` | `null` | Imagen de fondo integrada en el ZIP (se optimiza automáticamente a `background.webp` a la resolución de pantalla del dispositivo, sin ampliar imágenes menores). Si es `null`, se muestra el wallpaper real del sistema. |
| `background.scaleType` | `String` | No | `"centerCrop"`, `"fitCenter"` | `"centerCrop"` | Modo de escalado del fondo (acepta cualquier relación de aspecto). |
| `background.focusX` | `Float` | No | `0.0` .. `1.0` | `0.5` | Punto focal horizontal al recortar con `centerCrop` (`0.0` izquierda, `0.5` centro, `1.0` derecha). |
| `background.focusY` | `Float` | No | `0.0` .. `1.0` | `0.5` | Punto focal vertical al recortar con `centerCrop` (`0.0` arriba, `0.5` centro, `1.0` abajo). |

### 4.10. Iconos y grano cristalino (`icons`)

| Campo | Tipo | Obligatorio | Rango permitido | Predeterminado | Descripción |
| --- | --- | --- | --- | --- | --- |
| `icons.glassGrain` | `Float` | No | `0.0` .. `0.08` | `0.03` | Opacidad del grano sutil monocromo sobre superficies de cristal (`0.0` desactivado; en perfil `light` se anula automáticamente a `0.0`). |

---

## 5. Perfiles de rendimiento, desenfoque y efectos de cristal

Frost Launcher combina las preferencias del tema con el perfil de rendimiento (`animations.profile`):

1. **`light` (Ligero):**
   - Fuerza `blurEnabled = false` y `blurMaxRadiusPx = 0` (solo velo oscuro/translúcido en carpetas, cajón y ajustes).
   - Multiplica las duraciones de animación por `0.45x`.
   - Reduce la elevación/sombra de cristal (`0.45x`) y desactiva animadores de listas.
2. **`balanced` (Equilibrado, predeterminado):**
   - Mantiene `blur.enabled` y limita el desenfoque a **máx. `48` px**.
   - En carpetas flotantes aplica el desenfoque de forma fija al terminar la animación (nunca fotograma a fotograma).
   - Multiplica las duraciones por `1.0x`.
3. **`full` (Completo):**
   - Usa hasta `blur.maxRadiusPx` completo (`0..80` px).
   - Habilita desenfoque animado por pasos en apertura de carpetas flotantes y los ganchos `allowParallaxHook` / `allowParticlesHook`.
   - Multiplica las duraciones por `1.25x`.

**Nota importante sobre widgets:** los widgets propios nunca aplican `RenderEffect` individual ni animaciones continuas en segundo plano; su apariencia translúcida y luminosa proviene de `GlassCardDrawable` (degradado vertical + brillo superior izquierdo + borde degradado + sombra suave opcional).

---

## 6. Límites técnicos y resoluciones recomendadas (TECNO KJ6 y otros)

### Límites estrictos del validador (`ThemePackageManager.kt`)
- **Tamaño máximo del archivo ZIP:** `24 MB` (`24 * 1024 * 1024` bytes descomprimidos en total).
- **Número máximo de entradas en el ZIP:** `24` archivos.
- **Tamaño máximo de `theme.json`:** `128 KB` (`131 072` bytes).
- **Tamaño máximo de imagen de fondo:** `20 MB` en disco (`20 971 520` bytes), cualquier relación de aspecto, hasta **`16384 px`** por lado y **`120 MP`** (`120 000 000` píxeles totales). Los límites se inspeccionan primero sin cargar píxeles (`inJustDecodeBounds`).
- **Presupuesto RAM y copia diaria optimizada:** la imagen de fondo nunca se carga entera en RAM; se decodifica al lado largo real de la pantalla del dispositivo (+`10%` de margen, techo `MAX_BG_DIMENSION_PX = 2880` px, nunca ampliando por encima del origen) con `ImageDecoder.setTargetSize` o `createScaledBitmap` con filtro en **`Bitmap.Config.ARGB_8888`** (promovida a **`Bitmap.Config.HARDWARE`** para mostrarla con filtrado bilineal y matriz de recorte cacheada), manteniendo una única copia en RAM dentro de **`<= 16 MB`** (`MAX_DECODED_BG_MEMORY_BYTES`). Se guarda en `background.webp` (WebP calidad `92`) y la luminosidad se calcula aparte sobre una copia minúscula (`~48×84 px`).
- **Tamaño máximo de fuente (`.ttf` / `.otf`):** `2 MB` (`2 097 152` bytes), con firma binaria válida (`00010000`, `OTTO`, `true`, `typ1` o `ttcf`).

### Resoluciones recomendadas de imagen de fondo
- **Cualquier relación de aspecto soportada:** puedes incluir imágenes panorámicas, cuadradas o verticales (con `focusX` y `focusY` para elegir la zona importante en `centerCrop`), siempre `<= 20 MB`, `<= 16384 px` por lado y `<= 120 MP`.
- **TECNO KJ6 (Android 13, pantalla 20.5:9 / ~1080 × 2460 px):**
  - El importador decodifica y guarda una copia diaria en **`.webp`** ajustada al lado largo real de la pantalla (`~1080 × 2460 px` con margen, calidad `92`, `ARGB_8888`) para evitar borrosidad y bandas manteniendo 60 fps fluidos.
  - **Recomendación óptima si generas desde cero:** `1080 × 2460` (o `1080 × 2400`) en **`.webp`** (calidad `92%`, ~`250–900 KB`).
- **Tablets / pantallas anchas:**
  - `2560 × 1600` o `1920 × 1200` en `.webp`.

---

## 7. Dos ejemplos completos y válidos de `theme.json`

### Ejemplo 1: Tema claro (`frost_nieve_minimal`)

```json
{
  "schemaVersion": 1,
  "id": "frost_nieve_minimal",
  "name": "Frost Nieve Cristal",
  "version": "1.0.0",
  "mode": "light",
  "colors": {
    "accent": "#FF0B6E8C",
    "surface": "#FFF2F8FC",
    "text": "#FF122028",
    "scrim": "#2E0B1A26",
    "folderBorder": "#550B6E8C",
    "glassBorder": "#AAFFFFFF"
  },
  "transparency": {
    "dock": 0.18,
    "drawer": 0.20,
    "settings": 0.14,
    "folders": 0.18,
    "widgets": 0.22
  },
  "blur": {
    "enabled": true,
    "maxRadiusPx": 48
  },
  "shapes": {
    "iconCornerRadiusDp": 16.0,
    "folderCornerRadiusDp": 24.0,
    "dockCornerRadiusDp": 28.0,
    "floatingFolderCornerRadiusDp": 26.0,
    "widgetCornerRadiusDp": 24.0,
    "folderBorderWidthDp": 1.2,
    "glassBorderWidthDp": 1.3,
    "glassGlow": 0.65,
    "glassShadowAlpha": 0.22
  },
  "widgets": {
    "style": "glass"
  },
  "typography": {
    "fontFile": null,
    "textScale": 1.0
  },
  "animations": {
    "profile": "balanced",
    "drawerDurationMs": 210,
    "folderDurationMs": 180,
    "launchDurationMs": 190,
    "folderOpenStyle": "expand",
    "folderOpenDurationMs": 190
  },
  "background": {
    "imageFile": null,
    "scaleType": "centerCrop"
  },
  "icons": {
    "glassGrain": 0.025
  }
}
```

### Ejemplo 2: Tema oscuro (`frost_medianoche_cristal`)

```json
{
  "schemaVersion": 1,
  "id": "frost_medianoche_cristal",
  "name": "Frost Medianoche Cristal",
  "version": "1.0.0",
  "mode": "dark",
  "colors": {
    "accent": "#FF38BDF8",
    "surface": "#FF0E1726",
    "text": "#FFF1F5F9",
    "scrim": "#58060B14",
    "folderBorder": "#6638BDF8",
    "glassBorder": "#78FFFFFF"
  },
  "transparency": {
    "dock": 0.24,
    "drawer": 0.26,
    "settings": 0.18,
    "folders": 0.22,
    "widgets": 0.26
  },
  "blur": {
    "enabled": true,
    "maxRadiusPx": 64
  },
  "shapes": {
    "iconCornerRadiusDp": 14.0,
    "folderCornerRadiusDp": 24.0,
    "dockCornerRadiusDp": 26.0,
    "floatingFolderCornerRadiusDp": 28.0,
    "widgetCornerRadiusDp": 24.0,
    "folderBorderWidthDp": 1.25,
    "glassBorderWidthDp": 1.4,
    "glassGlow": 0.72,
    "glassShadowAlpha": 0.34
  },
  "widgets": {
    "style": "glass"
  },
  "typography": {
    "fontFile": null,
    "textScale": 1.05
  },
  "animations": {
    "profile": "full",
    "drawerDurationMs": 230,
    "folderDurationMs": 200,
    "launchDurationMs": 200,
    "folderOpenStyle": "spring",
    "folderOpenDurationMs": 220
  },
  "background": {
    "imageFile": null,
    "scaleType": "centerCrop"
  },
  "icons": {
    "glassGrain": 0.035
  }
}
```

---

## Cómo pedir un tema a una IA

Copia este texto completo junto con tu petición (estilo, colores o estética deseada) en Gemini o ChatGPT:

```text
Actúa como diseñador de temas para Frost Launcher (Android, schemaVersion = 1).
Te adjunto o pego las reglas exactas de TEMA_PARA_IA.md.

Quiero un tema con el siguiente estilo:
[DESCRIBE AQUÍ TU IDEA: por ejemplo "Minimalista nórdico oscuro en azul glaciar", "Pastel cálido estilo cristal", etc.]

Responde OBLIGATORIAMENTE en este orden exacto:
1. Primero describe la paleta de colores elegida (accent, surface, text, scrim y bordes con sus códigos hexadecimales), la composición visual (contraste claro/oscuro, transparencias 0=opaco..1=transparente, radios y estilo glass/solid/minimal) y los recursos visuales opcionales recomendados (resolución 1080x2460 .webp recomendada para TECNO KJ6 y si requiere fuente .ttf/.otf).
2. Después entrega la estructura completa del archivo ZIP (árbol de carpetas y nombres exactos en rutas relativas sin '..' ni '/').
3. Por último entrega el archivo `theme.json` completo, válido para `schemaVersion: 1`, respetando exactamente todos los nombres de campos y rangos permitidos en Frost Launcher (si no adjunto archivos reales de imagen o fuente, pon `"imageFile": null` y `"fontFile": null`).
```

---

## 8. Lista de comprobación final antes de importar o empaquetar

- [ ] `theme.json` es JSON válido sin comentarios ni comas finales, y está en la raíz del `.zip` (<= `128 KB`).
- [ ] `schemaVersion` es exactamente `1` y `name` no está vacío (<= `64` caracteres).
- [ ] `mode` es `"light"`, `"dark"` o `"auto"`.
- [ ] Todos los colores son `"wallpaper"` o hex válidos (`#RRGGBB` / `#AARRGGBB`).
- [ ] Todas las `transparency.*` y `shapes.glassGlow` / `shapes.glassShadowAlpha` están entre `0.0` y `1.0` (`0.0` = opaco, `1.0` = transparente).
- [ ] `blur.maxRadiusPx` está entre `0` y `80`.
- [ ] `shapes.iconCornerRadiusDp` está entre `0.0` y `28.0`; radios de carpetas/dock/widgets entre `0.0` y `36.0`; grosores de borde entre `0.0` y `4.0`.
- [ ] `typography.textScale` está entre `0.75` y `1.50`.
- [ ] `animations.drawerDurationMs`, `folderDurationMs`, `launchDurationMs` y `folderOpenDurationMs` están entre `0` y `600`.
- [ ] `widgets.style` es `"glass"`, `"solid"` o `"minimal"`, y `animations.folderOpenStyle` es `"expand"`, `"spring"` o `"fade"`.
- [ ] Si `background.imageFile` no es `null`, la imagen existe en esa ruta relativa dentro del ZIP, mide `<= 20 MB`, `<= 16384 px` por lado, `<= 120 MP` y es `.webp`/`.png`/`.jpg`/`.jpeg` (se optimizará a `background.webp` en `ARGB_8888`, calidad `92`, ajustada a la resolución real de pantalla sin ampliar imágenes menores). `focusX` y `focusY` son opcionales entre `0.0` y `1.0`.
- [ ] Si incluyes `icons.glassGrain`, debe estar entre `0.0` y `0.08` (predeterminado `0.03`).
- [ ] Si `typography.fontFile` no es `null`, el archivo existe en esa ruta relativa dentro del ZIP, mide `<= 2 MB` y es una fuente `.ttf` o `.otf` auténtica.
- [ ] El ZIP completo tiene `<= 24` entradas, suma `<= 24 MB` descomprimido y **no contiene código ni ejecutables**.

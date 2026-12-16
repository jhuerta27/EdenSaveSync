<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="120" height="120" alt="Eden Save Sync Logo">
</p>

<h1 align="center">Eden Save Sync 🔄🎮</h1>

<p align="center">
  <b>Guarda en la nube y sincroniza automáticamente tus partidas entre todos tus dispositivos Android a través de distintos emuladores, aplicaciones y consolas usando tu propio Google Drive.</b>
</p>

<p align="center">
  <a href="https://github.com/jhuerta27/EdenSaveSync/releases"><img src="https://img.shields.io/badge/version-v1.0.8-blue.svg" alt="Version"></a>
  <a href="https://developer.android.com"><img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg?logo=android&logoColor=white" alt="Android 8.0+"></a>
  <a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin-Android-7F52FF.svg?logo=kotlin&logoColor=white" alt="Kotlin"></a>
  <a href="https://developer.android.com/compose"><img src="https://img.shields.io/badge/Jetpack-Compose-4285F4.svg?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-green.svg" alt="MIT License"></a>
</p>

---

Empieza una partida en tu teléfono, plegable, tablet o consola portátil Android y continúala exactamente donde la dejaste en otro dispositivo o emulador — **sin cables, sin PC, sin root y sin servidores externos**.

> Compatible con cualquier teléfono, plegable, tablet o consola portátil Android (con soporte completo para pantalla táctil y mando/gamepad).

## 🎮 Consolas y aplicaciones soportadas

La aplicación organiza tus carpetas locales por plataforma y separa automáticamente las partidas en subcarpetas dentro de Google Drive:

| Consola | Emulador / Aplicación | Paquete Android | Método de acceso | Subcarpeta en Drive |
| :--- | :--- | :--- | :--- | :--- |
| **PlayStation (PS1)** | **ARMSX1** | `com.nanodata.armsx` | Shizuku *(Android 11+)* / SAF directo | `EdenSaveSync/PS1/` |
| **PlayStation 2 (PS2)** | **ARMSX2** | `come.nanodata.armsx2` | Shizuku *(Android 11+)* / SAF directo | `EdenSaveSync/PS2/` |
| **PlayStation 3 (PS3)** | **ARMSX3** | `com.armsx3` *(y `com.armsx3.play`)* | SAF con carpeta personalizada *(recomendado sin root)* / Shizuku *(solo lectura/subida sin root)* | `EdenSaveSync/PS3/` |
| **Nintendo Switch** | **Eden** *(y variantes compatibles)* | `dev.eden.eden_emulator` | Proveedor nativo de documentos / SAF | `EdenSaveSync/Switch/` |
| **Nintendo Switch** | **Peanuts Native** | `dev.nxnative.android.peanuts` | Shizuku *(Android 11+)* / SAF directo | `EdenSaveSync/Switch/` |
| **Nintendo Switch 2** | **Banana Native** | `dev.bananative.android` | Shizuku *(Android 11+)* / SAF directo | `EdenSaveSync/Switch 2/` |
| **Nintendo Switch 2** | **Asterwake** | `dev.asterwake.android` | Shizuku *(Android 11+)* / SAF directo | `EdenSaveSync/Switch 2/` |

- Los emuladores y aplicaciones de la **misma consola** (por ejemplo, **Eden** y **Peanuts Native** en Switch, o **Banana Native** y **Asterwake** en Switch 2) sincronizan y replican sus partidas entre sí de forma unificada.
- Las partidas de **consolas distintas** (**PS1**, **PS2**, **PS3**, **Switch** y **Switch 2**) se mantienen completamente aisladas tanto en Google Drive como en las copias de seguridad locales.
- La arquitectura está preparada para incorporar en el futuro nuevas consolas y emuladores así como más proveedores de almacenamiento remoto.

## 📸 Capturas de pantalla

| Pantalla principal | Ajustes y automatización |
| :---: | :---: |
| ![Pantalla principal](docs/screenshots/home.png) | ![Ajustes](docs/screenshots/settings.png) |

## 🚀 Cómo empezar (en 3 pasos)

### 1. Descarga e instala la app
1. Ve a la sección [**Releases**](https://github.com/jhuerta27/EdenSaveSync/releases) de este repositorio y descarga el último archivo `.apk`.
2. Ábrelo en tu dispositivo Android para instalarlo *(requiere Android 8.0 o superior y tener instalada al menos una de las aplicaciones o emuladores soportados)*.

### 2. Vincula tus carpetas de partidas locales
En la sección **CARPETAS LOCALES**, despliega las plataformas que utilices en ese dispositivo y vincula las carpetas que necesites (basta con vincular al menos una):

#### PlayStation (PS1) → ARMSX1 *(Shizuku en Android 11+ o SAF directo)*
ARMSX1 (`com.nanodata.armsx`) guarda por defecto las **tarjetas de memoria** (`psxlab/cards/` o `memcards/`) y los **estados guardados rápidos** (`psxlab/states/` o `sstates/`) dentro de `Android/data/com.nanodata.armsx/files/` (o en la carpeta personalizada de datos que hayas elegido en ARMSX1):

1. Despliega **PS1** dentro de **CARPETAS LOCALES** y toca en **«ARMSX1»**.
2. Elige el método de acceso:
   - **Con Shizuku (recomendado para `Android/data` en Android 11–16)**: con **Shizuku** iniciado mediante *Depuración inalámbrica*, pulsa **«Conectar con Shizuku»** para acceder automáticamente tanto a las tarjetas de memoria como a los estados guardados.
   - **Con selector SAF directo (consolas Android o carpeta personalizada de ARMSX1)**: pulsa **«Abrir carpeta files de ARMSX1 o personalizada»** y selecciona la carpeta raíz de datos de ARMSX1.
3. La app controla y sincroniza automáticamente ambos tipos en `EdenSaveSync/PS1/`:
   - **Tarjetas de memoria (`psxlab/cards/` y `memcards/`)**: archivos `.mcd` / `.mcr` / `.srm` / `.gme` / `.ps1` y tarjetas en formato carpeta. La app inspecciona en modo solo lectura las partidas dentro de cada tarjeta de memoria de 128 KiB para mostrar qué juegos contiene y **oculta automáticamente las tarjetas vacías** (salvo si en Google Drive existe una versión con partidas guardadas desde otro dispositivo).
   - **Estados guardados rápidos (`psxlab/states/` y `sstates/`)**: archivos `.psxlabstate` (con sus miniaturas `.png` y reconocimiento automático del título a partir del serial de la cabecera) así como `.swanstate`, `.sav`, `.p1s` o `.psxs` agrupados por juego. *(Conviene mantener también guardados en tarjeta de memoria, ya que los estados dependen de la versión de ARMSX1 y de la arquitectura del dispositivo).*

#### PlayStation 2 (PS2) → ARMSX2 *(Shizuku en Android 11+ o SAF directo)*
ARMSX2 (`come.nanodata.armsx2`) guarda por defecto las **tarjetas de memoria** (`memcards/`) y los **estados guardados rápidos** (`sstates/`) dentro de `Android/data/come.nanodata.armsx2/files/` (o en la carpeta personalizada de datos que hayas elegido en ARMSX2):

1. Despliega **PS2** dentro de **CARPETAS LOCALES** y toca en **«ARMSX2»**.
2. Elige el método de acceso:
   - **Con Shizuku (recomendado para `Android/data` en Android 11–16)**: con **Shizuku** iniciado mediante *Depuración inalámbrica*, pulsa **«Conectar con Shizuku»** para acceder automáticamente tanto a `memcards/` como a `sstates/`.
   - **Con selector SAF directo (consolas Android o carpeta personalizada de ARMSX2)**: pulsa **«Abrir carpeta files de ARMSX2 o personalizada»** y selecciona la carpeta raíz de datos de ARMSX2 que contiene `memcards` y `sstates`.
3. La app controla y sincroniza automáticamente ambos tipos en `EdenSaveSync/PS2/`:
   - **Tarjetas de memoria (`memcards/`)**: archivos `.ps2` / `.mcd` / `.mcr` y *Folder Memory Cards*. La app inspecciona en modo solo lectura las partidas dentro de cada `.ps2` para mostrar qué juegos contiene y **oculta automáticamente las tarjetas vacías** (salvo si en Google Drive existe una versión con partidas guardadas desde otro dispositivo).
   - **Estados guardados rápidos (`sstates/`)**: archivos `.p2s` agrupados por juego y subidos mediante transferencia resumible para archivos grandes. *(Conviene mantener también guardados en tarjeta de memoria, ya que los `.p2s` ocupan más espacio y dependen de la versión de ARMSX2).*

#### PlayStation 3 (PS3) → ARMSX3 *(carpeta personalizada por SAF recomendada sin root; Shizuku para `Android/data`)*
ARMSX3 (`com.armsx3` y variante Google Play `com.armsx3.play`, basado en RPCS3) guarda las **partidas de PS3** (`config/dev_hdd0/home/00000001/savedata/`) y los **estados guardados** (`config/savestates/`) dentro de `Android/data/com.armsx3/files/` o en la carpeta personalizada de datos configurada en ARMSX3:

> **⚠️ Nota importante sobre permisos en ARMSX3:** el motor nativo de RPCS3 dentro de ARMSX3 crea `savedata/` y `savestates/` con permisos POSIX `0750` (sin escritura de grupo). En `Android/data/`, **Shizuku sin root solo puede leer y subir partidas**, pero Android bloquea la escritura al intentar descargarlas. Para **sincronización bidireccional completa sin root**, configura una **carpeta de datos personalizada en ARMSX3 fuera de `Android/data/`** (por ejemplo `/storage/emulated/0/ARMSX3`) y vincúlala mediante **SAF directo** *(si usas Shizuku con root, la escritura en `Android/data/` sí funciona directamente)*.

1. Despliega **PS3** dentro de **CARPETAS LOCALES** y toca en **«ARMSX3»**.
2. Elige el método de acceso:
   - **Con selector SAF directo (recomendado sin root)**: configura en ARMSX3 una carpeta de datos personalizada fuera de `Android/data/` (p. ej. `ARMSX3/`), pulsa **«Abrir carpeta personalizada o files de ARMSX3»** y selecciónala para tener lectura y escritura completas.
   - **Con Shizuku (`Android/data/com.armsx3/files`)**: con **Shizuku** iniciado mediante *Depuración inalámbrica*, pulsa **«Conectar con Shizuku»** para leer y subir partidas automáticamente *(la escritura directa en `Android/data/` requiere Shizuku en modo root)*.
3. La app controla y sincroniza automáticamente ambos tipos en `EdenSaveSync/PS3/`:
   - **Partidas guardadas (`config/dev_hdd0/home/<usuario>/savedata/`)**: agrupa todas las carpetas de guardado de cada juego por su Title ID PS3 (p. ej. `BLUS30732-AUTO/`, `BLUS30732-00/`, `MRTC00003-00/`), conservando intactos los nombres exactos de carpeta y leyendo `PARAM.SFO` para reconocer el título incluso si no está en el catálogo.
   - **Estados guardados (`config/savestates/<TITLE_ID>/`)**: sincroniza estados `.SAVESTAT` / `.SAVESTAT.zst` / `.SAVESTAT.gz` y las ranuras numeradas de `armsx3_slots/` (con sus miniaturas `.thumb`) mediante transferencia resumible. *(Conviene mantener también guardados normales en `savedata/`, ya que los estados de PS3 ocupan mucho espacio y dependen de la versión de ARMSX3).*

#### Nintendo Switch → Eden
1. Despliega **Switch** y toca en **«Eden»**.
2. En el selector de archivos de Android:
   - **En Android 14, 15 o 16 (recomendado)**: abre el menú lateral (`☰`), elige **Eden**, entra en `nand → user → save` y pulsa **«Usar esta carpeta»**.
   - **En consolas Android o rutas personalizadas**: también puedes seleccionar directamente `Android/data/dev.eden.eden_emulator/files/nand/user/save`.

#### Nintendo Switch → Peanuts Native *(requiere Shizuku en Android 11+)*
Peanuts Native (`dev.nxnative.android.peanuts`) guarda las partidas en `Android/data/dev.nxnative.android.peanuts/files/saves/` y actualmente no expone un proveedor de documentos (`DocumentsProvider`). Como Android 11+ restringe el acceso a `Android/data/` desde el selector de archivos, **es necesario usar [Shizuku](https://shizuku.rikka.app/)** en teléfonos Android 11–16 (como Samsung Galaxy):

1. Instala la app **Shizuku** e iníciala desde el propio móvil usando **Depuración inalámbrica** *(sin root ni PC)*.
2. En **Eden Save Sync**, despliega **Switch** y toca en **«Peanuts Native»**.
3. Pulsa **«Conectar con Shizuku»** y acepta el permiso en el diálogo de Shizuku. La app quedará vinculada automáticamente como **«Vinculada (Shizuku)»**.
4. *(Alternativa)* En consolas Android sin restricción en `Android/data` o si usas una carpeta personalizada, puedes utilizar el botón **«Abrir carpeta saves o personalizada»** (selector SAF).

#### Nintendo Switch 2 → Banana Native y Asterwake *(requiere Shizuku en Android 11+)*
Banana Native (`dev.bananative.android`) y su fork Asterwake (`dev.asterwake.android`) guardan las partidas de Switch 2 en `Android/data/<paquete>/files/saves/` con el mismo modelo de acceso que Peanuts Native:

1. Con **Shizuku** iniciado mediante **Depuración inalámbrica**, despliega **Switch 2** dentro de **CARPETAS LOCALES** y toca en **«Banana Native»** o **«Asterwake»**.
2. Pulsa **«Conectar con Shizuku»** (reutiliza el mismo permiso de Shizuku si ya lo concediste).
3. *(Alternativa)* En dispositivos sin restricción sobre `Android/data` o con ruta personalizada, también puedes vincularla mediante **SAF directo**.
4. Si vinculas **ambos** en el mismo dispositivo, las partidas de Switch 2 se replican automáticamente entre Banana Native y Asterwake.

> **Nota:** Si reinicias el dispositivo, recuerda volver a iniciar Shizuku mediante Depuración inalámbrica antes de sincronizar partidas de ARMSX1, ARMSX2, ARMSX3, Peanuts Native, Banana Native o Asterwake (si los vinculaste por Shizuku).

### 3. Conecta Google Drive y sincroniza
1. En la sección **CARPETAS REMOTAS**, toca en **«Google Drive»** y pulsa **«Iniciar sesión con Google»**.
2. Elige tu cuenta de Google en el navegador y acepta el permiso. Volverás automáticamente a la app.
3. Pulsa **«Sincronizar ahora»** para subir o descargar todas tus partidas en un solo toque.

Repite estos 3 pasos en tu otro dispositivo Android con la misma cuenta de Google y tus partidas quedarán siempre sincronizadas.

> **Migración automática desde versiones anteriores:** Si ya usabas versiones previas de Eden Save Sync con partidas de Switch guardadas directamente en `EdenSaveSync/`, la app las mueve automáticamente a `EdenSaveSync/Switch/` mediante cambio de carpeta padre en Google Drive, **sin borrar nunca ninguna partida existente**.

## 📌 Cosas importantes a tener en cuenta

Para que la **sincronización automática en segundo plano** funcione de forma fiable en teléfonos y consolas portátiles Android, conviene tener en cuenta estos puntos:

### 1. Batería en modo «Sin restricciones»
En los ajustes de Android (*Ajustes → Aplicaciones → Eden Save Sync → Batería*), selecciona **Sin restricciones** (*Unrestricted*).
- En modo *Optimizado* o *Restringido*, capas como **Samsung One UI**, **Xiaomi HyperOS** o las ROMs de consolas portátiles retrasan o suspenden los trabajos en segundo plano y pueden cerrar el proceso cuando juegas a títulos exigentes en RAM.

### 2. Consolas portátiles Android (AYN Odin 2 Portal, etc.) — Bloquear la app en Recientes
En consolas como **AYN Odin 2 Portal**, deslizar una aplicación para cerrarla desde **Recientes** (o pulsar *«Cerrar todo»*) hace que el launcher ejecute un **«Forzar detención»** del sistema.
- En Android, una app forzada a detenerse pierde todas sus alarmas y tareas programadas y **no volverá a sincronizar en segundo plano** hasta que la abras de nuevo manualmente.
- **Cómo evitarlo:**
  1. Sal de **Eden Save Sync** con el botón **Home** en lugar de cerrarla deslizando desde Recientes.
  2. Activa el **candado 🔒 (Bloquear)** sobre la tarjeta de **Eden Save Sync** en la vista de aplicaciones recientes, **o** añádela a la **lista blanca de apps en segundo plano** en los ajustes propios de la consola (p. ej. *Ajustes de Odin*).

### 3. Shizuku tras reiniciar el dispositivo *(si usas ARMSX1, ARMSX2, ARMSX3, Peanuts Native, Banana Native o Asterwake vía Shizuku)*
Si vinculaste **ARMSX1**, **ARMSX2**, **ARMSX3**, **Peanuts Native**, **Banana Native** o **Asterwake** mediante **Shizuku**, recuerda que el servicio de Shizuku se detiene al reiniciar el dispositivo. Vuelve a iniciarlo mediante *Depuración inalámbrica* tras cada reinicio para que **Eden Save Sync** pueda seguir accediendo a esas carpetas.

## ✨ Qué hace por ti

- **☁️ Tu nube, organizada por consola**: Guarda tus partidas comprimidas dentro de **tu propio Google Drive**, separadas en subcarpetas por plataforma (`EdenSaveSync/PS1/`, `EdenSaveSync/PS2/`, `EdenSaveSync/PS3/`, `EdenSaveSync/Switch/`, `EdenSaveSync/Switch 2/`, etc.), con subidas resumibles en streaming para archivos grandes como tarjetas de memoria y save states de PlayStation.
- **🧩 Interfaz multiconsola clara y escalable**:
  - Panel superior diferenciado en **Carpetas remotas** (con el logo de Google Drive) y **Carpetas locales** agrupadas por consola en secciones **desplegables** con el logo de cada consola y el icono original de cada emulador instalado.
  - **Filtros por consola** (`Todas`, `PS1`, `PS2`, `PS3`, `Switch`, `Switch 2`, …) y distintivo visual de plataforma en cada tarjeta de juego.
- **🔁 Sincronización unificada dentro de cada consola (y aislada entre consolas)**:
  - **Entre emuladores de una misma consola** (p. ej. **Eden** ↔ **Peanuts Native** en Switch o **Banana Native** ↔ **Asterwake** en Switch 2): al subir, detecta automáticamente la partida más reciente, la sube a Drive y la replica en la otra carpeta local; al descargar o restaurar backups, actualiza ambas carpetas.
  - **Entre consolas distintas** (**PS1**, **PS2**, **PS3**, **Switch** y **Switch 2**): cada plataforma mantiene sus propias partidas, respaldos y registros sin interferencias ni mezclas.
- **💾 Soporte completo de PS1 (ARMSX1), PS2 (ARMSX2) y PS3 (ARMSX3)**: Sincroniza tanto tarjetas de memoria / `savedata` de PS3 como los estados guardados rápidos, inspecciona en modo solo lectura las imágenes de tarjeta de memoria (`.mcd`/`.mcr`/`.gme` de PS1 y `.ps2` de PS2) para mostrar los títulos guardados y oculta automáticamente las tarjetas vacías.
- **🧠 Detecta automáticamente qué partida es más reciente**: Compara el contenido real (huella SHA-256) y la fecha de guardado para saber qué conviene subir y qué conviene descargar.
- **🔀 Compatible aunque cada dispositivo tenga un perfil distinto**: En emuladores con perfiles UUID como Eden, la app los adapta automáticamente al sincronizar para que el emulador reconozca tus partidas sin intervención manual.
- **🛡️ Copias de seguridad automáticas antes de sobrescribir**: Antes de reemplazar una partida en tu dispositivo, guarda automáticamente un respaldo local aislado por consola y juego (últimos 5 por juego en Switch/Switch 2 y últimos 2 en PS1/PS2/PS3 para optimizar el espacio) que puedes restaurar en 1 toque si lo necesitas.
- **⏰ Sincronización automática en segundo plano**: Desde **Ajustes (⚙️)** puedes activar el modo **Automático** (comprueba cambios aproximadamente cada **3 minutos** mientras el dispositivo está activo, además de al bloquear, desbloquear o volver a la app, sin despertar la CPU en reposo nocturno) o el modo **Por hora** (una vez al día a la hora elegida), con notificación opcional del resultado. Para máxima fiabilidad, se recomienda configurar la batería de la app como **Sin restricciones** en los ajustes de Android.
- **🎮 Preparada para mando y pantalla táctil**: Navega cómodamente tanto con el dedo como con el D-pad / joysticks de tu consola portátil.
- **📋 Nombres de juegos automáticos**: Reconoce los títulos automáticamente y además te permite renombrar cualquier juego a tu gusto.

## 🔒 Privacidad y seguridad

- **Cada usuario usa su propia cuenta de Google Drive**: Nadie más tiene acceso a tus partidas ni hay ningún servidor intermedio.
- **Permiso mínimo (`drive.file`)**: La app solo puede ver y gestionar los archivos que ella misma crea dentro de la carpeta `EdenSaveSync`; no puede leer ni tocar ningún otro archivo de tu Google Drive.
- **Acceso Shizuku acotado**: Cuando se usa Shizuku, el servicio únicamente accede a las carpetas de guardados configuradas (`Android/data/com.nanodata.armsx/files/`, `Android/data/come.nanodata.armsx2/files/`, `Android/data/com.armsx3/files/`, `Android/data/com.armsx3.play/files/`, `Android/data/dev.nxnative.android.peanuts/files/saves/`, `Android/data/dev.bananative.android/files/saves/` y `Android/data/dev.asterwake.android/files/saves/`).
- Consulta todos los detalles en nuestra [Política de Privacidad](PRIVACY.md).

## 🛠️ Catálogo de juegos

La app incluye catálogos offline separados por plataforma en [`app/src/main/assets/catalogs/`](app/src/main/assets/catalogs/) (`ps1.json` con más de 10.100 títulos oficiales de Libretro/Redump, `ps2.json` con más de 12.900 títulos oficiales procedentes de `GameIndex.yaml` de PCSX2, `ps3.json` con más de 6.000 títulos oficiales de Libretro/Redump y RPCS3, `switch.json` y `switch_2.json`) y descarga automáticamente las actualizaciones de las consolas que utilices desde esos mismos archivos en GitHub para reconocer nuevos títulos sin tener que actualizar el APK.

## ⚠️ Aviso Legal

**Eden Save Sync** es una herramienta comunitaria de código abierto sin ninguna afiliación, patrocinio ni respaldo por parte de **Nintendo Co., Ltd.**, **Sony Interactive Entertainment**, del equipo de desarrollo del emulador **Eden**, ni de los desarrolladores de **Peanuts Native**, **Banana Native**, **Asterwake**, **ARMSX1**, **ARMSX2** o **ARMSX3**.

Este proyecto **no incluye, aloja ni distribuye ROMs, juegos, firmware ni claves criptográficas**. Su único propósito es facilitar la copia de seguridad y sincronización de archivos de partidas guardadas propiedad del usuario entre sus propios dispositivos.

## 📄 Licencia

Este proyecto se distribuye bajo la licencia **MIT**. Consulta el archivo [LICENSE](LICENSE) para más detalles.

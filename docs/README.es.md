# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | **Español**

Vector Broadcast Guard es un módulo libxposed sin interfaz (headless) para Vector oficial. No tiene icono de lanzador ni interfaz de usuario; se ejecuta en segundo plano para limpiar registros obsoletos de receptores de difusión (broadcast receivers) y mantener visibles los APK de módulos para el demonio de Vector tras instalaciones incrementales por ADB. No modifica el propio Vector.

## Funciones principales

- **Limpieza de receptores** — cuando un receptor de Vector se desconecta, Guard elimina su registro obsoleto en Android para evitar excepciones en el proceso del sistema cuando Android intenta entregar difusiones durante instalaciones o actualizaciones de aplicaciones.
- **Espejado y verificación de APK** — un supervisor en el sistema notifica a Guard cuando se instalan o actualizan aplicaciones. Si una instalación incremental por ADB vuelve invisible un APK de módulo para el demonio de Vector, Guard usa acceso root para reflejar el APK en el espacio de nombres de montaje del demonio y verifica la copia frente al original.
- **Conservación y limpieza de copias** — mantiene las copias reflejadas tras reinicios rápidos si el demonio sigue activo y elimina las copias obsoletas en actualizaciones completas normales o al desinstalar por completo un módulo.
- **Compatibilidad con recarga en caliente** — las actualizaciones del propio Vector Broadcast Guard pueden volver a aplicar los hooks de forma segura mediante la recarga en caliente de Vector.

La posibilidad de recargar en caliente justo después de una actualización también depende de cada módulo.

## Requisitos

- Android 17 (API 37) o posterior en `arm64-v8a` (`minSdk = 37`, `targetSdk = 37`)
- Vector oficial (libxposed API 102)
- Alcance configurado en el framework del sistema (`system`)
- Se requiere acceso root para reflejar los APK tras instalaciones incrementales.

## Instalación

1. Instala el APK firmado desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases).
2. Activa **Vector Broadcast Guard** en la lista de módulos de Vector y aplícalo al framework del sistema (`system`).
3. Realiza un reinicio rápido (soft reboot) para que el framework del sistema cargue el módulo.
4. Concede acceso root a **Vector Broadcast Guard** en KernelSU u otro gestor de root.

Al tratarse de un módulo headless, no aparecerá ningún icono ni aplicación de ajustes tras la instalación.

## Idiomas compatibles

Vector Broadcast Guard es un módulo headless sin interfaz de aplicación, pero su documentación README está disponible en **10 idiomas**:

- Japonés, inglés, coreano, chino simplificado, chino tradicional, ruso, portugués (Brasil), indonesio, turco y español

Usa la barra de selección de idiomas en la parte superior de la página para leer la documentación en el idioma que prefieras.

## Compatibilidad y protección contra bucles de arranque

**Análisis DexKit por función** — Guard comprueba la estructura de los métodos objetivo de cada función y habilita únicamente las que superan estas comprobaciones, sin restricciones ligadas a un modelo de dispositivo o compilación concreta. Los inicios normales reutilizan una caché persistente y solo repite el análisis cuando la caché deja de ser válida (por ejemplo, tras una actualización del sistema, del firmware o del módulo).

**Protección contra bucles de arranque** — `SystemServerCrashGuard` guarda el estado de inicio de `system_server` y lo marca como correcto 50 segundos después del arranque. Si finaliza antes de ese punto tres veces seguidas y cada reinicio ocurre dentro de los 600 segundos posteriores al inicio anterior, Guard omite automáticamente el registro de hooks a partir del siguiente arranque. El registro se reanuda automáticamente cuando cambia la versión del módulo, la huella del sistema (`Build.FINGERPRINT`) o el contador de restablecimiento (`resetEpoch`).

## Compilación

Las compilaciones de lanzamiento usan R8 para reducir el código DEX y los recursos e incluyen bibliotecas nativas únicamente para `arm64-v8a`, reduciendo el tamaño del APK y la memoria ocupada por el DEX residente en el proceso del sistema.

Ejecuta las pruebas unitarias y lint, y compila un APK de lanzamiento sin firmar:

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

Para generar, firmar con una clave local y verificar el APK, ejecuta el siguiente script:

```sh
tools/build-release.sh
```

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)

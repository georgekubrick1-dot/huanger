<!-- translated-from: README.md @ 3b2400dda276 -->

# Huanger（晃儿）

Agente Android de 闲晃, operado por 爱连客智能科技（上海）有限公司. La aplicación se llama 闲晃 y su paquete es `xianhuang.mobile` (antes de 0.5.0: `ai.xianhuang.agent`; el espacio de nombres del código sigue siendo `ai.xianhuang.agent`).

0.7.2.11 · versionCode 135

[English](../../README.md) · [简体中文](README.zh-CN.md)

## Descripción

Opera aplicaciones del teléfono, un navegador integrado y un espacio local de archivos. El funcionamiento en segundo plano depende de los permisos y de la aplicación; algunos pasos requieren intervención manual.

## Primeros pasos

Instala un APK aprobado desde la [manifiesto de versiones](https://xianhuang.fun/huanger) e inicia sesión con tu cuenta de 闲晃. La instalación requiere Android 10+; el control seguro, Android 11+ con TCP local activado externamente; el emparejamiento inalámbrico integrado sigue requiriendo Android 12+ (14+ recomendado). Linux requiere arm64-v8a. TCP no está cifrado; consulta la [guía](../setup-guide.en.md#two-connection-paths). En Xiaomi / Redmi activa la accesibilidad antes del emparejamiento.

## Funciones integradas

Control del teléfono, navegación, archivos y tareas programadas. El catálogo de conocimiento actualizado está en la [versión inglesa](../../README.md).

## Modelos

Los modelos oficiales usan la pasarela de la empresa. Los modelos propios se configuran por separado. El acceso y la cuota dependen de la cuenta. La memoria y las habilidades personales aceptadas pueden sincronizarse con el servidor. El historial queda en el teléfono, aunque las solicitudes al modelo envían el contenido necesario.

## Compilación y verificación

Usa JDK 17, Android SDK 36 y Gradle Wrapper. Ejecuta `./gradlew :app:assembleDebug` y `./gradlew :core:test :app:testDebugUnitTest`. La firma de producción se proporciona localmente; perf usa la firma de depuración. Las pruebas en el dispositivo son una verificación independiente. El archivo del entorno Linux no está en el repositorio: la compilación lo descarga desde `huangerRuntimeUrl` (en `gradle.properties`) y verifica su SHA-256. Las compilaciones hechas desde este árbol no son la aplicación oficial. La dirección predeterminada del servidor es un marcador de posición: el inicio de sesión, los modelos oficiales, la sincronización y la membresía requieren un servidor propio, indicado con `-PhuangerApi=`. No se incluyen credenciales de SDK de terceros, códigos QR de grupos ni capturas de campañas.

## Estructura del repositorio

`app/` contiene Android; `core/`, el motor; `tools/`, las herramientas de ordenador, retransmisión y ejecución.

## Documentación y mantenimiento

Consulta la [guía de uso](../README.en.md), la [guía técnica](../dev/README.en.md) y el [flujo de cambios](../../.github/CONTRIBUTING.md). Envía incidencias a [soporte](https://xianhuang.fun/support.html).

## Licencias

Consulta [LICENSE](../../LICENSE), [NOTICE](../../NOTICE) y los [avisos de terceros](../../licenses/THIRD_PARTY_NOTICES.md). Los avisos de atribución necesarios también se incluyen en los recursos de la aplicación. Los nombres 闲晃 y Huanger, los logotipos, la mascota y demás material de marca no se licencian bajo Apache-2.0; consulta [TRADEMARKS](../../TRADEMARKS.md).

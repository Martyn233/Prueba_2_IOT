# Alumbrado Condominio IoT

App Android (Kotlin + Jetpack Compose) para controlar **4 luces** de un condominio. Un Arduino UNO con un sensor LDR
y un módulo relé de 4 canales controla las luces; un ESP32 hace de puente Wi-Fi hacia el teléfono **central**
(administrador), y otros teléfonos con rol **portero** se conectan a la central. Cada luz puede encenderse, apagarse
o quedar en automático (sigue al sensor LDR).

TI3042 Aplicaciones Móviles para IoT · Evaluación Unidad 4

## Contenido

| Carpeta | Qué hay |
|---|---|
| `app/` | Código de la app Android (proyecto de Android Studio) |
| `hardware/` | Sketches del Arduino UNO y del ESP32, simulador del nodo y `EXPLICACION.md` (conexiones) |
| `entrega_pruebas/` | **APK lista para instalar** (`apk/LucesCondominioIoT-v1.0.apk`) y guía de pruebas con el hardware (`LEEME_PRUEBAS.md`) |
| `informe/` | Informe en Word y PDF |

## Opción 1: solo instalar la app (sin Android Studio)

Copiar `entrega_pruebas/apk/LucesCondominioIoT-v1.0.apk` al teléfono (Android 7.0 o superior), abrirla y permitir
"Instalar apps desconocidas". Usuarios: **admin / 1234** (central) y **portero / 1234** (portero).

## Opción 2: abrir y ejecutar el proyecto en Android Studio

1. Descomprimir el ZIP en una ruta **sin tildes ni espacios** (ej.: `C:\proyectos\lucescondominioIOT`).
2. Android Studio (versión reciente, compatible con Android Gradle Plugin 9.5) → **File → Open** → elegir la carpeta
   que contiene `settings.gradle.kts`.
3. Esperar el **Gradle Sync**. La primera vez descarga Gradle 9.6, el JDK 25 y las librerías: necesita Internet y puede
   tardar varios minutos. Si pide instalar el **Android SDK Platform 37**, aceptar.
4. Crear un emulador (Device Manager → por ejemplo Pixel 8 con Android 17) o conectar un teléfono con
   *Depuración USB* activada.
5. Presionar **Run ▶** (configuración `app`).

Desde la terminal también se puede compilar y probar:

```
gradlew.bat assembleDebug        (la APK queda en app\build\outputs\apk\debug\)
gradlew.bat testDebugUnitTest    (29 pruebas automatizadas)
```

### Probar sin el Arduino

- **Modo simulación:** entrar como `admin` sin conectar el nodo. El interruptor "Simular LDR tapado" hace de sensor.
- **Simulador del nodo:** con Python 3, ejecutar `python hardware/simulador_nodo.py` en el PC. En la app central usar como
  IP del ESP32 `10.0.2.2` (emulador) o la IP del PC (teléfono en la misma red). Escribir `oscuro` o `luz` en la consola.

### Con el hardware real

Seguir `entrega_pruebas/LEEME_PRUEBAS.md`: armado, carga de los sketches (hay que poner el Wi-Fi en
`esp32_puente_wifi.ino`), puesta en marcha y lista de pruebas.

## Código de la app

| Archivo | Responsabilidad |
|---|---|
| `MainActivity.kt` | Interfaz (login, panel del administrador, panel del portero) |
| `CentralViewModel.kt` | Lógica de la central: nodo ESP32, porteros, cola de órdenes, reconexión, respaldo |
| `PorteroViewModel.kt` | Sesión del portero con reconexión automática |
| `Protocolo.kt` | Órdenes, tramas de telemetría y validación estricta |
| `Seguridad.kt` | Cifrado AES-256-GCM, integridad por mensaje y claves de sesión |
| `Red.kt` | Sockets TCP (central ↔ ESP32 en el puerto 5001, portero ↔ central en el 5000) |
| `BaseDatos.kt` | SQLite: usuarios (SHA-256 + salt), historial y último estado |

## Seguridad

- Canal portero ↔ central cifrado con **AES-256-GCM**; cada mensaje lleva integridad y número de secuencia (se rechazan
  mensajes alterados, repetidos o reordenados).
- Login por reto: la contraseña nunca viaja por la red. Contraseñas guardadas con SHA-256 y salt.
- Roles: el portero solo puede encender, apagar o dejar en automático. Lista blanca de comandos y límite de órdenes.
- Historial de eventos en SQLite, respaldado en CSV en el almacenamiento externo de la app.

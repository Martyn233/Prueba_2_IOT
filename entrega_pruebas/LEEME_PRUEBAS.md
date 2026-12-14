# Pruebas en otro equipo: Alumbrado Condominio IoT

Este paquete trae todo lo necesario para probar el sistema con el Arduino real, sin abrir Android Studio.

| Carpeta / archivo | Qué es |
|---|---|
| `apk/LucesCondominioIoT-v1.0.apk` | App Android compilada (Android 7.0 a 17). Firmada con la clave de depuración. |
| `arduino_uno_luces/arduino_uno_luces.ino` | Sketch del Arduino UNO (LDR + 4 relés). |
| `esp32_puente_wifi/esp32_puente_wifi.ino` | Sketch del ESP32 (puente Wi-Fi). **Hay que poner el nombre y la clave del Wi-Fi.** |
| `simulador/simulador_nodo.py` | Simulador del ESP32 + Arduino (opcional, para probar la app sin hardware). |
| `EXPLICACION.md` y `esquema_conexion.png` | Conexiones detalladas, materiales y solución de problemas. |
| `REGISTRO_RESULTADOS.md` | Planilla para anotar los resultados (van al informe). |

Usuarios de fábrica de la app: **admin / 1234** (central) y **portero / 1234** (portero).

---

## 1. Lo que se necesita

- 1 Arduino UNO, 1 ESP32 DevKit (WROOM-32), módulo relé de 4 canales (o 4 LEDs con resistencia de 220 Ω), LDR + resistencia de 10 kΩ, resistencias de 1 kΩ y 2 kΩ (divisor), cables y 2 cables USB.
- Un computador con **Arduino IDE 2.x**.
- **1 o 2 teléfonos Android** (uno será la central; el otro, el portero) conectados al **mismo Wi-Fi de 2,4 GHz** que el ESP32.
- Opcional: medidor USB de voltaje y corriente (para la prueba de consumo).

## 2. Armar el circuito

Seguir la sección **4. Conexiones** de `EXPLICACION.md` y la imagen `esquema_conexion.png`. Resumen:

| Desde | Hacia |
|---|---|
| 5V – LDR – **A0** – 10 kΩ – GND | Sensor de luz |
| Pines **D4, D5, D6, D7** del Arduino | IN1, IN2, IN3, IN4 del módulo relé (Luz 1 a 4) |
| **D11** (TX) del Arduino | divisor 1 kΩ / 2 kΩ → **GPIO16 (RX2)** del ESP32 |
| **D10** (RX) del Arduino | **GPIO17 (TX2)** del ESP32 |
| **GND** del Arduino | **GND** del ESP32 (obligatorio, GND común) |

> Con LEDs en vez de relés, cambiar en el sketch del Arduino `RELE_ACTIVO_EN_ALTO = true`.

## 3. Cargar el Arduino UNO

1. Abrir `arduino_uno_luces/arduino_uno_luces.ino` en Arduino IDE.
2. Placa: **Arduino Uno**. Elegir el puerto COM y presionar **Subir**.
3. Abrir el Monitor Serie a **9600 baudios**. Cada 2 s debe aparecer:
   `[TELEMETRIA] LDR: 950 | L1: OFF A | L2: OFF A | L3: OFF A | L4: OFF A`
4. Tapar el LDR: el valor debe bajar. Si no cruza el umbral, ajustar `UMBRAL_OSCURO` (por defecto 820).

## 4. Cargar el ESP32

1. En Arduino IDE, instalar el paquete **esp32 de Espressif, versión 3.3 o superior** (Herramientas → Placa → Gestor de placas).
2. Abrir `esp32_puente_wifi/esp32_puente_wifi.ino` y editar **solo estas dos líneas**:
   ```cpp
   const char* WIFI_SSID   = "NOMBRE_DE_TU_WIFI";
   const char* WIFI_CLAVE  = "CLAVE_DE_TU_WIFI";
   ```
   No cambiar `CLAVE_NODO` (`condominio2026`): debe ser igual a la de la app (está en `Red.kt`).
3. Placa: **ESP32 Dev Module**. Subir. Si no sube, mantener presionado **BOOT** al empezar la carga.
4. Monitor Serie a **115200 baudios**: anotar la **IP** que muestra (ej.: `192.168.1.50`).

## 5. Instalar la app

1. Copiar `apk/LucesCondominioIoT-v1.0.apk` al teléfono (cable, Drive o WhatsApp).
2. Abrirla y permitir **"Instalar apps desconocidas"** cuando lo pida. Si ya había una versión anterior instalada y da error, desinstalarla primero.
3. En Android 17, aceptar el permiso de **dispositivos de la red local**.
4. Si aparece Play Protect, elegir "Instalar de todas formas" (la app no está publicada en Play Store).

Instalación por cable, alternativa: `adb install -r LucesCondominioIoT-v1.0.apk`

## 6. Poner en marcha

1. **Teléfono central:** rol *Central (administrador)*, usuario `admin`, clave `1234`.
2. En la tarjeta *Nodo ESP32 + Arduino* escribir la IP del ESP32 y presionar **Conectar**. Debe ponerse **verde: CONECTADO**, y mostrar la lectura del LDR.
3. Anotar la IP que aparece en *IP para los porteros*.
4. **Teléfono portero:** rol *Portero*, usuario `portero`, clave `1234`, y la IP de la central. Debe mostrar *Conectado* y el candado de *Canal cifrado AES-256-GCM*.

---

## 7. Pruebas a realizar

Anotar cada resultado en `REGISTRO_RESULTADOS.md`. Los códigos coinciden con las tablas del informe.

### Hardware e integración (I1 a I9)

| # | Qué hacer | Resultado esperado |
|---|---|---|
| I1 | Conectar la central al ESP32 | CONECTADO, lectura del LDR, 4 luces en automático |
| I2 | Admin: Luz 2 → Encender, Luz 3 → Apagar | El relé 2 se activa y el 3 se suelta. La app muestra L2 ON manual y L3 OFF manual |
| I3 | Tapar el LDR | Solo las luces en **Auto** se encienden. Las manuales no cambian |
| I4 | (Opcional) Cambiar `CLAVE_NODO` en el ESP32 y conectar | La app rechaza: "Clave del nodo incorrecta". Volver a dejarla como estaba |
| I5 | Portero con clave incorrecta | "Usuario o contraseña incorrectos" |
| I6 | Iniciar sesión como `admin` en el rol portero | "Este usuario no tiene rol de portero" |
| I7 | Portero: Luz 4 → Apagar | El relé 4 cambia en menos de 1 s |
| I9 | Portero: Todas → Auto | Las 4 luces pasan a automático |
| — | Presionar 10 botones muy seguidos en el portero | Aparece "Demasiadas órdenes seguidas" (límite de 5 cada 2 s) |

### Recuperación tras desconexiones (R1 a R5)

| # | Qué hacer | Resultado esperado |
|---|---|---|
| R1 | Portero: Luz 2 → Encender | Historial de la central: "… (confirmado por el nodo)" |
| R2 | **Desenchufar el ESP32**. En el portero: Luz 4 → Encender | Portero: "la orden quedó en cola". Central: SIN CONEXIÓN, tarjeta *Órdenes en cola (1)*, luces en gris |
| R3 | Esperar **más de 2 min** y volver a enchufar el ESP32 | Se reconecta solo. Historial: "reconectado tras N s", "Sincronización…" y "Orden vencida descartada" |
| **R4** | Desenchufar el ESP32, dar una orden en el portero y **volver a enchufarlo antes de 1 min** | **La luz cambia y el historial dice "[desde la cola] … (confirmado por el nodo)"**. Esta es la corrección que quedó pendiente de verificar: si dice "NO fue confirmada", avisar |
| R5 | En la central presionar **Salir** (o apagar el Wi-Fi del teléfono central) | El portero muestra "Reconectando (intento N)", conserva el último estado y bloquea los botones. Al volver a entrar la central, el portero se reconecta solo |
| — | Con el ESP32 desconectado, cortar la energía del Arduino un momento con luces en Auto | Al volver, el Arduino sigue funcionando en automático solo (control local) |

### Respaldo en almacenamiento externo

1. En la central, bajar hasta *Historial* y presionar **Respaldar**: debe decir "Respaldo hh:mm:ss (manual): N eventos copiados" y la ruta del archivo.
2. Conectar el teléfono al PC y abrir `Android/data/com.example.lucescondominioiot/files/historial_condominio.csv`.
3. Presionar **Respaldar** de nuevo: debe copiar **0** eventos (no duplica).

### Consumo energético (para el informe)

Con el medidor USB entre el cargador y cada placa, anotar la corriente:

| Condición | Arduino UNO | ESP32 |
|---|---|---|
| Todas las luces apagadas | | |
| Las 4 luces encendidas | | |

Potencia = 5 V × corriente. Comparar con la Tabla 20 del informe (nodo ≈ 0,6 a 2,5 W).

---

## 8. Si algo falla

- **La central no conecta al ESP32:** el teléfono y el ESP32 deben estar en la **misma red de 2,4 GHz**. Las redes de invitados o de instituciones suelen aislar a los equipos ("No se pudo conectar"). Probar con el hotspot de un tercer teléfono.
- **El portero no conecta a la central:** revisar la IP de la central y que ambos estén en la misma red.
- **El Monitor Serie del ESP32 no muestra telemetría:** revisar D11 → divisor → GPIO16, D10 ← GPIO17 y el **GND común**.
- **Los relés funcionan al revés:** cambiar `RELE_ACTIVO_EN_ALTO`.
- Más casos: sección *6. Si algo no funciona* de `EXPLICACION.md`.

## 9. Probar solo la app, sin hardware (opcional)

En un PC con Python 3: `python simulador/simulador_nodo.py`. En la app central, usar como IP del ESP32 la IP de ese PC (en el emulador de Android Studio: `10.0.2.2`). Escribir `oscuro` o `luz` en la consola del simulador para mover el LDR.

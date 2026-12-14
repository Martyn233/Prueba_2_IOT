# Alumbrado Condominio IoT — ESP32 (Wi-Fi) + Arduino UNO

## 1. Cómo está armado el sistema

```
 ┌───────────────┐   Wi-Fi (TCP 5000)   ┌──────────────────────┐   Wi-Fi (TCP 5001)   ┌──────────┐  Serie 9600  ┌──────────────┐
 │ Teléfono      │ ───────────────────► │ Teléfono CENTRAL     │ ───────────────────► │  ESP32   │ ───────────► │ Arduino UNO  │
 │ PORTERO       │ ◄─────────────────── │ (administrador)      │ ◄─────────────────── │ (puente) │ ◄─────────── │ LDR + relé   │
 └───────────────┘   estado de luces    └──────────────────────┘   telemetría         └──────────┘  telemetría  └──────────────┘
```

Cada pieza hace una sola cosa:

| Pieza | Qué hace |
|---|---|
| **Arduino UNO** | Es el que "manda" sobre las luces. Lee el LDR, decide si está oscuro, mueve los **4 relés** (una luz por zona, cada una con su propio modo) y envía la telemetría cada 2 s. |
| **ESP32** | Es solo un puente. Se conecta al Wi-Fi, recibe al teléfono central, revisa su clave y reenvía mensajes entre el teléfono y el Arduino. |
| **Teléfono central (admin)** | Se conecta al ESP32, muestra el estado real, envía los comandos `A`, `1`, `0`, guarda el historial en SQLite y reparte el estado a los porteros. |
| **Teléfono portero** | Se conecta a la central y solo puede encender, apagar o dejar en automático cada luz (`L<n>1`, `L<n>0`, `L<n>A`) o todas (`1`, `0`, `A`). |

Los porteros **no** se conectan al ESP32: pasan siempre por la central, que es la que revisa los permisos y guarda el historial.

## 2. Cómo funciona el código

### Arduino UNO (`arduino_uno_luces/arduino_uno_luces.ino`)

1. `analogRead(A0)` da un valor de 0 (oscuro) a 1023 (mucha luz).
2. Si el valor baja de `UMBRAL_OSCURO - HISTERESIS` → está oscuro; si sube de `UMBRAL_OSCURO + HISTERESIS` → hay luz. La histéresis evita que el relé parpadee cuando la luz está justo en el umbral.
3. Maneja **4 luces** (L1 Acceso principal, L2 Pasillos, L3 Estacionamiento, L4 Jardín). Cada una tiene su propio modo: las que están en **automático** siguen al sensor (`luz = oscuro`); las que están en **manual** quedan como se dejaron.
4. Comandos que recibe, uno por línea (desde el ESP32 o desde el Monitor Serie):
   - `L<n>A` → luz n en automático (ej. `L2A`)
   - `L<n>1` → luz n en manual, encendida (ej. `L31`)
   - `L<n>0` → luz n en manual, apagada (ej. `L40`)
   - `A` / `1` / `0` → lo mismo para **todas** las luces
   - `E` → solo responde con su estado
   En el Monitor Serie funciona con o sin "fin de línea" (si no llega, el comando se ejecuta tras 150 ms).
5. Envía `[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: ON A` cada 2 s y cada vez que algo cambia (`A` = automático, `M` = manual).

### ESP32 (`esp32_puente_wifi/esp32_puente_wifi.ino`)

1. Se conecta al Wi-Fi y muestra su IP en el Monitor Serie (115200 baudios).
2. Abre un servidor TCP en el puerto **5001**.
3. Cuando el teléfono se conecta, el ESP32 le envía un reto aleatorio: `RETO 9f3a…`.
4. El teléfono responde `CLAVE sha256(reto + CLAVE_NODO)`. Si coincide, el ESP32 contesta `OK`. Si no, contesta `ERROR` y corta. Así la clave nunca viaja por la red, igual que el login de los porteros.
5. Ya autenticado:
   - lo que llega del teléfono se reenvía al Arduino por `Serial2`, **solo si es un comando válido** (`A`, `1`, `0`, `E`, `L1A` … `L40`);
   - lo que llega del Arduino (la telemetría) se reenvía al teléfono.
6. Si el teléfono no se autentica en 8 s, se le corta la conexión. Si se conecta otro teléfono, reemplaza al anterior.

### App Android (`MainActivity.kt`)

Lo nuevo está en `PantallaAdmin` y en la clase `ClienteNodo`:

- **Tarjeta "Nodo ESP32 + Arduino"**: escribes la IP del ESP32 y presionas **Conectar**. La IP queda guardada y la app se reconecta sola la próxima vez que se abre el panel.
- `ClienteNodo.conectar()` abre el socket al puerto 5001 y resuelve el reto con `CLAVE_NODO`.
- `conectarNodo()` se queda escuchando la telemetría. Cuando cambian las luces o el modo, guarda el evento en SQLite y avisa a los porteros (`publicarEstado()`).
- `aplicarComando()`: **con el nodo conectado** envía el comando al ESP32 y espera a que el Arduino responda con su nuevo estado. **Sin nodo**, funciona igual que antes, en modo simulación (con el interruptor "Simular LDR tapado").
- Si se corta la conexión con el nodo, la app **se reconecta sola** con espera exponencial (1 s, 2 s, 4 s… hasta 30 s) hasta que se pulse "Desconectar". Mientras tanto muestra el **último estado conocido** en gris y las órdenes quedan **en cola** (vencen a los 2 min) para enviarse al reconectar. Al volver, registra en el historial lo que cambió durante el corte y respalda el historial en `historial_condominio.csv` (almacenamiento externo de la app).
- El canal entre la central y los porteros va **cifrado con AES-256-GCM** e integridad por mensaje. El canal central ↔ ESP32 mantiene la autenticación por reto (cifrarlo requiere cambiar este firmware).
- El ESP32 acepta **una sola central a la vez**: si se conecta otro teléfono administrador, el anterior queda desconectado.
- La IP que se muestra para los porteros es siempre la del **Wi-Fi** (si el teléfono está en datos móviles, la app lo avisa).
- El portero puede enviar `1`, `0` y `A`; la central bloquea cualquier otra orden y la anota en el historial.
- En vez del interruptor de simulación, se muestra la lectura real del LDR.

> `CLAVE_NODO` y `PUERTO_NODO` deben ser **iguales** en `MainActivity.kt` y en `esp32_puente_wifi.ino`. Cambia la clave por una tuya en los dos archivos.

## 3. Materiales

- 1 Arduino UNO + cable USB
- 1 ESP32 DevKit (ESP32-WROOM-32, 30 o 38 pines) + cable USB
- 1 fotorresistencia LDR
- 1 resistencia de 10 kΩ (para el LDR)
- 1 resistencia de 1 kΩ y 1 de 2 kΩ (divisor de voltaje; los 2 kΩ pueden ser dos de 1 kΩ en serie)
- 1 módulo relé de 5 V, de **4 canales** (o 4 LEDs con una resistencia de 220 Ω cada uno para la maqueta)
- Protoboard y cables dupont

## 4. Conexiones

### 4.1 Sensor LDR → Arduino

```
 5V ──── LDR ────┬──── A0
                 │
               10 kΩ
                 │
GND ─────────────┘
```

Con más luz el LDR tiene menos resistencia y A0 sube (cerca de 1023). Con oscuridad A0 baja.

### 4.2 Relés (4 canales) → Arduino

| Módulo relé | Arduino UNO | Luz |
|---|---|---|
| VCC | 5V | |
| GND | GND | |
| IN1 | Pin 4 | L1 Acceso principal |
| IN2 | Pin 5 | L2 Pasillos |
| IN3 | Pin 6 | L3 Estacionamiento |
| IN4 | Pin 7 | L4 Jardín |

Cada luz (o ampolleta/LED de la maqueta) va en los bornes **COM** y **NO** de su relé. Con las 4 bobinas activas el módulo consume ≈320 mA: funciona por USB, pero para una instalación real usa una fuente de 5 V / 1 A.
⚠️ Si conectas 220 V, hazlo con la red **desenchufada** y con supervisión. Para la evaluación basta con un LED o una ampolleta de 5–12 V.

Si tu relé se enciende cuando debería estar apagado, cambia `RELE_ACTIVO_EN_ALTO` a `true` en el sketch del Arduino.

**Opción sin relé (LEDs):** pines 4, 5, 6 y 7 → resistencia de 220 Ω → pata larga de cada LED; pata corta → GND. En ese caso pon `RELE_ACTIVO_EN_ALTO = true`. El LED de la placa (pin 13) se enciende si hay alguna luz prendida.

### 4.3 Arduino ↔ ESP32 (lo más importante)

El Arduino trabaja con **5 V** y el ESP32 con **3,3 V**. El pin RX del ESP32 **no** soporta 5 V, por eso la señal que va del Arduino al ESP32 pasa por un **divisor de voltaje**.

| Arduino UNO | Conexión | ESP32 |
|---|---|---|
| Pin 11 (TX) | → 1 kΩ → punto medio → **GPIO16 (en la placa: RX2)** <br> punto medio → 2 kΩ → GND | RX2 |
| Pin 10 (RX) | ← directo ← | **GPIO17 (TX2)** |
| GND | ↔ directo ↔ | **GND** (¡obligatorio!) |

```
Arduino pin 11 ──[ 1 kΩ ]──┬────────► ESP32 GPIO16 (RX2)
                           │
                        [ 2 kΩ ]
                           │
Arduino GND ───────────────┴────────► ESP32 GND

Arduino pin 10 ◄────────────────────── ESP32 GPIO17 (TX2)
```

5 V × 2 kΩ / (1 kΩ + 2 kΩ) ≈ 3,3 V → seguro para el ESP32.
Los 3,3 V que salen del ESP32 el Arduino los lee bien como "1" lógico, así que esa línea va directa.

**Sin la tierra (GND) común no funciona la comunicación.**

### 4.4 Alimentación

Lo más simple y seguro: **cada placa con su propio cable USB** (al computador o a un cargador de celular). No alimentes el ESP32 desde el pin 5V del Arduino: con el Wi-Fi activo el ESP32 consume picos que el Arduino no siempre aguanta, y se reinicia.

### Resumen de todos los cables

| Desde | Hasta |
|---|---|
| Arduino 5V | LDR (pata 1) y VCC del módulo relé |
| LDR (pata 2) | Arduino A0 y resistencia 10 kΩ |
| Resistencia 10 kΩ (otro extremo) | GND |
| Arduino pines 4, 5, 6, 7 | IN1, IN2, IN3, IN4 del relé |
| Arduino GND | GND del relé, GND del ESP32, resistencia de 2 kΩ |
| Arduino pin 11 | resistencia 1 kΩ → GPIO16 del ESP32 (+ 2 kΩ a GND) |
| ESP32 GPIO17 | Arduino pin 10 |

## 5. Puesta en marcha (paso a paso)

1. **Arduino IDE**: instala el paquete del ESP32 (`Archivo > Preferencias > URLs adicionales`: `https://espressif.github.io/arduino-esp32/package_esp32_index.json`, luego `Herramientas > Placa > Gestor de placas` → "esp32" de Espressif).
2. **Arduino UNO**: abre `arduino_uno_luces.ino`, elige la placa "Arduino Uno" y súbelo.
   *Desconecta el cable del pin 10 mientras subes el programa si da error* (normalmente no hace falta).
3. Prueba el Arduino solo: abre el Monitor Serie a **9600**, escribe `1`, `0` o `A` y tapa el LDR. Deberías ver la telemetría y el relé debería sonar.
   Anota el valor del LDR con luz y tapado, y ajusta `UMBRAL_OSCURO` a un número entre ambos.
   (Con nuestro sensor: ~950 con luz y ~670 tapado → `UMBRAL_OSCURO = 820`.)
4. **ESP32**: abre `esp32_puente_wifi.ino` y cambia `WIFI_SSID`, `WIFI_CLAVE` y `CLAVE_NODO`. Elige la placa "ESP32 Dev Module" y súbelo (si no sube, mantén apretado el botón **BOOT** cuando aparezca "Connecting...").
5. Abre el Monitor Serie a **115200**: verás `IP del ESP32: 192.168.x.x`. Anótala. También deberías ver las líneas `Arduino -> [TELEMETRIA] ...` cada 2 s; eso confirma que el cableado entre placas está bien.
6. En `MainActivity.kt` pon en `CLAVE_NODO` la misma clave que en el ESP32 e instala la app.
7. En el teléfono **conectado a la misma red Wi-Fi**: entra como `admin / 1234`, escribe la IP del ESP32 en la tarjeta "Nodo ESP32 + Arduino" y presiona **Conectar**.
8. Prueba: con las 4 luces en **Auto**, tapa el LDR → se encienden solas y la app lo muestra. En la tarjeta de cada luz usa **Encender / Apagar / Auto** (el botón del modo activo queda relleno) y verifica que solo cambia esa luz. Prueba también la fila **Todas las luces**. Conecta un portero desde otro teléfono y verifica que también puede controlarlas.

**Sin hardware:** `python hardware/simulador_nodo.py` simula el ESP32 + Arduino en el PC (en el emulador usa la IP `10.0.2.2`; escribe `oscuro` o `luz` en la consola para mover el LDR).

## 6. Si algo no funciona

| Problema | Qué revisar |
|---|---|
| El ESP32 se queda en "Conectando a Wi-Fi....." | Nombre y clave de la red; que sea de **2.4 GHz** (el ESP32 no ve redes de 5 GHz). |
| La app dice "No se pudo conectar con el ESP32" | Que el teléfono esté en la **misma red** que el ESP32 y la IP sea la del Monitor Serie. Algunas redes de invitados o universitarias bloquean la comunicación entre equipos: usa el hotspot de un teléfono. |
| La app dice "Clave del nodo incorrecta" | `CLAVE_NODO` no es igual en la app y en el ESP32. |
| Se conecta pero se desconecta a los 10 s | El ESP32 no recibe nada del Arduino: revisa pin 11 → divisor → GPIO16, y el **GND común**. En el Monitor Serie del ESP32 no aparecen líneas "Arduino ->". |
| Los comandos no hacen nada | Revisa GPIO17 → pin 10 del Arduino. |
| El relé funciona al revés | Cambia `RELE_ACTIVO_EN_ALTO`. |
| Las luces parpadean al atardecer | Sube `HISTERESIS` o ajusta `UMBRAL_OSCURO`. |
| El ESP32 se reinicia solo | Aliméntalo con su propio USB (no desde el Arduino). |

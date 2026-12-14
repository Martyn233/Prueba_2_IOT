// =====================================================================
// ESP32 - PUENTE WI-FI <-> ARDUINO UNO
// Alumbrado Condominio IoT
//
// El ESP32 se conecta a la red Wi-Fi y abre un servidor TCP (puerto 5001).
// El teléfono administrador (central) se conecta a ese puerto.
//   - Lo que llega del teléfono  -> se reenvía al Arduino por Serial2
//     (solo comandos válidos: A, 1, 0, E, o L<n>A / L<n>1 / L<n>0 para una luz)
//   - Lo que llega del Arduino   -> se reenvía al teléfono por Wi-Fi
//
// Seguridad: antes de aceptar comandos, el teléfono debe demostrar que
// conoce CLAVE_NODO respondiendo a un reto (la clave no viaja por la red).
//
// Placa: "ESP32 Dev Module" (paquete esp32 de Espressif en el Arduino IDE)
// =====================================================================

#include <WiFi.h>
#include <SHA2Builder.h>   // librería "Hash" incluida en el paquete esp32 (versión 3.3 o superior)

// ---------- CONFIGURACIÓN (cámbiala) ----------
const char* WIFI_SSID   = "NOMBRE_DE_TU_WIFI";   // red de 2.4 GHz (el ESP32 no usa 5 GHz)
const char* WIFI_CLAVE  = "CLAVE_DE_TU_WIFI";
const char* CLAVE_NODO  = "condominio2026";      // DEBE ser igual a CLAVE_NODO en MainActivity.kt
const uint16_t PUERTO   = 5001;                  // DEBE ser igual a PUERTO_NODO en MainActivity.kt
const int N_LUCES       = 4;                     // luces que maneja el Arduino (igual que en el sketch del UNO)

// Pines del Serial2 hacia el Arduino UNO
const int PIN_RX2 = 16;   // RX2 <- TX del Arduino (pin 11) pasando por el divisor de voltaje
const int PIN_TX2 = 17;   // TX2 -> RX del Arduino (pin 10)
// ----------------------------------------------

WiFiServer servidor(PUERTO);
WiFiClient telefono;                 // la central conectada (solo una a la vez)
bool autenticado = false;
String reto = "";
unsigned long inicioLogin = 0;

String bufferTcp = "";               // línea en construcción que llega del teléfono
String bufferArduino = "";           // línea en construcción que llega del Arduino

// ---------- Utilidades ----------

// Texto hexadecimal aleatorio (usa el generador de números aleatorios por hardware)
String hexAleatorio(int bytes) {
  String s = "";
  char par[3];
  for (int i = 0; i < bytes; i++) {
    sprintf(par, "%02x", (uint8_t)(esp_random() & 0xFF));
    s += par;
  }
  return s;
}

// SHA-256 en hexadecimal (igual que la función sha256() de la app)
String sha256Hex(const String& texto) {
  uint8_t salida[32];
  SHA256Builder sha;
  sha.begin();
  sha.add((const uint8_t*)texto.c_str(), texto.length());
  sha.calculate();
  sha.getBytes(salida);
  String s = "";
  char par[3];
  for (int i = 0; i < 32; i++) {
    sprintf(par, "%02x", salida[i]);
    s += par;
  }
  return s;
}

void conectarWifi() {
  Serial.print("Conectando a Wi-Fi \"");
  Serial.print(WIFI_SSID);
  Serial.print("\"");
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);            // sin ahorro de energía: evita cortes con hotspots de celular
  WiFi.setAutoReconnect(true);
  WiFi.begin(WIFI_SSID, WIFI_CLAVE);
  while (WiFi.status() != WL_CONNECTED) {
    delay(500);
    Serial.print(".");
  }
  Serial.println();
  Serial.println("=====================================");
  Serial.print(" Wi-Fi conectado. IP del ESP32: ");
  Serial.println(WiFi.localIP());
  Serial.println(" Escribe esta IP en la app (administrador)");
  Serial.println("=====================================");
}

// Lista blanca de comandos: cualquier otra cosa se rechaza
bool comandoValido(const String& c) {
  if (c == "A" || c == "1" || c == "0" || c == "E") return true;
  return c.length() == 3 && c[0] == 'L' && c[1] >= '1' && c[1] < '1' + N_LUCES &&
         (c[2] == 'A' || c[2] == '1' || c[2] == '0');
}

// ---------- Mensajes que llegan del teléfono ----------
void procesarLineaTelefono(String linea) {
  linea.trim();
  if (linea.length() == 0) return;

  // 1. Todavía no se autentica: solo se acepta "CLAVE <hash>"
  if (!autenticado) {
    String esperado = sha256Hex(reto + CLAVE_NODO);
    if (linea.startsWith("CLAVE ") && linea.substring(6) == esperado) {
      autenticado = true;
      telefono.println("OK");
      Serial.println("Central autenticada");
      Serial2.println("E");          // pide al Arduino su estado actual
    } else {
      telefono.println("ERROR Clave del nodo incorrecta");
      Serial.println("Clave incorrecta: conexión rechazada");
      telefono.stop();
    }
    return;
  }

  // 2. Ya autenticado: solo se reenvían los comandos válidos
  //    A / 1 / 0 / E  (todas las luces)   o   L<n>A / L<n>1 / L<n>0  (una luz, n = 1..N_LUCES)
  if (comandoValido(linea)) {
    Serial.print("Teléfono -> Arduino: ");
    Serial.println(linea);
    Serial2.println(linea);
  } else {
    telefono.println("ERROR Comando no válido");
  }
}

// ---------- Programa principal ----------
void setup() {
  Serial.begin(115200);                                    // Monitor Serie (USB)
  Serial2.begin(9600, SERIAL_8N1, PIN_RX2, PIN_TX2);       // Arduino UNO
  delay(500);
  Serial.println();
  Serial.println("ESP32 - Puente Wi-Fi Alumbrado Condominio");

  conectarWifi();
  servidor.begin();
  servidor.setNoDelay(true);
}

void loop() {
  // 1. ¿Se conectó un teléfono nuevo? (reemplaza al anterior)
  WiFiClient nuevo = servidor.accept();
  if (nuevo) {
    if (telefono && telefono.connected()) telefono.stop();
    telefono = nuevo;
    telefono.setNoDelay(true);
    autenticado = false;
    bufferTcp = "";
    reto = hexAleatorio(16);
    telefono.println("RETO " + reto);
    inicioLogin = millis();
    Serial.print("Nueva conexión desde ");
    Serial.println(telefono.remoteIP());
  }

  // 2. Leer lo que manda el teléfono, línea por línea
  if (telefono && telefono.connected()) {
    while (telefono.available()) {
      char c = telefono.read();
      if (c == '\n') {
        procesarLineaTelefono(bufferTcp);
        bufferTcp = "";
        if (!telefono.connected()) break;
      } else if (bufferTcp.length() < 128) {
        bufferTcp += c;
      }
    }
    // Si no se autentica en 8 segundos, se corta
    if (!autenticado && telefono.connected() && millis() - inicioLogin > 8000) {
      Serial.println("Tiempo de login agotado");
      telefono.stop();
    }
  } else if (autenticado) {
    autenticado = false;
    Serial.println("Central desconectada");
  }

  // 3. Leer lo que manda el Arduino y reenviarlo al teléfono
  while (Serial2.available()) {
    char c = Serial2.read();
    if (c == '\n') {
      bufferArduino.trim();
      if (bufferArduino.length() > 0) {
        Serial.print("Arduino -> ");
        Serial.println(bufferArduino);
        if (autenticado && telefono.connected()) telefono.println(bufferArduino);
      }
      bufferArduino = "";
    } else if (bufferArduino.length() < 200) {
      bufferArduino += c;
    }
  }

  // 4. Aviso si se cae el Wi-Fi (se reconecta solo)
  static bool avisado = false;
  static unsigned long ultimoIntento = 0;
  if (WiFi.status() != WL_CONNECTED) {
    if (!avisado) Serial.println("Wi-Fi perdido, reconectando...");
    avisado = true;
    // Si la reconexión automática no lo logra, se fuerza cada 10 s
    if (millis() - ultimoIntento > 10000) {
      ultimoIntento = millis();
      WiFi.disconnect();
      WiFi.begin(WIFI_SSID, WIFI_CLAVE);
    }
  } else if (avisado) {
    avisado = false;
    Serial.print("Wi-Fi recuperado. IP: ");
    Serial.println(WiFi.localIP());
  }
}

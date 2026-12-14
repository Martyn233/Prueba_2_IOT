// =====================================================================
// ARDUINO UNO - CONTROL DE 4 LUCES CON SENSOR LDR
// Alumbrado Condominio IoT
//
// - Lee el sensor LDR (A0) y decide si está oscuro.
// - Maneja 4 luces (zonas) con un módulo relé de 4 canales (pines 4, 5, 6 y 7)
//   o con 4 LEDs. El LED de la placa (pin 13) se enciende si hay alguna luz prendida.
// - Cada luz tiene su propio modo:
//     AUTO   = sigue al sensor LDR (se prende sola cuando oscurece)
//     MANUAL = queda prendida o apagada según la última orden
// - Recibe comandos del ESP32 por SoftwareSerial (pines 10 y 11), uno por línea:
//     L<n>A = luz n en modo automático        (ej: L2A)
//     L<n>1 = luz n en manual, ENCENDIDA       (ej: L31)
//     L<n>0 = luz n en manual, APAGADA         (ej: L40)
//     A / 1 / 0 = lo mismo, pero para TODAS las luces a la vez
//     E     = solo pide el estado actual
// - Envía cada 2 s (y cada vez que algo cambia) la telemetría:
//     [TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: ON A
//     (A = automático, M = manual)
//
// También acepta los mismos comandos desde el Monitor Serie (9600 baudios)
// para probar sin el ESP32.
//
// Placa: "Arduino Uno"
// =====================================================================

#include <SoftwareSerial.h>

// ---------- Pines ----------
const byte N_LUCES = 4;
const byte PIN_LUZ[N_LUCES] = {4, 5, 6, 7};   // IN1..IN4 del módulo relé (o LEDs)
// Zonas: 1 = Acceso principal, 2 = Pasillos, 3 = Estacionamiento, 4 = Jardín
const byte PIN_LDR  = A0;   // divisor de voltaje: 5V - LDR - A0 - 10kΩ - GND
const byte PIN_LED  = 13;   // LED de la placa (alguna luz encendida)
SoftwareSerial esp32(10, 11); // RX = 10 (<- TX2 del ESP32), TX = 11 (-> divisor -> RX2 del ESP32)

// ---------- Ajustes ----------
const int UMBRAL_OSCURO = 820;  // calibrado: con luz ~950, tapado ~670 (ajústalo si cambia la luz)
const int HISTERESIS    = 50;   // evita parpadeos cerca del umbral
const bool RELE_ACTIVO_EN_ALTO = false;  // la mayoría de módulos relé se activan con LOW (con LEDs: true)
const unsigned long INTERVALO_TELEMETRIA = 2000; // ms
const unsigned long FIN_COMANDO_MS = 150;        // si no llega fin de línea, el comando se ejecuta igual

// ---------- Estado ----------
bool modoAuto[N_LUCES];
bool luz[N_LUCES];
bool oscuro = false;
int valorLdr = 0;
unsigned long ultimoEnvio = 0;

// Lector de comandos línea por línea (uno para el ESP32 y otro para el Monitor Serie)
struct Lector {
  char buf[8];
  byte n;
  unsigned long ultimo;
};
Lector lectorEsp = {"", 0, 0};
Lector lectorUsb = {"", 0, 0};

// Aplica el estado de las luces a los relés y al LED de la placa
void aplicarSalidas() {
  bool alguna = false;
  for (byte i = 0; i < N_LUCES; i++) {
    bool nivel = RELE_ACTIVO_EN_ALTO ? luz[i] : !luz[i];
    digitalWrite(PIN_LUZ[i], nivel ? HIGH : LOW);
    if (luz[i]) alguna = true;
  }
  digitalWrite(PIN_LED, alguna ? HIGH : LOW);
}

// Escribe la trama de telemetría en un puerto (ESP32 o Monitor Serie)
void imprimirTelemetria(Print& p) {
  p.print(F("[TELEMETRIA] LDR: "));
  p.print(valorLdr);
  for (byte i = 0; i < N_LUCES; i++) {
    p.print(F(" | L"));
    p.print(i + 1);
    p.print(luz[i] ? F(": ON ") : F(": OFF "));
    p.print(modoAuto[i] ? 'A' : 'M');
  }
  p.println();
}

void enviarTelemetria() {
  imprimirTelemetria(esp32);
  imprimirTelemetria(Serial);
  ultimoEnvio = millis();
}

// Cambia el modo de una luz: 'A' automático, '1' encendida, '0' apagada
void ordenarLuz(byte i, char orden) {
  if (orden == 'A')      { modoAuto[i] = true; }
  else if (orden == '1') { modoAuto[i] = false; luz[i] = true; }
  else if (orden == '0') { modoAuto[i] = false; luz[i] = false; }
  if (modoAuto[i]) luz[i] = oscuro;
}

bool ordenValida(char c) { return c == 'A' || c == '1' || c == '0'; }

// Ejecuta un comando completo (ya sin fin de línea)
void procesarComando(char* cmd, byte n) {
  for (byte i = 0; i < n; i++) cmd[i] = toupper(cmd[i]);

  if (n == 1 && cmd[0] == 'E') {
    // solo estado
  } else if (n == 1 && ordenValida(cmd[0])) {
    for (byte i = 0; i < N_LUCES; i++) ordenarLuz(i, cmd[0]);       // todas las luces
  } else if (n == 3 && cmd[0] == 'L' && cmd[1] >= '1' && cmd[1] < '1' + N_LUCES && ordenValida(cmd[2])) {
    ordenarLuz(cmd[1] - '1', cmd[2]);                                // una luz
  } else {
    return;  // comando desconocido: se ignora
  }
  aplicarSalidas();
  enviarTelemetria();   // responde de inmediato con el nuevo estado
}

// Junta los caracteres que llegan hasta formar un comando
void leerComandos(Stream& puerto, Lector& l) {
  while (puerto.available()) {
    char c = puerto.read();
    l.ultimo = millis();
    if (c == '\n' || c == '\r') {
      if (l.n > 0) procesarComando(l.buf, l.n);
      l.n = 0;
    } else if (l.n < sizeof(l.buf) - 1) {
      l.buf[l.n++] = c;
    }
  }
  // Monitor Serie sin "fin de línea": se ejecuta tras una pausa corta
  if (l.n > 0 && millis() - l.ultimo > FIN_COMANDO_MS) {
    procesarComando(l.buf, l.n);
    l.n = 0;
  }
}

void setup() {
  Serial.begin(9600);   // Monitor Serie (USB)
  esp32.begin(9600);    // comunicación con el ESP32
  for (byte i = 0; i < N_LUCES; i++) {
    pinMode(PIN_LUZ[i], OUTPUT);
    modoAuto[i] = true;   // todas parten en automático
    luz[i] = false;
  }
  pinMode(PIN_LED, OUTPUT);
  aplicarSalidas();       // parte con las luces apagadas
  Serial.println(F("Arduino UNO - Alumbrado Condominio (4 luces) listo"));
}

void loop() {
  // 1. Leer el sensor LDR (0 = muy oscuro, 1023 = mucha luz)
  valorLdr = analogRead(PIN_LDR);
  if (!oscuro && valorLdr < UMBRAL_OSCURO - HISTERESIS) oscuro = true;
  else if (oscuro && valorLdr > UMBRAL_OSCURO + HISTERESIS) oscuro = false;

  // 2. Las luces en modo automático siguen al sensor
  bool cambio = false;
  for (byte i = 0; i < N_LUCES; i++) {
    if (modoAuto[i] && luz[i] != oscuro) {
      luz[i] = oscuro;
      cambio = true;
    }
  }
  if (cambio) {
    aplicarSalidas();
    enviarTelemetria();  // avisa el cambio en el momento
  }

  // 3. Comandos desde el ESP32 o desde el Monitor Serie
  leerComandos(esp32, lectorEsp);
  leerComandos(Serial, lectorUsb);

  // 4. Telemetría periódica (también sirve como "sigo vivo")
  if (millis() - ultimoEnvio >= INTERVALO_TELEMETRIA) enviarTelemetria();

  delay(20);
}

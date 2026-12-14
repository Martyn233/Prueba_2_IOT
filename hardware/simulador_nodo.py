"""
Simulador del nodo ESP32 + Arduino UNO (para probar la app sin el hardware).

Implementa el mismo protocolo que esp32_puente_wifi.ino + arduino_uno_luces.ino:
  1. Al conectarse la central, envía "RETO <hex>".
  2. Espera "CLAVE sha256(reto + CLAVE_NODO)" y responde "OK" o "ERROR ...".
  3. Acepta A / 1 / 0 / E y L<n>A / L<n>1 / L<n>0 (n = 1..4).
  4. Envía cada 2 s: [TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: ON A

Uso:
    python simulador_nodo.py            (escucha en 127.0.0.1:5001)
En el emulador de Android escribe como IP del ESP32: 10.0.2.2
Escribe "oscuro" o "luz" en esta consola para simular el sensor LDR.
"""
import hashlib
import secrets
import socket
import threading
import time

CLAVE_NODO = "condominio2026"   # igual que en la app y en el ESP32
PUERTO = 5001
N_LUCES = 4
UMBRAL, HISTERESIS = 820, 50

estado = {"ldr": 950, "oscuro": False, "luz": [False] * N_LUCES, "auto": [True] * N_LUCES}
candado = threading.Lock()


def trama():
    partes = [f"L{i + 1}: {'ON' if estado['luz'][i] else 'OFF'} {'A' if estado['auto'][i] else 'M'}"
              for i in range(N_LUCES)]
    return f"[TELEMETRIA] LDR: {estado['ldr']} | " + " | ".join(partes)


def ordenar(i, orden):
    if orden == "A":
        estado["auto"][i] = True
    elif orden == "1":
        estado["auto"][i], estado["luz"][i] = False, True
    elif orden == "0":
        estado["auto"][i], estado["luz"][i] = False, False
    if estado["auto"][i]:
        estado["luz"][i] = estado["oscuro"]


def comando_valido(c):
    return c in ("A", "1", "0", "E") or (
        len(c) == 3 and c[0] == "L" and "1" <= c[1] <= str(N_LUCES) and c[2] in "A10")


def procesar(c):
    with candado:
        if len(c) == 1 and c != "E":
            for i in range(N_LUCES):
                ordenar(i, c)
        elif len(c) == 3:
            ordenar(int(c[1]) - 1, c[2])


def actualizar_ldr(valor):
    with candado:
        estado["ldr"] = valor
        if not estado["oscuro"] and valor < UMBRAL - HISTERESIS:
            estado["oscuro"] = True
        elif estado["oscuro"] and valor > UMBRAL + HISTERESIS:
            estado["oscuro"] = False
        for i in range(N_LUCES):
            if estado["auto"][i]:
                estado["luz"][i] = estado["oscuro"]


def atender(conexion, direccion):
    print(f"Nueva conexión desde {direccion[0]}")
    archivo = conexion.makefile("rw", encoding="utf-8", newline="\n")

    def enviar(linea):
        archivo.write(linea + "\n")
        archivo.flush()

    reto = secrets.token_hex(16)
    enviar(f"RETO {reto}")
    conexion.settimeout(8)
    respuesta = archivo.readline().strip()
    esperado = hashlib.sha256((reto + CLAVE_NODO).encode()).hexdigest()
    if respuesta != f"CLAVE {esperado}":
        enviar("ERROR Clave del nodo incorrecta")
        print("Clave incorrecta: conexión rechazada")
        conexion.close()
        return
    enviar("OK")
    print("Central autenticada")
    conexion.settimeout(None)
    vivo = True

    def telemetria():
        anterior = None
        ultimo = 0.0
        while vivo:
            with candado:
                t = trama()
            if t != anterior or time.time() - ultimo >= 2:
                try:
                    enviar(t)
                except OSError:
                    return
                print("Arduino ->", t)
                anterior, ultimo = t, time.time()
            time.sleep(0.05)

    threading.Thread(target=telemetria, daemon=True).start()
    try:
        for linea in archivo:
            c = linea.strip()
            if not c:
                continue
            if comando_valido(c):
                print("Teléfono -> Arduino:", c)
                procesar(c)
            else:
                print("Comando rechazado:", c)
                enviar("ERROR Comando no válido")
    except OSError:
        pass
    vivo = False
    print("Central desconectada")


def consola():
    while True:
        texto = input().strip().lower()
        if texto == "oscuro":
            actualizar_ldr(670)
        elif texto == "luz":
            actualizar_ldr(950)
        elif texto.isdigit():
            actualizar_ldr(int(texto))


if __name__ == "__main__":
    servidor = socket.socket()
    servidor.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    servidor.bind(("127.0.0.1", PUERTO))
    servidor.listen()
    print(f"Simulador del nodo escuchando en 127.0.0.1:{PUERTO} (desde el emulador: 10.0.2.2)")
    threading.Thread(target=consola, daemon=True).start()
    while True:
        threading.Thread(target=atender, args=servidor.accept(), daemon=True).start()

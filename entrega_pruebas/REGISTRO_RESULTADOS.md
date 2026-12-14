# Registro de resultados de las pruebas

Fecha: ____________  Lugar: ____________  Responsable: ____________

Teléfono central (modelo / Android): ____________  Teléfono portero: ____________

IP del ESP32: ____________  IP de la central: ____________  Red Wi-Fi: ____________

| # | Prueba | ¿Cumple? (Sí/No) | Observación (tiempo, mensaje, foto) |
|---|---|---|---|
| I1 | Conexión central ↔ ESP32 | | |
| I2 | Encender L2 / apagar L3 desde la central | | |
| I3 | LDR tapado: solo las luces en Auto | | |
| I4 | Clave del nodo incorrecta (opcional) | | |
| I5 | Portero con clave incorrecta | | |
| I6 | Admin en el rol portero | | |
| I7 | Portero apaga L4 (tiempo de respuesta) | | |
| I9 | Portero: todas en Auto | | |
| — | Límite de órdenes seguidas | | |
| R1 | Orden confirmada por el nodo | | |
| R2 | ESP32 desenchufado: orden en cola | | |
| R3 | Reconexión tras más de 2 min: orden vencida | | |
| **R4** | **Reconexión antes de 1 min: orden de la cola confirmada** | | |
| R5 | Central caída: portero reconecta solo | | |
| — | Control local del Arduino sin red | | |
| — | Respaldo CSV (y sin duplicar) | | |

## Consumo medido

| Condición | Arduino UNO (mA) | ESP32 (mA) | Potencia total (W) |
|---|---|---|---|
| Luces apagadas | | | |
| 4 luces encendidas | | | |

## Problemas encontrados

-

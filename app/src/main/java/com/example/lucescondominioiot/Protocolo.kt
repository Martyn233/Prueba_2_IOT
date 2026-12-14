package com.example.lucescondominioiot

// ==========================================
// PROTOCOLO DE LUCES: formato de mensajes, validación y utilidades de estado.
// Todo son funciones puras: se prueban en ProtocoloLucesTest sin teléfono.
// ==========================================

// Luces (zonas) que maneja el Arduino. El orden corresponde a L1, L2, L3, L4 (pines 4, 5, 6, 7)
val NOMBRES_LUCES = listOf("Acceso principal", "Pasillos", "Estacionamiento", "Jardín")
val N_LUCES = NOMBRES_LUCES.size

// Ninguna línea válida del sistema supera este largo: lo que sea más largo se rechaza
const val LARGO_MAXIMO_LINEA = 512

// Estado de una luz: encendida o apagada, y si está en automático (sigue al LDR) o en manual
data class EstadoLuz(val encendida: Boolean, val auto: Boolean)

// Lo que trae una trama válida: el estado de TODAS las luces (índice 0 = L1) y la lectura del LDR
data class EstadoNodo(val luces: Map<Int, EstadoLuz>, val ldr: Int?)

// Aplica una orden a una luz, igual que el Arduino: 'A' automático, '1' encendida, '0' apagada
fun aplicarOrden(luz: EstadoLuz, orden: Char, oscuro: Boolean): EstadoLuz = when (orden) {
    'A' -> EstadoLuz(encendida = oscuro, auto = true)
    '1' -> EstadoLuz(encendida = true, auto = false)
    '0' -> EstadoLuz(encendida = false, auto = false)
    else -> luz
}

// Lista blanca de comandos (la misma que usa el ESP32)
fun comandoValido(comando: String): Boolean =
    comando in setOf("A", "1", "0", "E") ||
        Regex("L[1-${N_LUCES}][A10]").matches(comando)

// ¿El estado actual ya refleja la orden? Sirve para confirmar que el Arduino la ejecutó.
fun ordenCumplida(comando: String, luces: List<EstadoLuz>): Boolean {
    val orden = comando.last()
    val indices = if (comando.length == 3) listOf(comando[1] - '1') else luces.indices.toList()
    return indices.all { i ->
        val luz = luces.getOrNull(i) ?: return false
        when (orden) {
            '1' -> luz.encendida && !luz.auto
            '0' -> !luz.encendida && !luz.auto
            'A' -> luz.auto
            else -> true
        }
    }
}

// Texto para el historial: "L21" -> "Pasillos: encender"
fun describirComando(comando: String): String {
    val accion = when (comando.last()) {
        '1' -> "encender"
        '0' -> "apagar"
        'A' -> "modo automático"
        else -> "consultar estado"
    }
    return if (comando.length == 3) "${NOMBRES_LUCES[comando[1] - '1']}: $accion" else "Todas las luces: $accion"
}

fun textoLuz(luz: EstadoLuz) = (if (luz.encendida) "ON" else "OFF") + if (luz.auto) " (auto)" else " (manual)"

// Arma la trama con el mismo formato que envía el Arduino
fun armarTrama(luces: List<EstadoLuz>, ldr: Int?): String =
    "[TELEMETRIA] LDR: ${ldr ?: "-"}" + luces.mapIndexed { i, luz ->
        " | L${i + 1}: ${if (luz.encendida) "ON" else "OFF"} ${if (luz.auto) "A" else "M"}"
    }.joinToString("")

private val REGEX_TRAMA = Regex("""\[TELEMETRIA] LDR: (\d{1,4}|-)((?: \| L\d: (?:ON|OFF) [AM])+)""")
private val REGEX_LUZ = Regex("""L(\d): (ON|OFF) ([AM])""")

// Valida e interpreta "[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: ON A".
// Devuelve null si el mensaje no cumple EXACTAMENTE el formato: LDR entre 0 y 1023 (o "-"),
// y las N_LUCES luces presentes una sola vez y en orden. Un mensaje dañado nunca cambia el estado.
fun interpretarTrama(trama: String): EstadoNodo? {
    if (trama.length > LARGO_MAXIMO_LINEA) return null
    val m = REGEX_TRAMA.matchEntire(trama.trim()) ?: return null
    val textoLdr = m.groupValues[1]
    val ldr = if (textoLdr == "-") null else textoLdr.toInt().takeIf { it in 0..1023 } ?: return null
    val encontradas = REGEX_LUZ.findAll(m.groupValues[2]).toList()
    if (encontradas.size != N_LUCES) return null
    val luces = mutableMapOf<Int, EstadoLuz>()
    encontradas.forEachIndexed { i, coincidencia ->
        val (numero, encendida, modo) = coincidencia.destructured
        if (numero.toInt() != i + 1) return null
        luces[i] = EstadoLuz(encendida == "ON", modo == "A")
    }
    return EstadoNodo(luces, ldr)
}

// IPv4 escrita por el usuario (ej: 192.168.1.50)
fun ipValida(ip: String): Boolean {
    val partes = ip.split(".")
    return partes.size == 4 && partes.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && p.toInt() in 0..255 }
}

// ==========================================
// RECUPERACIÓN Y TOLERANCIA A ERRORES
// ==========================================

// Espera exponencial con variación aleatoria: 1 s, 2 s, 4 s ... hasta 30 s.
// Evita saturar la red (y la batería) reintentando cada pocos segundos cuando el equipo no está.
class Reintentos(
    private val baseMs: Long = 1_000,
    private val maximoMs: Long = 30_000,
    private val azar: () -> Double = { Math.random() }
) {
    var intentos = 0
        private set

    fun siguienteEspera(): Long {
        val exponencial = (baseMs shl intentos.coerceAtMost(10)).coerceAtMost(maximoMs)
        intentos++
        val variacion = 0.8 + 0.4 * azar()   // ±20 %: dos teléfonos no reintentan al mismo tiempo
        return (exponencial * variacion).toLong().coerceIn(baseMs / 2, maximoMs)
    }

    fun reiniciar() {
        intentos = 0
    }
}

// Orden que no se pudo enviar porque el nodo estaba desconectado
data class OrdenPendiente(val comando: String, val origen: String, val creadaMs: Long)

// Cola de órdenes mientras el nodo está desconectado.
// - Por cada luz se guarda solo la ÚLTIMA orden (si se pidió encender y luego apagar, vale apagar).
// - Una orden para todas las luces reemplaza a las anteriores.
// - Las órdenes vencen: al reconectar no se ejecuta algo que se pidió hace mucho.
class ColaOrdenes(private val vigenciaMs: Long = 120_000) {
    private val ordenes = LinkedHashMap<String, OrdenPendiente>()

    @Synchronized
    fun agregar(orden: OrdenPendiente) {
        if (orden.comando.length == 1) ordenes.clear()
        val clave = if (orden.comando.length == 3) orden.comando.substring(0, 2) else "TODAS"
        ordenes.remove(clave)
        ordenes[clave] = orden
    }

    // Saca todas las órdenes: devuelve (vigentes, vencidas)
    @Synchronized
    fun tomar(ahoraMs: Long): Pair<List<OrdenPendiente>, List<OrdenPendiente>> {
        val (vigentes, vencidas) = ordenes.values.partition { ahoraMs - it.creadaMs <= vigenciaMs }
        ordenes.clear()
        return vigentes to vencidas
    }

    @Synchronized
    fun lista(): List<OrdenPendiente> = ordenes.values.toList()

    @Synchronized
    fun vaciar(): Int = ordenes.size.also { ordenes.clear() }
}

// Permite como máximo "maximo" eventos dentro de "ventanaMs".
// Se usa para limitar órdenes por portero y para detectar ráfagas de mensajes inválidos.
class LimitadorFrecuencia(private val maximo: Int, private val ventanaMs: Long) {
    private val marcas = ArrayDeque<Long>()

    @Synchronized
    fun permitir(ahoraMs: Long): Boolean {
        while (marcas.isNotEmpty() && ahoraMs - marcas.first() >= ventanaMs) marcas.removeFirst()
        if (marcas.size >= maximo) return false
        marcas.addLast(ahoraMs)
        return true
    }
}

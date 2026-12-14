package com.example.lucescondominioiot

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ==========================================
// PORTERO
// Mantiene la sesión cifrada con la central. Si la conexión se corta, se reconecta sola
// (espera exponencial) usando el hash de la sesión: la contraseña no se guarda.
// Mientras está desconectado muestra el último estado conocido y no permite enviar órdenes.
// ==========================================
class PorteroViewModel : ViewModel() {
    private val cliente = ClienteWifi()
    private var trabajo: Job? = null
    private val manejador = CoroutineExceptionHandler { _, e ->
        mensaje = "Error interno controlado: ${e.javaClass.simpleName}"
    }

    var sesionActiva by mutableStateOf(false)
        private set
    var operador by mutableStateOf("")
        private set
    var ipCentral by mutableStateOf("")
        private set
    var conectado by mutableStateOf(false)
        private set
    var estadoConexion by mutableStateOf("")
        private set
    var estadoNodo by mutableStateOf<EstadoConexionNodo?>(null)
        private set
    val luces = mutableStateListOf<EstadoLuz?>().apply { repeat(N_LUCES) { add(null) } } // null = sin datos
    var ultimaActualizacion by mutableStateOf<Long?>(null)
        private set
    var mensaje by mutableStateOf("")
        private set

    // Devuelve null si inició sesión, o el mensaje de error
    suspend fun iniciarSesion(ip: String, usuario: String, clave: String): String? {
        if (!ipValida(ip)) return "IP no válida. Debe ser como 192.168.1.20"
        val fallo = withContext(Dispatchers.IO) { cliente.iniciarSesion(ip, usuario, clave) }
        if (fallo != null) return fallo.mensaje
        operador = usuario
        ipCentral = ip
        sesionActiva = true
        conectado = true
        mensaje = ""
        escuchar()
        return null
    }

    private fun escuchar() {
        trabajo?.cancel()
        trabajo = viewModelScope.launch(manejador) {
            // Latido: la central sabe que el portero sigue ahí
            launch {
                while (isActive) {
                    delay(INTERVALO_LATIDO_MS)
                    if (conectado) withContext(Dispatchers.IO) { cliente.enviarLinea("PING") }
                }
            }
            val reintentos = Reintentos()
            while (sesionActiva) {
                // 1. Escucha a la central hasta que la conexión se corte
                while (true) {
                    val linea = withContext(Dispatchers.IO) { cliente.leerLinea() } ?: break
                    procesar(linea)
                }
                conectado = false
                if (!sesionActiva) break
                mensaje = cliente.ultimoError ?: "Se perdió la conexión con la central"

                // 2. Reconexión con espera exponencial
                while (sesionActiva) {
                    val espera = reintentos.siguienteEspera()
                    estadoConexion = "Reconectando (intento ${reintentos.intentos}) en ${(espera + 999) / 1000} s..."
                    delay(espera)
                    val fallo = withContext(Dispatchers.IO) { cliente.reconectar(ipCentral) }
                    if (fallo == null) {
                        conectado = true
                        reintentos.reiniciar()
                        estadoConexion = ""
                        mensaje = "Reconectado con la central"
                        break
                    }
                    if (fallo.definitivo) {
                        // La central rechazó la sesión (ej: se cambió la contraseña): no se insiste
                        mensaje = "${fallo.mensaje}. Vuelve a iniciar sesión"
                        estadoConexion = "Sesión rechazada por la central"
                        return@launch
                    }
                }
            }
        }
    }

    // Mensajes que llegan de la central (ya descifrados y verificados)
    private fun procesar(linea: String) {
        when {
            linea == "PING" -> Unit
            linea.startsWith("ERROR") -> mensaje = linea.removePrefix("ERROR").trim()
            linea.startsWith("INFO ") -> mensaje = linea.removePrefix("INFO ").trim()
            linea.startsWith("ESTADO_NODO ") ->
                estadoNodo = EstadoConexionNodo.entries.firstOrNull { it.name == linea.removePrefix("ESTADO_NODO ").trim() }
            else -> {
                val estado = interpretarTrama(linea)
                if (estado == null) {
                    mensaje = "Se descartó un mensaje con formato inválido"
                    return
                }
                for ((i, luz) in estado.luces) if (i in luces.indices) luces[i] = luz
                ultimaActualizacion = System.currentTimeMillis()
            }
        }
    }

    // Envía la orden a la central: "L21" (luz 2 encendida), "L30" (luz 3 apagada), "L1A" (luz 1 automática)
    // o "1" / "0" / "A" para todas las luces
    fun enviarComando(comando: String) {
        if (!conectado) {
            mensaje = "Sin conexión con la central: la orden no se envió"
            return
        }
        if (!comandoValido(comando)) return
        viewModelScope.launch(manejador) {
            val ok = withContext(Dispatchers.IO) { cliente.enviarLinea(comando) }
            mensaje = if (ok) "Orden enviada: ${describirComando(comando)}" else "No se pudo enviar la orden"
        }
    }

    fun salir() {
        sesionActiva = false
        conectado = false
        trabajo?.cancel()
        Thread { cliente.cerrarSesion() }.start()
        for (i in luces.indices) luces[i] = null
        estadoNodo = null
        ultimaActualizacion = null
        estadoConexion = ""
        mensaje = ""
    }

    override fun onCleared() {
        salir()
    }
}

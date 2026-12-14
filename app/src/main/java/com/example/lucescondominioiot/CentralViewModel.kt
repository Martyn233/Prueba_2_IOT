package com.example.lucescondominioiot

import android.app.Application
import android.content.Context
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Estados posibles de la conexión con el nodo ESP32
enum class EstadoConexionNodo { SIMULACION, CONECTANDO, CONECTADO, RECONECTANDO }

// ==========================================
// CENTRAL (administrador)
// Toda la lógica y el estado viven en este ViewModel (no en la pantalla): las conexiones
// siguen funcionando aunque la pantalla se gire o se recomponga, y el estado de las luces
// se guarda en SQLite para recuperarlo después de un corte o de cerrar la app.
// ==========================================
class CentralViewModel(app: Application) : AndroidViewModel(app) {

    val baseDatos = BaseDatos(app)
    private val preferencias = app.getSharedPreferences("config", Context.MODE_PRIVATE)
    private val servidor = ServidorWifi()
    private val nodo = ClienteNodo()
    private val cola = ColaOrdenes()
    private val reintentosNodo = Reintentos()
    private val trabajos = mutableListOf<Job>()
    private var trabajoNodo: Job? = null
    private var desconectadoDesde: Long? = null

    // Ningún error inesperado cierra la app: se registra y la central sigue funcionando
    private val manejador = CoroutineExceptionHandler { _, e ->
        registrar("Error interno controlado: ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
    }

    // ---------- Estado observable por la interfaz ----------
    var activa by mutableStateOf(false)
        private set
    var operador by mutableStateOf("")
        private set
    val ipPropia: String = ipLocal(app)
    var estadoServidor by mutableStateOf("Detenida")
        private set
    var ipNodo by mutableStateOf(preferencias.getString("ip_nodo", "") ?: "")
    var nodoActivo by mutableStateOf(false)       // true = mantener la conexión (reconecta sola)
        private set
    var estadoNodo by mutableStateOf(EstadoConexionNodo.SIMULACION)
        private set
    var detalleNodo by mutableStateOf("Sin conectar (modo simulación)")
        private set
    var valorLdr by mutableStateOf<Int?>(null)
        private set
    var oscuroSimulado by mutableStateOf(false)
        private set
    val luces = mutableStateListOf<EstadoLuz>()
    var ultimaActualizacion by mutableStateOf<Long?>(null)
        private set
    val porteros = mutableStateListOf<String>()
    val historial = mutableStateListOf<String>()
    val usuarios = mutableStateListOf<String>()
    val ordenesEnCola = mutableStateListOf<String>()
    var mensajeOrden by mutableStateOf("")
        private set
    var estadoRespaldo by mutableStateOf("")
        private set

    init {
        // Recupera el último estado conocido (guardado antes del último corte)
        val guardado = baseDatos.leerValor("ultima_trama")?.let { interpretarTrama(it) }
        repeat(N_LUCES) { i -> luces.add(guardado?.luces?.get(i) ?: EstadoLuz(false, true)) }
        ultimaActualizacion = baseDatos.leerValor("ultima_trama_ms")?.toLongOrNull()
        refrescarListas()
    }

    // ---------- Inicio y cierre ----------
    fun iniciar(nombre: String) {
        if (activa) return
        activa = true
        operador = nombre
        registrar("Inicio de sesión del administrador ($nombre)")
        trabajos += viewModelScope.launch(manejador) { servirPorteros() }
        trabajos += viewModelScope.launch(manejador) {
            // Latido: los porteros detectan en 15 s si la central se cayó
            while (activa) {
                delay(INTERVALO_LATIDO_MS)
                withContext(Dispatchers.IO) { servidor.enviarATodos("PING") }
            }
        }
        if (ipNodo.isNotBlank()) conectarNodo()
        actualizarRespaldo()
    }

    fun cerrarSesion() {
        registrar("Cierre de sesión del administrador ($operador)")
        detener()
        sincronizarRespaldo("cierre de sesión")
    }

    private fun detener() {
        activa = false
        nodoActivo = false
        trabajos.forEach { it.cancel() }
        trabajos.clear()
        trabajoNodo?.cancel()
        porteros.clear()
        estadoServidor = "Detenida"
        estadoNodo = EstadoConexionNodo.SIMULACION
        detalleNodo = "Sin conectar (modo simulación)"
        Thread {
            servidor.cerrar()
            nodo.desconectar()
        }.start()
    }

    override fun onCleared() {
        detener()
    }

    // ---------- Historial ----------
    fun registrar(evento: String) {
        baseDatos.guardarEvento(evento)
        historial.clear()
        historial.addAll(baseDatos.obtenerHistorial())
    }

    private fun refrescarListas() {
        historial.clear()
        historial.addAll(baseDatos.obtenerHistorial())
        usuarios.clear()
        usuarios.addAll(baseDatos.listarUsuarios())
    }

    // ---------- Estado de las luces ----------
    fun trama(): String = armarTrama(luces, valorLdr)

    private fun guardarEstado() {
        val ahora = System.currentTimeMillis()
        ultimaActualizacion = ahora
        baseDatos.guardarValor("ultima_trama", trama())
        baseDatos.guardarValor("ultima_trama_ms", ahora.toString())
    }

    // Envía el estado actual a todos los porteros conectados
    private fun publicarEstado() {
        val linea = trama()
        val estado = "ESTADO_NODO ${estadoNodo.name}"
        viewModelScope.launch(Dispatchers.IO + manejador) {
            servidor.enviarATodos(estado)
            servidor.enviarATodos(linea)
        }
    }

    private fun actualizarCola() {
        ordenesEnCola.clear()
        ordenesEnCola.addAll(cola.lista().map { "${describirComando(it.comando)} · ${it.origen} · ${hora(it.creadaMs)}" })
    }

    // ---------- Órdenes ----------
    // "L2A" = luz 2 automática, "L21" = encender, "L20" = apagar. "A", "1", "0" = todas las luces.
    // responder: canal para avisar al portero que dio la orden (null si la dio el admin)
    fun aplicarComando(comando: String, origen: String, responder: ((String) -> Unit)? = null) {
        if (!comandoValido(comando) || comando == "E") return
        val descripcion = describirComando(comando)
        when {
            // 1. Nodo conectado: se envía y se espera la confirmación del Arduino
            estadoNodo == EstadoConexionNodo.CONECTADO ->
                viewModelScope.launch(manejador) { enviarYConfirmar(comando, origen, responder) }

            // 2. Nodo configurado pero caído: la orden queda en cola hasta reconectar
            nodoActivo -> encolar(comando, origen, responder)

            // 3. Sin nodo: modo simulación (la misma lógica del Arduino corre en el teléfono)
            else -> {
                val orden = comando.last()
                val indices = if (comando.length == 3) listOf(comando[1] - '1') else luces.indices.toList()
                for (i in indices) luces[i] = aplicarOrden(luces[i], orden, oscuroSimulado)
                registrar("$origen: $descripcion (simulación)")
                mensajeOrden = "Simulación: $descripcion"
                guardarEstado()
                publicarEstado()
            }
        }
    }

    private fun encolar(comando: String, origen: String, responder: ((String) -> Unit)?) {
        cola.agregar(OrdenPendiente(comando, origen, System.currentTimeMillis()))
        actualizarCola()
        val descripcion = describirComando(comando)
        registrar("$origen: $descripcion (en cola: nodo desconectado)")
        mensajeOrden = "Nodo desconectado: \"$descripcion\" quedó en cola y se enviará al reconectar (vigencia 2 min)"
        responder?.invoke("INFO Nodo desconectado: la orden quedó en cola y se enviará al reconectar")
    }

    // Envía la orden y espera hasta 3 s a que la telemetría la confirme. Si no llega, reintenta 1 vez.
    // (El Arduino puede perder una orden si llega justo mientras transmite.)
    private suspend fun enviarYConfirmar(comando: String, origen: String, responder: ((String) -> Unit)?) {
        val descripcion = describirComando(comando)
        mensajeOrden = "Enviando: $descripcion..."
        for (intento in 1..2) {
            val enviado = withContext(Dispatchers.IO) { nodo.enviarLinea(comando) }
            if (!enviado) {
                encolar(comando, origen, responder)
                return
            }
            val confirmada = withTimeoutOrNull(3_000) {
                while (!ordenCumplida(comando, luces)) delay(100)
                true
            } ?: false
            if (confirmada) {
                val extra = if (intento > 1) ", al 2.º intento" else ""
                registrar("$origen: $descripcion (confirmado por el nodo$extra)")
                mensajeOrden = "Confirmado: $descripcion"
                return
            }
            if (estadoNodo != EstadoConexionNodo.CONECTADO) {
                encolar(comando, origen, responder)
                return
            }
            if (intento == 1) registrar("$origen: $descripcion sin confirmación, se reintenta")
        }
        registrar("$origen: $descripcion NO fue confirmada por el nodo")
        mensajeOrden = "El nodo no confirmó \"$descripcion\". Revisa el Arduino y vuelve a intentarlo"
        responder?.invoke("ERROR El nodo no confirmó la orden: inténtalo de nuevo")
    }

    // Al reconectar: se envían las órdenes vigentes de la cola, en orden, y se descartan las vencidas
    private suspend fun enviarCola() {
        val (vigentes, vencidas) = cola.tomar(System.currentTimeMillis())
        actualizarCola()
        vencidas.forEach { registrar("Orden vencida descartada: ${describirComando(it.comando)} (${it.origen})") }
        for (orden in vigentes) {
            if (estadoNodo != EstadoConexionNodo.CONECTADO) {
                cola.agregar(orden)
                actualizarCola()
                continue
            }
            enviarYConfirmar(orden.comando, "${orden.origen} [desde la cola]", null)
        }
    }

    // ---------- Simulación (sin nodo) ----------
    fun simularOscuridad(oscuro: Boolean) {
        oscuroSimulado = oscuro
        var cambio = false
        for (i in luces.indices) {
            if (luces[i].auto && luces[i].encendida != oscuro) {
                luces[i] = luces[i].copy(encendida = oscuro)
                cambio = true
            }
        }
        if (cambio) {
            registrar("Sensor LDR: ${if (oscuro) "oscuro" else "luz"} -> luces automáticas ${if (oscuro) "ON" else "OFF"}")
            guardarEstado()
            publicarEstado()
        }
    }

    // ---------- Nodo ESP32 + Arduino ----------
    // Conecta con el ESP32 y escucha la telemetría. Si se corta, reintenta con espera exponencial
    // (1 s, 2 s, 4 s ... 30 s) hasta que se pulse "Desconectar".
    fun conectarNodo() {
        val ip = ipNodo.trim()
        if (ip.isBlank()) {
            detalleNodo = "Escribe la IP del ESP32 (aparece en su Monitor Serie)"
            return
        }
        if (!ipValida(ip)) {
            detalleNodo = "IP no válida. Debe ser como 192.168.1.50"
            return
        }
        preferencias.edit().putString("ip_nodo", ip).apply()
        nodoActivo = true
        if (trabajoNodo?.isActive == true) return
        reintentosNodo.reiniciar()
        trabajoNodo = viewModelScope.launch(manejador) {
            while (nodoActivo) {
                estadoNodo = if (reintentosNodo.intentos == 0) EstadoConexionNodo.CONECTANDO else EstadoConexionNodo.RECONECTANDO
                detalleNodo = "Conectando con $ip..."
                val error = withContext(Dispatchers.IO) { nodo.conectar(ip, CLAVE_NODO) }
                if (error != null) {
                    if (!nodoActivo) break
                    if (desconectadoDesde == null) desconectadoDesde = System.currentTimeMillis()
                    val espera = reintentosNodo.siguienteEspera()
                    estadoNodo = EstadoConexionNodo.RECONECTANDO
                    detalleNodo = "$error\nIntento ${reintentosNodo.intentos}: nuevo intento en ${(espera + 999) / 1000} s. Las órdenes quedan en cola."
                    publicarEstado()
                    delay(espera)
                    continue
                }
                escucharNodo(ip)
                if (!nodoActivo) break
                delay(reintentosNodo.siguienteEspera())
            }
            nodo.desconectar()
            estadoNodo = EstadoConexionNodo.SIMULACION
            detalleNodo = "Sin conectar (modo simulación)"
            val descartadas = cola.vaciar()
            actualizarCola()
            if (descartadas > 0) registrar("$descartadas orden(es) en cola descartadas al desconectar el nodo")
            publicarEstado()
        }
    }

    private suspend fun escucharNodo(ip: String) {
        estadoNodo = EstadoConexionNodo.CONECTADO
        detalleNodo = "Conectado a $ip:$PUERTO_NODO"
        reintentosNodo.reiniciar()
        val caidoDesde = desconectadoDesde
        registrar(
            if (caidoDesde != null) "Nodo ESP32 reconectado tras ${(System.currentTimeMillis() - caidoDesde) / 1000} s sin conexión"
            else "Nodo ESP32 conectado ($ip)"
        )
        desconectadoDesde = null

        var primera = true
        val invalidos = LimitadorFrecuencia(5, 10_000)
        while (true) {
            val linea = withContext(Dispatchers.IO) { nodo.leerLinea() } ?: break
            if (linea.startsWith("ERROR")) {
                registrar("Nodo: $linea")
                continue
            }
            if (!linea.startsWith("[TELEMETRIA]")) continue
            val estado = interpretarTrama(linea)
            if (estado == null) {
                registrar("Mensaje del nodo descartado: formato inválido")
                if (!invalidos.permitir(System.currentTimeMillis())) {
                    registrar("Demasiados mensajes inválidos del nodo: se reinicia la conexión")
                    break
                }
                continue
            }
            procesarTelemetria(estado, primera)
            if (primera) {
                primera = false
                // En otra corrutina: este bucle debe seguir leyendo la telemetría que confirma cada orden
                viewModelScope.launch(manejador) { enviarCola() }
                sincronizarRespaldo("reconexión del nodo")
            }
        }

        // Se cortó la conexión (o se pulsó "Desconectar")
        withContext(Dispatchers.IO) { nodo.desconectar() }
        valorLdr = null
        desconectadoDesde = System.currentTimeMillis()
        estadoNodo = if (nodoActivo) EstadoConexionNodo.RECONECTANDO else EstadoConexionNodo.SIMULACION
        detalleNodo = if (nodoActivo) "Se perdió la conexión con el nodo. Reconectando..." else "Sin conectar (modo simulación)"
        registrar("Nodo ESP32 desconectado")
        publicarEstado()
    }

    private fun procesarTelemetria(estado: EstadoNodo, primera: Boolean) {
        estado.ldr?.let { valorLdr = it }
        val cambios = mutableListOf<String>()
        for ((i, nueva) in estado.luces) {
            if (i !in luces.indices || luces[i] == nueva) continue
            luces[i] = nueva
            cambios.add("${NOMBRES_LUCES[i]} ${textoLuz(nueva)}")
        }
        if (primera) {
            // Sincronización: se compara el estado real con el último que se conocía antes del corte
            registrar(
                if (cambios.isEmpty()) "Sincronización: el estado real coincide con el último conocido"
                else "Sincronización: cambios ocurridos durante la desconexión -> ${cambios.joinToString("; ")}"
            )
        } else if (cambios.isNotEmpty()) {
            registrar("Nodo: ${cambios.joinToString("; ")} | LDR ${valorLdr ?: "-"}")
        }
        if (primera || cambios.isNotEmpty()) {
            guardarEstado()
            publicarEstado()
        } else {
            ultimaActualizacion = System.currentTimeMillis()
        }
    }

    fun desconectarNodo() {
        nodoActivo = false
        Thread { nodo.desconectar() }.start()
    }

    // ---------- Porteros ----------
    private suspend fun servirPorteros() {
        while (activa) {
            val abierto = withContext(Dispatchers.IO) { servidor.iniciar() }
            if (!abierto) {
                estadoServidor = "No se pudo abrir el puerto $PUERTO_CENTRAL. Reintentando..."
                delay(3_000)
                continue
            }
            estadoServidor = "Central activa"
            registrar("Central iniciada en $ipPropia:$PUERTO_CENTRAL (canal cifrado AES-256-GCM)")
            while (activa) {
                val conexion = withContext(Dispatchers.IO) { servidor.esperarCliente() } ?: break
                viewModelScope.launch(manejador) { atenderPortero(conexion) }
            }
            // El servidor falló: se cierra y se vuelve a abrir
            withContext(Dispatchers.IO) { servidor.cerrar() }
            porteros.clear()
            if (activa) {
                estadoServidor = "Reiniciando la central..."
                delay(1_000)
            }
        }
    }

    // Atiende a un portero: primero valida su sesión y luego recibe sus comandos cifrados
    private suspend fun atenderPortero(conexion: ClienteRemoto) {
        suspend fun enviar(linea: String) = withContext(Dispatchers.IO) { conexion.enviar(linea) }
        suspend fun cerrar() = withContext(Dispatchers.IO) { servidor.quitar(conexion) }

        // 1. "LOGIN <usuario> <nonce>"
        val partes = withContext(Dispatchers.IO) { conexion.leerLinea() }?.split(" ")
        if (partes == null || partes.firstOrNull() != "LOGIN") {
            cerrar()
            return
        }
        if (partes.size != 3 || !esHex(partes[2], 32)) {
            registrar("Conexión rechazada: versión de la app del portero sin cifrado")
            enviar("ERROR Actualiza la app del portero (se requiere conexión cifrada)")
            cerrar()
            return
        }
        val nombre = partes[1]
        val nonce = partes[2]

        // 2. Reto: la contraseña nunca viaja por la red
        val credenciales = baseDatos.obtenerCredenciales(nombre)
        val salt = credenciales?.salt ?: generarHex(16) // usuario inexistente: salt falso
        val reto = generarHex(16)
        enviar("RETO $salt $reto")

        val respuesta = withContext(Dispatchers.IO) { conexion.leerLinea() }?.removePrefix("CLAVE ")?.trim()
        val correcta = credenciales != null && respuesta != null &&
            iguales(respuesta, sha256(reto + credenciales.hash))

        if (!correcta) {
            registrar("Acceso denegado a '$nombre' (credenciales incorrectas)")
            enviar("ERROR Usuario o contraseña incorrectos")
            cerrar()
            return
        }
        if (credenciales?.rol != ROL_PORTERO) {
            registrar("Acceso denegado a '$nombre' (no es portero)")
            enviar("ERROR Este usuario no tiene rol de portero")
            cerrar()
            return
        }

        // 3. Sesión cifrada
        enviar("OK")
        conexion.activarCifrado(derivarClavesSesion(credenciales.hash, reto, nonce))
        conexion.autenticado = true
        enviar("ESTADO_NODO ${estadoNodo.name}")
        enviar(trama())
        porteros.add(nombre)
        registrar("Portero $nombre conectado (canal cifrado)")

        // 4. Comandos: el portero SOLO puede prender, apagar o dejar en automático las luces
        //    (todas: "1", "0", "A"; una sola: "L<n>1", "L<n>0", "L<n>A")
        val responder: (String) -> Unit = { texto ->
            viewModelScope.launch(Dispatchers.IO + manejador) { conexion.enviar(texto) }
        }
        while (true) {
            val linea = withContext(Dispatchers.IO) { conexion.leerLinea() } ?: break
            when {
                linea == "PING" -> Unit
                !conexion.limitador.permitir(System.currentTimeMillis()) -> {
                    registrar("Bloqueado: $nombre envió demasiadas órdenes seguidas")
                    enviar("ERROR Demasiadas órdenes seguidas: espera un momento")
                }
                comandoValido(linea) && linea != "E" -> aplicarComando(linea, "Portero $nombre", responder)
                else -> {
                    registrar("Bloqueado: $nombre intentó '${linea.take(20)}' (sin permiso)")
                    enviar("ERROR Sin permiso para esa acción")
                }
            }
        }

        if (conexion.integridadFallida) {
            registrar("Seguridad: mensaje alterado, repetido o inválido de $nombre. Conexión cerrada")
        }
        porteros.remove(nombre)
        cerrar()
        registrar("Portero $nombre desconectado")
    }

    // ---------- Usuarios ----------
    fun crearUsuario(nombre: String, clave: String, rol: String): Boolean {
        val creado = baseDatos.registrarUsuario(nombre, clave, rol)
        if (creado) {
            registrar("Usuario creado: $nombre ($rol)")
            usuarios.clear()
            usuarios.addAll(baseDatos.listarUsuarios())
        }
        return creado
    }

    // ---------- Respaldo del historial en almacenamiento externo ----------
    private fun archivoRespaldo(): File? {
        val carpeta = getApplication<Application>().getExternalFilesDir(null) ?: return null
        if (Environment.getExternalStorageState(carpeta) != Environment.MEDIA_MOUNTED) return null
        return File(carpeta, "historial_condominio.csv")
    }

    private fun actualizarRespaldo(prefijo: String = "") {
        val pendientes = baseDatos.eventosSinRespaldo()
        val ruta = archivoRespaldo()?.absolutePath ?: "no disponible"
        estadoRespaldo = (if (prefijo.isNotEmpty()) "$prefijo\n" else "") +
            "Eventos sin respaldar: $pendientes · Archivo: $ruta"
    }

    // Copia al CSV externo los eventos que aún no se respaldaron. Se llama tras cada reconexión
    // del nodo, al cerrar sesión y con el botón "Respaldar". Si falla, se reintenta la próxima vez.
    fun sincronizarRespaldo(motivo: String) {
        viewModelScope.launch(manejador) {
            val archivo = archivoRespaldo()
            if (archivo == null) {
                actualizarRespaldo("Almacenamiento externo no disponible: el respaldo queda pendiente")
                return@launch
            }
            val copiados = withContext(Dispatchers.IO) { baseDatos.respaldarEn(archivo) }
            actualizarRespaldo(
                when {
                    copiados < 0 -> "No se pudo escribir el respaldo ($motivo): se reintentará"
                    else -> "Respaldo ${hora(System.currentTimeMillis())} ($motivo): $copiados eventos copiados"
                }
            )
        }
    }

    // Antes de borrar el historial se respalda, para no perder eventos
    fun limpiarHistorial() {
        viewModelScope.launch(manejador) {
            val archivo = archivoRespaldo()
            val copiados = archivo?.let { withContext(Dispatchers.IO) { baseDatos.respaldarEn(it) } }
            if (copiados == null || copiados < 0) {
                actualizarRespaldo("No se pudo respaldar: el historial NO se borró para no perder eventos")
                return@launch
            }
            baseDatos.limpiarHistorial()
            historial.clear()
            actualizarRespaldo("Historial respaldado y limpiado")
        }
    }
}

fun hora(ms: Long): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

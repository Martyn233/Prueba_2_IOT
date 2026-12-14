package com.example.lucescondominioiot

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

// Puerto de red (TCP) donde la central espera a los porteros
const val PUERTO_CENTRAL = 5000

// Puerto (TCP) donde el ESP32 espera a la central (teléfono administrador)
const val PUERTO_NODO = 5001

// Clave compartida con el ESP32. DEBE ser igual a CLAVE_NODO del sketch esp32_puente_wifi.ino
const val CLAVE_NODO = "condominio2026"

// Latido: la central y el portero se envían "PING" cada 5 s.
// 15 s sin recibir nada = conexión caída (aunque el socket no lo haya notado).
const val INTERVALO_LATIDO_MS = 5_000L
const val TIEMPO_SIN_DATOS_MS = 15_000

// Línea demasiado larga: se trata como un ataque o un error y se corta la conexión
class LineaDemasiadoLargaException : IOException("Mensaje demasiado largo")

// Lee líneas de texto con un largo máximo.
// (BufferedReader.readLine() no tiene límite: un equipo malicioso podría agotar la memoria).
class LectorLineas(entrada: InputStream, private val maximo: Int = LARGO_MAXIMO_LINEA) {
    private val buffer = BufferedInputStream(entrada)

    // Devuelve la línea sin el salto, o null si la conexión se cerró
    fun leer(): String? {
        val linea = ByteArrayOutputStream()
        while (true) {
            val b = buffer.read()
            if (b == -1) return if (linea.size() == 0) null else linea.toString("UTF-8").trim()
            if (b == '\n'.code) return linea.toString("UTF-8").trim()
            if (linea.size() >= maximo) throw LineaDemasiadoLargaException()
            linea.write(b)
        }
    }
}

fun escribirLinea(salida: OutputStream, texto: String) {
    salida.write((texto + "\n").toByteArray(Charsets.UTF_8))
    salida.flush()
}

// Motivo por el que no se pudo conectar. definitivo = no tiene sentido reintentar (credenciales)
class FalloConexion(val mensaje: String, val definitivo: Boolean = false)

// ==========================================
// PORTERO: conexión cifrada con la central
// ==========================================
class ClienteWifi(private val puerto: Int = PUERTO_CENTRAL) {
    @Volatile private var socket: Socket? = null
    @Volatile private var lector: LectorLineas? = null
    @Volatile private var salida: OutputStream? = null
    @Volatile private var canal: CanalCifrado? = null

    // H = SHA-256(salt + contraseña): permite reconectar sin guardar la contraseña
    @Volatile private var hashSesion: String? = null
    private var usuario = ""

    // Último problema de seguridad o de red detectado (se muestra al usuario)
    @Volatile var ultimoError: String? = null
        private set

    // Inicia sesión con usuario y contraseña. Devuelve null si todo salió bien.
    fun iniciarSesion(ip: String, usuario: String, clave: String): FalloConexion? =
        conectar(ip, usuario) { salt -> sha256(salt + clave) }

    // Vuelve a conectarse con la sesión anterior (después de un corte)
    fun reconectar(ip: String): FalloConexion? {
        val hash = hashSesion ?: return FalloConexion("Sesión cerrada", definitivo = true)
        return conectar(ip, usuario) { hash }
    }

    private fun conectar(ip: String, usuario: String, calcularHash: (String) -> String): FalloConexion? {
        if (ip.isBlank()) return FalloConexion("Escribe la IP de la central", definitivo = true)
        cerrarSocket()
        return try {
            val nuevoSocket = Socket()
            nuevoSocket.connect(InetSocketAddress(ip, puerto), 4000)
            nuevoSocket.soTimeout = 8000 // máximo de espera durante el login
            socket = nuevoSocket
            lector = LectorLineas(nuevoSocket.getInputStream())
            salida = nuevoSocket.getOutputStream()

            // 1. Se presenta con un nonce propio (aporta aleatoriedad a la clave de sesión)
            val nonce = generarHex(16)
            escribirLinea(nuevoSocket.getOutputStream(), "LOGIN $usuario $nonce")
            val partes = lector?.leer()?.split(" ") ?: return fallar("La central no respondió")
            if (partes.firstOrNull() == "ERROR") return fallar(partes.drop(1).joinToString(" "), definitivo = true)
            if (partes.size != 3 || partes[0] != "RETO" || !esHex(partes[2], 32)) {
                return fallar("Respuesta inválida de la central")
            }

            // 2. Se envía SHA-256(reto + H): la contraseña nunca viaja
            val hash = calcularHash(partes[1])
            escribirLinea(nuevoSocket.getOutputStream(), "CLAVE " + sha256(partes[2] + hash))

            val resultado = lector?.leer() ?: return fallar("La central cerró la conexión")
            if (resultado != "OK") return fallar(resultado.removePrefix("ERROR").trim(), definitivo = true)

            // 3. Desde aquí todo va cifrado con claves de sesión que nunca viajaron
            canal = CanalCifrado.paraPortero(derivarClavesSesion(hash, partes[2], nonce))
            hashSesion = hash
            this.usuario = usuario
            ultimoError = null
            nuevoSocket.soTimeout = TIEMPO_SIN_DATOS_MS
            null
        } catch (e: IOException) {
            fallar("No se pudo conectar con $ip. Revisa la IP y que la central esté abierta")
        }
    }

    private fun fallar(mensaje: String, definitivo: Boolean = false): FalloConexion {
        cerrarSocket()
        return FalloConexion(mensaje, definitivo)
    }

    fun enviarLinea(linea: String): Boolean {
        val destino = salida ?: return false
        val cifrador = canal ?: return false
        return try {
            synchronized(this) { escribirLinea(destino, cifrador.cifrar(linea)) }
            true
        } catch (e: IOException) {
            false
        }
    }

    // Espera hasta recibir una línea. Devuelve null si la conexión se cerró, se cayó
    // o llegó un mensaje alterado (en ese caso corta la conexión por seguridad).
    fun leerLinea(): String? {
        val origen = lector ?: return null
        return try {
            val linea = origen.leer() ?: return null
            val texto = canal?.descifrar(linea)
            if (texto == null) {
                ultimoError = "Mensaje alterado o repetido: se cortó la conexión por seguridad"
                cerrarSocket()
            }
            texto
        } catch (e: LineaDemasiadoLargaException) {
            ultimoError = "Mensaje demasiado largo: se cortó la conexión por seguridad"
            cerrarSocket()
            null
        } catch (e: IOException) {
            null
        }
    }

    private fun cerrarSocket() {
        try {
            socket?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        socket = null
        lector = null
        salida = null
        canal = null
    }

    // Cierra la conexión y olvida la sesión
    fun cerrarSesion() {
        cerrarSocket()
        hashSesion = null
    }
}

// ==========================================
// CENTRAL: conexión con el nodo ESP32 (que a su vez habla con el Arduino UNO)
// El firmware del ESP32 no cambia: la central valida estrictamente cada mensaje que recibe.
// ==========================================
class ClienteNodo {
    @Volatile private var socket: Socket? = null
    @Volatile private var lector: LectorLineas? = null
    @Volatile private var salida: OutputStream? = null

    // Conecta con el ESP32 y se autentica por reto con la clave compartida.
    // Devuelve null si todo salió bien, o el mensaje de error.
    fun conectar(ip: String, clave: String): String? {
        if (ip.isBlank()) return "Escribe la IP del ESP32 (aparece en su Monitor Serie)"
        desconectar()
        return try {
            val nuevoSocket = Socket()
            nuevoSocket.connect(InetSocketAddress(ip, PUERTO_NODO), 4000)
            nuevoSocket.soTimeout = 8000
            socket = nuevoSocket
            lector = LectorLineas(nuevoSocket.getInputStream())
            salida = nuevoSocket.getOutputStream()

            // 1. El ESP32 envía "RETO <hex>"
            val partes = lector?.leer()?.split(" ") ?: return fallar("El ESP32 no respondió")
            if (partes.size != 2 || partes[0] != "RETO" || !esHex(partes[1], 32)) {
                return fallar("Respuesta inválida del ESP32")
            }

            // 2. Se responde SHA-256(reto + clave): la clave nunca viaja por la red
            enviarLinea("CLAVE " + sha256(partes[1] + clave))

            // 3. El ESP32 contesta "OK" o "ERROR ..."
            val resultado = lector?.leer() ?: return fallar("El ESP32 cerró la conexión")
            if (resultado != "OK") return fallar(resultado.removePrefix("ERROR").trim())

            // El Arduino envía telemetría cada 2 s: 10 s sin datos = nodo caído
            nuevoSocket.soTimeout = 10000
            null
        } catch (e: IOException) {
            fallar("No se pudo conectar con el ESP32 en $ip:$PUERTO_NODO")
        }
    }

    private fun fallar(mensaje: String): String {
        desconectar()
        return mensaje
    }

    fun enviarLinea(linea: String): Boolean {
        val destino = salida ?: return false
        return try {
            synchronized(this) { escribirLinea(destino, linea) }
            true
        } catch (e: IOException) {
            false
        }
    }

    // Devuelve null si la conexión se cerró, pasaron 10 s sin datos o llegó un mensaje gigante
    fun leerLinea(): String? = try {
        lector?.leer()
    } catch (e: IOException) {
        null
    }

    fun desconectar() {
        try {
            socket?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        socket = null
        lector = null
        salida = null
    }
}

// ==========================================
// CENTRAL: un portero conectado
// ==========================================
class ClienteRemoto(private val socket: Socket) {
    private val lector = LectorLineas(socket.getInputStream())
    private val salida = socket.getOutputStream()
    @Volatile private var canal: CanalCifrado? = null

    @Volatile var autenticado = false
    @Volatile var integridadFallida = false
        private set

    // Límite: 5 órdenes cada 2 s por portero
    val limitador = LimitadorFrecuencia(5, 2_000)

    init {
        socket.soTimeout = 8000 // durante el login
    }

    // Después del "OK" todo lo que se envía y recibe va cifrado
    fun activarCifrado(claves: ClavesSesion) {
        canal = CanalCifrado.paraCentral(claves)
        socket.soTimeout = TIEMPO_SIN_DATOS_MS
    }

    fun leerLinea(): String? = try {
        val linea = lector.leer()
        val cifrador = canal
        when {
            linea == null -> null
            cifrador == null -> linea                         // etapa de login (sin secretos)
            else -> cifrador.descifrar(linea) ?: run {         // alterado, repetido o sin cifrar
                integridadFallida = true
                null
            }
        }
    } catch (e: IOException) {
        if (e is LineaDemasiadoLargaException) integridadFallida = true
        null
    }

    @Synchronized
    fun enviar(linea: String): Boolean = try {
        escribirLinea(salida, canal?.cifrar(linea) ?: linea)
        true
    } catch (e: IOException) {
        false
    }

    fun cerrar() {
        try {
            socket.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
    }
}

// CENTRAL: servidor Wi-Fi que recibe a los porteros
class ServidorWifi {
    @Volatile private var servidor: ServerSocket? = null
    private val conectados = CopyOnWriteArrayList<ClienteRemoto>()

    fun iniciar(): Boolean = try {
        servidor = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(PUERTO_CENTRAL))
        }
        true
    } catch (e: IOException) {
        false
    }

    // Se queda esperando hasta que un portero se conecte
    fun esperarCliente(): ClienteRemoto? = try {
        val socket = servidor?.accept()
        if (socket == null) null else ClienteRemoto(socket).also { conectados.add(it) }
    } catch (e: IOException) {
        null
    }

    // Solo reciben el estado los porteros que iniciaron sesión
    fun enviarATodos(linea: String) {
        conectados.filter { it.autenticado }.forEach { it.enviar(linea) }
    }

    fun quitar(conexion: ClienteRemoto) {
        conectados.remove(conexion)
        conexion.cerrar()
    }

    fun cerrar() {
        try {
            servidor?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        servidor = null
        conectados.forEach { it.cerrar() }
        conectados.clear()
    }
}

// Compara dos textos en tiempo constante (evita ataques por tiempo de respuesta)
fun iguales(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

// IP de este teléfono en la red Wi-Fi
// Se usa la IP del Wi-Fi (no la de datos móviles), que es la que ven los porteros y el ESP32.
fun ipLocal(context: Context): String {
    // 1. Interfaz Wi-Fi del teléfono (normalmente "wlan0")
    try {
        val ipWifi = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
        if (ipWifi != null) return ipWifi
    } catch (e: Exception) {
        // si falla, se usa la red activa
    }

    // 2. Respaldo: la red activa
    val conectividad = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val red = conectividad.activeNetwork ?: return "sin red"
    val esWifi = conectividad.getNetworkCapabilities(red)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val ip = conectividad.getLinkProperties(red)?.linkAddresses
        ?.map { it.address }
        ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?.hostAddress ?: return "sin red"
    return if (esWifi) ip else "$ip (¡datos móviles! conecta el Wi-Fi)"
}

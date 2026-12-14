package com.example.lucescondominioiot

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

// Prueba de integración con sockets TCP reales (127.0.0.1):
// el ClienteWifi del portero contra una central mínima hecha con las mismas clases de la app.
class CanalPorteroIntegracionTest {
    private val salt = "a1b2c3d4e5f60718a1b2c3d4e5f60718"
    private val hashGuardado = sha256(salt + "1234")   // lo que la central tiene en SQLite

    // Central de prueba: hace el login por reto, activa el cifrado y ejecuta "alAutenticar"
    private fun centralDePrueba(veces: Int = 1, alAutenticar: (ClienteRemoto) -> Unit): Pair<Int, Thread> {
        val servidor = ServerSocket()
        servidor.bind(InetSocketAddress("127.0.0.1", 0))
        val hilo = thread {
            servidor.use { repeat(veces) { _ ->
                val conexion = ClienteRemoto(servidor.accept())
                val partes = conexion.leerLinea()!!.split(" ")
                assertEquals("LOGIN", partes[0])
                val reto = generarHex(16)
                conexion.enviar("RETO $salt $reto")
                val respuesta = conexion.leerLinea()!!.removePrefix("CLAVE ")
                if (respuesta != sha256(reto + hashGuardado)) {
                    conexion.enviar("ERROR Usuario o contraseña incorrectos")
                    conexion.cerrar()
                    return@repeat
                }
                conexion.enviar("OK")
                conexion.activarCifrado(derivarClavesSesion(hashGuardado, reto, partes[2]))
                alAutenticar(conexion)
                conexion.cerrar()
            } }
        }
        return servidor.localPort to hilo
    }

    @Test
    fun loginCifradoYOrdenDeIdaYVuelta() {
        var recibido: String? = null
        val (puerto, hilo) = centralDePrueba { conexion ->
            conexion.enviar("[TELEMETRIA] LDR: 670 | L1: ON A | L2: ON M | L3: OFF M | L4: ON A")
            recibido = conexion.leerLinea()
        }
        val portero = ClienteWifi(puerto)
        assertNull(portero.iniciarSesion("127.0.0.1", "portero", "1234"))
        assertEquals("[TELEMETRIA] LDR: 670 | L1: ON A | L2: ON M | L3: OFF M | L4: ON A", portero.leerLinea())
        assertTrue(portero.enviarLinea("L40"))
        hilo.join(5_000)
        assertEquals("L40", recibido)
        portero.cerrarSesion()
    }

    @Test
    fun contrasenaIncorrectaEsDefinitiva() {
        val (puerto, hilo) = centralDePrueba { }
        val fallo = ClienteWifi(puerto).iniciarSesion("127.0.0.1", "portero", "9999")
        hilo.join(5_000)
        assertNotNull(fallo)
        assertTrue(fallo!!.definitivo)
        assertEquals("Usuario o contraseña incorrectos", fallo.mensaje)
    }

    @Test
    fun reconexionSinGuardarLaContrasena() {
        val (puerto, hilo) = centralDePrueba(veces = 2) { it.enviar("PING") }
        val portero = ClienteWifi(puerto)
        assertNull(portero.iniciarSesion("127.0.0.1", "portero", "1234"))
        assertEquals("PING", portero.leerLinea())
        assertNull("la central cortó: se detecta la caída", portero.leerLinea())

        // Segunda conexión: el portero se reconecta con el hash de la sesión (sin la contraseña)
        assertNull(portero.reconectar("127.0.0.1"))
        assertEquals("PING", portero.leerLinea())
        hilo.join(5_000)
        portero.cerrarSesion()
        assertTrue("sin sesión no se puede reconectar", portero.reconectar("127.0.0.1")!!.definitivo)
    }

    @Test
    fun atacanteQueAlteraUnMensajeEsDetectado() {
        var integridad = false
        val (puerto, hilo) = centralDePrueba { conexion ->
            assertNull(conexion.leerLinea())          // llega un mensaje alterado
            integridad = conexion.integridadFallida
        }
        // El "atacante" hace el login real y luego inyecta una orden cifrada con clave falsa
        val socket = Socket("127.0.0.1", puerto)
        val lector = LectorLineas(socket.getInputStream())
        val salida = socket.getOutputStream()
        val nonce = generarHex(16)
        escribirLinea(salida, "LOGIN portero $nonce")
        val (_, saltRecibido, reto) = lector.leer()!!.split(" ")
        escribirLinea(salida, "CLAVE " + sha256(reto + sha256(saltRecibido + "1234")))
        assertEquals("OK", lector.leer())
        val falso = CanalCifrado.paraPortero(derivarClavesSesion(sha256("otra"), reto, nonce))
        escribirLinea(salida, falso.cifrar("1"))
        hilo.join(5_000)
        socket.close()
        assertTrue("la central marca la falla de integridad", integridad)
    }
}

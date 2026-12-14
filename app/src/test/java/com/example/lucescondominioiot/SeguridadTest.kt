package com.example.lucescondominioiot

import org.junit.Assert.*
import org.junit.Test

// Pruebas del cifrado AES-256-GCM y de la integridad por mensaje
class SeguridadTest {
    private val hash = sha256("salt1234" + "1234")
    private val reto = generarHex(16)
    private val nonce = generarHex(16)

    private fun par(): Pair<CanalCifrado, CanalCifrado> {
        val claves = derivarClavesSesion(hash, reto, nonce)
        return CanalCifrado.paraPortero(claves) to CanalCifrado.paraCentral(claves)
    }

    @Test
    fun idaYVueltaEnAmbosSentidos() {
        val (portero, central) = par()
        val cifrado = portero.cifrar("L21")
        assertTrue(cifrado.startsWith("SEC "))
        assertFalse("el texto no debe verse en la red", cifrado.contains("L21"))
        assertEquals("L21", central.descifrar(cifrado))
        val respuesta = central.cifrar("[TELEMETRIA] LDR: 670 | L1: ON A | L2: ON M | L3: OFF M | L4: ON A")
        assertEquals("[TELEMETRIA] LDR: 670 | L1: ON A | L2: ON M | L3: OFF M | L4: ON A", portero.descifrar(respuesta))
    }

    @Test
    fun mismoTextoSeCifraDistintoCadaVez() {
        val (portero, _) = par()
        assertNotEquals(portero.cifrar("PING"), portero.cifrar("PING"))
    }

    @Test
    fun mensajeAlteradoSeRechaza() {
        val (portero, central) = par()
        val cifrado = portero.cifrar("L20")
        // Se cambia un solo carácter (un bit en la red)
        val ultimo = cifrado.last()
        val alterado = cifrado.dropLast(1) + (if (ultimo == '0') '1' else '0')
        assertNull(central.descifrar(alterado))
    }

    @Test
    fun mensajeRepetidoSeRechaza() {
        val (portero, central) = par()
        val cifrado = portero.cifrar("L41")
        assertEquals("L41", central.descifrar(cifrado))
        assertNull("un atacante no puede reenviar la misma orden", central.descifrar(cifrado))
    }

    @Test
    fun mensajesReordenadosSeRechazan() {
        val (portero, central) = par()
        val primero = portero.cifrar("L11")
        val segundo = portero.cifrar("L10")
        assertNull(central.descifrar(segundo))
        assertEquals("L11", central.descifrar(primero))
    }

    @Test
    fun claveIncorrectaNoDescifra() {
        val (portero, _) = par()
        val intruso = CanalCifrado.paraCentral(derivarClavesSesion(sha256("salt1234" + "9999"), reto, nonce))
        assertNull(intruso.descifrar(portero.cifrar("1")))
    }

    @Test
    fun otraSesionNoDescifra() {
        val (portero, _) = par()
        val otraSesion = CanalCifrado.paraCentral(derivarClavesSesion(hash, generarHex(16), nonce))
        assertNull(otraSesion.descifrar(portero.cifrar("1")))
    }

    @Test
    fun textoPlanoOBasuraSeRechaza() {
        val (_, central) = par()
        listOf("L21", "SEC ", "SEC zz", "SEC 00", "SEC " + "ab".repeat(40)).forEach { assertNull(it, central.descifrar(it)) }
    }
}

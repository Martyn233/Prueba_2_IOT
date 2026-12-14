package com.example.lucescondominioiot

import org.junit.Assert.*
import org.junit.Test

// Pruebas del protocolo y de la validación de mensajes (no necesitan teléfono)
class ProtocoloLucesTest {

    @Test
    fun interpretaTramaDelArduino() {
        val estado = interpretarTrama("[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: OFF A")!!
        assertEquals(312, estado.ldr)
        assertEquals(4, estado.luces.size)
        assertEquals(EstadoLuz(encendida = true, auto = true), estado.luces[0])
        assertEquals(EstadoLuz(encendida = false, auto = false), estado.luces[1])
        assertEquals(EstadoLuz(encendida = true, auto = false), estado.luces[2])
        assertEquals(EstadoLuz(encendida = false, auto = true), estado.luces[3])
    }

    @Test
    fun tramaArmadaSeLeeIgual() {
        val luces = listOf(EstadoLuz(true, false), EstadoLuz(false, true), EstadoLuz(true, true), EstadoLuz(false, false))
        val leido = interpretarTrama(armarTrama(luces, 700))!!
        assertEquals(700, leido.ldr)
        assertEquals(luces, (0 until 4).map { leido.luces[it] })
        // La central sin nodo envía "LDR: -"
        assertNull(interpretarTrama(armarTrama(luces, null))!!.ldr)
    }

    @Test
    fun rechazaTramasDanadasOManipuladas() {
        val invalidas = listOf(
            "",
            "[TELEMETRIA] LDR: 2000 | L1: ON A | L2: OFF M | L3: ON M | L4: OFF A",   // LDR fuera de rango
            "[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M",                // falta una luz
            "[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: OFF A | L5: ON A", // sobra una
            "[TELEMETRIA] LDR: 312 | L2: ON A | L1: OFF M | L3: ON M | L4: OFF A",   // desordenada
            "[TELEMETRIA] LDR: 312 | L1: ON A | L1: OFF M | L3: ON M | L4: OFF A",   // repetida
            "[TELEMETRIA] LDR: 312 | L1: MEDIO A | L2: OFF M | L3: ON M | L4: OFF A",// valor desconocido
            "[TELEMETRIA] LDR: 312 | L1: ON A | L2: OFF M | L3: ON M | L4: OFF A; L1A", // texto extra
            "[TELEMETRIA] Luces: ON | Modo: AUTO | LDR: 312",                       // formato antiguo
            "[TELEMETRIA] LDR: 312 | L1: ON A" + " | L2: OFF M".repeat(100),         // demasiado larga
        )
        invalidas.forEach { assertNull(it.take(60), interpretarTrama(it)) }
    }

    @Test
    fun soloSeAceptanComandosValidos() {
        listOf("A", "1", "0", "E", "L1A", "L21", "L30", "L41").forEach { assertTrue(it, comandoValido(it)) }
        listOf("", "X", "L5A", "L0A", "L1", "L1X", "l1a", "L11 ", "RESET", "L1A;L21").forEach {
            assertFalse(it, comandoValido(it))
        }
    }

    @Test
    fun ordenesSobreUnaLuz() {
        val apagada = EstadoLuz(false, true)
        assertEquals(EstadoLuz(true, false), aplicarOrden(apagada, '1', oscuro = false))
        assertEquals(EstadoLuz(false, false), aplicarOrden(apagada, '0', oscuro = true))
        assertEquals(EstadoLuz(true, true), aplicarOrden(apagada, 'A', oscuro = true))
        assertEquals(EstadoLuz(false, true), aplicarOrden(apagada, 'A', oscuro = false))
    }

    @Test
    fun confirmaOrdenSegunTelemetria() {
        val luces = listOf(EstadoLuz(true, true), EstadoLuz(true, false), EstadoLuz(false, false), EstadoLuz(false, true))
        assertTrue(ordenCumplida("L21", luces))
        assertTrue(ordenCumplida("L30", luces))
        assertTrue(ordenCumplida("L1A", luces))
        assertFalse(ordenCumplida("L11", luces))   // está encendida pero en automático
        assertFalse(ordenCumplida("1", luces))
        assertTrue(ordenCumplida("A", luces.map { it.copy(auto = true) }))
    }

    @Test
    fun describeComandos() {
        assertEquals("Pasillos: encender", describirComando("L21"))
        assertEquals("Todas las luces: modo automático", describirComando("A"))
    }

    @Test
    fun validaIp() {
        listOf("192.168.1.50", "10.0.2.2", "0.0.0.0").forEach { assertTrue(it, ipValida(it)) }
        listOf("", "192.168.1", "256.1.1.1", "a.b.c.d", "1.2.3.4.5", "192.168.1.50 ").forEach { assertFalse(it, ipValida(it)) }
    }
}

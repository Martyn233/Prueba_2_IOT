package com.example.lucescondominioiot

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

// Pruebas de recuperación tras desconexiones y tolerancia a errores
class RecuperacionTest {

    @Test
    fun esperaExponencialConTope() {
        val r = Reintentos(baseMs = 1_000, maximoMs = 30_000, azar = { 0.5 })   // sin variación
        val esperas = List(7) { r.siguienteEspera() }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), esperas)
        r.reiniciar()
        assertEquals(1_000L, r.siguienteEspera())
    }

    @Test
    fun variacionAleatoriaDentroDeRango() {
        repeat(100) {
            val espera = Reintentos().siguienteEspera()
            assertTrue(espera in 800L..1_200L)
        }
    }

    @Test
    fun colaGuardaSoloLaUltimaOrdenPorLuz() {
        val cola = ColaOrdenes()
        cola.agregar(OrdenPendiente("L21", "Admin", 0))
        cola.agregar(OrdenPendiente("L30", "Admin", 0))
        cola.agregar(OrdenPendiente("L20", "Portero", 0))   // reemplaza a L21
        assertEquals(listOf("L30", "L20"), cola.lista().map { it.comando })
    }

    @Test
    fun ordenGlobalReemplazaALasAnteriores() {
        val cola = ColaOrdenes()
        cola.agregar(OrdenPendiente("L21", "Admin", 0))
        cola.agregar(OrdenPendiente("A", "Admin", 0))
        cola.agregar(OrdenPendiente("L40", "Admin", 0))
        assertEquals(listOf("A", "L40"), cola.lista().map { it.comando })
    }

    @Test
    fun ordenesVencidasSeDescartan() {
        val cola = ColaOrdenes(vigenciaMs = 120_000)
        cola.agregar(OrdenPendiente("L11", "Admin", 0))
        cola.agregar(OrdenPendiente("L21", "Admin", 100_000))
        val (vigentes, vencidas) = cola.tomar(ahoraMs = 150_000)
        assertEquals(listOf("L21"), vigentes.map { it.comando })
        assertEquals(listOf("L11"), vencidas.map { it.comando })
        assertTrue(cola.lista().isEmpty())
    }

    @Test
    fun limitadorBloqueaRafagas() {
        val limite = LimitadorFrecuencia(maximo = 5, ventanaMs = 2_000)
        repeat(5) { assertTrue(limite.permitir(1_000)) }
        assertFalse(limite.permitir(1_500))
        assertTrue(limite.permitir(3_100))     // pasó la ventana
    }

    @Test
    fun lectorRechazaLineasGigantes() {
        val datos = ("A".repeat(LARGO_MAXIMO_LINEA + 10) + "\n").toByteArray()
        val lector = LectorLineas(ByteArrayInputStream(datos))
        try {
            lector.leer()
            fail("debía rechazar la línea")
        } catch (e: LineaDemasiadoLargaException) {
            // correcto
        }
    }

    @Test
    fun lectorLeeVariasLineasYFinDeConexion() {
        val lector = LectorLineas(ByteArrayInputStream("OK\r\nRETO abc\nultima".toByteArray()))
        assertEquals("OK", lector.leer())
        assertEquals("RETO abc", lector.leer())
        assertEquals("ultima", lector.leer())
        assertNull(lector.leer())
    }
}

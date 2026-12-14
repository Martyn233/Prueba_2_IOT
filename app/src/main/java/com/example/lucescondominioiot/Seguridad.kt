package com.example.lucescondominioiot

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// ==========================================
// SEGURIDAD DEL TRANSPORTE (canal central <-> portero)
//
// 1. Login por reto (la contraseña nunca viaja):
//      portero -> "LOGIN <usuario> <nonce del portero>"
//      central -> "RETO <salt> <reto>"
//      portero -> "CLAVE SHA-256(reto + H)"      con H = SHA-256(salt + contraseña)
//      central -> "OK"
// 2. Ambos derivan claves de sesión que NUNCA viajan por la red:
//      K       = HMAC-SHA256(H, "LUCES-IOT-v2|reto|nonce")
//      K_c2s   = HMAC-SHA256(K, "c2s")   (portero -> central)
//      K_s2c   = HMAC-SHA256(K, "s2c")   (central -> portero)
// 3. Desde ahí cada mensaje va cifrado con AES-256-GCM: "SEC <hex(cifrado + etiqueta de 16 bytes)>".
//    - La etiqueta GCM valida la INTEGRIDAD de cada mensaje (si se altera 1 bit, se rechaza).
//    - El nonce sale de un contador de secuencia: un mensaje repetido, reordenado o borrado
//      tampoco se descifra (protección contra repetición).
//    - Solo quien conoce H puede descifrar: el portero también comprueba que habla con la
//      central verdadera (autenticación mutua).
// ==========================================

const val VERSION_PROTOCOLO = "LUCES-IOT-v2"
private const val BITS_ETIQUETA = 128

// SHA-256 en texto hexadecimal
fun sha256(texto: String): String =
    aHex(MessageDigest.getInstance("SHA-256").digest(texto.toByteArray(Charsets.UTF_8)))

// Valor aleatorio seguro en hexadecimal (para salt, retos y nonces)
fun generarHex(bytes: Int): String {
    val datos = ByteArray(bytes)
    SecureRandom().nextBytes(datos)
    return aHex(datos)
}

fun aHex(datos: ByteArray): String = datos.joinToString("") { "%02x".format(it) }

fun desdeHex(texto: String): ByteArray? {
    if (texto.length % 2 != 0) return null
    return try {
        ByteArray(texto.length / 2) { texto.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    } catch (e: NumberFormatException) {
        null
    }
}

fun esHex(texto: String, largo: Int) = texto.length == largo && texto.all { it in '0'..'9' || it in 'a'..'f' }

fun hmacSha256(clave: ByteArray, datos: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(clave, "HmacSHA256"))
    return mac.doFinal(datos)
}

// Claves de la sesión, una por sentido (así nunca se repite un nonce con la misma clave)
class ClavesSesion(val porteroACentral: ByteArray, val centralAPortero: ByteArray)

fun derivarClavesSesion(hashClave: String, reto: String, noncePortero: String): ClavesSesion {
    val maestra = hmacSha256(
        hashClave.toByteArray(Charsets.UTF_8),
        "$VERSION_PROTOCOLO|$reto|$noncePortero".toByteArray(Charsets.UTF_8)
    )
    return ClavesSesion(
        hmacSha256(maestra, "c2s".toByteArray(Charsets.UTF_8)),
        hmacSha256(maestra, "s2c".toByteArray(Charsets.UTF_8))
    )
}

// Cifra y descifra los mensajes de una sesión con AES-256-GCM
class CanalCifrado(private val claveEnvio: ByteArray, private val claveRecepcion: ByteArray) {
    private var secuenciaEnvio = 0L
    private var secuenciaRecepcion = 0L

    @Synchronized
    fun cifrar(texto: String): String {
        val cifrador = Cipher.getInstance("AES/GCM/NoPadding")
        cifrador.init(Cipher.ENCRYPT_MODE, SecretKeySpec(claveEnvio, "AES"), GCMParameterSpec(BITS_ETIQUETA, nonce(secuenciaEnvio)))
        cifrador.updateAAD(VERSION_PROTOCOLO.toByteArray(Charsets.UTF_8))
        val cifrado = cifrador.doFinal(texto.toByteArray(Charsets.UTF_8))
        secuenciaEnvio++
        return "SEC " + aHex(cifrado)
    }

    // Devuelve null si el mensaje fue alterado, repetido, reordenado o no viene cifrado
    @Synchronized
    fun descifrar(linea: String): String? {
        if (!linea.startsWith("SEC ")) return null
        val datos = desdeHex(linea.substring(4)) ?: return null
        if (datos.size < BITS_ETIQUETA / 8) return null
        return try {
            val cifrador = Cipher.getInstance("AES/GCM/NoPadding")
            cifrador.init(Cipher.DECRYPT_MODE, SecretKeySpec(claveRecepcion, "AES"), GCMParameterSpec(BITS_ETIQUETA, nonce(secuenciaRecepcion)))
            cifrador.updateAAD(VERSION_PROTOCOLO.toByteArray(Charsets.UTF_8))
            val texto = String(cifrador.doFinal(datos), Charsets.UTF_8)
            secuenciaRecepcion++
            texto
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    // Nonce de 12 bytes: 4 en cero + contador de 8 bytes
    private fun nonce(secuencia: Long) = ByteArray(12).also {
        for (i in 0 until 8) it[11 - i] = (secuencia ushr (8 * i)).toByte()
    }

    companion object {
        fun paraPortero(claves: ClavesSesion) = CanalCifrado(claves.porteroACentral, claves.centralAPortero)
        fun paraCentral(claves: ClavesSesion) = CanalCifrado(claves.centralAPortero, claves.porteroACentral)
    }
}

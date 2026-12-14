package com.example.lucescondominioiot

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Datos de acceso guardados de un usuario
data class Credenciales(val salt: String, val hash: String, val rol: String)

// Base de datos SQLite:
// - usuarios con rol (contraseñas con salt + SHA-256)
// - historial de eventos (telemetria), con marca de "ya respaldado en almacenamiento externo"
// - estado_sistema: último estado conocido de las luces (sobrevive a cortes y reinicios)
class BaseDatos(context: Context) : SQLiteOpenHelper(context, "CondominioIoT.db", null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE usuarios (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "username TEXT UNIQUE NOT NULL, " +
                "salt TEXT NOT NULL, " +
                "password_hash TEXT NOT NULL, " +
                "rol TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE telemetria (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "fecha_hora TEXT NOT NULL, " +
                "evento TEXT NOT NULL, " +
                "sincronizado INTEGER NOT NULL DEFAULT 0)"
        )
        crearTablaEstado(db)
        // Usuarios por defecto: admin / 1234 y portero / 1234
        insertarUsuario(db, "admin", "1234", ROL_ADMIN)
        insertarUsuario(db, "portero", "1234", ROL_PORTERO)
    }

    private fun crearTablaEstado(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS estado_sistema (clave TEXT PRIMARY KEY, valor TEXT NOT NULL)")
    }

    // Migración: se conservan los usuarios y el historial al actualizar la app
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            db.execSQL("DROP TABLE IF EXISTS usuarios")
            db.execSQL("DROP TABLE IF EXISTS telemetria")
            db.execSQL("DROP TABLE IF EXISTS estado_sistema")
            onCreate(db)
            return
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE telemetria ADD COLUMN sincronizado INTEGER NOT NULL DEFAULT 0")
            crearTablaEstado(db)
        }
    }

    fun registrarUsuario(usuario: String, clave: String, rol: String): Boolean =
        insertarUsuario(writableDatabase, usuario, clave, rol)

    // Consulta parametrizada (?) para evitar inyección SQL
    fun obtenerCredenciales(usuario: String): Credenciales? {
        readableDatabase.rawQuery(
            "SELECT salt, password_hash, rol FROM usuarios WHERE username = ?",
            arrayOf(usuario)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return Credenciales(cursor.getString(0), cursor.getString(1), cursor.getString(2))
        }
    }

    // Devuelve el rol si la clave es correcta, o null si no lo es
    fun validarUsuario(usuario: String, clave: String): String? {
        val datos = obtenerCredenciales(usuario) ?: return null
        return if (iguales(sha256(datos.salt + clave), datos.hash)) datos.rol else null
    }

    fun listarUsuarios(): List<String> {
        val lista = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT username, rol FROM usuarios ORDER BY rol, username", null).use { cursor ->
            while (cursor.moveToNext()) {
                lista.add("${cursor.getString(0)} (${cursor.getString(1)})")
            }
        }
        return lista
    }

    // Salt aleatorio por usuario + SHA-256: la contraseña nunca se guarda en texto plano (ISO 27400)
    private fun insertarUsuario(db: SQLiteDatabase, usuario: String, clave: String, rol: String): Boolean {
        val salt = generarHex(16)
        val valores = ContentValues().apply {
            put("username", usuario)
            put("salt", salt)
            put("password_hash", sha256(salt + clave))
            put("rol", rol)
        }
        return db.insert("usuarios", null, valores) != -1L
    }

    // Si la base de datos falla (disco lleno, etc.) el evento sale igual por Logcat y la app sigue
    fun guardarEvento(evento: String) {
        println("[LOG] $evento") // También aparece en Logcat
        try {
            val fecha = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date())
            val valores = ContentValues().apply {
                put("fecha_hora", fecha)
                put("evento", evento)
            }
            writableDatabase.insert("telemetria", null, valores)
        } catch (e: SQLException) {
            println("[LOG] No se pudo guardar el evento: ${e.message}")
        }
    }

    fun obtenerHistorial(): List<String> {
        val lista = mutableListOf<String>()
        try {
            readableDatabase.rawQuery(
                "SELECT fecha_hora, evento FROM telemetria ORDER BY id DESC LIMIT 50",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    lista.add("[${cursor.getString(0)}] ${cursor.getString(1)}")
                }
            }
        } catch (e: SQLException) {
            lista.add("No se pudo leer el historial: ${e.message}")
        }
        return lista
    }

    fun limpiarHistorial() {
        writableDatabase.delete("telemetria", null, null)
    }

    // ---------- Estado persistente ----------
    fun guardarValor(clave: String, valor: String) {
        try {
            val valores = ContentValues().apply {
                put("clave", clave)
                put("valor", valor)
            }
            writableDatabase.insertWithOnConflict("estado_sistema", null, valores, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (e: SQLException) {
            println("[LOG] No se pudo guardar $clave: ${e.message}")
        }
    }

    fun leerValor(clave: String): String? = try {
        readableDatabase.rawQuery("SELECT valor FROM estado_sistema WHERE clave = ?", arrayOf(clave)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: SQLException) {
        null
    }

    // ---------- Respaldo en almacenamiento externo ----------
    fun eventosSinRespaldo(): Int = try {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM telemetria WHERE sincronizado = 0", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    } catch (e: SQLException) {
        0
    }

    // Agrega al archivo CSV los eventos que aún no se respaldaron y los marca como respaldados.
    // Solo se marcan DESPUÉS de escribir el archivo: si la escritura falla, se reintentan la próxima vez.
    fun respaldarEn(archivo: File): Int {
        val filas = mutableListOf<Triple<Long, String, String>>()
        readableDatabase.rawQuery(
            "SELECT id, fecha_hora, evento FROM telemetria WHERE sincronizado = 0 ORDER BY id",
            null
        ).use { c ->
            while (c.moveToNext()) filas.add(Triple(c.getLong(0), c.getString(1), c.getString(2)))
        }
        if (filas.isEmpty()) return 0

        val nuevo = !archivo.exists()
        try {
            OutputStreamWriter(FileOutputStream(archivo, true), Charsets.UTF_8).use { w ->
                if (nuevo) w.write("id;fecha_hora;evento\n")
                for ((id, fecha, evento) in filas) {
                    w.write("$id;$fecha;\"${evento.replace("\"", "\"\"")}\"\n")
                }
            }
        } catch (e: IOException) {
            return -1
        }
        val ultimo = filas.last().first
        writableDatabase.execSQL("UPDATE telemetria SET sincronizado = 1 WHERE sincronizado = 0 AND id <= ?", arrayOf<Any>(ultimo))
        return filas.size
    }
}

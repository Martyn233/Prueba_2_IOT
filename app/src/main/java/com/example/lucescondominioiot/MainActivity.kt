package com.example.lucescondominioiot

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// Roles de usuario
const val ROL_ADMIN = "admin"
const val ROL_PORTERO = "portero"

// Permiso de Android 17+ para conectarse con otros equipos de la red Wi-Fi
const val PERMISO_RED_LOCAL = "android.permission.ACCESS_LOCAL_NETWORK"

// Colores de estado
private val VERDE_SUAVE = Color(0xFFE8F5E9)
private val NARANJO_SUAVE = Color(0xFFFFF3E0)
private val AMARILLO_SUAVE = Color(0xFFFFF8E1)
private val AZUL_SUAVE = Color(0xFFE8EAF6)
private val GRIS_SUAVE = Color(0xFFECEFF1)

class MainActivity : ComponentActivity() {

    // El estado vive en ViewModels: sobrevive a giros de pantalla y recomposiciones
    private val central: CentralViewModel by viewModels()
    private val portero: PorteroViewModel by viewModels()

    // Pide el permiso de red local al usuario (obligatorio desde Android 17)
    private val pedirPermisoRedLocal =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(this, PERMISO_RED_LOCAL) != PackageManager.PERMISSION_GRANTED
        ) {
            pedirPermisoRedLocal.launch(PERMISO_RED_LOCAL)
        }

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppLucesCondominio(central, portero)
                }
            }
        }
    }
}

// ==========================================
// COMPOSABLE PRINCIPAL: decide qué pantalla mostrar según la sesión activa
// ==========================================
@Composable
fun AppLucesCondominio(central: CentralViewModel, portero: PorteroViewModel) {
    when {
        central.activa -> PantallaAdmin(central)
        portero.sesionActiva -> PantallaPortero(portero)
        else -> PantallaLogin(central, portero)
    }
}

// ==========================================
// PANTALLA 1: LOGIN
// ==========================================
@Composable
fun PantallaLogin(central: CentralViewModel, portero: PorteroViewModel) {
    val scope = rememberCoroutineScope()

    // Variables de estado: lo que escribe el usuario
    var usuario by remember { mutableStateOf("") }
    var clave by remember { mutableStateOf("") }
    var ip by rememberSaveable { mutableStateOf("") }
    var esCentral by rememberSaveable { mutableStateOf(true) } // true = administrador, false = portero
    var conectando by remember { mutableStateOf(false) }
    var mensaje by remember { mutableStateOf("Elige el rol de este teléfono e ingresa") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = "Alumbrado Condominio IoT", style = MaterialTheme.typography.headlineMedium)
        Text(text = "Acceso seguro por Wi-Fi · canal cifrado", style = MaterialTheme.typography.bodyMedium)

        Spacer(modifier = Modifier.height(20.dp))

        Text(text = "Este teléfono es:", style = MaterialTheme.typography.titleSmall)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { esCentral = true }
        ) {
            RadioButton(selected = esCentral, onClick = { esCentral = true })
            Text("Central (administrador)")
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { esCentral = false }
        ) {
            RadioButton(selected = !esCentral, onClick = { esCentral = false })
            Text("Portero")
        }

        Spacer(modifier = Modifier.height(12.dp))

        TextField(
            value = usuario,
            onValueChange = { usuario = it.take(32) },
            label = { Text("Usuario") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(12.dp))
        TextField(
            value = clave,
            onValueChange = { clave = it.take(64) },
            label = { Text("Contraseña") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )

        // El portero debe indicar la IP del teléfono central
        if (!esCentral) {
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                value = ip,
                onValueChange = { ip = it.trim().take(15) },
                label = { Text("IP de la central (ej: 192.168.1.20)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "La IP aparece en la pantalla del administrador. En el emulador usa 10.0.2.2",
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            enabled = !conectando,
            onClick = {
                val nombre = usuario.trim()
                if (nombre.isEmpty() || clave.isEmpty()) {
                    mensaje = "Escribe usuario y contraseña"
                    return@Button
                }
                if (esCentral) {
                    // El administrador se valida en la base de datos de este teléfono
                    when (central.baseDatos.validarUsuario(nombre, clave)) {
                        null -> {
                            central.registrar("Acceso denegado a '$nombre' en la central")
                            mensaje = "Usuario o contraseña incorrectos"
                        }
                        ROL_ADMIN -> central.iniciar(nombre)
                        else -> mensaje = "Este usuario no es administrador"
                    }
                } else {
                    // El portero se valida en la central, a través de la red Wi-Fi
                    conectando = true
                    mensaje = "Conectando con la central..."
                    scope.launch {
                        val error = portero.iniciarSesion(ip.trim(), nombre, clave)
                        conectando = false
                        if (error != null) mensaje = error
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (conectando) "Conectando..." else "Iniciar sesión")
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text(text = mensaje)
    }
}

// ==========================================
// PANTALLA 2: ADMINISTRADOR (teléfono central)
// ==========================================
@Composable
fun PantallaAdmin(vm: CentralViewModel) {
    // Variables de estado del formulario de usuarios (solo de la pantalla)
    var nuevoUsuario by remember { mutableStateOf("") }
    var nuevaClave by remember { mutableStateOf("") }
    var nuevoRol by remember { mutableStateOf(ROL_PORTERO) }
    var mensajeUsuarios by remember { mutableStateOf("") }

    val conectado = vm.estadoNodo == EstadoConexionNodo.CONECTADO
    val simulacion = vm.estadoNodo == EstadoConexionNodo.SIMULACION
    val sinConfirmar = !conectado && !simulacion   // hay nodo configurado, pero está caído

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Cabecera
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Administrador: ${vm.operador}", style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = { vm.cerrarSesion() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) {
                    Text("Salir")
                }
            }
        }

        // 2. Central Wi-Fi y seguridad del transporte
        item {
            TarjetaInfo(
                titulo = "Central Wi-Fi · ${vm.estadoServidor}",
                contenido = "IP para los porteros: ${vm.ipPropia} (puerto $PUERTO_CENTRAL)\n" +
                    "Porteros conectados: " + (if (vm.porteros.isEmpty()) "ninguno" else vm.porteros.joinToString(", ")) +
                    "\n🔒 Canal con porteros cifrado (AES-256-GCM) con integridad por mensaje"
            )
        }

        // 3. Nodo IoT real: ESP32 (Wi-Fi) + Arduino UNO (LDR y relés)
        item {
            TarjetaInfo(
                titulo = "Nodo ESP32 + Arduino · " + when (vm.estadoNodo) {
                    EstadoConexionNodo.CONECTADO -> "CONECTADO"
                    EstadoConexionNodo.CONECTANDO -> "CONECTANDO"
                    EstadoConexionNodo.RECONECTANDO -> "SIN CONEXIÓN"
                    EstadoConexionNodo.SIMULACION -> "SIMULACIÓN"
                },
                contenido = vm.detalleNodo,
                colorFondo = when (vm.estadoNodo) {
                    EstadoConexionNodo.CONECTADO -> VERDE_SUAVE
                    EstadoConexionNodo.SIMULACION -> AZUL_SUAVE
                    else -> NARANJO_SUAVE
                }
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextField(
                    value = vm.ipNodo,
                    onValueChange = { vm.ipNodo = it.trim().take(15) },
                    label = { Text("IP del ESP32") },
                    singleLine = true,
                    enabled = !vm.nodoActivo,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f)
                )
                if (vm.nodoActivo) {
                    OutlinedButton(onClick = { vm.desconectarNodo() }) { Text("Desconectar") }
                } else {
                    Button(onClick = { vm.conectarNodo() }) { Text("Conectar") }
                }
            }
        }

        // 4. Resumen de las luces
        item {
            val encendidas = vm.luces.count { it.encendida }
            TarjetaInfo(
                titulo = "Luces del condominio" + when {
                    conectado -> " (Arduino real)"
                    simulacion -> " (SIMULACIÓN)"
                    else -> " (último estado conocido)"
                },
                contenido = "$encendidas de $N_LUCES encendidas · ${vm.luces.count { it.auto }} en automático" + when {
                    sinConfirmar -> "\nSin confirmar desde ${vm.ultimaActualizacion?.let { hora(it) } ?: "-"}: las órdenes quedan en cola"
                    simulacion -> "\nSin conexión con el ESP32: los botones NO controlan el Arduino"
                    else -> vm.ultimaActualizacion?.let { "\nActualizado: ${hora(it)}" } ?: ""
                },
                colorFondo = if (sinConfirmar) GRIS_SUAVE else if (encendidas > 0) AMARILLO_SUAVE else AZUL_SUAVE
            )
        }

        // 5. Órdenes en cola (nodo caído)
        if (vm.ordenesEnCola.isNotEmpty()) item {
            TarjetaInfo(
                titulo = "Órdenes en cola (${vm.ordenesEnCola.size})",
                contenido = vm.ordenesEnCola.joinToString("\n") + "\nSe enviarán al reconectar. Vencen a los 2 min.",
                colorFondo = NARANJO_SUAVE
            )
        }

        // 6. Sensor LDR: valor real si hay nodo, interruptor de simulación si no
        if (conectado) item {
            TarjetaInfo(
                titulo = "Sensor LDR (Arduino)",
                contenido = vm.valorLdr?.let { "Lectura: $it / 1023" } ?: "Esperando lectura..."
            )
        } else if (simulacion) item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Simular LDR tapado (está oscuro)")
                Switch(checked = vm.oscuroSimulado, onCheckedChange = { vm.simularOscuridad(it) })
            }
        }

        // 7. Control de cada luz: Encender / Apagar / Automático
        items(N_LUCES) { i ->
            TarjetaLuz(
                numero = i + 1,
                nombre = NOMBRES_LUCES[i],
                estado = vm.luces[i],
                habilitado = true,
                sinConfirmar = sinConfirmar,
                onComando = { orden -> vm.aplicarComando("L${i + 1}$orden", "Admin") }
            )
        }

        // 8. Control de todas las luces a la vez
        item {
            ControlTodas(habilitado = true, onComando = { orden -> vm.aplicarComando(orden.toString(), "Admin") })
            if (vm.mensajeOrden.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = vm.mensajeOrden, style = MaterialTheme.typography.bodyMedium)
            }
        }

        // 9. Gestión de usuarios (solo el administrador puede crear usuarios)
        item {
            Text(text = "Usuarios", style = MaterialTheme.typography.titleMedium)
            Text(text = vm.usuarios.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
        }
        item {
            TextField(
                value = nuevoUsuario,
                onValueChange = { nuevoUsuario = it.take(32) },
                label = { Text("Nuevo usuario") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            TextField(
                value = nuevaClave,
                onValueChange = { nuevaClave = it.take(64) },
                label = { Text("Contraseña (mín. 8 caracteres)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = nuevoRol == ROL_PORTERO, onClick = { nuevoRol = ROL_PORTERO })
                Text("Portero", modifier = Modifier.clickable { nuevoRol = ROL_PORTERO })
                Spacer(modifier = Modifier.width(16.dp))
                RadioButton(selected = nuevoRol == ROL_ADMIN, onClick = { nuevoRol = ROL_ADMIN })
                Text("Administrador", modifier = Modifier.clickable { nuevoRol = ROL_ADMIN })
            }
        }
        item {
            OutlinedButton(
                onClick = {
                    val nombre = nuevoUsuario.trim()
                    mensajeUsuarios = when {
                        !Regex("[A-Za-z0-9_.-]{3,32}").matches(nombre) ->
                            "Usuario: 3 a 32 caracteres (letras, números, punto, guion)"
                        nuevaClave.length < 8 -> "La contraseña debe tener al menos 8 caracteres"
                        vm.crearUsuario(nombre, nuevaClave, nuevoRol) -> {
                            nuevoUsuario = ""
                            nuevaClave = ""
                            "Usuario \"$nombre\" creado como $nuevoRol"
                        }
                        else -> "Ese usuario ya existe"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Crear usuario")
            }
            if (mensajeUsuarios.isNotEmpty()) Text(text = mensajeUsuarios)
        }

        // 10. Historial guardado en SQLite + respaldo en almacenamiento externo
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Historial (SQLite)", style = MaterialTheme.typography.titleMedium)
                Row {
                    TextButton(onClick = { vm.sincronizarRespaldo("manual") }) { Text("Respaldar") }
                    TextButton(onClick = { vm.limpiarHistorial() }) { Text("Limpiar") }
                }
            }
            if (vm.estadoRespaldo.isNotEmpty()) Text(text = vm.estadoRespaldo, style = MaterialTheme.typography.bodySmall)
        }
        items(vm.historial) { evento ->
            Text(text = evento, style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
        }
    }
}

// ==========================================
// PANTALLA 3: PORTERO (segundo teléfono)
// Solo puede ver el estado, prender o apagar las luces y dejarlas en automático.
// ==========================================
@Composable
fun PantallaPortero(vm: PorteroViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Cabecera
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "Portero: ${vm.operador}", style = MaterialTheme.typography.titleMedium)
            Button(
                onClick = { vm.salir() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
            ) {
                Text("Salir")
            }
        }

        // 2. Estado de la conexión
        TarjetaInfo(
            titulo = if (vm.conectado) "Conectado a la central ${vm.ipCentral}" else "Sin conexión con la central",
            contenido = if (vm.conectado) {
                "🔒 Canal cifrado AES-256-GCM · integridad verificada en cada mensaje" + when (vm.estadoNodo) {
                    EstadoConexionNodo.CONECTADO -> "\nNodo de luces: en línea"
                    EstadoConexionNodo.SIMULACION -> "\nNodo de luces: modo simulación"
                    null -> ""
                    else -> "\nNodo de luces: desconectado (las órdenes quedan en cola en la central)"
                }
            } else {
                vm.estadoConexion.ifEmpty { "Reconectando..." } +
                    "\nSe muestra el último estado conocido" + (vm.ultimaActualizacion?.let { " (${hora(it)})" } ?: "")
            },
            colorFondo = if (vm.conectado) VERDE_SUAVE else NARANJO_SUAVE
        )

        // 3. Cada luz con su estado y sus tres controles (prender, apagar, automático)
        for (i in 0 until N_LUCES) {
            TarjetaLuz(
                numero = i + 1,
                nombre = NOMBRES_LUCES[i],
                estado = vm.luces[i],
                habilitado = vm.conectado,
                sinConfirmar = !vm.conectado,
                onComando = { orden -> vm.enviarComando("L${i + 1}$orden") }
            )
        }

        // 4. Todas las luces a la vez
        ControlTodas(habilitado = vm.conectado, onComando = { orden -> vm.enviarComando(orden.toString()) })

        // 5. Mensaje de resultado
        if (vm.mensaje.isNotEmpty()) Text(text = vm.mensaje)
    }
}

// Tarjeta reutilizable
@Composable
fun TarjetaInfo(titulo: String, contenido: String, colorFondo: Color = AZUL_SUAVE) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = colorFondo)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = titulo, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = contenido, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

// Tarjeta de una luz: muestra su estado y tiene los botones Encender / Apagar / Auto.
// El botón del modo activo se ve relleno; los otros, solo con borde.
// sinConfirmar = el dato es el último conocido (no hay conexión): se muestra en gris.
@Composable
fun TarjetaLuz(
    numero: Int,
    nombre: String,
    estado: EstadoLuz?,
    habilitado: Boolean,
    sinConfirmar: Boolean = false,
    onComando: (Char) -> Unit
) {
    val encendida = estado?.encendida == true
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                sinConfirmar -> GRIS_SUAVE
                encendida -> AMARILLO_SUAVE
                else -> AZUL_SUAVE
            }
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Luz $numero · $nombre", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (estado == null) "—" else if (encendida) "ENCENDIDA" else "APAGADA",
                    color = if (sinConfirmar) Color(0xFF78909C) else if (encendida) Color(0xFFE65100) else Color(0xFF455A64),
                    style = MaterialTheme.typography.labelLarge
                )
            }
            Text(
                text = when {
                    estado == null -> "Esperando datos..."
                    estado.auto -> "Modo: AUTOMÁTICO (sensor LDR)"
                    else -> "Modo: MANUAL"
                } + if (sinConfirmar && estado != null) " · sin confirmar" else "",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BotonModo("Encender", activo = estado != null && !estado.auto && estado.encendida, habilitado) { onComando('1') }
                BotonModo("Apagar", activo = estado != null && !estado.auto && !estado.encendida, habilitado) { onComando('0') }
                BotonModo("Auto", activo = estado?.auto == true, habilitado) { onComando('A') }
            }
        }
    }
}

// Botón de modo: relleno si es el modo activo, con borde si no
@Composable
fun RowScope.BotonModo(texto: String, activo: Boolean, habilitado: Boolean, onClick: () -> Unit) {
    val relleno = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    if (activo) {
        Button(onClick = onClick, enabled = habilitado, contentPadding = relleno, modifier = Modifier.weight(1f)) {
            Text(texto)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = habilitado, contentPadding = relleno, modifier = Modifier.weight(1f)) {
            Text(texto)
        }
    }
}

// Botones para mandar la misma orden a todas las luces
@Composable
fun ControlTodas(habilitado: Boolean, onComando: (Char) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = "Todas las luces", style = MaterialTheme.typography.titleSmall)
        Spacer(modifier = Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BotonModo("Encender", activo = false, habilitado) { onComando('1') }
            BotonModo("Apagar", activo = false, habilitado) { onComando('0') }
            BotonModo("Auto", activo = false, habilitado) { onComando('A') }
        }
    }
}

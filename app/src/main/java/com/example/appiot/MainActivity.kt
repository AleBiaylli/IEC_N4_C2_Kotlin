package com.example.appiot

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

class MainActivity : AppCompatActivity() {

    companion object {
        private const val DISCOVERY_PORT = 4210
        private const val ESP32_AP_IP = "192.168.4.1"
        private const val MAX_INTENTOS_LOGIN = 3
        private const val REQ_BT_PERMISSIONS = 1001
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        // Temporizadores de inactividad (10 min -> 30 min automático)
        private const val INACTIVIDAD_APP_MS = 10L * 60L * 1000L
        private const val CHEQUEO_INACTIVIDAD_MS = 15000L

        // Umbrales sincronizados con Config.h
        private const val UMBRAL_TEMP_NORMAL = 24  // <= 24 °C Verde
        private const val UMBRAL_TEMP_CRITICA = 27 // > 27 °C Alerta y disparo automático ventilador
        private const val UMBRAL_SUELO_SECO = 15   // <= 15 % Alerta y disparo automático riego

        // Rangos válidos de sensores para filtrar tramas corruptas
        private const val TEMP_MIN_VALIDA = 0
        private const val TEMP_MAX_VALIDA = 60
        private const val PCT_MIN_VALIDO = 0
        private const val PCT_MAX_VALIDO = 100
    }

    private lateinit var dbHelper: IoTDatabaseHelper

    // Vistas Login
    private lateinit var layoutLogin: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var etUsuario: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnLogin: Button
    private lateinit var btnSolicitarRecuperacion: Button
    private var intentosFallidos = 0

    // Vistas Dashboard
    private lateinit var tvEstadoConexion: TextView
    private lateinit var tvRolUsuario: TextView
    private lateinit var tvMapaCalor: TextView
    private lateinit var tvTemperatura: TextView
    private lateinit var tvHumedadAire: TextView
    private lateinit var tvHumedadSuelo: TextView
    private lateinit var tvAlertaTemperatura: TextView
    private lateinit var tvAlertaSuelo: TextView
    private lateinit var cardAlertaTemp: LinearLayout
    private lateinit var cardAlertaSuelo: LinearLayout
    private lateinit var cardActuadores: LinearLayout
    private lateinit var btnToggleVentilador: Button
    private lateinit var btnToggleBomba: Button
    private lateinit var btnSolicitudesAdmin: Button
    private lateinit var btnBuscarWifi: Button
    private lateinit var btnVerRegistros: Button
    private lateinit var btnCerrarSesion: Button

    // Hoja flotante desplegable hacia arriba sobre el panel
    private lateinit var overlayRegistros: FrameLayout
    private lateinit var layoutDesplegableRegistros: LinearLayout
    private lateinit var btnExportarReporte: Button
    private lateinit var btnCerrarRegistros: Button
    private lateinit var tvResumenRegistros: TextView
    private lateinit var tvListaRegistros: TextView
    private var registrosDesplegados = false

    // Estado de Sesión, Rol, Wi-Fi ESP32 y Bluetooth HC-05/HC-06
    @Volatile
    private var sesionActiva = false
    private var rolActivo = ""

    @Volatile
    private var monitorActivo = false

    @Volatile
    private var isWifiConnected = false
    private var esp32Endpoint = "http://$ESP32_AP_IP"

    @Volatile
    private var isBtConnected = false
    private var btSocket: BluetoothSocket? = null
    private var btOutputStream: OutputStream? = null

    // Cola persistente de comandos para envío tras reconexión
    private val colaComandos = ConcurrentLinkedQueue<String>()

    private var ventiladorEncendido = false
    private var bombaAbierta = false
    private var ultimoComandoMs = 0L
    private var ultimaActividadMs = 0L
    private var avisoInactividadEnviado = false

    private var alertaTempNotificada = false
    private var alertaSueloNotificada = false

    private val handler = Handler(Looper.getMainLooper())
    private val inactividadRunnable = object : Runnable {
        override fun run() {
            if (sesionActiva) {
                val sinAccion = System.currentTimeMillis() - ultimaActividadMs
                if (sinAccion >= INACTIVIDAD_APP_MS && !avisoInactividadEnviado) {
                    avisoInactividadEnviado = true
                    encolarYEnviarComando("IDLE_AUTO:30")
                    Toast.makeText(
                        this@MainActivity,
                        "10 min sin actividad: modo automático activo por 30 min",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            handler.postDelayed(this, CHEQUEO_INACTIVIDAD_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = IoTDatabaseHelper(this)
        ultimaActividadMs = System.currentTimeMillis()

        layoutLogin = findViewById(R.id.layoutLogin)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        etUsuario = findViewById(R.id.etUsuario)
        etPassword = findViewById(R.id.etPassword)
        btnLogin = findViewById(R.id.btnLogin)
        btnSolicitarRecuperacion = findViewById(R.id.btnSolicitarRecuperacion)

        tvEstadoConexion = findViewById(R.id.tvEstadoConexion)
        tvRolUsuario = findViewById(R.id.tvRolUsuario)
        tvMapaCalor = findViewById(R.id.tvMapaCalor)
        tvTemperatura = findViewById(R.id.tvTemperatura)
        tvHumedadAire = findViewById(R.id.tvHumedadAire)
        tvHumedadSuelo = findViewById(R.id.tvHumedadSuelo)
        cardAlertaTemp = findViewById(R.id.cardAlertaTemp)
        cardAlertaSuelo = findViewById(R.id.cardAlertaSuelo)
        cardActuadores = findViewById(R.id.cardActuadores)
        tvAlertaTemperatura = findViewById(R.id.tvAlertaTemperatura)
        tvAlertaSuelo = findViewById(R.id.tvAlertaSuelo)

        btnToggleVentilador = findViewById(R.id.btnToggleVentilador)
        btnToggleBomba = findViewById(R.id.btnToggleBomba)
        btnSolicitudesAdmin = findViewById(R.id.btnSolicitudesAdmin)
        btnBuscarWifi = findViewById(R.id.btnBuscarWifi)
        btnVerRegistros = findViewById(R.id.btnVerRegistros)
        btnCerrarSesion = findViewById(R.id.btnCerrarSesion)

        overlayRegistros = findViewById(R.id.overlayRegistros)
        layoutDesplegableRegistros = findViewById(R.id.layoutDesplegableRegistros)
        btnExportarReporte = findViewById(R.id.btnExportarReporte)
        btnCerrarRegistros = findViewById(R.id.btnCerrarRegistros)
        tvResumenRegistros = findViewById(R.id.tvResumenRegistros)
        tvListaRegistros = findViewById(R.id.tvListaRegistros)

        solicitarPermisosBluetooth()

        btnLogin.setOnClickListener {
            registrarActividadUsuario()
            intentarLogin()
        }
        btnSolicitarRecuperacion.setOnClickListener {
            registrarActividadUsuario()
            val usuario = etUsuario.text.toString().trim()
            if (usuario.isEmpty()) {
                Toast.makeText(this, "Ingresa tu usuario", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Thread {
                val creada = dbHelper.crearSolicitudRecuperacion(usuario)
                runOnUiThread {
                    if (creada) {
                        Toast.makeText(this, "Solicitud enviada al administrador", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "Ya tienes una solicitud pendiente", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        btnSolicitudesAdmin.setOnClickListener {
            registrarActividadUsuario()
            mostrarSolicitudesPendientesAdmin()
        }
        btnBuscarWifi.setOnClickListener {
            registrarActividadUsuario()
            buscarYConectarEsp32()
        }
        btnVerRegistros.setOnClickListener {
            registrarActividadUsuario()
            abrirHojaRegistros()
        }
        btnExportarReporte.setOnClickListener {
            registrarActividadUsuario()
            exportarYCompartirReporte()
        }
        btnCerrarRegistros.setOnClickListener {
            registrarActividadUsuario()
            cerrarHojaRegistros()
        }
        overlayRegistros.setOnClickListener {
            registrarActividadUsuario()
            cerrarHojaRegistros()
        }
        btnCerrarSesion.setOnClickListener { cerrarSesionSegura() }

        btnToggleVentilador.setOnClickListener {
            registrarActividadUsuario()
            if (rolActivo != "ADMIN") return@setOnClickListener
            val nuevoEstado = !ventiladorEncendido
            ultimoComandoMs = System.currentTimeMillis()
            ventiladorEncendido = nuevoEstado
            actualizarBotonesActuadores()
            encolarYEnviarComando(if (nuevoEstado) "FAN:1" else "FAN:0")
        }

        btnToggleBomba.setOnClickListener {
            registrarActividadUsuario()
            if (rolActivo != "ADMIN") return@setOnClickListener
            val nuevoEstado = !bombaAbierta
            ultimoComandoMs = System.currentTimeMillis()
            bombaAbierta = nuevoEstado
            actualizarBotonesActuadores()
            encolarYEnviarComando(if (nuevoEstado) "WATER:1" else "WATER:0")
        }

        actualizarBotonesActuadores()
        handler.postDelayed(inactividadRunnable, CHEQUEO_INACTIVIDAD_MS)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            registrarActividadUsuario()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun registrarActividadUsuario() {
        ultimaActividadMs = System.currentTimeMillis()
        avisoInactividadEnviado = false
    }

    private fun esLecturaValida(temp: Int, hum: Int, suelo: Int): Boolean {
        return temp in TEMP_MIN_VALIDA..TEMP_MAX_VALIDA &&
                hum in PCT_MIN_VALIDO..PCT_MAX_VALIDO &&
                suelo in PCT_MIN_VALIDO..PCT_MAX_VALIDO
    }

    private fun abrirHojaRegistros() {
        registrosDesplegados = true
        overlayRegistros.visibility = View.VISIBLE
        layoutDesplegableRegistros.post {
            layoutDesplegableRegistros.translationY = layoutDesplegableRegistros.height.toFloat()
            layoutDesplegableRegistros.animate()
                .translationY(0f)
                .setDuration(240L)
                .start()
        }
        cargarDatosEnApartadoDesplegable()
    }

    private fun cerrarHojaRegistros() {
        if (!registrosDesplegados) return
        registrosDesplegados = false
        layoutDesplegableRegistros.animate()
            .translationY(layoutDesplegableRegistros.height.toFloat())
            .setDuration(200L)
            .withEndAction {
                overlayRegistros.visibility = View.GONE
            }
            .start()
    }

    private fun cargarDatosEnApartadoDesplegable() {
        Thread {
            val resumen = dbHelper.generarResumenReporte(200)
            val ultimos = dbHelper.obtenerUltimosRegistros(25)

            val listado = buildString {
                if (ultimos.isEmpty()) {
                    append("Aún no hay lecturas guardadas en SQLite.")
                } else {
                    for (r in ultimos) {
                        val v = if (r.fan == 1) "ON" else "OFF"
                        val b = if (r.water == 1) "ON" else "OFF"
                        val sync = if (r.sincronizado) "OK" else "PEND"
                        appendLine("#${r.id} [${r.fecha}] ($sync)")
                        appendLine("   T:${r.temp}°C | H:${r.hum}% | S:${r.suelo}% | V:$v | R:$b")
                    }
                }
            }

            runOnUiThread {
                tvResumenRegistros.text = resumen.trim()
                tvListaRegistros.text = listado.trim()
            }
        }.start()
    }

    private fun solicitarPermisosBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val faltantes = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            ).filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (faltantes.isNotEmpty()) {
                ActivityCompat.requestPermissions(this, faltantes.toTypedArray(), REQ_BT_PERMISSIONS)
            }
        }
    }

    private fun vincularRedWifi() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                cm.bindProcessToNetwork(network)
                return
            }
        }
    }

    private fun liberarRedWifi() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        cm.bindProcessToNetwork(null)
    }

    private fun cerrarBluetooth() {
        isBtConnected = false
        try {
            btOutputStream?.close()
            btSocket?.close()
        } catch (_: Exception) {
        }
        btOutputStream = null
        btSocket = null
    }

    private fun intentarLogin() {
        val usuario = etUsuario.text.toString().trim()
        val password = etPassword.text.toString()

        if (usuario.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "Completa usuario y contraseña", Toast.LENGTH_SHORT).show()
            return
        }

        btnLogin.isEnabled = false
        btnLogin.text = "VERIFICANDO..."

        Thread {
            if (dbHelper.estaBloqueado(usuario)) {
                runOnUiThread {
                    btnLogin.isEnabled = true
                    btnLogin.text = "INICIAR SESIÓN"
                    btnSolicitarRecuperacion.visibility = View.VISIBLE
                    Toast.makeText(
                        this,
                        "Cuenta bloqueada permanentemente. Solicita recuperación al admin.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@Thread
            }

            val rolVerificado = dbHelper.validarCredenciales(usuario, password)

            runOnUiThread {
                if (rolVerificado != null) {
                    intentosFallidos = 0
                    etPassword.setText("")
                    btnSolicitarRecuperacion.visibility = View.GONE
                    sesionActiva = true
                    rolActivo = rolVerificado
                    btnLogin.isEnabled = true
                    btnLogin.text = "INICIAR SESIÓN"

                    configurarPermisosPorRol(usuario, rolVerificado)
                    actualizarContadorSolicitudesAdmin()

                    layoutLogin.visibility = View.GONE
                    layoutDashboard.visibility = View.VISIBLE

                    buscarYConectarEsp32()
                } else {
                    intentosFallidos++
                    etPassword.setText("")
                    btnLogin.isEnabled = true
                    btnLogin.text = "INICIAR SESIÓN"

                    if (intentosFallidos >= MAX_INTENTOS_LOGIN) {
                        Thread { dbHelper.bloquearUsuario(usuario) }.start()
                        btnSolicitarRecuperacion.visibility = View.VISIBLE
                        Toast.makeText(
                            this,
                            "Límite de intentos superado.\nCuenta bloqueada permanentemente.",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        val restantes = MAX_INTENTOS_LOGIN - intentosFallidos
                        Toast.makeText(
                            this,
                            "Credenciales incorrectas ($restantes intentos restantes)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun actualizarContadorSolicitudesAdmin() {
        if (rolActivo != "ADMIN") return
        Thread {
            val cantidad = dbHelper.obtenerSolicitudesPendientes().size
            runOnUiThread {
                btnSolicitudesAdmin.text = "SOLICITUDES DE ACCESO ($cantidad)"
            }
        }.start()
    }

    private fun mostrarSolicitudesPendientesAdmin() {
        Thread {
            val pendientes = dbHelper.obtenerSolicitudesPendientes()
            runOnUiThread {
                if (pendientes.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Solicitudes de Acceso")
                        .setMessage("No hay solicitudes pendientes.")
                        .setPositiveButton("Cerrar", null)
                        .show()
                    return@runOnUiThread
                }

                val nombres = pendientes.map { "${it.usuario} (${it.fecha})" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Solicitudes Pendientes")
                    .setItems(nombres) { _, index ->
                        gestionarSolicitudAdmin(pendientes[index])
                    }
                    .setNegativeButton("Cerrar", null)
                    .show()
            }
        }.start()
    }

    private fun gestionarSolicitudAdmin(sol: IoTDatabaseHelper.SolicitudAcceso) {
        val inputClave = EditText(this).apply {
            hint = "Nueva clave temporal (mín. 6 caracteres)"
        }

        AlertDialog.Builder(this)
            .setTitle("Recuperación: ${sol.usuario}")
            .setMessage("Fecha: ${sol.fecha}\nIngresa una clave temporal para aprobar y desbloquear la cuenta, o rechaza la solicitud.")
            .setView(inputClave)
            .setPositiveButton("Aprobar y Desbloquear") { _, _ ->
                val nuevaClave = inputClave.text.toString().trim()
                if (nuevaClave.length < 6) {
                    Toast.makeText(this, "La clave debe tener al menos 6 caracteres", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Thread {
                    val ok = dbHelper.aprobarSolicitudYDesbloquear(sol.id, sol.usuario, nuevaClave)
                    runOnUiThread {
                        if (ok) {
                            Toast.makeText(this, "Usuario ${sol.usuario} desbloqueado", Toast.LENGTH_SHORT).show()
                            actualizarContadorSolicitudesAdmin()
                        }
                    }
                }.start()
            }
            .setNegativeButton("Rechazar") { _, _ ->
                Thread {
                    dbHelper.rechazarSolicitud(sol.id)
                    runOnUiThread {
                        Toast.makeText(this, "Solicitud rechazada (podrá reenviarla)", Toast.LENGTH_SHORT).show()
                        actualizarContadorSolicitudesAdmin()
                    }
                }.start()
            }
            .setNeutralButton("Cancelar", null)
            .show()
    }

    private fun configurarPermisosPorRol(usuario: String, rol: String) {
        if (rol == "ADMIN") {
            tvRolUsuario.text = "Sesión: $usuario • Rol: ADMINISTRADOR"
            cardActuadores.visibility = View.VISIBLE
        } else {
            tvRolUsuario.text = "Sesión: $usuario • Rol: USUARIO (Solo Monitoreo)"
            cardActuadores.visibility = View.GONE
        }
    }

    private fun cerrarSesionSegura() {
        sesionActiva = false
        monitorActivo = false
        rolActivo = ""
        isWifiConnected = false
        ventiladorEncendido = false
        bombaAbierta = false
        alertaTempNotificada = false
        alertaSueloNotificada = false
        registrosDesplegados = false
        colaComandos.clear()
        liberarRedWifi()
        cerrarBluetooth()

        overlayRegistros.visibility = View.GONE
        cardAlertaTemp.visibility = View.GONE
        cardAlertaSuelo.visibility = View.GONE
        tvTemperatura.text = "Temp: -- °C"
        tvHumedadAire.text = "Hum: -- %"
        tvHumedadSuelo.text = "Suelo: -- %"
        tvMapaCalor.text = "Mapa de Calor: -- (Esperando datos)"
        tvMapaCalor.setTextColor(Color.parseColor("#475569"))
        actualizarBotonesActuadores()

        layoutDashboard.visibility = View.GONE
        layoutLogin.visibility = View.VISIBLE
        Toast.makeText(this, "Sesión cerrada de forma segura", Toast.LENGTH_SHORT).show()
    }

    private fun buscarYConectarEsp32() {
        if (!sesionActiva) return

        tvEstadoConexion.text = "Estado: Buscando sistema ESP32 / Bluetooth..."
        tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
        btnBuscarWifi.text = "BUSCANDO MÓDULO..."

        if (monitorActivo) return
        monitorActivo = true

        Thread {
            while (sesionActiva && monitorActivo) {
                isWifiConnected = false
                cerrarBluetooth()

                // 1. Intentar enlace Wi-Fi con el ESP32
                vincularRedWifi()
                val hostEncontrado = descubrirHostEsp32()
                if (!sesionActiva || !monitorActivo) break

                if (hostEncontrado != null) {
                    esp32Endpoint = "http://$hostEncontrado"
                    isWifiConnected = true

                    runOnUiThread {
                        tvEstadoConexion.text = "Estado: Conectado por Wi-Fi ($hostEncontrado)"
                        tvEstadoConexion.setTextColor(Color.parseColor("#16A34A"))
                        btnBuscarWifi.text = "SISTEMA CONECTADO (WI-FI)"
                    }

                    vaciarColaComandos()
                    iniciarMonitoreoContinuo()
                    isWifiConnected = false
                    continue
                }

                // 2. Respaldo automático por Bluetooth SPP (HC-05 / HC-06 vinculado)
                liberarRedWifi()
                val nombreBt = conectarBluetoothHc()
                if (!sesionActiva || !monitorActivo) break

                if (nombreBt != null) {
                    runOnUiThread {
                        tvEstadoConexion.text = "Estado: Conectado por Bluetooth ($nombreBt)"
                        tvEstadoConexion.setTextColor(Color.parseColor("#2563EB"))
                        btnBuscarWifi.text = "SISTEMA CONECTADO (BLUETOOTH)"
                    }
                    vaciarColaComandos()
                    iniciarMonitoreoBluetooth()
                    cerrarBluetooth()
                } else {
                    runOnUiThread {
                        val pendientes = colaComandos.size
                        val extra = if (pendientes > 0) " • $pendientes orden(es) en cola" else ""
                        tvEstadoConexion.text = "Estado: Módulo desconectado (reintentando...)$extra"
                        tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                        btnBuscarWifi.text = "BUSCANDO MÓDULO..."
                    }
                    try {
                        Thread.sleep(2000)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
            monitorActivo = false
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun conectarBluetoothHc(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter ?: return null
        if (!adapter.isEnabled) return null

        val vinculados: Set<BluetoothDevice> = adapter.bondedDevices ?: return null
        val modulo = vinculados.firstOrNull { dev ->
            val n = (dev.name ?: "").uppercase()
            n.contains("HC-05") || n.contains("HC-06") || n.contains("ESP32") || n.contains("BT")
        } ?: vinculados.firstOrNull() ?: return null

        return try {
            val socket = modulo.createRfcommSocketToServiceRecord(SPP_UUID)
            adapter.cancelDiscovery()
            socket.connect()
            btSocket = socket
            btOutputStream = socket.outputStream
            isBtConnected = true
            modulo.name ?: modulo.address
        } catch (_: Exception) {
            cerrarBluetooth()
            null
        }
    }

    private fun iniciarMonitoreoBluetooth() {
        val socket = btSocket ?: return
        try {
            val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))
            while (sesionActiva && monitorActivo && isBtConnected) {
                vaciarColaComandos()
                val linea = reader.readLine() ?: break
                procesarTramaBluetooth(linea.trim())
            }
        } catch (_: Exception) {
        } finally {
            if (sesionActiva && monitorActivo) {
                runOnUiThread {
                    tvEstadoConexion.text = "Estado: Bluetooth desconectado (reintentando...)"
                    tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                    btnBuscarWifi.text = "BUSCANDO MÓDULO..."
                }
            }
        }
    }

    private fun procesarTramaBluetooth(line: String) {
        if (!line.startsWith("T:") || !line.contains(",H:")) return
        try {
            val partes = line.split(",")
            var temp = -1
            var hum = -1
            var suelo = -1
            var fan = 0
            var water = 0

            for (p in partes) {
                when {
                    p.startsWith("T:") -> temp = p.substring(2).trim().toIntOrNull() ?: -1
                    p.startsWith("H:") -> hum = p.substring(2).trim().toIntOrNull() ?: -1
                    p.startsWith("S:") -> suelo = p.substring(2).trim().toIntOrNull() ?: -1
                    p.startsWith("F:") -> fan = if (p.substring(2).trim() == "1") 1 else 0
                    p.startsWith("W:") -> water = if (p.substring(2).trim() == "1") 1 else 0
                }
            }

            if (!esLecturaValida(temp, hum, suelo)) return

            dbHelper.guardarLectura(temp, hum, suelo, fan, water, sincronizado = false)
            if (registrosDesplegados) {
                cargarDatosEnApartadoDesplegable()
            }

            runOnUiThread {
                if (System.currentTimeMillis() - ultimoComandoMs > 1800) {
                    ventiladorEncendido = (fan == 1)
                    bombaAbierta = (water == 1)
                }
                actualizarInterfazYAlertas(temp, hum, suelo)
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun descubrirHostEsp32(): String? {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 1500
            }

            val sendData = "DISCOVER_ESP32".toByteArray(StandardCharsets.UTF_8)

            socket.send(DatagramPacket(sendData, sendData.size, InetAddress.getByName(ESP32_AP_IP), DISCOVERY_PORT))
            socket.send(DatagramPacket(sendData, sendData.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT))

            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val dhcp = wifi?.dhcpInfo
            if (dhcp != null) {
                val broadcast = (dhcp.ipAddress and dhcp.netmask) or dhcp.netmask.inv()
                val quads = ByteArray(4) { k -> ((broadcast shr (k * 8)) and 0xFF).toByte() }
                socket.send(DatagramPacket(sendData, sendData.size, InetAddress.getByAddress(quads), DISCOVERY_PORT))
            }

            val recvBuf = ByteArray(64)
            val receivePacket = DatagramPacket(recvBuf, recvBuf.size)
            socket.receive(receivePacket)

            val respuesta = String(receivePacket.data, 0, receivePacket.length, StandardCharsets.UTF_8).trim()
            if (respuesta == "ESP32_IOT_OK") {
                return receivePacket.address.hostAddress
            }
        } catch (_: Exception) {
        } finally {
            if (socket != null && !socket.isClosed) {
                socket.close()
            }
        }

        return try {
            val conn = (URL("http://$ESP32_AP_IP/api/estado").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1500
                readTimeout = 1500
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code == 200) ESP32_AP_IP else null
        } catch (_: Exception) {
            null
        }
    }

    private fun iniciarMonitoreoContinuo() {
        while (sesionActiva && monitorActivo && isWifiConnected) {
            var conn: HttpURLConnection? = null
            try {
                vincularRedWifi()
                vaciarColaComandos()

                val url = URL("$esp32Endpoint/api/estado")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                }

                if (conn.responseCode == 200) {
                    val cuerpo = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    val json = JSONObject(cuerpo)

                    val temp = json.optInt("temp", -1)
                    val hum = json.optInt("hum", -1)
                    val suelo = json.optInt("soil", -1)
                    val fan = if (json.optInt("fan", 0) == 1) 1 else 0
                    val water = if (json.optInt("water", 0) == 1) 1 else 0
                    val arduinoOnline = json.optBoolean("online", false)

                    if (arduinoOnline && esLecturaValida(temp, hum, suelo)) {
                        dbHelper.guardarLectura(temp, hum, suelo, fan, water, sincronizado = false)
                        if (registrosDesplegados) {
                            cargarDatosEnApartadoDesplegable()
                        }

                        runOnUiThread {
                            tvEstadoConexion.text = "Estado: Conectado por Wi-Fi (ESP32)"
                            tvEstadoConexion.setTextColor(Color.parseColor("#16A34A"))
                            btnBuscarWifi.text = "SISTEMA CONECTADO (WI-FI)"

                            if (System.currentTimeMillis() - ultimoComandoMs > 1800) {
                                ventiladorEncendido = (fan == 1)
                                bombaAbierta = (water == 1)
                            }
                            actualizarInterfazYAlertas(temp, hum, suelo)
                        }
                    } else if (!arduinoOnline) {
                        runOnUiThread {
                            tvEstadoConexion.text = "Estado: ESP32 en línea (reconectando Arduino...)"
                            tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                        }
                    }
                } else {
                    break
                }
            } catch (_: Exception) {
                if (sesionActiva && monitorActivo) {
                    runOnUiThread {
                        tvEstadoConexion.text = "Estado: Placas desconectadas (reintentando...)"
                        tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                        btnBuscarWifi.text = "BUSCANDO MÓDULO..."
                    }
                }
                break
            } finally {
                conn?.disconnect()
            }

            try {
                Thread.sleep(2000)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun encolarYEnviarComando(comando: String) {
        if (colaComandos.size >= 10) {
            colaComandos.poll()
        }
        colaComandos.offer(comando)

        Thread {
            if (!vaciarColaComandos()) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Sin enlace: orden '$comando' guardada para enviar al reconectar",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }.start()
    }

    @Synchronized
    private fun vaciarColaComandos(): Boolean {
        if (colaComandos.isEmpty()) return true
        var todoEnviado = true

        while (colaComandos.isNotEmpty()) {
            val cmd = colaComandos.peek() ?: break
            if (enviarComandoDirecto(cmd)) {
                colaComandos.poll()
            } else {
                todoEnviado = false
                break
            }
        }
        return todoEnviado
    }

    private fun enviarComandoDirecto(comando: String): Boolean {
        if (isWifiConnected) {
            var conn: HttpURLConnection? = null
            try {
                vincularRedWifi()
                val url = URL("$esp32Endpoint/api/cmd?c=$comando")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                }
                val code = conn.responseCode
                val body = if (code == 200) {
                    conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }.trim()
                } else {
                    ""
                }
                if (code == 200 && (body.isEmpty() || body.contains("OK", ignoreCase = true))) {
                    return true
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }

        if (isBtConnected) {
            try {
                btOutputStream?.write("$comando\n".toByteArray(StandardCharsets.UTF_8))
                btOutputStream?.flush()
                return true
            } catch (_: Exception) {
            }
        }

        return false
    }

    private fun exportarYCompartirReporte() {
        Thread {
            try {
                val resumen = dbHelper.generarResumenReporte(500)
                val csv = dbHelper.generarContenidoCsv(500)

                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                val nombreArchivo = "Reporte_SmartMonitor_$stamp.csv"
                val carpeta = getExternalFilesDir(null)
                    ?: throw IllegalStateException("Almacenamiento externo no disponible")
                val archivo = File(carpeta, nombreArchivo)
                archivo.writeText(csv, StandardCharsets.UTF_8)

                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Reporte Generado")
                        .setMessage(
                            "$resumen\nArchivo guardado en:\n${archivo.absolutePath}\n\n" +
                                    "¿Deseas compartir el reporte o enviarlo?"
                        )
                        .setPositiveButton("Compartir Reporte") { _, _ ->
                            try {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Reporte Monitoreo IoT - $stamp")
                                    putExtra(Intent.EXTRA_TEXT, "$resumen\n\n--- DATOS CSV ---\n$csv")
                                }
                                startActivity(Intent.createChooser(intent, "Enviar reporte IoT"))
                            } catch (e: Exception) {
                                Toast.makeText(
                                    this,
                                    "No se pudo abrir el menú de compartir: ${e.message}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .setNegativeButton("Listo", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Error al generar reporte CSV: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun actualizarBotonesActuadores() {
        if (ventiladorEncendido) {
            btnToggleVentilador.text = "APAGAR VENTILADOR (ENCENDIDO)"
            btnToggleVentilador.setBackgroundResource(R.drawable.bg_btn_danger)
        } else {
            btnToggleVentilador.text = "ENCENDER VENTILADOR"
            btnToggleVentilador.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        if (bombaAbierta) {
            btnToggleBomba.text = "CERRAR BOMBA DE AGUA (ABIERTA)"
            btnToggleBomba.setBackgroundResource(R.drawable.bg_btn_danger)
        } else {
            btnToggleBomba.text = "ABRIR BOMBA DE AGUA"
            btnToggleBomba.setBackgroundResource(R.drawable.bg_btn_cyan)
        }
    }

    private fun actualizarInterfazYAlertas(temp: Int, hum: Int, suelo: Int) {
        tvTemperatura.text = "Temp: $temp °C"
        tvHumedadAire.text = "Hum: $hum %"
        tvHumedadSuelo.text = "Suelo: $suelo %"

        actualizarBotonesActuadores()

        if (temp > UMBRAL_TEMP_CRITICA) {
            tvMapaCalor.text = "Mapa de Calor: ROJO (Umbral crítico > 27 °C)"
            tvMapaCalor.setTextColor(Color.parseColor("#DC2626"))

            cardAlertaTemp.visibility = View.VISIBLE
            tvAlertaTemperatura.text = if (rolActivo == "ADMIN") {
                "⚠️ UMBRAL CRÍTICO ($temp °C > 27 °C) • Ventilador activo"
            } else {
                "⚠️ UMBRAL CRÍTICO ($temp °C > 27 °C)"
            }

            if (!alertaTempNotificada) {
                vibrarAlerta()
                alertaTempNotificada = true
            }
        } else {
            alertaTempNotificada = false
            cardAlertaTemp.visibility = View.GONE

            if (temp <= UMBRAL_TEMP_NORMAL) {
                tvMapaCalor.text = "Mapa de Calor: VERDE (Temperatura Normal)"
                tvMapaCalor.setTextColor(Color.parseColor("#16A34A"))
            } else {
                tvMapaCalor.text = "Mapa de Calor: AMARILLO (Temperatura Media)"
                tvMapaCalor.setTextColor(Color.parseColor("#D97706"))
            }
        }

        if (suelo <= UMBRAL_SUELO_SECO) {
            tvHumedadSuelo.setTextColor(Color.parseColor("#DC2626"))
            cardAlertaSuelo.visibility = View.VISIBLE
            tvAlertaSuelo.text = if (rolActivo == "ADMIN") {
                "⚠️ ALERTA SUELO SECO ($suelo%) • Bomba/Servo activo"
            } else {
                "⚠️ ALERTA SUELO SECO ($suelo%)"
            }

            if (!alertaSueloNotificada) {
                vibrarAlerta()
                alertaSueloNotificada = true
            }
        } else {
            alertaSueloNotificada = false
            cardAlertaSuelo.visibility = View.GONE
            tvHumedadSuelo.setTextColor(Color.parseColor("#059669"))
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrarAlerta() {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (vibrator != null && vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(450, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(450)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sesionActiva = false
        monitorActivo = false
        handler.removeCallbacks(inactividadRunnable)
        liberarRedWifi()
        cerrarBluetooth()
    }
}
package com.example.appiot

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID

class MainActivity : AppCompatActivity() {

    companion object {
        private const val DISCOVERY_PORT = 4210
        private const val ESP32_AP_IP = "192.168.4.1"
        private const val MAX_INTENTOS_LOGIN = 3
        private const val TIEMPO_BLOQUEO_MS = 30000L
        private const val REQ_BT_PERMISSIONS = 1001
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        // Umbrales sincronizados con Config.h
        private const val UMBRAL_TEMP_NORMAL = 22 // <= 22 °C Verde
        private const val UMBRAL_TEMP_ALTA = 28   // > 28 °C Rojo (Alerta)
        private const val UMBRAL_SUELO_SECO = 15  // <= 15 % Alerta riego
    }

    private lateinit var dbHelper: IoTDatabaseHelper

    // Vistas Login OT
    private lateinit var layoutLogin: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var etUsuario: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnLogin: Button
    private var intentosFallidos = 0
    private var sesionBloqueada = false
    private var lockoutTimer: CountDownTimer? = null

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
    private lateinit var btnBuscarWifi: Button
    private lateinit var btnCerrarSesion: Button

    // Estado de Sesión, Rol, Wi-Fi ESP32 y Bluetooth HC-05/HC-06
    @Volatile
    private var sesionActiva = false
    private var rolActivo = ""

    @Volatile
    private var isWifiConnected = false
    private var esp32Endpoint = ""

    @Volatile
    private var isBtConnected = false
    private var btSocket: BluetoothSocket? = null
    private var btOutputStream: OutputStream? = null

    private var ventiladorEncendido = false
    private var bombaAbierta = false
    private var ultimoComandoMs = 0L

    private var alertaTempNotificada = false
    private var alertaSueloNotificada = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = IoTDatabaseHelper(this)

        layoutLogin = findViewById(R.id.layoutLogin)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        etUsuario = findViewById(R.id.etUsuario)
        etPassword = findViewById(R.id.etPassword)
        btnLogin = findViewById(R.id.btnLogin)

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
        btnBuscarWifi = findViewById(R.id.btnBuscarWifi)
        btnCerrarSesion = findViewById(R.id.btnCerrarSesion)

        solicitarPermisosBluetooth()

        btnLogin.setOnClickListener { intentarLogin() }
        btnBuscarWifi.setOnClickListener { buscarYConectarEsp32() }
        btnCerrarSesion.setOnClickListener { cerrarSesionSegura() }

        btnToggleVentilador.setOnClickListener {
            if (rolActivo != "ADMIN") return@setOnClickListener
            if (!isWifiConnected && !isBtConnected) {
                Toast.makeText(this, "Esperando conexión Wi-Fi o Bluetooth", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nuevoEstado = !ventiladorEncendido
            ultimoComandoMs = System.currentTimeMillis()
            enviarComando(if (nuevoEstado) "FAN:1" else "FAN:0")
            ventiladorEncendido = nuevoEstado
            actualizarBotonesActuadores()
        }

        btnToggleBomba.setOnClickListener {
            if (rolActivo != "ADMIN") return@setOnClickListener
            if (!isWifiConnected && !isBtConnected) {
                Toast.makeText(this, "Esperando conexión Wi-Fi o Bluetooth", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nuevoEstado = !bombaAbierta
            ultimoComandoMs = System.currentTimeMillis()
            enviarComando(if (nuevoEstado) "WATER:1" else "WATER:0")
            bombaAbierta = nuevoEstado
            actualizarBotonesActuadores()
        }

        actualizarBotonesActuadores()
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
        if (sesionBloqueada) return

        val usuario = etUsuario.text.toString().trim()
        val password = etPassword.text.toString()

        if (usuario.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "Completa usuario y contraseña", Toast.LENGTH_SHORT).show()
            return
        }

        btnLogin.isEnabled = false
        btnLogin.text = "VERIFICANDO..."

        Thread {
            val rolVerificado = dbHelper.validarCredenciales(usuario, password)

            runOnUiThread {
                if (rolVerificado != null) {
                    intentosFallidos = 0
                    etPassword.setText("")
                    sesionActiva = true
                    rolActivo = rolVerificado
                    btnLogin.isEnabled = true
                    btnLogin.text = "INICIAR SESIÓN"

                    configurarPermisosPorRol(usuario, rolVerificado)

                    layoutLogin.visibility = View.GONE
                    layoutDashboard.visibility = View.VISIBLE

                    buscarYConectarEsp32()
                } else {
                    intentosFallidos++
                    etPassword.setText("")

                    if (intentosFallidos >= MAX_INTENTOS_LOGIN) {
                        iniciarBloqueoTemporal()
                    } else {
                        btnLogin.isEnabled = true
                        btnLogin.text = "INICIAR SESIÓN"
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

    private fun configurarPermisosPorRol(usuario: String, rol: String) {
        if (rol == "ADMIN") {
            tvRolUsuario.text = "Sesión: $usuario • Rol: ADMINISTRADOR (Control Total)"
            cardActuadores.visibility = View.VISIBLE
        } else {
            tvRolUsuario.text = "Sesión: $usuario • Rol: USUARIO (Solo Monitoreo)"
            cardActuadores.visibility = View.GONE
        }
    }

    private fun iniciarBloqueoTemporal() {
        sesionBloqueada = true
        btnLogin.isEnabled = false

        Toast.makeText(this, "Demasiados intentos fallidos.\nBloqueado por 30s", Toast.LENGTH_LONG).show()

        lockoutTimer = object : CountDownTimer(TIEMPO_BLOQUEO_MS, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val segundos = (millisUntilFinished / 1000L) + 1
                btnLogin.text = "BLOQUEADO (${segundos}S)"
            }

            override fun onFinish() {
                sesionBloqueada = false
                intentosFallidos = 0
                btnLogin.isEnabled = true
                btnLogin.text = "INICIAR SESIÓN"
            }
        }.start()
    }

    private fun cerrarSesionSegura() {
        sesionActiva = false
        rolActivo = ""
        isWifiConnected = false
        ventiladorEncendido = false
        bombaAbierta = false
        alertaTempNotificada = false
        alertaSueloNotificada = false
        liberarRedWifi()
        cerrarBluetooth()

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

        isWifiConnected = false
        cerrarBluetooth()

        tvEstadoConexion.text = "Estado: Buscando Wi-Fi (ESP32) o Bluetooth (HC-05/06)..."
        tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
        btnBuscarWifi.text = "BUSCANDO DISPOSITIVO..."

        Thread {
            // 1. Intentar enlace Wi-Fi con el ESP32
            vincularRedWifi()
            val hostEncontrado = descubrirHostEsp32()
            if (!sesionActiva) return@Thread

            if (hostEncontrado != null) {
                esp32Endpoint = "http://$hostEncontrado"
                isWifiConnected = true

                runOnUiThread {
                    tvEstadoConexion.text = "Estado: Conectado por Wi-Fi ($hostEncontrado)"
                    tvEstadoConexion.setTextColor(Color.parseColor("#16A34A"))
                    btnBuscarWifi.text = "SISTEMA WI-FI CONECTADO"
                }

                iniciarMonitoreoContinuo()
                return@Thread
            }

            // 2. Respaldo automático por Bluetooth SPP (HC-05 / HC-06 vinculado)
            liberarRedWifi()
            val nombreBt = conectarBluetoothHc()
            if (!sesionActiva) return@Thread

            if (nombreBt != null) {
                runOnUiThread {
                    tvEstadoConexion.text = "Estado: Conectado por Bluetooth ($nombreBt)"
                    tvEstadoConexion.setTextColor(Color.parseColor("#2563EB"))
                    btnBuscarWifi.text = "CONECTADO POR BLUETOOTH"
                }
                iniciarMonitoreoBluetooth()
            } else {
                runOnUiThread {
                    tvEstadoConexion.text = "Estado: Sin Wi-Fi ni Bluetooth vinculado"
                    tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                    btnBuscarWifi.text = "REINTENTAR CONEXIÓN"
                }
            }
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
            while (sesionActiva && isBtConnected) {
                val linea = reader.readLine() ?: break
                procesarTramaBluetooth(linea.trim())
            }
        } catch (_: Exception) {
        } finally {
            if (sesionActiva && isBtConnected) {
                cerrarBluetooth()
                runOnUiThread {
                    tvEstadoConexion.text = "Estado: Bluetooth desconectado"
                    tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                    btnBuscarWifi.text = "RECONECTAR DISPOSITIVO"
                }
            }
        }
    }

    private fun procesarTramaBluetooth(line: String) {
        if (!line.startsWith("T:") || !line.contains(",H:")) return
        try {
            val partes = line.split(",")
            var temp = 0
            var hum = 0
            var suelo = 0
            var fan = 0
            var water = 0

            for (p in partes) {
                when {
                    p.startsWith("T:") -> temp = p.substring(2).toInt()
                    p.startsWith("H:") -> hum = p.substring(2).toInt()
                    p.startsWith("S:") -> suelo = p.substring(2).toInt()
                    p.startsWith("F:") -> fan = p.substring(2).toInt()
                    p.startsWith("W:") -> water = p.substring(2).toInt()
                }
            }

            dbHelper.guardarLectura(temp, hum, suelo, fan, water)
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
        while (sesionActiva && isWifiConnected) {
            try {
                vincularRedWifi()
                val url = URL("$esp32Endpoint/api/estado")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 3000
                }

                if (conn.responseCode == 200) {
                    val reader = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                    val sb = StringBuilder()
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        sb.append(line)
                    }
                    reader.close()

                    val json = JSONObject(sb.toString())
                    val temp = json.getInt("temp")
                    val hum = json.getInt("hum")
                    val suelo = json.getInt("soil")
                    val fan = json.getInt("fan")
                    val water = json.getInt("water")
                    val arduinoOnline = json.getBoolean("online")

                    if (arduinoOnline) {
                        dbHelper.guardarLectura(temp, hum, suelo, fan, water)
                        runOnUiThread {
                            tvEstadoConexion.text = "Estado: Conectado por Wi-Fi (ESP32)"
                            tvEstadoConexion.setTextColor(Color.parseColor("#16A34A"))
                            btnBuscarWifi.text = "SISTEMA WI-FI CONECTADO"

                            if (System.currentTimeMillis() - ultimoComandoMs > 1800) {
                                ventiladorEncendido = (fan == 1)
                                bombaAbierta = (water == 1)
                            }
                            actualizarInterfazYAlertas(temp, hum, suelo)
                        }
                    } else {
                        runOnUiThread {
                            tvEstadoConexion.text = "Estado: ESP32 en línea (esperando Arduino en A1/A2)"
                            tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                        }
                    }
                }
                conn.disconnect()
            } catch (e: Exception) {
                if (sesionActiva && isWifiConnected) {
                    val detalle = e.javaClass.simpleName
                    runOnUiThread {
                        tvEstadoConexion.text = "Estado: Reconectando Wi-Fi ($detalle)..."
                        tvEstadoConexion.setTextColor(Color.parseColor("#EA580C"))
                        btnBuscarWifi.text = "RECONECTANDO WI-FI..."
                    }
                }
            }

            try {
                Thread.sleep(2000)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun enviarComando(comando: String) {
        Thread {
            if (isWifiConnected) {
                try {
                    vincularRedWifi()
                    val url = URL("$esp32Endpoint/api/cmd?c=$comando")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 2500
                        readTimeout = 2500
                    }
                    conn.responseCode
                    conn.disconnect()
                    return@Thread
                } catch (_: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "Error al enviar orden por Wi-Fi", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            if (isBtConnected) {
                try {
                    btOutputStream?.write("$comando\n".toByteArray(StandardCharsets.UTF_8))
                    btOutputStream?.flush()
                } catch (_: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "Error al enviar orden por Bluetooth", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun actualizarBotonesActuadores() {
        if (ventiladorEncendido) {
            btnToggleVentilador.text = "APAGAR VENTILADOR (ENCENDIDO)"
            btnToggleVentilador.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
        } else {
            btnToggleVentilador.text = "ENCENDER VENTILADOR"
            btnToggleVentilador.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0EA5E9"))
        }

        if (bombaAbierta) {
            btnToggleBomba.text = "CERRAR BOMBA DE AGUA (ABIERTA)"
            btnToggleBomba.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
        } else {
            btnToggleBomba.text = "ABRIR BOMBA DE AGUA"
            btnToggleBomba.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0284C7"))
        }
    }

    private fun actualizarInterfazYAlertas(temp: Int, hum: Int, suelo: Int) {
        tvTemperatura.text = "Temp: $temp °C"
        tvHumedadAire.text = "Hum: $hum %"
        tvHumedadSuelo.text = "Suelo: $suelo %"

        actualizarBotonesActuadores()

        if (temp > UMBRAL_TEMP_ALTA) {
            tvMapaCalor.text = "Mapa de Calor: ROJO (Temperatura Alta)"
            tvMapaCalor.setTextColor(Color.parseColor("#DC2626"))

            cardAlertaTemp.visibility = View.VISIBLE
            tvAlertaTemperatura.text = if (rolActivo == "ADMIN") {
                "⚠️ ALERTA TEMPERATURA ALTA ($temp °C) • Activa el ventilador"
            } else {
                "⚠️ ALERTA TEMPERATURA ALTA ($temp °C)"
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
                "⚠️ ALERTA SUELO SECO ($suelo%) • Abre la bomba de agua"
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
        isWifiConnected = false
        liberarRedWifi()
        cerrarBluetooth()
        lockoutTimer?.cancel()
    }
}
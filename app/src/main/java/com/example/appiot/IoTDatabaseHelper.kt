package com.example.appiot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.mindrot.jbcrypt.BCrypt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class IoTDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "smart_monitor_iot.db"
        private const val DATABASE_VERSION = 5
        private const val BCRYPT_COST = 12

        const val TABLE_USUARIOS = "usuarios_ot"
        const val COL_USER = "usuario"
        const val COL_HASH = "password_hash"
        const val COL_ROL = "rol"
        const val COL_CAMBIAR_PASS = "debe_cambiar_pass"
        const val COL_BLOQUEADO = "bloqueado"

        const val TABLE_LECTURAS = "lecturas"
        const val COL_ID = "id"
        const val COL_TEMP = "temperatura"
        const val COL_HUM_AIRE = "humedad_aire"
        const val COL_HUM_SUELO = "humedad_suelo"
        const val COL_VENTILADOR = "ventilador"
        const val COL_RIEGO = "riego"
        const val COL_FECHA = "fecha_hora"
        const val COL_SINCRONIZADO = "sincronizado"

        const val TABLE_SOLICITUDES = "solicitudes_recuperacion"
        const val COL_SOL_ID = "id"
        const val COL_SOL_USER = "usuario"
        const val COL_SOL_ESTADO = "estado" // PENDIENTE, APROBADA, RECHAZADA
        const val COL_SOL_FECHA = "fecha"
    }

    data class RegistroIoT(
        val id: Long,
        val fecha: String,
        val temp: Int,
        val hum: Int,
        val suelo: Int,
        val fan: Int,
        val water: Int,
        val sincronizado: Boolean = false
    )

    data class SolicitudAcceso(
        val id: Long,
        val usuario: String,
        val estado: String,
        val fecha: String
    )

    override fun onCreate(db: SQLiteDatabase) {
        val createUsers = """
            CREATE TABLE $TABLE_USUARIOS (
                $COL_USER TEXT PRIMARY KEY,
                $COL_HASH TEXT NOT NULL,
                $COL_ROL TEXT NOT NULL,
                $COL_CAMBIAR_PASS INTEGER DEFAULT 0,
                $COL_BLOQUEADO INTEGER DEFAULT 0
            )
        """.trimIndent()
        db.execSQL(createUsers)

        val createLecturas = """
            CREATE TABLE $TABLE_LECTURAS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_TEMP INTEGER,
                $COL_HUM_AIRE INTEGER,
                $COL_HUM_SUELO INTEGER,
                $COL_VENTILADOR INTEGER,
                $COL_RIEGO INTEGER,
                $COL_FECHA TEXT,
                $COL_SINCRONIZADO INTEGER DEFAULT 0
            )
        """.trimIndent()
        db.execSQL(createLecturas)

        val createSolicitudes = """
            CREATE TABLE $TABLE_SOLICITUDES (
                $COL_SOL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_SOL_USER TEXT NOT NULL,
                $COL_SOL_ESTADO TEXT NOT NULL,
                $COL_SOL_FECHA TEXT NOT NULL
            )
        """.trimIndent()
        db.execSQL(createSolicitudes)

        // Usuarios iniciales
        insertarUsuarioSeguro(db, "admin", "bylli2026", "ADMIN", debeCambiar = 0)
        insertarUsuarioSeguro(db, "usuario", "user2026", "USUARIO", debeCambiar = 0)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 4) {
            try {
                db.execSQL("ALTER TABLE $TABLE_LECTURAS ADD COLUMN $COL_SINCRONIZADO INTEGER DEFAULT 0")
            } catch (_: Exception) {
            }
            try {
                db.execSQL("ALTER TABLE $TABLE_USUARIOS ADD COLUMN $COL_CAMBIAR_PASS INTEGER DEFAULT 0")
            } catch (_: Exception) {
            }
        }
        if (oldVersion < 5) {
            try {
                db.execSQL("ALTER TABLE $TABLE_USUARIOS ADD COLUMN $COL_BLOQUEADO INTEGER DEFAULT 0")
            } catch (_: Exception) {
            }
            try {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS $TABLE_SOLICITUDES (
                        $COL_SOL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                        $COL_SOL_USER TEXT NOT NULL,
                        $COL_SOL_ESTADO TEXT NOT NULL,
                        $COL_SOL_FECHA TEXT NOT NULL
                    )
                    """.trimIndent()
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun insertarUsuarioSeguro(
        db: SQLiteDatabase,
        usuario: String,
        passwordPlano: String,
        rol: String,
        debeCambiar: Int = 0
    ) {
        val bcryptHash = BCrypt.hashpw(passwordPlano, BCrypt.gensalt(BCRYPT_COST))
        val values = ContentValues().apply {
            put(COL_USER, usuario)
            put(COL_HASH, bcryptHash)
            put(COL_ROL, rol)
            put(COL_CAMBIAR_PASS, debeCambiar)
            put(COL_BLOQUEADO, 0)
        }
        db.insertWithOnConflict(TABLE_USUARIOS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun validarCredenciales(usuario: String, passwordPlano: String): String? {
        val db = readableDatabase
        val cursor = db.query(
            TABLE_USUARIOS,
            arrayOf(COL_HASH, COL_ROL),
            "$COL_USER = ?",
            arrayOf(usuario),
            null, null, null
        )

        var rolAutenticado: String? = null
        cursor.use {
            if (it.moveToFirst()) {
                val hashGuardado = it.getString(0)
                val rolGuardado = it.getString(1)
                val coincide = try {
                    BCrypt.checkpw(passwordPlano, hashGuardado)
                } catch (_: Exception) {
                    false
                }
                if (coincide) {
                    rolAutenticado = rolGuardado
                }
            }
        }
        return rolAutenticado
    }

    @Synchronized
    fun estaBloqueado(usuario: String): Boolean {
        val db = readableDatabase
        val cursor = db.query(
            TABLE_USUARIOS,
            arrayOf(COL_BLOQUEADO),
            "$COL_USER = ?",
            arrayOf(usuario),
            null, null, null
        )
        var bloqueado = false
        cursor.use {
            if (it.moveToFirst()) {
                bloqueado = it.getInt(0) == 1
            }
        }
        return bloqueado
    }

    @Synchronized
    fun bloquearUsuario(usuario: String) {
        val db = writableDatabase
        val values = ContentValues().apply { put(COL_BLOQUEADO, 1) }
        db.update(TABLE_USUARIOS, values, "$COL_USER = ?", arrayOf(usuario))
    }

    @Synchronized
    fun crearSolicitudRecuperacion(usuario: String): Boolean {
        val db = writableDatabase
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_SOLICITUDES WHERE $COL_SOL_USER = ? AND $COL_SOL_ESTADO = 'PENDIENTE'",
            arrayOf(usuario)
        )
        var existePendiente = false
        cursor.use {
            if (it.moveToFirst()) existePendiente = it.getInt(0) > 0
        }
        if (existePendiente) return false

        val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(COL_SOL_USER, usuario)
            put(COL_SOL_ESTADO, "PENDIENTE")
            put(COL_SOL_FECHA, fecha)
        }
        db.insert(TABLE_SOLICITUDES, null, values)
        return true
    }

    @Synchronized
    fun obtenerSolicitudesPendientes(): List<SolicitudAcceso> {
        val lista = mutableListOf<SolicitudAcceso>()
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT $COL_SOL_ID, $COL_SOL_USER, $COL_SOL_ESTADO, $COL_SOL_FECHA " +
                    "FROM $TABLE_SOLICITUDES WHERE $COL_SOL_ESTADO = 'PENDIENTE' ORDER BY $COL_SOL_ID DESC",
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                lista.add(
                    SolicitudAcceso(
                        id = it.getLong(0),
                        usuario = it.getString(1),
                        estado = it.getString(2),
                        fecha = it.getString(3)
                    )
                )
            }
        }
        return lista
    }

    @Synchronized
    fun aprobarSolicitudYDesbloquear(idSolicitud: Long, usuario: String, nuevaClave: String): Boolean {
        if (nuevaClave.length < 6) return false
        val db = writableDatabase
        val nuevoHash = BCrypt.hashpw(nuevaClave, BCrypt.gensalt(BCRYPT_COST))
        db.beginTransaction()
        try {
            val userVals = ContentValues().apply {
                put(COL_HASH, nuevoHash)
                put(COL_BLOQUEADO, 0)
            }
            db.update(TABLE_USUARIOS, userVals, "$COL_USER = ?", arrayOf(usuario))

            val solVals = ContentValues().apply {
                put(COL_SOL_ESTADO, "APROBADA")
            }
            db.update(TABLE_SOLICITUDES, solVals, "$COL_SOL_ID = ?", arrayOf(idSolicitud.toString()))
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun rechazarSolicitud(idSolicitud: Long) {
        val db = writableDatabase
        val values = ContentValues().apply { put(COL_SOL_ESTADO, "RECHAZADA") }
        db.update(TABLE_SOLICITUDES, values, "$COL_SOL_ID = ?", arrayOf(idSolicitud.toString()))
    }

    @Synchronized
    fun actualizarPassword(usuario: String, nuevaPassword: String): Boolean {
        if (nuevaPassword.length < 6) return false
        val db = writableDatabase
        val nuevoHash = BCrypt.hashpw(nuevaPassword, BCrypt.gensalt(BCRYPT_COST))
        val values = ContentValues().apply {
            put(COL_HASH, nuevoHash)
            put(COL_CAMBIAR_PASS, 0)
        }
        val filas = db.update(TABLE_USUARIOS, values, "$COL_USER = ?", arrayOf(usuario))
        return filas > 0
    }

    @Synchronized
    fun guardarLectura(
        temp: Int,
        humAire: Int,
        humSuelo: Int,
        fan: Int,
        water: Int,
        sincronizado: Boolean = false
    ) {
        val db = writableDatabase
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(COL_TEMP, temp)
            put(COL_HUM_AIRE, humAire)
            put(COL_HUM_SUELO, humSuelo)
            put(COL_VENTILADOR, fan)
            put(COL_RIEGO, water)
            put(COL_FECHA, timestamp)
            put(COL_SINCRONIZADO, if (sincronizado) 1 else 0)
        }
        db.insert(TABLE_LECTURAS, null, values)
    }

    @Synchronized
    fun obtenerUltimosRegistros(limite: Int = 30): List<RegistroIoT> {
        val lista = mutableListOf<RegistroIoT>()
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT $COL_ID, $COL_FECHA, $COL_TEMP, $COL_HUM_AIRE, $COL_HUM_SUELO, " +
                    "$COL_VENTILADOR, $COL_RIEGO, $COL_SINCRONIZADO " +
                    "FROM $TABLE_LECTURAS ORDER BY $COL_ID DESC LIMIT ?",
            arrayOf(limite.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                lista.add(
                    RegistroIoT(
                        id = it.getLong(0),
                        fecha = it.getString(1) ?: "--",
                        temp = it.getInt(2),
                        hum = it.getInt(3),
                        suelo = it.getInt(4),
                        fan = it.getInt(5),
                        water = it.getInt(6),
                        sincronizado = it.getInt(7) == 1
                    )
                )
            }
        }
        return lista
    }

    @Synchronized
    fun obtenerRegistrosPendientesSincronizacion(limite: Int = 100): List<RegistroIoT> {
        val lista = mutableListOf<RegistroIoT>()
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT $COL_ID, $COL_FECHA, $COL_TEMP, $COL_HUM_AIRE, $COL_HUM_SUELO, " +
                    "$COL_VENTILADOR, $COL_RIEGO, $COL_SINCRONIZADO " +
                    "FROM $TABLE_LECTURAS WHERE $COL_SINCRONIZADO = 0 ORDER BY $COL_ID ASC LIMIT ?",
            arrayOf(limite.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                lista.add(
                    RegistroIoT(
                        id = it.getLong(0),
                        fecha = it.getString(1) ?: "--",
                        temp = it.getInt(2),
                        hum = it.getInt(3),
                        suelo = it.getInt(4),
                        fan = it.getInt(5),
                        water = it.getInt(6),
                        sincronizado = false
                    )
                )
            }
        }
        return lista
    }

    @Synchronized
    fun marcarRegistrosComoSincronizados(ids: List<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        val values = ContentValues().apply { put(COL_SINCRONIZADO, 1) }
        db.beginTransaction()
        try {
            for (id in ids) {
                db.update(TABLE_LECTURAS, values, "$COL_ID = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun contarPendientesSincronizacion(): Int {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_LECTURAS WHERE $COL_SINCRONIZADO = 0",
            null
        )
        var total = 0
        cursor.use {
            if (it.moveToFirst()) {
                total = it.getInt(0)
            }
        }
        return total
    }

    fun generarResumenReporte(limite: Int = 200): String {
        val registros = obtenerUltimosRegistros(limite)
        if (registros.isEmpty()) return "Aún no hay registros almacenados en la base de datos."

        val total = registros.size
        val tempProm = registros.map { it.temp }.average()
        val tempMax = registros.maxOf { it.temp }
        val tempMin = registros.minOf { it.temp }
        val humProm = registros.map { it.hum }.average()
        val sueloProm = registros.map { it.suelo }.average()
        val alertasTemp = registros.count { it.temp > 27 }
        val alertasSuelo = registros.count { it.suelo <= 15 }
        val pendientes = contarPendientesSincronizacion()

        return buildString {
            appendLine("📊 RESUMEN DE TELEMETRÍA (Últimos $total registros)")
            appendLine("• Temperatura: Prom ${"%.1f".format(tempProm)} °C (Mín $tempMin °C / Máx $tempMax °C)")
            appendLine("• Humedad Aire Promedio: ${"%.1f".format(humProm)} %")
            appendLine("• Humedad Suelo Promedio: ${"%.1f".format(sueloProm)} %")
            appendLine("• Eventos críticos (> 27 °C): $alertasTemp")
            appendLine("• Alertas de suelo seco (<= 15 %): $alertasSuelo")
            appendLine("• Pendientes de sincronización externa: $pendientes")
        }
    }

    fun generarContenidoCsv(limite: Int = 500): String {
        val registros = obtenerUltimosRegistros(limite)
        return buildString {
            appendLine("ID;Fecha_Hora;Temperatura_C;Humedad_Aire_Pct;Humedad_Suelo_Pct;Ventilador;Bomba_Servo;Sincronizado")
            for (r in registros) {
                val estFan = if (r.fan == 1) "ENCENDIDO" else "APAGADO"
                val estWater = if (r.water == 1) "ABIERTA" else "CERRADA"
                val estSync = if (r.sincronizado) "SI" else "PENDIENTE"
                appendLine("${r.id};${r.fecha};${r.temp};${r.hum};${r.suelo};$estFan;$estWater;$estSync")
            }
        }
    }
}
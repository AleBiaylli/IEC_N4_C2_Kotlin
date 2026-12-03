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
        private const val DATABASE_VERSION = 3
        private const val BCRYPT_COST = 12

        const val TABLE_USUARIOS = "usuarios_ot"
        const val COL_USER = "usuario"
        const val COL_HASH = "password_hash"
        const val COL_ROL = "rol"

        const val TABLE_LECTURAS = "lecturas"
        const val COL_ID = "id"
        const val COL_TEMP = "temperatura"
        const val COL_HUM_AIRE = "humedad_aire"
        const val COL_HUM_SUELO = "humedad_suelo"
        const val COL_VENTILADOR = "ventilador"
        const val COL_RIEGO = "riego"
        const val COL_FECHA = "fecha_hora"
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createUsers = """
            CREATE TABLE $TABLE_USUARIOS (
                $COL_USER TEXT PRIMARY KEY,
                $COL_HASH TEXT NOT NULL,
                $COL_ROL TEXT NOT NULL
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
                $COL_FECHA TEXT
            )
        """.trimIndent()
        db.execSQL(createLecturas)

        // 1. Administrador (control total de monitoreo y actuadores)
        insertarUsuarioSeguro(db, "admin", "bylli2026", "ADMIN")

        // 2. Usuario normal (solo monitoreo y alertas)
        insertarUsuarioSeguro(db, "usuario", "user2026", "USUARIO")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_USUARIOS")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_LECTURAS")
        onCreate(db)
    }

    private fun insertarUsuarioSeguro(
        db: SQLiteDatabase,
        usuario: String,
        passwordPlano: String,
        rol: String
    ) {
        val bcryptHash = BCrypt.hashpw(passwordPlano, BCrypt.gensalt(BCRYPT_COST))
        val values = ContentValues().apply {
            put(COL_USER, usuario)
            put(COL_HASH, bcryptHash)
            put(COL_ROL, rol)
        }
        db.insertWithOnConflict(TABLE_USUARIOS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Valida usuario y contraseña contra BCrypt.
     * Retorna el rol ("ADMIN" o "USUARIO") si es válido, o null si falla.
     */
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
        if (cursor.moveToFirst()) {
            val hashGuardado = cursor.getString(0)
            val rolGuardado = cursor.getString(1)
            val coincide = try {
                BCrypt.checkpw(passwordPlano, hashGuardado)
            } catch (_: Exception) {
                false
            }
            if (coincide) {
                rolAutenticado = rolGuardado
            }
        }
        cursor.close()
        db.close()
        return rolAutenticado
    }

    fun guardarLectura(temp: Int, humAire: Int, humSuelo: Int, fan: Int, water: Int) {
        val db = writableDatabase
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(COL_TEMP, temp)
            put(COL_HUM_AIRE, humAire)
            put(COL_HUM_SUELO, humSuelo)
            put(COL_VENTILADOR, fan)
            put(COL_RIEGO, water)
            put(COL_FECHA, timestamp)
        }
        db.insert(TABLE_LECTURAS, null, values)
        db.close()
    }
}
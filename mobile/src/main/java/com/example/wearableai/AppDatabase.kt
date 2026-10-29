package com.example.wearableai

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

data class SavedMessage(
    val id: Long = 0,
    val requestId: String,
    val createdAt: Long,
    val modelName: String,
    val userInput: String,
    val modelOutput: String
)

class AppDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "wearable_ai.db"
        private const val DATABASE_VERSION = 1
        private const val TABLE_SAVED = "saved_messages"

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: AppDatabase(context.applicationContext).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createTable = """
            CREATE TABLE IF NOT EXISTS $TABLE_SAVED (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                requestId TEXT UNIQUE NOT NULL,
                createdAt INTEGER NOT NULL,
                modelName TEXT NOT NULL,
                userInput TEXT NOT NULL,
                modelOutput TEXT NOT NULL
            )
        """.trimIndent()
        db.execSQL(createTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_SAVED")
        onCreate(db)
    }

    fun saveMessage(
        requestId: String,
        modelName: String,
        userInput: String,
        modelOutput: String
    ): Boolean {
        return try {
            val db = writableDatabase
            val values = ContentValues().apply {
                put("requestId", requestId)
                put("createdAt", System.currentTimeMillis())
                put("modelName", modelName)
                put("userInput", userInput)
                put("modelOutput", modelOutput)
            }
            val result = db.insertWithOnConflict(
                TABLE_SAVED,
                null,
                values,
                SQLiteDatabase.CONFLICT_IGNORE
            )
            result != -1L
        } catch (e: Exception) {
            Log.e("SaveMsg", "Error saving message $requestId", e)
            false
        }
    }

    fun unsaveMessage(requestId: String): Boolean {
        return try {
            val db = writableDatabase
            db.delete(TABLE_SAVED, "requestId = ?", arrayOf(requestId)) > 0
        } catch (e: Exception) {
            Log.e("SaveMsg", "Error unsaving message $requestId", e)
            false
        }
    }

    fun isMessageSaved(requestId: String): Boolean {
        return try {
            val db = readableDatabase
            val cursor = db.query(
                TABLE_SAVED,
                arrayOf("id"),
                "requestId = ?",
                arrayOf(requestId),
                null, null, null
            )
            val exists = cursor.use { it.count > 0 }
            exists
        } catch (e: Exception) {
            false
        }
    }

    fun getAllSavedMessages(): List<SavedMessage> {
        val list = mutableListOf<SavedMessage>()
        try {
            val db = readableDatabase
            val cursor = db.query(
                TABLE_SAVED,
                null, null, null, null, null,
                "createdAt DESC"
            )
            cursor.use { c ->
                val idIdx = c.getColumnIndexOrThrow("id")
                val reqIdx = c.getColumnIndexOrThrow("requestId")
                val createdIdx = c.getColumnIndexOrThrow("createdAt")
                val modelIdx = c.getColumnIndexOrThrow("modelName")
                val inputIdx = c.getColumnIndexOrThrow("userInput")
                val outputIdx = c.getColumnIndexOrThrow("modelOutput")

                while (c.moveToNext()) {
                    list.add(
                        SavedMessage(
                            id = c.getLong(idIdx),
                            requestId = c.getString(reqIdx),
                            createdAt = c.getLong(createdIdx),
                            modelName = c.getString(modelIdx),
                            userInput = c.getString(inputIdx),
                            modelOutput = c.getString(outputIdx)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e("SaveMsg", "Error reading saved messages", e)
        }
        return list
    }

    fun deleteMessageById(id: Long): Boolean {
        return try {
            val db = writableDatabase
            db.delete(TABLE_SAVED, "id = ?", arrayOf(id.toString())) > 0
        } catch (e: Exception) {
            Log.e("SaveMsg", "Error deleting message id $id", e)
            false
        }
    }
}

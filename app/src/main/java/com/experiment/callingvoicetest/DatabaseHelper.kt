package com.experiment.callingvoicetest

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryRecord(
    val id: Long = -1,
    val date: String,
    val time: String,
    val tableNo: String,
    val text: String,
    val status: String
)

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "CallingVoiceTest.db"
        private const val DATABASE_VERSION = 2

        const val TABLE_HISTORY = "history"
        const val COLUMN_ID = "id"
        const val COLUMN_DATE = "date"
        const val COLUMN_TIME = "time"
        const val COLUMN_TABLE_NO = "table_no"
        const val COLUMN_TEXT = "text"
        const val COLUMN_STATUS = "status"

        const val TABLE_LEARNING = "learning_rules"
        const val COLUMN_L_ID = "id"
        const val COLUMN_L_RAW_TEXT = "raw_text"
        const val COLUMN_L_INTENT = "intent"
        const val COLUMN_L_QUANTITY = "quantity"

        private const val CREATE_TABLE_HISTORY = """
            CREATE TABLE $TABLE_HISTORY (
                $COLUMN_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COLUMN_DATE TEXT,
                $COLUMN_TIME TEXT,
                $COLUMN_TABLE_NO TEXT,
                $COLUMN_TEXT TEXT,
                $COLUMN_STATUS TEXT
            )
        """

        private const val CREATE_TABLE_LEARNING = """
            CREATE TABLE $TABLE_LEARNING (
                $COLUMN_L_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COLUMN_L_RAW_TEXT TEXT UNIQUE,
                $COLUMN_L_INTENT TEXT,
                $COLUMN_L_QUANTITY INTEGER
            )
        """
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_TABLE_HISTORY)
        db.execSQL(CREATE_TABLE_LEARNING)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(CREATE_TABLE_LEARNING)
        } else {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_HISTORY")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_LEARNING")
            onCreate(db)
        }
    }

    // 기록 추가 메소드
    fun insertRecord(tableNo: String, text: String, isSuccess: Boolean): Long {
        val db = this.writableDatabase
        
        val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        val currentTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val statusStr = if (isSuccess) "성공" else "실패"

        val values = ContentValues().apply {
            put(COLUMN_DATE, currentDate)
            put(COLUMN_TIME, currentTime)
            put(COLUMN_TABLE_NO, tableNo)
            put(COLUMN_TEXT, text)
            put(COLUMN_STATUS, statusStr)
        }

        val result = db.insert(TABLE_HISTORY, null, values)
        db.close()
        return result
    }

    // 전체 기록 조회 메소드 (최신순)
    fun getAllRecords(): List<HistoryRecord> {
        val list = mutableListOf<HistoryRecord>()
        val db = this.readableDatabase
        val selectQuery = "SELECT * FROM $TABLE_HISTORY ORDER BY $COLUMN_ID DESC"
        
        val cursor = db.rawQuery(selectQuery, null)
        if (cursor.moveToFirst()) {
            do {
                val record = HistoryRecord(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow(COLUMN_ID)),
                    date = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_DATE)),
                    time = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TIME)),
                    tableNo = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TABLE_NO)),
                    text = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_TEXT)),
                    status = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_STATUS))
                )
                list.add(record)
            } while (cursor.moveToNext())
        }
        cursor.close()
        db.close()
        return list
    }

    // 모든 기록 삭제 메소드
    fun deleteAllRecords(): Int {
        val db = this.writableDatabase
        val result = db.delete(TABLE_HISTORY, null, null)
        db.close()
        return result
    }

    // 학습 룰 추가 또는 업데이트 (원문 기준 덮어쓰기)
    fun insertOrUpdateLearningRule(rawText: String, intent: String, quantity: Int): Long {
        val db = this.writableDatabase
        val values = ContentValues().apply {
            put(COLUMN_L_RAW_TEXT, rawText)
            put(COLUMN_L_INTENT, intent)
            put(COLUMN_L_QUANTITY, quantity)
        }
        val result = db.insertWithOnConflict(TABLE_LEARNING, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        db.close()
        return result
    }

    // 학습 룰 조회 (저장된 룰에서 일치하는 원문이 있으면 Intent와 수량 반환)
    fun findLearningRule(rawText: String): Pair<String, Int>? {
        val db = this.readableDatabase
        val query = "SELECT $COLUMN_L_INTENT, $COLUMN_L_QUANTITY FROM $TABLE_LEARNING WHERE $COLUMN_L_RAW_TEXT = ?"
        val cursor = db.rawQuery(query, arrayOf(rawText))
        var result: Pair<String, Int>? = null
        if (cursor.moveToFirst()) {
            val intent = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_L_INTENT))
            val quantity = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_L_QUANTITY))
            result = Pair(intent, quantity)
        }
        cursor.close()
        db.close()
        return result
    }
}


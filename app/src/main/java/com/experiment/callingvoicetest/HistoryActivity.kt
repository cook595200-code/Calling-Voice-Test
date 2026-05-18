package com.experiment.callingvoicetest

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class HistoryActivity : AppCompatActivity() {

    private lateinit var rvHistory: RecyclerView
    private lateinit var tvNoHistory: TextView
    private lateinit var btnClearHistory: Button
    private lateinit var btnBack: ImageButton

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var adapter: HistoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)

        dbHelper = DatabaseHelper(this)

        rvHistory = findViewById(R.id.rvHistory)
        tvNoHistory = findViewById(R.id.tvNoHistory)
        btnClearHistory = findViewById(R.id.btnClearHistory)
        btnBack = findViewById(R.id.btnBack)

        rvHistory.layoutManager = LinearLayoutManager(this)
        
        // 데이터 로드 및 어댑터 연결
        loadHistory()

        btnBack.setOnClickListener {
            finish()
        }

        btnClearHistory.setOnClickListener {
            showClearConfirmDialog()
        }
    }

    private fun loadHistory() {
        val records = dbHelper.getAllRecords()
        if (records.isEmpty()) {
            tvNoHistory.visibility = View.VISIBLE
            rvHistory.visibility = View.GONE
        } else {
            tvNoHistory.visibility = View.GONE
            rvHistory.visibility = View.VISIBLE
            
            if (::adapter.isInitialized) {
                adapter.updateData(records)
            } else {
                adapter = HistoryAdapter(records)
                rvHistory.adapter = adapter
            }
        }
    }

    private fun showClearConfirmDialog() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("실험 기록 삭제")
            .setMessage("저장된 모든 음성 인식 기록을 정말 삭제하시겠습니까?\n이 작업은 되돌릴 수 없습니다.")
            .setPositiveButton("예 (삭제)") { _, _ ->
                dbHelper.deleteAllRecords()
                loadHistory()
                Toast.makeText(this, "기록이 모두 삭제되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("아니오", null)
            .show()
    }
}

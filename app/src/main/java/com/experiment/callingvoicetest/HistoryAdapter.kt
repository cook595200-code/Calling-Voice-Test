package com.experiment.callingvoicetest

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class HistoryAdapter(private var records: List<HistoryRecord>) :
    RecyclerView.Adapter<HistoryAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvStatus: TextView = view.findViewById(R.id.tvItemStatus)
        val tvTable: TextView = view.findViewById(R.id.tvItemTable)
        val tvDateTime: TextView = view.findViewById(R.id.tvItemDateTime)
        val tvText: TextView = view.findViewById(R.id.tvItemText)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val record = records[position]
        holder.tvTable.text = "테이블: ${record.tableNo}번"
        holder.tvDateTime.text = "${record.date} ${record.time}"
        holder.tvText.text = record.text
        holder.tvStatus.text = record.status

        // 성공/실패 여부에 따른 색상 테두리 및 텍스트 설정
        val context = holder.itemView.context
        if (record.status == "성공") {
            holder.tvStatus.setBackgroundResource(R.drawable.status_success_bg)
            holder.tvStatus.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            holder.tvStatus.setBackgroundResource(R.drawable.status_fail_bg)
            holder.tvStatus.setTextColor(ContextCompat.getColor(context, R.color.white))
        }
    }

    override fun getItemCount(): Int = records.size

    fun updateData(newRecords: List<HistoryRecord>) {
        records = newRecords
        notifyDataSetChanged()
    }
}

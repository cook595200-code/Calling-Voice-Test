package com.experiment.callingvoicetest

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class VoiceScriptAdapter(
    private var rules: List<LocalVoiceRule>,
    private val onSpeakClick: (LocalVoiceRule) -> Unit,
    private val onEditClick: (LocalVoiceRule) -> Unit,
    private val onDeleteClick: (LocalVoiceRule) -> Unit
) : RecyclerView.Adapter<VoiceScriptAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvRuleBadge: TextView = view.findViewById(R.id.tvRuleBadge)
        val tvRuleCategory: TextView = view.findViewById(R.id.tvRuleCategory)
        val tvTriggerPatterns: TextView = view.findViewById(R.id.tvTriggerPatterns)
        val tvPromptResponse: TextView = view.findViewById(R.id.tvPromptResponse)
        val tvExtraInfo: TextView = view.findViewById(R.id.tvExtraInfo)
        val btnSpeakRule: Button = view.findViewById(R.id.btnSpeakRule)
        val btnEditRule: Button = view.findViewById(R.id.btnEditRule)
        val btnDeleteRule: Button = view.findViewById(R.id.btnDeleteRule)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_voice_script, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val rule = rules[position]

        when (rule.actionType) {
            LocalVoiceRule.ACTION_CLARIFY -> {
                holder.tvRuleBadge.text = "되묻기"
                holder.tvRuleBadge.setTextColor(Color.parseColor("#FFEE58"))
            }
            LocalVoiceRule.ACTION_DIRECT_REPLY -> {
                holder.tvRuleBadge.text = "즉시안내"
                holder.tvRuleBadge.setTextColor(Color.parseColor("#81D4FA"))
            }
            else -> {
                holder.tvRuleBadge.text = "확인주문"
                holder.tvRuleBadge.setTextColor(Color.parseColor("#A5D6A7"))
            }
        }

        val itemLabel = if (rule.standardItem.isNotBlank()) " · ${rule.standardItem}" else ""
        holder.tvRuleCategory.text = "[${rule.category}]$itemLabel"
        holder.tvTriggerPatterns.text = "손님 말: ${rule.triggerPatterns}"

        val previewPrompt = VoiceScriptEngine.renderSpeech(rule.promptSpeech, 1, rule.unit)
        holder.tvPromptResponse.text = "태블릿 말: \"$previewPrompt\""

        val extraText = when (rule.actionType) {
            LocalVoiceRule.ACTION_CLARIFY -> "선택 후보: ${rule.clarifyOptions}"
            LocalVoiceRule.ACTION_CONFIRM -> {
                val completePreview = VoiceScriptEngine.renderSpeech(rule.completeSpeech, 1, rule.unit)
                if (completePreview.isNotBlank()) "승인 후 응답: \"$completePreview\"" else ""
            }
            else -> "로컬 안내 응답 (PC 전송 없음)"
        }
        if (extraText.isNotBlank()) {
            holder.tvExtraInfo.visibility = View.VISIBLE
            holder.tvExtraInfo.text = extraText
        } else {
            holder.tvExtraInfo.visibility = View.GONE
        }

        holder.btnSpeakRule.setOnClickListener { onSpeakClick(rule) }
        holder.btnEditRule.setOnClickListener { onEditClick(rule) }
        holder.btnDeleteRule.setOnClickListener { onDeleteClick(rule) }
    }

    override fun getItemCount(): Int = rules.size

    fun updateData(newRules: List<LocalVoiceRule>) {
        rules = newRules
        notifyDataSetChanged()
    }
}

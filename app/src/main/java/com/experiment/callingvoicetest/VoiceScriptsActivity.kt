package com.experiment.callingvoicetest

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale

class VoiceScriptsActivity : AppCompatActivity() {

    private lateinit var tvScriptsTitle: TextView
    private lateinit var etSearchScripts: EditText
    private lateinit var spinnerActionFilter: Spinner
    private lateinit var rvVoiceScripts: RecyclerView
    private lateinit var btnBack: ImageButton
    private lateinit var btnAddScript: Button
    private lateinit var btnResetDefault: Button

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var adapter: VoiceScriptAdapter
    private var allRules: List<LocalVoiceRule> = emptyList()
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private val filterOptions = listOf("전체 보기", "되묻기 (CLARIFY)", "확인주문 (CONFIRM)", "즉시안내 (DIRECT_REPLY)")
    private var currentFilterIndex = 0
    private var currentSearchQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice_scripts)

        dbHelper = DatabaseHelper(this)

        tvScriptsTitle = findViewById(R.id.tvScriptsTitle)
        etSearchScripts = findViewById(R.id.etSearchScripts)
        spinnerActionFilter = findViewById(R.id.spinnerActionFilter)
        rvVoiceScripts = findViewById(R.id.rvVoiceScripts)
        btnBack = findViewById(R.id.btnBack)
        btnAddScript = findViewById(R.id.btnAddScript)
        btnResetDefault = findViewById(R.id.btnResetDefault)

        rvVoiceScripts.layoutManager = LinearLayoutManager(this)
        adapter = VoiceScriptAdapter(
            emptyList(),
            onSpeakClick = { rule -> speakRulePreview(rule) },
            onEditClick = { rule -> showEditDialog(rule) },
            onDeleteClick = { rule -> confirmDeleteRule(rule) }
        )
        rvVoiceScripts.adapter = adapter

        initTts()
        setupFilters()
        loadRules()

        btnBack.setOnClickListener { finish() }
        btnAddScript.setOnClickListener { showEditDialog(null) }
        btnResetDefault.setOnClickListener { confirmResetDefaults() }
    }

    private fun initTts(enginePackage: String? = null) {
        tts?.shutdown()
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                var res = tts?.setLanguage(Locale.KOREA) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    res = tts?.setLanguage(Locale.KOREAN) ?: TextToSpeech.LANG_NOT_SUPPORTED
                }
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    if (enginePackage == null) {
                        initTts("com.google.android.tts")
                    } else {
                        isTtsReady = false
                    }
                } else {
                    isTtsReady = true
                }
            } else if (enginePackage == null) {
                initTts("com.google.android.tts")
            } else {
                isTtsReady = false
            }
        }
        tts = if (enginePackage != null) {
            TextToSpeech(this, listener, enginePackage)
        } else {
            TextToSpeech(this, listener)
        }
    }

    private fun setupFilters() {
        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, filterOptions)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerActionFilter.adapter = spinnerAdapter

        spinnerActionFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                (view as? TextView)?.setTextColor(getColor(R.color.white))
                currentFilterIndex = position
                applyFilter()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        etSearchScripts.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentSearchQuery = s?.toString()?.trim() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun loadRules() {
        allRules = dbHelper.getAllVoiceRules()
        applyFilter()
    }

    private fun applyFilter() {
        val byType = when (currentFilterIndex) {
            1 -> allRules.filter { it.actionType == LocalVoiceRule.ACTION_CLARIFY }
            2 -> allRules.filter { it.actionType == LocalVoiceRule.ACTION_CONFIRM }
            3 -> allRules.filter { it.actionType == LocalVoiceRule.ACTION_DIRECT_REPLY }
            else -> allRules
        }

        val filtered = if (currentSearchQuery.isEmpty()) {
            byType
        } else {
            val q = currentSearchQuery.lowercase(Locale.KOREA)
            byType.filter { rule ->
                rule.triggerPatterns.lowercase(Locale.KOREA).contains(q) ||
                    rule.promptSpeech.lowercase(Locale.KOREA).contains(q) ||
                    rule.standardItem.lowercase(Locale.KOREA).contains(q) ||
                    rule.category.lowercase(Locale.KOREA).contains(q)
            }
        }

        tvScriptsTitle.text = "로컬 음성 응대 사전 (${filtered.size} / 전체 ${allRules.size}개)"
        adapter.updateData(filtered)
    }

    private fun speakRulePreview(rule: LocalVoiceRule) {
        val sampleText = VoiceScriptEngine.renderSpeech(rule.promptSpeech, 1, rule.unit)
        if (isTtsReady) {
            tts?.speak(sampleText, TextToSpeech.QUEUE_FLUSH, null, "PREVIEW_${rule.id}")
            Toast.makeText(this, "🔊 \"$sampleText\"", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "음성 출력 준비 중: $sampleText", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showEditDialog(existing: LocalVoiceRule?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_voice_script_edit, null)
        val spAction = view.findViewById<Spinner>(R.id.spEditActionType)
        val etCategory = view.findViewById<EditText>(R.id.etEditCategory)
        val etTriggers = view.findViewById<EditText>(R.id.etEditTriggers)
        val etStandardItem = view.findViewById<EditText>(R.id.etEditStandardItem)
        val etClarifyOptions = view.findViewById<EditText>(R.id.etEditClarifyOptions)
        val etPromptSpeech = view.findViewById<EditText>(R.id.etEditPromptSpeech)
        val etCompleteSpeech = view.findViewById<EditText>(R.id.etEditCompleteSpeech)
        val etUnit = view.findViewById<EditText>(R.id.etEditUnit)

        val actionLabels = listOf("확인주문 (CONFIRM)", "되묻기 (CLARIFY)", "즉시안내 (DIRECT_REPLY)")
        val actionValues = listOf(LocalVoiceRule.ACTION_CONFIRM, LocalVoiceRule.ACTION_CLARIFY, LocalVoiceRule.ACTION_DIRECT_REPLY)
        spAction.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, actionLabels)

        if (existing != null) {
            val idx = actionValues.indexOf(existing.actionType).coerceAtLeast(0)
            spAction.setSelection(idx)
            etCategory.setText(existing.category)
            etTriggers.setText(existing.triggerPatterns)
            etStandardItem.setText(existing.standardItem)
            etClarifyOptions.setText(existing.clarifyOptions)
            etPromptSpeech.setText(existing.promptSpeech)
            etCompleteSpeech.setText(existing.completeSpeech)
            etUnit.setText(existing.unit)
        } else {
            etCategory.setText("사용자추가")
        }

        val title = if (existing == null) "새 손님 응대 문장 추가" else "응대 문장 수정"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(view)
            .setPositiveButton("저장") { _, _ ->
                val triggers = etTriggers.text.toString().trim()
                val prompt = etPromptSpeech.text.toString().trim()
                if (triggers.isEmpty() || prompt.isEmpty()) {
                    Toast.makeText(this, "손님 말과 태블릿 응답 문장은 필수입니다.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val rule = LocalVoiceRule(
                    id = existing?.id ?: 0,
                    category = etCategory.text.toString().trim().ifEmpty { "일반" },
                    actionType = actionValues[spAction.selectedItemPosition],
                    triggerPatterns = triggers,
                    standardItem = etStandardItem.text.toString().trim(),
                    clarifyOptions = etClarifyOptions.text.toString().trim(),
                    promptSpeech = prompt,
                    completeSpeech = etCompleteSpeech.text.toString().trim(),
                    unit = etUnit.text.toString().trim()
                )
                if (existing == null) {
                    dbHelper.insertVoiceRule(rule)
                    Toast.makeText(this, "새 응대 문장이 로컬에 저장되었습니다.", Toast.LENGTH_SHORT).show()
                } else {
                    dbHelper.updateVoiceRule(rule)
                    Toast.makeText(this, "응대 문장이 수정되었습니다.", Toast.LENGTH_SHORT).show()
                }
                loadRules()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun confirmDeleteRule(rule: LocalVoiceRule) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("응대 문장 삭제")
            .setMessage("'${rule.triggerPatterns}' 규칙을 삭제하시겠습니까?")
            .setPositiveButton("삭제") { _, _ ->
                dbHelper.deleteVoiceRule(rule.id)
                loadRules()
                Toast.makeText(this, "삭제되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun confirmResetDefaults() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("기본 110+ 문장 복원")
            .setMessage("로컬 음성 사전을 초기 110여 개 기본 문장으로 복원하시겠습니까?")
            .setPositiveButton("복원") { _, _ ->
                dbHelper.resetDefaultVoiceRules()
                loadRules()
                Toast.makeText(this, "기본 로컬 음성 사전이 복원되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        tts?.shutdown()
        tts = null
        dbHelper.close()
    }
}

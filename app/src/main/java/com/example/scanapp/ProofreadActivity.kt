package com.example.scanapp

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 文字重排校对界面：
 * 逐页展示 OCR 识别出的文字，用户可直接改错字、勾选手写行（保留原始笔迹）、
 * 开关红章，确认后渲染成干净的 A4 扫描页，全部完成后返回主界面统一导出。
 */
class ProofreadActivity : AppCompatActivity() {

    private lateinit var preview: ImageView
    private lateinit var pageLabel: TextView
    private lateinit var linesContainer: LinearLayout
    private lateinit var sealCheck: CheckBox
    private lateinit var btnDone: Button

    private val edits = ArrayList<EditText>()
    private val signatureChecks = ArrayList<CheckBox>()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val session = DocumentReconstructor.Session

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_proofread)

        preview = findViewById(R.id.proofPreview)
        pageLabel = findViewById(R.id.proofPageLabel)
        linesContainer = findViewById(R.id.proofLines)
        sealCheck = findViewById(R.id.proofSeal)
        btnDone = findViewById(R.id.proofDone)

        findViewById<Button>(R.id.proofRefresh).setOnClickListener { renderPreview() }
        btnDone.setOnClickListener { finishCurrentPage() }

        loadPage()
    }

    /** 载入当前页的可编辑行 */
    private fun loadPage() {
        val doc = session.documents.getOrNull(session.cursor) ?: return
        pageLabel.text = "第 ${session.cursor + 1} / ${session.documents.size} 页"
        linesContainer.removeAllViews()
        edits.clear()
        signatureChecks.clear()

        doc.lines.forEach { line ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val edit = EditText(this).apply {
                setText(line.text)
                textSize = 13f
                setTextColor(resources.getColor(R.color.text_main, null))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setBackgroundResource(R.drawable.bg_glass_button)
                setPadding(12, 10, 12, 10)
            }
            val chk = CheckBox(this).apply {
                isChecked = line.isSignature
                text = "手写"
                textSize = 11f
                setTextColor(resources.getColor(R.color.text_sub, null))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            row.addView(edit)
            row.addView(chk)
            linesContainer.addView(row)
            edits.add(edit)
            signatureChecks.add(chk)
        }
        renderPreview()
    }

    /** 把当前界面上的编辑同步回数据并重排预览 */
    private fun renderPreview() {
        val doc = session.documents.getOrNull(session.cursor) ?: return
        syncEdits(doc)
        scope.launch {
            val bmp = withContext(Dispatchers.Default) {
                DocumentReconstructor.render(doc, keepSeal = sealCheck.isChecked)
            }
            preview.setImageBitmap(bmp)
        }
    }

    private fun syncEdits(doc: DocumentReconstructor.Document) {
        val newText = StringBuilder()
        for (i in doc.lines.indices) {
            val t = edits.getOrNull(i)?.text?.toString() ?: doc.lines[i].text
            doc.lines[i].isSignature = signatureChecks.getOrNull(i)?.isChecked ?: doc.lines[i].isSignature
            if (i > 0) newText.append('\n')
            newText.append(t)
        }
        doc.editedText = newText.toString()
    }

    /** 完成本页：渲染入结果，进入下一页或全部结束 */
    private fun finishCurrentPage() {
        val doc = session.documents.getOrNull(session.cursor) ?: return
        syncEdits(doc)
        btnDone.isEnabled = false
        scope.launch {
            val bmp = withContext(Dispatchers.Default) {
                DocumentReconstructor.render(doc, keepSeal = sealCheck.isChecked)
            }
            session.outputs.add(bmp)
            session.cursor++
            if (session.cursor < session.documents.size) {
                btnDone.isEnabled = true
                loadPage()
            } else {
                setResult(RESULT_OK)
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}

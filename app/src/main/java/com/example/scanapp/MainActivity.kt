package com.example.scanapp

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var preview: ImageView
    private lateinit var emptyState: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var countLabel: TextView
    private lateinit var thumbList: LinearLayout
    private lateinit var btnSave: Button
    private lateinit var btnPdf: Button
    private lateinit var modeEnhance: Button
    private lateinit var modeOcr: Button

    /** 所有已处理完成的扫描件 */
    private val results = mutableListOf<Bitmap>()
    /** 当前大图预览的位置 */
    private var currentIndex = -1
    private var cameraUri: Uri? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // 拍照（单张）
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && cameraUri != null) processUris(listOf(cameraUri!!))
    }

    // 相册多选
    private val pickImages = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (!uris.isNullOrEmpty()) processUris(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        preview = findViewById(R.id.preview)
        emptyState = findViewById(R.id.emptyState)
        progress = findViewById(R.id.progress)
        countLabel = findViewById(R.id.countLabel)
        thumbList = findViewById(R.id.thumbList)
        btnSave = findViewById(R.id.btnSave)
        btnPdf = findViewById(R.id.btnPdf)
        modeEnhance = findViewById(R.id.modeEnhance)
        modeOcr = findViewById(R.id.modeOcr)

        modeEnhance.setOnClickListener { setOcrMode(false) }
        modeOcr.setOnClickListener { setOcrMode(true) }
        setOcrMode(false)

        findViewById<Button>(R.id.btnCamera).setOnClickListener {
            val file = File(cacheDir, "capture_${System.currentTimeMillis()}.jpg")
            cameraUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            takePicture.launch(cameraUri!!)
        }

        findViewById<Button>(R.id.btnGallery).setOnClickListener {
            pickImages.launch("image/*")
        }

        btnSave.setOnClickListener { saveCurrent() }
        btnPdf.setOnClickListener { exportPdf() }

        updateUI()
    }

    /** 切换处理模式：图像修复 / 文字重排 OCR */
    private fun setOcrMode(on: Boolean) {
        if (on) {
            modeOcr.setBackgroundResource(R.drawable.bg_mode_selected)
            modeOcr.setTextColor(resources.getColor(R.color.primary_btn_text, null))
            modeEnhance.setBackgroundResource(R.drawable.bg_glass_button)
            modeEnhance.setTextColor(resources.getColor(R.color.text_sub, null))
        } else {
            modeEnhance.setBackgroundResource(R.drawable.bg_mode_selected)
            modeEnhance.setTextColor(resources.getColor(R.color.primary_btn_text, null))
            modeOcr.setBackgroundResource(R.drawable.bg_glass_button)
            modeOcr.setTextColor(resources.getColor(R.color.text_sub, null))
        }
        isOcrMode = on
        val tip = if (on) "文字重排：识别文字重新打印到干净 A4，适合纯文字文档" else "图像修复：保留原件样貌，拉正去阴影"
        findViewById<TextView>(R.id.emptyTip).text = tip
    }

    private var isOcrMode = false

    // 校对完成后把 OCR 结果页接回主流程
    private val proofreadLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val pages = DocumentReconstructor.Session.outputs.toList()
            if (pages.isNotEmpty()) {
                results.addAll(pages)
                currentIndex = results.size - 1
                updateUI()
                Toast.makeText(this, "已添加 ${pages.size} 页文字重排件", Toast.LENGTH_SHORT).show()
            }
        }
        DocumentReconstructor.Session.reset()
    }

    /** 处理一批图片（拍照1张 / 多选N张），结果追加到 results */
    private fun processUris(uris: List<Uri>) {
        if (isOcrMode) {
            processOcrUris(uris)
            return
        }
        progress.visibility = ProgressBar.VISIBLE
        emptyState.visibility = LinearLayout.GONE
        scope.launch {
            val newBitmaps = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        val original = MediaStore.Images.Media.getBitmap(contentResolver, uri)
                        DocumentProcessor.process(original)
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            progress.visibility = ProgressBar.GONE
            if (newBitmaps.isEmpty()) {
                if (results.isEmpty()) emptyState.visibility = LinearLayout.VISIBLE
                Toast.makeText(this@MainActivity, R.string.toast_error, Toast.LENGTH_SHORT).show()
            } else {
                results.addAll(newBitmaps)
                currentIndex = results.size - 1
                updateUI()
                Toast.makeText(this@MainActivity, "已添加 ${newBitmaps.size} 张，共 ${results.size} 张", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** OCR 文字重排流程：几何拉正 -> 中文识别 -> 进入校对界面 */
    private fun processOcrUris(uris: List<Uri>) {
        progress.visibility = ProgressBar.VISIBLE
        emptyState.visibility = LinearLayout.GONE
        scope.launch {
            val docs = withContext(Dispatchers.IO) {
                val session = DocumentReconstructor.Session
                session.reset()
                uris.mapNotNull { uri ->
                    try {
                        val original = MediaStore.Images.Media.getBitmap(contentResolver, uri)
                        val rectified = DocumentProcessor.rectifyForOcr(original)
                        DocumentReconstructor.recognize(rectified)
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            progress.visibility = ProgressBar.GONE
            if (docs.isEmpty()) {
                if (results.isEmpty()) emptyState.visibility = LinearLayout.VISIBLE
                Toast.makeText(this@MainActivity, "文字识别失败，请换张更清晰的照片", Toast.LENGTH_LONG).show()
                return@launch
            }
            DocumentReconstructor.Session.documents.addAll(docs)
            proofreadLauncher.launch(Intent(this@MainActivity, ProofreadActivity::class.java))
        }
    }

    /** 刷新预览图、缩略图条、按钮状态 */
    private fun updateUI() {
        if (results.isEmpty()) {
            emptyState.visibility = LinearLayout.VISIBLE
            preview.setImageBitmap(null)
            countLabel.text = "已选 0 张"
            btnSave.isEnabled = false
            btnPdf.isEnabled = false
        } else {
            emptyState.visibility = LinearLayout.GONE
            if (currentIndex !in results.indices) currentIndex = results.lastIndex
            preview.setImageBitmap(results[currentIndex])
            countLabel.text = "已选 ${results.size} 张 · 第 ${currentIndex + 1} 张"
            btnSave.isEnabled = true
            btnPdf.isEnabled = true
        }
        // 重建缩略图列表
        thumbList.removeAllViews()
        results.forEachIndexed { index, bmp ->
            val thumb = ImageView(this).apply {
                val size = dpToPx(52)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    rightMargin = dpToPx(8)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(bmp)
                if (index == currentIndex) {
                    background = resources.getDrawable(R.drawable.bg_thumb_selected, null)
                    setPadding(2, 2, 2, 2)
                } else {
                    setBackgroundColor(Color.TRANSPARENT)
                }
                setOnClickListener {
                    currentIndex = index
                    updateUI()
                }
            }
            thumbList.addView(thumb)
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    /** 保存当前预览的图片到相册 */
    private fun saveCurrent() {
        val bitmap = results.getOrNull(currentIndex) ?: return
        scope.launch(Dispatchers.IO) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "扫描件_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val pendingValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    contentResolver.update(uri, pendingValues, null, null)
                }
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 把所有扫描件合并导出为一个多页 PDF，保存到公共「下载」目录 */
    private fun exportPdf() {
        if (results.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val doc = PdfDocument()
            try {
                results.forEachIndexed { index, bitmap ->
                    val pageInfo = PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, index + 1).create()
                    val page = doc.startPage(pageInfo)
                    page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                    doc.finishPage(page)
                }
                val pageCount = results.size
                val name = "扫描件_${pageCount}页_${System.currentTimeMillis()}.pdf"
                var savedUri: Uri? = null
                var savedFile: File? = null

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Android 10+：用 MediaStore 写入公共 Download，无需存储权限
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    savedUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("无法在下载目录创建文件")
                    contentResolver.openOutputStream(savedUri!!)?.use { doc.writeTo(it) }
                        ?: throw IllegalStateException("无法写入 PDF")
                    val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    contentResolver.update(savedUri!!, done, null, null)
                } else {
                    // Android 9 及以下：直接写公共 Download 目录（清单已声明 maxSdkVersion=28 权限）
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dir.exists()) dir.mkdirs()
                    savedFile = File(dir, name)
                    FileOutputStream(savedFile).use { doc.writeTo(it) }
                    savedUri = FileProvider.getUriForFile(
                        this@MainActivity, "$packageName.fileprovider", savedFile!!
                    )
                }
                doc.close()

                withContext(Dispatchers.Main) {
                    showPdfSavedDialog(savedUri, savedFile, name, pageCount)
                }
            } catch (e: Exception) {
                try { doc.close() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "PDF 导出失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 导出成功弹窗：告诉用户存到哪，并可打开 PDF / 跳到所在文件夹 */
    private fun showPdfSavedDialog(uri: Uri?, file: File?, name: String, pageCount: Int) {
        val location = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "手机存储的「下载 / Download」文件夹"
        } else {
            file?.parent ?: "手机存储的「下载 / Download」文件夹"
        }
        AlertDialog.Builder(this)
            .setTitle("✓ PDF 已保存（${pageCount} 页）")
            .setMessage("保存位置：$location\n文件名：$name\n\n可以在文件管理器的「下载」里找到它。")
            .setPositiveButton("打开文件所在位置") { _, _ -> openPdfLocation(uri) }
            .setNeutralButton("直接打开 PDF") { _, _ -> openPdf(uri) }
            .setNegativeButton("知道了", null)
            .setCancelable(true)
            .show()
    }

    /** 尝试打开文件管理器并定位到下载目录；失败则退化为系统目录选择器 */
    private fun openPdfLocation(uri: Uri?) {
        // 方案1：系统 DocumentsUI 的下载目录（原生 Android 上可直接跳转）
        val downloadDir = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload")
        val dirIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(downloadDir, "vnd.android.document/directory")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(dirIntent)
            return
        } catch (_: Exception) {}

        // 方案2：打开系统目录树，让用户自己进「下载」
        try {
            startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
        } catch (_: Exception) {
            // 方案3：实在没有文件管理器，至少尝试打开 PDF 本身
            openPdf(uri)
        }
    }

    /** 用系统里已安装的阅读器打开导出的 PDF */
    private fun openPdf(uri: Uri?) {
        if (uri == null) {
            Toast.makeText(this, "无法打开，请到「下载」文件夹手动查看", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "没有安装可以打开 PDF 的应用", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "打开失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}

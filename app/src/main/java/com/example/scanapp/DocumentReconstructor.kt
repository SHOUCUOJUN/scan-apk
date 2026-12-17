package com.example.scanapp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/**
 * OCR 文字重排引擎
 *
 * 与 DocumentProcessor（图像修复路线）并列，不覆盖它。
 * 思路：把文字识别出来，重新"打印"到一张干净的 A4 白纸上——
 *   ① 几何拉正后的彩色图交给 ML Kit 中文离线 OCR，拿到每行文字和坐标；
 *   ② 红色像素（印章）用颜色分割抠成透明图层，原位置贴回；
 *   ③ 手写签名等深色图形由用户在校对界面标记，按原位置裁剪贴回；
 *   ④ 文字按原版面坐标重排到 A4，用统一字体渲染。
 *
 * 全部在本机完成：ML Kit 用 bundled 中文模型，模型随 APK 打包，不联网、不上传。
 */
object DocumentReconstructor {

    /** 一行 OCR 结果。isSignature=true 表示这行按原图图像贴回（保留手写原样） */
    data class OcrLine(
        val text: String,
        val box: Rect,
        val confidence: Float,
        var isSignature: Boolean = false
    )

    /** 一个文档页面的完整重排数据 */
    data class Document(
        val rectified: Bitmap,          // 拉正后的彩色图（抠章、裁签名用）
        val lines: List<OcrLine>,
        val sealBitmap: Bitmap?,        // 红章透明图层
        val sealBox: RectF?,            // 红章在原图中的位置
        var editedText: String          // 校对后的文字（每行以 \n 分隔）
    ) {
        init {
            if (editedText.isEmpty()) editedText = lines.joinToString("\n") { it.text }
        }
    }

    // 中文识别器：bundled 离线，同时认中文和英文
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /** OCR 识别入口：输入拉正后的彩色图，输出可校对的重排数据 */
    fun recognize(rectified: Bitmap): Document {
        val image = InputImage.fromBitmap(rectified, 0)
        val result = Tasks.await(recognizer.process(image))

        val lines = ArrayList<OcrLine>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                if (box.width() < 4 || box.height() < 4) continue
                lines.add(
                    OcrLine(
                        text = line.text,
                        box = box,
                        confidence = line.confidence,
                        // 低置信度 + 短行，大概率是手写签名，默认标记为待确认
                        isSignature = line.confidence < 0.55f && line.text.length <= 8
                    )
                )
            }
        }
        // 按版面从上到下、从左到右排序
        lines.sortWith(
            compareBy<OcrLine> { it.box.top / 24 }.thenBy { it.box.left }
        )

        val seal = extractSeal(rectified)
        val text = lines.joinToString("\n") { it.text }
        return Document(rectified, lines, seal.first, seal.second, text)
    }

    /**
     * 红色印章抠图：R 明显大于 G/B 的像素判为朱红印泥。
     * alpha 用 R-max(G,B) 做渐变，保留抗锯齿边缘，避免硬边白圈。
     */
    private fun extractSeal(src: Bitmap): Pair<Bitmap?, RectF?> {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val strength = r - maxOf(g, b)
                if (r > 100 && strength > 30) {
                    val alpha = minOf(255, strength * 4)
                    out[y * w + x] = (alpha shl 24) or (r shl 16) or (g shl 8) or b
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return Pair(null, null)
        // 太小的一块不算章（可能是红笔划线或噪点）
        if ((maxX - minX) < (w * 0.03f) || (maxY - minY) < (h * 0.015f)) {
            return Pair(null, null)
        }
        val sealBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sealBmp.setPixels(out, 0, w, 0, 0, w, h)
        return Pair(sealBmp, RectF(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat()))
    }

    /**
     * 把校对后的文字重排渲染到 A4 白纸。
     * @param doc      OCR 数据
     * @param edited  校对后的全文（每行一段），null 表示用原始识别文本
     * @param keepSeal 是否贴回红章
     * @param outW     输出宽度，默认 1240（150dpi A4 宽）
     */
    fun render(
        doc: Document,
        edited: String? = null,
        keepSeal: Boolean = true,
        outW: Int = 1240,
        outH: Int = 1754
    ): Bitmap {
        val src = doc.rectified
        val page = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(Color.WHITE)

        // 原图等比缩放、居中放进 A4，四周留白
        val margin = (outW * 0.075f).toInt()
        val availW = outW - margin * 2
        val availH = outH - margin * 2
        val scale = minOf(availW.toFloat() / src.width, availH.toFloat() / src.height)
        val drawW = src.width * scale
        val drawH = src.height * scale
        val offsetX = (outW - drawW) / 2f
        val offsetY = (outH - drawH) / 2f

        val editedLines = (edited ?: doc.editedText).split("\n")

        // 先贴签名图像（用户标记的行按原图裁剪，保留手写笔迹）
        val paintImg = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in doc.lines.indices) {
            val line = doc.lines[i]
            if (!line.isSignature) continue
            val b = line.box
            val pad = 6
            val cropRect = Rect(
                maxOf(0, b.left - pad), maxOf(0, b.top - pad),
                minOf(src.width, b.right + pad), minOf(src.height, b.bottom + pad)
            )
            if (cropRect.width() <= 0 || cropRect.height() <= 0) continue
            val crop = Bitmap.createBitmap(src, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
            val dst = RectF(
                offsetX + cropRect.left * scale,
                offsetY + cropRect.top * scale,
                offsetX + cropRect.right * scale,
                offsetY + cropRect.bottom * scale
            )
            canvas.drawBitmap(crop, null, dst, paintImg)
        }

        // 再贴红章透明图层
        if (keepSeal && doc.sealBitmap != null && doc.sealBox != null) {
            val dst = RectF(
                offsetX + doc.sealBox!!.left * scale,
                offsetY + doc.sealBox!!.top * scale,
                offsetX + doc.sealBox!!.right * scale,
                offsetY + doc.sealBox!!.bottom * scale
            )
            canvas.drawBitmap(doc.sealBitmap!!, null, dst, paintImg)
        }

        // 用统一字体把文字重新"打印"上去
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 24, 26)
            isFakeBoldText = true
            textAlign = Paint.Align.LEFT
        }
        for (i in doc.lines.indices) {
            val line = doc.lines[i]
            if (line.isSignature) continue
            val text = editedLines.getOrNull(i) ?: line.text
            if (text.isBlank()) continue
            val boxH = maxOf(line.box.height(), 18)
            textPaint.textSize = (boxH * scale * 0.92f).coerceIn(14f, 72f)
            val x = offsetX + line.box.left * scale
            val y = offsetY + line.box.bottom * scale - textPaint.descent()
            canvas.drawText(text, x, y.coerceAtMost(outH - margin.toFloat()), textPaint)
        }

        return page
    }

    /** 校对会话：在 Activity 之间传递待校对的多页文档与生成结果（同进程内存，不落盘） */
    object Session {
        val documents = ArrayList<Document>()
        val outputs = ArrayList<Bitmap>()
        var cursor = 0

        fun reset() {
            documents.clear()
            outputs.clear()
            cursor = 0
        }
    }
}

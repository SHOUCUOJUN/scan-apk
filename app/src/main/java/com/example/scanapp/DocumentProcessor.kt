package com.example.scanapp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PointF
import kotlin.math.*

/**
 * 文档扫描图像处理引擎
 * 全部在本地内存完成，不联网、不上传。
 * 流程：灰度 -> Sobel 边缘 -> 纸张倾斜四角定位 -> 透视拉正 -> 图像增强(去阴影+二值化)
 */
object DocumentProcessor {

    data class Quad(val tl: PointF, val tr: PointF, val br: PointF, val bl: PointF)

    /**
     * OCR 重排专用：只做几何拉正（透视 + 方向 + 小角度），不做二值化，保留彩色。
     * 这样红章、手写签名、表格线等颜色/图形信息还能被后续分离出来。
     */
    fun rectifyForOcr(source: Bitmap): Bitmap {
        var scaled = scaleDown(source, 1600f)
        val quad = detectDocumentQuad(scaled)
        scaled = perspectiveTransform(scaled, quad)
        val rotation = detectRotation(scaled)
        if (rotation != 0) scaled = rotateBitmap(scaled, rotation)
        scaled = deskewSmallAngle(scaled)
        return scaled
    }

    /**
     * 主入口：输入原图，输出拉正+增强后的扫描件
     */
    fun process(source: Bitmap): Bitmap {
        var scaled = scaleDown(source, 1600f)
        // ① 斜拍透视拉正：检测纸张真实倾斜四角，映射为矩形，文字回到横平竖直
        val quad = detectDocumentQuad(scaled)
        scaled = perspectiveTransform(scaled, quad)
        // ② 方向修正：拉正后文字已水平，再判断文档是否整体横躺（90/270）
        val rotation = detectRotation(scaled)
        if (rotation != 0) scaled = rotateBitmap(scaled, rotation)
        // ③ 小角度拉正：修正手机轻微倾斜造成的 1~10 度文字歪斜（投影剖面法）
        scaled = deskewSmallAngle(scaled)
        // ④ 去阴影 + 二值化
        return enhance(scaled)
    }

    /**
     * 小角度拉正（deskew）：手机轻微倾斜会让文字行歪 1~10 度，
     * 透视变换只处理梯形、方向检测只处理 90/270，都不覆盖这种小角度。
     *
     * 用投影剖面法：在小尺寸灰度图上，把候选角度 [-10,10] 每 0.5 度逐一旋转，
     * 计算「行投影方差」——文字行越水平，投影的明暗起伏越大、方差越高；
     * 取方差最大的角度作为真实倾角，再对全图做同样旋转拉平。
     */
    private fun deskewSmallAngle(src: Bitmap): Bitmap {
        val sample = scaleDown(src, 500f)
        val sw = sample.width
        val sh = sample.height
        val sg = toGray(sample)
        val cxS = sw / 2f
        val cyS = sh / 2f

        var bestAngle = 0.0
        var bestVar = -1.0
        val y0 = (sh * 0.10).toInt()
        val y1 = (sh * 0.90).toInt()
        for (step in -20..20) {
            val angle = step * 0.5
            val rad = Math.toRadians(angle)
            val c = cos(rad).toFloat()
            val s = sin(rad).toFloat()
            // 行投影：统计每行黑像素数
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            for (y in y0 until y1) {
                var cnt = 0
                for (x in 0 until sw step 2) {
                    val dx = x - cxS
                    val dy = y - cyS
                    val sx = (cxS + c * dx - s * dy).toInt()
                    val sy = (cyS + s * dx + c * dy).toInt()
                    if (sx in 0 until sw && sy in 0 until sh && sg[sy * sw + sx] < 128) cnt++
                }
                sum += cnt
                sumSq += cnt.toDouble() * cnt
                n++
            }
            if (n == 0) continue
            val variance = sumSq / n - (sum / n) * (sum / n)
            if (variance > bestVar) {
                bestVar = variance
                bestAngle = angle
            }
        }
        // 倾角太小不必旋转（避免无谓的插值损失）
        if (abs(bestAngle) < 0.75) return src

        // 对全图应用同样的旋转采样
        val w = src.width
        val h = src.height
        val g = toGray(src)
        val out = IntArray(w * h)
        val rad = Math.toRadians(bestAngle)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val cx = w / 2f
        val cy = h / 2f
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - cx
                val dy = y - cy
                val sx = (cx + c * dx - s * dy).toInt()
                val sy = (cy + s * dx + c * dy).toInt()
                out[y * w + x] = if (sx in 0 until w && sy in 0 until sh) {
                    Color.rgb(g[sy * w + sx], g[sy * w + sx], g[sy * w + sx])
                } else Color.WHITE
            }
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        return result
    }

    /**
     * 方向检测：文档被整体旋转 0 / 90 / 270 度（横躺/倒立）。
     * 文字行近似水平，水平边缘投影起伏大；旋转 90 后起伏特征互换。
     */
    private fun detectRotation(src: Bitmap): Int {
        val w = src.width
        val h = src.height
        val gray = toGray(src)
        val projH = IntArray(h - 1)
        for (y in 0 until h - 1) {
            var s = 0
            for (x in 0 until w step 3) s += abs(gray[(y + 1) * w + x] - gray[y * w + x])
            projH[y] = s / (w / 3 + 1)
        }
        val projV = IntArray(w - 1)
        for (x in 0 until w - 1) {
            var s = 0
            for (y in 0 until h step 3) s += abs(gray[y * w + x + 1] - gray[y * w + x])
            projV[x] = s / (h / 3 + 1)
        }
        fun fluctuation(p: IntArray): Double {
            if (p.isEmpty()) return 0.0
            val mean = p.average()
            if (mean <= 0) return 0.0
            val variance = p.sumOf { (it - mean) * (it - mean) } / p.size
            return sqrt(variance) / mean
        }
        val fH = fluctuation(projH)
        val fV = fluctuation(projV)
        val needQuarter = fV > fH * 1.25
        val portrait = h > w
        return when {
            needQuarter && portrait -> 90
            needQuarter && !portrait -> 270
            else -> 0
        }
    }

    /** 顺时针旋转 bitmap */
    private fun rotateBitmap(src: Bitmap, degrees: Int): Bitmap {
        val matrix = Matrix()
        matrix.postRotate(degrees.toFloat())
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    /** 等比缩小到最大边长 maxSide */
    private fun scaleDown(src: Bitmap, maxSide: Float): Bitmap {
        val w = src.width
        val h = src.height
        val ratio = minOf(maxSide / w, maxSide / h, 1f)
        if (ratio >= 1f) return src.copy(Bitmap.Config.ARGB_8888, false)
        val nw = (w * ratio).toInt()
        val nh = (h * ratio).toInt()
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    /** 灰度化 */
    private fun toGray(src: Bitmap): IntArray {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val r = Color.red(pixels[i])
            val g = Color.green(pixels[i])
            val b = Color.blue(pixels[i])
            gray[i] = (r * 0.299 + g * 0.587 + b * 0.114).toInt()
        }
        return gray
    }

    /**
     * 纸张真实倾斜四角定位（斜拍拉正的核心）
     *
     * 1) Sobel 得到每个边缘点的梯度方向（= 边缘法线方向）
     * 2) 梯度方向对 90° 取模做直方图，峰值即纸张边相对画面的倾角 alpha
     * 3) 把所有强边缘点投影到 alpha 的两条正交法线轴上
     * 4) 每条轴上找投影双峰 = 两条平行边的位置，四条边求交点 = 四个真实角点
     * 找不到可靠边时回退为轴对齐内缩框
     */
    private fun detectDocumentQuad(src: Bitmap): Quad {
        val w = src.width
        val h = src.height
        val gray = toGray(src)

        // Sobel 边缘强度 + 梯度方向
        val gxArr = IntArray(w * h)
        val gyArr = IntArray(w * h)
        val edge = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = -gray[i - w - 1] + gray[i - w + 1] -
                        2 * gray[i - 1] + 2 * gray[i + 1] -
                        gray[i + w - 1] + gray[i + w + 1]
                val gy = -gray[i - w - 1] - 2 * gray[i - w] - gray[i - w + 1] +
                        gray[i + w - 1] + 2 * gray[i + w] + gray[i + w + 1]
                gxArr[i] = gx
                gyArr[i] = gy
                edge[i] = minOf(255, sqrt((gx * gx + gy * gy).toDouble()).toInt() / 4)
            }
        }

        // 采样强边缘点
        val threshold = 40
        val stride = maxOf(1, minOf(w, h) / 400)
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val angs = ArrayList<Float>()
        for (y in stride until h - stride step stride) {
            for (x in stride until w - stride step stride) {
                val i = y * w + x
                if (edge[i] > threshold) {
                    xs.add(x.toFloat())
                    ys.add(y.toFloat())
                    var a = Math.toDegrees(atan2(gyArr[i].toDouble(), gxArr[i].toDouble())).toFloat() % 90f
                    if (a >= 45f) a -= 90f
                    if (a < -45f) a += 90f
                    angs.add(a)
                }
            }
        }
        if (xs.size < 50) return axisAlignedQuad(w, h, edge)

        // 主倾角 alpha：梯度角(mod 90) 直方图峰值 + 邻域加权
        val angleBins = IntArray(90)
        for (a in angs) {
            var idx = (a + 45f).toInt()
            angleBins[idx.coerceIn(0, 89)]++
        }
        var best = 0
        for (i in 1 until 90) if (angleBins[i] > angleBins[best]) best = i
        var sc = 0.0
        var ss = 0.0
        var sw = 0.0
        for (d in -3..3) {
            val i = best + d
            if (i in 0..89) {
                val rad = Math.toRadians(i - 45 + 0.5)
                val wt = angleBins[i].toDouble()
                sc += wt * cos(rad)
                ss += wt * sin(rad)
                sw += wt
            }
        }
        if (sw == 0.0) return axisAlignedQuad(w, h, edge)
        val alpha = atan2(ss, sc).toFloat()
        val sa = sin(alpha)
        val ca = cos(alpha)

        // 投影到两条正交法线轴
        val diag = sqrt((w * w + h * h).toDouble()).toFloat()
        val projA = FloatArray(xs.size)
        val projB = FloatArray(xs.size)
        for (k in xs.indices) {
            projA[k] = -sa * xs[k] + ca * ys[k]
            projB[k] = ca * xs[k] + sa * ys[k]
        }
        val linesA = findTwoPeaks(projA, diag) ?: return axisAlignedQuad(w, h, edge)
        val linesB = findTwoPeaks(projB, diag) ?: return axisAlignedQuad(w, h, edge)

        fun corner(pa: Float, pb: Float): PointF =
            PointF(pb * ca - pa * sa, pb * sa + pa * ca)

        val q = Quad(
            corner(linesA.first, linesB.first),
            corner(linesA.first, linesB.second),
            corner(linesA.second, linesB.second),
            corner(linesA.second, linesB.first)
        )

        // 合理性校验：面积够大、四角不超出画面太多
        val area = (abs(cross(q.tl, q.tr, q.br) + cross(q.tl, q.br, q.bl)) / 2f).toFloat()
        val inRange = listOf(q.tl, q.tr, q.br, q.bl).all {
            it.x > -w * 0.15f && it.x < w * 1.15f && it.y > -h * 0.15f && it.y < h * 1.15f
        }
        if (area < w * h * 0.18f || !inRange) return axisAlignedQuad(w, h, edge)
        return q
    }

    private fun cross(a: PointF, b: PointF, c: PointF): Double =
        ((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)).toDouble()

    /** 在一维投影上找两个相距较远的峰值位置 */
    private fun findTwoPeaks(proj: FloatArray, range: Float, binCount: Int = 120): Pair<Float, Float>? {
        val hist = IntArray(binCount)
        for (p in proj) {
            val idx = (((p + range / 2f) / range) * binCount).toInt().coerceIn(0, binCount - 1)
            hist[idx]++
        }
        val smooth = IntArray(binCount)
        for (i in 0 until binCount) {
            var s = 0
            for (d in -2..2) {
                val j = i + d
                if (j in 0 until binCount) s += hist[j]
            }
            smooth[i] = s
        }
        var maxV = 0
        for (v in smooth) maxV = maxOf(maxV, v)
        val minPeak = maxOf(4, (maxV * 0.22).toInt())
        var i1 = -1
        for (i in 0 until binCount) if (smooth[i] >= minPeak && (i1 < 0 || smooth[i] > smooth[i1])) i1 = i
        if (i1 < 0) return null
        val sep = (binCount * 0.28).toInt()
        var i2 = -1
        for (i in 0 until binCount) {
            if (abs(i - i1) < sep) continue
            if (smooth[i] >= minPeak && (i2 < 0 || smooth[i] > smooth[i2])) i2 = i
        }
        if (i2 < 0) return null
        fun center(i: Int): Float {
            var sw = 0f
            var sp = 0f
            for (d in -2..2) {
                val j = i + d
                if (j in 0 until binCount) {
                    val ww = hist[j].toFloat()
                    sw += ww
                    sp += ww * (((j + 0.5f) / binCount) * range - range / 2f)
                }
            }
            return if (sw > 0f) sp / sw else ((i + 0.5f) / binCount) * range - range / 2f
        }
        var a = center(i1)
        var b = center(i2)
        if (a > b) { val t = a; a = b; b = t }
        return Pair(a, b)
    }

    /** 回退：轴对齐边界框（原简化逻辑） */
    private fun axisAlignedQuad(w: Int, h: Int, edge: IntArray): Quad {
        val threshold = 28
        val colSum = IntArray(w)
        val rowSum = IntArray(h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (edge[y * w + x] > threshold) {
                    colSum[x]++
                    rowSum[y]++
                }
            }
        }
        val margin = (minOf(w, h) * 0.06f).toInt().coerceAtLeast(4)
        val left = findPeak(colSum, 0, w / 2, margin)
        val right = findPeak(colSum, w / 2, w, margin, fromEnd = true)
        val top = findPeak(rowSum, 0, h / 2, margin)
        val bottom = findPeak(rowSum, h / 2, h, margin, fromEnd = true)
        var l = left.coerceIn(0, w / 2 - 1)
        var r = right.coerceIn(w / 2 + 1, w - 1)
        var t = top.coerceIn(0, h / 2 - 1)
        var b = bottom.coerceIn(h / 2 + 1, h - 1)
        if (r - l < w * 0.4f) { l = (w * 0.06f).toInt(); r = (w * 0.94f).toInt() }
        if (b - t < h * 0.4f) { t = (h * 0.06f).toInt(); b = (h * 0.94f).toInt() }
        return Quad(
            PointF(l.toFloat(), t.toFloat()),
            PointF(r.toFloat(), t.toFloat()),
            PointF(r.toFloat(), b.toFloat()),
            PointF(l.toFloat(), b.toFloat())
        )
    }

    /** 在 [from, to) 区间找投影最大值位置 */
    private fun findPeak(arr: IntArray, from: Int, to: Int, margin: Int, fromEnd: Boolean = false): Int {
        val start = maxOf(from + margin, 0)
        val end = minOf(to - margin, arr.size - 1)
        if (start >= end) return (from + to) / 2
        var best = if (fromEnd) end else start
        var bestVal = -1
        if (fromEnd) {
            for (i in end downTo start) if (arr[i] > bestVal) { bestVal = arr[i]; best = i }
        } else {
            for (i in start until end) if (arr[i] > bestVal) { bestVal = arr[i]; best = i }
        }
        return if (bestVal <= 0) (from + to) / 2 else best
    }

    /** 透视变换：把检测到的四边形映射为矩形，斜拍文字拉回横平竖直 */
    private fun perspectiveTransform(src: Bitmap, q: Quad): Bitmap {
        val w = src.width
        val h = src.height
        val srcPts = floatArrayOf(
            q.tl.x, q.tl.y, q.tr.x, q.tr.y, q.br.x, q.br.y, q.bl.x, q.bl.y
        )
        val topW = dist(q.tl, q.tr)
        val botW = dist(q.bl, q.br)
        val leftH = dist(q.tl, q.bl)
        val rightH = dist(q.tr, q.br)
        val outW = ((topW + botW) / 2).toInt().coerceIn(1, w * 2)
        val outH = ((leftH + rightH) / 2).toInt().coerceIn(1, h * 2)
        val dstPts = floatArrayOf(
            0f, 0f, outW.toFloat(), 0f, outW.toFloat(), outH.toFloat(), 0f, outH.toFloat()
        )
        val matrix = Matrix()
        matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        return Bitmap.createBitmap(src, 0, 0, w, h, matrix, true)
    }

    private fun dist(a: PointF, b: PointF): Float =
        sqrt((a.x - b.x).toDouble().pow(2) + (a.y - b.y).toDouble().pow(2)).toFloat()

    /**
     * 图像增强：先去阴影（背景归一化），再全局 Otsu 二值化。
     * 旧算法直接对带阴影的图做局部二值化，阴影区整体偏暗 -> 局部均值也低 -> 白纸被误判成黑点。
     * 新算法：
     *  ① 用大窗口局部"高分位亮度"估计该处白纸应有的亮度（背景面），阴影处背景亮、文字处不受影响
     *  ② 原图 / 背景 * 255 得到光照均匀的图（阴影被提亮）
     *  ③ 对均匀图做 Otsu 全局阈值 -> 黑白清晰且阴影边缘不炸噪点
     */
    private fun enhance(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val gray = toGray(src)

        // ① 估计背景亮度面：大窗口内取偏高的灰度值（近似"白纸基准"）
        // 用积分图 + 分块最大值：先算粗网格的块最大值，再双线性插值回全分辨率
        val grid = maxOf(8, minOf(w, h) / 40)   // 块大小
        val gw = (w + grid - 1) / grid + 1
        val gh = (h + grid - 1) / grid + 1
        val bgGrid = IntArray(gw * gh)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                val x0 = maxOf(0, gx * grid - grid / 2)
                val x1 = minOf(w - 1, gx * grid + grid / 2)
                val y0 = maxOf(0, gy * grid - grid / 2)
                val y1 = minOf(h - 1, gy * grid + grid / 2)
                var maxV = 0
                // 块内取样求高分位（取样本中的较大值，避开文字干扰）
                val stepSample = maxOf(1, grid / 6)
                for (yy in y0..y1 step stepSample) {
                    for (xx in x0..x1 step stepSample) {
                        val v = gray[yy * w + xx]
                        if (v > maxV) maxV = v
                    }
                }
                bgGrid[gy * gw + gx] = maxV
            }
        }

        // ② 双线性插值背景面 + 归一化，得到去阴影灰度图
        val norm = IntArray(w * h)
        for (y in 0 until h) {
            val fy = y.toFloat() / grid
            val gy0 = minOf(gh - 1, fy.toInt())
            val gy1 = minOf(gh - 1, gy0 + 1)
            val ty = fy - gy0
            for (x in 0 until w) {
                val fx = x.toFloat() / grid
                val gx0 = minOf(gw - 1, fx.toInt())
                val gx1 = minOf(gw - 1, gx0 + 1)
                val tx = fx - gx0
                val bg = bgGrid[gy0 * gw + gx0] * (1 - tx) * (1 - ty) +
                         bgGrid[gy0 * gw + gx1] * tx * (1 - ty) +
                         bgGrid[gy1 * gw + gx0] * (1 - tx) * ty +
                         bgGrid[gy1 * gw + gx1] * tx * ty
                val bgv = maxOf(60f, bg)
                val nv = (gray[y * w + x] / bgv * 255f).toInt().coerceIn(0, 255)
                norm[y * w + x] = nv
            }
        }

        // ③ Otsu 全局阈值
        val hist = IntArray(256)
        for (v in norm) hist[v]++
        val total = norm.size
        var sumAll = 0L
        for (t in 0 until 256) sumAll += t.toLong() * hist[t]
        var sumB = 0L
        var wB = 0L
        var maxVar = -1.0
        var threshold = 140
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0L) continue
            val wF = total - wB
            if (wF == 0L) break
            sumB += t.toLong() * hist[t]
            val mB = sumB.toDouble() / wB
            val mF = (sumAll - sumB).toDouble() / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) { maxVar = between; threshold = t }
        }

        // ④ 生成二值图（1=黑, 0=白）
        val bin = ByteArray(w * h)
        for (i in norm.indices) bin[i] = if (norm[i] > threshold) 0 else 1

        // ⑤ 连通域去噪：抹掉面积小于 minArea 的孤立黑点（纸张底纹/噪点），保留文字笔画
        removeSmallComponents(bin, w, h, minArea = 8)

        val out = IntArray(w * h)
        for (i in bin.indices) {
            val v = if (bin[i] == 1.toByte()) 0 else 255
            out[i] = Color.rgb(v, v, v)
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        return result
    }

    /**
     * 连通域去噪：8 邻域标记所有黑点连通域，面积 < minArea 的抹成白色。
     * 文字笔画通常连通且面积较大，纸张底纹噪点是孤立小点，据此分离。
     */
    private fun removeSmallComponents(bin: ByteArray, w: Int, h: Int, minArea: Int) {
        val visited = BooleanArray(w * h)
        val stack = IntArray(w * h)
        for (i in bin.indices) {
            if (bin[i] != 1.toByte() || visited[i]) continue
            var sp = 0
            stack[sp++] = i
            visited[i] = true
            val comp = ArrayList<Int>()
            while (sp > 0) {
                val p = stack[--sp]
                comp.add(p)
                val px = p % w
                val py = p / w
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = px + dx
                        val ny = py + dy
                        if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue
                        val np = ny * w + nx
                        if (bin[np] == 1.toByte() && !visited[np]) {
                            visited[np] = true
                            stack[sp++] = np
                        }
                    }
                }
            }
            if (comp.size < minArea) {
                for (p in comp) bin[p] = 0
            }
        }
    }
}

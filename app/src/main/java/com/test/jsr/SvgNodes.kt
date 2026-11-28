package com.test.jsr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Локальная сборка (GT-P7510): нативный рендер ноды `svg` контракта.
 *
 * Виджеты-примеры используют подмножество SVG (иконки 24×24 в стиле lucide):
 * корневые атрибуты fill/stroke/stroke-width/stroke-linecap/stroke-linejoin,
 * элементы path (MmLlHhVvCcSsQqTtAaZz), circle, ellipse, line, rect,
 * polyline, polygon. Этого достаточно, чтобы [svg]-fallback-карточки
 * превратились в настоящие иконки. Полный SVG-парсер — не цель.
 */
class SvgView(context: Context) : View(context) {
    private data class Shape(
        val path: Path,
        val fill: Int?,          // null = fill не задан (для иконок = не красим)
        val fillNone: Boolean,   // явный fill="none"
        val stroke: Int?,
        val strokeNone: Boolean,
        val strokeWidth: Float?,
        val strokeCap: Paint.Cap?,
        val strokeJoin: Paint.Join?,
        val opacity: Float,
    )

    private var shapes: List<Shape> = emptyList()
    private var vbX = 0f; private var vbY = 0f; private var vbW = 24f; private var vbH = 24f
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    fun load(data: String) {
                val root = Regex("<svg\\b[^>]*>").find(data)?.value ?: return
        fun attr(src: String, name: String): String? =
            Regex("$name\\s*=\\s*\"([^\"]*)\"|$name\\s*=\\s*'([^']*)'").find(src)
                ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        attr(root, "viewBox")?.split(Regex("[\\s,]+"))?.takeIf { it.size >= 4 }?.let {
            vbX = it[0].toFloatOrNull() ?: 0f; vbY = it[1].toFloatOrNull() ?: 0f
            vbW = it[2].toFloatOrNull() ?: 24f; vbH = it[3].toFloatOrNull() ?: 24f
        }
        if (vbW <= 0 || vbH <= 0) { vbW = 24f; vbH = 24f }
        val rootFill = attr(root, "fill")
        val rootStroke = attr(root, "stroke")
        val rootWidth = attr(root, "stroke-width")?.toFloatOrNull()
        val rootCap = capOf(attr(root, "stroke-linecap"))
        val rootJoin = joinOf(attr(root, "stroke-linejoin"))
        val rootOpacity = attr(root, "opacity")?.toFloatOrNull() ?: 1f

        val tag = Regex("<(path|circle|ellipse|line|rect|polyline|polygon)\\b([^>]*?)/?>")
        val out = ArrayList<Shape>()
        for (m in tag.findAll(data)) {
            val a = m.groupValues[2]
            val d = when (m.groupValues[1]) {
                "path" -> attr(a, "d")?.let { pathData(it) }
                "circle" -> circlePath(
                    attr(a, "cx")?.toFloatOrNull() ?: 0f, attr(a, "cy")?.toFloatOrNull() ?: 0f,
                    attr(a, "r")?.toFloatOrNull() ?: 0f)
                "ellipse" -> {
                    val rx = attr(a, "rx")?.toFloatOrNull() ?: 0f
                    val ry = attr(a, "ry")?.toFloatOrNull() ?: 0f
                    val cx = attr(a, "cx")?.toFloatOrNull() ?: 0f
                    val cy = attr(a, "cy")?.toFloatOrNull() ?: 0f
                    if (rx > 0 && ry > 0) Path().apply { addOval(cx - rx, cy - ry, cx + rx, cy + ry, Path.Direction.CW) } else null
                }
                "line" -> Path().apply {
                    moveTo(attr(a, "x1")?.toFloatOrNull() ?: 0f, attr(a, "y1")?.toFloatOrNull() ?: 0f)
                    lineTo(attr(a, "x2")?.toFloatOrNull() ?: 0f, attr(a, "y2")?.toFloatOrNull() ?: 0f)
                }
                "rect" -> {
                    val x = attr(a, "x")?.toFloatOrNull() ?: 0f; val y = attr(a, "y")?.toFloatOrNull() ?: 0f
                    val w = attr(a, "width")?.toFloatOrNull() ?: 0f; val h = attr(a, "height")?.toFloatOrNull() ?: 0f
                    if (w > 0 && h > 0) Path().apply {
                        val rr = attr(a, "rx")?.toFloatOrNull() ?: 0f
                        if (rr > 0) addRoundRect(x, y, x + w, y + h, rr, rr, Path.Direction.CW)
                        else addRect(x, y, x + w, y + h, Path.Direction.CW)
                    } else null
                }
                else -> polyPath(attr(a, "points"), closed = m.groupValues[1] == "polygon")
            } ?: continue
            val fillRaw = attr(a, "fill") ?: rootFill
            val strokeRaw = attr(a, "stroke") ?: rootStroke
            out.add(Shape(
                path = d,
                fill = colorOf(fillRaw),
                fillNone = fillRaw?.trim() == "none",
                stroke = colorOf(strokeRaw),
                strokeNone = strokeRaw?.trim() == "none",
                strokeWidth = attr(a, "stroke-width")?.toFloatOrNull() ?: rootWidth,
                strokeCap = capOf(attr(a, "stroke-linecap")) ?: rootCap,
                strokeJoin = joinOf(attr(a, "stroke-linejoin")) ?: rootJoin,
                opacity = attr(a, "opacity")?.toFloatOrNull() ?: rootOpacity,
            ))
        }
        shapes = out
        invalidate()
    }

    private fun capOf(raw: String?): Paint.Cap? = when (raw) {
        "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; "butt" -> Paint.Cap.BUTT; else -> null
    }

    private fun joinOf(raw: String?): Paint.Join? = when (raw) {
        "round" -> Paint.Join.ROUND; "miter" -> Paint.Join.MITER; "bevel" -> Paint.Join.BEVEL; else -> null
    }

    private fun colorOf(raw: String?): Int? {
        val v = raw?.trim() ?: return null
        if (v.isEmpty() || v == "none" || v == "currentColor") return null
        return try { Color.parseColor(if (v.startsWith("#")) v else "#$v") } catch (_: Exception) { null }
    }

    private fun circlePath(cx: Float, cy: Float, r: Float): Path? =
        if (r > 0) Path().apply { addCircle(cx, cy, r, Path.Direction.CW) } else null

    private fun polyPath(points: String?, closed: Boolean): Path? {
        val nums = points?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toFloatOrNull() } ?: return null
        if (nums.size < 4) return null
        return Path().apply {
            moveTo(nums[0], nums[1])
            var i = 2
            while (i + 1 < nums.size) { lineTo(nums[i], nums[i + 1]); i += 2 }
            if (closed) close()
        }
    }

    /** Мини-парсер path data: абсолютные и относительные команды. */
    private fun pathData(d: String): Path {
        val p = Path()
        val toks = Regex("([MmLlHhVvCcSsQqTtAaZz])([^MmLlHhVvCcSsQqTtAaZz]*)").findAll(d).toList()
        var cx = 0f; var cy = 0f; var sx = 0f; var sy = 0f
        var px: Float; var py: Float; var lastCx = 0f; var lastCy = 0f; var lastCmd = ' '
        fun nums(s: String) = Regex("-?\\d*\\.?\\d+(?:[eE][-+]?\\d+)?").findAll(s)
            .map { it.value.toFloat() }.toList()
        for (t in toks) {
            val cmd = t.groupValues[0][0]
            val v = nums(t.groupValues[2]); var i = 0
            fun next(): Float = v.getOrElse(i++) { 0f }
            when (cmd) {
                'M' -> { cx = next(); cy = next(); p.moveTo(cx, cy); sx = cx; sy = cy; lastCmd = 'M'
                    while (i + 1 < v.size) { cx = v[i]; cy = v[i + 1]; i += 2; p.lineTo(cx, cy) } }
                'm' -> { cx += next(); cy += next(); p.moveTo(cx, cy); sx = cx; sy = cy; lastCmd = 'm'
                    while (i + 1 < v.size) { cx += v[i]; cy += v[i + 1]; i += 2; p.lineTo(cx, cy) } }
                'L' -> { while (i + 1 < v.size) { cx = v[i]; cy = v[i + 1]; i += 2; p.lineTo(cx, cy) }; lastCmd = 'L' }
                'l' -> { while (i + 1 < v.size) { cx += v[i]; cy += v[i + 1]; i += 2; p.lineTo(cx, cy) }; lastCmd = 'l' }
                'H' -> { while (i < v.size) { cx = v[i++]; p.lineTo(cx, cy) }; lastCmd = 'H' }
                'h' -> { while (i < v.size) { cx += v[i++]; p.lineTo(cx, cy) }; lastCmd = 'h' }
                'V' -> { while (i < v.size) { cy = v[i++]; p.lineTo(cx, cy) }; lastCmd = 'V' }
                'v' -> { while (i < v.size) { cy += v[i++]; p.lineTo(cx, cy) }; lastCmd = 'v' }
                'C' -> { while (i + 5 < v.size) {
                    p.cubicTo(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5])
                    lastCx = v[i + 2]; lastCy = v[i + 3]; cx = v[i + 4]; cy = v[i + 5]; i += 6 }; lastCmd = 'C' }
                'c' -> { while (i + 5 < v.size) {
                    p.rCubicTo(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5])
                    lastCx = cx + v[i + 2]; lastCy = cy + v[i + 3]; cx += v[i + 4]; cy += v[i + 5]; i += 6 }; lastCmd = 'c' }
                'S', 's' -> { val rel = cmd == 's'; while (i + 5 < v.size) {
                    val c1x = if (lastCmd == 'C' || lastCmd == 'c' || lastCmd == 'S' || lastCmd == 's')
                        2 * cx - lastCx else cx
                    val c1y = if (lastCmd == 'C' || lastCmd == 'c' || lastCmd == 'S' || lastCmd == 's')
                        2 * cy - lastCy else cy
                    val c2x = v[i] + if (rel) cx else 0f; val c2y = v[i + 1] + if (rel) cy else 0f
                    val ex = v[i + 2] + if (rel) cx else 0f; val ey = v[i + 3] + if (rel) cy else 0f
                    p.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                    lastCx = c2x; lastCy = c2y; cx = ex; cy = ey; i += 4 }; lastCmd = cmd }
                'Q' -> { while (i + 3 < v.size) {
                    p.quadTo(v[i], v[i + 1], v[i + 2], v[i + 3])
                    lastCx = v[i]; lastCy = v[i + 1]; cx = v[i + 2]; cy = v[i + 3]; i += 4 }; lastCmd = 'Q' }
                'q' -> { while (i + 3 < v.size) {
                    p.rQuadTo(v[i], v[i + 1], v[i + 2], v[i + 3])
                    lastCx = cx + v[i]; lastCy = cy + v[i + 1]; cx += v[i + 2]; cy += v[i + 3]; i += 4 }; lastCmd = 'q' }
                'T', 't' -> { val rel = cmd == 't'; while (i + 1 < v.size) {
                    val qx = if (lastCmd == 'Q' || lastCmd == 'q' || lastCmd == 'T' || lastCmd == 't')
                        2 * cx - lastCx else cx
                    val qy = if (lastCmd == 'Q' || lastCmd == 'q' || lastCmd == 'T' || lastCmd == 't')
                        2 * cy - lastCy else cy
                    val ex = v[i] + if (rel) cx else 0f; val ey = v[i + 1] + if (rel) cy else 0f
                    p.quadTo(qx, qy, ex, ey); lastCx = qx; lastCy = qy; cx = ex; cy = ey; i += 2 }; lastCmd = cmd }
                'Z', 'z' -> { p.close(); cx = sx; cy = sy; lastCmd = cmd; continue }
                'A', 'a' -> { val rel = cmd == 'a'; while (i + 6 < v.size) {
                    val rx = abs(v[i]); val ry = abs(v[i + 1]); val rot = v[i + 2]
                    val large = v[i + 3] != 0f; val sweep = v[i + 4] != 0f
                    px = v[i + 5]; py = v[i + 6]; i += 7
                    val ex = px + if (rel) cx else 0f; val ey = py + if (rel) cy else 0f
                    arcTo(p, cx, cy, ex, ey, rx, ry, rot, large, sweep); cx = ex; cy = ey }; lastCmd = cmd }
            }
        }
        return p
    }

    /** SVG arc → Path.arcTo (стандартная endpoint→center параметризация). */
    private fun arcTo(p: Path, x1: Float, y1: Float, x2: Float, y2: Float,
                      rx: Float, ry: Float, rotDeg: Float, large: Boolean, sweep: Boolean) {
        if (rx <= 0 || ry <= 0 || (x1 == x2 && y1 == y2)) { p.lineTo(x2, y2); return }
        val rad = Math.toRadians(rotDeg.toDouble())
        val cs = cos(rad).toFloat(); val sn = sin(rad).toFloat()
        val dx2 = (x1 - x2) / 2f; val dy2 = (y1 - y2) / 2f
        val x1s = cs * dx2 + sn * dy2; val y1s = -sn * dx2 + cs * dy2
        var rxa = rx; var rya = ry
        val lam = x1s * x1s / (rxa * rxa) + y1s * y1s / (rya * rya)
        if (lam > 1f) { val s = sqrt(lam); rxa *= s; rya *= s }
        val num = rxa * rxa * rya * rya - rxa * rxa * y1s * y1s - rya * rya * x1s * x1s
        val den = rxa * rxa * y1s * y1s + rya * rya * x1s * x1s
        var co = if (den == 0f) 0f else sqrt((num / den).coerceAtLeast(0f))
        if (large == sweep) co = -co
        val cxs = rxa * y1s / rya * co; val cys = -rya * x1s / rx * co
        val cxp = cs * cxs - sn * cys + (x1 + x2) / 2f
        val cyp = sn * cxs + cs * cys + (y1 + y2) / 2f
        fun angle(ux: Float, uy: Float, vx: Float, vy: Float): Double {
            val dot = (ux * vx + uy * vy).toDouble()
            val len = sqrt((ux * ux + uy * uy).toDouble()) * sqrt((vx * vx + vy * vy).toDouble())
            var a = Math.acos((dot / (if (len == 0.0) 1.0 else len)).coerceIn(-1.0, 1.0))
            if (ux * vy - uy * vx < 0) a = -a
            return a
        }
        val start = angle(1f, 0f, (x1s - cxs) / rxa, (y1s - cys) / rya)
        var delta = angle((x1s - cxs) / rxa, (y1s - cys) / rya, (-x1s - cxs) / rxa, (-y1s - cys) / rya)
        if (!sweep && delta > 0) delta -= 2 * Math.PI
        if (sweep && delta < 0) delta += 2 * Math.PI
        val oval = android.graphics.RectF(cxp - rxa, cyp - rya, cxp + rxa, cyp + rya)
        val tmp = Path()
        tmp.arcTo(oval, Math.toDegrees(start).toFloat(), Math.toDegrees(delta).toFloat())
        if (rotDeg != 0f) {
            val m = android.graphics.Matrix().apply { postRotate(rotDeg, cxp, cyp) }
            tmp.transform(m)
        }
        p.addPath(tmp)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (shapes.isEmpty()) return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val scale = min(w / vbW, h / vbH)
        val ox = (w - vbW * scale) / 2f; val oy = (h - vbH * scale) / 2f
        canvas.save()
        canvas.translate(ox, oy); canvas.scale(scale, scale)
        canvas.translate(-vbX, -vbY)
        for (s in shapes) {
            if (s.opacity < 1f) { fillPaint.alpha = (255 * s.opacity).toInt().coerceIn(0, 255) }
            else fillPaint.alpha = 255
            if (!s.fillNone && s.fill != null) {
                fillPaint.color = s.fill; if (s.opacity < 1f) fillPaint.alpha = (255 * s.opacity).toInt()
                canvas.drawPath(s.path, fillPaint)
            }
            if (!s.strokeNone && s.stroke != null) {
                strokePaint.color = s.stroke
                strokePaint.strokeWidth = s.strokeWidth ?: 2f
                strokePaint.strokeCap = s.strokeCap ?: Paint.Cap.ROUND
                strokePaint.strokeJoin = s.strokeJoin ?: Paint.Join.ROUND
                if (s.opacity < 1f) strokePaint.alpha = (255 * s.opacity).toInt() else strokePaint.alpha = 255
                canvas.drawPath(s.path, strokePaint)
            }
        }
        canvas.restore()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        // Иконки часто задают только width (или только height): вторую ось
        // выводим из аспекта viewBox; дефолт 24dp как у эталонных иконок.
        val defW = dp(24f).toInt(); val defH = dp(24f).toInt()
        val wMode = MeasureSpec.getMode(widthSpec); val hMode = MeasureSpec.getMode(heightSpec)
        val w = when (wMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthSpec)
            MeasureSpec.AT_MOST -> MeasureSpec.getSize(widthSpec).coerceAtMost(defW)
            else -> defW
        }
        val h = when (hMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightSpec)
            MeasureSpec.AT_MOST -> MeasureSpec.getSize(heightSpec).coerceAtMost(defH)
            else -> defH
        }
        val aspect = vbW / vbH
        val fw = if (hMode == MeasureSpec.UNSPECIFIED && wMode != MeasureSpec.EXACTLY && aspect > 0)
            (h * aspect).toInt() else w
        val fh = if (wMode == MeasureSpec.UNSPECIFIED && hMode != MeasureSpec.EXACTLY && aspect > 0)
            (w / aspect).toInt() else h
        setMeasuredDimension(fw.coerceAtLeast(1), fh.coerceAtLeast(1))
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}

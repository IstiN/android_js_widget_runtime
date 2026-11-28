package com.test.jsr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import org.json.JSONObject
import kotlin.math.min

/**
 * Локальная сборка (GT-P7510): нативный рендер нод `chart`/`flChart` контракта
 * (у флаттера та же нода ложится на fl_chart — см. js_chart_nodes.dart).
 *
 * Абстрактная форма данных не привязана к реализации:
 *   line:    {series: [{label?, color?, points: [num]}], minY?, maxY?, showGrid?=true, curved?=true}
 *   bar:     {values: [num], color?, labels?}
 *   pie:     {sections: [{label?, value, color?}], hole?}
 *   scatter: {points: [{x, y, color?, size?}]}
 *   radar:   {features: [str], entries: [{label?, color?, values: [num]}]}
 * x для line — индекс точки; unknown chartType — прозрачный пустой вид.
 */
class ChartView(context: Context) : View(context) {
    private var kind = ""
    private var props: JSONObject = JSONObject()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f); color = 0x33808080
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; textSize = dp(10f); color = 0xFF64748B.toInt()
    }

    private val palette = intArrayOf(
        0xFF818CF8.toInt(), 0xFF22D3EE.toInt(), 0xFFF59E0B.toInt(),
        0xFFEF4444.toInt(), 0xFF34D399.toInt(), 0xFFA78BFA.toInt(),
    )

    fun load(nodeProps: JSONObject) {
        var p = nodeProps
        // Формат stocks/crypto: {points:[числа], color, fill} без chartType —
        // синтезируем одну серию, чтобы line-рендер работал из коробки.
        if (!p.has("series") && p.optJSONArray("points") != null) {
            p = JSONObject(p.toString())
            p.put("series", org.json.JSONArray().put(
                org.json.JSONObject().put("points", p.optJSONArray("points"))
                    .put("color", p.optString("color"))))
        }
        props = p
        kind = p.optString("chartType", "line")
        android.util.Log.i("ChartDbg", "load kind=$kind sections=${p.optJSONArray("sections")?.length()} points=${p.optJSONArray("points")?.length()} series=${p.optJSONArray("series")?.length()}")
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val p1 = parent as? android.view.ViewGroup
        val p2 = p1?.parent as? android.view.ViewGroup
        android.util.Log.i("ChartDbg", "onMeasure parent=${p1?.javaClass?.simpleName}(<${p1?.width}x${p1?.height}>) grand=${p2?.javaClass?.simpleName}(<${p2?.width}x${p2?.height}>)")
        // График занимает отведённую площадь: EXACTLY/AT_MOST → весь spec
        // (fill), UNSPECIFIED → дефолт 300×170dp как типовая карточка.
        val defW = dp(300f).toInt(); val defH = dp(170f).toInt()
        val w = when (MeasureSpec.getMode(widthSpec)) {
            MeasureSpec.UNSPECIFIED -> defW
            else -> MeasureSpec.getSize(widthSpec)
        }
        val h = when (MeasureSpec.getMode(heightSpec)) {
            MeasureSpec.UNSPECIFIED -> defH
            else -> MeasureSpec.getSize(heightSpec)
        }
        setMeasuredDimension(w.coerceAtLeast(1), h.coerceAtLeast(1))
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private fun color(raw: String?, i: Int): Int {
        val v = raw?.trim() ?: ""
        if (v.isNotEmpty() && v != "none") {
            return try { Color.parseColor(if (v.startsWith("#")) v else "#$v") } catch (_: Exception) { palette[i % palette.size] }
        }
        return palette[i % palette.size]
    }

    private fun doubles(raw: Any?): List<Float> = (raw as? org.json.JSONArray)
        ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optDouble(it).takeIf { d -> !d.isNaN() }?.toFloat() } }
        ?: emptyList()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        when (kind) {
            "bar" -> drawBar(canvas, w, h)
            "pie" -> drawPie(canvas, w, h)
            "scatter" -> drawScatter(canvas, w, h)
            "radar" -> drawRadar(canvas, w, h)
            else -> drawLine(canvas, w, h)
        }
    }

    private fun drawLine(canvas: Canvas, w: Float, h: Float) {
        val padL = dp(6f); val padR = dp(6f); val padT = dp(8f); val padB = dp(8f)
        val series = props.optJSONArray("series") ?: return
        if (series.length() == 0) return
        val all = (0 until series.length()).flatMap { i -> doubles(series.optJSONObject(i)?.opt("points")) }
        if (all.isEmpty()) return
        var lo = props.optDouble("minY", Double.NaN).toFloat()
        var hi = props.optDouble("maxY", Double.NaN).toFloat()
        if (lo.isNaN()) lo = all.min(); if (hi.isNaN()) hi = all.max()
        if (hi - lo < 1e-6f) { hi += 1f; lo -= 1f }
        val maxLen = (0 until series.length()).maxOf { doubles(series.optJSONObject(it)?.opt("points")).size }
        if (props.optBoolean("showGrid", true)) {
            for (g in 0..3) {
                val y = padT + (h - padT - padB) * g / 3f
                canvas.drawLine(padL, y, w - padR, y, gridPaint)
            }
        }
        val curved = props.optBoolean("curved", true)
        for (i in 0 until series.length()) {
            val s = series.optJSONObject(i) ?: continue
            val pts = doubles(s.opt("points")); if (pts.size < 2) continue
            val color = color(s.optString("color"), i)
            linePaint.color = color; linePaint.strokeWidth = dp(2.2f)
            fun px(k: Int) = padL + (w - padL - padR) * k / (maxLen - 1)
            fun py(v: Float) = padT + (h - padT - padB) * (1f - (v - lo) / (hi - lo))
            val path = Path()
        path.moveTo(px(0), py(pts[0]))
            if (curved) {
                for (k in 1 until pts.size) {
                    val x0 = px(k - 1); val y0 = py(pts[k - 1]); val x1 = px(k); val y1 = py(pts[k])
                    path.cubicTo((x0 + x1) / 2f, y0, (x0 + x1) / 2f, y1, x1, y1)
                }
            } else for (k in 1 until pts.size) path.lineTo(px(k), py(pts[k]))
            // fill:true — заливка под кривой (stocks/crypto sparkline).
            if (props.optBoolean("fill", false)) {
                val fillPath = Path(path)
                fillPath.lineTo(px(pts.size - 1), h - padB)
                fillPath.lineTo(px(0), h - padB)
                fillPath.close()
                val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(0f, padT, 0f, h - padB,
                        color and 0x66FFFFFF, color and 0x00FFFFFF,
                        Shader.TileMode.CLAMP)
                }
                canvas.drawPath(fillPath, fp)
            }
            canvas.drawPath(path, linePaint)
            dotPaint.color = color
            for (k in pts.indices) canvas.drawCircle(px(k), py(pts[k]), dp(2.6f), dotPaint)
        }
    }

    private fun drawBar(canvas: Canvas, w: Float, h: Float) {
        val values = doubles(props.opt("values")); if (values.isEmpty()) return
        val color = color(props.optString("color"), 0)
        val padL = dp(6f); val padR = dp(6f); val padT = dp(8f); val padB = dp(8f)
        val hi = maxOf(values.max(), 1f)
        for (g in 0..3) {
            val y = padT + (h - padT - padB) * g / 3f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
        }
        val n = values.size
        val slot = (w - padL - padR) / n
        val bw = min(slot * 0.62f, dp(38f))
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color; fillPaint.style = Paint.Style.FILL; this.color = color }
        for ((i, v) in values.withIndex()) {
            val bh = (h - padT - padB) * (v / hi)
            val left = padL + slot * i + (slot - bw) / 2f
            val top = h - padB - bh
            val rr = dp(4f)
            canvas.drawRoundRect(RectF(left, top, left + bw, h - padB), rr, rr, barPaint)
        }
        val labels = props.optJSONArray("labels")
        if (labels != null && labels.length() == n) {
            for (i in 0 until n) {
                val t = labels.optString(i)
                if (t.isNotEmpty()) {
                    val tw = textPaint.measureText(t)
                    canvas.drawText(t, padL + slot * i + (slot - tw) / 2f, h - dp(2f), textPaint)
                }
            }
        }
    }

    private fun drawPie(canvas: Canvas, w: Float, h: Float) {
        android.util.Log.i("ChartDbg", "drawPie w=$w h=$h clip=${canvas.clipBounds} sections=${props.optJSONArray("sections")?.length()}")
        val dbg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
        canvas.drawRect(0f, 0f, 40f, 40f, dbg)
        val sections = props.optJSONArray("sections") ?: return
        if (sections.length() == 0) return
        val vals = (0 until sections.length()).mapNotNull { sections.optJSONObject(it)?.optDouble("value")?.toFloat() }
        val total = vals.sum(); if (total <= 0f) return
        val d = min(w, h) - dp(8f)
        val rect = RectF((w - d) / 2f, (h - d) / 2f, (w + d) / 2f, (h + d) / 2f)
        val gap = dp(2f)
        var start = -90f
        for (i in 0 until sections.length()) {
            val s = sections.optJSONObject(i) ?: continue
            val v = s.optDouble("value", 0.0).toFloat(); if (v <= 0f) continue
            val sweep = 360f * v / total
            fillPaint.color = color(s.optString("color"), i)
            canvas.drawArc(rect, start + gap / 2f, (sweep - gap).coerceAtLeast(1f), true, fillPaint)
            start += sweep
        }
        // centerSpaceRadius — кольцо (pomodoro): круг «дырки» по центру.
        val hole = props.optDouble("centerSpaceRadius", 0.0)
        if (hole > 0) {
            val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = try { Color.parseColor(
                    props.optString("centerColor", "#0F172A").let { if (it.startsWith("#")) it else "#$it" })
                } catch (_: Exception) { Color.parseColor("#0F172A") }
            }
            canvas.drawCircle(w / 2f, h / 2f, dp(hole.toFloat()), hp)
        }
    }

    private fun drawScatter(canvas: Canvas, w: Float, h: Float) {
        val pts = props.optJSONArray("points") ?: return
        if (pts.length() == 0) return
        val xs = (0 until pts.length()).mapNotNull { pts.optJSONObject(it)?.optDouble("x")?.toFloat() }
        val ys = (0 until pts.length()).mapNotNull { pts.optJSONObject(it)?.optDouble("y")?.toFloat() }
        if (xs.isEmpty() || ys.isEmpty()) return
        val padL = dp(6f); val padR = dp(6f); val padT = dp(8f); val padB = dp(8f)
        val loX = minOf(xs.min(), 0f); val hiX = maxOf(xs.max(), 1f)
        val loY = minOf(ys.min(), 0f); val hiY = maxOf(ys.max(), 1f)
        for (g in 0..3) {
            val y = padT + (h - padT - padB) * g / 3f
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
        }
        for (i in 0 until pts.length()) {
            val p = pts.optJSONObject(i) ?: continue
            val x = p.optDouble("x", Double.NaN).toFloat(); val y = p.optDouble("y", Double.NaN).toFloat()
            if (x.isNaN() || y.isNaN()) continue
            val cx = padL + (w - padL - padR) * (x - loX) / (hiX - loX)
            val cy = padT + (h - padT - padB) * (1f - (y - loY) / (hiY - loY))
            dotPaint.color = color(p.optString("color"), i)
            canvas.drawCircle(cx, cy, dp(p.optDouble("size", 4.0).toFloat()), dotPaint)
        }
    }

    private fun drawRadar(canvas: Canvas, w: Float, h: Float) {
        val features = props.optJSONArray("features") ?: return
        val entries = props.optJSONArray("entries") ?: return
        val n = features.length(); if (n < 3 || entries.length() == 0) return
        val cx = w / 2f; val cy = h / 2f
        val r = min(w, h) / 2f - dp(14f)
        val maxV = (0 until entries.length()).flatMap { i ->
            doubles(entries.optJSONObject(i)?.opt("values")) }.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        fun pt(k: Int, frac: Float): Pair<Float, Float> {
            val a = Math.toRadians(-90.0 + 360.0 * k / n)
            return (cx + r * frac * Math.cos(a).toFloat()) to (cy + r * frac * Math.sin(a).toFloat())
        }
        // Сетка: кольца и спицы.
        for (ring in 1..4) {
            val path = Path()
            for (k in 0 until n) {
                val (x, y) = pt(k, ring / 4f)
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, gridPaint)
        }
        for (k in 0 until n) {
            val (x, y) = pt(k, 1f)
            canvas.drawLine(cx, cy, x, y, gridPaint)
        }
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val vals = doubles(e.opt("values")); if (vals.size < n) continue
            val color = color(e.optString("color"), i)
            val path = Path()
            for (k in 0 until n) {
                val (x, y) = pt(k, (vals[k] / maxV).coerceIn(0f, 1f))
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            fillPaint.color = color; fillPaint.alpha = 70
            canvas.drawPath(path, fillPaint)
            fillPaint.alpha = 255
            linePaint.color = color; linePaint.strokeWidth = dp(1.8f)
            canvas.drawPath(path, linePaint)
        }
    }
}

package com.test.jsr

import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.BounceInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.animation.TimeInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONObject

/**
 * Локальная сборка (GT-P7510): настоящие неявные анимации для контрактных
 * нод animatedContainer/animatedOpacity. Семантика контракта — «при изменении
 * пропса X анимировать старое→новое за duration с curve»; хосты реализуют
 * её своими средствами (flutter — ImplicitlyAnimatedWidget, здесь —
 * ValueAnimator). Первый рендер применяется мгновенно.
 */
object Animators {
    private const val STATE = "jsr-anim-state"

    private fun curve(raw: String?): TimeInterpolator = when (raw) {
        "linear" -> LinearInterpolator()
        "easeIn" -> AccelerateInterpolator(1.6f)
        "easeOut", "ease" -> DecelerateInterpolator(1.6f)
        "easeInOut" -> AccelerateDecelerateInterpolator()
        "bounce", "easeOutBounce" -> BounceInterpolator()
        "elastic", "easeOutElastic", "easeOutBack" -> OvershootInterpolator(1.8f)
        else -> DecelerateInterpolator(1.6f)
    }

    private fun colorOf(raw: String): Int? =
        if (raw.isEmpty()) null else try {
            Color.parseColor(if (raw.startsWith("#")) raw else "#$raw")
        } catch (_: Exception) { null }

    /** Значения, подлежащие анимации, из пропсов ноды. */
    private fun targetOf(n: com.test.jsr.JsNode): JSONObject {
        val t = JSONObject()
        val decor = n.props.optJSONObject("decoration")
        decor?.optString("color")?.takeIf { it.isNotEmpty() }?.let { c ->
            colorOf(c)?.let { t.put("color", it) }
        }
        decor?.optDouble("borderRadius", -1.0)?.takeIf { it >= 0 }?.let {
            t.put("radius", NodeProps.dp(it.toFloat()).toFloat())
        }
        val ins = NodeProps.boxInset(n.props, "padding")
        if (ins.any { it > 0 }) {
            t.put("padL", ins[0]); t.put("padT", ins[1]); t.put("padR", ins[2]); t.put("padB", ins[3])
        }
        val w = NodeProps.pxOf(n.props, "width")
        val h = NodeProps.pxOf(n.props, "height")
        if (w > 0) t.put("width", w.toFloat())
        if (h > 0) t.put("height", h.toFloat())
        return t
    }

    /** animatedContainer: твин декорации/паддингов/размеров при re-render. */
    fun animateContainer(v: View, n: com.test.jsr.JsNode) {
        val target = targetOf(n)
        val prev = v.tag as? JSONObject
        if (prev == null) {
            // Первый рендер — мгновенно.
            apply(v, target)
            v.tag = target
            return
        }
        val keys = mutableListOf<String>()
        for (k in target.keys()) if (!prev.has(k) || prev.optDouble(k) != target.optDouble(k)) keys.add(k)
        for (k in prev.keys()) if (!target.has(k)) { applyKey(v, k, prev.optDouble(k).toFloat()); prev.remove(k) }
        if (keys.isEmpty()) { v.tag = prev; return }
        val from = JSONObject(prev.toString())
        for (k in keys) if (!from.has(k)) from.put(k, target.optDouble(k)) // новое свойство — из текущего значения
        v.tag = target
        val duration = n.props.optInt("duration", 300).coerceIn(0, 5000)
        if (duration == 0) { apply(v, target); return }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration.toLong()
            interpolator = curve(n.props.optString("curve"))
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                val cur = JSONObject()
                for (k in from.keys()) {
                    val a0 = from.optDouble(k); val a1 = target.optDouble(k, a0)
                    if (k == "color") {
                        cur.put(k, blendColor(a0.toInt(), a1.toInt(), f).toDouble())
                    } else {
                        cur.put(k, a0 + (a1 - a0) * f)
                    }
                }
                apply(v, cur)
            }
        }
        anim.start()
    }

    /** animatedOpacity: твин alpha. */
    fun animateOpacity(v: View, n: com.test.jsr.JsNode) {
        val target = n.props.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f)
        val prev = v.alpha
        val duration = n.props.optInt("duration", 200).coerceIn(0, 5000)
        if (duration == 0 || (v.tag as? String) != "jsr-anim-seen") {
            v.alpha = target; v.tag = "jsr-anim-seen"; return
        }
        val anim = ValueAnimator.ofFloat(prev, target).apply {
            this.duration = duration.toLong()
            interpolator = curve(n.props.optString("curve"))
            addUpdateListener { a -> v.alpha = a.animatedValue as Float }
        }
        anim.start()
    }

    private fun apply(v: View, s: JSONObject) {
        if (s.has("color")) {
            val radius = s.optDouble("radius", NodeProps.dp(0f).toDouble()).toFloat()
            v.background = roundDrawable(hex(s.optInt("color", 0)), radius)
        }
        val padL = s.optDouble("padL", Double.NaN).toFloat()
        if (!padL.isNaN()) v.setPadding(padL.toInt(), s.optDouble("padT", 0.0).toInt(),
            s.optDouble("padR", 0.0).toInt(), s.optDouble("padB", 0.0).toInt())
        val w = s.optDouble("width", Double.NaN).toFloat()
        val h = s.optDouble("height", Double.NaN).toFloat()
        if (!w.isNaN() || !h.isNaN()) {
            val lp = v.layoutParams ?: FrameLayout.LayoutParams(0, 0)
            v.layoutParams = FrameLayout.LayoutParams(
                if (!w.isNaN()) w.toInt() else lp.width,
                if (!h.isNaN()) h.toInt() else lp.height,
            )
        }
    }

    private fun applyKey(v: View, k: String, value: Float) {
        val s = JSONObject().put(k, value.toDouble())
        if (k == "color" || k == "radius") {
            // Радиус без цвета терять нельзя — берём текущий фон.
            val r = if (k == "radius") value else NodeProps.dp(0f).toFloat()
            val color = if (k == "color") value.toInt() else 0x00000000
            v.background = roundDrawable(hex(color), r)
        } else apply(v, s)
    }

    private fun blendColor(a: Int, b: Int, f: Float): Int {
        val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a); val aa = Color.alpha(a)
        val br = Color.red(b); val bg = Color.green(b); val bb = Color.blue(b); val ba = Color.alpha(b)
        fun mix(x: Int, y: Int) = (x + (y - x) * f).toInt().coerceIn(0, 255)
        return Color.argb(mix(aa, ba), mix(ar, br), mix(ag, bg), mix(ab, bb))
    }

    private fun hex(c: Int): String = "#%08X".format(c)
}

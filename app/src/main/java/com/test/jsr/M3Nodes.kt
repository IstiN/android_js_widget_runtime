package com.test.jsr

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONObject

/**
 * Локальная сборка (GT-P7510): нативные M3-ноды, которых не было у POC.
 * drawer — корень m3-showcase: без него ВСЁ дерево схлопывалось в
 * fallback-карточку. Оверлеи (dialog/bottomSheet/snackBar/datePicker/
 * timePicker) показываются настоящими модальными окнами один раз на
 * инстанс ноды; dismiss/selection шлются контрактными onAction.
 */
internal object M3Nodes {

    private fun colorOf(raw: String?, fallback: Int): Int {
        val v = raw?.trim() ?: ""
        if (v.isEmpty() || v == "none") return fallback
        return try { Color.parseColor(if (v.startsWith("#")) v else "#$v") } catch (_: Exception) { fallback }
    }

    private fun dp(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    private fun labelView(c: Context, text: String, color: Int, size: Float, bold: Boolean = false): TextView =
        TextView(c).apply {
            this.text = text
            setTextColor(color)
            textSize = size
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun showOnce(v: View, key: String, show: () -> Unit) {
        val shown = v.getTag(R.id.jsr_audio_state) as? JSONObject ?: JSONObject()
        if (shown.optBoolean(key)) return
        shown.put(key, true)
        v.setTag(R.id.jsr_audio_state, shown)
        show()
    }

    // ---- drawer -----------------------------------------------------------

    /** Последний созданный drawer (для hamburger в appBar). */
    @Volatile var currentDrawer: DrawerView? = null

    class DrawerView(context: Context) : FrameLayout(context) {
        val panel = FrameLayout(context).apply {
            visibility = INVISIBLE
            elevation = dp(context, 8f)
        }
        var widthPx = dp(context, 280f).toInt()

        init {
            M3Nodes.currentDrawer = this
        }

        fun open() {
            android.util.Log.i("DrawerDbg", "open() panel.parent=${panel.parent != null} childCount=${panel.childCount} w=${panel.width}x${panel.height}")
            panel.visibility = VISIBLE
            panel.animate().translationX(0f).setDuration(220).start()
            // Полупрозрачный scrim.
            foreground = GradientDrawable().apply { setColor(0x66000000) }
        }

        fun close() {
            panel.animate().translationX(-widthPx.toFloat()).setDuration(200)
                .withEndAction { panel.visibility = INVISIBLE; foreground = null }.start()
        }

        fun install() {
            // Панель поверх контента, слева за экраном; тап по scrim закрывает.
            setOnClickListener { close() }
        }
    }

    fun drawerFactory(c: Context): DrawerView {
        val d = DrawerView(c)
        d.install()
        return d
    }

    /**
     * Панель drawer-ноды: проп `drawer` — содержимое панели, `child` — тело.
     * В renderer attach child идёт в корень view; панель добавляем поверх
     * отдельным контейнером (конфигурация переносит её содержимое).
     */
    fun configureDrawer(v: View, n: JsNode) {
        val d = v as DrawerView
        // Панель вставляется сразу (configure до attach); содержимое
        // панели (drawer-проп) кладёт в неё attachChildren после.
        val panelWidth = dp(v.context, 280f).toInt()
        if (d.panel.parent == null) {
            d.addView(d.panel, FrameLayout.LayoutParams(panelWidth,
                ViewGroup.LayoutParams.MATCH_PARENT))
            d.panel.translationX = -panelWidth.toFloat()
        }
    }

    // ---- navigationBar / navigationRail -----------------------------------

    fun destinationsRow(v: View, n: JsNode, vertical: Boolean, sink: NativeRenderer.EventSink) {
        val box = v as LinearLayout
        // Фабрика создаёт VERTICAL по умолчанию; горизонтальная полоса иначе
        // держит детей weight-ширины в вертикальном родителе → width=0,
        // высота полосы 342px съедала экран (m3-showcase scroll = остаток).
        box.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER_VERTICAL
        box.removeAllViews()
        val selected = n.props.optInt("selectedIndex", -1)
        val destinations = n.props.optJSONArray("destinations")
        val accent = colorOf("#818cf8", 0xFF818CF8.toInt())
        val muted = 0xFF64748B.toInt()
        if (destinations != null) {
            for (i in 0 until destinations.length()) {
                val dst = destinations.optJSONObject(i) ?: continue
                val isSel = i == selected
                val item = LinearLayout(v.context).apply {
                    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(v.context, 10f).toInt(), dp(v.context, 6f).toInt(),
                        dp(v.context, 10f).toInt(), dp(v.context, 6f).toInt())
                    val glyph = IconView(v.context).apply {
                        setIcon(dst.optString("icon"), null, dp(v.context, 22f).toInt())
                        setTextColor(if (isSel) accent else muted)
                    }
                    addView(glyph)
                    addView(labelView(v.context, dst.optString("label"),
                        if (isSel) accent else muted, 10f))
                    setOnClickListener {
                        n.props.optString("onChanged").takeIf { it.isNotEmpty() }?.let {
                            sink.onAction(it, """{"index":$i}""")
                        }
                    }
                }
                if (isSel) {
                    item.background = GradientDrawable().apply {
                        setColor(0x22818CF8)
                        cornerRadius = dp(v.context, 12f)
                    }
                }
                box.addView(item, LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (vertical) {
                        width = ViewGroup.LayoutParams.MATCH_PARENT
                        weight = 0f
                    }
                })
            }
        }
    }

    // ---- segmentedButton --------------------------------------------------

    fun segmentedButton(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        val row = v as LinearLayout
        row.removeAllViews()
        val segments = n.props.optJSONArray("segments") ?: return
        val selected = n.props.optJSONArray("selected")
        // Контракт: selected — МАССИВ ЗНАЧЕНИЙ-строк (['week']), не индексов;
        // optInt('week')→0 подсвечивал первую кнопку (Day всегда активна).
        val selVals = HashSet<String>()
        if (selected != null) for (i in 0 until selected.length()) selVals.add(selected.optString(i))
        val accent = colorOf("#818cf8", 0xFF818CF8.toInt())
        for (i in 0 until segments.length()) {
            val s = segments.optJSONObject(i) ?: continue
            val isSel = s.optString("value") in selVals
            val t = labelView(v.context, s.optString("label"),
                if (isSel) Color.WHITE else 0xFF94A3B8.toInt(), 13f, isSel)
                .apply { gravity = Gravity.CENTER; setPadding(dp(v.context, 16f).toInt(),
                    dp(v.context, 8f).toInt(), dp(v.context, 16f).toInt(), dp(v.context, 8f).toInt()) }
            val bg = GradientDrawable().apply {
                cornerRadius = dp(v.context, 18f)
                setColor(if (isSel) accent else 0x00000000)
                setStroke(dp(v.context, 1f).toInt(), 0xFF475569.toInt())
            }
            t.background = bg
            t.setOnClickListener {
                n.props.optString("onChanged").takeIf { it.isNotEmpty() }?.let {
                    sink.onAction(it, """{"value":"${s.optString("value")}"}""")
                }
            }
            row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(v.context, 3f).toInt(), 0, dp(v.context, 3f).toInt(), 0)
            })
        }
    }

    // ---- searchBar --------------------------------------------------------

    @SuppressLint("SetTextI18n")
    fun searchBar(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        val row = v as LinearLayout
        row.removeAllViews()
        row.background = GradientDrawable().apply {
            cornerRadius = dp(row.context, 28f)
            setColor(0xFF1E293B.toInt())
        }
        row.setPadding(dp(row.context, 16f).toInt(), dp(row.context, 10f).toInt(),
            dp(row.context, 16f).toInt(), dp(row.context, 10f).toInt())
        row.gravity = Gravity.CENTER_VERTICAL
        val glyph = IconView(row.context).apply { setIcon("search", null, dp(row.context, 20f).toInt()) }
        row.addView(glyph)
        val input = EditText(row.context).apply {
            background = null
            hint = n.props.optString("hint", "Search")
            setHintTextColor(0xFF64748B.toInt())
            setTextColor(Color.WHITE)
            textSize = 14f
            setSingleLine(true)
            setPadding(dp(row.context, 10f).toInt(), 0, 0, 0)
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                n.props.optString("onChanged").takeIf { it.isNotEmpty() }?.let {
                    sink.onAction(it, JSONObject().put("value", s?.toString() ?: "").toString())
                }
            }
        })
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    // ---- bottomAppBar -----------------------------------------------------

    fun bottomAppBar(v: View, n: JsNode) {
        val bar = v as LinearLayout
        bar.orientation = LinearLayout.HORIZONTAL
        bar.background = GradientDrawable().apply { setColor(colorOf(n.props.optString("color"), 0xFF1E293B.toInt())) }
        bar.setPadding(dp(bar.context, 12f).toInt(), dp(bar.context, 6f).toInt(),
            dp(bar.context, 12f).toInt(), dp(bar.context, 6f).toInt())
        n.props.optDouble("height", 0.0).takeIf { it > 0 }?.let {
            bar.layoutParams = bar.layoutParams ?: ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0)
            bar.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(bar.context, it.toFloat()).toInt())
        }
    }

    // ---- carousel ---------------------------------------------------------

    fun carousel(v: View, n: JsNode) {
        val host = v as FrameLayout
        host.removeAllViews()
        val scroll = HorizontalScrollView(host.context).apply {
            setHorizontalScrollBarEnabled(false)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val row = LinearLayout(host.context).apply { orientation = LinearLayout.HORIZONTAL }
        scroll.addView(row)
        host.addView(scroll)
        n.props.optDouble("itemExtent", 0.0).takeIf { it > 0 }?.let {
            // Ширину элементов задаёт attacher через margin/width пропсы детей.
        }
    }

    // ---- overlays ---------------------------------------------------------

    fun showDialog(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        v.layoutParams = v.layoutParams ?: ViewGroup.LayoutParams(0, 0)
        v.layoutParams = ViewGroup.LayoutParams(0, 0)
        showOnce(v, "shown") {
            val activity = v.context.findActivity() ?: return@showOnce
            val builder = AlertDialog.Builder(activity)
                .setTitle(n.props.optString("title"))
                .setMessage(n.props.optString("message"))
            val actions = n.props.optJSONArray("actions")
            if (actions != null) {
                for (i in 0 until actions.length()) {
                    val a = actions.optJSONObject(i) ?: continue
                    val actionId = a.optString("onTap")
                    builder.setNeutralButton(a.optString("label")) { _, _ ->
                        if (actionId.isNotEmpty()) sink.onAction(actionId, "{}")
                    }
                }
            }
            val dismissId = n.props.optString("onDismiss")
            builder.setOnDismissListener {
                if (dismissId.isNotEmpty()) sink.onAction(dismissId, "{}")
            }
            val dlg = builder.create()
            dlg.show()
        }
    }

    fun showBottomSheet(v: View, n: JsNode) {
        // Инлайн-семантика: панель, прижатая к низу своей области.
        val f = v as FrameLayout
        f.clipChildren = false
        n.props.optString("color").takeIf { it.isNotEmpty() }?.let {
            f.background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(24f, 24f, 24f, 24f, 0f, 0f, 0f, 0f).map { dp(f.context, it) }.toFloatArray()
                setColor(colorOf(it, 0xFF1E293B.toInt()))
            }
            f.elevation = dp(f.context, 8f)
        }
        f.layoutParams = f.layoutParams ?: ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        f.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
    }

    fun showSnackBar(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        v.layoutParams = v.layoutParams ?: ViewGroup.LayoutParams(0, 0)
        v.layoutParams = ViewGroup.LayoutParams(0, 0)
        showOnce(v, "shown") {
            val activity = v.context.findActivity()
            if (activity != null) {
                val host = activity.findViewById<ViewGroup>(android.R.id.content)
                val bar = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 8f)
                        setColor(0xFF334155.toInt())
                    }
                    setPadding(dp(activity, 16f).toInt(), dp(activity, 12f).toInt(),
                        dp(activity, 16f).toInt(), dp(activity, 12f).toInt())
                    val msg = labelView(activity, n.props.optString("message"), Color.WHITE, 14f)
                    addView(msg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val actionLabel = n.props.optString("actionLabel")
                    if (actionLabel.isNotEmpty()) {
                        addView(labelView(activity, actionLabel,
                            0xFF818CF8.toInt(), 14f, true).apply {
                            setOnClickListener {
                                (parent as? ViewGroup)?.removeView(this@apply)
                                n.props.optString("onAction").takeIf { it.isNotEmpty() }?.let {
                                    sink.onAction(it, "{}")
                                }
                            }
                            setPadding(dp(activity, 12f).toInt(), 0, 0, 0)
                        })
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM).apply {
                        setMargins(dp(activity, 12f).toInt(), 0, dp(activity, 12f).toInt(),
                            dp(activity, 12f).toInt())
                    }
                }
                host.addView(bar)
                Handler(Looper.getMainLooper()).postDelayed({
                    (bar.parent as? ViewGroup)?.removeView(bar)
                }, 3500)
            } else {
                Toast.makeText(v.context, n.props.optString("message"), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun showDatePicker(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        v.layoutParams = v.layoutParams ?: ViewGroup.LayoutParams(0, 0)
        v.layoutParams = ViewGroup.LayoutParams(0, 0)
        showOnce(v, "shown") {
            val activity = v.context.findActivity() ?: return@showOnce
            val parts = n.props.optString("initialDate", "2026-01-01").split("-")
            val dlg = DatePickerDialog(activity, { _, y, m, d ->
                n.props.optString("onSelected").takeIf { it.isNotEmpty() }?.let {
                    val date = "%04d-%02d-%02d".format(y, m + 1, d)
                    sink.onAction(it, JSONObject().put("date", date).toString())
                }
            }, parts.getOrNull(0)?.toIntOrNull() ?: 2026,
                (parts.getOrNull(1)?.toIntOrNull() ?: 1) - 1,
                parts.getOrNull(2)?.toIntOrNull() ?: 1)
            dlg.setOnDismissListener {
                n.props.optString("onDismiss").takeIf { it.isNotEmpty() }?.let {
                    sink.onAction(it, "{}")
                }
            }
            dlg.show()
        }
    }

    fun showTimePicker(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        v.layoutParams = v.layoutParams ?: ViewGroup.LayoutParams(0, 0)
        v.layoutParams = ViewGroup.LayoutParams(0, 0)
        showOnce(v, "shown") {
            val activity = v.context.findActivity() ?: return@showOnce
            val parts = n.props.optString("initialTime", "09:41").split(":")
            val dlg = TimePickerDialog(activity, { _, h, m ->
                n.props.optString("onSelected").takeIf { it.isNotEmpty() }?.let {
                    val time = "%02d:%02d".format(h, m)
                    sink.onAction(it, JSONObject().put("time", time).toString())
                }
            }, parts.getOrNull(0)?.toIntOrNull() ?: 9, parts.getOrNull(1)?.toIntOrNull() ?: 41, true)
            dlg.setOnDismissListener {
                n.props.optString("onDismiss").takeIf { it.isNotEmpty() }?.let {
                    sink.onAction(it, "{}")
                }
            }
            dlg.show()
        }
    }
}

// ---------- Волна 5: надёжные замены темо-зависимым виджетам ----------

/**
 * Радио с явной отрисовкой (тёмная палитра jsr): тонкие нативные RadioButton
 * терялись на тёмных карточках (light-инсеты темы на DeviceDefault).
 */
class RadioView(context: Context) : LinearLayout(context) {
    var label: String = ""
        set(v) { field = v; dot.contentDescription = v; tv.text = v }
    var checked: Boolean = false
        set(v) { field = v; restyle() }
    var action: String? = null
    var onPick: ((String, String) -> Unit)? = null
    var value: String = ""

    private val dot = View(context)
    private val tv = TextView(context)

    init {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        val d = resources.displayMetrics.density
        val lp = LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt())
        lp.rightMargin = (10 * d).toInt()
        addView(dot, lp)
        addView(tv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        tv.setTextColor(Color.parseColor("#E2E8F0"))
        tv.textSize = 14f
        minimumHeight = (40 * d).toInt()
        setPadding((4 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
        isClickable = true
        restyle()
    }

    private fun restyle() {
        val d = resources.displayMetrics.density
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke((2 * d).toInt(), Color.parseColor(if (checked) "#818CF8" else "#64748B"))
            setColor(if (checked) Color.parseColor("#818CF8") else Color.TRANSPARENT)
        }
    }

    fun pick() {
        checked = true
        val a = action; val cb = onPick
        if (a != null && cb != null) cb(a, value)
    }
}

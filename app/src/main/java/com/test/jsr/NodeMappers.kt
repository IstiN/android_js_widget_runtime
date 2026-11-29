package com.test.jsr

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject

/**
 * Per-category mappers (plan 6.1 A3, issue #4): every registered node type of
 * the inventory resolves through the registry map — no type `when` chain.
 * A type is either mapped to a real view, or a host-contract container
 * (webView, three, scene3d, voxel, map, video, audio family), or falls back
 * to the reference fallback card. Status vocabulary for docs/node-support.json:
 * `yes` | `partial` with reason `host contract` | `partial` with reason `fallback`.
 *
 * View-side lambdas run only under Robolectric (invisible to JaCoCo), so each
 * stays at complexity <= 2. Prop math lives in NodeProps (JVM-tested).
 */
internal interface NodeMapper {
    /** node type -> fresh root View. */
    val factories: Map<String, (Context) -> View>

    /** node type -> mount-time prop application; runs before children attach. */
    val configure: Map<String, (View, JsNode, NativeRenderer.EventSink) -> Unit>
}

/** FrameLayout without the centered child attach of plain FrameLayout. */
internal open class FillLayout(context: Context) : FrameLayout(context)

/** Container for a host surface (WebView, GL texture, video player...). */
class HostContractView(context: Context) : FrameLayout(context) {
    /** The host application fills this slot with its platform surface. */
    val slot: FrameLayout = FrameLayout(context)

    init {
        addView(
            slot,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }
}

internal object LayoutMapper : NodeMapper {
    override val factories = mapOf(
        "center" to { c: Context -> FrameLayout(c) },
        // FlexLayout: Flutter-семантика меры/распределения (LinearLayout на
        // этой платформе зажимал WRAP-тексты по ширине первого EXACTLY-сиблинга).
        "column" to { c: Context -> FlexLayout(c).apply { horizontal = false } },
        "row" to { c: Context -> FlexLayout(c).apply { horizontal = true } },
        "stack" to { c: Context -> FillLayout(c) },
        // Нативные иконки/позиционирование/aspectRatio (волна 4).
        "icon" to { c: Context -> IconView(c) },
        "iconButton" to { c: Context -> IconButtonView(c) },
        "animatedPositioned" to { c: Context -> AnimatedPositionedView(c) },
        "aspectRatio" to { c: Context -> AspectRatioLayout(c) },
        // clipRRect — скруглённое отсечение (webview-виджет заворачивает
        // webView в него; fallback-карточка перекрывала ребёнка).
        "clipRRect" to { c: Context -> FillLayout(c) },
        "clipRect" to { c: Context -> FillLayout(c) }, // алиас без скруглений
        "padding" to { c: Context -> FillLayout(c) },
        "sizedBox" to { c: Context -> FillLayout(c) },
        "spacer" to { c: Context -> View(c) },
        "absoluteFill" to { c: Context -> FillLayout(c) },
        "fill" to { c: Context -> FillLayout(c) },
        "container" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL } },
        "card" to { c: Context -> LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundDrawable("#FFFFFF", dpF(12f))
            elevation = dpF(2f)
        } },
        // Локальная сборка (GT-P7510): нативные замены fallback-карточкам
        // калькулятора/крипты/стоксов. expanded — вес в LinearLayout
        // (метка в tag, вес ставит default-attacher в NativeRenderer).
        "expanded" to { c: Context -> FillLayout(c) },
        "animatedContainer" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL } },
        // Локальная сборка (GT-P7510): safeArea — прозрачная обёртка контракта
        // (падения insets на планшете нет), wrap — упрощённо однострочный ряд.
        "safeArea" to { c: Context -> FillLayout(c) },
        "wrap" to { c: Context -> FlowWrapView(c) },
        // gridView (локальная сборка): вертикальная колонка — предсказуемая
        // раскладка карточек на всю ширину; GridLayout схлопывал ячейки.
        "gridView" to { c: Context -> GridFlowView(c) },
        // Нативный SVG-рендер иконок (подмножество контракта: path/circle/
        // line/rect/polyline/polygon + stroke/fill атрибуты).
        "svg" to { c: Context -> SvgView(c) },
        // chart — каноническое имя; flChart — исторический алиас примеров
        // (флаттер мапит его на fl_chart, здесь — Canvas-реализация).
        "chart" to { c: Context -> ChartView(c) },
        "flChart" to { c: Context -> ChartView(c) },
    )

    override val configure = mapOf(
        "sizedBox" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val wpx = NodeProps.pxOf(n.props, "width"); val hpx = NodeProps.pxOf(n.props, "height")
            v.layoutParams = NodeProps.sizedLp(v, wpx, hpx)
        },
        "row" to flexProps(),
        "column" to flexProps(),
        "padding" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val ins = NodeProps.boxInset(n.props, "padding")
            if (ins.any { it > 0 }) v.setPadding(ins[0], ins[1], ins[2], ins[3])
        },
        "absoluteFill" to { v: View, n: JsNode, _: NativeRenderer.EventSink -> fillBackground(v, n.props) },
        "fill" to { v: View, n: JsNode, _: NativeRenderer.EventSink -> fillBackground(v, n.props) },
        "container" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val color = NodeProps.decorationColor(n.props)
            if (color.isNotEmpty()) {
                v.background = roundDrawable(color, NodeProps.radiusPx(n.props))
            }
            val ins = NodeProps.boxInset(n.props, "padding")
            if (ins.any { it > 0 }) v.setPadding(ins[0], ins[1], ins[2], ins[3])
            // width/height у контейнера = явные ограничения (Flutter-семантика),
            // раньше молча терялись и контейнер схлопывался в контент.
            val w = NodeProps.pxOf(n.props, "width")
            val h = NodeProps.pxOf(n.props, "height")
            if (w > 0 || h > 0) {
                // configure вызывается до attach — layoutParams может быть null.
                val lp = v.layoutParams ?: FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                v.layoutParams = FrameLayout.LayoutParams(
                    if (w > 0) w else lp.width,
                    if (h > 0) h else lp.height)
            }
        },
        "expanded" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            v.tag = "jsr-expanded"
        },
        "animatedContainer" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            Animators.animateContainer(v, n)
        },
        "card" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val color = NodeProps.decorationColor(n.props).ifEmpty { n.props.optString("color") }
            if (color.isNotEmpty()) roundOf(v.background)?.setColor(parseColor(color))
            val pad = NodeProps.pxOf(n.props, "padding")
            if (pad > 0) v.setPadding(pad, pad, pad, pad)
        },
    )
}

internal object TextMapper : NodeMapper {
    override val factories = mapOf(
        "text" to { c: Context -> TextView(c) },
        "textField" to { c: Context -> EditText(c) },
        "textArea" to { c: Context -> EditText(c) },
        "badge" to { c: Context -> labeledBox(c) },
        "chip" to { c: Context -> TextView(c).apply {
            background = roundDrawable("#E2E8F0", dpF(999f))
            setPadding(dpI(12f), dpI(4f), dpI(12f), dpI(4f))
        } },
        "divider" to { c: Context -> View(c) },
        "circularProgressIndicator" to { c: Context -> ProgressBar(c) },
        "linearProgressIndicator" to { c: Context -> ProgressBar(c) },
    )

    override val configure = mapOf(
        "text" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val tv = v as TextView
            tv.text = NodeProps.transformText(n.props)
            val style = n.props.optDouble("fontSize", -1.0)
            if (style > 0) tv.textSize = NodeProps.dp(style.toFloat()).toFloat()
            val color = n.props.optString("color")
            if (color.isNotEmpty()) tv.setTextColor(parseColor(color))
            val bold = n.props.optString("fontWeight") in BOLD_WEIGHT_SET
            tv.setTypeface(null, if (bold) Typeface.BOLD else Typeface.NORMAL)
            // Локальная сборка (GT-P7510): textAlign из стиля; метка ведёт
            // LinearLayout-attacher к ширине MATCH (гравитация центрует).
            if (n.props.optString("textAlign") == "center") {
                tv.gravity = Gravity.CENTER_HORIZONTAL
                tv.tag = "jsr-text-center"
            }
        },
        "textField" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val input = v as EditText
            input.hint = n.props.optString("hint")
            setTextSilently(input, n.props.optString("initialValue"))
            bindTextEvents(input, n, sink)
        },
        "textArea" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val input = v as EditText
            input.hint = n.props.optString("hint")
            setTextSilently(input, n.props.optString("initialValue"))
            input.setSingleLine(false)
            input.minLines = 3
            bindTextEvents(input, n, sink)
        },
        "badge" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            labelAt(v as ViewGroup, 0).text = NodeProps.textOf(n.props)
            val bg = n.props.optString("backgroundColor")
            if (bg.isNotEmpty()) labelAt(v as ViewGroup, 0).setBackgroundColor(parseColor(bg))
        },
        "chip" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            (v as TextView).text = NodeProps.textOf(n.props)
            tapEvents(v, n, sink, "onTap")
        },
        "divider" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val thickness = NodeProps.pxOf(n.props, "thickness").coerceAtLeast(1)
            val lp = v.layoutParams ?: FrameLayout.LayoutParams(-2, thickness)
            lp.height = thickness
            v.layoutParams = lp
            val color = n.props.optString("color")
            v.setBackgroundColor(if (color.isEmpty()) parseColor("#E2E8F0") else parseColor(color))
        },
        "circularProgressIndicator" to { v: View, _: JsNode, _: NativeRenderer.EventSink ->
            (v as ProgressBar).isIndeterminate = true
        },
        "linearProgressIndicator" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val p = v as ProgressBar
            p.isIndeterminate = false
            p.max = 100
            p.progress = NodeProps.unitProgress(n.props)
        },
    )
}

internal object InputMapper : NodeMapper {
    override val factories = mapOf(
        "button" to { c: Context -> button(c) },
        "textButton" to { c: Context -> button(c) },
        "outlinedButton" to { c: Context -> button(c) },
        "fab" to { c: Context -> button(c).apply {
            background = roundDrawable("#6366F1", dpF(28f))
            setTextColor(Color.WHITE)
        } },
        "checkbox" to { c: Context -> CheckBox(c) },
        "switch" to { c: Context -> Switch(c) },
        "slider" to { c: Context -> SeekBar(c) },
        "dropdown" to { c: Context -> Spinner(c) },
        "radio" to { c: Context -> RadioView(c) },
        "gestureDetector" to { c: Context -> GestureDetectorLayout(c) },
        "inkWell" to { c: Context -> FillLayout(c).apply { isClickable = true } },
    )

    override val configure = mapOf(
        "button" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            (v as Button).text = NodeProps.textOf(n.props)
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
        },
        "textButton" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            (v as Button).text = NodeProps.textOf(n.props)
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
        },
        "outlinedButton" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            (v as Button).text = NodeProps.textOf(n.props)
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
        },
        "fab" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            (v as Button).text = NodeProps.textOf(n.props)
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
        },
        "checkbox" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val cb = v as CheckBox
            cb.emitSuppressed = true
            cb.isChecked = n.props.optBoolean("value", false)
            cb.emitSuppressed = false
            cb.text = NodeProps.textOf(n.props)
            val action = changeAction(n)
            if (action != null) cb.setOnCheckedChangeListener { _, checked ->
                if (!cb.emitSuppressed) sink.onAction(action, NodeProps.valuePayload(checked))
            }
        },
        "switch" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val sw = v as Switch
            sw.emitSuppressed = true
            sw.isChecked = n.props.optBoolean("value", false)
            sw.emitSuppressed = false
            sw.text = NodeProps.textOf(n.props)
            val action = changeAction(n)
            if (action != null) sw.setOnCheckedChangeListener { _, checked ->
                if (!sw.emitSuppressed) sink.onAction(action, NodeProps.valuePayload(checked))
            }
        },
        "slider" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val bar = v as SeekBar
            bar.max = 100
            bar.emitSuppressed = true
            bar.progress = NodeProps.sliderProgress(n.props)
            bar.emitSuppressed = false
            val action = changeAction(n)
            if (action != null) bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seek: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) emitSlider(seek, progress, action, sink)
                }

                override fun onStartTrackingTouch(seek: SeekBar) = Unit

                override fun onStopTrackingTouch(seek: SeekBar) = Unit
            })
        },
        "dropdown" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val items = NodeProps.itemsOf(n.props)
            if (items.isNotEmpty()) {
                val spinner = v as Spinner
                spinner.adapter = ArrayAdapter(
                    v.context, android.R.layout.simple_spinner_dropdown_item, items)
                spinner.setSelection(NodeProps.indexOfItem(items, n.props.optString("value")))
                bindDropdownEvents(spinner, items, n, sink)
            }
        },
        "radio" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val rb = v as RadioView
            rb.label = NodeProps.textOf(n.props).ifEmpty { n.props.optString("label") }
            rb.value = n.props.optString("value")
            rb.checked = NodeProps.radioChecked(n.props)
            rb.action = changeAction(n)
            rb.onPick = { action, value ->
                // Референс шлёт value узла (не groupValue): {'value': value}.
                sink.onAction(action, NodeProps.valuePayload(value))
            }
            rb.setOnClickListener { rb.pick() }
        },
        "gestureDetector" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
            // Flutter-жесты: onPanUpdate (дельты), onTapDown, onPanEnd.
            // Жесты — СОБЫТИЯ (node.events), не props (нормализатор уносит on*).
            val panUpdate = n.events.optString("onPanUpdate")
            val tapDown = n.events.optString("onTapDown")
            val panEnd = n.events.optString("onPanEnd")
            if (panUpdate.isNotEmpty() || tapDown.isNotEmpty() || panEnd.isNotEmpty()) {
                var lastX = 0f; var lastY = 0f; var down = false
                v.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            down = true; lastX = ev.x; lastY = ev.y
                            if (tapDown.isNotEmpty()) {
                                sink.onAction(tapDown, """{"x":${ev.x.toInt()},"y":${ev.y.toInt()},"w":${v.width},"h":${v.height}}""")
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_MOVE -> {
                            if (down && panUpdate.isNotEmpty()) {
                                sink.onAction(panUpdate, """{"dx":${(ev.x - lastX).toInt()},"dy":${(ev.y - lastY).toInt()}}""")
                            }
                            lastX = ev.x; lastY = ev.y
                            true
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            if (down && panEnd.isNotEmpty()) sink.onAction(panEnd, "{}")
                            down = false
                            true
                        }
                        else -> false
                    }
                }
            }
        },
        "inkWell" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            tapEvents(v, n, sink, "onTap", "onPressed", "onPress")
        },
    )
}

internal object ListMapper : NodeMapper {
    override val factories = mapOf(
        "scroll" to { c: Context -> ScrollColumn(c) },
        "listView" to { c: Context -> ScrollColumn(c) },
        "listTile" to { c: Context -> LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(c))
            addView(TextView(c))
        } },
    )

    override val configure = mapOf(
        // scroll/listView: padding контракта → insets скроллера
        // (clipToPadding=false — контент прокручивается «сквозь» паддинг,
        // как во Flutter-списке).
        "scroll" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val ins = NodeProps.boxInset(n.props, "padding")
            if (ins.any { it > 0 }) {
                v.setPadding(ins[0], ins[1], ins[2], ins[3])
                (v as android.view.ViewGroup).clipToPadding = false
            }
        },
        "gridView" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val g = v as GridFlowView
            g.crossAxisCount = n.props.optInt("crossAxisCount", 0)
            g.maxCrossAxisExtent = NodeProps.pxOf(n.props, "maxCrossAxisExtent").toFloat()
            g.spacingX = NodeProps.pxOf(n.props, "crossAxisSpacing").toFloat()
            g.spacingY = NodeProps.pxOf(n.props, "mainAxisSpacing").toFloat()
            g.aspect = n.props.optDouble("childAspectRatio", 0.0).toFloat()
            g.requestLayout()
        },
        "wrap" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val wv = v as FlowWrapView
            wv.spacing = NodeProps.pxOf(n.props, "spacing").toFloat()
            wv.runSpacing = NodeProps.pxOf(n.props, "runSpacing").toFloat()
            wv.requestLayout()
        },
        "listView" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val ins = NodeProps.boxInset(n.props, "padding")
            if (ins.any { it > 0 }) {
                v.setPadding(ins[0], ins[1], ins[2], ins[3])
                (v as android.view.ViewGroup).clipToPadding = false
            }
        },
        "listTile" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val g = v as ViewGroup
            val d = g.resources.displayMetrics.density
            val title = labelAt(g, 0)
            title.text = NodeProps.tileTitle(n.props)
            title.textSize = 16f
            title.setTextColor(parseColor("#E2E8F0"))
            title.setTypeface(null, android.graphics.Typeface.BOLD)
            val sub = labelAt(g, 1)
            sub.text = NodeProps.tileSubtitle(n.props)
            sub.textSize = 13f
            sub.setTextColor(parseColor("#94A3B8"))
            sub.visibility = if (sub.text.isEmpty()) View.GONE else View.VISIBLE
            g.minimumHeight = (56 * d).toInt()
            g.setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            g.isClickable = true
            tapEvents(g, n, sink, "onTap", "onPressed", "onPress")
        },
    )
}

internal object MaterialMapper : NodeMapper {
    override val factories = mapOf(
        "appBar" to { c: Context -> bar(c) },
        "banner" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(TextView(c)) } },
        "popupMenu" to { c: Context -> TextView(c) },
        "tabBar" to { c: Context -> TextView(c) },
        // Волна 4: недостающие M3-ноды (m3-showcase раскрылся полностью).
        "drawer" to { c: Context -> M3Nodes.drawerFactory(c) },
        "navigationBar" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL } },
        "navigationRail" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL } },
        "segmentedButton" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL } },
        "searchBar" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL } },
        "bottomAppBar" to { c: Context -> LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL } },
        "carousel" to { c: Context -> FillLayout(c) },
        "dialog" to { c: Context -> FillLayout(c) },
        "bottomSheet" to { c: Context -> FillLayout(c) },
        "snackBar" to { c: Context -> FillLayout(c) },
        "datePicker" to { c: Context -> FillLayout(c) },
        "timePicker" to { c: Context -> FillLayout(c) },
    )

    override val configure = mapOf(
        "drawer" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            M3Nodes.configureDrawer(v, n)
        },
        "navigationBar" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.destinationsRow(v, n, vertical = false, sink)
        },
        "navigationRail" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.destinationsRow(v, n, vertical = true, sink)
        },
        "segmentedButton" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.segmentedButton(v, n, sink)
        },
        "searchBar" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.searchBar(v, n, sink)
        },
        "bottomAppBar" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            M3Nodes.bottomAppBar(v, n)
        },
        "carousel" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            M3Nodes.carousel(v, n)
        },
        "dialog" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.showDialog(v, n, sink)
        },
        "bottomSheet" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            M3Nodes.showBottomSheet(v, n)
        },
        "snackBar" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.showSnackBar(v, n, sink)
        },
        "datePicker" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.showDatePicker(v, n, sink)
        },
        "timePicker" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            M3Nodes.showTimePicker(v, n, sink)
        },
        "appBar" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val bar = v as ViewGroup
            // Scaffold-семантика: drawer в дереве → автоматический hamburger.
            val drawer = M3Nodes.currentDrawer
            if (drawer != null && bar.getChildAt(0) !is IconView) {
                val burger = IconView(bar.context).apply { setIcon("menu", null, 24 * bar.context.resources.displayMetrics.density.toInt()) }
                burger.setPadding(0, 0, NodeProps.dp(12f).toInt(), 0)
                burger.setOnClickListener { drawer.open() }
                bar.addView(burger, 0)
            }
            val titleIdx = if (bar.getChildAt(0) is IconView) 1 else 0
            labelAt(bar, titleIdx).text = n.props.optString("title")
            val color = n.props.optString("color")
            if (color.isNotEmpty()) v.setBackgroundColor(parseColor(color))
        },
        "banner" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            labelAt(v as ViewGroup, 0).text = n.props.optString("message")
            val color = n.props.optString("backgroundColor")
            if (color.isNotEmpty()) v.setBackgroundColor(parseColor(color))
        },
        // Reference parity (flutter_js_widget_runtime#15, fixture l0_popup_menu):
        // the reference drops documented items and injects the default message;
        // the observed dump shape is kept until the reference is fixed.
        "popupMenu" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            (v as TextView).text = NodeProps.textOf(n.props).ifEmpty { DEFAULT_POPUP_MESSAGE }
            if (n.props.optString("message").isEmpty()) n.props.put("message", DEFAULT_POPUP_MESSAGE)
        },
        // Reference parity (fixture l0_tab_bar): the dump live-reads the first
        // tab label as a dump-only data prop (tabBar has no scalar documented prop).
        "tabBar" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val first = NodeProps.firstTab(n.props)
            (v as TextView).text = first
            if (n.props.optString("data").isEmpty()) n.props.put("data", first)
        },
    )

    private const val DEFAULT_POPUP_MESSAGE = "Show menu"
}

internal object EffectsMapper : NodeMapper {
    override val factories = mapOf(
        "opacity" to { c: Context -> FillLayout(c) },
        "animatedOpacity" to { c: Context -> FillLayout(c) },
    )

    override val configure = mapOf(
        "opacity" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            v.alpha = NodeProps.clampedAlpha(n.props)
        },
        "animatedOpacity" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            Animators.animateOpacity(v, n)
        },
        "svg" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val data = n.props.optString("data")
            if (data.isNotEmpty()) (v as SvgView).load(data)
            val w = NodeProps.pxOf(n.props, "width")
            val h = NodeProps.pxOf(n.props, "height")
            val side = NodeProps.pxOf(n.props, "size")
            val fw = when { w > 0 -> w; side > 0 -> side; else -> 0 }
            val fh = when { h > 0 -> h; side > 0 -> side; else -> 0 }
            if (fw > 0 || fh > 0) {
                v.layoutParams = NodeProps.sizedLp(v,
                    if (fw > 0) fw else ViewGroup.LayoutParams.WRAP_CONTENT,
                    if (fh > 0) fh else ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        },
        "chart" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            // График всегда тянется на отведённую площадь (Flutter: chart
            // расширяется в constraints родителя), если не задан явный размер.
            val w = NodeProps.pxOf(n.props, "width")
            val h = NodeProps.pxOf(n.props, "height")
            v.layoutParams = NodeProps.sizedLp(v,
                if (w > 0) w else ViewGroup.LayoutParams.MATCH_PARENT,
                if (h > 0) h else ViewGroup.LayoutParams.MATCH_PARENT)
            (v as ChartView).load(n.props)
        },
        "flChart" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val w = NodeProps.pxOf(n.props, "width")
            val h = NodeProps.pxOf(n.props, "height")
            v.layoutParams = NodeProps.sizedLp(v,
                if (w > 0) w else ViewGroup.LayoutParams.MATCH_PARENT,
                if (h > 0) h else ViewGroup.LayoutParams.MATCH_PARENT)
            (v as ChartView).load(n.props)
        },
    )
}

internal object DrawMapper : NodeMapper {
    override val factories = mapOf(
        "rect" to { c: Context -> View(c) },
        "circle" to { c: Context -> View(c) },
    )

    override val configure = mapOf(
        "rect" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val radius = NodeProps.pxOf(n.props, "radius").toFloat()
            v.background = roundDrawable(fillOr(n.props, "#6366F1"), radius)
            sizeOf(v, n.props, "width", "height")
        },
        "circle" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val size = NodeProps.pxOf(n.props, "size").coerceAtLeast(1)
            v.background = roundDrawable(fillOr(n.props, "#6366F1"), size / 2f)
            v.layoutParams = NodeProps.sizedLp(v, size, size)
        },
    )
}

/** Host-contract types: container + slot; the host fills the slot (plan 6.1 A3). */
internal object HostContractMapper : NodeMapper {
    val types = setOf("webView", "three", "scene3d", "voxel", "map", "video", "audio", "audio_player")

    override val factories = mapOf(
        "webView" to { c: Context -> HostContractView(c) },
        "three" to { c: Context -> HostContractView(c) },
        "scene3d" to Scene3dMapper.factory,
        "voxel" to { c: Context -> HostContractView(c) },
        "map" to { c: Context -> HostContractView(c) },
        "video" to { c: Context -> HostContractView(c) },
        "audio" to { c: Context -> HostContractView(c) },
        "audio_player" to { c: Context -> HostContractView(c) },
    )

    override val configure: Map<String, (View, JsNode, NativeRenderer.EventSink) -> Unit> = mapOf(
        "webView" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            MediaNodes.configureWebView(v, n)
        },
        "video" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            MediaNodes.configureVideo(v, n, sink)
        },
        "map" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            MediaNodes.configureMap(v, n, sink)
        },
        "scene3d" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            Scene3dMapper.configure(v, n)
        },
        "audio_player" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            MediaNodes.configureAudio(v, n)
        },
        "aspectRatio" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            (v as AspectRatioLayout).ratio =
                n.props.optDouble("aspectRatio", 1.7777).toFloat().coerceIn(0.2f, 8f)
        },
        "animatedPositioned" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            (v as AnimatedPositionedView).apply(n)
        },
        "icon" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            (v as IconView).setIcon(
                n.props.optString("icon", n.props.optString("name")),
                n.props.optString("color"),
                NodeProps.pxOf(n.props, "size").takeIf { it > 0 }
                    ?: NodeProps.dp(20f).toInt())
        },
        "clipRRect" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            val r = NodeProps.pxOf(n.props, "radius").takeIf { it > 0 }
                ?: (n.props.optJSONObject("borderRadius")?.let { br ->
                    (br.optDouble("x", br.optDouble("all", 0.0)) * v.resources.displayMetrics.density).toInt()
                } ?: NodeProps.dp(12f).toInt())
            v.clipToOutline = true
            v.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, r.toFloat())
                }
            }
        },
        "clipRect" to { v: View, n: JsNode, _: NativeRenderer.EventSink ->
            v.clipToOutline = true
        },
        "iconButton" to { v: View, n: JsNode, sink: NativeRenderer.EventSink ->
            val b = v as IconButtonView
            b.glyph.setIcon(
                n.props.optString("icon", n.props.optString("name")),
                n.props.optString("color"),
                NodeProps.pxOf(n.props, "size").takeIf { it > 0 }
                    ?: NodeProps.dp(22f).toInt())
            val action = n.props.optString("onTap", n.props.optString("onPressed"))
            b.setOnClickListener {
                if (action.isNotEmpty()) sink.onAction(action, "{}")
            }
        },
    )
}

/** Registry: every node type of the inventory resolves here (no renderer `when`). */
internal object NodeMapperRegistry {
    val mappers: List<NodeMapper> = listOf(
        LayoutMapper, TextMapper, InputMapper, ListMapper, MaterialMapper,
        EffectsMapper, DrawMapper, HostContractMapper,
    )

    /** Merged factory map; the registry test asserts the per-type keys are disjoint. */
    val factories: Map<String, (Context) -> View> =
        mappers.flatMap { it.factories.toList() }.toMap()

    val configure: Map<String, (View, JsNode, NativeRenderer.EventSink) -> Unit> =
        mappers.flatMap { it.configure.toList() }.toMap()

    /** Mapped views that only reproduce the reference's observed dump shape. */
    private val REFERENCE_PARITY = setOf("popupMenu", "tabBar")

    /** Support row of a node type: yes | partial with reason (plan 6.1 A3). */
    fun statusOf(type: String): Pair<String, String?> = when {
        // Host-contract types have factories too; the contract wins the row.
        type in HostContractMapper.types -> "partial" to "host contract"
        type in REFERENCE_PARITY -> "partial" to "reference parity"
        factories.containsKey(type) -> "yes" to null
        else -> "partial" to "fallback"
    }
}

// ---------- view-side helpers (Robolectric-only; complexity <= 2) ----------

private val BOLD_WEIGHT_SET = setOf("bold", "w600", "w700", "w800")

/** Tappable wrapper: first present event fires sink.onAction(action, payload). */
private fun tapEvents(
    view: View,
    node: JsNode,
    sink: NativeRenderer.EventSink,
    vararg keys: String,
) {
    val action = NodeProps.firstEvent(node.events, *keys) ?: return
    view.setOnClickListener { sink.onAction(action, NodeProps.payloadOf(node)) }
}

// ---------- input family: реальные слушатели пользователя (review NodeMappers.kt:210) ----------

/**
 * Глушение событий слушателей при программной настройке view: patch-путь
 * пере-применяет mapper-конфигурацию, драйвер делает setText + собственный
 * dispatch — ни тот, ни другой не должны эмитить onChange (референс не шлёт
 * onChanged от rebuild/controller.text).
 */
internal var View.emitSuppressed: Boolean
    get() = getTag(R.id.jsr_emit_silent) == true
    set(value) = setTag(R.id.jsr_emit_silent, value)

/** setText без события (TextField.onChanged референса не срабатывает от rebuild). */
internal fun setTextSilently(input: EditText, text: String) {
    input.emitSuppressed = true
    input.setText(text)
    input.emitSuppressed = false
}

/** Action id семейства изменений (референс _changeHandler): onChange ?? onChanged ?? onTap. */
private fun changeAction(n: JsNode): String? =
    NodeProps.firstEvent(n.events, "onChange", "onChanged", "onTap")

/** Action id клавиатурного done текстовых узлов. */
private fun submitAction(n: JsNode): String? =
    NodeProps.firstEvent(n.events, "onSubmit", "onSubmitted")

/** Программный drag ответа не шлёт (сравни референс: Slider.onChanged только от пользователя). */
private fun emitSlider(seek: SeekBar, progress: Int, action: String, sink: NativeRenderer.EventSink) {
    if (seek.emitSuppressed) return
    sink.onAction(action, NodeProps.valuePayload(progress / 100.0))
}

/** TextWatcher -> onChange(value); IME done -> onSubmit(value); события из node.events. */
private fun bindTextEvents(input: EditText, node: JsNode, sink: NativeRenderer.EventSink) {
    if (!hasTextEvents(node)) return
    bindTextWatcher(input, node, sink)
    bindSubmit(input, node, sink)
}

private fun hasTextEvents(node: JsNode): Boolean =
    changeAction(node) != null || submitAction(node) != null

private fun bindTextWatcher(input: EditText, node: JsNode, sink: NativeRenderer.EventSink) {
    val change = changeAction(node) ?: return
    input.addTextChangedListener(object : TextWatcher {
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            emitTextChange(input, s, change, sink)
        }

        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun afterTextChanged(s: Editable?) = Unit
    })
}

private fun bindSubmit(input: EditText, node: JsNode, sink: NativeRenderer.EventSink) {
    val submit = submitAction(node) ?: return
    input.setOnEditorActionListener { _, actionId, event ->
        textSubmitted(input, submit, actionId, event, sink)
    }
}

private fun emitTextChange(input: EditText, s: CharSequence?, change: String, sink: NativeRenderer.EventSink) {
    if (input.emitSuppressed) return
    sink.onAction(change, NodeProps.valuePayload(textOrEmpty(s)))
}

private fun textOrEmpty(s: CharSequence?): String {
    s ?: return ""
    return s.toString()
}

private fun textSubmitted(
    input: EditText,
    submit: String,
    actionId: Int,
    event: KeyEvent?,
    sink: NativeRenderer.EventSink,
): Boolean {
    if (!isDoneAction(actionId, event)) return false
    sink.onAction(submit, NodeProps.valuePayload(input.text.toString()))
    return true
}

private fun isDoneAction(actionId: Int, event: KeyEvent?): Boolean =
    actionId == EditorInfo.IME_ACTION_DONE || event?.keyCode == KeyEvent.KEYCODE_ENTER

/** Выбор пункта Spinner -> onChange(item); начальный колбэк после setSelection глушится (position == last). */
private fun bindDropdownEvents(
    spinner: Spinner,
    items: List<String>,
    node: JsNode,
    sink: NativeRenderer.EventSink,
) {
    val action = changeAction(node) ?: return
    spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        private var last = spinner.selectedItemPosition

        override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
            if (position == last) return
            last = position
            sink.onAction(action, NodeProps.valuePayload(items[position]))
        }

        override fun onNothingSelected(parent: AdapterView<*>) = Unit
    }
}

/** TextView child at index (factories put labels before node children attach). */
private fun labelAt(group: ViewGroup, index: Int): TextView = group.getChildAt(index) as TextView

private fun button(c: Context): Button = Button(c).apply { isAllCaps = false }

/**
 * Vertical scrolling column (scroll and listView). Публичное чтение
 * защищённых scroll-метрик — AUI dump (A3) читает ровно
 * computeVerticalScrollOffset / computeVerticalScrollRange.
 */
class ScrollColumn(context: Context) : ScrollView(context) {
    init {
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                // Локальная сборка (GT-P7510): метка для attacher — дети списка
                // получают TIGHT ширину (как во Flutter-списке).
                tag = "jsr-list-column"
            },
            ViewGroup.LayoutParams(-1, -2),
        )
    }

    fun scrollOffsetPx(): Int = computeVerticalScrollOffset()

    fun scrollRangePx(): Int = computeVerticalScrollRange()
}

private fun bar(c: Context): LinearLayout = LinearLayout(c).apply {
    orientation = LinearLayout.HORIZONTAL
    setPadding(dpI(16f), dpI(8f), dpI(16f), dpI(8f))
    addView(TextView(c))
}

/** Badge box: a small label overlay at the end; node children attach after it. */
private fun labeledBox(c: Context): FillLayout = FillLayout(c).apply {
    val tv = TextView(c)
    tv.textSize = 10f
    addView(tv, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))
}

private fun fillBackground(v: View, props: JSONObject) {
    val color = props.optString("color")
    if (color.isNotEmpty()) v.setBackgroundColor(parseColor(color))
}

private fun sizeOf(v: View, props: JSONObject, wKey: String, hKey: String) {
    val w = NodeProps.pxOf(props, wKey)
    val h = NodeProps.pxOf(props, hKey)
    if (NodeProps.hasSize(w, h)) v.layoutParams = NodeProps.sizedLp(v, w.coerceAtLeast(1), h.coerceAtLeast(1))
}

private fun roundOf(background: android.graphics.drawable.Drawable?): GradientDrawable? =
    background as? GradientDrawable

internal fun roundDrawable(hex: String, radiusPx: Float): GradientDrawable =
    GradientDrawable().apply {
        setColor(parseColor(hex))
        cornerRadius = radiusPx.coerceAtLeast(0f)
    }

private fun fillOr(props: JSONObject, defaultHex: String): String {
    val fill = props.optString("fill")
    if (fill.isEmpty()) return defaultHex
    return fill
}

private fun parseColor(s: String): Int = try {
    Color.parseColor(s)
} catch (e: IllegalArgumentException) {
    Color.TRANSPARENT
}

private fun dpI(d: Float): Int = (d * 1.5f).toInt()

private fun dpF(d: Float): Float = d * 1.5f


/** Настоящая сетка: crossAxisCount либо maxCrossAxisExtent, spacing, aspect. */
internal class GridFlowView(context: Context) : ViewGroup(context) {
    var crossAxisCount = 0
    var maxCrossAxisExtent = 0f
    var spacingX = 0f
    var spacingY = 0f
    var aspect = 0f // childAspectRatio (w/h); 0 → дефолт 1.9

    private fun cols(w: Int): Int = when {
        crossAxisCount > 0 -> crossAxisCount
        maxCrossAxisExtent > 0 -> ((w + maxCrossAxisExtent) / (maxCrossAxisExtent + spacingX)).toInt().coerceAtLeast(1)
        else -> 2
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws).coerceAtLeast(1)
        val c = cols(w)
        val asp = if (aspect > 0f) aspect else 1.9f
        val cellW = (w - (c - 1) * spacingX) / c
        val cellH = (cellW / asp).toInt().coerceAtLeast(1)
        val rows = ((childCount + c - 1) / c).coerceAtLeast(1)
        val h = (rows * cellH + (rows - 1) * spacingY).toInt()
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(cellW.toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(cellH.toInt(), MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val c = cols(w)
        val asp = if (aspect > 0f) aspect else 1.9f
        val cellW = (w - (c - 1) * spacingX) / c
        val cellH = (cellW / asp).toInt().coerceAtLeast(1)
        for (i in 0 until childCount) {
            val col = i % c; val row = i / c
            val x = (col * (cellW + spacingX)).toInt()
            val y = (row * (cellH + spacingY)).toInt()
            getChildAt(i).layout(x, y, x + cellW.toInt(), y + cellH.toInt())
        }
    }
}

/** Wrap: горизонтальный поток с переносом строк (spacing/runSpacing). */
internal class FlowWrapView(context: Context) : ViewGroup(context) {
    var spacing = 0f
    var runSpacing = 0f

    override fun onMeasure(ws: Int, hs: Int) {
        val maxW = MeasureSpec.getSize(ws).coerceAtLeast(1)
        var x = 0f; var y = 0f; var rowH = 0f
        val looseH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            ch.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), looseH)
            if (x > 0 && x + ch.measuredWidth > maxW) {
                x = 0f; y += rowH + runSpacing; rowH = 0f
            }
            x += ch.measuredWidth + spacing
            rowH = maxOf(rowH, ch.measuredHeight.toFloat())
        }
        setMeasuredDimension(maxW, (y + rowH).toInt().coerceAtLeast(1))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l
        var x = 0f; var y = 0f; var rowH = 0f
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            if (x > 0 && x + ch.measuredWidth > maxW) {
                x = 0f; y += rowH + runSpacing; rowH = 0f
            }
            ch.layout(x.toInt(), y.toInt(), (x + ch.measuredWidth).toInt(), (y + ch.measuredHeight).toInt())
            x += ch.measuredWidth + spacing
            rowH = maxOf(rowH, ch.measuredHeight.toFloat())
        }
    }
}

/**
 * GestureDetectorLayout: перехватывает MOVE-поток у детей (GLSurfaceView/
 * VideoView съедают тачи) — pan-события жестов до них не доходили.
 */
internal class GestureDetectorLayout(context: Context) : FillLayout(context) {
    init { isClickable = true }
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean =
        ev.actionMasked == android.view.MotionEvent.ACTION_MOVE
}

/**
 * FlexLayout — row/column с Flutter-семантикой меры. Штатный LinearLayout на
 * этой платформе зажимал WRAP-текстов до ширины первого EXACTLY-ребёнка
 * (weather stats: «89%»→27px). Своя мера: главная ось UNSPECIFIED (контент),
 * поперечная AT_MOST/EXACTLY(stretch); распределение по mainAxisAlignment.
 */
internal class FlexLayout(context: Context) : ViewGroup(context) {
    var horizontal = true
    var spaceMode = "flexStart" // flexStart|center|flexEnd|spaceAround|spaceBetween
    var crossMode = "flexStart" // flexStart|center|flexEnd|stretch
    var spacing = 0

    private fun mainOf(v: View) = if (horizontal) v.measuredWidth else v.measuredHeight
    private fun crossOf(v: View) = if (horizontal) v.measuredHeight else v.measuredWidth
    private fun mainMargins(v: View): Int {
        val lp = v.layoutParams as? MarginLayoutParams ?: return 0
        return if (horizontal) lp.leftMargin + lp.rightMargin else lp.topMargin + lp.bottomMargin
    }
    private fun crossMargins(v: View): Int {
        val lp = v.layoutParams as? MarginLayoutParams ?: return 0
        return if (horizontal) lp.topMargin + lp.bottomMargin else lp.leftMargin + lp.rightMargin
    }

    private fun childSpec(mode: Int, size: Int, stretched: Boolean): Int = when {
        stretched -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        mode == MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)
        mode == MeasureSpec.AT_MOST && size > 0 -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)
        else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val wMode = MeasureSpec.getMode(ws); val wSize = MeasureSpec.getSize(ws)
        val hMode = MeasureSpec.getMode(hs); val hSize = MeasureSpec.getSize(hs)
        val mainMode = if (horizontal) wMode else hMode
        val mainSize = if (horizontal) wSize else hSize
        val crossModeSpec = if (horizontal) hMode else wMode
        val crossSize = if (horizontal) hSize else wSize
        val crossExact = crossModeSpec == MeasureSpec.EXACTLY

        var used = 0; var maxCross = 0; var weighted = 0f
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            val lp = ch.layoutParams as? MarginLayoutParams ?: MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            val weight = (lp as? LinearLayout.LayoutParams)?.weight ?: 0f
            val flp = ch.layoutParams as? LinearLayout.LayoutParams
            val mSpec = when {
                weight > 0f -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                flp != null && (if (horizontal) flp.width else flp.height) > 0 ->
                    MeasureSpec.makeMeasureSpec(if (horizontal) flp.width else flp.height, MeasureSpec.EXACTLY)
                else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            val fixedCross = if (flp != null) (if (horizontal) flp.height else flp.width) else 0
            val cSpec = if (fixedCross > 0) MeasureSpec.makeMeasureSpec(fixedCross, MeasureSpec.EXACTLY)
                else childSpec(crossModeSpec, crossSize,
                    crossMode == "stretch" || ch.tag == "jsr-text-center")
                    .let { sp ->
                        // textAlign:'center' требует полной поперечной ширины
                        // даже в AT_MOST-родителе (иначе «25:00» прилипал).
                        if (ch.tag == "jsr-text-center" && !horizontal &&
                            crossSize > 0) MeasureSpec.makeMeasureSpec(crossSize, MeasureSpec.EXACTLY)
                        else sp
                    }
            if (horizontal) ch.measure(mSpec, cSpec) else ch.measure(cSpec, mSpec)
            if (weight > 0f) weighted += weight else used += mainOf(ch) + mainMargins(ch)
            maxCross = maxOf(maxCross, crossOf(ch) + crossMargins(ch))
        }
        val free = (mainSize - used).coerceAtLeast(0)
        if (weighted > 0f) {
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                val lp = ch.layoutParams as? LinearLayout.LayoutParams ?: continue
                if (lp.weight > 0f) {
                    val share = if (weightedChildren() > 0) (free * lp.weight / weighted).toInt() else 0
                    val mSpec = MeasureSpec.makeMeasureSpec(share.coerceAtLeast(0), MeasureSpec.EXACTLY)
                    val cSpec = childSpec(crossModeSpec, crossSize,
                        crossMode == "stretch" || ch.tag == "jsr-text-center")
                    if (horizontal) ch.measure(mSpec, cSpec) else ch.measure(cSpec, mSpec)
                    used += mainOf(ch) + mainMargins(ch)
                    maxCross = maxOf(maxCross, crossOf(ch) + crossMargins(ch))
                }
            }
        }
        val finalMain = when (mainMode) {
            MeasureSpec.EXACTLY -> mainSize
            else -> used
        }
        val finalCross = when {
            crossModeSpec == MeasureSpec.EXACTLY -> crossSize
            crossModeSpec == MeasureSpec.AT_MOST && crossSize > 0 -> maxCross.coerceAtMost(crossSize)
            else -> maxCross
        }
        setMeasuredDimension(if (horizontal) finalMain else finalCross, if (horizontal) finalCross else finalMain)
    }

    private fun weightedChildren(): Int {
        var n = 0
        for (i in 0 until childCount) {
            val lp = getChildAt(i).layoutParams as? LinearLayout.LayoutParams ?: continue
            if (lp.weight > 0f) n++
        }
        return n
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        val mainSize = if (horizontal) w else h
        val crossSize = if (horizontal) h else w
        var used = 0
        for (i in 0 until childCount) used += mainOf(getChildAt(i)) + mainMargins(getChildAt(i))
        var gap = 0; var start = 0
        when (spaceMode) {
            "center" -> start = ((mainSize - used) / 2).coerceAtLeast(0)
            "flexEnd" -> start = (mainSize - used).coerceAtLeast(0)
            "spaceAround" -> if (childCount > 0) { gap = (mainSize - used) / childCount; start = gap / 2 }
            "spaceBetween" -> if (childCount > 1) { gap = (mainSize - used) / (childCount - 1) }
        }
        var cursor = start
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            val mm = mainMargins(ch); val cm = crossMargins(ch)
            val cmSize = mainOf(ch)
            val crossPos = when (crossMode) {
                "center" -> ((crossSize - crossOf(ch)) / 2).coerceAtLeast(0)
                "flexEnd" -> (crossSize - crossOf(ch)).coerceAtLeast(0)
                else -> 0
            }
            val mlp = ch.layoutParams as? MarginLayoutParams
            if (horizontal) {
                val x = cursor + (mlp?.leftMargin ?: 0)
                val y = crossPos + (mlp?.topMargin ?: 0)
                ch.layout(x, y, x + cmSize, y + crossOf(ch))
            } else {
                val y = cursor + (mlp?.topMargin ?: 0)
                val x = crossPos + (mlp?.leftMargin ?: 0)
                ch.layout(x, y, x + crossOf(ch), y + cmSize)
            }
            cursor += cmSize + mm + if (spaceMode == "spaceAround") gap else gap
        }
    }
}

private fun flexProps(): (View, JsNode, NativeRenderer.EventSink) -> Unit = { v, n, _ ->
    val f = v as FlexLayout
    f.spaceMode = n.props.optString("mainAxisAlignment", "flexStart")
    f.crossMode = n.props.optString("crossAxisAlignment", "flexStart")
    f.spacing = NodeProps.pxOf(n.props, "spacing")
}

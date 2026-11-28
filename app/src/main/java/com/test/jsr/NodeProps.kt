package com.test.jsr

import android.view.ViewGroup
import org.json.JSONObject

/**
 * Pure node-prop helpers shared by the mapper registry (plan 6.1 A3).
 * No android.* imports: plain JVM unit tests cover them (JaCoCo-visible).
 */
internal object NodeProps {

    /** Text-bearing order of the reference: data, then text, then label. */
    fun textOf(props: JSONObject): String =
        props.optString("data", props.optString("text", props.optString("label", "")))

    /** textTransform of the reference: the renderer transforms before building the Text. */
    fun transformText(props: JSONObject): String {
        val text = textOf(props)
        return when (props.optString("textTransform")) {
            "uppercase" -> text.uppercase()
            "lowercase" -> text.lowercase()
            "capitalize" -> text.replaceFirstChar { it.uppercase() }
            else -> text
        }
    }

    /** First label of a tabBar tabs prop (reference: live-read first tab). */
    fun firstTab(props: JSONObject): String {
        val tabs = props.optJSONArray("tabs") ?: return ""
        return tabs.optString(0)
    }

    /** First present event key. */
    fun firstEvent(events: JSONObject, vararg keys: String): String? =
        keys.map { events.optString(it) }.firstOrNull { it.isNotEmpty() }

    /** Wire payload of change/submit events: {"value": <bool>} (reference _changeHandler). */
    fun valuePayload(value: Boolean): String = "{\"value\":$value}"

    /** Wire payload of change/submit events: {"value": <double>} (slider). */
    fun valuePayload(value: Double): String = "{\"value\":$value}"

    /** Wire payload of change/submit events: {"value": "<string>"}. */
    fun valuePayload(value: String): String = "{\"value\":" + JsStrings.quote(value) + "}"

    /** Tap events carry the payload prop of the node (default {}). */
    fun payloadOf(node: JsNode): String {
        val payload = node.props.optJSONObject("payload")
        return payload?.toString() ?: "{}"
    }

    /** Logical px to px with the renderer density factor (1.5 on the test device). */
    fun dp(d: Float): Int = (d * 1.5f).toInt()

    /** Numeric prop in px; absent/negative -> 0. */
    fun pxOf(props: JSONObject, key: String): Int {
        val v = props.optDouble(key, -1.0)
        if (v < 0) return 0
        return dp(v.toFloat())
    }

    /**
     * Локальная сборка (GT-P7510): box-инсет — число ИЛИ массив [t,r,b,l]
     * (контракт fa_widgets). Старый pxOf молча терял массивы — все отступы
     * виджетов ([16,20,16,8] и т.п.) выбрасывались.
     */
    fun boxInset(props: JSONObject, key: String): IntArray {
        val v = props.opt(key)
        if (v is Number) { val p = dp(v.toFloat()); return intArrayOf(p, p, p, p) }
        if (v is org.json.JSONArray && v.length() >= 4) {
            // Контракт fa_widgets: [left, top, right, bottom] (Flutter-порядок).
            fun d(i: Int) = dp(v.optDouble(i, 0.0).toFloat())
            return intArrayOf(d(0), d(1), d(2), d(3))
        }
        return intArrayOf(0, 0, 0, 0)
    }

    /** At least one of the two px sizes is present. */

    /**
     * lp с явными размерами, безопасные для ЛЮБОГО родителя: класс lp должен
     * совпадать с классом родителя, иначе LinearLayout.measureVertical кидает
     * ClassCastException (FrameLayout.LayoutParams → LinearLayout.LayoutParams,
     * крах кнопки Color в yolo-hello при patch-обновлении). До addView
     * (parent == null) MarginLayoutParams — addView конвертирует его сам.
     */
    fun sizedLp(v: android.view.View, w: Int, h: Int): ViewGroup.LayoutParams = when (v.parent) {
        is android.widget.LinearLayout -> android.widget.LinearLayout.LayoutParams(w, h)
        is android.widget.FrameLayout, is FillLayout -> android.widget.FrameLayout.LayoutParams(w, h)
        else -> ViewGroup.MarginLayoutParams(w, h)
    }

    fun hasSize(w: Int, h: Int): Boolean = w > 0 || h > 0

    /** radius prop in px; absent/negative -> -1 (no radius). */
    fun radiusPx(props: JSONObject): Float {
        val r = props.optDouble("borderRadius", -1.0)
        if (r < 0) return -1f
        return dp(r.toFloat()).toFloat()
    }

    /** decoration.color of container/card nodes. */
    fun decorationColor(props: JSONObject): String =
        props.optJSONObject("decoration")?.optString("color") ?: ""

    /** opacity prop clamped to [0,1]; absent -> 1.0 (no-op). */
    fun clampedAlpha(props: JSONObject): Float {
        val v = props.optDouble("opacity", 1.0)
        return v.coerceIn(0.0, 1.0).toFloat()
    }

    /** slider value mapped onto a 0..100 SeekBar scale. */
    fun sliderProgress(props: JSONObject): Int {
        val min = props.optDouble("min", 0.0)
        val max = props.optDouble("max", 100.0)
        val value = props.optDouble("value", min)
        if (max <= min) return 0
        val pct = ((value - min) / (max - min) * 100.0).coerceIn(0.0, 100.0)
        return pct.toInt()
    }

    /** unit-interval progress prop (linearProgressIndicator) mapped onto 0..100. */
    fun unitProgress(props: JSONObject): Int {
        val v = props.optDouble("value", 0.0).coerceIn(0.0, 1.0)
        return (v * 100.0).toInt()
    }

    /** Index of value in items; unknown values keep position 0. */
    fun indexOfItem(items: List<String>, value: String): Int {
        val i = items.indexOf(value)
        return if (i < 0) 0 else i
    }

    /** radio checked = value == groupValue (both strings; empty groupValue never matches). */
    fun radioChecked(props: JSONObject): Boolean {
        val value = props.optString("value")
        val group = props.optString("groupValue")
        return value.isNotEmpty() && value == group
    }

    /** dropdown items from items|options (array of strings or of {label|text|data}). */
    fun itemsOf(props: JSONObject): List<String> {
        val array = props.optJSONArray("items") ?: props.optJSONArray("options") ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            when (item) {
                is String -> out.add(item)
                is JSONObject -> out.add(textOf(item))
            }
        }
        return out
    }

    /** listTile lines: title (or data/label) and subtitle. */
    fun tileTitle(props: JSONObject): String {
        val title = props.optString("title")
        if (title.isNotEmpty()) return title
        return textOf(props)
    }

    fun tileSubtitle(props: JSONObject): String = props.optString("subtitle")
}

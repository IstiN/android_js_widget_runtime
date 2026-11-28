package com.test.jsr

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

/**
 * Локальная сборка (GT-P7510): нода `icon` — Material-иконки шрифтом
 * MaterialIcons-Regular (Flutter-таблица кодпоинтов в assets). Неизвестное
 * имя пробует варианты _outlined, _rounded, иначе — нейтральный глиф.
 * Иконки widget-набора с кастомными именами (flame, revenue, session...)
 * матчатся смежными Material-именами ниже, если есть.
 */
object MaterialIcons {
    private val cache = ConcurrentHashMap<String, Int>()
    private var typeface: Typeface? = null
    private var loaded = false

    /** Синонимы кастомных имён примеров → Material-имена. */
    private val aliases = mapOf(
        "flame" to "local_fire_department",
        "revenue" to "trending_up",
        "orders" to "shopping_cart",
        "session" to "schedule",
        "rating" to "star",
        "users" to "people",
        "countries" to "public",
        "bunny" to "cruelty_free",
        "elephant" to "pets",
    )

    fun typeface(ctx: Context): Typeface? {
        if (typeface == null) {
            typeface = try {
                Typeface.createFromAsset(ctx.assets, "fonts/MaterialIcons-Regular.otf")
            } catch (_: Exception) { null }
        }
        return typeface
    }

    fun codepoint(name: String): Int? {
        cache[name]?.let { return it }
        if (!loaded) {
            try {
                BufferedReader(InputStreamReader(ctx0?.assets?.open("fonts/material_codepoints.txt") ?: return null)).use { r ->
                    r.forEachLine { line ->
                        val i = line.indexOf(' ')
                        if (i > 0) cache.putIfAbsent(
                            line.substring(0, i),
                            line.substring(i + 1).toLong(16).toInt())
                    }
                }
                loaded = true
            } catch (_: Exception) { }
        }
        aliases[name]?.let { a -> cache[a]?.let { cache[name] = it; return it } }
        // Точный вариант, затем _outlined, затем _rounded.
        val exact = cache[name]
        if (exact != null) return exact
        for (suffix in listOf("_outlined", "_rounded")) {
            cache[name + suffix]?.let { cache[name] = it; return it }
        }
        return null
    }

    /** Контекст для чтения assets (задаётся первой фабрикой). */
    @Volatile var ctx0: Context? = null
}

/** `icon` — глиф Material-шрифта: {icon: name, color, size}. */
class IconView(context: Context) : TextView(context) {
    init {
        MaterialIcons.ctx0 = context
        MaterialIcons.typeface(context)?.let { typeface = it }
        gravity = Gravity.CENTER
    }

    fun setIcon(name: String, color: String?, sizePx: Int) {
        val cp = MaterialIcons.codepoint(name)
        if (cp == null) {
            text = "◦"; setTextColor(Color.GRAY)
        } else {
            text = String(Character.toChars(cp))
            if (color?.isNotEmpty() == true) {
                setTextColor(try { Color.parseColor(if (color.startsWith("#")) color else "#$color") } catch (_: Exception) { Color.WHITE })
            }
        }
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_PX, sizePx.toFloat(),
            resources.displayMetrics) / resources.displayMetrics.density
    }
}

/** `iconButton` — квадратная кнопка-иконка: {icon, color, size, onTap}. */
class IconButtonView(context: Context) : FrameLayout(context) {
    val glyph = IconView(context)

    init {
        addView(glyph, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        isClickable = true
        isFocusable = true
        foreground = RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            null, null)
    }
}

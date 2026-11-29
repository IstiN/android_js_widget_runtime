package com.test.jsr

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.VideoView
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker

/** Поиск Activity в цепочке ContextWrapper (для диалогов). */
internal fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Локальная сборка (GT-P7510): ноды хост-слотов получают настоящие
 * платформенные поверхности вместо пустых HostContractView:
 * webView → WebView, video → VideoView, map → osmdroid (OSM-тайлы),
 * audio_player → MediaPlayer-драйвер по пропсам.
 */
internal object MediaNodes {


    /** Явные width/height ноды хост-слота (иначе WRAP-родители схлопывают слот). */
    private fun applySlotSize(v: View, n: JsNode) {
        val w = NodeProps.pxOf(n.props, "width")
        val h = NodeProps.pxOf(n.props, "height")
        if (w > 0 || h > 0) {
            val lp = v.layoutParams ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            v.layoutParams = NodeProps.sizedLp(v,
                if (w > 0) w else lp.width,
                if (h > 0) h else lp.height)
        }
    }

    // ---- webView ----------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebView(v: View, n: JsNode) {
        applySlotSize(v, n)
        val slot = (v as HostContractView).slot
        var web = slot.getChildAt(0) as? WebView
        if (web == null) {
            web = WebView(slot.context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = WebViewClient()
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            slot.addView(web)
        }
        val src = n.props.optString("src")
        if (src.isNotEmpty() && web.url != src) web.loadUrl(src)
    }

    // ---- video ------------------------------------------------------------

    fun configureVideo(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        applySlotSize(v, n)
        val slot = (v as HostContractView).slot
        var card = slot.getChildAt(0) as? VideoCard
        if (card == null) {
            // OMX.Nvidia.h264.decode (GT-P7510) отдаёт кадры только в SurfaceView:
            // VideoView работает (кадры шли), но в скроле рисуется поверх всего.
            // Компромисс как у YouTube: карточка-превью с Play → fullscreen-диалог
            // с VideoView + MediaController (верхнее окно, скрол не задет).
            card = VideoCard(slot.context)
            card.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER)
            slot.addView(card)
        }
        val src = n.props.optString("src")
        if (src.isNotEmpty() && card.src != src) {
            card.src = src
            card.onError = n.props.optString("onError")
        }
    }

    /** Карточка-превью: тёмный градиент + круглая Play-кнопка. */
    class VideoCard(context: Context) : FrameLayout(context) {
        var src = ""
        var onError = ""

        init {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF0B1120.toInt(), 0xFF1E293B.toInt(), 0xFF0B1120.toInt()))
            val play = TextView(context).apply {
                text = "▶"
                textSize = 30f
                setTextColor(0xFF0F172A.toInt())
                gravity = Gravity.CENTER
                val d = resources.displayMetrics.density
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE2E8F0.toInt())
                }
                layoutParams = LayoutParams((72 * d).toInt(), (72 * d).toInt(), Gravity.CENTER)
            }
            addView(play)
            setOnClickListener { openPlayerDialog() }
        }

        private fun openPlayerDialog() {
            if (src.isEmpty()) return
            var ctx = context
            var hops = 0
            while (ctx !is android.app.Activity && ctx is android.content.ContextWrapper && hops < 6) {
                ctx = (ctx as android.content.ContextWrapper).baseContext; hops++
            }
            if (ctx !is android.app.Activity) return
            val dlg = android.app.Dialog(ctx)
            dlg.window?.setBackgroundDrawableResource(android.R.color.black)

            val video = VideoView(ctx)
            val mc = android.widget.MediaController(ctx)
            mc.setAnchorView(video)
            video.setMediaController(mc)
            video.setOnPreparedListener { mp -> mp.seekTo(1); mp.start() }
            video.setOnCompletionListener { dlg.dismiss() }
            dlg.setContentView(video, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT))
            dlg.setOnDismissListener { video.stopPlayback() }
            dlg.show()
            // После show(): до него параметры окна перезаписываются.
            dlg.window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            // asset-схему MediaPlayer не открывает — копия в cacheDir (ключ с
            // длиной asset инвалидирует старые копии при обновлении ролика).
            if (src.startsWith("file:///android_asset/")) {
                val name = src.removePrefix("file:///android_asset/")
                val len = ctx.assets.open(name).use { it.available().toLong() }
                val f = java.io.File(ctx.cacheDir, name.replace('/', '_') + "_$len")
                if (!f.exists() || f.length() == 0L) {
                    ctx.assets.open(name).use { input ->
                        f.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                video.setVideoPath(f.absolutePath)
            } else {
                video.setVideoURI(android.net.Uri.parse(src))
            }
        }
    }

    // ---- map (osmdroid) ----------------------------------------------------

    fun configureMap(v: View, n: JsNode, sink: NativeRenderer.EventSink) {
        applySlotSize(v, n)
        val slot = (v as HostContractView).slot
        var map = slot.getChildAt(0) as? MapView
        if (map == null) {
            Configuration.getInstance().userAgentValue = slot.context.packageName
            map = MapView(slot.context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            }
            // Тап по карте → контрактный onAction.
            map.overlays.add(0, MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                    n.props.optString("onTap").takeIf { it.isNotEmpty() }?.let {
                        sink.onAction(it, """{"lat":${p?.latitude},"lng":${p?.longitude}}""")
                    }
                    return true
                }
                override fun longPressHelper(p: GeoPoint?): Boolean = false
            }))
            slot.addView(map)
            // Собственные зум-кнопки M3-стиля: osmdroid CustomZoom рисует их
            // не по центру; держим вертикальную пару +/- у правого края,
            // по центру карты (жалоба «+/− не зацентрированы»).
            val zooms = android.widget.LinearLayout(slot.context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL)
                val d = slot.resources.displayMetrics.density
                setPadding(0, 0, (12 * d).toInt(), 0)
            }
            listOf("+" to 1.0, "−" to -1.0).forEach { (label, dz) ->
                val b = android.widget.TextView(slot.context).apply {
                    text = label
                    textSize = 22f
                    setTextColor(0xFFE2E8F0.toInt())
                    gravity = Gravity.CENTER
                    val d = slot.resources.displayMetrics.density
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xE6122B44.toInt())
                        setStroke((1 * d).toInt(), 0xFF475569.toInt())
                    }
                    setOnClickListener {
                        if (dz > 0) map.controller.zoomIn() else map.controller.zoomOut()
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        (40 * d).toInt(), (40 * d).toInt()).apply { setMargins(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
                }
                zooms.addView(b)
            }
            slot.addView(zooms)
        }
        val center = n.props.optJSONObject("center")
        val zoom = n.props.optDouble("zoom", 12.0)
        if (center != null) {
            map.controller.setZoom(zoom)
            map.controller.setCenter(GeoPoint(center.optDouble("lat", 0.0), center.optDouble("lng", 0.0)))
        }
        // Маркеры пересобираются на каждом re-render.
        map.overlays.removeAll { it is Marker }
        val markers = n.props.optJSONArray("markers")
        if (markers != null) {
            for (i in 0 until markers.length()) {
                val m = markers.optJSONObject(i) ?: continue
                val mk = Marker(map).apply {
                    position = GeoPoint(m.optDouble("lat", 0.0), m.optDouble("lng", 0.0))
                    title = m.optString("label")
                    id = m.optString("id")
                    setOnMarkerClickListener { _, marker ->
                        n.props.optString("onMarkerTap").takeIf { it.isNotEmpty() }?.let {
                            sink.onAction(it, """{"id":"${marker.id ?: ""}"}""")
                        }
                        true
                    }
                }
                map.overlays.add(mk)
            }
        }
        map.invalidate()
    }

    // ---- audio_player (zero-size driver node) ------------------------------

    fun configureAudio(v: View, n: JsNode) {
        v.layoutParams = v.layoutParams ?: FrameLayout.LayoutParams(0, 0)
        v.layoutParams = FrameLayout.LayoutParams(0, 0)
        var player = v.tag as? MediaPlayer
        if (player == null) {
            player = MediaPlayer()
            v.tag = player
        }
        val src = n.props.optString("src")
        val state = v.getTag(R.id.jsr_audio_state) as? JSONObject ?: JSONObject()
        if (src.isNotEmpty() && state.optString("src") != src) {
            state.put("src", src)
            try {
                player.reset()
                player.setDataSource(src)
                player.isLooping = n.props.optBoolean("loop", false)
                player.setAudioStreamType(AudioManager.STREAM_MUSIC)
                player.prepareAsync()
            } catch (_: Exception) { }
        }
        val playing = n.props.optBoolean("playing", false)
        if (state.optBoolean("playing") != playing) {
            state.put("playing", playing)
            try { if (playing) player.start() else player.pause() } catch (_: Exception) { }
        }
        val seek = n.props.optInt("seekToMs", -1)
        if (seek >= 0 && state.optInt("seek") != seek) {
            state.put("seek", seek)
            try { player.seekTo(seek) } catch (_: Exception) { }
        }
        val vol = n.props.optDouble("volume", 1.0)
        if (state.optDouble("vol") != vol) {
            state.put("vol", vol)
            try { player.setVolume(vol.toFloat(), vol.toFloat()) } catch (_: Exception) { }
        }
        v.setTag(R.id.jsr_audio_state, state)
    }
}

/** `aspectRatio` — контейнер, enforcing соотношение сторон: {aspectRatio, child}. */
class AspectRatioLayout(context: Context) : FrameLayout(context) {
    var ratio = 16f / 9f

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val wMode = MeasureSpec.getMode(widthSpec); val hMode = MeasureSpec.getMode(heightSpec)
        if (wMode == MeasureSpec.EXACTLY && hMode != MeasureSpec.EXACTLY) {
            val w = MeasureSpec.getSize(widthSpec)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((w / ratio).toInt(), MeasureSpec.EXACTLY))
            setMeasuredDimension(w, (w / ratio).toInt())
        } else if (hMode == MeasureSpec.EXACTLY && wMode != MeasureSpec.EXACTLY) {
            val h = MeasureSpec.getSize(heightSpec)
            setMeasuredDimension((h * ratio).toInt(), h)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec((h * ratio).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        } else {
            super.onMeasure(widthSpec, heightSpec)
        }
    }
}

/**
 * `animatedPositioned` — позиционируемый ребёнок Stack: {left, top, width,
 * height, child}. При re-render поля анимируются твином (кривая node.curve).
 */
class AnimatedPositionedView(context: Context) : FrameLayout(context) {
    fun apply(n: JsNode) {
        val dp = { x: Double -> (x * resources.displayMetrics.density).toInt() }
        val targetL = dp(n.props.optDouble("left", 0.0))
        val targetT = dp(n.props.optDouble("top", 0.0))
        val targetW = dp(n.props.optDouble("width", 40.0))
        val targetH = dp(n.props.optDouble("height", 40.0))
        val prev = tag as? IntArray
        if (prev == null) {
            tag = intArrayOf(targetL, targetT, targetW, targetH)
            layoutParams = LayoutParams(targetW, targetH, Gravity.NO_GRAVITY).apply {
                setMargins(targetL, targetT, 0, 0)
            }
            return
        }
        val from = prev.copyOf()
        tag = intArrayOf(targetL, targetT, targetW, targetH)
        val dur = n.props.optInt("duration", 250)
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = dur.coerceIn(0, 3000).toLong()
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                val lp = layoutParams as? LayoutParams ?: LayoutParams(0, 0)
                lp.width = (from[2] + (targetW - from[2]) * f).toInt()
                lp.height = (from[3] + (targetH - from[3]) * f).toInt()
                lp.setMargins(
                    (from[0] + (targetL - from[0]) * f).toInt(),
                    (from[1] + (targetT - from[1]) * f).toInt(), 0, 0)
                layoutParams = lp
            }
        }
        anim.start()
    }
}

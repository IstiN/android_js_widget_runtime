package com.test.jsr

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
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
            v.layoutParams = FrameLayout.LayoutParams(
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
        var video = slot.getChildAt(0) as? VideoView
        if (video == null) {
            video = VideoView(slot.context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER)
                if (n.props.optBoolean("controls", true)) {
                    setMediaController(android.widget.MediaController(slot.context))
                }
                // Первый кадр сразу после prepare (иначе surface остаётся
                // пустым до start()); ошибки — контрактный onError.
                setOnPreparedListener { mp ->
                    mp.seekTo(1)
                    if (n.props.optBoolean("autoPlay", false)) mp.start()
                }
                setOnErrorListener { _, what, extra ->
                    n.props.optString("onError").takeIf { it.isNotEmpty() }?.let {
                        sink.onAction(it, """{"what":$what,"extra":$extra}""")
                    }
                    true
                }
            }
            slot.addView(video)
        }
        val src = n.props.optString("src")
        val tag = video.tag as? JSONObject ?: JSONObject()
        if (src.isNotEmpty() && tag.optString("src") != src) {
            video.tag = tag.put("src", src)
            video.setVideoURI(android.net.Uri.parse(src))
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

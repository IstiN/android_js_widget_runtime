package com.test.jsr

import android.content.Context
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * scene3d: настоящий GL-рендер (ES 1.x fixed pipeline — родной путь Tegra 2).
 * JS-контракт (bootstrap-runtime.js): {kind, sceneId, payload}, kinds:
 * create/destroy/addModel/removeModel/setTransform/setTransforms.
 * До этого хост отвечал «not supported» и кубик 3d-game-dodge не рисовал.
 */
object SceneRegistry {
    val byScene = ConcurrentHashMap<String, Scene3dView>()

    /** create/addModel приходят от JS ДО mount ноды scene3d — копим и
     *  реплеим при регистрации вью (3d-game-dodge терял сцену целиком). */
    private val pending = ConcurrentHashMap<String, MutableList<Pair<String, String>>>()

    fun dispatch(kind: String, sceneId: String, payload: String): Boolean {
        val view = byScene[sceneId]
        if (view == null) {
            pending.getOrPut(sceneId) { java.util.Collections.synchronizedList(mutableListOf()) }
                .add(kind to payload)
            return false
        }
        view.handle(kind, payload)
        return true
    }

    fun register(sceneId: String, view: Scene3dView) {
        byScene[sceneId] = view
        val q = pending.remove(sceneId)
        q?.forEach { (k, p) -> view.handle(k, p) }
    }

    fun clear() {
        byScene.clear()
        pending.clear()
    }
}

class Scene3dView(context: Context) : GLSurfaceView(context) {
    val renderer = SceneRenderer()

    init {
        // ES 1.x (default client version) — fixed pipeline, GL10.
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun handle(kind: String, envPayload: String) {
        // dispatch кладёт {sceneId, payload:{...}} — рендеру нужен ВНУТРЕННИЙ payload
        val payload = try {
            JSONObject(envPayload).optJSONObject("payload")?.toString() ?: envPayload
        } catch (e: Exception) { envPayload }
        when (kind) {
            "create" -> {
                renderer.configure(payload)
                SceneRegistry.byScene[payloadSceneId(payload)] = this
            }
            "destroy" -> renderer.clearModels()
            "addModel" -> queueEvent { renderer.addModel(payload) }
            "removeModel" -> queueEvent {
                try { renderer.removeModel(org.json.JSONObject(payload).optString("modelId")) } catch (e: Exception) {}
            }
            "setTransform", "setTransforms" -> queueEvent { renderer.applyTransforms(payload) }
        }
    }

    private fun payloadSceneId(payload: String): String =
        try { JSONObject(payload).optString("sceneId", "main") } catch (e: Exception) { "main" }
}

class SceneRenderer : GLSurfaceView.Renderer {
    private var eyeX = 0f; private var eyeY = 12f; private var eyeZ = 14f
    private var tx = 0f; private var ty = 0f; private var tz = -4f
    private var fov = 55f
    private var lightX = 5f; private var lightY = 10f; private var lightZ = 8f
    private var lightColor = floatArrayOf(1f, 1f, 1f, 1f)
    private var ambient = 0.5f; private var diffuse = 0.7f
    private var configured = false
    private var frames = 0L

    private val models = LinkedHashMap<String, Model>()
    private val pendingOps = java.util.ArrayDeque<Runnable>()

    class Model(val modelId: String, val color: FloatArray) {
        var px = 0f; var py = 0f; var pz = 0f
        var rx = 0f; var ry = 0f; var rz = 0f
        var sx = 1f; var sy = 1f; var sz = 1f
    }

    fun configure(payload: String) {
        val o = try { JSONObject(payload) } catch (e: Exception) { return }
        o.optJSONObject("camera")?.let { c ->
            c.optJSONArray("position")?.let { eyeX = f(it,0); eyeY = f(it,1); eyeZ = f(it,2) }
            c.optJSONArray("target")?.let { tx = f(it,0); ty = f(it,1); tz = f(it,2) }
            fov = c.optDouble("fov", fov.toDouble()).toFloat()
        }
        o.optJSONObject("light")?.let { l ->
            l.optJSONArray("position")?.let { lightX = f(it,0); lightY = f(it,1); lightZ = f(it,2) }
            colorOf(l.optString("color", ""))?.let { lightColor = it }
            ambient = l.optDouble("ambient", ambient.toDouble()).toFloat()
            diffuse = l.optDouble("diffuse", diffuse.toDouble()).toFloat()
        }
        configured = true
    }

    private fun f(a: JSONArray, i: Int): Float = a.optDouble(i, 0.0).toFloat()

    fun clearModels() = models.clear()

    fun removeModel(modelId: String) {
        models.remove(modelId)
    }

    fun addModel(payload: String) {
        val o = try { JSONObject(payload) } catch (e: Exception) { return }
        val modelId = o.optString("modelId")
        if (modelId.isEmpty()) return
        val color = colorOf(o.optString("color", "")) ?: floatArrayOf(0.3f, 0.5f, 0.9f, 1f)
        val m = Model(modelId, color)
        o.optJSONArray("position")?.let { m.px = f(it,0); m.py = f(it,1); m.pz = f(it,2) }
        o.optJSONArray("scale")?.let { m.sx = f(it,0); m.sy = f(it,1); m.sz = f(it,2) }
        models[modelId] = m
    }

    /** setTransforms batch: {items:[{modelId, position?, rotation?, scale?}]}. */
    fun applyTransforms(payload: String) {
        val o = try { JSONObject(payload) } catch (e: Exception) { return }
        val items = o.optJSONArray("items") ?: return
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val m = models[it.optString("modelId")] ?: continue
            it.optJSONArray("position")?.let { a -> m.px = f(a,0); m.py = f(a,1); m.pz = f(a,2) }
            it.optJSONArray("rotation")?.let { a -> m.rx = f(a,0); m.ry = f(a,1); m.rz = f(a,2) }
            it.optJSONArray("scale")?.let { a -> m.sx = f(a,0); m.sy = f(a,1); m.sz = f(a,2) }
        }
    }

    private fun colorOf(hex: String): FloatArray? {
        if (hex.isEmpty()) return null
        val h = hex.removePrefix("#")
        return try {
            val v = h.toLong(16)
            floatArrayOf(
                ((v shr 16) and 0xFF) / 255f,
                ((v shr 8) and 0xFF) / 255f,
                (v and 0xFF) / 255f,
                if (h.length == 8) ((v shr 24) and 0xFF) / 255f else 1f)
        } catch (e: Exception) {
            null
        }
    }

    // ---- геометрия куба: 24 вершины (по 4 на грань, отдельные нормали) ----
    private val cubeVerts: FloatBuffer = floatBuffer(floatArrayOf(
        // front z+
        -1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f, 1f, -1f, 1f, 1f,
        // back z-
        1f, -1f, -1f, -1f, -1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f,
        // left x-
        -1f, -1f, -1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, -1f,
        // right x+
        1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f,
        // top y+
        -1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f,
        // bottom y-
        -1f, -1f, -1f, 1f, -1f, -1f, 1f, -1f, 1f, -1f, -1f, 1f))
    private val cubeNorms: FloatBuffer = floatBuffer(floatArrayOf(
        0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
        0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f,
        -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f,
        1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f,
        0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f,
        0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f))
    private val cubeIdx: ByteBuffer = byteBuffer(byteArrayOf(
        0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7, 8, 9, 10, 8, 10, 11,
        12, 13, 14, 12, 14, 15, 16, 17, 18, 16, 18, 19, 20, 21, 22, 20, 22, 23))

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mv = FloatArray(16)

    private fun floatBuffer(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(a); position(0)
        }

    private fun byteBuffer(a: ByteArray): ByteBuffer =
        ByteBuffer.allocateDirect(a.size).order(ByteOrder.nativeOrder()).apply { put(a); position(0) }

    override fun onSurfaceCreated(gl: GL10, config: EGLConfig?) {
        gl.glClearColor(0.043f, 0.067f, 0.125f, 1f) // #0B1120
        gl.glEnable(GL10.GL_DEPTH_TEST)
        gl.glEnable(GL10.GL_LIGHTING)
        gl.glEnable(GL10.GL_LIGHT0)
        gl.glEnable(GL10.GL_NORMALIZE)
        gl.glEnableClientState(GL10.GL_VERTEX_ARRAY)
        gl.glEnableClientState(GL10.GL_NORMAL_ARRAY)
    }

    override fun onSurfaceChanged(gl: GL10, width: Int, height: Int) {
        gl.glViewport(0, 0, width, height.coerceAtLeast(1))
        Matrix.perspectiveM(proj, 0, fov, width.toFloat() / height.coerceAtLeast(1), 0.1f, 300f)
    }

    override fun onDrawFrame(gl: GL10) {

        gl.glClear(GL10.GL_COLOR_BUFFER_BIT or GL10.GL_DEPTH_BUFFER_BIT)
        if (!configured) return
        Matrix.setLookAtM(view, 0, eyeX, eyeY, eyeZ, tx, ty, tz, 0f, 1f, 0f)
        gl.glMatrixMode(GL10.GL_PROJECTION)
        gl.glLoadMatrixf(proj, 0)
        gl.glMatrixMode(GL10.GL_MODELVIEW)

        gl.glLightfv(GL10.GL_LIGHT0, GL10.GL_POSITION, floatBuffer(
            floatArrayOf(lightX, lightY, lightZ, 1f)))
        gl.glLightfv(GL10.GL_LIGHT0, GL10.GL_AMBIENT, floatBuffer(
            floatArrayOf(ambient, ambient, ambient, 1f)))
        gl.glLightfv(GL10.GL_LIGHT0, GL10.GL_DIFFUSE, floatBuffer(
            floatArrayOf(lightColor[0] * diffuse, lightColor[1] * diffuse, lightColor[2] * diffuse, 1f)))
        gl.glEnable(GL10.GL_CULL_FACE)

        for (m in models.values) {
            Matrix.setIdentityM(modelM, 0)
            Matrix.translateM(modelM, 0, m.px, m.py, m.pz)
            Matrix.rotateM(modelM, 0, m.rx, 1f, 0f, 0f)
            Matrix.rotateM(modelM, 0, m.ry, 0f, 1f, 0f)
            Matrix.rotateM(modelM, 0, m.rz, 0f, 0f, 1f)
            Matrix.scaleM(modelM, 0, m.sx * 0.5f, m.sy * 0.5f, m.sz * 0.5f) // cube half-extent 1
            Matrix.multiplyMM(mv, 0, view, 0, modelM, 0)
            gl.glLoadMatrixf(mv, 0)
            gl.glMaterialfv(GL10.GL_FRONT_AND_BACK, GL10.GL_AMBIENT_AND_DIFFUSE, m.color, 0)
            gl.glVertexPointer(3, GL10.GL_FLOAT, 0, cubeVerts)
            gl.glNormalPointer(GL10.GL_FLOAT, 0, cubeNorms)
            gl.glDrawElements(GL10.GL_TRIANGLES, 36, GL10.GL_UNSIGNED_BYTE, cubeIdx)
        }
    }
}

/** Регистрация фабрики/конфигуратора scene3d (вызывается из NodeMappers). */
object Scene3dMapper {
    val factory: (Context) -> View = { c -> Scene3dView(c) }

    fun configure(v: View, n: JsNode) {
        val view = v as Scene3dView
        SceneRegistry.register(n.props.optString("id", "main"), view)
    }
}

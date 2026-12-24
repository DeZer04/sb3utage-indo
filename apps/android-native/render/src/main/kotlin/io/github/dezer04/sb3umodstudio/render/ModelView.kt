package io.github.dezer04.sb3umodstudio.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLSurfaceView
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector

/**
 * The character viewer's surface: GLES 3.0, the OrbitControls gestures of the studio on touch (one finger rotates,
 * a pinch zooms, two fingers pan, double tap centres the camera, a tap picks).
 */
@SuppressLint("ViewConstructor")
class ModelView(context: Context, val onTap: ((Float, Float) -> Unit)? = null) : GLSurfaceView(context) {
    val renderer: ModelRenderer

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 24, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(false)
        renderer = ModelRenderer(this)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
    }

    /** set while an import is placed by hand: one finger moves it (fractions of the view's height) instead of turning the camera */
    @Volatile var onDrag: ((Double, Double) -> Unit)? = null
    private var lastX = 0f; private var lastY = 0f; private var fingers = 0
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { val f = d.scaleFactor.toDouble(); queueEvent { renderer.camera.dolly(1 / f) }; requestRender(); return true }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { renderer.fit(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(e.x, e.y); return true }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e); gestures.onTouchEvent(e)
        val x = (0 until e.pointerCount).map { e.getX(it) }.average().toFloat(); val y = (0 until e.pointerCount).map { e.getY(it) }.average().toFloat()
        if (e.pointerCount != fingers || e.actionMasked == MotionEvent.ACTION_DOWN) { fingers = e.pointerCount; lastX = x; lastY = y; return true }
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = x - lastX; val dy = y - lastY; lastX = x; lastY = y
            val h = height.coerceAtLeast(1).toDouble()
            val drag = onDrag
            if (fingers == 1 && drag != null) drag(dx / h, dy / h)
            else if (fingers == 1) queueEvent { renderer.camera.orbit(2 * Math.PI * dx / h, 2 * Math.PI * dy / h) }
            else queueEvent { renderer.camera.pan(dx / h, dy / h) }
            requestRender()
        }
        return true
    }
}

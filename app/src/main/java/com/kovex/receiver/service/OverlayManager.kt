package com.kovex.receiver.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class OverlayManager(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cursorView: View? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    var cursorX: Float = 400f; private set
    var cursorY: Float = 300f; private set

    private var dimmerView: View? = null
    private var lockView: View? = null
    private var toastView: TextView? = null
    private var photoView: ImageView? = null
    private var whiteboardView: WhiteboardOverlayView? = null

    private val slideshowBitmaps = mutableListOf<Bitmap>()
    private var slideshowIndex = 0
    private var slideshowRunning = false

    private val hideToastRunnable = Runnable { removeToast() }
    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (!slideshowRunning || slideshowBitmaps.isEmpty()) return
            slideshowIndex = (slideshowIndex + 1) % slideshowBitmaps.size
            showPhotoBitmap(slideshowBitmaps[slideshowIndex], keepSlideshow = true)
            mainHandler.postDelayed(this, 4500L)
        }
    }

    fun canDrawOverlay(): Boolean = Settings.canDrawOverlays(context)
    private fun overlayType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    fun moveCursor(dx: Float, dy: Float, screenW: Int, screenH: Int) {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (cursorView == null) {
                val dot = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#06B6D4"))
                        setStroke(4, Color.WHITE)
                    }
                }
                val params = WindowManager.LayoutParams(
                    36, 36, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply { gravity = Gravity.TOP or Gravity.START; x = cursorX.toInt(); y = cursorY.toInt() }
                cursorView = dot; cursorParams = params
                try { wm.addView(dot, params) } catch (_: Exception) { cursorView = null }
            }
            cursorX = (cursorX + dx).coerceIn(0f, screenW.toFloat())
            cursorY = (cursorY + dy).coerceIn(0f, screenH.toFloat())
            cursorParams?.let { p ->
                p.x = cursorX.toInt(); p.y = cursorY.toInt()
                try { wm.updateViewLayout(cursorView, p) } catch (_: Exception) {}
            }
        }
    }

    fun setDimmerLevel(percent: Int) {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (percent <= 0) {
                dimmerView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
                dimmerView = null; return@post
            }
            val alpha = ((percent.coerceIn(0, 85) / 100f) * 255).toInt()
            if (dimmerView == null) {
                val v = View(context).apply { setBackgroundColor(Color.argb(alpha, 0, 0, 0)) }
                val p = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                dimmerView = v
                try { wm.addView(v, p) } catch (_: Exception) { dimmerView = null }
            } else dimmerView?.setBackgroundColor(Color.argb(alpha, 0, 0, 0))
        }
    }

    fun setChildLock(locked: Boolean, message: String = "Screen Locked by Kovex Remote") {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (!locked) {
                lockView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
                lockView = null; return@post
            }
            if (lockView != null) return@post
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#F5090D16")); setPadding(48, 48, 48, 48)
                addView(TextView(context).apply { text = "🔒"; textSize = 52f; gravity = Gravity.CENTER })
                addView(TextView(context).apply { text = message; textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(0, 20, 0, 0) })
                addView(TextView(context).apply { text = "Unlock from Kovex Remote"; textSize = 14f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER; setPadding(0, 12, 0, 0) })
            }
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(), WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT
            )
            lockView = box
            try { wm.addView(box, p) } catch (_: Exception) { lockView = null }
        }
    }

    fun showBannerMessage(msg: String) {
        if (!canDrawOverlay()) return
        mainHandler.post {
            removeToast()
            val tv = TextView(context).apply {
                text = "Kovex: $msg"; textSize = 18f; setTextColor(Color.WHITE); setPadding(36, 22, 36, 22)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E6141E33"))
                    setStroke(2, Color.parseColor("#06B6D4"))
                    cornerRadius = 28f
                }
            }
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.END; x = 32; y = 48 }
            toastView = tv
            try { wm.addView(tv, p); mainHandler.postDelayed(hideToastRunnable, 6000L) } catch (_: Exception) { toastView = null }
        }
    }

    private fun removeToast() {
        mainHandler.removeCallbacks(hideToastRunnable)
        toastView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        toastView = null
    }

    fun showPhotoBitmap(bmp: Bitmap, keepSlideshow: Boolean = false) {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (!keepSlideshow) { slideshowRunning = false; mainHandler.removeCallbacks(slideshowRunnable) }
            if (photoView == null) {
                val iv = ImageView(context).apply { setBackgroundColor(Color.BLACK); scaleType = ImageView.ScaleType.FIT_CENTER }
                val p = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                photoView = iv
                try { wm.addView(iv, p) } catch (_: Exception) { photoView = null }
            }
            photoView?.setImageBitmap(bmp)
        }
    }

    fun addSlideshowBitmap(bmp: Bitmap) {
        mainHandler.post {
            slideshowBitmaps.add(bmp)
            if (!slideshowRunning) {
                slideshowRunning = true; slideshowIndex = slideshowBitmaps.lastIndex
                showPhotoBitmap(bmp, keepSlideshow = true)
                mainHandler.postDelayed(slideshowRunnable, 4500L)
            }
        }
    }

    fun closePhotoViewer() {
        mainHandler.post {
            slideshowRunning = false; mainHandler.removeCallbacks(slideshowRunnable); slideshowBitmaps.clear()
            photoView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            photoView = null
        }
    }

    fun drawWhiteboardStroke(nx1: Float, ny1: Float, nx2: Float, ny2: Float, colorHex: String) {
        if (!canDrawOverlay()) return
        mainHandler.post {
            if (whiteboardView == null) {
                val wb = WhiteboardOverlayView(context)
                val p = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                whiteboardView = wb
                try { wm.addView(wb, p) } catch (_: Exception) { whiteboardView = null }
            }
            whiteboardView?.addSegment(nx1, ny1, nx2, ny2, colorHex)
        }
    }

    fun clearWhiteboard(close: Boolean = false) {
        mainHandler.post {
            if (close) {
                whiteboardView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
                whiteboardView = null
            } else whiteboardView?.clearBoard()
        }
    }

    fun destroyAll() {
        mainHandler.post {
            removeToast(); closePhotoViewer(); clearWhiteboard(true); setDimmerLevel(0); setChildLock(false)
            cursorView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            cursorView = null
        }
    }

    private class WhiteboardOverlayView(context: Context) : FrameLayout(context) {
        private data class Seg(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: Int)
        private val segs = mutableListOf<Seg>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; strokeCap = Paint.Cap.ROUND }
        init { setBackgroundColor(Color.parseColor("#B8090D16")); setWillNotDraw(false) }
        fun addSegment(nx1: Float, ny1: Float, nx2: Float, ny2: Float, colorHex: String) {
            segs.add(Seg(nx1, ny1, nx2, ny2, try { Color.parseColor(colorHex) } catch (_: Exception) { Color.CYAN }))
            invalidate()
        }
        fun clearBoard() { segs.clear(); invalidate() }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat()
            for (s in segs) { paint.color = s.color; canvas.drawLine(s.x1 * w, s.y1 * h, s.x2 * w, s.y2 * h, paint) }
        }
    }
}

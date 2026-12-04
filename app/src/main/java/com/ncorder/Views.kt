package com.ncorder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

// Simple black-and-white icons drawn by hand, so the app needs no image files.
class IconView(c: Context, var kind: Int) : View(c) {
    // 0 flash on, 1 flash off, 2 effects, 3 menu
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2.2f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(cv: Canvas) {
        val s = minOf(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        when (kind) {
            0, 1 -> {
                val u = s / 24f
                val path = Path().apply {
                    moveTo(cx + 2 * u, cy - 11 * u); lineTo(cx - 6 * u, cy + 1 * u); lineTo(cx, cy + 1 * u)
                    lineTo(cx - 2 * u, cy + 11 * u); lineTo(cx + 6 * u, cy - 2 * u); lineTo(cx, cy - 2 * u); close()
                }
                p.style = if (kind == 0) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                cv.drawPath(path, p)
                p.style = Paint.Style.STROKE
                if (kind == 1) cv.drawLine(cx - 9 * u, cy - 11 * u, cx + 9 * u, cy + 11 * u, p)
            }
            2 -> {
                val r = s / 5.2f
                cv.drawCircle(cx, cy - r * 0.9f, r, p)
                cv.drawCircle(cx - r, cy + r * 0.7f, r, p)
                cv.drawCircle(cx + r, cy + r * 0.7f, r, p)
            }
            else -> {
                val w = s * 0.34f
                for (i in -1..1) cv.drawLine(cx - w, cy + i * s * 0.2f, cx + w, cy + i * s * 0.2f, p)
            }
        }
    }
}

class GridView(c: Context) : View(c) {
    private val p = Paint().apply { color = Color.argb(150, 255, 255, 255); strokeWidth = resources.displayMetrics.density }
    override fun onDraw(cv: Canvas) {
        for (i in 1..2) {
            cv.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), p)
            cv.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, p)
        }
    }
}

// Tap = photo. Hold 1 s = video starts and keeps going after you let go (tap again to stop).
// Keep holding past 3 s = video only runs while your finger stays down.
class ShutterView(c: Context) : View(c) {
    interface Listener { fun onPhoto(); fun onStart(); fun onStop() }

    var listener: Listener? = null
    var recording = false
        set(v) { field = v; invalidate() }
    private val h = Handler(Looper.getMainLooper())
    private var down = false
    private var started = false
    private var push = false
    private var swallow = false
    private var downAt = 0L
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(58, 58, 58) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val prog = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND }
    private val startR = Runnable { if (down) { started = true; listener?.onStart(); h.postDelayed(pushR, 2000) } }
    private val pushR = Runnable { if (down && started) { push = true; invalidate() } }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (recording) { listener?.onStop(); swallow = true; return true }
                down = true; started = false; push = false
                downAt = SystemClock.uptimeMillis()
                h.postDelayed(startR, 1000)
                postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swallow) { swallow = false; return true }
                val was = down
                down = false
                h.removeCallbacks(startR); h.removeCallbacks(pushR)
                if (was) {
                    if (started) { if (push) listener?.onStop() }
                    else if (e.actionMasked == MotionEvent.ACTION_UP) listener?.onPhoto()
                }
                invalidate()
            }
        }
        return true
    }

    override fun onDraw(cv: Canvas) {
        val s = minOf(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        ring.strokeWidth = s * 0.07f; prog.strokeWidth = s * 0.07f
        val r = s * 0.46f
        cv.drawCircle(cx, cy, r, ring)
        if (recording) {
            val q = s * 0.17f
            cv.drawRoundRect(RectF(cx - q, cy - q, cx + q, cy + q), s * 0.05f, s * 0.05f, fill)
            if (push) cv.drawCircle(cx, cy, r, prog)
        } else {
            cv.drawCircle(cx, cy, s * (if (down) 0.33f else 0.37f), fill)
            if (down) {
                val t = ((SystemClock.uptimeMillis() - downAt) / 1000f).coerceIn(0f, 1f)
                cv.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * t, false, prog)
                if (t < 1f) postInvalidateOnAnimation()
            }
        }
    }
}

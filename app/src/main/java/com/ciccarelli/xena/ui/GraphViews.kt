/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.ciccarelli.xena.R
import com.ciccarelli.xena.spectrum.SpectrumPoints
import com.ciccarelli.xena.spectrum.StereoMeter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What the graphs of the analyzer share: colours, pens and the bar of the phase correlation. */
abstract class GraphView(context: Context) : View(context) {
    protected val density = resources.displayMetrics.density
    protected val grid = line(R.color.xena_surface, 1f)
    protected val axis = line(R.color.xena_track, 1f)
    protected val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.xena_muted)
        textSize = 11 * density
        textAlign = Paint.Align.CENTER
    }
    protected val path = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    protected fun line(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = context.getColor(color)
        style = Paint.Style.STROKE
        strokeWidth = width * density
        strokeJoin = Paint.Join.ROUND
    }

    protected fun fill(color: Int, alpha: Int = 255) = fill.apply {
        this.color = context.getColor(color)
        this.alpha = alpha
    }

    /** At the bottom of the view, from −1 (red side) to +1: returns the height it takes. */
    protected fun correlationBar(canvas: Canvas, value: Float): Float {
        val edge = 14 * density
        val thick = 8 * density
        val top = height - 30 * density
        val middle = width / 2f
        canvas.drawRoundRect(edge, top, width - edge, top + thick, thick / 2, thick / 2, fill(R.color.xena_surface))
        if (!value.isNaN()) {
            val at = middle + (middle - edge) * value
            canvas.drawRect(min(middle, at), top, max(middle, at), top + thick, fill(if (value < 0) R.color.xena_red else R.color.xena_violet))
            canvas.drawRect(at - density, top - 3 * density, at + density, top + thick + 3 * density, fill(R.color.xena_text))
        }
        val text = height - 4 * density
        canvas.drawText("−1", edge + 6 * density, text, label)
        canvas.drawText("0", middle, text, label)
        canvas.drawText("+1", width - edge - 6 * density, text, label)
        return 40 * density
    }
}

/** Phase correlation of the two channels at each frequency, and of the whole sound in the bar below. */
class CorrelationView(context: Context) : GraphView(context) {
    class Frame(val hz: DoubleArray, val values: FloatArray, val whole: Float)

    @Volatile private var frame: Frame? = null
    private val curve = line(R.color.xena_accent_light, 1.5f)

    /** From any thread. */
    fun show(f: Frame) {
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val left = 30 * density
        val right = width - 8 * density
        val top = 6 * density
        val bar = correlationBar(canvas, frame?.whole ?: Float.NaN)
        val bottom = height - bar - 24 * density
        fun x(hz: Double) = left + (right - left) * (ln(hz / SpectrumPoints.MIN_HZ) / ln(SpectrumPoints.MAX_HZ / SpectrumPoints.MIN_HZ)).toFloat()
        fun y(v: Float) = top + (bottom - top) * (1 - v) / 2
        for (hz in SpectrumView.LINES) canvas.drawLine(x(hz), top, x(hz), bottom, grid)
        for ((hz, text) in SpectrumView.LABELS) {
            canvas.drawText(text, x(hz).coerceAtMost(width - label.measureText(text) / 2), bottom + 15 * density, label)
        }
        for ((v, text) in LEVELS) {
            canvas.drawLine(left, y(v), right, y(v), if (v == 0f) axis else grid)
            canvas.drawText(text, left / 2, y(v) + label.textSize / 3, label)
        }
        val f = frame ?: return
        // filled from zero: what is below it is out of phase
        val step = (right - left) / (f.values.size - 1)
        for (i in f.values.indices) {
            val v = f.values[i]
            if (v.isNaN()) continue
            val at = left + i * step
            canvas.drawRect(at - step / 2, min(y(v), y(0f)), at + step / 2, max(y(v), y(0f)), fill(if (v < 0) R.color.xena_red else R.color.xena_violet, 90))
        }
        path.rewind()
        var drawing = false
        for (i in f.values.indices) {
            val v = f.values[i]
            if (v.isNaN()) {
                drawing = false
            } else {
                val at = left + i * step
                if (drawing) path.lineTo(at, y(v)) else path.moveTo(at, y(v))
                drawing = true
            }
        }
        canvas.drawPath(path, curve)
    }

    private companion object {
        val LEVELS = listOf(1f to "+1", 0.5f to "+0.5", 0f to "0", -0.5f to "−0.5", -1f to "−1")
    }
}

/**
 * Goniometer: every pair of samples is a point, turned by 45 degrees as on the vectorscopes of the
 * studios. A mono sound is a vertical line, a single channel a diagonal one, opposite phase a
 * horizontal one. The size follows the level, so that the shape can be read also in quiet passages.
 */
class GoniometerView(context: Context) : GraphView(context) {
    /** [points]: x and y of each pair, full scale ±1; [count] pairs. */
    class Frame(val points: FloatArray, val count: Int, val correlation: Float)

    @Volatile private var frame: Frame? = null
    private var reach = 1f // the farthest point, falling slowly
    private var drawn = FloatArray(0)
    private val dots = line(R.color.xena_accent_light, 1.6f).apply {
        alpha = 130
        strokeCap = Paint.Cap.ROUND
    }

    /** From any thread. */
    fun show(f: Frame) {
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val f = frame
        val bar = correlationBar(canvas, f?.correlation ?: Float.NaN)
        val cx = width / 2f
        val cy = (height - bar) / 2
        val radius = min(cx, cy) - 20 * density
        val diagonal = radius * 0.7071f
        canvas.drawCircle(cx, cy, radius, grid)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, axis)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, grid)
        canvas.drawLine(cx - diagonal, cy - diagonal, cx + diagonal, cy + diagonal, axis)
        canvas.drawLine(cx - diagonal, cy + diagonal, cx + diagonal, cy - diagonal, axis)
        canvas.drawText("M", cx, cy - radius - 5 * density, label)
        canvas.drawText(context.getString(R.string.analyzer_l), cx - diagonal - 10 * density, cy - diagonal - 4 * density, label)
        canvas.drawText(context.getString(R.string.analyzer_r), cx + diagonal + 10 * density, cy - diagonal - 4 * density, label)
        if (f == null) return
        var far = 0f
        for (i in 0 until f.count) {
            val x = f.points[2 * i]
            val y = f.points[2 * i + 1]
            far = max(far, x * x + y * y)
        }
        reach = max(kotlin.math.sqrt(far), reach * 0.99f).coerceAtLeast(0.001f)
        if (drawn.size < f.count * 2) drawn = FloatArray(f.count * 2)
        for (i in 0 until f.count) {
            drawn[2 * i] = cx + f.points[2 * i] / reach * radius
            drawn[2 * i + 1] = cy - f.points[2 * i + 1] / reach * radius
        }
        canvas.drawPoints(drawn, 0, f.count * 2, dots)
    }
}

/**
 * Stereo scope: how loud the sound is in each direction, from left to right, on a half circle. The
 * two lower corners, beyond the single channels, are sounds in opposite phase.
 */
class StereoScopeView(context: Context) : GraphView(context) {
    class Frame(val spread: FloatArray, val correlation: Float)

    @Volatile private var frame: Frame? = null
    private val outline = line(R.color.xena_accent_light, 1.5f)

    /** From any thread. */
    fun show(f: Frame) {
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val f = frame
        val bar = correlationBar(canvas, f?.correlation ?: Float.NaN)
        val room = height - bar
        val radius = min(width / 2f - 24 * density, room - 34 * density)
        val cx = width / 2f
        val cy = (room + radius) / 2 + 4 * density
        fun x(degrees: Double, r: Float) = cx + r * sin(degrees * PI / 180).toFloat()
        fun y(degrees: Double, r: Float) = cy - r * cos(degrees * PI / 180).toFloat()
        // opposite phase
        for (start in floatArrayOf(180f, 315f)) {
            canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, start, 45f, true, fill(R.color.xena_red, 28))
        }
        for (part in 1..3) {
            val r = radius * part / 3
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 180f, 180f, false, grid)
        }
        canvas.drawLine(cx - radius, cy, cx + radius, cy, grid)
        for (degrees in doubleArrayOf(-45.0, 0.0, 45.0)) canvas.drawLine(cx, cy, x(degrees, radius), y(degrees, radius), axis)
        val out = radius + 12 * density
        canvas.drawText(context.getString(R.string.analyzer_l), x(-45.0, out), y(-45.0, out), label)
        canvas.drawText(context.getString(R.string.analyzer_r), x(45.0, out), y(45.0, out), label)
        canvas.drawText("M", cx, cy - radius - 6 * density, label)
        if (f == null) return
        path.rewind()
        path.moveTo(cx, cy)
        val n = f.spread.size
        for (i in 0..n) {
            val degrees = -90 + 180.0 * i / n
            val r = radius * f.spread[i % n]
            path.lineTo(x(degrees, r), y(degrees, r))
        }
        path.close()
        canvas.drawPath(path, fill(R.color.xena_violet, 120))
        canvas.drawPath(path, outline)
    }
}

/** Peak meter: for each channel the true peak, with the highest of the last moments, and the RMS inside it. */
class PeakMeterView(context: Context) : GraphView(context) {
    class Frame(val left: StereoMeter.Level, val right: StereoMeter.Level)

    @Volatile private var frame: Frame? = null

    /** From any thread. */
    fun show(f: Frame) {
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val top = 10 * density
        val bottom = height - 26 * density
        val cx = width / 2f
        val gap = 22 * density // the scale, between the two channels
        val wide = min(90 * density, cx - gap - 12 * density)
        fun y(db: Float) = top + (bottom - top) * ((TOP_DB - db) / (TOP_DB - BOTTOM_DB)).coerceIn(0f, 1f)
        for (db in SCALE) {
            canvas.drawLine(cx - gap - wide, y(db.toFloat()), cx - gap, y(db.toFloat()), grid)
            canvas.drawLine(cx + gap, y(db.toFloat()), cx + gap + wide, y(db.toFloat()), grid)
            canvas.drawText(if (db < 0) "−${-db}" else if (db > 0) "+$db" else "0", cx, y(db.toFloat()) + label.textSize / 3, label)
        }
        fun channel(from: Float, name: Int, level: StereoMeter.Level?) {
            val to = from + wide
            canvas.drawText(context.getString(name), (from + to) / 2, height - 8 * density, label)
            canvas.drawRect(from, top, to, bottom, fill(R.color.xena_surface, 150))
            if (level == null) return
            canvas.drawRect(from, y(level.peak), to, bottom, fill(R.color.xena_accent))
            // above 0 dBTP the sound can distort
            if (level.peak > 0) canvas.drawRect(from, y(level.peak), to, y(0f), fill(R.color.xena_red))
            val inner = wide / 4
            canvas.drawRect(from + inner, y(level.rms), to - inner, bottom, fill(R.color.xena_violet))
            if (level.held > BOTTOM_DB) {
                val at = y(level.held)
                canvas.drawRect(from, at - density, to, at + density, fill(if (level.held > 0) R.color.xena_red else R.color.xena_text))
            }
        }
        channel(cx - gap - wide, R.string.analyzer_l, frame?.left)
        channel(cx + gap, R.string.analyzer_r, frame?.right)
    }

    private companion object {
        const val TOP_DB = 3f
        const val BOTTOM_DB = -60f
        val SCALE = intArrayOf(3, 0, -3, -6, -10, -15, -20, -30, -40, -50, -60)
    }
}

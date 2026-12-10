/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.ciccarelli.xena.R
import com.ciccarelli.xena.info.Curve
import com.ciccarelli.xena.info.Streaming
import com.ciccarelli.xena.spectrum.SpectrumPoints
import com.ciccarelli.xena.spectrum.StereoMeter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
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

    /** What the colours mean, in a line centred on [x]. The entries without a bar are drawn as a line. */
    protected fun legend(canvas: Canvas, x: Float, baseline: Float, vararg items: Item) {
        val mark = 10 * density
        val gap = 5 * density
        val space = 16 * density
        val texts = items.map { context.getString(it.text) }
        var at = x - (texts.sumOf { label.measureText(it).toDouble() }.toFloat() + items.size * (mark + gap) + (items.size - 1) * space) / 2
        val align = label.textAlign
        label.textAlign = Paint.Align.LEFT
        items.forEachIndexed { i, item ->
            val middle = baseline - label.textSize / 3
            val half = (if (item.bar) mark / 2 else density)
            canvas.drawRect(at, middle - half, at + mark, middle + half, fill(item.color))
            canvas.drawText(texts[i], at + mark + gap, baseline, label)
            at += mark + gap + label.measureText(texts[i]) + space
        }
        label.textAlign = align
    }

    protected class Item(val color: Int, val text: Int, val bar: Boolean = true)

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
        val bottom = height - 48 * density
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
            canvas.drawText(context.getString(name), (from + to) / 2, bottom + 17 * density, label)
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
        legend(
            canvas, cx, height - 8 * density,
            Item(R.color.xena_accent, R.string.info_true_peak),
            Item(R.color.xena_violet, R.string.spectrum_rms),
            Item(R.color.xena_text, R.string.peak_meter_held, bar = false),
        )
    }

    private companion object {
        const val TOP_DB = 3f
        const val BOTTOM_DB = -60f
        val SCALE = intArrayOf(3, 0, -3, -6, -10, -15, -20, -30, -40, -50, -60)
    }
}

/**
 * Loudness of what is playing: momentary (400 ms), short-term (3 s) and integrated since the
 * measurement started, as bars with their numbers, and the −14 LUFS of the streaming services.
 */
class LoudnessView(context: Context) : GraphView(context) {
    /** LUFS, and LU for [range]; null: not enough sound yet. */
    class Frame(
        val momentary: Double?,
        val shortTerm: Double?,
        val integrated: Double?,
        val topMomentary: Double?,
        val topShortTerm: Double?,
        val range: Double?,
    )

    @Volatile private var frame: Frame? = null
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.xena_text)
        textSize = 22 * density
        textAlign = Paint.Align.CENTER
    }
    private val target = line(R.color.xena_text, 1f).apply { pathEffect = DashPathEffect(floatArrayOf(5 * density, 4 * density), 0f) }

    /** From any thread. */
    fun show(f: Frame) {
        frame = f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val left = 30 * density
        val right = width - 40 * density
        val top = 10 * density
        val bottom = height - 72 * density
        fun y(v: Double) = top + (bottom - top) * ((TOP - v) / (TOP - BOTTOM)).coerceIn(0.0, 1.0).toFloat()
        for (v in 0 downTo -50 step 10) {
            canvas.drawLine(left, y(v.toDouble()), right, y(v.toDouble()), grid)
            canvas.drawText(if (v < 0) "−${-v}" else "0", left / 2, y(v.toDouble()) + label.textSize / 3, label)
        }
        val f = frame
        val part = (right - left) / 3
        val wide = min(part * 0.6f, 90 * density)
        fun column(i: Int, name: Int, value: Double?, color: Int, below: String) {
            val x = left + part * (i + 0.5f)
            canvas.drawRect(x - wide / 2, top, x + wide / 2, bottom, fill(R.color.xena_surface, 150))
            if (value != null) canvas.drawRect(x - wide / 2, y(value), x + wide / 2, bottom, fill(color))
            canvas.drawText(context.getString(name), x, bottom + 17 * density, label)
            canvas.drawText(if (value == null) "–" else shown(value), x, bottom + 42 * density, number)
            canvas.drawText(below, x, bottom + 60 * density, label)
        }
        fun loudest(v: Double?) = if (v == null) "" else context.getString(R.string.loudness_max, shown(v))
        column(0, R.string.loudness_m, f?.momentary, R.color.xena_accent, loudest(f?.topMomentary))
        column(1, R.string.loudness_s, f?.shortTerm, R.color.xena_accent_light, loudest(f?.topShortTerm))
        val range = f?.range
        column(2, R.string.info_lufs_i, f?.integrated, R.color.xena_violet, if (range == null) "" else context.getString(R.string.loudness_range, tenths(range)))
        val at = y(Streaming.TARGET)
        path.rewind() // a dashed line is drawn as a path
        path.moveTo(left, at)
        path.lineTo(right, at)
        canvas.drawPath(path, target)
        canvas.drawText("−14", right + 18 * density, at + label.textSize / 3, label)
    }

    /** Below the absolute gate of the standard there is nothing to measure. */
    private fun shown(v: Double) = if (v < -70) "−∞" else tenths(v)

    private companion object {
        const val TOP = 0.0
        const val BOTTOM = -50.0
    }
}

/**
 * Short-term loudness along a track, with its integrated loudness and the place of the highest true
 * peak. A finger on it reads a moment, and lifting it calls [onPick] with that moment, from 0 (the
 * beginning) to 1; a vertical movement is left to the popup, which scrolls.
 */
class LoudnessCurveView(context: Context, private val curve: Curve, private val integrated: Double?, private val durationUs: Long) : GraphView(context) {
    var onPick: (Double) -> Unit = {}

    /** The moment under the finger, with its loudness; null when the finger is lifted. */
    var onRead: (Double?, Double) -> Unit = { _, _ -> }

    private val edge = 26 * density
    private val highest = curve.levels.max()
    private val ceiling = (ceil(highest / 5) * 5 + if (highest % 5 == 0.0) 5 else 0).coerceAtLeast(-40.0)
    private val outline = line(R.color.xena_accent_light, 1.3f)
    private val cursor = line(R.color.xena_text, 1f)
    private val dashed = line(R.color.xena_text, 1f).apply { pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f) }
    private var finger: Float? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f

    /** The top of the graph: half a line of text above it, for the first label to stay centred on its level. */
    private val top = label.textSize * 0.6f

    private fun y(v: Double, bottom: Float) = top + (bottom - top) * ((ceiling - v) / RANGE).coerceIn(0.0, 1.0).toFloat()

    override fun onDraw(canvas: Canvas) {
        val bottom = height - 16 * density
        val right = width.toFloat()
        label.textAlign = Paint.Align.LEFT
        for (k in 0..3) {
            val v = ceiling - 10 * k
            canvas.drawLine(edge, y(v, bottom), right, y(v, bottom), grid)
            if (k < 3) canvas.drawText(if (v < 0) "−${Math.round(-v)}" else "0", 0f, y(v, bottom) + label.textSize * 0.35f, label)
        }
        canvas.drawText(clock(0), edge, height - 3 * density, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(clock(durationUs), right, height - 3 * density, label)
        val n = curve.levels.size
        path.rewind()
        curve.levels.forEachIndexed { i, v ->
            val x = edge + (right - edge) * (i + 0.5f) / n
            if (i == 0) path.moveTo(edge, y(v, bottom))
            path.lineTo(x, y(v, bottom))
            if (i == n - 1) path.lineTo(right, y(v, bottom))
        }
        canvas.drawPath(path, outline)
        path.lineTo(right, bottom)
        path.lineTo(edge, bottom)
        path.close()
        canvas.drawPath(path, fill(R.color.xena_violet, 110))
        if (integrated != null && integrated.isFinite()) {
            path.rewind()
            path.moveTo(edge, y(integrated, bottom))
            path.lineTo(right, y(integrated, bottom))
            canvas.drawPath(path, dashed)
        }
        val peak = edge + (right - edge) * curve.peakAt.toFloat()
        canvas.drawRect(peak - density, top, peak + density, bottom, fill(R.color.xena_red))
        finger?.let { canvas.drawLine(it, 0f, it, bottom, cursor) }
    }

    private fun part(x: Float) = ((x - edge) / (width - edge)).toDouble().coerceIn(0.0, 1.0)

    @SuppressLint("ClickableViewAccessibility") // a moment of a graph has no equivalent as a click
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) downX = event.x
                if (abs(event.x - downX) > slop) parent.requestDisallowInterceptTouchEvent(true)
                finger = event.x.coerceIn(edge, width.toFloat())
                val p = part(event.x)
                onRead(p, curve.levels[(p * curve.levels.size).toInt().coerceAtMost(curve.levels.size - 1)])
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finger = null
                onRead(null, 0.0)
                if (event.actionMasked == MotionEvent.ACTION_UP) onPick(part(event.x))
            }
        }
        invalidate()
        return true
    }

    private companion object {
        const val RANGE = 30.0
    }
}

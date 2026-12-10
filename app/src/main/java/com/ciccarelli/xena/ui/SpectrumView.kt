/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.ciccarelli.xena.R
import com.ciccarelli.xena.spectrum.SpectrumPoints
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * The graph of the spectrum: frequency on a logarithmic scale, level in dB. A finger held on it
 * stops the curves, and [onCursor] gives the point under it; a quick swipe is left to the pages.
 */
class SpectrumView(context: Context) : GraphView(context) {
    /** One moment of the spectrum, level of each point in dB; null: a curve that is not drawn. */
    class Frame(val hz: DoubleArray, val peak: FloatArray?, val rms: FloatArray?)

    /** Frequency and levels under the finger; null when it is lifted. */
    class Cursor(val hz: Double, val peak: Float?, val rms: Float?)

    var onCursor: (Cursor?) -> Unit = {}

    @Volatile private var latest: Frame? = null
    private var held: Frame? = null // under the finger
    private var fingerX: Float? = null
    private var touchX = 0f
    private var downX = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private val edgeLeft = 30 * density // room for the dB
    private val edgeRight = 8 * density
    private val edgeTop = 6 * density
    private val edgeBottom = 18 * density // room for the Hz
    private val peakLine = line(R.color.xena_accent_light, 1.3f)
    private val rmsLine = line(R.color.xena_violet, 1.3f)
    private val cursorLine = line(R.color.xena_text, 1f)

    /** From any thread. */
    fun show(frame: Frame) {
        latest = frame
        postInvalidateOnAnimation()
    }

    private fun x(hz: Double) = edgeLeft + (width - edgeLeft - edgeRight) * (ln(hz / SpectrumPoints.MIN_HZ) / OCTAVES).toFloat()

    private fun y(db: Float) = edgeTop + (height - edgeTop - edgeBottom) * (TOP_DB - db) / (TOP_DB - BOTTOM_DB)

    override fun onDraw(canvas: Canvas) {
        val right = width - edgeRight
        val bottom = height - edgeBottom
        for (hz in LINES) canvas.drawLine(x(hz), edgeTop, x(hz), bottom, grid)
        label.textAlign = Paint.Align.CENTER
        for ((hz, text) in LABELS) {
            val half = label.measureText(text) / 2
            canvas.drawText(text, x(hz).coerceAtMost(width - half), height - 5 * density, label)
        }
        label.textAlign = Paint.Align.RIGHT
        var db = 0
        while (db >= BOTTOM_DB) {
            val at = y(db.toFloat())
            canvas.drawLine(edgeLeft, at, right, at, grid)
            canvas.drawText(if (db < 0) "−${-db}" else "0", edgeLeft - 5 * density, at + label.textSize / 3, label)
            db -= STEP_DB
        }
        val frame = held ?: latest ?: return
        canvas.save()
        canvas.clipRect(edgeLeft, edgeTop, right, bottom)
        frame.rms?.let {
            trace(frame.hz, it)
            canvas.drawPath(path, rmsLine)
            path.lineTo(right, height.toFloat())
            path.lineTo(edgeLeft, height.toFloat())
            path.close()
            canvas.drawPath(path, fill(R.color.xena_violet, 70))
        }
        frame.peak?.let {
            trace(frame.hz, it)
            canvas.drawPath(path, peakLine)
        }
        val shown = listOfNotNull(
            frame.peak?.let { Item(R.color.xena_accent_light, R.string.spectrum_peak, bar = false) },
            frame.rms?.let { Item(R.color.xena_violet, R.string.spectrum_rms) },
        )
        legend(canvas, right - 70 * density, edgeTop + 16 * density, *shown.toTypedArray())
        fingerX?.let { canvas.drawLine(it, edgeTop, it, bottom, cursorLine) }
        canvas.restore()
    }

    private fun trace(hz: DoubleArray, levels: FloatArray) {
        path.rewind()
        for (i in levels.indices) {
            // not far below the graph: a line to −200 dB would only be slower to draw
            val at = y(levels[i].coerceAtLeast(BOTTOM_DB - 20f))
            if (i == 0) path.moveTo(x(hz[i]), at) else path.lineTo(x(hz[i]), at)
        }
    }

    private val hold = Runnable {
        held = latest ?: return@Runnable
        parent.requestDisallowInterceptTouchEvent(true) // from now on the finger reads, and does not turn the page
        read()
    }

    @SuppressLint("ClickableViewAccessibility") // reading a point of a graph has no equivalent as a click
    override fun onTouchEvent(event: MotionEvent): Boolean {
        touchX = event.x
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> when {
                held != null -> read()
                abs(event.x - downX) > slop -> removeCallbacks(hold) // a swipe
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                held = null
                fingerX = null
                onCursor(null)
                invalidate()
            }
        }
        return true
    }

    private fun read() {
        val frame = held ?: return
        val at = touchX.coerceIn(edgeLeft, width - edgeRight)
        fingerX = at
        val part = (at - edgeLeft) / (width - edgeLeft - edgeRight)
        val i = Math.round(part * (frame.hz.size - 1))
        val hz = SpectrumPoints.MIN_HZ * (SpectrumPoints.MAX_HZ / SpectrumPoints.MIN_HZ).pow(part.toDouble())
        onCursor(Cursor(hz, frame.peak?.get(i), frame.rms?.get(i)))
        invalidate()
    }

    companion object {
        private val OCTAVES = ln(SpectrumPoints.MAX_HZ / SpectrumPoints.MIN_HZ)
        private const val TOP_DB = 6f
        private const val BOTTOM_DB = -90f
        private const val STEP_DB = 15
        val LINES = (2..9).map { it * 10.0 } + (1..9).map { it * 100.0 } + (1..9).map { it * 1000.0 } + listOf(10_000.0, 20_000.0)
        val LABELS = listOf(
            20.0 to "20", 50.0 to "50", 100.0 to "100", 200.0 to "200", 500.0 to "500",
            1000.0 to "1k", 2000.0 to "2k", 5000.0 to "5k", 10_000.0 to "10k", 20_000.0 to "20k",
        )
    }
}

/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.spectrum

import kotlin.math.abs

/**
 * The last seconds of sound given to the output, with the time of every sample. The player runs
 * ahead of what is heard, so a window is read by its time and not from the end. Written by the
 * playback thread and read by the one of the spectrum.
 */
class SampleRing(private val capacity: Int) {
    /** From [frame] on, until the next stretch: samples at [rate], the first one heard at [timeUs]. */
    private class Stretch(val frame: Long, val timeUs: Long, val rate: Int, val mono: Boolean)

    class Moment(val rate: Int, val frame: Long, val mono: Boolean)

    private val left = FloatArray(capacity)
    private val right = FloatArray(capacity)
    private val stretches = ArrayDeque<Stretch>()
    private var written = 0L

    /** [frames] frames of interleaved samples, the first one heard at [timeUs]; beyond two, the other channels are left out. */
    @Synchronized
    fun write(samples: FloatArray, frames: Int, channels: Int, rate: Int, timeUs: Long) {
        val last = stretches.lastOrNull()
        if (last == null || last.rate != rate || last.mono != (channels == 1) || abs(timeOf(last, written) - timeUs) > TOLERANCE_US) {
            stretches.addLast(Stretch(written, timeUs, rate, channels == 1))
        }
        val second = if (channels > 1) 1 else 0
        for (f in 0 until frames) {
            val at = ((written + f) % capacity).toInt()
            left[at] = samples[f * channels]
            right[at] = samples[f * channels + second]
        }
        written += frames
        while (stretches.size > 1 && stretches[1].frame <= written - capacity) stretches.removeFirst()
    }

    @Synchronized
    fun clear() {
        stretches.clear()
        written = 0
    }

    /** The sound heard at [timeUs]: its sample rate and its place among the samples; null if it is not here. */
    @Synchronized
    fun find(timeUs: Long): Moment? = stretchAt(timeUs)?.let { Moment(it.rate, frameAt(it, timeUs), it.mono) }

    /**
     * [size] samples from the frame [from] on, of the same sound as [moment]. Where there is none,
     * zeros. False if the moment is no longer here.
     */
    @Synchronized
    fun read(moment: Moment, from: Long, size: Int, outLeft: FloatArray, outRight: FloatArray): Boolean {
        val oldest = maxOf(0, written - capacity)
        if (moment.frame !in oldest until written) return false
        // the neighbours with the same sample rate are the same sound (gapless tracks)
        val at = stretches.indexOfLast { it.frame <= moment.frame }
        if (at < 0 || stretches[at].rate != moment.rate) return false
        var first = at
        while (first > 0 && stretches[first - 1].rate == moment.rate) first--
        var next = at + 1
        while (next < stretches.size && stretches[next].rate == moment.rate) next++
        val start = maxOf(stretches[first].frame, oldest)
        val end = if (next < stretches.size) stretches[next].frame else written
        for (i in 0 until size) {
            val f = from + i
            val here = f in start until end
            val k = if (here) (f % capacity).toInt() else 0
            outLeft[i] = if (here) left[k] else 0f
            outRight[i] = if (here) right[k] else 0f
        }
        return true
    }

    private fun stretchAt(timeUs: Long): Stretch? {
        val s = stretches.lastOrNull { it.timeUs <= timeUs } ?: return null
        return s.takeIf { frameAt(it, timeUs) in maxOf(0, written - capacity) until written }
    }

    private fun frameAt(s: Stretch, timeUs: Long) = s.frame + (timeUs - s.timeUs) * s.rate / 1_000_000

    private fun timeOf(s: Stretch, frame: Long) = s.timeUs + (frame - s.frame) * 1_000_000 / s.rate

    private companion object {
        const val TOLERANCE_US = 5_000L
    }
}

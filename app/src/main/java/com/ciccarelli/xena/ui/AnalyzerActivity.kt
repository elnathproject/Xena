/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.ciccarelli.xena.R
import com.ciccarelli.xena.info.Loudness
import com.ciccarelli.xena.playback.PlaybackService
import com.ciccarelli.xena.playback.SoundTap
import com.ciccarelli.xena.spectrum.Channel
import com.ciccarelli.xena.spectrum.Curves
import com.ciccarelli.xena.spectrum.Note
import com.ciccarelli.xena.spectrum.SampleRing
import com.ciccarelli.xena.spectrum.Smoothing
import com.ciccarelli.xena.spectrum.SpectrumAnalyzer
import com.ciccarelli.xena.spectrum.SpectrumPoints
import com.ciccarelli.xena.spectrum.Speed
import com.ciccarelli.xena.spectrum.StereoMeter
import com.ciccarelli.xena.spectrum.Weighting
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Measurements of what is playing, on the whole screen, upright or sideways: spectrum, phase
 * correlation, goniometer, stereo scope, peak meter and loudness, one per page, turned with a swipe. The
 * sound is the original one of the track, without the headphone correction (SoundTap). The chips
 * at the bottom are the settings of the page on screen; they are kept, and so is the page.
 */
class AnalyzerActivity : ComponentActivity() {
    private enum class Page(val title: Int) {
        SPECTRUM(R.string.spectrum),
        CORRELATION(R.string.correlation),
        GONIOMETER(R.string.goniometer),
        SCOPE(R.string.stereo_scope),
        METER(R.string.peak_meter),
        LOUDNESS(R.string.loudness),
    }

    private data class Settings(
        val curves: Curves = Curves.BOTH,
        val speed: Speed = Speed.DEFAULT,
        val smoothing: Smoothing = Smoothing.SIXTH,
        val weighting: Weighting = Weighting.SLOPE_4_5,
        val channel: Channel = Channel.STEREO,
    )

    private val prefs by lazy { getSharedPreferences("xena_analyzer", MODE_PRIVATE) }
    private lateinit var pager: RecyclerView
    private lateinit var dots: TextView
    private lateinit var chips: LinearLayout
    private lateinit var spectrum: SpectrumView
    private lateinit var correlation: CorrelationView
    private lateinit var goniometer: GoniometerView
    private lateinit var scope: StereoScopeView
    private lateinit var meter: PeakMeterView
    private lateinit var loudness: LoudnessView
    private var page = Page.SPECTRUM
    private var cursor: SpectrumView.Cursor? = null
    private var values: Values? = null
    private lateinit var titleView: TextView
    private lateinit var reading: TextView
    private lateinit var playPause: ImageButton
    private lateinit var reset: TextView

    @Volatile private var settings = Settings()

    /** Asks the analysis to start the held peaks and the average over. */
    @Volatile private var startOver = false

    /** The numbers of the line above the graph. */
    private class Values(val correlation: Float, val left: Float, val right: Float, val integrated: Double?, val measuredUs: Long)

    /** Asks for the highest peaks to start over. */
    @Volatile private var newTop = false

    /** Asks for the loudness to start over. */
    @Volatile private var newLoudness = false

    private var run: Run? = null

    private class Run {
        @Volatile var stopped = false
    }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone }?.let { runCatching { it.get() }.getOrNull() }?.takeIf { it.isConnected }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_analyzer)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        pager = findViewById(R.id.analyzer_pager)
        dots = findViewById(R.id.analyzer_dots)
        chips = findViewById(R.id.analyzer_chips)
        spectrum = SpectrumView(this)
        correlation = CorrelationView(this)
        goniometer = GoniometerView(this)
        scope = StereoScopeView(this)
        meter = PeakMeterView(this)
        loudness = LoudnessView(this)
        page = saved("page", Page.SPECTRUM)
        titleView = findViewById(R.id.analyzer_title)
        reading = findViewById(R.id.analyzer_reading)
        playPause = findViewById(R.id.analyzer_play)
        settings = Settings(
            saved("curves", Curves.BOTH),
            saved("speed", Speed.DEFAULT),
            saved("smoothing", Smoothing.SIXTH),
            saved("weighting", Weighting.SLOPE_4_5),
            saved("channel", Channel.STEREO),
        )

        chip<Curves>(setOf(Page.SPECTRUM), "curves", R.string.spectrum_curves, { settings.curves }, { name(it) }) { settings.copy(curves = it) }
        chip<Speed>(setOf(Page.SPECTRUM, Page.CORRELATION), "speed", R.string.spectrum_speed, { settings.speed }, { name(it) }) { settings.copy(speed = it) }
        chip<Smoothing>(setOf(Page.SPECTRUM, Page.CORRELATION), "smoothing", R.string.spectrum_smoothing, { settings.smoothing }, { name(it) }) { settings.copy(smoothing = it) }
        chip<Weighting>(setOf(Page.SPECTRUM), "weighting", R.string.spectrum_weighting, { settings.weighting }, { name(it) }) { settings.copy(weighting = it) }
        chip<Channel>(setOf(Page.SPECTRUM), "channel", R.string.spectrum_channel, { settings.channel }, { name(it) }) { settings.copy(channel = it) }
        reset = layoutInflater.inflate(R.layout.chip_analyzer, chips, false) as TextView
        reset.setText(R.string.spectrum_reset)
        reset.setTextColor(getColor(R.color.xena_accent))
        reset.setTag(R.id.analyzer_chips, emptySet<Page>())
        reset.setOnClickListener {
            when (page) {
                Page.METER -> newTop = true
                Page.LOUDNESS -> newLoudness = true
                else -> startOver = true
            }
        }
        chips.addView(reset)
        spectrum.onCursor = {
            cursor = it
            updateReading()
        }
        setUpPages()
        onPage()
        playPause.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.isPlaying) {
                c.pause()
            } else {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                c.play()
            }
        }
        // also with the automatic rotation of the phone off
        findViewById<View>(R.id.analyzer_rotate).setOnClickListener {
            val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation =
                if (wide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        findViewById<View>(R.id.analyzer_close).setOnClickListener { finish() }
    }

    /** The pages are views made once, and all of them kept. */
    private fun setUpPages() {
        val views = listOf(spectrum, correlation, goniometer, scope, meter, loudness)
        views.forEachIndexed { i, v ->
            v.contentDescription = getString(Page.values()[i].title)
            v.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.MATCH_PARENT)
        }
        val layout = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        pager.layoutManager = layout
        pager.setItemViewCacheSize(views.size)
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = views.size
            override fun getItemViewType(position: Int) = position
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(views[viewType]) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }
        PagerSnapHelper().attachToRecyclerView(pager)
        pager.scrollToPosition(page.ordinal)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(view: RecyclerView, state: Int) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return
                val at = layout.findFirstCompletelyVisibleItemPosition()
                if (at == RecyclerView.NO_POSITION || at == page.ordinal) return
                page = Page.values()[at]
                prefs.edit().putString("page", page.name).apply()
                onPage()
            }
        })
        // the phone was turned: the same page, at its new width
        pager.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) pager.post { layout.scrollToPositionWithOffset(page.ordinal, 0) }
        }
    }

    private fun onPage() {
        dots.text = Page.values().joinToString(" ") { if (it == page) "●" else "○" }
        for (i in 0 until chips.childCount) {
            val chip = chips.getChildAt(i)
            chip.visibility = if (page in chip.getTag(R.id.analyzer_chips) as Set<*>) View.VISIBLE else View.GONE
        }
        updateReset()
        updateReading()
    }

    private inline fun <reified T : Enum<T>> saved(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == prefs.getString(key, null) } ?: default

    /** A chip with the choice in use; a tap lists the others, under the name of what they change. */
    private inline fun <reified T : Enum<T>> chip(
        pages: Set<Page>,
        key: String,
        what: Int,
        crossinline current: () -> T,
        crossinline name: (T) -> String,
        crossinline with: (T) -> Settings,
    ) {
        val chip = layoutInflater.inflate(R.layout.chip_analyzer, chips, false) as TextView
        chip.setTag(R.id.analyzer_chips, pages)
        chip.text = name(current())
        chip.contentDescription = getString(what) + ": " + name(current())
        chip.setOnClickListener {
            val menu = PopupMenu(this, chip)
            // the first line says what is being chosen, and cannot be tapped
            val heading = SpannableString(getString(what)).apply {
                setSpan(ForegroundColorSpan(getColor(R.color.xena_accent)), 0, length, 0)
                setSpan(StyleSpan(Typeface.BOLD), 0, length, 0)
            }
            menu.menu.add(0, Menu.NONE, 0, heading).isEnabled = false
            for (v in enumValues<T>()) menu.menu.add(1, v.ordinal, v.ordinal + 1, name(v)).isChecked = v == current()
            menu.menu.setGroupCheckable(1, true, true)
            menu.setOnMenuItemClickListener { item ->
                val v = enumValues<T>()[item.itemId]
                settings = with(v)
                prefs.edit().putString(key, v.name).apply()
                chip.text = name(v)
                chip.contentDescription = getString(what) + ": " + name(v)
                updateReset()
                true
            }
            menu.show()
        }
        chips.addView(chip)
    }

    private fun name(v: Curves) = getString(
        when (v) {
            Curves.BOTH -> R.string.spectrum_peak_rms
            Curves.PEAK -> R.string.spectrum_peak
            Curves.RMS -> R.string.spectrum_rms
        },
    )

    private fun name(v: Speed) = getString(
        when (v) {
            Speed.FAST -> R.string.spectrum_fast
            Speed.DEFAULT -> R.string.spectrum_default
            Speed.GENTLE -> R.string.spectrum_gentle
            Speed.SLOW -> R.string.spectrum_slow
            Speed.INFINITE -> R.string.spectrum_infinite
        },
    )

    private fun name(v: Smoothing) = when (v) {
        Smoothing.RAW -> getString(R.string.spectrum_raw)
        Smoothing.OCTAVE -> getString(R.string.spectrum_octaves, "1")
        Smoothing.THIRD -> getString(R.string.spectrum_octaves, "1/3")
        Smoothing.SIXTH -> getString(R.string.spectrum_octaves, "1/6")
        Smoothing.TWELFTH -> getString(R.string.spectrum_octaves, "1/12")
        Smoothing.HUMAN -> getString(R.string.spectrum_human)
    }

    private fun name(v: Weighting) = when (v) {
        Weighting.NONE -> getString(R.string.spectrum_slope, "0")
        Weighting.SLOPE_3 -> getString(R.string.spectrum_slope, "3")
        Weighting.SLOPE_4_5 -> getString(R.string.spectrum_slope, tenths(4.5))
        Weighting.K -> getString(R.string.spectrum_k)
    }

    private fun name(v: Channel) = getString(
        when (v) {
            Channel.STEREO -> R.string.spectrum_stereo
            Channel.LEFT -> R.string.spectrum_left
            Channel.RIGHT -> R.string.spectrum_right
            Channel.MID -> R.string.spectrum_mid
            Channel.SIDE -> R.string.spectrum_side
        },
    )

    /** The highest peaks, the loudness and the infinite speed need a way to start over. */
    private fun updateReset() {
        val infinite = settings.speed == Speed.INFINITE && (page == Page.SPECTRUM || page == Page.CORRELATION)
        reset.visibility = if (page == Page.METER || page == Page.LOUDNESS || infinite) View.VISIBLE else View.GONE
    }

    private fun updateReading() {
        val c = cursor
        val v = values
        val text = when (page) {
            Page.SPECTRUM -> if (c != null) describe(c) else getString(R.string.spectrum) + " · " + getString(R.string.spectrum_hint)
            Page.METER -> if (v == null) getString(page.title) else getString(R.string.peak_meter_top, dbtp(v.left), dbtp(v.right))
            // the integrated loudness is that of the part heard: say how long it is
            Page.LOUDNESS -> if (v == null) {
                getString(page.title)
            } else {
                val i = v.integrated
                getString(R.string.loudness_reading, if (i == null || i < -70) "−∞" else tenths(i), clock(v.measuredUs))
            }
            else -> getString(page.title) + if (v == null || v.correlation.isNaN()) "" else " · " + signed(v.correlation)
        }
        if (reading.text.toString() != text) reading.text = text
    }

    private fun signed(v: Float) = String.format(Locale.getDefault(), "%+.2f", v).replace('-', '−')

    private fun dbtp(v: Float) = if (v < -140) "−∞" else tenths(v.toDouble())

    private fun describe(c: SpectrumView.Cursor): String {
        val hz = when {
            c.hz < 100 -> tenths(c.hz) + " Hz"
            c.hz < 1000 -> Math.round(c.hz).toString() + " Hz"
            else -> String.format(Locale.getDefault(), "%.2f kHz", c.hz / 1000)
        }
        val note = Note.of(c.hz)
        val cents = if (note.cents < 0) "−${-note.cents}" else "+${note.cents}"
        return listOfNotNull(
            hz,
            getString(R.string.spectrum_note, note.name, cents),
            c.peak?.let { getString(R.string.spectrum_peak) + " " + level(it) },
            c.rms?.let { getString(R.string.spectrum_rms) + " " + level(it) },
        ).joinToString(" · ")
    }

    private fun level(db: Float) = (if (db < -140) "−∞" else tenths(db.toDouble())) + " dB"

    override fun onStart() {
        super.onStart()
        val r = Run()
        run = r
        val ring = SoundTap.open()
        thread(name = "spectrum") { analyse(r, ring) }
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = controller ?: return@addListener
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = update()
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    // one track at a time
                    if (settings.speed == Speed.INFINITE) startOver = true
                    newTop = true
                    newLoudness = true
                }
            })
            update()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        run?.stopped = true
        run = null
        SoundTap.close()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private fun update() {
        val c = controller ?: return
        titleView.text = c.mediaMetadata.title ?: ""
        playPause.setImageResource(if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        // the screen stays on while there is something to watch
        if (c.isPlaying) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /**
     * Sixty times a second: the samples being heard, their measurements, the graphs. In pause the
     * last ones stay. The graphs that are not on screen are not drawn.
     */
    private fun analyse(run: Run, ring: SampleRing) {
        val points = SpectrumPoints(POINTS)
        val left = FloatArray(SpectrumAnalyzer.MAX_SIZE)
        val right = FloatArray(SpectrumAnalyzer.MAX_SIZE)
        var analyzer: SpectrumAnalyzer? = null
        var levels: StereoMeter? = null
        var loud: Loudness? = null
        var loudRate = 0
        var loudMono = false
        var pairs = FloatArray(0)
        var integrated: Double? = null
        var range: Double? = null
        var measured: SampleRing.Moment? = null // the meter has read up to here
        var used: Settings? = null
        var last: Long? = null
        var told = 0L
        while (!run.stopped) {
            val began = System.nanoTime()
            val s = settings
            val before = used
            if (before != null && (s.channel != before.channel || (s.speed == Speed.INFINITE) != (before.speed == Speed.INFINITE))) {
                startOver = true
            }
            val over = startOver
            startOver = false
            if (over) analyzer?.reset()
            val top = newTop
            newTop = false
            if (top) levels?.resetTop()
            val again = newLoudness
            newLoudness = false
            if (again) {
                loud = null
                integrated = null
                range = null
            }
            val now = SoundTap.nowUs()
            var fresh = false
            val moment = if (now != null && (now != last || over)) ring.find(now) else null
            if (now != null && moment != null) {
                val rate = moment.rate
                val a = analyzer?.takeIf { it.sampleRate == rate } ?: SpectrumAnalyzer(rate).also { analyzer = it }
                // the window has the present in the middle: the graph moves with the sound
                if (ring.read(moment, moment.frame - a.size / 2, a.size, left, right)) {
                    val dt = last?.let { (now - it) / 1e6 }?.takeIf { it > 0 && it < 1 } ?: (1 / 60.0)
                    a.add(left, right, s.channel, s.speed, dt)
                    last = now
                    fresh = true
                }
                // the meters: every sample once, since the last time
                val m = levels?.takeIf { it.sampleRate == rate } ?: StereoMeter(rate).also { levels = it }
                val since = measured?.takeIf { it.rate == rate }?.let { moment.frame - it.frame }?.takeIf { it in 0L..left.size.toLong() } ?: (rate / 60L)
                if (since > 0 && ring.read(moment, moment.frame - since, since.toInt(), left, right)) {
                    val count = since.toInt()
                    m.add(left, right, count)
                    val l = loud?.takeIf { loudRate == rate && loudMono == moment.mono }
                        ?: Loudness(rate, if (moment.mono) 1 else 2, truePeak = false).also {
                            loud = it
                            loudRate = rate
                            loudMono = moment.mono
                            integrated = null
                            range = null
                        }
                    if (moment.mono) {
                        l.add(left, count)
                    } else {
                        if (pairs.size < 2 * count) pairs = FloatArray(2 * count)
                        for (i in 0 until count) {
                            pairs[2 * i] = left[i]
                            pairs[2 * i + 1] = right[i]
                        }
                        l.add(pairs, count)
                    }
                    loudness.show(LoudnessView.Frame(l.momentary, l.shortTerm, integrated, l.topMomentary, l.topShortTerm, range))
                }
                measured = moment
                val count = rate * CLOUD_MS / 1000
                if (ring.read(moment, moment.frame - count, count, left, right)) goniometer.show(cloud(left, right, count, m.correlation))
                scope.show(StereoScopeView.Frame(m.spread(), m.correlation))
                meter.show(PeakMeterView.Frame(m.left, m.right))
            }
            val a = analyzer
            if (a != null && (fresh || over || s != before)) {
                spectrum.show(
                    SpectrumView.Frame(
                        points.hz,
                        if (s.curves == Curves.RMS) null else points.levels(a.peak, a.binHz, s.smoothing, s.weighting),
                        if (s.curves == Curves.PEAK) null else points.levels(a.rms, a.binHz, s.smoothing, s.weighting),
                    ),
                )
                correlation.show(CorrelationView.Frame(points.hz, points.correlation(a, s.smoothing), levels?.correlation ?: Float.NaN))
            }
            used = s
            // the numbers change more slowly, to be readable
            val m = levels
            if (m != null && (top || again || began - told > TELL_NANOS)) {
                told = began
                val l = loud
                l?.soFar()?.let { (i, r) ->
                    integrated = i
                    range = r
                }
                loudness.show(LoudnessView.Frame(l?.momentary, l?.shortTerm, integrated, l?.topMomentary, l?.topShortTerm, range))
                val v = Values(m.correlation, m.left.top, m.right.top, integrated, l?.let { it.measuredFrames * 1_000_000 / loudRate } ?: 0L)
                runOnUiThread {
                    values = v
                    updateReading()
                }
            }
            Thread.sleep((PERIOD_MS - (System.nanoTime() - began) / 1_000_000).coerceIn(2, PERIOD_MS))
        }
    }

    /** The pairs of samples turned by 45 degrees: the centre upwards, the left channel to the left. */
    private fun cloud(left: FloatArray, right: FloatArray, count: Int, correlation: Float): GoniometerView.Frame {
        val step = (count + CLOUD_POINTS - 1) / CLOUD_POINTS
        val n = count / step
        val xy = FloatArray(2 * n)
        for (i in 0 until n) {
            val l = left[i * step]
            val r = right[i * step]
            xy[2 * i] = (r - l) * 0.7071f
            xy[2 * i + 1] = (l + r) * 0.7071f
        }
        return GoniometerView.Frame(xy, n, correlation)
    }

    private companion object {
        const val POINTS = 600
        const val PERIOD_MS = 16L
        const val TELL_NANOS = 250_000_000L
        const val CLOUD_MS = 60
        const val CLOUD_POINTS = 3000
    }
}

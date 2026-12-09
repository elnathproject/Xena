/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.info

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.metadata.flac.PictureFrame
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.CommentFrame
import androidx.media3.extractor.metadata.id3.Id3Decoder
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.ciccarelli.xena.formats.SourceDepth
import com.ciccarelli.xena.playback.TrackSource
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.ArrayDeque

/** No extractor, or no decoder of the phone, for this file. */
class UnsupportedTrack(message: String, cause: Throwable? = null) : IOException(message, cause)

/** What the popup shows before the statistics. 0 where a value is unknown. */
class TrackInfo(
    val mimeType: String,
    val sampleRate: Int,
    val channels: Int,
    /** Bits per sample of the file; 0 for the lossy formats, which have none. */
    val bits: Int,
    val float: Boolean,
    val durationUs: Long,
    val size: Long,
    /** The file without its pictures: what the average bitrate is computed on. */
    val audioSize: Long,
    /** Bits per second when the file declares a constant bitrate (mp3); otherwise 0. */
    val constantBitrate: Int,
    /** The file declares a variable bitrate (mp3). */
    val variableBitrate: Boolean,
    val tags: List<Tag>,
) {
    /** Average bits per second of the audio, for a track of this duration; 0 if unknown. */
    fun bitrate(durationUs: Long): Long = when {
        constantBitrate > 0 -> constantBitrate.toLong()
        durationUs > 0 && audioSize > 0 -> Math.round(audioSize * 8_000_000.0 / durationUs)
        else -> 0
    }
}

/**
 * Reads a track outside the player, with the same addresses and extractors (playback/TrackSource):
 * its format and tags, or all its samples for the statistics. Playback goes on undisturbed, and the
 * headphone correction has no part in it. The calls block: use them on a thread of their own;
 * [cancel] stops them from any thread.
 */
@OptIn(UnstableApi::class)
class TrackReader(context: Context, private val uri: Uri) {
    private val source = TrackSource(context)
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    private fun checkCancelled() {
        if (cancelled) throw InterruptedIOException()
    }

    /** Format, duration and tags; reads only the beginning of the file, and the tags at its end. */
    fun info(): TrackInfo = Demuxer(keepSamples = false).use { d ->
        while (d.format == null || d.seekMap == null) {
            if (!d.read()) break
        }
        val f = d.format ?: throw UnsupportedTrack("no audio track")
        var tags = Tags.tidy(rawTags(f.metadata))
        var pictures = pictureBytes(f.metadata)
        if (tags.isEmpty() && d.length > 0) {
            val found = fileTags(d.length).find()
            val id3 = found.id3?.let { Id3Decoder().decode(it, it.size) }
            tags = Tags.tidy(rawTags(id3) + found.tags)
            pictures = found.pictureBytes + pictureBytes(id3)
        }
        val variable = if (f.sampleMimeType == MimeTypes.AUDIO_MPEG && d.length > 0) fileTags(d.length).variableBitrate() else null
        val own = d.extractor as? SourceDepth
        TrackInfo(
            mimeType = f.sampleMimeType.orEmpty(),
            sampleRate = f.sampleRate.coerceAtLeast(0),
            channels = f.channelCount.coerceAtLeast(0),
            bits = own?.sourceBits ?: BitDepth.of(f.sampleMimeType, f.pcmEncoding, f.initializationData.firstOrNull()),
            float = own?.sourceFloat ?: (f.pcmEncoding == C.ENCODING_PCM_FLOAT),
            durationUs = d.seekMap?.durationUs?.takeIf { it != C.TIME_UNSET } ?: 0,
            size = d.length.coerceAtLeast(0),
            audioSize = (d.length - pictures).coerceAtLeast(0),
            constantBitrate = if (variable == false) f.averageBitrate.coerceAtLeast(0) else 0,
            variableBitrate = variable == true,
            tags = tags,
        )
    }

    /**
     * Duration alone, in microseconds (0 if unknown), with as little reading as possible: the cover
     * art, which in mp3 and FLAC files comes before the music, is not read.
     */
    fun durationUs(): Long {
        val head = bytes(0, 64)
        FlacHeader.durationUs(head).let { if (it > 0) return it }
        return Demuxer(keepSamples = false, start = FileTags.id3Size(head).toLong()).use { d ->
            while (d.seekMap == null) if (!d.read()) break
            d.seekMap?.durationUs?.takeIf { it != C.TIME_UNSET } ?: 0
        }
    }

    /**
     * Decodes the whole track and measures it. [progress]: from 0 to 1, or −1 when unknown.
     * Returns the statistics and the exact duration in microseconds.
     */
    fun stats(progress: (Float) -> Unit): Pair<Stats, Long> = Demuxer(keepSamples = true).use { d ->
        var sink: Sink? = null
        try {
            while (true) {
                checkCancelled()
                val more = d.read()
                val f = d.format
                if (f != null) {
                    val s = sink ?: sinkFor(f).also { sink = it }
                    while (true) s.write(d.samples.poll() ?: break)
                }
                progress(d.progress())
                if (!more) break
            }
            val meter = sink?.finish() ?: throw UnsupportedTrack("no audio track")
            meter.result() ?: throw UnsupportedTrack("no samples")
        } finally {
            sink?.release()
        }
    }

    private fun sinkFor(f: Format): Sink =
        if (f.sampleMimeType == MimeTypes.AUDIO_RAW) PcmSink(f) else CodecSink(f)

    private class Sample(val data: ByteArray, val timeUs: Long)

    /**
     * The file, from its byte [start] on, opened with the first extractor that recognises it: the
     * compressed samples of its audio track.
     */
    private inner class Demuxer(private val keepSamples: Boolean, private val start: Long = 0) : ExtractorOutput, AutoCloseable {
        private val data: DataSource = source.data.createDataSource()
        private lateinit var input: ExtractorInput
        private val seek = PositionHolder()
        private val track = Track()
        private var found = false
        var length = C.LENGTH_UNSET.toLong()
            private set
        var seekMap: SeekMap? = null
            private set
        val format: Format? get() = track.format
        val samples: ArrayDeque<Sample> get() = track.samples
        val extractor: Extractor = choose()

        private fun choose(): Extractor {
            try {
                input = open(0)
                val e = source.extractors.createExtractors().firstOrNull { recognises(it) }
                    ?: throw UnsupportedTrack("format not recognised")
                e.init(this)
                return e
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

        private fun recognises(e: Extractor): Boolean = try {
            e.sniff(input)
        } catch (_: EOFException) {
            false // shorter than this format can be
        } finally {
            input.resetPeekPosition()
        }

        private fun open(position: Long): ExtractorInput {
            checkCancelled()
            data.close()
            val left = data.open(DataSpec.Builder().setUri(uri).setPosition(start + position).build())
            if (left != C.LENGTH_UNSET.toLong()) length = position + left
            return DefaultExtractorInput(data, position, length)
        }

        /** One step of the extractor; false at the end of the file. */
        fun read(): Boolean {
            checkCancelled()
            when (extractor.read(input, seek)) {
                Extractor.RESULT_END_OF_INPUT -> return false
                Extractor.RESULT_SEEK -> input = open(seek.position)
            }
            return true
        }

        fun progress(): Float {
            val total = seekMap?.durationUs ?: C.TIME_UNSET
            return when {
                total != C.TIME_UNSET && total > 0 -> (track.lastTimeUs.toFloat() / total).coerceIn(0f, 1f)
                length > 0 -> (input.position.toFloat() / length).coerceIn(0f, 1f)
                else -> -1f
            }
        }

        override fun track(id: Int, type: Int): TrackOutput {
            if (type != C.TRACK_TYPE_AUDIO || found) return DiscardingTrackOutput()
            found = true
            return track
        }

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        override fun close() {
            data.close()
        }

        /** Puts the samples together: the extractors write the bytes first, then say where a sample ends. */
        private inner class Track : TrackOutput {
            var format: Format? = null
            val samples = ArrayDeque<Sample>()
            var lastTimeUs = 0L
            private var buffer = ByteArray(1 shl 16)
            private var filled = 0

            override fun format(format: Format) {
                if (this.format == null) this.format = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                reserve(length)
                val n = input.read(buffer, filled, length)
                if (n == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                filled += n
                return n
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                reserve(length)
                data.readBytes(buffer, filled, length)
                filled += length
            }

            private fun reserve(length: Int) {
                if (filled + length > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, filled + length))
            }

            /** The sample ends [offset] bytes before the last byte written. */
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                val end = filled - offset
                if (keepSamples) samples += Sample(buffer.copyOfRange(end - size, end), timeUs)
                lastTimeUs = maxOf(lastTimeUs, timeUs)
                System.arraycopy(buffer, end, buffer, 0, offset)
                filled = offset
            }
        }
    }

    /** From the decoded samples to the meter, without the silence added by the encoder. */
    private class Meter(private val rate: Int, private val channels: Int, f: Format) {
        private val loudness = Loudness(rate, channels)
        // the delay and the padding count frames at the rate declared by the file
        private val trim = Trim(channels, scaled(f.encoderDelay, f), scaled(f.encoderPadding, f), loudness::add)
        private var numbers = FloatArray(0)

        private fun scaled(frames: Int, f: Format) =
            if (frames <= 0 || f.sampleRate <= 0) 0 else (frames.toLong() * rate / f.sampleRate).toInt()

        fun add(pcm: ByteBuffer, encoding: Int) {
            val count = pcm.remaining() / Samples.bytes(encoding)
            if (numbers.size < count) numbers = FloatArray(count)
            Samples.toFloat(pcm, encoding, numbers)
            trim.add(numbers, count / channels)
        }

        fun result(): Pair<Stats, Long>? {
            val frames = loudness.measuredFrames
            return if (frames == 0L) null else loudness.result() to frames * C.MICROS_PER_SECOND / rate
        }
    }

    private interface Sink {
        fun write(s: Sample)
        fun finish(): Meter
        fun release()
    }

    /** Uncompressed samples (WAV, and what the AIFF and WavPack extractors give). */
    private class PcmSink(private val f: Format) : Sink {
        private val meter = Meter(f.sampleRate, f.channelCount, f)

        override fun write(s: Sample) = meter.add(ByteBuffer.wrap(s.data), f.pcmEncoding)
        override fun finish() = meter
        override fun release() = Unit
    }

    /** The decoder of the phone, as fast as it goes. */
    private inner class CodecSink(private val f: Format) : Sink {
        private val codec = start()
        private val out = MediaCodec.BufferInfo()
        private var meter: Meter? = null
        private var encoding = C.ENCODING_PCM_16BIT
        private var ended = false

        /** Asks for float samples, which keep all the bits of a hi-res file; 16 bits if the decoder refuses. */
        private fun start(): MediaCodec {
            var failure: Exception? = null
            for (float in booleanArrayOf(true, false)) {
                var c: MediaCodec? = null
                try {
                    val mime = f.sampleMimeType ?: throw UnsupportedTrack("unknown format")
                    c = MediaCodec.createDecoderByType(mime)
                    val m = MediaFormat.createAudioFormat(mime, f.sampleRate, f.channelCount)
                    MediaFormatUtil.setCsdBuffers(m, f.initializationData)
                    MediaFormatUtil.maybeSetInteger(m, MediaFormat.KEY_MAX_INPUT_SIZE, f.maxInputSize)
                    if (float) m.setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_FLOAT)
                    c.configure(m, null, null, 0)
                    c.start()
                    return c
                } catch (e: IOException) {
                    failure = e
                } catch (e: RuntimeException) { // IllegalArgument, IllegalState, CodecException
                    failure = e
                }
                c?.release()
            }
            throw UnsupportedTrack("no decoder for ${f.sampleMimeType}", failure)
        }

        override fun write(s: Sample) {
            val i = input()
            val b = codec.getInputBuffer(i) ?: throw IOException("no input buffer")
            if (b.capacity() < s.data.size) throw UnsupportedTrack("sample of ${s.data.size} bytes")
            b.clear()
            b.put(s.data)
            codec.queueInputBuffer(i, 0, s.data.size, s.timeUs, 0)
            while (drain(0)) Unit
        }

        private fun input(): Int {
            while (true) {
                checkCancelled()
                val i = codec.dequeueInputBuffer(0)
                if (i >= 0) return i
                drain(WAIT_US)
            }
        }

        /** Takes one output of the decoder; false if there is none yet. */
        private fun drain(waitUs: Long): Boolean {
            val i = codec.dequeueOutputBuffer(out, waitUs)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                formatChanged(codec.outputFormat)
                return true
            }
            if (i < 0) return i != MediaCodec.INFO_TRY_AGAIN_LATER
            val b = codec.getOutputBuffer(i)
            if (b != null && out.size > 0) {
                b.position(out.offset)
                b.limit(out.offset + out.size)
                (meter ?: formatChanged(codec.outputFormat)).add(b, encoding)
            }
            if (out.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
            codec.releaseOutputBuffer(i, false)
            return true
        }

        private var rate = 0
        private var channels = 0

        private fun formatChanged(m: MediaFormat): Meter {
            val r = m.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val c = m.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            encoding = MediaFormatUtil.getInteger(m, MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_16BIT)
            val now = meter
            if (now != null) {
                if (r != rate || c != channels) throw UnsupportedTrack("the format changes within the track")
                return now
            }
            rate = r
            channels = c
            return Meter(r, c, f).also { meter = it }
        }

        override fun finish(): Meter {
            codec.queueInputBuffer(input(), 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            while (!ended) {
                checkCancelled()
                drain(WAIT_US)
            }
            return meter ?: throw UnsupportedTrack("no samples")
        }

        override fun release() = codec.release()
    }

    private fun rawTags(m: Metadata?): List<Tag> {
        val raw = mutableListOf<Tag>()
        for (i in 0 until (m?.length() ?: 0)) {
            when (val e = m!!.get(i)) {
                is VorbisComment -> raw += Tag(e.key, e.value)
                is TextInformationFrame -> e.values.forEach {
                    val own = e.id == "TXXX" || e.id == "TXX" // a name chosen by whoever wrote the tag
                    raw += Tag(if (own) e.description.orEmpty() else e.id, it)
                }
                is CommentFrame -> if (!e.description.startsWith("iTun")) raw += Tag("COMMENT", e.text)
                is InternalFrame -> raw += Tag(e.description, e.text)
                is ApicFrame -> raw += Tag(Tags.COVER, FileTags.kind(e.pictureData))
                is PictureFrame -> raw += Tag(Tags.COVER, FileTags.kind(e.pictureData))
            }
        }
        return raw
    }

    private fun pictureBytes(m: Metadata?): Long = (0 until (m?.length() ?: 0)).sumOf { i ->
        when (val e = m!!.get(i)) {
            is ApicFrame -> e.pictureData.size.toLong()
            is PictureFrame -> e.pictureData.size.toLong()
            else -> 0L
        }
    }

    private fun fileTags(size: Long) = FileTags(size) { position, length -> bytes(position, length) }

    private fun bytes(position: Long, length: Int): ByteArray {
        checkCancelled()
        val d = source.data.createDataSource()
        try {
            d.open(DataSpec.Builder().setUri(uri).setPosition(position).setLength(length.toLong()).build())
            val b = ByteArray(length)
            var n = 0
            while (n < length) {
                val got = d.read(b, n, length - n)
                if (got == C.RESULT_END_OF_INPUT) break
                n += got
            }
            return if (n == length) b else b.copyOf(n)
        } finally {
            d.close()
        }
    }

    private companion object {
        const val WAIT_US = 10_000L
    }
}

package com.miniichat.audio

import com.miniichat.util.tr
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Decode any audio file Android can read (m4a, mp3, ogg, opus, flac, wav, amr, …)
 * into a 16 kHz mono PCM16 WAV file so it can be transcribed and replayed.
 */
object AudioDecoder {

    /**
     * Returns the duration in ms. If it fails or [checkActive] throws (cancelled), [out] is deleted
     * and the exception is passed on.
     */
    fun decodeToWav(
        ctx: Context, uri: Uri, out: File,
        checkActive: () -> Unit = {},
        onProgress: (Float) -> Unit = {}
    ): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(ctx, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException(tr("No audio track found", "Keine Tonspur gefunden"))
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val dataBytes = decode(extractor, codec, format, out, checkActive, onProgress)
            onProgress(1f)
            return dataBytes * 1000 / (WavIO.SAMPLE_RATE * 2)
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            codec?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private fun decode(
        extractor: MediaExtractor, codec: MediaCodec, format: MediaFormat, out: File,
        checkActive: () -> Unit, onProgress: (Float) -> Unit
    ): Long = RandomAccessFile(out, "rw").use { raf ->
        raf.setLength(0)
        WavIO.writeHeader(raf, 0)
        raf.seek(WavIO.HEADER_SIZE.toLong())
        val writer = PcmWriter(raf)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), WavIO.SAMPLE_RATE)
        val mixer = MonoMixer()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        while (!outputDone) {
            checkActive()
            if (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(inIdx)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        if (durationUs > 0) onProgress((extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    else AudioFormat.ENCODING_PCM_16BIT
                val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (rate != resampler.srcRate) {
                    val rest = resampler.flush()
                    writer.write(resampler.out, rest)
                    resampler = Resampler(rate, WavIO.SAMPLE_RATE)
                }
            } else if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.LITTLE_ENDIAN)
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val frames = mixer.mix(buf, channels, encoding)
                val n = resampler.process(mixer.mono, frames)
                writer.write(resampler.out, n)
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }
        val n = resampler.flush()
        writer.write(resampler.out, n)
        writer.flush()
        WavIO.writeHeader(raf, writer.bytesWritten)
        writer.bytesWritten
    }

    /** Averages the channels of a decoder buffer into [mono]; arrays are reused between buffers. */
    private class MonoMixer {
        var mono = FloatArray(0)
            private set
        private var shorts = ShortArray(0)
        private var floats = FloatArray(0)

        fun mix(buf: ByteBuffer, channels: Int, encoding: Int): Int {
            val samples: Int
            when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> {
                    val sb = buf.asShortBuffer()
                    samples = sb.remaining()
                    if (shorts.size < samples) shorts = ShortArray(samples)
                    sb.get(shorts, 0, samples)
                }
                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val fb = buf.asFloatBuffer()
                    samples = fb.remaining()
                    if (floats.size < samples) floats = FloatArray(samples)
                    fb.get(floats, 0, samples)
                }
                else -> throw IllegalArgumentException(tr("Unsupported audio format (PCM encoding $encoding)", "Nicht unterstütztes Audioformat (PCM-Kodierung $encoding)"))
            }
            val frames = samples / channels
            if (mono.size < frames) mono = FloatArray(frames)
            val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
            val scale = (if (isFloat) 1f else 1f / 32768f) / channels
            var i = 0
            for (f in 0 until frames) {
                var a = 0f
                for (c in 0 until channels) { a += if (isFloat) floats[i] else shorts[i].toFloat(); i++ }
                mono[f] = a * scale
            }
            return frames
        }
    }

    /** Collects samples into 64 KB writes. */
    private class PcmWriter(private val raf: RandomAccessFile) {
        private val bytes = ByteArray(64 * 1024)
        private var len = 0
        var bytesWritten = 0L
            private set

        fun write(samples: FloatArray, n: Int) {
            for (i in 0 until n) {
                val s = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
                bytes[len++] = s.toByte()
                bytes[len++] = (s shr 8).toByte()
                if (len == bytes.size) flush()
            }
        }

        fun flush() { raf.write(bytes, 0, len); bytesWritten += len; len = 0 }
    }
}

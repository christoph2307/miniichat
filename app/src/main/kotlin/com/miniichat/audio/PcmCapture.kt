package com.miniichat.audio

import com.miniichat.util.tr
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.sqrt

/** Microphone → 16 kHz mono PCM16 WAV; shared by [DictaphoneRecorder] and [ClipRecorder]. */
internal class PcmCapture private constructor(private val recorder: AudioRecord) {
    private val buf = ShortArray(WavIO.SAMPLE_RATE / 10) // 100 ms
    private val bytes = ByteArray(buf.size * 2)
    private var emptyReads = 0

    /** Level 0..1 of the last block written (scaled so normal speech fills about half the meter). */
    var level = 0f
        private set

    fun start() {
        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IOException(tr("The microphone is in use by another app", "Das Mikrofon wird von einer anderen App benutzt"))
        }
    }

    /** Wait for the next block (up to 100 ms); returns the samples read. Throws when the microphone is gone. */
    fun read(): Int {
        val n = recorder.read(buf, 0, buf.size)
        if (n < 0) throw IOException(tr("The microphone stopped working (code $n)", "Das Mikrofon funktioniert nicht mehr (Code $n)"))
        if (n == 0) {
            if (++emptyReads > 100) throw IOException(tr("The microphone delivers no sound", "Das Mikrofon liefert keinen Ton"))
            Thread.sleep(20)
        } else emptyReads = 0
        return n
    }

    /** Append the last [n] samples read to [raf]; returns the bytes written. */
    fun write(raf: RandomAccessFile, n: Int): Int {
        var sum = 0.0
        for (i in 0 until n) {
            val s = buf[i].toInt()
            sum += (s * s).toDouble()
            bytes[i * 2] = s.toByte()
            bytes[i * 2 + 1] = (s shr 8).toByte()
        }
        raf.write(bytes, 0, n * 2)
        level = (sqrt(sum / n) / 32768.0 * 6).coerceIn(0.0, 1.0).toFloat()
        return n * 2
    }

    fun release() {
        runCatching { recorder.stop() }
        recorder.release()
    }

    companion object {
        @SuppressLint("MissingPermission") // callers check RECORD_AUDIO
        fun open(): PcmCapture {
            val minBuf = AudioRecord.getMinBufferSize(
                WavIO.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) throw IOException(tr("Audio recording not supported on this device", "Dieses Gerät unterstützt keine Audioaufnahme"))
            // 2 s, so nothing is lost when a busy phone lets the reading thread wait
            val bufSize = maxOf(minBuf * 2, WavIO.SAMPLE_RATE * 2 * 2)
            val rec = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WavIO.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
            }.getOrNull()
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                throw IOException(tr("Microphone unavailable", "Mikrofon nicht verfügbar"))
            }
            return PcmCapture(rec)
        }
    }
}

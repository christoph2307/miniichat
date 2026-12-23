package com.miniichat.npu

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer

/**
 * Whisper Large v3 Turbo as compiled by Qualcomm for the NPU of the Snapdragon 8 Gen 2 (AI Hub Models),
 * run through ONNX Runtime's QNN backend. The encoder takes a 30 s mel spectrogram and returns the
 * keys/values for the decoder's cross attention; the decoder takes one token at a time.
 */
class QnnWhisper(dir: File, private val features: WhisperFeatures, say: (String) -> Unit = {}) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val encoder: OrtSession
    private val decoder: OrtSession

    init {
        fun open(name: String): OrtSession = OrtSession.SessionOptions().use { o ->
            say("Loading $name")
            o.setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_INFO)
            o.addQnn(mapOf("backend_path" to "libQnnHtp.so", "htp_performance_mode" to "burst"))
            o.addConfigEntry("session.disable_cpu_ep_fallback", "1")
            env.createSession(File(dir, "${name}_onnx/$name.onnx").absolutePath, o)
        }
        // the small part first: if only the large one fails, the reason is its size
        decoder = open("decoder")
        encoder = try { open("encoder") } catch (e: Throwable) { decoder.close(); throw e }
    }

    data class Result(val text: String, val melMs: Long, val encoderMs: Long, val decoderMs: Long, val tokens: Int)

    fun transcribe(audio: FloatArray, languageToken: Int = GERMAN): Result {
        val t0 = System.nanoTime()
        val mel = features.logMel(audio)
        val t1 = System.nanoTime()
        half(mel.size) { mel[it] }.let { tensor(it, 1, features.nMels.toLong(), WhisperFeatures.FRAMES.toLong()) }.use { input ->
            encoder.run(mapOf("input_features" to input)).use { cross ->
                val t2 = System.nanoTime()
                val tokens = decode(cross, languageToken)
                val t3 = System.nanoTime()
                return Result(features.text(tokens), (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000, tokens.size + PROMPT)
            }
        }
    }

    /** Greedy decoding without timestamps. The caches grow from the right end, the mask with them. */
    private fun decode(cross: OrtSession.Result, languageToken: Int): List<Int> {
        val crossInputs = cross.associate { it.key to it.value as OnnxTensor }
        val prompt = intArrayOf(START, languageToken, TRANSCRIBE, NO_TIMESTAMPS)
        val out = ArrayList<Int>()
        val mask = FloatArray(LENGTH) { -100f }
        val zeros = LAYERS.flatMap { l ->
            listOf("k_cache_self_${l}_in" to tensor(half(HEADS * 64 * (LENGTH - 1)) { 0f }, HEADS.toLong(), 1, 64, LENGTH - 1L),
                "v_cache_self_${l}_in" to tensor(half(HEADS * 64 * (LENGTH - 1)) { 0f }, HEADS.toLong(), 1, LENGTH - 1L, 64))
        }.toMap()
        var self: Map<String, OnnxTensor> = zeros
        var previous: OrtSession.Result? = null
        try {
            var token = prompt[0]
            for (n in 0 until LENGTH - 1) {
                mask[LENGTH - 1 - n] = 0f
                val id = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(token)), longArrayOf(1, 1))
                val position = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(n)), longArrayOf(1))
                val attention = tensor(half(LENGTH) { mask[it] }, 1, 1, 1, LENGTH.toLong())
                val result = try {
                    decoder.run(crossInputs + self + mapOf("input_ids" to id, "position_ids" to position, "attention_mask" to attention))
                } finally { id.close(); position.close(); attention.close() }
                previous?.close()
                previous = result
                self = LAYERS.flatMap { l -> listOf("k", "v").map { "${it}_cache_self_${l}" } }
                    .associate { "${it}_in" to result.get("${it}_out").get() as OnnxTensor }
                if (n + 1 < prompt.size) { token = prompt[n + 1]; continue }
                val logits = (result.get("logits").get() as OnnxTensor).floatBuffer
                token = END
                for (i in 0 until END) if (logits.get(i) > logits.get(token)) token = i // text tokens and "end" only
                if (token == END) break
                out += token
            }
        } finally {
            previous?.close()
            zeros.values.forEach { it.close() }
        }
        return out
    }

    private fun tensor(b: ByteBuffer, vararg shape: Long) = OnnxTensor.createTensor(env, b, shape, OnnxJavaType.FLOAT16)

    private inline fun half(n: Int, value: (Int) -> Float): ByteBuffer {
        val b = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until n) b.putShort(i * 2, toHalf(value(i)))
        return b
    }

    override fun close() { decoder.close(); encoder.close() }

    companion object {
        private const val LENGTH = 200
        private const val HEADS = 20
        private val LAYERS = 0..3
        private const val PROMPT = 4
        private const val END = 50257
        private const val START = 50258
        private const val GERMAN = 50261
        private const val TRANSCRIBE = 50360
        private const val NO_TIMESTAMPS = 50364

        /** Float to IEEE half (values here are small; tiny ones may become 0). */
        internal fun toHalf(f: Float): Short {
            val bits = f.toRawBits()
            val sign = (bits ushr 16) and 0x8000
            val v = (bits and 0x7fffffff) + 0x1000 // round to nearest
            return when {
                v >= 0x47800000 -> sign or 0x7bff
                v >= 0x38800000 -> sign or ((v - 0x38000000) ushr 13)
                else -> sign
            }.toShort()
        }
    }
}

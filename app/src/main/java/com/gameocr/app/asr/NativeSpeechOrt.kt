package com.gameocr.app.asr

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** All caller-owned tensors are released at the end of a run. Borrowed tensors stay owned by
 * their previous result, so the streaming encoder and decoder can re-use native caches. */
internal class NativeSpeechOrt(private val reduceWeightCopies: Boolean = false) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = mutableListOf<OrtSession>()

    fun session(dir: File, name: String, int8: Boolean = false): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            if (reduceWeightCopies) options.addConfigEntry("session.disable_prepacking", "1")
            if (int8) options.addConfigEntry("session.disable_quant_qdq", "1")
            env.createSession(File(dir, name).absolutePath, options).also(sessions::add)
        }

    fun run(session: OrtSession, outputs: Set<String> = emptySet(), inputs: Inputs.() -> Unit): OrtSession.Result =
        Inputs(env).use { args ->
            args.inputs()
            if (outputs.isEmpty()) session.run(args.bound) else session.run(args.bound, outputs)
        }

    override fun close() = sessions.closeAll()

    class Inputs(private val env: OrtEnvironment) : AutoCloseable {
        internal val bound = linkedMapOf<String, OnnxTensor>()
        private val owned = mutableListOf<OnnxTensor>()

        private fun own(name: String, tensor: OnnxTensor) {
            owned.add(tensor)
            borrow(name, tensor)
        }

        fun floats(name: String, data: FloatArray, vararg shape: Long) =
            own(name, OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape))

        fun longs(name: String, data: LongArray, vararg shape: Long) =
            own(name, OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape))

        fun bools(name: String, data: ByteArray, vararg shape: Long) =
            own(name, OnnxTensor.createTensor(env, ByteBuffer.wrap(data), shape, OnnxJavaType.BOOL))

        fun scalar(name: String, value: Long) = longs(name, longArrayOf(value))

        fun borrow(name: String, tensor: OnnxTensor) {
            check(bound.put(name, tensor) == null) { "Duplicate ONNX input: $name" }
        }

        override fun close() = owned.closeAll()
    }
}

private fun MutableList<out AutoCloseable>.closeAll() {
    var failure: Throwable? = null
    while (isNotEmpty()) {
        try {
            removeAt(lastIndex).close()
        } catch (error: Throwable) {
            val first = failure
            if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
        }
    }
    failure?.let { throw it }
}

internal fun AutoCloseable.closeAfterFailure(error: Throwable) {
    try {
        close()
    } catch (cleanup: Throwable) {
        if (cleanup !== error) error.addSuppressed(cleanup)
    }
}

internal fun OrtSession.Result.tensor(name: String): OnnxTensor =
    get(name).orElseThrow { IllegalStateException("Missing ONNX output $name") } as OnnxTensor

internal fun OrtSession.Result.floats(name: String): FloatArray =
    tensor(name).floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }

internal fun OrtSession.Result.longs(name: String): LongArray =
    tensor(name).longBuffer.let { buffer -> LongArray(buffer.remaining()).also { buffer.get(it) } }

internal interface NativeSpeechRecognizer : AutoCloseable {
    fun begin(): NativeSpeechTurn
}

internal interface NativeSpeechTurn : AutoCloseable {
    fun accept(samples: FloatArray): String
    fun finish(): String
    override fun close() = Unit
}

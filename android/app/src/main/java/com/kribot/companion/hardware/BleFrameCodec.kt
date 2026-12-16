package com.kribot.companion.hardware

import com.kribot.companion.domain.ProtocolConstants
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.TimeProvider
import java.io.ByteArrayOutputStream

object BleFrameCodec {
    fun encodeLine(jsonCompact: String): ByteArray {
        val clean = jsonCompact.replace("\r", "").replace("\n", "")
        val withNewline = "$clean\n"
        val bytes = withNewline.toByteArray(Charsets.UTF_8)
        require(bytes.size <= ProtocolConstants.MAX_BLE_MESSAGE_BYTES) {
            "Message exceeds ${ProtocolConstants.MAX_BLE_MESSAGE_BYTES} bytes (${bytes.size})"
        }
        return bytes
    }

    fun chunkMessage(jsonCompact: String, attPayloadBytes: Int): List<ByteArray> {
        val bytes = encodeLine(jsonCompact)
        val chunkSize = attPayloadBytes.coerceAtLeast(20)
        val out = ArrayList<ByteArray>((bytes.size + chunkSize - 1) / chunkSize)
        var offset = 0
        while (offset < bytes.size) {
            val end = (offset + chunkSize).coerceAtMost(bytes.size)
            out.add(bytes.copyOfRange(offset, end))
            offset = end
        }
        return out
    }
}

sealed interface FrameReassemblyResult {
    data class Message(val jsonLine: String) : FrameReassemblyResult
    data class Error(val code: ProtocolErrorCode, val detail: String) : FrameReassemblyResult
}

class BleFrameReassembler(
    private val clock: TimeProvider,
    private val maxBytes: Int = ProtocolConstants.MAX_BLE_MESSAGE_BYTES,
    private val timeoutMs: Long = 2_000L
) {
    private val buffer = ByteArrayOutputStream()
    private var frameStartMs: Long = -1L

    fun feed(chunk: ByteArray): List<FrameReassemblyResult> {
        val results = mutableListOf<FrameReassemblyResult>()
        val now = clock.monotonicMillis()

        if (buffer.size() > 0 && frameStartMs >= 0L && (now - frameStartMs) > timeoutMs) {
            reset()
            results.add(FrameReassemblyResult.Error(ProtocolErrorCode.FRAME_TIMEOUT, "Incomplete BLE frame timed out"))
        }

        for (b in chunk) {
            if (b == '\r'.code.toByte()) {
                continue
            }
            if (b == '\n'.code.toByte()) {
                val line = buffer.toString(Charsets.UTF_8.name())
                reset()
                if (line.isNotEmpty()) {
                    results.add(FrameReassemblyResult.Message(line))
                }
                continue
            }
            if (buffer.size() == 0) {
                frameStartMs = now
            }
            if (buffer.size() + 1 >= maxBytes) {
                reset()
                results.add(FrameReassemblyResult.Error(ProtocolErrorCode.FRAME_TOO_LARGE, "BLE frame exceeded $maxBytes bytes"))
                return results
            }
            buffer.write(b.toInt())
        }
        return results
    }

    fun checkTimeout(): FrameReassemblyResult.Error? {
        val now = clock.monotonicMillis()
        if (buffer.size() > 0 && frameStartMs >= 0L && (now - frameStartMs) > timeoutMs) {
            reset()
            return FrameReassemblyResult.Error(ProtocolErrorCode.FRAME_TIMEOUT, "Incomplete BLE frame timed out")
        }
        return null
    }

    fun reset() {
        buffer.reset()
        frameStartMs = -1L
    }
}

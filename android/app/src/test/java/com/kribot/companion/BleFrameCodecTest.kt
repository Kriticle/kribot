package com.kribot.companion

import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.hardware.BleFrameCodec
import com.kribot.companion.hardware.BleFrameReassembler
import com.kribot.companion.hardware.FrameReassemblyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleFrameCodecTest {

    @Test
    fun chunksAndReassemblesAcrossArbitraryGattBoundaries() {
        val clock = FakeClock()
        val reassembler = BleFrameReassembler(clock)
        val msg = """{"v":1,"type":"PLAN","session":"s1","id":"p1","steps":[{"action":"NOD","expression":"HAPPY","sound":"HAPPY_CHIRP","duration_ms":900}]}"""
        val chunks = BleFrameCodec.chunkMessage(msg, attPayloadBytes = 20)
        assertTrue(chunks.size > 3)

        val decoded = mutableListOf<FrameReassemblyResult>()
        for (chunk in chunks) {
            decoded.addAll(reassembler.feed(chunk))
        }
        assertEquals(1, decoded.size)
        val first = decoded.first() as FrameReassemblyResult.Message
        assertEquals(msg, first.jsonLine)
    }

    @Test
    fun rejectsOversizedAndTimedOutFrames() {
        val clock = FakeClock()
        val reassembler = BleFrameReassembler(clock, maxBytes = 64, timeoutMs = 500L)

        val tooBig = "x".repeat(70).toByteArray()
        val resBig = reassembler.feed(tooBig)
        assertTrue(resBig.single() is FrameReassemblyResult.Error)
        assertEquals(ProtocolErrorCode.FRAME_TOO_LARGE, (resBig.single() as FrameReassemblyResult.Error).code)

        reassembler.feed("{\"partial\":1".toByteArray())
        clock.advance(600L)
        val timeoutErr = reassembler.checkTimeout()
        assertEquals(ProtocolErrorCode.FRAME_TIMEOUT, timeoutErr?.code)
    }
}

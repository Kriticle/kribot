package com.kribot.companion

import com.kribot.companion.domain.BleUuids
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.SoundPreset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProtocolRegistryConsistencyTest {
    private fun locateProtocolFile(relPath: String): File {
        val candidates = listOf(
            File("../protocol/$relPath"),
            File("protocol/$relPath"),
            File("../../protocol/$relPath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate protocol/$relPath from ${File(".").absolutePath}")
    }

    @Test
    fun capabilitiesJsonMatchesKotlinEnumsAndUuids() {
        val raw = locateProtocolFile("capabilities.v1.json").readText()
        val obj = Json.parseToJsonElement(raw).jsonObject

        val actions = obj["actions"]!!.jsonArray.map {
            it.jsonObject["name"]!!.jsonPrimitive.content
        }
        assertEquals(MovementAction.entries.map { it.name }, actions)

        val expressions = obj["expressions"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(Expression.entries.map { it.name }, expressions)

        val sounds = obj["sounds"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(SoundPreset.entries.map { it.name }, sounds)

        val errors = obj["error_codes"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ProtocolErrorCode.entries.map { it.name }, errors)

        val ble = obj["ble"]!!.jsonObject
        assertEquals(BleUuids.SERVICE_UUID.toString(), ble["service_uuid"]!!.jsonPrimitive.content)
        assertEquals(BleUuids.RX_UUID.toString(), ble["rx_uuid"]!!.jsonPrimitive.content)
        assertEquals(BleUuids.TX_UUID.toString(), ble["tx_uuid"]!!.jsonPrimitive.content)
        assertEquals(BleUuids.URGENT_STOP_UUID.toString(), ble["urgent_stop_uuid"]!!.jsonPrimitive.content)

        // Verify per-action bounds match registry
        for (item in obj["actions"]!!.jsonArray) {
            val a = item.jsonObject
            val enumVal = MovementAction.valueOf(a["name"]!!.jsonPrimitive.content)
            assertTrue(enumVal.minMs == a["min_ms"]!!.jsonPrimitive.content.toInt())
            assertTrue(enumVal.maxMs == a["max_ms"]!!.jsonPrimitive.content.toInt())
            assertTrue(enumVal.realEnabledDefault == a["real_enabled_default"]!!.jsonPrimitive.content.toBoolean())
        }
    }
}

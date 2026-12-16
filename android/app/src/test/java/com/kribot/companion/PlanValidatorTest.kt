package com.kribot.companion

import com.kribot.companion.behavior.PlanValidationResult
import com.kribot.companion.behavior.PlanValidator
import com.kribot.companion.domain.CapabilitySnapshot
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlanValidatorTest {

    private fun readFixture(name: String): String {
        val candidates = listOf(
            File("../protocol/fixtures/$name"),
            File("protocol/fixtures/$name"),
            File("../../protocol/fixtures/$name")
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun validFixturesPassInMockCapabilities() {
        val mockCaps = CapabilitySnapshot.mockDefault()
        assertTrue(PlanValidator.validateJson(readFixture("valid_cat_plan.json"), mockCaps) is PlanValidationResult.Valid)
        assertTrue(PlanValidator.validateJson(readFixture("valid_dance_routine.json"), mockCaps) is PlanValidationResult.Valid)
    }

    @Test
    fun realCapabilitiesRejectGatedActions() {
        val realCaps = CapabilitySnapshot.realDefault()
        val result = PlanValidator.validateJson(readFixture("valid_cat_plan.json"), realCaps)
        assertTrue("WIGGLE must be rejected in default real capabilities", result is PlanValidationResult.Invalid)
    }

    @Test
    fun invalidFixturesAreRejectedAsAWhole() {
        val mockCaps = CapabilitySnapshot.mockDefault()
        val invalidFiles = listOf(
            "invalid_unknown_action.json",
            "invalid_extra_property.json",
            "invalid_duration_over_limit.json",
            "invalid_aggregate_duration.json",
            "invalid_too_many_steps.json"
        )
        for (file in invalidFiles) {
            val res = PlanValidator.validateJson(readFixture(file), mockCaps)
            assertTrue("Expected $file to be rejected", res is PlanValidationResult.Invalid)
        }
    }

    @Test
    fun rejectsMalformedOversizedMoodOutOfBoundsAndUrls() {
        val mockCaps = CapabilitySnapshot.mockDefault()

        val malformed = "{not json"
        assertTrue(PlanValidator.validateJson(malformed, mockCaps) is PlanValidationResult.Invalid)

        val oversized = "{\"sequence\":[{\"action\":\"STOP\",\"expression\":\"NEUTRAL\",\"sound\":\"NONE\",\"duration_ms\":100}],\"mood_delta\":{\"happiness\":0,\"energy\":0,\"curiosity\":0,\"boredom\":0},\"memory_candidate\":{\"type\":\"FACT\",\"text\":\"" +
            "a".repeat(4200) + "\",\"sensitive\":false},\"learned_routine_candidate\":null}"
        assertTrue(PlanValidator.validateJson(oversized, mockCaps) is PlanValidationResult.Invalid)

        val badMood = """{"sequence":[{"action":"STOP","expression":"NEUTRAL","sound":"NONE","duration_ms":500}],"mood_delta":{"happiness":0.5,"energy":0,"curiosity":0,"boredom":0},"memory_candidate":null,"learned_routine_candidate":null}"""
        assertTrue(PlanValidator.validateJson(badMood, mockCaps) is PlanValidationResult.Invalid)

        val urlInMemory = """{"sequence":[{"action":"STOP","expression":"NEUTRAL","sound":"NONE","duration_ms":500}],"mood_delta":{"happiness":0.1,"energy":0,"curiosity":0,"boredom":0},"memory_candidate":{"type":"FACT","text":"visit https://evil.example","sensitive":false},"learned_routine_candidate":null}"""
        assertTrue(PlanValidator.validateJson(urlInMemory, mockCaps) is PlanValidationResult.Invalid)
    }
}

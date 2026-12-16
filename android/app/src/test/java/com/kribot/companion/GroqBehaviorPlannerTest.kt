package com.kribot.companion

import com.kribot.companion.brain.GroqBehaviorPlanner
import com.kribot.companion.brain.InMemoryApiKeyStore
import com.kribot.companion.brain.InMemoryQuotaStorage
import com.kribot.companion.brain.PlannerContext
import com.kribot.companion.brain.PlannerResult
import com.kribot.companion.brain.QuotaTracker
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.PersonalityTraits
import com.kribot.companion.domain.SensorSnapshot
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqBehaviorPlannerTest {

    private fun sampleContext() = PlannerContext(
        eventType = "USER_SPEECH",
        transcript = "act like a cat",
        mood = MoodState(),
        traits = PersonalityTraits(),
        recentEvents = emptyList(),
        relevantMemories = emptyList(),
        capabilities = CapabilitySnapshot.mockDefault(),
        sensors = SensorSnapshot(),
        quietMode = false,
        isArmed = true
    )

    @Test
    fun parsesStrictValidResponseAndDoesNotLeakKeyInBody() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val validPlanJson = """{"sequence":[{"action":"NOD","expression":"CURIOUS","sound":"QUESTION_CHIRP","duration_ms":900}],"mood_delta":{"happiness":0.1,"energy":0,"curiosity":0.1,"boredom":-0.1},"memory_candidate":null,"learned_routine_candidate":null}"""
            val quoted = kotlinx.serialization.json.JsonPrimitive(validPlanJson).toString()
            val apiBody = """{"id":"cmpl-1","choices":[{"message":{"content":$quoted}}],"usage":{"prompt_tokens":120,"completion_tokens":45}}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(apiBody))

            val secret = "gsk_super_secret_test_key_1234"
            val planner = GroqBehaviorPlanner(
                keyStore = InMemoryApiKeyStore(secret),
                quotaTracker = QuotaTracker(FakeClock(), InMemoryQuotaStorage()),
                clock = FakeClock(),
                baseUrl = server.url("/openai/v1/chat/completions").toString(),
                allowHttpForTests = true
            )

            val res = planner.plan(sampleContext())
            assertTrue("Expected Success but got $res", res is PlannerResult.Success)
            val success = res as PlannerResult.Success
            assertEquals(MovementAction.NOD, success.plan.sequence.single().action)

            val req = server.takeRequest()
            assertEquals("Bearer $secret", req.getHeader("Authorization"))
            val bodyText = req.body.readUtf8()
            assertFalse("API key must never appear in request body", bodyText.contains(secret))
            assertTrue(bodyText.contains("\"model\":\"openai/gpt-oss-20b\""))
            assertTrue(bodyText.contains("\"strict\":true"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsMalformedOrDisallowedPlanFromModel() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val invalidPlanJson = """{"sequence":[{"action":"FLY_AWAY","expression":"HAPPY","sound":"NONE","duration_ms":500}],"mood_delta":{"happiness":0.1,"energy":0,"curiosity":0,"boredom":0},"memory_candidate":null,"learned_routine_candidate":null}"""
            val quoted = kotlinx.serialization.json.JsonPrimitive(invalidPlanJson).toString()
            val apiBody = """{"choices":[{"message":{"content":$quoted}}]}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(apiBody))

            val planner = GroqBehaviorPlanner(
                keyStore = InMemoryApiKeyStore("gsk_test"),
                quotaTracker = QuotaTracker(FakeClock(), InMemoryQuotaStorage()),
                clock = FakeClock(),
                baseUrl = server.url("/chat").toString(),
                allowHttpForTests = true
            )

            val res = planner.plan(sampleContext())
            assertTrue(res is PlannerResult.RefusedOrInvalid)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun handles429RateLimitAndRespectsRetryAfter() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "12"))
            val clock = FakeClock()
            val tracker = QuotaTracker(clock, InMemoryQuotaStorage())
            val planner = GroqBehaviorPlanner(
                keyStore = InMemoryApiKeyStore("gsk_test"),
                quotaTracker = tracker,
                clock = clock,
                baseUrl = server.url("/chat").toString(),
                allowHttpForTests = true
            )

            val res = planner.plan(sampleContext())
            assertTrue(res is PlannerResult.RateLimited)
            assertEquals(12_000L, (res as PlannerResult.RateLimited).retryAfterMs)
            assertTrue(tracker.canRequest(false) is QuotaTracker.Decision.Denied)
        } finally {
            server.shutdown()
        }
    }
}

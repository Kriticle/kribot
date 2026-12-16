package com.kribot.companion

import com.kribot.companion.behavior.LocalBehaviorEngine
import com.kribot.companion.behavior.LocalResolution
import com.kribot.companion.behavior.PersonalityEngine
import com.kribot.companion.behavior.PlanValidator
import com.kribot.companion.behavior.TriggerNormalizer
import com.kribot.companion.domain.ApprovalStatus
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.LearnedRoutineRecord
import com.kribot.companion.domain.MoodDelta
import com.kribot.companion.domain.MoodState
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.ValidatedBehaviorStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerAndPersonalityTest {

    @Test
    fun triggerNormalizationStripsPunctuationAndCase() {
        assertEquals("potato", TriggerNormalizer.normalize("  Potato!! "))
        assertEquals("do a spin", TriggerNormalizer.normalize("Do   a   SPIN?!"))
    }

    @Test
    fun moodClampsToZeroOneAndDeltasToPointTwo() {
        val high = MoodState(happiness = 0.95f, energy = 0.05f, curiosity = 0.5f, boredom = 0.98f)
        val updated = PersonalityEngine.applyDelta(
            high,
            MoodDelta(happiness = 0.9f, energy = -0.9f, curiosity = 0.2f, boredom = 0.5f)
        )
        assertEquals(1.0f, updated.happiness, 0.0001f)
        assertEquals(0.0f, updated.energy, 0.0001f)
        assertEquals(0.7f, updated.curiosity, 0.0001f)
        assertEquals(1.0f, updated.boredom, 0.0001f)
    }

    @Test
    fun quietHoursWrapAroundMidnight() {
        assertTrue(PersonalityEngine.isQuietHour(23, 22, 7))
        assertTrue(PersonalityEngine.isQuietHour(3, 22, 7))
        assertFalse(PersonalityEngine.isQuietHour(14, 22, 7))
        assertFalse(PersonalityEngine.isQuietHour(7, 22, 7))
    }

    @Test
    fun localStopHasPriorityOverApprovedRoutineWithSameTrigger() {
        val engine = LocalBehaviorEngine()
        val stepsJson = PlanValidator.serializeSteps(
            listOf(ValidatedBehaviorStep(MovementAction.DANCE, Expression.EXCITED, SoundPreset.CELEBRATION, 1000))
        )
        val routines = listOf(
            LearnedRoutineRecord(1L, "stop", "stop", stepsJson, 1, enabled = true, approvalStatus = ApprovalStatus.APPROVED, timestampMs = 1L),
            LearnedRoutineRecord(2L, "potato", "potato", stepsJson, 1, enabled = true, approvalStatus = ApprovalStatus.APPROVED, timestampMs = 2L)
        )
        val stopRes = engine.resolveUserText("STOP!!", routines, CapabilitySnapshot.mockDefault(), isArmed = true)
        assertTrue(stopRes is LocalResolution.ImmediateStop)

        val potatoRes = engine.resolveUserText("Potato!", routines, CapabilitySnapshot.mockDefault(), isArmed = true)
        assertTrue(potatoRes is LocalResolution.MatchedRoutine)
    }
}

package com.gameocr.app.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrMemoryPolicyTest {
    private val fileBytes = AsrModelId.VISAI_PERFORMANCE.totalBytes
    private val largestGraph = AsrModelId.VISAI_PERFORMANCE.files.maxOf { it.bytes }
    private val total = 12_000_000_000L
    private val androidThreshold = 650_000_000L

    @Test fun `balanced uses an available memory estimate rather than marketing RAM or three full copies`() {
        val report = assess(4_400_000_000L)
        assertNull(report.block)
        assertEquals(fileBytes + largestGraph + 768 * MIB, report.peakEstimate)
        assertEquals(report.peakEstimate + androidThreshold, report.requiredAvailable)
        assertTrue(report.requiredAvailable < fileBytes * 3 + 256_000_000L + androidThreshold)
    }

    @Test fun `conservative reserve increases the normal requirement only`() {
        val balanced = assess(4_400_000_000L)
        val conservative = assess(4_400_000_000L, level = AsrMemoryProtection.CONSERVATIVE)
        assertEquals(balanced.requiredAvailable + 512 * MIB, conservative.requiredAvailable)
        assertEquals(balanced.manualMinimum, conservative.manualMinimum)
        assertEquals(AsrMemoryPolicy.Block.BELOW_ESTIMATE, conservative.block)
        assertTrue(conservative.canTryManually)
    }

    @Test fun `one time permission cannot bypass system pressure or minimum workspace`() {
        val floor = assess(9_000_000_000L).manualMinimum
        val below = assess(floor - 1)
        assertEquals(AsrMemoryPolicy.Block.BELOW_FLOOR, below.block)
        assertFalse(below.canTryManually)
        assertTrue(assess(floor).canTryManually)
        val pressure = assess(9_000_000_000L, low = true)
        assertEquals(AsrMemoryPolicy.Block.SYSTEM_LOW, pressure.block)
        assertFalse(pressure.canTryManually)
        assertEquals(AsrMemoryPolicy.Block.SYSTEM_LOW, assess(androidThreshold).block)
    }

    @Test fun `missing memory readings and low total capacity cannot grant a manual attempt`() {
        val unknown = assess(0L, totalMemory = 0L)
        assertEquals(AsrMemoryPolicy.Block.UNKNOWN, unknown.block)
        assertFalse(unknown.canTryManually)
        assertFalse(assess(9_000_000_000L, totalMemory = 2_000_000_000L).canTryManually)
    }

    @Test fun `legacy models keep their threshold and do not qualify for an override`() {
        val memory = AsrMemoryPolicy.Snapshot(total, 1_000_000_000L, androidThreshold, false)
        val report = AsrMemoryPolicy.assess(memory, 400_000_000L, 350_000_000L, false, false,
            AsrMemoryProtection.CONSERVATIVE)
        assertEquals(1_456_000_000L, report.peakEstimate)
        assertEquals(report.peakEstimate + androidThreshold, report.requiredAvailable)
        assertFalse(report.canTryManually)
    }

    private fun assess(
        available: Long,
        low: Boolean = false,
        level: AsrMemoryProtection = AsrMemoryProtection.BALANCED,
        totalMemory: Long = total,
    ) = AsrMemoryPolicy.assess(
        AsrMemoryPolicy.Snapshot(totalMemory, available, androidThreshold, low),
        fileBytes, largestGraph, visai = true, attention = true, protection = level,
    )

    private companion object { const val MIB = 1_048_576L }
}

package com.gameocr.app.asr

internal enum class AsrMemoryProtection { BALANCED, CONSERVATIVE }

internal object AsrMemoryPolicy {
    private const val MIB = 1_048_576L

    data class Snapshot(val total: Long, val available: Long, val threshold: Long, val lowMemory: Boolean)

    enum class Block { UNKNOWN, SYSTEM_LOW, BELOW_FLOOR, BELOW_ESTIMATE }

    data class Assessment(
        val snapshot: Snapshot,
        val peakEstimate: Long,
        val requiredAvailable: Long,
        val manualMinimum: Long,
        val block: Block?,
    ) {
        val canTryManually: Boolean get() = block == Block.BELOW_ESTIMATE
    }

    fun assess(
        snapshot: Snapshot,
        weights: Long,
        largestGraph: Long,
        visai: Boolean,
        attention: Boolean,
        protection: AsrMemoryProtection,
    ): Assessment {
        // Sessions open serially and keep their weights. Allow a second copy of the largest
        // graph during initialization plus inference workspace and attention caches.
        val workspace = (if (attention) 768 else 512) * MIB
        val peak = if (visai) weights + largestGraph + workspace else weights * 3 + 256_000_000L
        val reserve = if (visai) maxOf(snapshot.threshold, 256 * MIB) else snapshot.threshold
        val extra = if (visai && protection == AsrMemoryProtection.CONSERVATIVE) 512 * MIB else 0L
        val required = peak + reserve + extra
        val manualMinimum = if (visai) weights + workspace + reserve else required
        val block = when {
            snapshot.total <= 0 || snapshot.available < 0 || snapshot.threshold < 0 -> Block.UNKNOWN
            snapshot.lowMemory || snapshot.available <= snapshot.threshold -> Block.SYSTEM_LOW
            minOf(snapshot.available, snapshot.total) < manualMinimum -> Block.BELOW_FLOOR
            minOf(snapshot.available, snapshot.total) < required -> Block.BELOW_ESTIMATE
            else -> null
        }
        return Assessment(snapshot, peak, required, manualMinimum, block)
    }
}

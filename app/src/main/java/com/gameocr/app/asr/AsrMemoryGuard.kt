package com.gameocr.app.asr

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.gameocr.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

internal class AsrMemoryGuard(private val context: Context) {
    private val preferences = context.getSharedPreferences("asr_memory", Context.MODE_PRIVATE)
    private val selectedProtection = MutableStateFlow(
        AsrMemoryProtection.entries.firstOrNull { it.name == preferences.getString("protection", null) }
            ?: AsrMemoryProtection.BALANCED,
    )
    val protection = selectedProtection.asStateFlow()

    data class Attempt(val model: AsrModelId, val expiresAt: Long)
    private val attempt = MutableStateFlow<Attempt?>(null)
    val manualAttempt = attempt.asStateFlow()

    fun select(value: AsrMemoryProtection) {
        preferences.edit().putString("protection", value.name).apply()
        clearManualAttempt()
        selectedProtection.value = value
    }

    fun assess(model: AsrModelId): AsrMemoryPolicy.Assessment = assess(model, model.totalBytes)

    fun requestManualAttempt(model: AsrModelId) {
        if (assess(model).canTryManually) {
            attempt.value = Attempt(model, SystemClock.elapsedRealtime() + ATTEMPT_LIFETIME_MS)
        }
    }

    fun clearManualAttempt() { attempt.value = null }

    fun remainingMillis(value: Attempt): Long = (value.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    fun clearExpiredAttempt(value: Attempt) {
        if (remainingMillis(value) == 0L) attempt.compareAndSet(value, null)
    }

    fun check(model: AsrModelId?, bytes: Long) {
        // Any load consumes the pending authorization. An authorization for one model never
        // permits another, including a custom model whose measured bytes match.
        val permission = attempt.getAndUpdate { null }
        if (bytes < 300_000_000L) return
        val report = assess(model, bytes)
        if (report.block == null) return
        if (report.canTryManually && permission != null && permission.model == model &&
            remainingMillis(permission) > 0L
        ) return
        error("${reason(report)}\n${details(report)}")
    }

    fun details(report: AsrMemoryPolicy.Assessment): String = context.getString(
        R.string.asr_memory_details,
        gib(report.snapshot.total), gib(report.snapshot.available), gib(report.peakEstimate),
        gib(report.requiredAvailable), gib(report.snapshot.threshold), gib(report.manualMinimum),
    )

    fun reason(report: AsrMemoryPolicy.Assessment): String = context.getString(when (report.block) {
        null -> R.string.asr_memory_ready
        AsrMemoryPolicy.Block.UNKNOWN -> R.string.asr_memory_unknown
        AsrMemoryPolicy.Block.SYSTEM_LOW -> R.string.asr_memory_system_low
        AsrMemoryPolicy.Block.BELOW_FLOOR -> R.string.asr_memory_below_floor
        AsrMemoryPolicy.Block.BELOW_ESTIMATE -> R.string.asr_memory_below_estimate
    })

    private fun assess(model: AsrModelId?, bytes: Long): AsrMemoryPolicy.Assessment {
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        val attention = model == AsrModelId.VISAI_PERFORMANCE
        val visai = attention || model == AsrModelId.VISAI_STREAM
        return AsrMemoryPolicy.assess(
            AsrMemoryPolicy.Snapshot(info.totalMem, info.availMem, info.threshold, info.lowMemory),
            bytes, model?.files?.maxOf { it.bytes } ?: bytes, visai, attention, protection.value,
        )
    }

    private fun gib(value: Long): Double = value.toDouble() / 1_073_741_824L

    private companion object {
        const val ATTEMPT_LIFETIME_MS = 120_000L
    }
}

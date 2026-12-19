package com.misterdownloadmanager.android.engine

import android.app.ActivityManager
import android.content.Context

/**
 * Resolves safe streaming ring-buffer and reverse-proxy LRU cache limits based on device RAM.
 * Standard devices keep the full 32 MB budget; low-RAM phones (`isLowRamDevice` or < 3 GB total
 * memory) scale down safely to 8 MB to prevent OOM / low-memory kills.
 */
object VdmMemoryBudget {
    const val STANDARD_BYTES: Long = 32L * 1024L * 1024L
    const val LOW_RAM_BYTES: Long = 8L * 1024L * 1024L
    const val LOW_RAM_THRESHOLD_BYTES: Long = 3L * 1024L * 1024L * 1024L

    fun resolveBudgetBytes(isLowRamDevice: Boolean, totalMemBytes: Long): Long {
        if (isLowRamDevice) return LOW_RAM_BYTES
        if (totalMemBytes in 1L until LOW_RAM_THRESHOLD_BYTES) return LOW_RAM_BYTES
        return STANDARD_BYTES
    }

    fun ringBufferBytes(context: Context): Long = resolveFromContext(context)

    fun proxyCacheBytes(context: Context): Long = resolveFromContext(context)

    private fun resolveFromContext(context: Context): Long = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return@runCatching STANDARD_BYTES
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        resolveBudgetBytes(am.isLowRamDevice, memInfo.totalMem)
    }.getOrDefault(STANDARD_BYTES)
}

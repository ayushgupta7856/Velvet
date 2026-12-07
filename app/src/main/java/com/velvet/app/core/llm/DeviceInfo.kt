package com.velvet.app.core.llm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

data class DeviceInfo(
    val totalRamGb: Double,
    val freeStorageGb: Double,
    val cpuCores: Int,
    val cpuFeatures: Set<String>,
    val abi: String,
) {
    val supported: Boolean get() = abi == "arm64-v8a"

    companion object {
        fun read(context: Context): DeviceInfo {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val stat = StatFs(context.filesDir.absolutePath)
            val features = runCatching {
                File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Features") }
                    ?.substringAfter(":")?.trim()?.split(" ")?.toSet()
            }.getOrNull().orEmpty()
            return DeviceInfo(
                totalRamGb = mi.totalMem / 1_073_741_824.0,
                freeStorageGb = stat.availableBytes / 1_073_741_824.0,
                cpuCores = Runtime.getRuntime().availableProcessors(),
                cpuFeatures = features,
                abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "",
            )
        }
    }

    /** Lite for 4–6 GB, Standard for ~8 GB, Pro for 12 GB+ (reported RAM is a bit below the marketing number). */
    fun recommendedTier(): String = when {
        totalRamGb >= 10.5 -> "pro"
        totalRamGb >= 6.8 -> "standard"
        else -> "lite"
    }

    /**
     * Threads for the chat model = the phone's fast cores. Using the slow "little" cores too
     * makes every token wait for the slowest core, which is much slower.
     */
    fun recommendedThreads(): Int {
        val freqs = (0 until cpuCores).mapNotNull { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
        if (freqs.size == cpuCores && freqs.isNotEmpty()) {
            val top = freqs.max()
            val fast = freqs.count { it >= top * 0.7 }
            // Phones with only 2 fast cores (e.g. 2+6 designs) still write faster with 4 threads.
            return maxOf(fast, minOf(4, cpuCores)).coerceIn(2, 6)
        }
        return (cpuCores / 2).coerceIn(2, 6)
    }

    fun coreMaxMhz(): List<Long> = (0 until cpuCores).mapNotNull { i ->
        runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000 }.getOrNull()
    }

    fun describeCpu(): String {
        val tags = listOfNotNull(
            "NEON".takeIf { "asimd" in cpuFeatures },
            "dotprod".takeIf { "asimddp" in cpuFeatures },
            "i8mm".takeIf { "i8mm" in cpuFeatures },
            "SVE".takeIf { "sve" in cpuFeatures },
        )
        return "$cpuCores cores" + if (tags.isNotEmpty()) " · " + tags.joinToString(" ") else ""
    }
}

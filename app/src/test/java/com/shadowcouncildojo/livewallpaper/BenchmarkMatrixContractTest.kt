package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Validates that the full emulator hardware benchmark matrix covers every supported Android API level
 * (26..36), every supported emulator form factor (small low-RAM, flip, rollable, resizable, tablet,
 * desktop freeform, 16KB page-size flagship), all 4 GPU backends (host, swangle, swiftshader, lavapipe),
 * live virtual hardware injection hooks, and the breaking-point stress test suite.
 */
class BenchmarkMatrixContractTest {

    private fun loadMatrixText(): String {
        val candidates = listOf(
            File("../tools/benchmark_matrix.json"),
            File("tools/benchmark_matrix.json")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("tools/benchmark_matrix.json not found from cwd=${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun matrixCoversAllSupportedAndroidApiLevelsContinuously() {
        val text = loadMatrixText()
        val apiSet = Regex(""""api"\s*:\s*(\d+)""").findAll(text).map { it.groupValues[1].toInt() }.toSet()
        assertEquals(
            "Matrix must cover every supported Android API level 26..36 without gaps",
            (26..36).toSet(),
            apiSet
        )
    }

    @Test
    fun matrixCoversAllEmulatorHardwareFormFactorsAndGpuBackends() {
        val text = loadMatrixText()
        val formFactors = Regex(""""formFactor"\s*:\s*"([^"]+)"""").findAll(text).map { it.groupValues[1] }.toSet()
        val requiredFormFactors = setOf(
            "compact_phone",
            "qhd_tall_phone",
            "tablet",
            "foldable",
            "small_low_ram",
            "flip_foldable",
            "rollable",
            "resizable",
            "desktop_freeform",
            "ps16k_flagship"
        )
        for (ff in requiredFormFactors) {
            assertTrue("Matrix must include hardware form factor '$ff'", formFactors.contains(ff))
        }

        val gpuModes = Regex(""""gpuMode"\s*:\s*"([^"]+)"""").findAll(text).map { it.groupValues[1] }.toSet()
        for (mode in setOf("host", "swangle", "swiftshader", "lavapipe")) {
            assertTrue("Matrix must include GPU backend '$mode'", gpuModes.contains(mode))
        }

        assertTrue("Matrix must include 16 KB page-size image", text.contains("google_apis_ps16k"))
        assertTrue("Matrix must include 1024 MB low-RAM tier", Regex(""""ramMb"\s*:\s*1024\b""").containsMatchIn(text))
    }

    @Test
    fun matrixEnforcesZeroGlErrorsZeroCrashesAndBreakingPointSuite() {
        val text = loadMatrixText()
        assertTrue("maxGlErrors must be 0", Regex(""""maxGlErrors"\s*:\s*0\b""").containsMatchIn(text))
        assertTrue("maxCrashCount must be 0", Regex(""""maxCrashCount"\s*:\s*0\b""").containsMatchIn(text))
        assertTrue("Runner script must exist", File("../tools/emulator_benchmark_matrix.py").isFile || File("tools/emulator_benchmark_matrix.py").isFile)
        val stressCandidates = listOf(
            File("src/androidTest/java/com/shadowcouncildojo/livewallpaper/DojoBreakingPointStressTest.kt"),
            File("app/src/androidTest/java/com/shadowcouncildojo/livewallpaper/DojoBreakingPointStressTest.kt")
        )
        val stressSrc = stressCandidates.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
            ?: error("DojoBreakingPointStressTest.kt missing")
        assertTrue("Must test resolution cliff", stressSrc.contains("runResolutionCliff"))
        assertTrue("Must test overdraw cliff", stressSrc.contains("runOverdrawCliff"))
        assertTrue("Must test sustained soak", stressSrc.contains("runSustainedSoak"))
        assertTrue("Must test EGL context churn", stressSrc.contains("runEglContextChurn"))
        assertTrue("Must test adversarial fuzzing", stressSrc.contains("runAdversarialFuzz"))
        assertTrue("Must test memory pressure OOM envelope", stressSrc.contains("runMemoryPressureEnvelope"))
    }
}

package com.shadowcouncildojo.livewallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Validates that the emulator device benchmark matrix covers every supported Android API level
 * continuously from minSdk (26) through maxSupportedApi (36) across phone, foldable, and tablet
 * form factors with strict non-zero regression budgets.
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
        val apiMatches = Regex(""""api"\s*:\s*(\d+)""").findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertEquals(
            "Matrix must cover every supported Android API level 26..36 without gaps",
            (26..36).toList(),
            apiMatches.sorted()
        )
        assertEquals("Matrix APIs must be unique", apiMatches.size, apiMatches.toSet().size)
    }

    @Test
    fun matrixCoversPhoneFoldableAndTabletFormFactors() {
        val text = loadMatrixText()
        val formFactors = Regex(""""formFactor"\s*:\s*"([^"]+)"""").findAll(text).map { it.groupValues[1] }.toSet()
        assertTrue("Matrix must include a compact or standard phone", formFactors.any { it.contains("phone") })
        assertTrue("Matrix must include a QHD+ flagship", formFactors.any { it.contains("qhd") })
        assertTrue("Matrix must include a foldable", formFactors.contains("foldable"))
        assertTrue("Matrix must include a tablet", formFactors.contains("tablet"))
    }

    @Test
    fun matrixEnforcesZeroGlErrorsAndZeroCrashes() {
        val text = loadMatrixText()
        assertTrue("maxGlErrors must be 0", Regex(""""maxGlErrors"\s*:\s*0\b""").containsMatchIn(text))
        assertTrue("maxCrashCount must be 0", Regex(""""maxCrashCount"\s*:\s*0\b""").containsMatchIn(text))
        assertTrue("Runner script must exist", File("../tools/emulator_benchmark_matrix.py").isFile || File("tools/emulator_benchmark_matrix.py").isFile)
    }
}

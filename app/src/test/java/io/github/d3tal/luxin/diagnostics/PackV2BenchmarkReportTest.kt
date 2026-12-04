package io.github.d3tal.luxin.diagnostics

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackV2BenchmarkReportTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun decodesAndFormatsScalarBenchmarkReport() {
        val sample = """
            {
              "opt": 1,
              "clang": 18,
              "threads": 1,
              "frameWidth": 3120,
              "frameHeight": 1440,
              "layers": 15,
              "chunks": 25,
              "bmFeatures": 51058,
              "global": {"mode":"found","inliers":92,"keypoints":640,"refFeatures":4120,"chunks":5,"refsChecked":5,"minMs":271.10,"medMs":280.40,"maxMs":295.00,"featuresMedMs":205.20,"matchMedMs":13.40,"validateMedMs":61.80},
              "local": {"mode":"found","inliers":94,"keypoints":640,"refFeatures":980,"chunks":2,"refsChecked":1,"minMs":220.00,"medMs":224.50,"maxMs":231.00,"featuresMedMs":205.10,"matchMedMs":14.20,"validateMedMs":5.20},
              "localDrift": {"mode":"found","inliers":91,"keypoints":640,"refFeatures":1120,"chunks":2,"refsChecked":1,"minMs":222.00,"medMs":226.10,"maxMs":235.00,"featuresMedMs":205.00,"matchMedMs":15.90,"validateMedMs":5.20},
              "minimapGlobal": {"mode":"found","inliers":33,"keypoints":152,"refFeatures":71576,"chunks":25,"refsChecked":15,"minMs":140.00,"medMs":145.50,"maxMs":151.00,"featuresMedMs":24.10,"matchMedMs":120.20,"validateMedMs":0.00},
              "minimapLocal": {"mode":"track","inliers":33,"keypoints":152,"refFeatures":620,"chunks":2,"refsChecked":1,"minMs":42.00,"medMs":45.10,"maxMs":48.00,"featuresMedMs":24.00,"matchMedMs":20.50,"validateMedMs":0.00}
            }
        """.trimIndent()
        val parsed = json.decodeFromString(PackV2BenchFrameResult.serializer(), sample)
        assertEquals(1, parsed.opt)
        assertEquals(18, parsed.clang)
        assertEquals(51058L, parsed.bmFeatures)
        assertEquals("found", parsed.global.mode)
        assertEquals("track", parsed.minimapLocal.mode)

        val report = formatPackV2BenchReport(loadMs = 1.25, warmupRuns = 1, measuredRuns = 3, frames = listOf(parsed))
        assertTrue(report.contains("opt=1 clang=18 threads=1"))
        assertTrue(report.contains("layers=15 chunks=25 bmFeat=51058"))
        assertTrue(report.contains("load=1.25ms"))
        assertTrue(report.contains("Frame #1 (3120x1440):"))
        assertTrue(report.contains("global: mode=found inl=92"))
        assertTrue(report.contains("localDrift: mode=found inl=91"))
        assertTrue(report.contains("mmLocal: mode=track inl=33"))
        assertFalse(report.contains("/storage/"))
    }
}

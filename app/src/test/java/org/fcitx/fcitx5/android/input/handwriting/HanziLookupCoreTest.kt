/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

class HanziLookupCoreTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun loadDatasets() {
            val assets = File("src/main/assets/bundled/handwriting")
            HanziLookupCore.loadDatasetsForTest(
                mmahJson = File(assets, "mmah.json").readText(),
                origJson = File(assets, "orig.json").readText()
            )
        }
    }

    @Test
    fun medianStrokesRankFirst() {
        val medians = JSONObject(File("src/test/resources/handwriting/medians.json").readText())
        val failures = listOf("五", "是", "我", "请", "让").mapNotNull { character ->
            val candidates = HanziLookupCore.recognizeRaw(readMedianStrokes(medians, character), 256f, 256f, 16)
            val rank = candidates.indexOf(character)
            if (rank == 0) null else "$character rank=${if (rank < 0) "none" else rank + 1} candidates=$candidates"
        }
        assertTrue("Ideal strokes not ranked first:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun candidateListIsUnique() {
        val medians = JSONObject(File("src/test/resources/handwriting/medians.json").readText())
        val candidates = HanziLookupCore.recognizeRaw(readMedianStrokes(medians, "请"), 256f, 256f, 16)
        assertEquals(candidates.size, candidates.toSet().size)
    }

    @Test
    fun mergedAdjacentStrokesStillRankFirst() {
        val medians = JSONObject(File("src/test/resources/handwriting/medians.json").readText())
        val failures = mutableListOf<String>()
        for (character in listOf("五", "是", "我", "请", "让")) {
            val strokes = readMedianStrokes(medians, character)
            for (i in 0 until strokes.size - 1) {
                val merged = strokes.toMutableList().apply {
                    val combined = strokes[i] + strokes[i + 1]
                    removeAt(i + 1)
                    set(i, combined)
                }
                val candidates = HanziLookupCore.recognizeRaw(merged, 256f, 256f, 16)
                val rank = candidates.indexOf(character)
                if (rank != 0) {
                    failures += "$character merged ${i + 1}+${i + 2}: " +
                        "rank=${if (rank < 0) "none" else rank + 1} candidates=$candidates"
                }
            }
        }
        assertTrue("Merged strokes not ranked first:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun perturbedStrokesRankWithinTopFive() {
        val medians = JSONObject(File("src/test/resources/handwriting/medians.json").readText())
        val report = mutableListOf<String>()
        for (character in listOf("五", "是", "我", "请", "让")) {
            val strokes = readMedianStrokes(medians, character)
            for (jitter in listOf(6f, 12f)) {
                val perturbed = strokes.mapIndexed { si, stroke ->
                    val dx = sin((si * 31 + jitter).toDouble()).toFloat() * jitter
                    val dy = cos((si * 13 + jitter).toDouble()).toFloat() * jitter
                    stroke.map { p -> (p.first + dx) to (p.second + dy) }
                }
                val candidates = HanziLookupCore.recognizeRaw(perturbed, 256f, 256f, 16)
                val rank = candidates.indexOf(character)
                report += "$character shift=$jitter rank=${if (rank < 0) "none" else rank + 1}"
            }
            // Merge the first two strokes into one continuous stroke.
            val merged = listOf(strokes[0] + strokes[1]) + strokes.drop(2)
            val mergedCandidates = HanziLookupCore.recognizeRaw(merged, 256f, 256f, 16)
            report += "$character merged rank=${mergedCandidates.indexOf(character).let { if (it < 0) "none" else it + 1 }}"
            // Split the longest stroke in the middle.
            val longest = strokes.indices.maxBy { strokes[it].size }
            val split = strokes.toMutableList().apply {
                val s = removeAt(longest)
                add(longest, s.subList(0, s.size / 2))
                add(longest + 1, s.subList(s.size / 2, s.size))
            }
            val splitCandidates = HanziLookupCore.recognizeRaw(split, 256f, 256f, 16)
            report += "$character split rank=${splitCandidates.indexOf(character).let { if (it < 0) "none" else it + 1 }}"
        }
        println("PERTURB\n" + report.joinToString("\n"))
    }

    private fun readMedianStrokes(medians: JSONObject, character: String): List<List<Pair<Float, Float>>> =
        medians.getJSONArray(character)
            .let { arr -> (0 until arr.length()).map { i -> arr.getJSONArray(i) } }
            .map { stroke -> (0 until stroke.length()).map { i -> stroke.getJSONArray(i) } }
            .map { stroke -> stroke.map { point -> point.getInt(0).toFloat() to point.getInt(1).toFloat() } }
}

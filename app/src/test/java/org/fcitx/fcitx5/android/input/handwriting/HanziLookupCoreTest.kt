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

    private fun readMedianStrokes(medians: JSONObject, character: String): List<List<Pair<Float, Float>>> =
        medians.getJSONArray(character)
            .let { arr -> (0 until arr.length()).map { i -> arr.getJSONArray(i) } }
            .map { stroke -> (0 until stroke.length()).map { i -> stroke.getJSONArray(i) } }
            .map { stroke -> stroke.map { point -> point.getInt(0).toFloat() to point.getInt(1).toFloat() } }
}

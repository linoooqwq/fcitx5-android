package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.input.handwriting.HanziLookupCore
import org.junit.Before
import org.junit.Assert
import org.junit.Test
import java.io.File

class HanziHandwritingTest {

    @Before
    fun loadDatasets() {
        HanziLookupCore.loadDatasetsForTest(
            loadDataset("bundled/handwriting/mmah.json"),
            loadDataset("bundled/handwriting/orig.json")
        )
    }

    private fun loadDataset(relativePath: String): String {
        val file = File("src/main/assets").resolve(relativePath)
        Assert.assertTrue("Missing handwriting dataset: ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun recognize(vararg strokes: List<Pair<Float, Float>>): List<String> =
        HanziLookupCore.recognizeRaw(strokes.toList(), 200f, 200f, 8)

    /** Straight segment from (x1, y1) to (x2, y2), inclusive, as one stroke. */
    private fun line(x1: Float, y1: Float, x2: Float, y2: Float, n: Int = 21): List<Pair<Float, Float>> =
        (0 until n).map { i ->
            val t = i.toFloat() / (n - 1)
            (x1 + (x2 - x1) * t) to (y1 + (y2 - y1) * t)
        }

    /** Two segments joined into one stroke (e.g. 横折), sharing the corner point. */
    private fun turn(
        x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float
    ): List<Pair<Float, Float>> = line(x1, y1, x2, y2) + line(x2, y2, x3, y3).drop(1)

    @Test
    fun recognizesOne() {
        val result = recognize(
            (0..20).map { (40f + it * 6f) to 100f }
        )
        Assert.assertEquals("Candidates: $result", "一", result.firstOrNull())
    }

    @Test
    fun recognizesTen() {
        val result = recognize(
            (0..20).map { (50f + it * 5f) to 90f },
            (0..20).map { 100f to (45f + it * 6f) }
        )
        Assert.assertEquals("Candidates: $result", "十", result.firstOrNull())
    }

    @Test
    fun recognizesKou() {
        // 口: 竖, 横折, 横 (dataset: 3 strokes, 4 sub-strokes)
        val result = recognize(
            line(55f, 70f, 55f, 150f),
            turn(55f, 70f, 145f, 70f, 145f, 150f),
            line(55f, 150f, 145f, 150f)
        )
        Assert.assertEquals("Candidates: $result", "口", result.firstOrNull())
    }

    @Test
    fun recognizesDa() {
        // 大: 横, 撇, 捺 (捺 with flattening tail; dataset: 3 strokes, 4 sub-strokes in MMAH)
        val result = recognize(
            line(40f, 60f, 160f, 60f),
            line(105f, 60f, 55f, 155f),
            turn(95f, 70f, 130f, 130f, 155f, 148f)
        )
        Assert.assertEquals("Candidates: $result", "大", result.firstOrNull())
    }

    @Test
    fun recognizesZhong() {
        // 中: 左竖, 横折, 横, 贯穿竖最后 (standard stroke order; dataset: 4 strokes, 5-6 sub-strokes)
        val result = recognize(
            line(55f, 70f, 55f, 120f),
            turn(55f, 70f, 145f, 70f, 145f, 120f),
            line(55f, 120f, 145f, 120f),
            line(100f, 55f, 100f, 155f)
        )
        Assert.assertEquals("Candidates: $result", "中", result.firstOrNull())
    }
}

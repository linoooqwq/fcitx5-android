/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Offline Chinese handwriting recognition engine ported to Kotlin from HanziLookupJS
 * (https://github.com/gugray/HanziLookupJS, GNU GPL v3) and Jordan Kiang's HanziLookup,
 * combining Make Me a Hanzi (Arphic Public License, 9,507 chars with spatial centers)
 * and original HanziLookup data (GNU GPL v3, 15,652 multi-order entries / 10,657 chars).
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.graphics.PointF
import android.view.MotionEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import timber.log.Timber
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal object HanziLookupCore {

    private const val ASSET_MMAH = "bundled/handwriting/mmah.json"
    private const val ASSET_ORIG = "bundled/handwriting/orig.json"

    private const val MIN_SEGMENT_LENGTH = 12.5
    private const val MAX_LOCAL_LENGTH_RATIO = 1.1
    private const val MAX_RUNNING_LENGTH_RATIO = 1.09

    private const val MAX_CHARACTER_STROKE_COUNT = 48
    private const val MAX_CHARACTER_SUB_STROKE_COUNT = 64
    private const val DEFAULT_LOOSENESS = 0.15
    private const val AVG_SUBSTROKE_LENGTH = 0.33
    private const val SKIP_PENALTY_MULTIPLIER = 1.75
    private const val CORRECT_NUM_STROKES_BONUS = 0.1
    private const val CORRECT_NUM_STROKES_CAP = 10

    private class Dataset(
        val chars: Array<String>,
        val strokeCounts: IntArray,
        val subStrokeCounts: IntArray,
        val offsets: IntArray,
        val subStrokeBytes: ByteArray
    ) {
        val size: Int get() = chars.size
    }

    private data class SubStroke(
        val direction: Int,
        val length: Int,
        val centerX: Int,
        val centerY: Int
    )

    private data class AnalyzedInput(
        val strokeCount: Int,
        val subStrokes: List<SubStroke>
    )

    private data class ScoredMatch(
        val character: String,
        val score: Double
    )

    /**
     * Per-recognition scratch buffers. Allocated once per [recognizeRaw]/[recognize] call and
     * reused sequentially across both dataset matches, never shared between concurrent calls.
     */
    private class MatchScratch {
        val matrix = DoubleArray((MAX_CHARACTER_SUB_STROKE_COUNT + 1) * (MAX_CHARACTER_SUB_STROKE_COUNT + 1))
        val bestByChar = HashMap<String, Double>(64)
    }

    /** Scaled stroke points stored as interleaved `x, y` doubles to avoid boxing. */
    private class ScaledStroke(val coords: DoubleArray, val count: Int)

    private class CubicCurve2D(
        private val x1: Double,
        private val y1: Double,
        private val ctrlX1: Double,
        private val ctrlY1: Double,
        private val ctrlX2: Double,
        private val ctrlY2: Double,
        private val x2: Double,
        private val y2: Double
    ) {
        private fun cx() = 3.0 * (ctrlX1 - x1)
        private fun cy() = 3.0 * (ctrlY1 - y1)
        private fun bx() = 3.0 * (ctrlX2 - ctrlX1) - cx()
        private fun by() = 3.0 * (ctrlY2 - ctrlY1) - cy()
        private fun ax() = x2 - x1 - bx() - cx()
        private fun ay() = y2 - y1 - by() - cy()

        fun getYOnCurve(t: Double): Double {
            val t2 = t * t
            val t3 = t2 * t
            return ay() * t3 + by() * t2 + cy() * t + y1
        }

        fun getFirstSolutionForX(x: Double): Double {
            val a = ax()
            val b = bx()
            val c = cx()
            val d = x1 - x
            if (abs(a) < 1e-12) {
                // Degenerate linear/quadratic fallback
                val denom = (x2 - x1).takeIf { abs(it) > 1e-12 } ?: 1.0
                return ((x - x1) / denom).coerceIn(0.0, 1.0)
            }
            val f = ((3.0 * c / a) - (b * b / (a * a))) / 3.0
            val g = ((2.0 * b * b * b / (a * a * a)) - (9.0 * b * c / (a * a)) + (27.0 * d / a)) / 27.0
            val h = (g * g / 4.0) + (f * f * f / 27.0)

            val roots = DoubleArray(3)
            val rootCount: Int
            if (h > 0.0) {
                val u = -g
                val sqrtH = sqrt(h)
                val r = (u / 2.0) + sqrtH
                val t8 = (u / 2.0) - sqrtH
                val s = cbrt(r)
                val v = cbrt(-t8)
                roots[0] = (s - v) - (b / (3.0 * a))
                rootCount = 1
            } else if (f == 0.0 && g == 0.0 && h == 0.0) {
                roots[0] = -cbrt(d / a)
                rootCount = 1
            } else {
                val i = sqrt(max(0.0, (g * g / 4.0) - h))
                val j = cbrt(i)
                val cosArg = if (i > 0.0) (-g / (2.0 * i)).coerceIn(-1.0, 1.0) else 0.0
                val k = acos(cosArg)
                val l = -j
                val m = cos(k / 3.0)
                val n = sqrt(3.0) * sin(k / 3.0)
                val p = -(b / (3.0 * a))
                roots[0] = 2.0 * j * m + p
                roots[1] = l * (m + n) + p
                roots[2] = l * (m - n) + p
                rootCount = 3
            }

            for (idx in 0 until rootCount) {
                val r = roots[idx]
                if (r >= -1e-7 && r <= 1.0 + 1e-7) {
                    return r.coerceIn(0.0, 1.0)
                }
            }
            return ((x - x1) / (x2 - x1)).coerceIn(0.0, 1.0)
        }
    }

    private val directionScoreTable: DoubleArray by lazy {
        val curve = CubicCurve2D(0.0, 1.0, 0.5, 1.0, 0.25, -2.0, 1.0, 1.0)
        sampleCurve(curve, 256)
    }

    private val lengthScoreTable: DoubleArray by lazy {
        val curve = CubicCurve2D(0.0, 0.0, 0.25, 1.0, 0.75, 1.0, 1.0, 1.0)
        sampleCurve(curve, 129)
    }

    private val posScoreTable: DoubleArray by lazy {
        DoubleArray(451) { i -> 1.0 - sqrt(i.toDouble()) / 22.0 }
    }

    private fun sampleCurve(curve: CubicCurve2D, samples: Int): DoubleArray {
        val out = DoubleArray(samples)
        val inc = 1.0 / samples
        var x = 0.0
        for (i in 0 until samples) {
            val t = curve.getFirstSolutionForX(min(x, 1.0))
            out[i] = curve.getYOnCurve(t)
            x += inc
        }
        return out
    }

    private val loadLock = Any()

    @Volatile
    private var mmahDataset: Dataset? = null

    @Volatile
    private var origDataset: Dataset? = null

    @Volatile
    private var initialized: Boolean = false

    val isReady: Boolean
        get() = initialized && (mmahDataset != null || origDataset != null)

    fun ensureLoaded(context: Context): Boolean {
        if (isReady) return true
        synchronized(loadLock) {
            if (isReady) return true
            val appCtx = context.applicationContext
            mmahDataset = runCatching { loadAssetDataset(appCtx, ASSET_MMAH) }
                .onFailure { Timber.w(it, "Failed to load MMAH handwriting dataset") }
                .getOrNull()
            origDataset = runCatching { loadAssetDataset(appCtx, ASSET_ORIG) }
                .onFailure { Timber.w(it, "Failed to load ORIG handwriting dataset") }
                .getOrNull()
            initialized = true
            Timber.i(
                "Handwriting engine loaded: mmah=%d, orig=%d",
                mmahDataset?.size ?: 0,
                origDataset?.size ?: 0
            )
            return isReady
        }
    }

    private fun loadAssetDataset(context: Context, assetPath: String): Dataset {
        val rawText = context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return parseDatasetJson(rawText)
    }

    internal fun loadDatasetsForTest(mmahJson: String?, origJson: String?) {
        synchronized(loadLock) {
            mmahDataset = mmahJson?.let { parseDatasetJson(it) }
            origDataset = origJson?.let { parseDatasetJson(it) }
            initialized = true
        }
    }

    private fun parseDatasetJson(rawText: String): Dataset {
        val root = JSONObject(rawText)
        val subStrokeBytes = decodeBase64Compact(root.getString("substrokes"))
        val charsJson = root.getJSONArray("chars")
        val n = charsJson.length()
        val chars = Array(n) { "" }
        val strokeCounts = IntArray(n)
        val subStrokeCounts = IntArray(n)
        val offsets = IntArray(n)
        for (i in 0 until n) {
            val entry = charsJson.getJSONArray(i)
            chars[i] = entry.getString(0)
            strokeCounts[i] = entry.getInt(1)
            subStrokeCounts[i] = entry.getInt(2)
            offsets[i] = entry.getInt(3)
        }
        return Dataset(chars, strokeCounts, subStrokeCounts, offsets, subStrokeBytes)
    }

    private val base64Lookup: IntArray by lazy {
        IntArray(128) { -1 }.apply {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            for (i in alphabet.indices) {
                this[alphabet[i].code] = i
            }
        }
    }

    private fun decodeBase64Compact(base64: String): ByteArray {
        val table = base64Lookup
        val clean = StringBuilder(base64.length)
        for (ch in base64) {
            val code = ch.code
            if (code == '='.code || (code in 0..127 && table[code] >= 0)) {
                clean.append(ch)
            }
        }
        val len = clean.length
        if (len < 4) return ByteArray(0)
        var outLen = (len / 4) * 3
        if (clean[len - 1] == '=') outLen--
        if (clean[len - 2] == '=') outLen--
        val out = ByteArray(outLen)
        var i = 0
        var p = 0
        while (i + 3 < len) {
            val e1 = table[clean[i].code].coerceAtLeast(0)
            val e2 = table[clean[i + 1].code].coerceAtLeast(0)
            val e3 = if (clean[i + 2] == '=') 0 else table[clean[i + 2].code].coerceAtLeast(0)
            val e4 = if (clean[i + 3] == '=') 0 else table[clean[i + 3].code].coerceAtLeast(0)
            if (p < outLen) out[p++] = ((e1 shl 2) or (e2 ushr 4)).toByte()
            if (p < outLen) out[p++] = (((e2 and 0x0F) shl 4) or (e3 ushr 2)).toByte()
            if (p < outLen) out[p++] = (((e3 and 0x03) shl 6) or e4).toByte()
            i += 4
        }
        return out
    }

    /**
     * Recognizes a single handwritten Chinese character from raw screen strokes.
     * Safe to invoke from a background worker thread.
     */
    fun recognize(
        rawStrokes: List<List<PointF>>,
        canvasWidth: Float,
        canvasHeight: Float,
        limit: Int = 16
    ): List<String> {
        if (rawStrokes.isEmpty() || limit <= 0) return emptyList()
        if (mmahDataset == null && origDataset == null) return emptyList()
        val analyzed = analyzeStrokes(
            rawStrokes, canvasWidth, canvasHeight,
            xOf = { it.x.toDouble() },
            yOf = { it.y.toDouble() }
        )
        return recognizeAnalyzed(analyzed, limit)
    }

    internal fun recognizeRaw(
        rawStrokes: List<List<Pair<Float, Float>>>,
        canvasWidth: Float,
        canvasHeight: Float,
        limit: Int = 16
    ): List<String> {
        if (rawStrokes.isEmpty() || limit <= 0) return emptyList()
        if (mmahDataset == null && origDataset == null) return emptyList()
        val analyzed = analyzeStrokes(
            rawStrokes, canvasWidth, canvasHeight,
            xOf = { it.first.toDouble() },
            yOf = { it.second.toDouble() }
        )
        return recognizeAnalyzed(analyzed, limit)
    }

    private fun recognizeAnalyzed(analyzed: AnalyzedInput, limit: Int): List<String> {
        if (analyzed.strokeCount == 0 || analyzed.subStrokes.isEmpty()) return emptyList()
        val mmah = mmahDataset
        val orig = origDataset
        if (mmah == null && orig == null) return emptyList()

        val perRepoLimit = max(limit * 2, 24)
        // Scratch buffers live for this recognition call only and are reused sequentially by the
        // two dataset matches; concurrent recognitions each get their own instance.
        val scratch = MatchScratch()
        val mmahMatches = mmah?.let { matchDataset(it, analyzed, perRepoLimit, DEFAULT_LOOSENESS, scratch) }.orEmpty()
        val origMatches = orig?.let { matchDataset(it, analyzed, perRepoLimit, DEFAULT_LOOSENESS, scratch) }.orEmpty()

        // Fuse both datasets: MMAH rewards spatial precision; dual-dataset consensus boosts confidence.
        val merged = LinkedHashMap<String, Double>()
        val mmahSet = HashSet<String>(mmahMatches.size)
        for (m in mmahMatches) {
            mmahSet.add(m.character)
            val weighted = if (m.score >= 0.0) m.score * 1.08 else m.score / 1.08
            val prev = merged[m.character]
            if (prev == null || weighted > prev) {
                merged[m.character] = weighted
            }
        }
        for (m in origMatches) {
            val prev = merged[m.character]
            val candidateScore = if (m.character in mmahSet) {
                val base = max(prev ?: m.score, m.score)
                base + 0.18
            } else {
                m.score
            }
            if (prev == null || candidateScore > prev) {
                merged[m.character] = candidateScore
            }
        }

        return merged.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    private inline fun <T> analyzeStrokes(
        rawStrokes: List<List<T>>,
        canvasWidth: Float,
        canvasHeight: Float,
        xOf: (T) -> Double,
        yOf: (T) -> Double
    ): AnalyzedInput {
        // Normalize screen coordinates into the 256x256 reference space expected by HanziLookup constants.
        val refSide = max(canvasWidth, canvasHeight).takeIf { it > 1f } ?: 256f
        val scale = 256.0 / refSide.toDouble()

        val scaledStrokes = ArrayList<ScaledStroke>(rawStrokes.size)
        var left = Double.MAX_VALUE
        var right = -Double.MAX_VALUE
        var top = Double.MAX_VALUE
        var bottom = -Double.MAX_VALUE

        for (stroke in rawStrokes) {
            if (stroke.isEmpty()) continue
            val capacity = max(2, stroke.size + 1)
            val coords = DoubleArray(capacity * 2)
            var count = 0
            for (raw in stroke) {
                val x = xOf(raw) * scale
                val y = yOf(raw) * scale
                if (count == 0) {
                    coords[0] = x
                    coords[1] = y
                    count = 1
                } else {
                    val lastX = coords[(count - 1) * 2]
                    val lastY = coords[(count - 1) * 2 + 1]
                    val dx = lastX - x
                    val dy = lastY - y
                    if (sqrt(dx * dx + dy * dy) >= 0.5) {
                        coords[count * 2] = x
                        coords[count * 2 + 1] = y
                        count++
                    }
                }
            }
            if (count == 1) {
                // Single-tap dot stroke (e.g. "丶"): synthesize a short downward-right vector.
                coords[2] = coords[0] + 4.0
                coords[3] = coords[1] + 4.0
                count = 2
            }
            for (i in 0 until count) {
                val x = coords[i * 2]
                val y = coords[i * 2 + 1]
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
            scaledStrokes.add(ScaledStroke(coords, count))
        }

        if (scaledStrokes.isEmpty()) return AnalyzedInput(0, emptyList())

        val width = max(0.0, right - left)
        val height = max(0.0, bottom - top)
        val maxDim = max(width, height)
        val normalizer = sqrt(maxDim * maxDim * 2.0)

        val allSubStrokes = ArrayList<SubStroke>(scaledStrokes.size * 2)
        for (scaled in scaledStrokes) {
            val coords = scaled.coords
            val pivots = getPivotIndexes(scaled)
            var prevIdx = 0
            for (ix in pivots) {
                if (ix == prevIdx) continue
                val ax = coords[prevIdx * 2]
                val ay = coords[prevIdx * 2 + 1]
                val bx = coords[ix * 2]
                val by = coords[ix * 2 + 1]
                var dirInt = ((directionRad(ax, ay, bx, by) * 256.0) / (2.0 * PI)).roundToInt() and 0xFF
                if (dirInt < 0) dirInt += 256
                val segLen = dist(ax, ay, bx, by)
                val normLen = if (normalizer > 1e-6) min(segLen / normalizer, 1.0) else 0.1
                val lenInt = (normLen * 255.0).roundToInt().coerceIn(1, 255)

                val cx: Int
                val cy: Int
                if (maxDim > 1e-6) {
                    val mx = (ax + bx) * 0.5
                    val my = (ay + by) * 0.5
                    val nx: Double
                    val ny: Double
                    if (width > height) {
                        nx = (mx - left) / width
                        ny = (my - top + (width - height) * 0.5) / width
                    } else {
                        nx = (mx - left + (height - width) * 0.5) / height
                        ny = (my - top) / height
                    }
                    cx = (nx * 15.0).roundToInt().coerceIn(0, 15)
                    cy = (ny * 15.0).roundToInt().coerceIn(0, 15)
                } else {
                    cx = 7
                    cy = 7
                }

                allSubStrokes.add(SubStroke(dirInt, lenInt, cx, cy))
                prevIdx = ix
                if (allSubStrokes.size >= MAX_CHARACTER_SUB_STROKE_COUNT) break
            }
            if (allSubStrokes.size >= MAX_CHARACTER_SUB_STROKE_COUNT) break
        }
        return AnalyzedInput(scaledStrokes.size, allSubStrokes)
    }

    private fun dist(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = ax - bx
        val dy = ay - by
        return sqrt(dx * dx + dy * dy)
    }

    private fun directionRad(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = ax - bx
        val dy = ay - by
        return PI - atan2(dy, dx)
    }

    private fun getPivotIndexes(points: ScaledStroke): IntArray {
        val coords = points.coords
        val n = points.count
        if (n <= 2) return intArrayOf(0, n - 1)
        val markers = BooleanArray(n)
        markers[0] = true
        var prevPtIx = 0
        var firstPtIx = 0
        var pivotPtIx = 1
        var localLength = dist(coords[0], coords[1], coords[2], coords[3])
        var runningLength = localLength

        for (i in 2 until n) {
            val nextX = coords[i * 2]
            val nextY = coords[i * 2 + 1]
            val pivotX = coords[pivotPtIx * 2]
            val pivotY = coords[pivotPtIx * 2 + 1]
            val pivotLength = dist(pivotX, pivotY, nextX, nextY)
            localLength += pivotLength
            runningLength += pivotLength
            val distFromPrev = dist(coords[prevPtIx * 2], coords[prevPtIx * 2 + 1], nextX, nextY)
            val distFromFirst = dist(coords[firstPtIx * 2], coords[firstPtIx * 2 + 1], nextX, nextY)
            if (localLength > MAX_LOCAL_LENGTH_RATIO * distFromPrev ||
                runningLength > MAX_RUNNING_LENGTH_RATIO * distFromFirst
            ) {
                if (markers[prevPtIx] &&
                    dist(coords[prevPtIx * 2], coords[prevPtIx * 2 + 1], pivotX, pivotY) < MIN_SEGMENT_LENGTH
                ) {
                    markers[prevPtIx] = false
                }
                markers[pivotPtIx] = true
                runningLength = pivotLength
                firstPtIx = pivotPtIx
            }
            localLength = pivotLength
            prevPtIx = pivotPtIx
            pivotPtIx = i
        }
        markers[pivotPtIx] = true
        if (markers[prevPtIx] &&
            dist(
                coords[prevPtIx * 2], coords[prevPtIx * 2 + 1],
                coords[pivotPtIx * 2], coords[pivotPtIx * 2 + 1]
            ) < MIN_SEGMENT_LENGTH && prevPtIx != 0
        ) {
            markers[prevPtIx] = false
        }
        var count = 0
        for (m in markers) if (m) count++
        val res = IntArray(count)
        var pos = 0
        for (i in 0 until n) {
            if (markers[i]) res[pos++] = i
        }
        return res
    }

    private fun getStrokesRange(strokeCount: Int, looseness: Double): Int {
        if (looseness <= 0.0) return 0
        if (looseness >= 1.0) return MAX_CHARACTER_STROKE_COUNT
        val curve = CubicCurve2D(
            0.0, 0.0,
            0.35, strokeCount * 0.4,
            0.6, strokeCount.toDouble(),
            1.0, MAX_CHARACTER_STROKE_COUNT.toDouble()
        )
        return curve.getYOnCurve(curve.getFirstSolutionForX(looseness)).roundToInt()
    }

    private fun getSubStrokesRange(subStrokeCount: Int, looseness: Double): Int {
        if (looseness >= 1.0) return MAX_CHARACTER_SUB_STROKE_COUNT
        val y0 = subStrokeCount * 0.25
        val ctrl1Y = 1.5 * y0
        val curve = CubicCurve2D(
            0.0, y0,
            0.4, ctrl1Y,
            0.75, 1.5 * ctrl1Y,
            1.0, MAX_CHARACTER_SUB_STROKE_COUNT.toDouble()
        )
        return curve.getYOnCurve(curve.getFirstSolutionForX(looseness)).roundToInt()
    }

    private fun matchDataset(
        dataset: Dataset,
        input: AnalyzedInput,
        limit: Int,
        looseness: Double,
        scratch: MatchScratch
    ): List<ScoredMatch> {
        val strokeCount = input.strokeCount
        val subStrokes = input.subStrokes
        val subCount = subStrokes.size
        val strokeRange = getStrokesRange(strokeCount, looseness)
        val minStrokes = max(strokeCount - strokeRange, 1)
        val maxStrokes = min(strokeCount + strokeRange, MAX_CHARACTER_STROKE_COUNT)

        val subRange = getSubStrokesRange(subCount, looseness)
        val minSubs = max(subCount - subRange, 1)
        val maxSubs = min(subCount + subRange, MAX_CHARACTER_SUB_STROKE_COUNT)

        val dim = MAX_CHARACTER_SUB_STROKE_COUNT + 1
        val matrix = scratch.matrix
        // Reset the reused buffer so nothing from a previous dataset match can be observed,
        // then re-seed the DP borders exactly as before.
        matrix.fill(0.0)
        for (i in 0 until dim) {
            val pen = -AVG_SUBSTROKE_LENGTH * SKIP_PENALTY_MULTIPLIER * i
            matrix[i * dim] = pen
            matrix[i] = pen
        }

        val dirTable = directionScoreTable
        val lenTable = lengthScoreTable
        val posTable = posScoreTable
        val sbin = dataset.subStrokeBytes
        val bestByChar = scratch.bestByChar
        bestByChar.clear()

        // Keep running top-K threshold to prune HashMap churn
        val topList = ArrayList<ScoredMatch>(limit + 1)

        for (cix in 0 until dataset.size) {
            val cmpStrokes = dataset.strokeCounts[cix]
            if (cmpStrokes < minStrokes || cmpStrokes > maxStrokes) continue
            val cmpSubs = dataset.subStrokeCounts[cix]
            if (cmpSubs < minSubs || cmpSubs > maxSubs || cmpSubs > MAX_CHARACTER_SUB_STROKE_COUNT) continue

            val baseOffset = dataset.offsets[cix]
            if (baseOffset + cmpSubs * 3 > sbin.size) continue

            for (x in 0 until subCount) {
                val inp = subStrokes[x]
                val inDir = inp.direction
                val inLen = inp.length
                val inCx = inp.centerX
                val inCy = inp.centerY
                val rowPrev = x * dim
                val rowCur = (x + 1) * dim

                for (y in 0 until cmpSubs) {
                    var newScore = Double.NEGATIVE_INFINITY
                    if (abs(x - y) <= subRange) {
                        val bOff = baseOffset + y * 3
                        val cmpDir = sbin[bOff].toInt() and 0xFF
                        val cmpLen = sbin[bOff + 1].toInt() and 0xFF
                        val bCenter = sbin[bOff + 2].toInt() and 0xFF

                        val skip1 = matrix[rowPrev + y + 1] - (inLen / 256.0 * SKIP_PENALTY_MULTIPLIER)
                        val skip2 = matrix[rowCur + y] - (cmpLen / 256.0 * SKIP_PENALTY_MULTIPLIER)
                        val skipScore = max(skip1, skip2)

                        var dirScore = dirTable[abs(inDir - cmpDir).coerceIn(0, 255)]
                        if (inLen < 64) {
                            val bonusMax = min(1.0, 1.0 - dirScore)
                            dirScore += bonusMax * (1.0 - inLen / 64.0)
                        }
                        val lenRatio = when {
                            inLen <= 0 && cmpLen <= 0 -> 128
                            inLen > cmpLen -> ((cmpLen * 128.0) / inLen).roundToInt().coerceIn(0, 128)
                            else -> ((inLen * 128.0) / max(1, cmpLen)).roundToInt().coerceIn(0, 128)
                        }
                        var subScore = lenTable[lenRatio] * dirScore
                        if (bCenter > 0) {
                            val dx = inCx - ((bCenter and 0xF0) ushr 4)
                            val dy = inCy - (bCenter and 0x0F)
                            val closeness = posTable[(dx * dx + dy * dy).coerceIn(0, 450)]
                            subScore = if (subScore > 0.0) subScore * closeness else subScore / closeness
                        }
                        newScore = max(matrix[rowPrev + y] + subScore, skipScore)
                    }
                    matrix[rowCur + y + 1] = newScore
                }
            }

            var score = matrix[subCount * dim + cmpSubs]
            if (strokeCount == cmpStrokes && strokeCount < CORRECT_NUM_STROKES_CAP) {
                val bonus = CORRECT_NUM_STROKES_BONUS *
                    max(CORRECT_NUM_STROKES_CAP - strokeCount, 0) / CORRECT_NUM_STROKES_CAP
                score += bonus * score
            }

            val ch = dataset.chars[cix]
            val prev = bestByChar[ch]
            if (prev == null || score > prev) {
                bestByChar[ch] = score
            }
        }

        for ((ch, sc) in bestByChar) {
            if (topList.size < limit) {
                topList.add(ScoredMatch(ch, sc))
                if (topList.size == limit) topList.sortByDescending { it.score }
            } else if (sc > topList.last().score) {
                topList[topList.lastIndex] = ScoredMatch(ch, sc)
                topList.sortByDescending { it.score }
            }
        }
        topList.sortByDescending { it.score }
        return topList
    }
}

/**
 * Recognition manner. The first release supports single-character recognition only.
 */
enum class RecgManner {
    /** Single Chinese character recognition. */
    CHAR
}

/**
 * Facade contract consumed by the (separately built) HandwritingController.
 * Implementations must stay UI-free and never touch Android UI or IME plumbing classes.
 */
interface HandwritingEngine {
    fun setWritingArea(x: Int, y: Int, width: Int, height: Int)
    fun setManner(manner: RecgManner)
    fun setTimeout(ms: Long)
    fun inputPoint(x: Float, y: Float, action: Int)
    fun reset(keepHistory: Boolean = false)
}

/**
 * Offline single-character handwriting engine facade around [HanziLookupCore].
 *
 * - Datasets are lazy-loaded from bundled assets on first activation on Dispatchers.Default.
 * - Every ACTION_UP triggers one lightweight recognition and (re)starts the final-recognition
 *   timer ([setTimeout], default 400 ms). When the timer fires without any new stroke starting,
 *   the result is locked as FINAL and delivered through [onCandidates].
 * - [recognizeGen] is bumped on every ACTION_DOWN (and on [reset]); recognition jobs capture
 *   the generation at launch and silently drop their result if it changed.
 * - Results are delivered only through [onCandidates], dispatched to the Android main thread
 *   (Dispatchers.Main.immediate). Consumers may update UI directly from the callback.
 * - Call [release] when the engine is no longer needed to cancel pending work and (when the
 *   engine owns its default scope) the scope itself.
 */
class HanziHandwritingEngine private constructor(
    context: Context,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean
) : HandwritingEngine {

    /** Engine-owned default scope; a scope passed by the caller is never cancelled by [release]. */
    constructor(context: Context) : this(
        context,
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        true
    )

    constructor(context: Context, scope: CoroutineScope) : this(context, scope, false)

    /** Application context only; used for asset access. */
    private val appContext: Context = context.applicationContext

    private val stateLock = Any()

    private val strokes = ArrayList<MutableList<PointF>>()
    private var activeStroke: MutableList<PointF>? = null
    private var pointCount = 0

    private var areaX = 0
    private var areaY = 0
    private var areaWidth = 0
    private var areaHeight = 0

    private var manner: RecgManner = RecgManner.CHAR
    private var timeoutMs: Long = DEFAULT_TIMEOUT_MS

    private var finalTimerJob: Job? = null
    private var lightweightJob: Job? = null

    private var loadStarted = false
    private var loadJob: Job? = null

    @Volatile
    private var released = false

    private var lastCandidates: List<String> = emptyList()
    private var lastFinalGen: Long = -1L

    private val recognizeGen = AtomicLong(0)

    /**
     * Result callback. Always invoked on the Android main thread (dispatched through
     * Dispatchers.Main.immediate), never on a background thread; safe to touch UI directly.
     * [isFinal] is true when the result was locked after the final-recognition delay elapsed
     * without any new stroke starting.
     */
    @Volatile
    var onCandidates: ((candidates: List<String>, isFinal: Boolean) -> Unit)? = null

    /** True once both datasets have been loaded (or at least one is available). */
    val isReady: Boolean
        get() = HanziLookupCore.isReady

    /** Last delivered candidates; cleared by [reset] when keepHistory is false. */
    internal val cachedCandidates: List<String>
        get() = synchronized(stateLock) { lastCandidates }

    override fun setWritingArea(x: Int, y: Int, width: Int, height: Int) {
        synchronized(stateLock) {
            areaX = x
            areaY = y
            areaWidth = width.coerceAtLeast(0)
            areaHeight = height.coerceAtLeast(0)
        }
    }

    override fun setManner(manner: RecgManner) {
        if (manner != RecgManner.CHAR) {
            throw IllegalArgumentException("Unsupported recognition manner: $manner")
        }
        synchronized(stateLock) {
            this.manner = manner
        }
    }

    override fun setTimeout(ms: Long) {
        synchronized(stateLock) {
            timeoutMs = ms.coerceAtLeast(0L)
        }
    }

    override fun inputPoint(x: Float, y: Float, action: Int) {
        if (released) return
        ensureLoadStarted()

        var finishedSnapshot: List<List<PointF>>? = null
        var canvasWidth = 0
        var canvasHeight = 0
        var timeout = 0L
        var gen = 0L

        synchronized(stateLock) {
            val px = x - areaX
            val py = y - areaY
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    // A new DOWN while a stroke is still open: commit the open stroke as-is.
                    activeStroke?.let { unfinished ->
                        if (strokes.size < MAX_CHARACTER_STROKE_COUNT) {
                            strokes.add(unfinished)
                        }
                        activeStroke = null
                    }
                    if (pointCount < ARRIVE_MAX_POINTS && strokes.size < MAX_CHARACTER_STROKE_COUNT) {
                        val stroke = ArrayList<PointF>()
                        stroke.add(PointF(px, py))
                        activeStroke = stroke
                        pointCount++
                        gen = recognizeGen.incrementAndGet()
                        finalTimerJob?.cancel()
                        finalTimerJob = null
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val stroke = activeStroke
                    if (stroke != null && pointCount < ARRIVE_MAX_POINTS) {
                        stroke.add(PointF(px, py))
                        pointCount++
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val stroke = activeStroke
                    if (stroke != null) {
                        if (pointCount < ARRIVE_MAX_POINTS) {
                            stroke.add(PointF(px, py))
                            pointCount++
                        }
                        strokes.add(stroke)
                        activeStroke = null
                        finishedSnapshot = snapshotLocked()
                        canvasWidth = areaWidth
                        canvasHeight = areaHeight
                        timeout = timeoutMs
                        gen = recognizeGen.get()
                    }
                }
                else -> Unit
            }
        }

        val snapshot = finishedSnapshot ?: return
        launchLightweightRecognition(snapshot, canvasWidth, canvasHeight, gen)
        restartFinalTimer(snapshot, canvasWidth, canvasHeight, gen, timeout)
    }

    override fun reset(keepHistory: Boolean) {
        val timerJob: Job?
        val lightJob: Job?
        synchronized(stateLock) {
            strokes.clear()
            activeStroke = null
            pointCount = 0
            timerJob = finalTimerJob
            finalTimerJob = null
            lightJob = lightweightJob
            lightweightJob = null
            lastFinalGen = -1L
            if (!keepHistory) lastCandidates = emptyList()
        }
        recognizeGen.incrementAndGet()
        timerJob?.cancel()
        lightJob?.cancel()
    }

    /**
     * Releases this engine. Cancels pending lightweight/final recognition jobs and the
     * dataset-load job, bumps the generation so in-flight results are dropped, and guarantees
     * that no further [onCandidates] callback fires.
     *
     * Only the engine-owned default scope is cancelled; a scope injected through the
     * constructor is left running. Safe to call multiple times, and later calls on a released
     * engine are no-ops that do not resurrect jobs.
     */
    fun release() {
        val jobs: List<Job?>
        synchronized(stateLock) {
            if (released) return
            released = true
            jobs = listOf(finalTimerJob, lightweightJob, loadJob)
            finalTimerJob = null
            lightweightJob = null
            loadJob = null
        }
        recognizeGen.incrementAndGet()
        for (job in jobs) {
            job?.cancel()
        }
        if (ownsScope) {
            scope.cancel()
        }
        detachShared(this)
    }

    /** Must be called with [stateLock] held. Deep-copies the completed strokes. */
    private fun snapshotLocked(): List<List<PointF>> =
        strokes.map { stroke -> stroke.map { PointF(it.x, it.y) } }

    private fun ensureLoadStarted() {
        synchronized(stateLock) {
            if (released || loadStarted) return
            loadStarted = true
            loadJob = scope.launch(Dispatchers.Default) {
                val ready = runCatching { HanziLookupCore.ensureLoaded(appContext) }
                    .onFailure { Timber.w(it, "Handwriting dataset load failed") }
                    .getOrDefault(false)
                if (!ready) {
                    Timber.w("Handwriting engine not ready: bundled datasets unavailable")
                }
            }
        }
    }

    private fun launchLightweightRecognition(
        snapshot: List<List<PointF>>,
        canvasWidth: Int,
        canvasHeight: Int,
        gen: Long
    ) {
        val job = scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            val result = recognizeOnDefault(snapshot, canvasWidth, canvasHeight)
            deliverIfCurrent(result, isFinal = false, gen = gen)
        }
        val accepted = synchronized(stateLock) {
            if (released) {
                false
            } else {
                lightweightJob?.cancel()
                lightweightJob = job
                true
            }
        }
        if (accepted) job.start() else job.cancel()
    }

    private fun restartFinalTimer(
        snapshot: List<List<PointF>>,
        canvasWidth: Int,
        canvasHeight: Int,
        gen: Long,
        timeout: Long
    ) {
        val job = scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            delay(timeout)
            if (released || recognizeGen.get() != gen) return@launch
            val result = recognizeOnDefault(snapshot, canvasWidth, canvasHeight)
            deliverIfCurrent(result, isFinal = true, gen = gen)
        }
        val accepted = synchronized(stateLock) {
            if (released) {
                false
            } else {
                finalTimerJob?.cancel()
                finalTimerJob = job
                true
            }
        }
        if (accepted) job.start() else job.cancel()
    }

    private suspend fun recognizeOnDefault(
        snapshot: List<List<PointF>>,
        canvasWidth: Int,
        canvasHeight: Int
    ): List<String> = withContext(Dispatchers.Default) {
        if (snapshot.isEmpty()) return@withContext emptyList()
        val ready = runCatching { HanziLookupCore.ensureLoaded(appContext) }
            .onFailure { Timber.w(it, "Handwriting dataset load failed") }
            .getOrDefault(false)
        if (!ready) {
            Timber.w("Handwriting engine not ready: bundled datasets unavailable")
            return@withContext emptyList()
        }
        HanziLookupCore.recognize(
            rawStrokes = snapshot,
            canvasWidth = canvasWidth.toFloat(),
            canvasHeight = canvasHeight.toFloat(),
            limit = DEFAULT_CANDIDATE_LIMIT
        )
    }

    private fun deliverIfCurrent(candidates: List<String>, isFinal: Boolean, gen: Long) {
        if (released || recognizeGen.get() != gen) return
        scope.launch(Dispatchers.Main.immediate) {
            deliverOnMain(candidates, isFinal, gen)
        }
    }

    /**
     * Authoritative delivery point, always running on the main thread. The released, generation
     * and "final already delivered" guards are re-checked here after the thread hop under
     * [stateLock], so delivery order is serialized on the main thread: a late lightweight
     * result can never follow a final result for the same generation, and a stale generation
     * is dropped instead of being delivered after a newer one.
     */
    private fun deliverOnMain(candidates: List<String>, isFinal: Boolean, gen: Long) {
        val callback: ((List<String>, Boolean) -> Unit)?
        synchronized(stateLock) {
            if (released) return
            if (recognizeGen.get() != gen) return
            // A final result for this generation was already delivered; drop late lightweight ones.
            if (lastFinalGen == gen) return
            if (isFinal) lastFinalGen = gen
            lastCandidates = candidates
            callback = onCandidates
        }
        callback?.invoke(candidates, isFinal)
    }

    companion object {
        /** Hard cap on total points accepted for one character recognition. */
        const val ARRIVE_MAX_POINTS = 4096

        /** Hard cap on strokes per character (enforced here and in [HanziLookupCore]). */
        const val MAX_CHARACTER_STROKE_COUNT = 48

        /**
         * Hard cap on sub-strokes per character. Enforced by [HanziLookupCore.analyzeStrokes];
         * kept here as the documented facade-level cap.
         */
        const val MAX_CHARACTER_SUB_STROKE_COUNT = 64

        /** Default final-recognition delay in milliseconds. */
        const val DEFAULT_TIMEOUT_MS = 400L

        /** Maximum number of candidates returned per recognition. */
        const val DEFAULT_CANDIDATE_LIMIT = 16

        private val sharedLock = Any()

        @Volatile
        private var sharedEngine: HanziHandwritingEngine? = null

        /** Returns the lazily-created shared instance, creating it thread-safely if absent. */
        private fun sharedInstance(context: Context): HanziHandwritingEngine {
            sharedEngine?.let { return it }
            synchronized(sharedLock) {
                sharedEngine?.let { return it }
                return HanziHandwritingEngine(context.applicationContext).also { sharedEngine = it }
            }
        }

        /** Drops the shared reference once that instance is released so it can be recreated. */
        private fun detachShared(engine: HanziHandwritingEngine) {
            synchronized(sharedLock) {
                if (sharedEngine === engine) sharedEngine = null
            }
        }

        /**
         * Object-style facade: creates the shared instance if absent and loads the datasets.
         * Returns whether the engine is ready for recognition.
         */
        fun ensureLoaded(context: Context): Boolean {
            sharedInstance(context)
            return HanziLookupCore.ensureLoaded(context.applicationContext)
        }

        /**
         * Object-style facade: delegates to [HanziLookupCore.recognize]. Returns an empty list
         * while the datasets are not loaded.
         */
        fun recognize(
            rawStrokes: List<List<PointF>>,
            canvasWidth: Float,
            canvasHeight: Float,
            limit: Int = 16
        ): List<String> = HanziLookupCore.recognize(rawStrokes, canvasWidth, canvasHeight, limit)

        /** Object-style facade: true once at least one dataset has been loaded. */
        val isReady: Boolean
            get() = HanziLookupCore.isReady
    }
}

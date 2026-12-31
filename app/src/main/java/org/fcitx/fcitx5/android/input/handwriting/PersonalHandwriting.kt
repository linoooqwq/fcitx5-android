/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import java.io.File
import kotlin.math.abs

internal object PersonalHandwriting {
    private const val MAX_SAMPLES = 128
    private const val MAX_DISTANCE = 14.0

    internal data class Sample(val character: String, val ink: ByteArray)

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "handwriting-samples.json"))

    internal fun read(file: AtomicFile): List<Sample> = runCatching {
        val entries = JSONArray(file.readFully().decodeToString())
        (0 until entries.length()).map { i ->
            val entry = entries.getJSONArray(i)
            Sample(entry.getString(0), Base64.decode(entry.getString(1), Base64.NO_WRAP))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun suggest(context: Context, ink: ByteArray): List<String> {
        if (ink.isEmpty()) return emptyList()
        return suggest(read(file(context)), ink, 3)
    }

    internal fun suggest(samples: List<Sample>, ink: ByteArray, limit: Int): List<String> =
        samples.mapNotNull { sample ->
            val distance = distance(ink, sample.ink)
            (sample.character to distance).takeIf { distance <= MAX_DISTANCE }
        }.sortedBy { it.second }.map { it.first }.distinct().take(limit)

    @Synchronized
    fun learn(context: Context, character: String, ink: ByteArray) {
        if (ink.isEmpty()) return
        val file = file(context)
        val samples = read(file).filterNot { it.character == character && distance(ink, it.ink) < 4.0 }
        write(file, (samples + Sample(character, ink)).takeLast(MAX_SAMPLES))
    }

    internal fun write(file: AtomicFile, samples: List<Sample>) {
        val entries = JSONArray()
        for (sample in samples) {
            entries.put(JSONArray().put(sample.character).put(Base64.encodeToString(sample.ink, Base64.NO_WRAP)))
        }
        val stream = file.startWrite()
        try {
            stream.write(entries.toString().encodeToByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized
    fun clear(context: Context) = file(context).delete()

    internal fun distance(a: ByteArray, b: ByteArray): Double {
        if (a.size < 5 || a.size != b.size || a[0] != b[0]) return Double.POSITIVE_INFINITY
        var total = 0
        for (i in 1 until a.size) {
            val difference = abs((a[i].toInt() and 255) - (b[i].toInt() and 255))
            total += if ((i - 1) % 4 == 0) minOf(difference, 256 - difference) else difference
        }
        return total.toDouble() / (a.size - 1)
    }
}

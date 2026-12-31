package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.graphics.PointF
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

internal object ImportedHandwriting {
    private const val MAX_RECORDS = 12_000
    private val gbk = Charset.forName("GBK")
    private var cached: List<PersonalHandwriting.Sample>? = null

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "handwriting-import.json"))

    fun replace(context: Context, input: InputStream): Int {
        val samples = readPot(input).mapNotNull { (character, strokes) ->
            val ink = features(strokes.map { stroke -> stroke.map { (x, y) -> PointF(x.toFloat(), y.toFloat()) } })
            if (ink.isEmpty()) null else PersonalHandwriting.Sample(character, ink)
        }.toList()
        require(samples.isNotEmpty())
        synchronized(this) {
            PersonalHandwriting.write(file(context), samples)
            cached = samples
        }
        return samples.size
    }

    @Synchronized
    fun clear(context: Context) {
        PersonalHandwriting.write(file(context), emptyList())
        cached = emptyList()
    }

    @Synchronized
    fun suggest(context: Context, strokes: List<List<PointF>>): List<String> {
        val samples = cached ?: PersonalHandwriting.read(file(context)).also { cached = it }
        if (samples.isEmpty()) return emptyList()
        return PersonalHandwriting.suggest(samples, features(strokes), 2)
    }

    private fun features(strokes: List<List<PointF>>): ByteArray {
        val points = strokes.flatten()
        if (points.isEmpty()) return byteArrayOf()
        val side = maxOf(
            points.maxOf { it.x } - points.minOf { it.x },
            points.maxOf { it.y } - points.minOf { it.y },
            1f
        )
        return HanziLookupCore.inkFeatures(strokes, side, side)
    }

    internal fun readPot(input: InputStream): Sequence<Pair<String, List<List<Pair<Int, Int>>>>> = sequence {
        val stream = DataInputStream(input.buffered())
        var count = 0
        while (true) {
            val first = stream.read()
            if (first == -1) break
            require(++count <= MAX_RECORDS)
            val size = first or (stream.readUnsignedByte() shl 8)
            require(size in 20..16_384 && size % 4 == 0)
            val body = ByteArray(size - 2)
            stream.readFully(body)
            val record = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            val tag = record.int
            val strokeCount = record.short.toInt()
            require(strokeCount in 1..48)
            val strokes = List(strokeCount) {
                buildList {
                    while (true) {
                        val x = record.short.toInt()
                        val y = record.short.toInt()
                        if (x == -1 && y == 0) break
                        require(x >= 0 && y >= 0)
                        add(x to y)
                    }
                    require(isNotEmpty())
                }
            }
            require(record.remaining() == 4 && record.short.toInt() == -1 && record.short.toInt() == -1)
            val character = String(byteArrayOf((tag ushr 8).toByte(), tag.toByte()), gbk)
            if (character.codePointCount(0, character.length) == 1 && OnlineHandwriting.isHan(character.codePointAt(0))) {
                yield(character to strokes)
            }
        }
    }
}

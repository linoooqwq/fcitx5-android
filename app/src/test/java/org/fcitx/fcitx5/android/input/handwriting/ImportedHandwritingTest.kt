package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ImportedHandwritingTest {
    private fun sample() = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(24).putInt(0xD2BB).putShort(1)
        .putShort(10).putShort(20).putShort(90).putShort(20)
        .putShort(-1).putShort(0).putShort(-1).putShort(-1).array()

    @Test
    fun readsLabelAndOrderedPoints() {
        val samples = ImportedHandwriting.readPot((sample() + sample()).inputStream()).toList()
        val expected = "一" to listOf(listOf(10 to 20, 90 to 20))
        assertEquals(listOf(expected, expected), samples)
    }

    @Test
    fun rejectsTruncatedRecord() {
        assertThrows(EOFException::class.java) {
            ImportedHandwriting.readPot(sample().copyOf(23).inputStream()).toList()
        }
    }
}

/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Test

class OnlineHandwritingTest {
    @Test
    fun modelOutputKeepsOnlyUniqueSingleHanCharacters() {
        val response = "謝\n谢\n𠮷\n謝\n不知道\nA\n一\n二\n三"
        assertEquals(listOf("謝", "谢", "𠮷", "一", "二"), OnlineHandwriting.parseCandidates(response))
    }

    @Test
    fun personalMatchWrapsDirectionAndRequiresSameStrokeCount() {
        val sample = byteArrayOf(1, -1, 100, 60, 60)
        assertEquals(0.5, PersonalHandwriting.distance(sample, byteArrayOf(1, 1, 100, 60, 60)), 0.0)
        assertEquals(Double.POSITIVE_INFINITY, PersonalHandwriting.distance(sample, byteArrayOf(2, -1, 100, 60, 60)), 0.0)
    }
}

package com.nexus.terminal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadPlanTest {

    @Test
    fun split_coversEveryByteWithoutGapsOrOverlaps() {
        val segs = DownloadPlan.split(1003, 4)
        assertEquals(4, segs.size)
        assertEquals(0L, segs.first().start)
        assertEquals(1002L, segs.last().end)
        for (i in 1 until segs.size) assertEquals(segs[i - 1].end + 1, segs[i].start)
        assertEquals(1003L, segs.sumOf { it.length })
    }

    @Test
    fun split_neverMakesMoreSegmentsThanBytes() {
        assertEquals(2, DownloadPlan.split(2, 4).size)
    }

    @Test
    fun seedFromPrefix_fillsOnlyTheSegmentsAlreadyDownloaded() {
        val segs = DownloadPlan.split(1000, 4) // 250 per fetta
        assertArrayEquals(longArrayOf(250, 100, 0, 0), DownloadPlan.seedFromPrefix(segs, 350))
        assertArrayEquals(longArrayOf(0, 0, 0, 0), DownloadPlan.seedFromPrefix(segs, 0))
        assertArrayEquals(longArrayOf(250, 250, 250, 250), DownloadPlan.seedFromPrefix(segs, 5000))
    }

    @Test
    fun encodeDecode_roundTrips() {
        val segs = DownloadPlan.split(1000, 4)
        val done = longArrayOf(250, 10, 0, 99)
        assertArrayEquals(done, DownloadPlan.decode(DownloadPlan.encode(done), segs))
    }

    @Test
    fun decode_rejectsDamagedOrMismatchedProgress() {
        val segs = DownloadPlan.split(1000, 4)
        assertNull(DownloadPlan.decode("1,2,3", segs))
        assertNull(DownloadPlan.decode("1,2,x,4", segs))
        assertNull(DownloadPlan.decode("1,2,3,999", segs))
        assertNull(DownloadPlan.decode("-1,2,3,4", segs))
        assertNull(DownloadPlan.decode("", segs))
    }

    @Test
    fun parseTotal_readsContentRange() {
        assertEquals(491000000L, DownloadPlan.parseTotal("bytes 0-0/491000000"))
        assertNull(DownloadPlan.parseTotal("bytes 0-0/*"))
        assertNull(DownloadPlan.parseTotal(null))
    }
}

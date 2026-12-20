package com.livebilingual.app

import com.livebilingual.app.core.PcmRingBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmRingBufferTest {

    @Test
    fun capsAt48000BytesAndPreservesNewestSamplesAcrossWrap() {
        val ring = PcmRingBuffer(PcmRingBuffer.DEFAULT_CAPACITY_BYTES)
        for (i in 0 until 20) {
            val chunk = ByteArray(3_200) { i.toByte() }
            ring.push(chunk)
        }

        assertEquals(48_000, ring.size())
        val chunks = ring.drainChunks(3_200)
        assertEquals(15, chunks.size)
        assertEquals(5.toByte(), chunks.first()[0])
        assertEquals(19.toByte(), chunks.last()[0])
        assertEquals(0, ring.size())
    }

    @Test
    fun handlesSingleOversizedChunkAndWrapOrder() {
        val ring = PcmRingBuffer(8)
        ring.push(byteArrayOf(1, 2, 3, 4, 5))
        ring.push(byteArrayOf(6, 7, 8, 9, 10))
        assertArrayEquals(byteArrayOf(3, 4, 5, 6, 7, 8, 9, 10), ring.snapshot())

        ring.push(byteArrayOf(11, 12, 13, 14, 15, 16, 17, 18, 19, 20))
        assertArrayEquals(byteArrayOf(13, 14, 15, 16, 17, 18, 19, 20), ring.snapshot())
    }
}

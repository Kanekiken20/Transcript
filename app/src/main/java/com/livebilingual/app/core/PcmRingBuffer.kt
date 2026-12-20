package com.livebilingual.app.core

class PcmRingBuffer(val capacityBytes: Int = DEFAULT_CAPACITY_BYTES) {
    init {
        require(capacityBytes > 0) { "capacityBytes must be > 0" }
    }

    private val buffer = ByteArray(capacityBytes)
    private var writePos = 0
    private var filled = 0

    @Synchronized
    fun size(): Int = filled

    @Synchronized
    fun push(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        if (chunk.size >= capacityBytes) {
            chunk.copyInto(
                destination = buffer,
                destinationOffset = 0,
                startIndex = chunk.size - capacityBytes,
                endIndex = chunk.size
            )
            writePos = 0
            filled = capacityBytes
            return
        }

        val firstPart = minOf(chunk.size, capacityBytes - writePos)
        chunk.copyInto(buffer, writePos, 0, firstPart)
        val remaining = chunk.size - firstPart
        if (remaining > 0) {
            chunk.copyInto(buffer, 0, firstPart, chunk.size)
        }
        writePos = (writePos + chunk.size) % capacityBytes
        filled = minOf(capacityBytes, filled + chunk.size)
    }

    @Synchronized
    fun snapshot(): ByteArray {
        if (filled == 0) return ByteArray(0)
        val out = ByteArray(filled)
        val start = (writePos - filled + capacityBytes) % capacityBytes
        val firstPart = minOf(filled, capacityBytes - start)
        buffer.copyInto(out, 0, start, start + firstPart)
        val remaining = filled - firstPart
        if (remaining > 0) {
            buffer.copyInto(out, firstPart, 0, remaining)
        }
        return out
    }

    @Synchronized
    fun drainChunks(chunkSize: Int = CHUNK_100MS_BYTES): List<ByteArray> {
        require(chunkSize > 0) { "chunkSize must be > 0" }
        val all = snapshot()
        clear()
        if (all.isEmpty()) return emptyList()
        val result = ArrayList<ByteArray>((all.size + chunkSize - 1) / chunkSize)
        var offset = 0
        while (offset < all.size) {
            val end = minOf(offset + chunkSize, all.size)
            result.add(all.copyOfRange(offset, end))
            offset = end
        }
        return result
    }

    @Synchronized
    fun clear() {
        writePos = 0
        filled = 0
    }

    companion object {
        const val DEFAULT_CAPACITY_BYTES = 48_000
        const val CHUNK_100MS_BYTES = 3_200
    }
}

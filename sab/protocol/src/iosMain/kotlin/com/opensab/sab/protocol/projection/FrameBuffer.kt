package com.opensab.sab.protocol.projection

actual open class FrameBuffer actual constructor() {
    // All current frames fit in 128 bytes. Allow repeated writes to the same buffer.
    private var data = ByteArray(128)
    private var size = 0

    private fun reserve(count: Int) {
        require(count <= Int.MAX_VALUE - size)
        if (count > data.size - size) data = data.copyOf(maxOf(size + count, data.size * 2))
    }

    actual open fun write(value: Int) {
        reserve(1)
        data[size++] = value.toByte()
    }

    actual open fun write(bytes: ByteArray) {
        reserve(bytes.size)
        bytes.copyInto(data, size)
        size += bytes.size
    }

    actual open fun toByteArray(): ByteArray = data.copyOf(size)
}

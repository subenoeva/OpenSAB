package com.opensab.sab.protocol.projection

/** Keep the existing JVM output stream receiver on the public ProjectionBuffer extensions. */
expect open class FrameBuffer() {
    open fun write(value: Int)
    open fun write(bytes: ByteArray)
    open fun toByteArray(): ByteArray
}

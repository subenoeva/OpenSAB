package com.opensab.domain.ride.importer

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.RideToImport
import com.opensab.domain.ride.store.SegmentDocument
import com.opensab.domain.ride.store.SegmentToImport
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.FilterReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.xml.parsers.SAXParserFactory

enum class GpxProblem {
    /** Not GPX, or GPX with a document type: no recorder writes one, and it is the way in for entities. */
    NOT_GPX,
    TOO_LARGE,
    NO_TRACK,

    /** Positions without a time: a planned route, not a ride. */
    NO_TIMES,
}

class GpxException(val problem: GpxProblem, cause: Throwable? = null) : IOException("GPX refused: $problem", cause)

data class GpxLimits(
    val bytes: Long = 64L * 1024 * 1024,
    val points: Int = RideImportRules.MAX_FIXES,
    val segments: Int = RideImportRules.MAX_SEGMENTS,
    val tracks: Int = 500,
)

/** One `trk`: what becomes one ride. */
data class GpxTrack(val name: String?, val segments: List<List<Fix>>) {
    override fun toString(): String = "GpxTrack(segments=${segments.size}, fixes=${segments.sumOf { it.size }})"

    /** The id comes from the track itself, so importing the same file twice finds the ride already here. */
    fun toRide(): RideToImport {
        val digest = MessageDigest.getInstance("SHA-256")
        for (fix in segments.flatten()) {
            digest.update(ByteBuffer.allocate(24).putLong(fix.timeMillis).putDouble(fix.latitude).putDouble(fix.longitude).array())
        }
        val id = "gpx-" + digest.digest().take(16).joinToString("") { "%02x".format(it) }
        val rideSegments = segments.mapIndexed { index, fixes ->
            val document = SegmentDocument(
                id = "$id-${index + 1}",
                startMillis = fixes.first().timeMillis,
                endMillis = fixes.last().timeMillis,
                closeKind = CloseKind.SESSION_CLOSED,
            )
            SegmentToImport(document, fixes, emptyList())
        }
        return RideToImport(RideDocument(id = id, title = name, segmentIds = rideSegments.map { it.document.id }), rideSegments)
    }
}

/**
 * Reads the recorded tracks of a GPX 1.0 or 1.1 file that anybody may have written. It streams, so a
 * hostile file costs no more than its limits, and refuses any document type before the parser sees
 * it: the parsers of the JVM and of Android do not share a switch that turns entities off.
 */
object GpxReader {

    const val MAX_NAME = 120

    fun read(input: InputStream, nowMillis: Long, limits: GpxLimits = GpxLimits()): List<GpxTrack> {
        val handler = Handler(nowMillis + RideImportRules.FUTURE_MARGIN_MILLIS, limits)
        try {
            val reader = NoDoctypeReader(decode(LimitedStream(input, limits.bytes)))
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            factory.newSAXParser().parse(InputSource(reader), handler)
        } catch (e: SAXException) {
            // A parser may wrap what the reader or the handler threw.
            throw e.exception as? GpxException ?: GpxException(GpxProblem.NOT_GPX, e)
        }
        return handler.result()
    }

    /**
     * Picks the charset here and hands the parser characters, so that what is searched for a document
     * type is exactly what gets parsed.
     */
    private fun decode(input: InputStream): Reader {
        val buffered = BufferedInputStream(input)
        buffered.mark(PROLOG_BYTES)
        val head = ByteArray(PROLOG_BYTES)
        var size = 0
        while (size < head.size) {
            val read = buffered.read(head, size, head.size - size)
            if (read < 0) break
            size += read
        }
        buffered.reset()
        fun startsWith(vararg bytes: Int) = size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
        val (charset, bom) = when {
            startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
            startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
            startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
            else -> declaredCharset(String(head, 0, size, Charsets.ISO_8859_1)) to 0
        }
        repeat(bom) { buffered.read() }
        return InputStreamReader(buffered, charset)
    }

    private fun declaredCharset(prolog: String): Charset =
        when (ENCODING.find(prolog)?.groupValues?.get(1)?.lowercase()) {
            null, "utf-8", "utf8", "us-ascii", "ascii" -> Charsets.UTF_8
            "iso-8859-1", "latin1" -> Charsets.ISO_8859_1
            "windows-1252" -> charset("windows-1252")
            else -> throw GpxException(GpxProblem.NOT_GPX)
        }

    private const val PROLOG_BYTES = 256
    private val ENCODING = Regex("^<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']")

    private class LimitedStream(input: InputStream, private var left: Long) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) spend(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) spend(it) }

        private fun spend(bytes: Int) {
            left -= bytes
            if (left < 0) throw GpxException(GpxProblem.TOO_LARGE)
        }
    }

    private class NoDoctypeReader(input: Reader) : FilterReader(input) {
        private var matched = 0

        override fun read(): Int = super.read().also { if (it >= 0) check(it.toChar()) }

        override fun read(cbuf: CharArray, off: Int, len: Int): Int =
            super.read(cbuf, off, len).also { count -> for (i in off until off + count) check(cbuf[i]) }

        private fun check(c: Char) {
            // `<` only opens the pattern, so a mismatch never has to look back further than itself.
            matched = if (c == DOCTYPE[matched]) matched + 1 else if (c == '<') 1 else 0
            if (matched == DOCTYPE.length) throw GpxException(GpxProblem.NOT_GPX)
        }

        private companion object {
            const val DOCTYPE = "<!DOCTYPE"
        }
    }

    private class Handler(private val latestMillis: Long, private val limits: GpxLimits) : DefaultHandler() {
        private val path = ArrayDeque<String>()
        private val tracks = mutableListOf<GpxTrack>()
        private var trackCount = 0
        private var segmentCount = 0
        private var pointCount = 0
        private var untimed = false

        private var name: String? = null
        private var segments = mutableListOf<MutableList<Fix>>()

        private var inPoint = false
        private var latitude = Double.NaN
        private var longitude = Double.NaN
        private var time: Long? = null
        private var altitude: Double? = null
        private var speed: Double? = null
        private var bearing: Double? = null

        private var text: StringBuilder? = null

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
            val element = localOf(localName, qName)
            if (path.isEmpty() && element != "gpx" || path.size >= MAX_DEPTH) throw GpxException(GpxProblem.NOT_GPX)
            val parent = path.lastOrNull()
            path.addLast(element)
            text = null
            when (element) {
                "trk" -> if (parent == "gpx") {
                    if (++trackCount > limits.tracks) throw GpxException(GpxProblem.TOO_LARGE)
                    name = null
                    segments = mutableListOf()
                }
                "trkseg" -> if (parent == "trk") {
                    if (++segmentCount > limits.segments) throw GpxException(GpxProblem.TOO_LARGE)
                    segments += mutableListOf<Fix>()
                }
                "trkpt" -> if (parent == "trkseg") {
                    if (++pointCount > limits.points) throw GpxException(GpxProblem.TOO_LARGE)
                    inPoint = true
                    latitude = attributes.getValue("lat")?.toDoubleOrNull() ?: Double.NaN
                    longitude = attributes.getValue("lon")?.toDoubleOrNull() ?: Double.NaN
                    time = null
                    altitude = null
                    speed = null
                    bearing = null
                }
                "name" -> if (parent == "trk") text = StringBuilder()
                "ele", "time", "speed", "course" -> if (inPoint) text = StringBuilder()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            val into = text ?: return
            into.append(ch, start, length.coerceAtMost(MAX_TEXT - into.length))
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            val value = text?.toString()?.trim()
            text = null
            when (path.removeLast()) {
                "name" -> if (value != null) name = value.filter { it >= ' ' }.take(MAX_NAME).trim().ifEmpty { null }
                "ele" -> if (value != null) altitude = value.toDoubleOrNull()?.takeIf { it in -1_000.0..20_000.0 }
                "speed" -> if (value != null) speed = value.toDoubleOrNull()?.takeIf { it in 0.0..200.0 }
                "course" -> if (value != null) bearing = value.toDoubleOrNull()?.takeIf { it in 0.0..360.0 }
                "time" -> if (value != null) time = millis(value)
                "trkpt" -> if (inPoint) {
                    inPoint = false
                    addPoint()
                }
                "trk" -> if (path.size == 1) addTrack()
            }
        }

        private fun addPoint() {
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
            val at = time ?: run {
                untimed = true
                return
            }
            if (at !in RideImportRules.EARLIEST_MILLIS..latestMillis) return
            segments.last() += Fix(at, latitude, longitude, altitude, altitudeIsMsl = altitude != null, speedMps = speed, bearingDegrees = bearing)
        }

        /** Segments in time order, and time only forwards: every metric of a ride counts on it. */
        private fun addTrack() {
            var last = Long.MIN_VALUE
            val kept = segments.filter { it.isNotEmpty() }.sortedBy { it.first().timeMillis }.map { segment ->
                segment.filter { fix ->
                    (last == Long.MIN_VALUE || fix.timeMillis - last >= MIN_STEP_MILLIS).also { if (it) last = fix.timeMillis }
                }
            }.filter { it.isNotEmpty() }
            if (kept.sumOf { it.size } >= 2) tracks += GpxTrack(name, kept)
            segments = mutableListOf()
        }

        fun result(): List<GpxTrack> = when {
            tracks.isNotEmpty() -> tracks
            untimed -> throw GpxException(GpxProblem.NO_TIMES)
            else -> throw GpxException(GpxProblem.NO_TRACK)
        }

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw GpxException(GpxProblem.NOT_GPX)

        private fun localOf(localName: String?, qName: String): String =
            localName?.takeIf { it.isNotEmpty() } ?: qName.substringAfterLast(':')

        /** GPX times are UTC; one that names no zone is taken at its word. */
        private fun millis(text: String): Long? = try {
            OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            try {
                LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()
            } catch (_: DateTimeException) {
                null
            }
        } catch (_: ArithmeticException) {
            null
        }

        private companion object {
            const val MAX_DEPTH = 64
            const val MAX_TEXT = 1_000
            const val MIN_STEP_MILLIS = 100L
        }
    }
}

package com.opensab.domain.nav.route

import com.opensab.domain.geo.LatLon
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

sealed interface GpxReadResult {
    data class Success(val route: GpxRoute) : GpxReadResult
    data class Failure(val reason: GpxProblem) : GpxReadResult
}

enum class GpxProblem {
    /** More bytes or points than any real route has. */
    TOO_LARGE,

    /** Not XML, not GPX, cut short, or carrying a document type, which GPX never needs. */
    NOT_GPX,

    /** Well formed, with nothing to follow. */
    NO_ROUTE,

    /** Too little ground for a phone's GPS to tell where on it the rider is: see [isTooSmall]. */
    TOO_SMALL,

    /** The file could not be read or stored. */
    UNREADABLE,
}

/**
 * Reads the one thing to follow in a `.gpx`: its first track, else its first route, else its
 * waypoints. The file is untrusted: any document type is refused before an entity can be declared,
 * nothing outside the file is ever resolved, and bytes, points, depth and text are all bounded.
 */
object GpxRouteReader {

    const val MAX_BYTES = 10L * 1024 * 1024
    const val MAX_POINTS = 100_000
    private const val MAX_DEPTH = 64
    private const val MAX_NAME_CHARS = 80

    fun read(input: InputStream, maxBytes: Long = MAX_BYTES, maxPoints: Int = MAX_POINTS): GpxReadResult {
        val bounded = BoundedInputStream(input, maxBytes)
        val handler = Handler(maxPoints)
        return try {
            val reader = SAXParserFactory.newInstance().newSAXParser().xmlReader
            // Required, not best effort: without it a document type would go unnoticed.
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            reader.contentHandler = handler
            reader.entityResolver = handler
            reader.errorHandler = handler
            reader.parse(InputSource(bounded))
            val route = handler.route()
            when {
                route == null -> GpxReadResult.Failure(GpxProblem.NO_ROUTE)
                route.isTooSmall() -> GpxReadResult.Failure(GpxProblem.TOO_SMALL)
                else -> GpxReadResult.Success(route)
            }
        } catch (_: SAXException) {
            GpxReadResult.Failure(if (bounded.exceeded || handler.tooManyPoints) GpxProblem.TOO_LARGE else GpxProblem.NOT_GPX)
        } catch (_: ParserConfigurationException) {
            GpxReadResult.Failure(GpxProblem.NOT_GPX)
        } catch (e: IOException) {
            GpxReadResult.Failure(
                when {
                    bounded.exceeded -> GpxProblem.TOO_LARGE
                    bounded.failed -> GpxProblem.UNREADABLE
                    // The parser's own complaint about the bytes, such as an invalid encoding.
                    else -> GpxProblem.NOT_GPX
                }
            )
        }
    }

    private class BoundedInputStream(input: InputStream, private val maxBytes: Long) : FilterInputStream(input) {
        private var count = 0L
        var exceeded = false
            private set
        var failed = false
            private set

        override fun read(): Int = guarded { super.read() }.also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            guarded { `in`.read(b, off, len) }.also { if (it > 0) count(it) }

        private inline fun guarded(read: () -> Int): Int = try {
            read()
        } catch (e: IOException) {
            failed = true
            throw e
        }

        private fun count(read: Int) {
            count += read
            if (count > maxBytes) {
                exceeded = true
                throw IOException("GPX larger than $maxBytes bytes")
            }
        }
    }

    private class Handler(private val maxPoints: Int) : DefaultHandler2() {

        private val path = ArrayList<String>()
        private val text = StringBuilder()
        private var total = 0
        var tooManyPoints = false
            private set

        private var metadataName: String? = null
        private val waypoints = ArrayList<RoutePoint>()
        private val track = Line()
        private val route = Line()

        private var pending: LatLon? = null
        private var pendingName: String? = null

        /** The first track, or route, with something to follow; the ones after it are ignored. */
        private class Line {
            var name: String? = null
            val points = ArrayList<RoutePoint>()
            var complete = false
        }

        fun route(): GpxRoute? = when {
            track.complete -> GpxRoute(track.name ?: metadataName, RouteKind.TRACK, track.points, waypoints.filter { it.name != null })
            route.complete -> GpxRoute(route.name ?: metadataName, RouteKind.POINTS, route.points)
            waypoints.isNotEmpty() -> GpxRoute(metadataName, RouteKind.POINTS, waypoints)
            else -> null
        }

        override fun startDTD(name: String?, publicId: String?, systemId: String?) =
            throw SAXException("A document type is not allowed")

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource =
            InputSource(StringReader(""))

        override fun error(e: org.xml.sax.SAXParseException) = Unit

        override fun fatalError(e: org.xml.sax.SAXParseException) = throw e

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = local(localName, qName)
            if (path.isEmpty() && name != "gpx") throw SAXException("Not a GPX document")
            if (path.size >= MAX_DEPTH) throw SAXException("Nested too deep")
            path += name
            text.setLength(0)
            if (isPoint()) {
                if (++total > maxPoints) {
                    tooManyPoints = true
                    throw SAXException("Too many points")
                }
                pending = position(attributes)
                pendingName = null
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (path.lastOrNull() != "name") return
            text.append(ch, start, minOf(length, MAX_NAME_CHARS - text.length).coerceAtLeast(0))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when {
                at("gpx", "metadata", "name") -> metadataName = name()
                at("gpx", "trk", "name") -> if (!track.complete) track.name = name()
                at("gpx", "rte", "name") -> if (!route.complete) route.name = name()
                at("gpx", "wpt", "name") || at("gpx", "rte", "rtept", "name") -> pendingName = name()
                at("gpx", "wpt") -> pending?.let { waypoints += RoutePoint(it, pendingName) }
                at("gpx", "rte", "rtept") -> if (!route.complete) add(route, pendingName)
                at("gpx", "trk", "trkseg", "trkpt") -> if (!track.complete) add(track, null)
                at("gpx", "trk") -> close(track, minPoints = 2)
                at("gpx", "rte") -> close(route, minPoints = 1)
            }
            path.removeAt(path.lastIndex)
            text.setLength(0)
        }

        private fun add(line: Line, name: String?) {
            val position = pending ?: return
            if (line.points.lastOrNull()?.position != position) line.points += RoutePoint(position, name)
        }

        private fun close(line: Line, minPoints: Int) {
            if (line.complete) return
            if (line.points.size >= minPoints) {
                line.complete = true
            } else {
                line.points.clear()
                line.name = null
            }
        }

        private fun isPoint(): Boolean =
            at("gpx", "wpt") || at("gpx", "rte", "rtept") || at("gpx", "trk", "trkseg", "trkpt")

        private fun at(vararg names: String): Boolean =
            path.size == names.size && names.indices.all { path[it] == names[it] }

        private fun name(): String? = text.toString()
            .map { if (it.isISOControl()) ' ' else it }
            .joinToString("")
            .trim()
            .takeIf(String::isNotEmpty)

        /** Null for a point nobody can be at; the rest of the file is still good. */
        private fun position(attributes: Attributes): LatLon? {
            val latitude = attributes.getValue("lat")?.trim()?.toDoubleOrNull() ?: return null
            val longitude = attributes.getValue("lon")?.trim()?.toDoubleOrNull() ?: return null
            return LatLon(latitude, longitude).takeIf { latitude in -90.0..90.0 && longitude in -180.0..180.0 }
        }

        /** The parser is not namespace aware, so a prefix may come glued to the name. */
        private fun local(localName: String?, qName: String?): String =
            (qName?.takeIf(String::isNotEmpty) ?: localName.orEmpty()).substringAfterLast(':')
    }
}

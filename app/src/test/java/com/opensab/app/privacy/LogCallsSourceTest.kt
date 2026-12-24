package com.opensab.app.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Most of what logs a Bluetooth address wraps a platform class no JVM test can build, so this reads
 * the source instead: no log call and no exception message may name a value that identifies somebody.
 */
class LogCallsSourceTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val sources = MODULES.flatMap { module ->
        File(root, module).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            .also { check(it.isNotEmpty()) { "No Kotlin sources found under $module" } }
    }

    @Test
    fun `no log call names personal data`() {
        val calls = sources.flatMap { file -> callsIn(file, LOG_CALL) }
        assertTrue("the scan found only ${calls.size} calls", calls.size > 400)
        assertEquals(emptyList<String>(), calls.filter { PERSONAL.containsMatchIn(it.withoutAliases()) })
    }

    /** The journal writes the types of a failure and not its messages; a log text must not bring them back. */
    @Test
    fun `no log text quotes the message of a failure`() {
        val calls = sources.flatMap { file -> callsIn(file, LOG_CALL) }
        assertEquals(emptyList<String>(), calls.filter { FAILURE_TEXT.containsMatchIn(it) })
    }

    @Test
    fun `no exception message quotes an address`() {
        val calls = sources.flatMap { file -> callsIn(file, EXCEPTION) }
        assertTrue("the scan found only ${calls.size} exceptions", calls.size > 20)
        assertEquals(emptyList<String>(), calls.filter { QUOTED_ADDRESS.containsMatchIn(it.withoutAliases()) })
    }

    @Test
    fun `the scan sees a leak`() {
        assertTrue(PERSONAL.containsMatchIn("Log.i(\"GATT to \${device.address}\")".withoutAliases()))
        assertTrue(PERSONAL.containsMatchIn("Log.i(\"for \$macAddress\")".withoutAliases()))
        assertTrue(!PERSONAL.containsMatchIn("Log.i(\"for \${DeviceAlias.of(macAddress)}\")".withoutAliases()))
    }

    private fun String.withoutAliases() = replace(ALIASED, "")

    private fun callsIn(file: File, opening: Regex): List<String> {
        val text = file.readText()
        return opening.findAll(text).map { match ->
            var depth = 0
            val end = (match.range.last until text.length).first { index ->
                when (text[index]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                depth == 0
            }
            "${file.name}: ${text.substring(match.range.first, end + 1)}"
        }.toList()
    }

    private companion object {
        val MODULES = listOf(
            "app/src/main", "cluster/src/main", "domain/src/main", "logging/src/main",
            "logging/journal/src/main", "sab/session/src/main",
            "sab/protocol/src/commonMain", "sab/protocol/src/jvmMain", "sab/protocol/src/iosMain"
        )
        val LOG_CALL = Regex("""\b(?:(?:Log|Timber)\.(?:v|d|i|w|e|wtf|log)|warnUnknownCode)\(""")
        val EXCEPTION = Regex("""\b\w*(?:Exception|error)\(""")
        val ALIASED = Regex("""DeviceAlias\.of\([\w.?]*\)""")
        val PERSONAL = Regex(
            """macAddress|deviceAddress|\.address\b|displayName|deviceName|productName|callerN|\.sender\b|\.body\b(?!\.length)|""" +
                """\.heard\b|(?<!retry)\.number\b|[pP]hone(?:Number)?\)|\.title\b|streetName|locationName|[lL]atitude|[lL]ongitude|""" +
                """\.url\b|\burl\b|[tT]oken\)|mediaId|MediaId|parentId|rootId|\bgates\)|\${'$'}\{?instruction\}?(?!\??\.maneuver)|[iI]nstruction(?:\.value)?\)"""
        )
        val FAILURE_TEXT = Regex(
            """\.(?:message|localizedMessage)\b|stackTraceToString|""" +
                """\${'$'}(?:e|t|cause|failure|error|exception|throwable)\b|\${'$'}\{(?:e|t|cause|failure|error|exception|throwable)\}"""
        )
        val QUOTED_ADDRESS = Regex("""\${'$'}\{?[\w.]*(?:[aA]ddress|\burl)\b""")
    }
}

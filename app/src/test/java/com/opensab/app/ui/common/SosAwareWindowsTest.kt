package com.opensab.app.ui.common

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A dialog that does not know about the crash alert is drawn over it, and over its Cancel. */
class SosAwareWindowsTest {

    @Test
    fun `no screen opens a window that would cover a crash alert`() {
        val sources = File(
            listOf("src/main/java", "app/src/main/java").first { File(it).isDirectory }
        ).walk().filter { it.extension == "kt" && it.name != "SosAwareWindows.kt" }.toList()
        assertTrue("Found ${sources.size} files", sources.size > 100)

        val offenders = sources.filter { WINDOWS.containsMatchIn(it.readText()) }.map { it.name }

        assertEquals("Use the ones in SosAwareWindows.kt", emptyList<String>(), offenders)
    }

    private companion object {
        val WINDOWS = Regex(
            """androidx\.compose\.material3\.(\*|AlertDialog|BasicAlertDialog|ModalBottomSheet|DropdownMenu|""" +
                """ExposedDropdownMenuBox|DatePickerDialog|TimePickerDialog|TooltipBox)\b""" +
                """|androidx\.compose\.ui\.window\.(\*|Dialog|Popup)|android\.app\.(Alert)?Dialog\b"""
        )
    }
}

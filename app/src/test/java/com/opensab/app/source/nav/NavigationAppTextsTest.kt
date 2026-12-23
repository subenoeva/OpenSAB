package com.opensab.app.source.nav

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationAppTextsTest {

    private var edition: () -> Any? = { 1 }
    private var texts: () -> List<Map<String, String>> = { SPANISH }
    private var reads = 0
    private val told = mutableListOf<String>()

    private val source = object : AppTextSource {
        override fun edition(packageName: String): Any? = this@NavigationAppTextsTest.edition()
        override fun read(packageName: String): List<Map<String, String>> {
            reads++
            return texts()
        }
    }

    private fun TestScope.appTexts() =
        NavigationAppTexts(source, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun NavigationAppTexts.ask(name: String) = languages("app") { told += name }

    @Test
    fun askingDoesNotWaitForTheTextsAndTheLastToAskIsToldOnce() = runTest {
        val appTexts = appTexts()

        assertEquals(emptyList<Any>(), appTexts.ask("first"))
        assertEquals(emptyList<Any>(), appTexts.ask("second"))
        assertEquals("nothing is read inside the call", 0, reads)
        runCurrent()

        assertEquals(listOf("second"), told)
        assertEquals(SPANISH, appTexts.ask("third"))
        runCurrent()
        assertEquals(1, reads)
        assertEquals(listOf("second"), told)
    }

    @Test
    fun textsThatCannotBeReadLeaveNoneAndNothingEscapes() = runTest {
        texts = { throw IllegalStateException("broken resources") }
        val appTexts = appTexts()

        appTexts.ask("first")
        runCurrent()

        assertEquals(emptyList<Any>(), appTexts.ask("second"))
        runCurrent()
        assertEquals(emptyList<String>(), told)
        assertEquals("it is not tried again with every notification", 1, reads)
    }

    @Test
    fun anAppThatIsGoneOrCannotBeAskedForHasNoTexts() = runTest {
        val appTexts = appTexts()
        edition = { null }
        assertEquals(emptyList<Any>(), appTexts.ask("gone"))
        edition = { throw IllegalStateException("package manager has died") }
        assertEquals(emptyList<Any>(), appTexts.ask("broken"))
        runCurrent()
        assertEquals(0, reads)
    }

    @Test
    fun anUpdateOfTheAppReadsAgainAndTheOldReadingTellsNobody() = runTest {
        val appTexts = appTexts()
        appTexts.ask("old")
        edition = { 2 }
        appTexts.ask("new")
        runCurrent()

        assertEquals(2, reads)
        assertEquals(listOf("new"), told)
    }

    private companion object {
        val SPANISH = listOf(mapOf("route_tr" to "Gira a la derecha en"))
    }
}

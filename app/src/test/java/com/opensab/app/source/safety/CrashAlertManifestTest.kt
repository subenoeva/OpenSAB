package com.opensab.app.source.safety

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** What the phone's Cancel needs from the manifest, which no compiler checks. */
class CrashAlertManifestTest {

    private val android = "http://schemas.android.com/apk/res/android"

    private val manifest by lazy {
        val file = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
    }

    private fun elements(tag: String): List<Element> {
        val nodes = manifest.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun component(tag: String, name: String): Element? =
        elements(tag).singleOrNull { it.getAttributeNS(android, "name") == name }

    @Test
    fun noOtherAppCanCancelAnAlert() {
        val receiver = component("receiver", ".source.safety.CrashAlertCancelReceiver")
        assertEquals("false", receiver?.getAttributeNS(android, "exported"))
        assertEquals("No implicit way in", 0, receiver?.getElementsByTagName("intent-filter")?.length)
    }

    @Test
    fun theAlertScreenIsPrivateAndShowsOverTheLock() {
        val activity = component("activity", ".ui.safety.CrashAlertActivity")
        assertEquals("false", activity?.getAttributeNS(android, "exported"))
        assertEquals("true", activity?.getAttributeNS(android, "showWhenLocked"))
        assertEquals("true", activity?.getAttributeNS(android, "turnScreenOn"))
        assertEquals("true", activity?.getAttributeNS(android, "excludeFromRecents"))
        assertEquals("Its own task, so it never uncovers the app over the lock", "", activity?.getAttributeNS(android, "taskAffinity"))
    }

    @Test
    fun theFullScreenPermissionIsDeclared() {
        val names = elements("uses-permission").map { it.getAttributeNS(android, "name") }
        assertEquals(1, names.count { it == "android.permission.USE_FULL_SCREEN_INTENT" })
    }
}

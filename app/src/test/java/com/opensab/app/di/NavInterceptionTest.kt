package com.opensab.app.di

import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.nav.OwnRouteGuidance
import com.opensab.domain.notifications.ListenedNotification
import com.opensab.domain.notifications.NotificationDispatcher
import com.opensab.domain.settings.FakeSettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Intercept GPS Notifications" turned off, through the flow the listener is really given. */
@OptIn(ExperimentalCoroutinesApi::class)
class NavInterceptionTest {

    private val settings = FakeSettingsRepository()
    private val bus = NavigationNotificationBus()
    private val manager = OrchestratorModule.provideNavManager(bus, OwnRouteGuidance.None)

    private val maps = ListenedNotification<String, String>(
        key = "maps",
        packageName = "com.google.android.apps.maps",
        category = "navigation",
        texts = mapOf(ListenedNotification.EXTRA_TITLE to "90 m · Main Street"),
        postTimeMillis = System.currentTimeMillis(),
    )

    private fun listener(intercept: StateFlow<Boolean>) = NotificationDispatcher<String, String>(
        callBus = CallNotificationBus(),
        messageBus = MessageNotificationBus(),
        navigationBus = bus,
        arrowReferences = { emptyMap() },
        interceptNavigation = { intercept.value },
        sendIntent = {},
        fireStop = {},
        sendReply = { _, _, _ -> true },
    )

    private suspend fun intercept(on: Boolean) = settings.updateSettings { it.copy(interceptGpsNotifications = on) }

    @Test
    fun `turning it off forgets the guidance kept for the next connection`() = runTest {
        val flow = NavModule.provideInterceptGpsNotifications(settings, backgroundScope, bus)
        val listener = listener(flow)
        runCurrent()
        listener.onPosted(maps) { null }

        intercept(false)
        runCurrent()
        manager.start(backgroundScope)
        runCurrent()
        assertNull(manager.currentInstruction.value)

        listener.onListenerDisconnected()
        listener(flow).onListenerConnected(sequenceOf(maps))
        runCurrent()
        assertNull("the notification is still in the shade when the listener restarts", manager.currentInstruction.value)

        intercept(true)
        runCurrent()
        assertNull("turning it on again brings nothing old back", manager.currentInstruction.value)
        listener.onPosted(maps) { null }
        runCurrent()
        assertEquals("Main Street", manager.currentInstruction.value?.title)
    }

    @Test
    fun `turning it off retires the guidance on the cluster at once`() = runTest {
        val listener = listener(NavModule.provideInterceptGpsNotifications(settings, backgroundScope, bus))
        manager.start(backgroundScope)
        runCurrent()
        listener.onPosted(maps) { null }
        runCurrent()
        assertEquals("Main Street", manager.currentInstruction.value?.title)
        intercept(false)
        runCurrent()
        assertNull(manager.currentInstruction.value)
    }

    @Test
    fun `a listener that starts before the setting is read keeps nothing if it is off`() = runTest {
        intercept(false)
        val flow = NavModule.provideInterceptGpsNotifications(settings, backgroundScope, bus)
        listener(flow).onListenerConnected(sequenceOf(maps))
        runCurrent()
        manager.start(backgroundScope)
        runCurrent()
        assertNull(manager.currentInstruction.value)
    }

    @Test
    fun `what was forgotten does not come back when it is on again and the listener reconnects`() = runTest {
        val flow = NavModule.provideInterceptGpsNotifications(settings, backgroundScope, bus)
        val before = listener(flow)
        manager.start(backgroundScope)
        runCurrent()
        before.onPosted(maps) { null }
        intercept(false)
        runCurrent()
        before.onListenerDisconnected()
        intercept(true)
        runCurrent()

        val after = listener(flow)
        after.onListenerConnected(sequenceOf(maps))
        runCurrent()
        assertNull("the same notification, still in the shade", manager.currentInstruction.value)
        after.onListenerDisconnected()
        after.onListenerConnected(sequenceOf(maps))
        runCurrent()
        assertNull("nor the second time", manager.currentInstruction.value)

        after.onListenerDisconnected()
        val fresh = maps.copy(postTimeMillis = System.currentTimeMillis() + 1_000)
        after.onListenerConnected(sequenceOf(fresh))
        runCurrent()
        assertEquals("posted since", "Main Street", manager.currentInstruction.value?.title)
    }

    @Test
    fun `a notification being read while it goes off and on is forgotten too`() = runTest {
        val listener = listener(NavModule.provideInterceptGpsNotifications(settings, backgroundScope, bus))
        manager.start(backgroundScope)
        runCurrent()
        val toggle: () -> com.opensab.domain.nav.ArrowBits? = {
            bus.setAccepting(false)
            bus.setAccepting(true)
            null
        }
        listener.onPosted(maps, toggle)
        runCurrent()
        assertNull("just posted", manager.currentInstruction.value)
        listener.onListenerConnected(sequenceOf(maps.copy(postTimeMillis = System.currentTimeMillis() + 60_000))) { toggle() }
        runCurrent()
        assertNull("being restored", manager.currentInstruction.value)
        listener.onPosted(maps) { null }
        runCurrent()
        assertEquals("Main Street", manager.currentInstruction.value?.title)
    }
}

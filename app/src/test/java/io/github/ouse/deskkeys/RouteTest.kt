package io.github.ouse.deskkeys

import android.os.Binder
import android.provider.Settings
import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RouteTest {
    @Test fun removingSettingsTaskEndsRecordingWithoutDisablingShortcuts() {
        val service = Robolectric.buildService(DeskKeyService::class.java).get()
        val prefs = DeskState.prefs(service)
        prefs.edit().putBoolean("recording", true).putBoolean("desktop_enabled", true).apply()
        service.onTaskRemoved(null)
        assertFalse(prefs.getBoolean("recording", true))
        assertTrue(prefs.getBoolean("desktop_enabled", false))
        Settings.System.putInt(service.contentResolver, "zui_ov_desktop_mode", 1)
        val filter = DeskKeyService::class.java.getDeclaredMethod("onKeyEvent", KeyEvent::class.java)
        filter.isAccessible = true
        assertTrue(filter.invoke(service, KeyEvent(1, 2, 0, KeyEvent.KEYCODE_D, 0, KeyEvent.META_META_ON)) as Boolean)
    }

    @Test fun configuredShortcutsYieldOnlyInRemoteMode() {
        val route = RouteState<String>()
        route.update("a", 1, 0, setOf(42))
        assertFalse(route.snapshot.blocks(42))
        assertTrue(route.snapshot.blocks(41))
        route.update("a", 2, 0, setOf(42))
        assertTrue(route.snapshot.blocks(42))
        route.release("a")
        assertFalse(route.snapshot.blocks(41))
    }

    @Test fun obsoleteWindowCannotClearNewFocus() {
        val route = RouteState<String>()
        route.update("first", 1, 0)
        val old = route.snapshot
        route.update("second", 1, 0)
        assertFalse(route.release("first"))
        assertNotSame(old, route.snapshot)
        assertTrue(route.snapshot.remote)
        assertTrue(route.release("second"))
        assertFalse(route.snapshot.remote)
    }

    @Test fun remoteWinDAndScreenshotYieldUntilModifiersReleased() {
        val service = Robolectric.buildService(DeskKeyService::class.java).get()
        Settings.System.putInt(service.contentResolver, "zui_ov_desktop_mode", 1)
        val filter = DeskKeyService::class.java.getDeclaredMethod("onKeyEvent", KeyEvent::class.java)
        filter.isAccessible = true
        fun key(code: Int, action: Int = 0, mask: Int = KeyEvent.META_META_ON) =
            filter.invoke(service, KeyEvent(1, 2, action, code, 0, mask)) as Boolean
        val token = Binder()
        val route = RouteService.route
        try {
            route.update(token, 1, 0)
            assertFalse(key(KeyEvent.KEYCODE_META_LEFT))
            assertFalse(key(KeyEvent.KEYCODE_D))
            assertFalse(key(KeyEvent.KEYCODE_D, 1))
            assertFalse(key(KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON))
            route.update(token, 0, 0)
            assertFalse(key(KeyEvent.KEYCODE_D))
            key(KeyEvent.KEYCODE_META_LEFT, 1)
            key(KeyEvent.KEYCODE_META_LEFT)
            assertTrue(key(KeyEvent.KEYCODE_D))
            route.update(token, 2, 0)
            assertTrue(key(KeyEvent.KEYCODE_D, 1))
            assertFalse(key(KeyEvent.KEYCODE_D))
        } finally { route.release(token) }
    }
}

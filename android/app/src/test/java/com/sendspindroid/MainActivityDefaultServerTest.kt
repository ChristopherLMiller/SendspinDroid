package com.sendspindroid

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import com.sendspindroid.model.AppConnectionState
import com.sendspindroid.model.LocalConnection
import com.sendspindroid.model.UnifiedServer
import com.sendspindroid.playback.PlaybackService
import com.sendspindroid.ui.main.MainActivityViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** With a default server the app opens on the player, not on the server list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityDefaultServerTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val server = UnifiedServer(
        id = "default-test", name = "Home", local = LocalConnection("10.0.0.9:8927"),
    )

    @Before
    fun setUp() {
        // Refused, so the bind fails as for a missing service: see MainActivityRecreateTest
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        app.getSharedPreferences("sendspindroid_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("onboarding_shown", true).commit()
        UnifiedServerRepository.initialize(app)
        UnifiedServerRepository.saveServer(server)
    }

    @After
    fun tearDown() {
        UnifiedServerRepository.deleteServer(server.id)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun state(activity: ActivityController<MainActivity>) =
        ViewModelProvider(activity.get())[MainActivityViewModel::class.java].connectionState.value

    private fun extras(activity: MainActivity, state: String, attempt: Int = 1) {
        MainActivity::class.java.getDeclaredMethod("processSessionExtras", Bundle::class.java)
            .apply { isAccessible = true }
            .invoke(activity, Bundle().apply {
                putString(PlaybackService.EXTRA_CONNECTION_STATE, state)
                putString(PlaybackService.EXTRA_SERVER_NAME, "Home")
                putInt(PlaybackService.EXTRA_RECONNECT_ATTEMPT, attempt)
            })
    }

    private fun open(savedState: Bundle? = null) =
        Robolectric.buildActivity(MainActivity::class.java).create(savedState)

    @Test
    fun `without a default server the app opens on the list`() {
        assertEquals(AppConnectionState.ServerList, state(open()))
    }

    @Test
    fun `with a default server the app opens on the player and stays there`() {
        UnifiedServerRepository.setDefaultServer(server.id)

        val activity = open()
        val connecting = AppConnectionState.Connecting("Home", server.id)
        assertEquals(connecting, state(activity))

        // Where the service starts from, before it has taken the command
        extras(activity.get(), PlaybackService.STATE_DISCONNECTED)
        assertEquals(connecting, state(activity))
        extras(activity.get(), PlaybackService.STATE_RECONNECTING, attempt = 1)
        assertEquals(connecting, state(activity))

        // The server is not up yet: still the player
        extras(activity.get(), PlaybackService.STATE_RECONNECTING, attempt = 2)
        assertTrue(state(activity) is AppConnectionState.Reconnecting)
        extras(activity.get(), PlaybackService.STATE_CONNECTED)
        assertTrue(state(activity) is AppConnectionState.Connected)
        extras(activity.get(), PlaybackService.STATE_DISCONNECTED)
        assertEquals(AppConnectionState.ServerList, state(activity))
    }

    @Test
    fun `recreated after Switch Server the app stays on the list`() {
        UnifiedServerRepository.setDefaultServer(server.id)

        val activity = open(Bundle().apply { putBoolean("manually_disconnected", true) })

        assertEquals(AppConnectionState.ServerList, state(activity))
    }
}

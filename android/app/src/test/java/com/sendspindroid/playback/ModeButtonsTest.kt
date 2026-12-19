package com.sendspindroid.playback

import android.content.Context
import android.os.Bundle
import android.os.Process
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.preference.PreferenceManager
import com.sendspindroid.UnifiedServerRepository
import com.sendspindroid.UserSettings
import com.sendspindroid.sendspin.SendSpin
import com.sendspindroid.sendspin.protocol.ControllerState
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/** The shuffle and repeat buttons offered to Android Auto follow the server's controller state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModeButtonsTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private var created: ServiceController<PlaybackService>? = null
    private val all = listOf("shuffle", "unshuffle", "repeat_off", "repeat_all", "repeat_one")

    @Before
    fun setUp() {
        UserSettings.resetForTesting()
        UserSettings.initializeForTesting(
            PreferenceManager.getDefaultSharedPreferences(context),
            context.getSharedPreferences("sensitive", Context.MODE_PRIVATE),
        )
        mockkObject(UnifiedServerRepository)
        every { UnifiedServerRepository.initialize(any()) } just runs
        every { UnifiedServerRepository.getDefaultServer() } returns null
    }

    @After
    fun tearDown() {
        created?.destroy()
        unmockkAll()
        UserSettings.resetForTesting()
    }

    private fun icons(state: ControllerState?) = ModeButtons.build(context, state).map { it.icon }

    @Test
    fun `the buttons show the server's modes`() {
        assertEquals(
            listOf(CommandButton.ICON_SHUFFLE_OFF, CommandButton.ICON_REPEAT_OFF),
            icons(ControllerState(all, repeat = "off", shuffle = false)),
        )
        assertEquals(
            listOf(CommandButton.ICON_SHUFFLE_ON, CommandButton.ICON_REPEAT_ALL),
            icons(ControllerState(all, repeat = "all", shuffle = true)),
        )
        assertEquals(
            CommandButton.ICON_REPEAT_ONE,
            icons(ControllerState(all, repeat = "one", shuffle = true)).last(),
        )
    }

    @Test
    fun `no buttons without a server that takes the commands`() {
        assertTrue(icons(null).isEmpty())
        assertTrue(icons(ControllerState(listOf("play", "pause"), repeat = "off", shuffle = false)).isEmpty())
    }

    @Test
    fun `repeat goes off, all, one and skips what the server does not take`() {
        assertEquals("all", ModeButtons.nextRepeat(ControllerState(all, repeat = "off")))
        assertEquals("one", ModeButtons.nextRepeat(ControllerState(all, repeat = "all")))
        assertEquals("off", ModeButtons.nextRepeat(ControllerState(all, repeat = "one")))
        val noAll = all - "repeat_all"
        assertEquals("one", ModeButtons.nextRepeat(ControllerState(noAll, repeat = "off")))
        assertNull(ModeButtons.nextRepeat(ControllerState(listOf("repeat_off"), repeat = "off")))
    }

    @Test
    fun `another app's controller is offered the commands, and a press reaches the server`() {
        val service = Robolectric.buildService(PlaybackService::class.java).create().also { created = it }.get()
        val client = mockk<SendSpin>(relaxed = true) {
            every { controllerState } returns
                MutableStateFlow(ControllerState(all, repeat = "all", shuffle = true))
        }
        PlaybackService::class.java.getDeclaredField("sendSpinClient")
            .apply { isAccessible = true }.set(service, client)
        val auto = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.example.auto", 0, Process.myUid() + 1, 0, 0, false, Bundle.EMPTY, true,
        )
        val session = service.onGetSession(auto)!!
        val callback = service.LibraryCallback()
        val shuffle = SessionCommand(PlaybackService.COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY)
        val repeat = SessionCommand(PlaybackService.COMMAND_CYCLE_REPEAT, Bundle.EMPTY)

        val offered = callback.onConnect(session, auto).availableSessionCommands
        assertTrue(offered.contains(shuffle) && offered.contains(repeat))

        callback.onCustomCommand(session, auto, shuffle, Bundle.EMPTY).get()
        callback.onCustomCommand(session, auto, repeat, Bundle.EMPTY).get()

        verify(exactly = 1) { client.setShuffle(false) }
        verify(exactly = 1) { client.setRepeatMode("one") }
    }
}

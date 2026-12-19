package com.sendspindroid.ui.compose

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.sendspindroid.model.AppConnectionState
import com.sendspindroid.playback.PlaybackService
import com.sendspindroid.sendspin.protocol.ControllerState
import com.sendspindroid.ui.adaptive.FormFactor
import com.sendspindroid.ui.adaptive.LocalFormFactor
import com.sendspindroid.ui.main.MainActivityViewModel
import com.sendspindroid.ui.main.NowPlayingScreen
import com.sendspindroid.ui.main.PlaybackState
import com.sendspindroid.ui.theme.SendSpinTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Now Playing's shuffle and repeat buttons, in each layout, follow the server's controller state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NowPlayingPlayModesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val commands = listOf("shuffle", "unshuffle", "repeat_off", "repeat_all", "repeat_one")
    private var shuffleClicks = 0
    private var repeatClicks = 0

    @Suppress("UNCHECKED_CAST")
    private val state = PlaybackService::class.java.getDeclaredField("_controllerState")
        .apply { isAccessible = true }.get(null) as MutableStateFlow<ControllerState?>

    @After
    fun tearDown() {
        state.value = null
    }

    private fun show(formFactor: FormFactor) {
        val viewModel = MainActivityViewModel(ApplicationProvider.getApplicationContext<Application>())
        viewModel.updateConnectionState(AppConnectionState.Connected("Kitchen", "192.168.1.4:8927"))
        viewModel.updatePlaybackState(true, PlaybackState.READY)
        viewModel.updateMetadata("Song", "Artist", "Album", null, null)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalFormFactor provides formFactor) {
                SendSpinTheme {
                    NowPlayingScreen(
                        viewModel = viewModel,
                        onPreviousClick = {},
                        onPlayPauseClick = {},
                        onNextClick = {},
                        onSwitchGroupClick = {},
                        onShuffleClick = { shuffleClicks++ },
                        onRepeatClick = { repeatClicks++ },
                        onVolumeChange = {},
                        onMuteToggle = {},
                        onSeek = {},
                        onOpenPairingClick = {},
                        onAllowPairingClick = {},
                    )
                }
            }
        }
    }

    private fun node(description: String) = composeTestRule.onNodeWithContentDescription(description)

    /** Both buttons are there at [size] across, inside the screen's width, and can be pressed. */
    private fun assertButtonsWork(formFactor: FormFactor, size: Int, scrolls: Boolean = true) {
        state.value = ControllerState(commands, repeat = "off", shuffle = false)
        show(formFactor)
        val root = composeTestRule.onRoot().getUnclippedBoundsInRoot()
        for (name in listOf("Shuffle: off", "Repeat: off", "Switch to next playback group")) {
            if (scrolls) node(name).performScrollTo()
            node(name).assertIsDisplayed()
            val b = node(name).getUnclippedBoundsInRoot()
            assertEquals("$name is not squeezed", size.toFloat(), (b.right - b.left).value, 0.5f)
            assertTrue("$name is inside the width", b.left >= 0.dp && b.right <= root.right)
        }
        node("Shuffle: off").performClick()
        node("Repeat: off").performClick()
        assertEquals(1 to 1, shuffleClicks to repeatClicks)
    }

    @Test
    @Config(qualifiers = "w360dp-h700dp-port")
    fun `phone`() = assertButtonsWork(FormFactor.PHONE, 48)

    @Test
    @Config(qualifiers = "w993dp-h330dp-land")
    fun `phone on its side`() = assertButtonsWork(FormFactor.TABLET_10, 48)

    @Test
    @Config(qualifiers = "w535dp-h425dp-land")
    fun `square window too narrow for one row`() = assertButtonsWork(FormFactor.PHONE, 48)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun `tv`() = assertButtonsWork(FormFactor.TV, 64, scrolls = false)

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port")
    fun `head unit`() = assertButtonsWork(FormFactor.HEADUNIT, 54, scrolls = false)

    @Test
    @Config(qualifiers = "w411dp-h800dp-port")
    fun `narrow head unit`() = assertButtonsWork(FormFactor.HEADUNIT, 54, scrolls = false)

    @Test
    @Config(qualifiers = "w411dp-h760dp-port")
    fun `the buttons follow the server and go when it offers neither`() {
        state.value = ControllerState(commands, repeat = "all", shuffle = true)
        show(FormFactor.PHONE)
        node("Shuffle: on").assertExists()
        node("Repeat: all").assertExists()

        state.value = ControllerState(commands, repeat = "one", shuffle = false)
        node("Shuffle: off").assertExists()
        node("Repeat: one").assertExists()

        state.value = ControllerState(listOf("play", "pause"), repeat = "one", shuffle = false)
        node("Shuffle: off").assertDoesNotExist()
        node("Repeat: one").assertDoesNotExist()
    }
}

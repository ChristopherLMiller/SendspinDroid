package com.sendspindroid.ui.compose

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.sendspindroid.ui.main.components.rememberBatterySaver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The visualizer goes by Battery Saver, also when that changes while it shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MilkdropBatterySaverTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setBatterySaver(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(on)
        context.sendBroadcast(
            Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).setPackage(context.packageName)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        composeTestRule.waitForIdle()
    }

    @Test
    fun followsBatterySaver() {
        var saving: Boolean? = null
        composeTestRule.setContent { saving = rememberBatterySaver() }
        composeTestRule.waitForIdle()
        assertEquals(false, saving)

        setBatterySaver(true)
        assertEquals(true, saving)

        setBatterySaver(false)
        assertEquals(false, saving)
    }
}

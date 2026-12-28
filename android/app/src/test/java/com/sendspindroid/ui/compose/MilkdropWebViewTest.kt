package com.sendspindroid.ui.compose

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.test.core.app.ApplicationProvider
import com.sendspindroid.ui.main.components.MilkdropWebView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MilkdropWebViewTest {

    /** With wrap_content a WebView lays its page out 0 high, and nothing shows. */
    @Test
    fun fillsItsParent() {
        val view = MilkdropWebView(ApplicationProvider.getApplicationContext()) {}

        assertEquals(MATCH_PARENT, view.layoutParams.width)
        assertEquals(MATCH_PARENT, view.layoutParams.height)
    }
}

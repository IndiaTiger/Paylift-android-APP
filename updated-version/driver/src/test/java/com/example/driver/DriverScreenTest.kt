package com.example.driver

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.api.dto.PilotProfileDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DriverScreenTest {
    @get:Rule val compose = createComposeRule()

    private val profile = PilotProfileDto("p", "Ravi", 0.0, 3, listOf("cab_mini"), "Dzire", "White", "UK07", "OFFLINE")

    @Test
    fun `simulated codes are labelled as simulated`() {
        compose.setContent { DriverScreen(DriverState(false, otp = OtpStep("+91", "r", "123456")), DriverCallbacks()) }
        compose.onNodeWithTag("simulated_otp").assertTextContains("no SMS was sent", substring = true)
    }

    @Test
    fun `home shows availability, asks to change it, and warns when out of date`() {
        var requested: Boolean? = null
        compose.setContent {
            DriverScreen(DriverState(true, profile = profile, stale = true), DriverCallbacks(setOnline = { requested = it }))
        }
        compose.onNodeWithText("You're offline.").assertIsDisplayed()
        compose.onNodeWithText("out of date", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("toggle_online").performScrollTo().performClick()
        assertEquals(true, requested)
    }

    @Test
    fun `buttons are disabled while an action is running`() {
        compose.setContent { DriverScreen(DriverState(true, profile = profile, busy = true), DriverCallbacks()) }
        compose.onNodeWithTag("toggle_online").assertIsNotEnabled()
    }

    @Test
    fun `each status offers only its own next step`() {
        assertEquals(DriverAction.ACCEPT, DriverAction.next("ASSIGNED"))
        assertEquals(DriverAction.COMPLETE, DriverAction.next("IN_PROGRESS"))
        assertNull("the passenger's code comes first", DriverAction.next("ARRIVED"))
        assertNull(DriverAction.next("COMPLETED"))
        assertNull(DriverAction.next(null))
    }
}

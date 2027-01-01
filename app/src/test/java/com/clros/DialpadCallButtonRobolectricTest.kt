package com.clros

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.clros.data.DualSimCallButtonStyle
import com.clros.sip.AppCallingMode
import com.clros.sip.SipAccountConfig
import com.clros.telecom.TelecomSimInfo
import com.clros.ui.components.DialpadSheet
import com.clros.ui.theme.CLrosSipTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class DialpadCallButtonRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val dualSims = listOf(
        TelecomSimInfo(slotIndex = 1, subscriptionId = -1, displayName = "SIM 1", carrierName = "SIM 1"),
        TelecomSimInfo(slotIndex = 2, subscriptionId = -2, displayName = "SIM 2", carrierName = "SIM 2")
    )

    private val sipAccounts = listOf(
        SipAccountConfig(
            id = "acc-1",
            displayName = "SIP Line",
            username = "1001",
            password = "secret",
            serverDomain = "sip.example.com"
        )
    )

    @Test
    fun dualSimWithSipShowsThreeWaySplitPillWithoutScrolling() {
        var calledAccount = -1
        var calledSimSlot = -1

        composeRule.setContent {
            CLrosSipTheme {
                DialpadSheet(
                    callingMode = AppCallingMode.DEFAULT_DIALER_PLUS_SIP,
                    dialedNumber = "01712345678",
                    activeSims = dualSims,
                    accounts = sipAccounts,
                    showSipSwipeHint = false,
                    onDismissSipSwipeHint = {},
                    onDigitPress = {},
                    onBackspace = {},
                    onClearAll = {},
                    onCallWithSim = { sim -> calledSimSlot = sim?.slotIndex ?: -1 },
                    onCallWithAccount = { calledAccount = it },
                    onAddSipAccountClick = {},
                    onCollapseClick = {},
                    onSaveNumberClick = {},
                    dualSimCallButtonStyle = DualSimCallButtonStyle.SWIPE_UP_FOR_SIP,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dialpad_split_three_way_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("dialpad_sim_call_1").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("dialpad_sim_call_2").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("dialpad_call_account_1").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("swipeable_call_pill").assertDoesNotExist()

        assertEquals(2, calledSimSlot)
        assertEquals(0, calledAccount)
    }

    @Test
    fun dualSimUnifiedStyleStillUsesSingleUnifiedButton() {
        composeRule.setContent {
            CLrosSipTheme {
                DialpadSheet(
                    callingMode = AppCallingMode.DEFAULT_DIALER_PLUS_SIP,
                    dialedNumber = "01712345678",
                    activeSims = dualSims,
                    accounts = sipAccounts,
                    showSipSwipeHint = false,
                    onDismissSipSwipeHint = {},
                    onDigitPress = {},
                    onBackspace = {},
                    onClearAll = {},
                    onCallWithSim = {},
                    onCallWithAccount = {},
                    onAddSipAccountClick = {},
                    onCollapseClick = {},
                    onSaveNumberClick = {},
                    dualSimCallButtonStyle = DualSimCallButtonStyle.UNIFIED_BUTTON,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dialpad_unified_call_button").assertIsDisplayed()
        composeRule.onNodeWithTag("dialpad_split_three_way_pill").assertDoesNotExist()
    }
}

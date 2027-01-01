package com.clros

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clros.data.SecureSessionStore
import com.clros.sip.SipAccountConfig
import com.clros.telecom.MissedCallNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class StartupReproTest {

    @Test
    fun realApplicationStarts() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNotNull(app)
        assertTrue(app is CLrosSipApplication)
    }

    @Test
    fun mainActivityStartsOnFreshInstall() {
        ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse("MainActivity should not finish immediately", activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun mainActivityStartsInDefaultDialerModeWithoutKeystore() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Simulates devices where AndroidKeyStore/EncryptedSharedPreferences is unavailable:
        // SecureSessionStore transparently uses its private fallback preferences.
        app.getSharedPreferences("clros_sip_secure_session_fallback", Context.MODE_PRIVATE)
            .edit()
            .putString("pref_calling_mode_v1", "DEFAULT_DIALER_PLUS_SIP")
            .commit()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse("MainActivity should not finish immediately", activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun mainActivityStartsWithSavedSipAccount() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        SecureSessionStore(app).saveAccounts(
            listOf(
                SipAccountConfig(
                    id = "acc-1",
                    displayName = "Test Line",
                    username = "1001",
                    password = "secret",
                    serverDomain = "sip.example.com"
                )
            ),
            rememberMe = true
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse("MainActivity should not finish immediately", activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun missedCallNotifierFallsBackWhenKeystoreUnavailable() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(0, MissedCallNotifier.getUnreadMissedCount(app))
        val tag = MissedCallNotifier.signInternalAction(
            context = app,
            action = MissedCallNotifier.ACTION_CALLBACK_SIP,
            number = "01700000000",
            sipSlot = 1
        )
        assertTrue(tag.length == 64)
        assertTrue(
            MissedCallNotifier.verifyInternalAction(
                context = app,
                action = MissedCallNotifier.ACTION_CALLBACK_SIP,
                number = "01700000000",
                sipSlot = 1,
                providedTag = tag
            )
        )
        MissedCallNotifier.clearAllMissedNotifications(app)
        assertEquals(0, MissedCallNotifier.getUnreadMissedCount(app))
    }
}

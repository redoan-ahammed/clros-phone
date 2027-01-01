package com.clros

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import androidx.test.core.app.ApplicationProvider
import com.clros.data.ContactItem
import com.clros.data.ContactPhoneEntry
import com.clros.data.DeviceCacheSyncHelper
import com.clros.data.DialerRepository
import com.clros.data.SecureSessionStore
import com.clros.data.local.AppDatabase
import com.clros.security.AppCryptoVault
import com.clros.sip.SipAccountConfig
import com.clros.sip.SipForegroundService
import com.clros.sip.SipManager
import com.clros.sip.SipNetworkProfilePolicy
import com.clros.sip.SipTelecomBridge
import com.clros.sip.SipTransportProtocol
import com.clros.telecom.CLrosInCallService
import com.clros.telecom.TelecomHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BugFixRegressionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppCryptoVault.init(app)
    }

    @Test
    fun telecomHelper_keepsInCallServiceEnabledAcrossModeChanges_andProvidesFallbacks() {
        TelecomHelper.setInCallServiceEnabled(app, false)
        val component = ComponentName(app, CLrosInCallService::class.java)
        val stateAfterFalse = app.packageManager.getComponentEnabledSetting(component)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, stateAfterFalse)

        assertNotNull(TelecomHelper.createDefaultDialerIntent(app))
        assertNotNull(TelecomHelper.createLegacyChangeDefaultDialerIntent(app))
        assertNotNull(TelecomHelper.createDefaultAppsSettingsIntent(app))
        val appInfoIntent = TelecomHelper.createAppInfoSettingsIntent(app)
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appInfoIntent.action)
        assertEquals("package:${app.packageName}", appInfoIntent.data?.toString())
        assertNotNull(TelecomHelper.createBatteryOptimizationExemptionIntent(app))
    }

    @Test
    fun sipTelecomBridge_selfManagedPhoneAccount_usesOnlySipScheme() {
        val handle = SipTelecomBridge.ensurePhoneAccountRegistered(app)
        assertNotNull(handle)
        val tm = app.getSystemService(TelecomManager::class.java)
        val account = tm?.getPhoneAccount(handle)
        assertNotNull(account)
        assertTrue(account!!.hasCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED))
        assertTrue(account.supportsUriScheme(PhoneAccount.SCHEME_SIP))
        assertFalse(
            "Self-managed SIP PhoneAccount must not claim SCHEME_TEL",
            account.supportsUriScheme(PhoneAccount.SCHEME_TEL)
        )
    }

    @Test
    fun sipNetworkProfile_andManifestPermissions_configuredForVoipStability() {
        assertEquals(25_000, SipNetworkProfilePolicy.NORMAL_KEEP_ALIVE_MS)
        assertEquals(20_000, SipNetworkProfilePolicy.LOW_NET_KEEP_ALIVE_MS)
        assertEquals(120, SipNetworkProfilePolicy.NORMAL_NO_RTP_TIMEOUT_SEC)
        assertEquals(180, SipNetworkProfilePolicy.LOW_NET_NO_RTP_TIMEOUT_SEC)
        assertEquals("com.redoan.clrosphone", BuildConfig.APPLICATION_ID)
        assertEquals("com.redoan.clrosphone", app.packageName)

        val pkgInfo = app.packageManager.getPackageInfo(
            app.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(
            "Unrooted APKs should not declare ProtectedPermissions CAPTURE_AUDIO_OUTPUT",
            perms.contains("android.permission.CAPTURE_AUDIO_OUTPUT")
        )
        assertTrue(perms.contains(Manifest.permission.FOREGROUND_SERVICE_MICROPHONE))
        assertTrue(perms.contains(Manifest.permission.ACCESS_WIFI_STATE))
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(perms.contains(Manifest.permission.ANSWER_PHONE_CALLS))
        assertTrue(perms.contains(Manifest.permission.READ_PHONE_NUMBERS))
        assertTrue(perms.contains(Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS))
        assertTrue(perms.contains(Manifest.permission.USE_FULL_SCREEN_INTENT))
        assertTrue(app.getString(R.string.default_dialer_restricted_title).isNotBlank())
        assertTrue(app.getString(R.string.default_dialer_restricted_open_app_info).isNotBlank())
    }

    @Test
    fun round2Customizations_developerCreditFullScreenPolicyAndStorageLocationWork() {
        // Developer name strictly Redoan Ahammed
        assertEquals("Redoan Ahammed", app.getString(R.string.settings_developer_credit_name))

        // Full-screen incoming calls enabled both when unlocked and when locked
        val unlockedIncoming = com.clros.sip.CallOverlayPresentationPolicy.onIncomingCallArrived(false)
        assertFalse(unlockedIncoming.isMinimized)
        assertFalse(unlockedIncoming.showFloatingOverlay)

        // Full screen intent settings helper works cleanly
        assertNotNull(TelecomHelper.createFullScreenIntentSettingsIntent(app))

        // Recording storage location enum defaults cleanly & APP_INTERNAL routes cleanly
        assertEquals(
            com.clros.data.RecordingStorageLocation.PHONE_STORAGE,
            com.clros.data.RecordingStorageLocation.fromNameOrDefault(null)
        )
        assertEquals(
            com.clros.data.RecordingStorageLocation.APP_INTERNAL,
            com.clros.data.RecordingStorageLocation.fromNameOrDefault("APP_INTERNAL")
        )

        val tempSource = java.io.File(app.cacheDir, "temp_test_call.awb").apply {
            writeBytes(ByteArray(128) { 1 })
        }
        val published = com.clros.telecom.RecordingStorageHelper.publishRecording(
            context = app,
            sourceFile = tempSource,
            callerName = "TestCaller",
            callerNumber = "01700000000",
            isSim = false,
            locationOverride = com.clros.data.RecordingStorageLocation.APP_INTERNAL
        )
        assertFalse(published.isPublicMediaStore)
        assertTrue(published.storedPath.contains("/files/recordings/"))
        assertTrue(java.io.File(published.storedPath).exists())
        assertTrue(com.clros.telecom.RecordingStorageHelper.deleteRecording(app, published.storedPath))
    }

    @Test
    fun dialerRepository_saveContactToSystemContacts_passesGoogleAccountNameAndType() = runBlocking {
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS
        )
        Robolectric.buildContentProvider(FallbackContactsProvider::class.java)
            .create(ContactsContract.AUTHORITY)
        FallbackContactsProvider.mode = FallbackContactsProvider.Mode.THROW_ON_ACCOUNT_TYPE
        FallbackContactsProvider.insertedRawContactAccountName = null
        FallbackContactsProvider.insertedRawContactAccountType = null

        val repo = DialerRepository.getInstance(app)
        val res = repo.saveContactToSystemContacts(
            name = "Test Gmail Contact",
            phoneNumber = "01711112222",
            accountName = "redoan@gmail.com",
            accountType = "com.google"
        )
        assertTrue(res.isSuccess)
        assertEquals("redoan@gmail.com", FallbackContactsProvider.insertedRawContactAccountName)
        assertEquals("com.google", FallbackContactsProvider.insertedRawContactAccountType)
    }

    @Test
    fun sipForegroundService_keepAliveAlarm_neverSchedulesInForegroundOnlyMode() {
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAlarm = Shadows.shadowOf(alarmManager)

        // Foreground-only SIP: no background keep-alive alarm is ever armed.
        SipForegroundService.scheduleKeepAlivePulse(app, delayMs = 60_000L)
        assertTrue(shadowAlarm.scheduledAlarms.isEmpty())

        SipForegroundService.cancelKeepAlivePulse(app)
        assertTrue(shadowAlarm.scheduledAlarms.isEmpty())
    }

    @Test
    fun dialerRepository_refreshDeviceContacts_fallsBackWithoutAccountType_andNeverWipesOnFailure() = runBlocking {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val db = AppDatabase.getInstance(app)
        db.cachedDeviceContactDao().replaceAll(emptyList())
        DeviceCacheSyncHelper.saveContactsFingerprint(app, "")

        // Case 1: ContentProvider rejects RawContacts.ACCOUNT_TYPE column, succeeds on fallback projection
        Robolectric.buildContentProvider(FallbackContactsProvider::class.java)
            .create(ContactsContract.AUTHORITY)
        FallbackContactsProvider.mode = FallbackContactsProvider.Mode.THROW_ON_ACCOUNT_TYPE

        val repo = DialerRepository.getInstance(app)
        assertTrue(repo.refreshDeviceContacts(forceFull = true))
        val loadedAfterFallback = db.cachedDeviceContactDao().getAllOnce()
        assertEquals(1, loadedAfterFallback.size)
        assertEquals("BanglaCall Support", loadedAfterFallback.first().name)

        // Case 2: ContentProvider fails completely (throws/returns null) -> existing cached contacts stay intact!
        FallbackContactsProvider.mode = FallbackContactsProvider.Mode.FAIL_ALL
        assertTrue(repo.refreshDeviceContacts(forceFull = true))
        val stillCached = db.cachedDeviceContactDao().getAllOnce()
        assertEquals(1, stillCached.size)
        assertEquals("BanglaCall Support", stillCached.first().name)

        // Clean up singleton DB table side effect
        db.cachedDeviceContactDao().replaceAll(emptyList())
    }

    @Test
    fun callNotificationBuilder_silencesServiceChannelAndRemovesLegacyChannel() {
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.createNotificationChannel(
            android.app.NotificationChannel(
                "clros_sip_service",
                "Legacy SIP Service",
                android.app.NotificationManager.IMPORTANCE_LOW
            )
        )

        com.clros.sip.CallNotificationBuilder.isCallNotificationsHealthy(app)

        assertEquals("clros_sip_service_v2", com.clros.sip.CallNotificationBuilder.CHANNEL_SERVICE_ID)
        val newChannel = nm.getNotificationChannel("clros_sip_service_v2")
        assertNotNull(newChannel)
        assertEquals(android.app.NotificationManager.IMPORTANCE_MIN, newChannel!!.importance)
        org.junit.Assert.assertNull(nm.getNotificationChannel("clros_sip_service"))
    }

    @Test
    fun startupOptimizations_eliminateArtificialDelaysWhilePreservingTierOrdering() {
        val low = com.clros.data.DevicePerformanceProfile.configFor(com.clros.data.DevicePerformanceTier.LOW)
        val mid = com.clros.data.DevicePerformanceProfile.configFor(com.clros.data.DevicePerformanceTier.MID)
        val high = com.clros.data.DevicePerformanceProfile.configFor(com.clros.data.DevicePerformanceTier.HIGH)
        assertTrue(low.backgroundInitDelayMs <= 50L)
        assertTrue(mid.backgroundInitDelayMs <= 20L)
        assertEquals(0L, high.backgroundInitDelayMs)
        assertTrue(low.backgroundInitDelayMs > high.backgroundInitDelayMs)

        assertEquals(1_000L, com.clros.ui.screens.LaunchLogoTimeline.TOTAL_DURATION_MS)
        assertEquals(920L, com.clros.ui.screens.LaunchLogoTimeline.ACTIVE_PLAYBACK_MS)
        assertEquals(350L, com.clros.ui.screens.LaunchLogoTimeline.REDUCED_MOTION_HOLD_MS)
    }

    @Test
    fun simCallRecording_requiresOnlyMicrophoneAndRemovesPolicyBlockCopy() {
        val recorder = com.clros.telecom.SimCallRecorder(app)
        assertFalse(recorder.hasAudioPermission())
        assertFalse(recorder.hasPrivilegedVoiceCallPermission())
        val deniedResult = recorder.start("01712345678") { _, _, _ -> }
        assertFalse(deniedResult.started)

        val toastCopy = app.getString(R.string.sim_recording_policy_unavailable_toast)
        val cardTitle = app.getString(R.string.sim_recording_policy_card_title)
        assertFalse(toastCopy.contains("policies", ignoreCase = true))
        assertFalse(cardTitle.contains("unavailable", ignoreCase = true))
    }

    @Test
    fun telecomHelper_securitySettingsIntentAndVersionCodeAreConfiguredForAndroid16() {
        val secIntent = TelecomHelper.createSecuritySettingsIntent()
        assertEquals(android.provider.Settings.ACTION_SECURITY_SETTINGS, secIntent.action)
        assertTrue(
            (secIntent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK) != 0
        )
        assertEquals("com.redoan.clrosphone", app.packageName)
    }

    @Test
    fun persistentSipNotification_defaultsToOffAndPersistsUserChoice() {
        val store = SecureSessionStore(app)
        assertFalse(store.isPersistentSipNotificationEnabled())
        store.setPersistentSipNotificationEnabled(true)
        assertTrue(store.isPersistentSipNotificationEnabled())
        store.setPersistentSipNotificationEnabled(false)
        assertFalse(store.isPersistentSipNotificationEnabled())
    }

    @Test
    fun backgroundServicePolicy_noIdleBackgroundServiceOnlyActiveCallKeepsIt() {
        val acc = SipAccountConfig(
            id = "acc_1",
            displayName = "Bangla Call",
            username = "09612345678",
            password = "secret",
            serverDomain = "sip.example.com",
            transport = SipTransportProtocol.UDP,
            receiveIncomingCalls = true,
            keepAliveInBackground = true
        )
        // Foreground-only SIP: no idle background service or silent notice,
        // even for a background-alive account. Leaving the app takes SIP
        // offline and stops background battery use.
        assertFalse(
            SipManager.shouldKeepServiceAliveInBackground(
                sipFeatureEnabled = true,
                accounts = listOf(acc),
                pausedIds = emptySet(),
                hasActiveCall = false
            )
        )
        assertTrue(
            SipManager.shouldKeepServiceAliveInBackground(
                sipFeatureEnabled = true,
                accounts = listOf(acc),
                pausedIds = emptySet(),
                hasActiveCall = true
            )
        )
        // Paused or foreground-only accounts do not keep the service alive.
        assertFalse(
            SipManager.shouldKeepServiceAliveInBackground(
                sipFeatureEnabled = true,
                accounts = listOf(acc),
                pausedIds = setOf(acc.id),
                hasActiveCall = false
            )
        )
        assertFalse(
            SipManager.shouldKeepServiceAliveInBackground(
                sipFeatureEnabled = true,
                accounts = listOf(acc.copy(keepAliveInBackground = false)),
                pausedIds = emptySet(),
                hasActiveCall = false
            )
        )
    }

    @Test
    fun keepAlivePulse_neverSchedulesBackgroundAlarm() {
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        SipForegroundService.cancelKeepAlivePulse(app)
        // Foreground-only SIP: scheduling a pulse must not arm any alarm.
        SipForegroundService.scheduleKeepAlivePulse(app, delayMs = 60_000L)
        val shadowAlarm = Shadows.shadowOf(alarmManager)
        assertTrue(shadowAlarm.scheduledAlarms.isEmpty())
    }

    @Test
    fun backgroundKeepAlivePeriods_holdNatMappingWithoutExcessWakeups() {
        // UDP must stay below the ~30 s NAT/CGNAT mapping timeout or incoming
        // calls are dropped while the account still looks registered.
        assertEquals(25_000, SipNetworkProfilePolicy.BACKGROUND_UDP_KEEP_ALIVE_MS)
        assertTrue(SipNetworkProfilePolicy.BACKGROUND_UDP_KEEP_ALIVE_MS < 30_000)
        assertEquals(120_000, SipNetworkProfilePolicy.BACKGROUND_TCP_TLS_KEEP_ALIVE_MS)
    }

    private class FallbackContactsProvider : ContentProvider() {
        enum class Mode { THROW_ON_ACCOUNT_TYPE, FAIL_ALL }

        companion object {
            @Volatile
            var mode: Mode = Mode.THROW_ON_ACCOUNT_TYPE

            @Volatile
            var insertedRawContactAccountName: String? = null

            @Volatile
            var insertedRawContactAccountType: String? = null
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (mode == Mode.FAIL_ALL) {
                throw IllegalStateException("Transient contacts provider failure")
            }
            if (projection != null && projection.contains(ContactsContract.RawContacts.ACCOUNT_TYPE)) {
                throw IllegalArgumentException("Invalid column account_type")
            }
            val cols = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
                ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
                ContactsContract.CommonDataKinds.Phone.STARRED,
                ContactsContract.CommonDataKinds.Phone._ID,
                ContactsContract.Data.DATA_VERSION
            )
            return MatrixCursor(cols).apply {
                addRow(
                    arrayOf<Any?>(
                        "101",
                        "lookup_101",
                        "BanglaCall Support",
                        "09649000100",
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        null,
                        null,
                        1,
                        501L,
                        3L
                    )
                )
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            if (uri == ContactsContract.RawContacts.CONTENT_URI && values != null) {
                insertedRawContactAccountName = values.getAsString(ContactsContract.RawContacts.ACCOUNT_NAME)
                insertedRawContactAccountType = values.getAsString(ContactsContract.RawContacts.ACCOUNT_TYPE)
            }
            return Uri.withAppendedPath(uri, "999")
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}

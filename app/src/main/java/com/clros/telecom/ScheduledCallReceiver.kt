package com.clros.telecom

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.clros.data.DialerRepository
import com.clros.data.SecureSessionStore
import com.clros.security.AppCryptoVault
import com.clros.sip.AppCallingMode
import com.clros.sip.CallOverlayController
import com.clros.sip.OverlayPermissionChecker
import com.clros.sip.SipForegroundService
import com.clros.sip.SipManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives [ScheduledCallReminderManager.ACTION_FIRE_REMINDER] alarms to post high-priority
 * scheduled call notifications with a direct Call Now button, and restores alarms/state after
 * device reboot ([Intent.ACTION_BOOT_COMPLETED]) or APK upgrade ([Intent.ACTION_MY_PACKAGE_REPLACED]),
 * plus executes Doze-safe background SIP keep-alive pulses.
 */
class ScheduledCallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                AppCryptoVault.init(appCtx)
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED -> {
                        ScheduledCallReminderManager.rescheduleAllUpcomingBlocking(appCtx)
                        if (action == Intent.ACTION_MY_PACKAGE_REPLACED || action == Intent.ACTION_BOOT_COMPLETED) {
                            val sessionStore = SecureSessionStore(appCtx)
                            val isSimMode = sessionStore.getCallingMode() == AppCallingMode.DEFAULT_DIALER_PLUS_SIP
                            TelecomHelper.setInCallServiceEnabled(appCtx, isSimMode)
                            val overlayOptIn = sessionStore.isFloatingOverlayEnabled() &&
                                OverlayPermissionChecker.hasVerifiedOverlayPermission(appCtx, forceLiveProbe = false)
                            CallOverlayController.setRuntimeOptIn(overlayOptIn)
                            // The idle background service runs as specialUse, which
                            // Android 15+ still allows from BOOT_COMPLETED (only
                            // phoneCall/microphone types are blocked there), so
                            // SIP registration can be restored after every reboot
                            // without waiting for the user to open the app.
                            runCatching { restoreBackgroundSipIfEnabled(appCtx, sessionStore) }
                        } else if (!SipForegroundService.isServiceRunning) {
                            // Time/timezone changes are also FGS-start exemptions;
                            // use them to revive a background registration that an
                            // OEM battery manager killed.
                            runCatching { restoreBackgroundSipIfEnabled(appCtx, SecureSessionStore(appCtx)) }
                        }
                    }
                    SipForegroundService.ACTION_KEEP_ALIVE_PULSE -> {
                        val sessionStore = SecureSessionStore(appCtx)
                        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                        val activeCaps = cm?.getNetworkCapabilities(cm.activeNetwork)
                        val hasNet = activeCaps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                        val needsBg = com.clros.sip.SipManager.shouldKeepServiceAliveInBackground(
                            sipFeatureEnabled = sessionStore.isSipFeatureEnabled() ||
                                sessionStore.getCallingMode() == AppCallingMode.ONLY_SIP,
                            accounts = sessionStore.getSavedSession()?.accounts.orEmpty(),
                            pausedIds = sessionStore.getPausedSipAccountIds(),
                            hasActiveCall = false
                        )
                        if (needsBg && SipForegroundService.isServiceRunning) {
                            runCatching {
                                if (hasNet) {
                                    SipManager.getInstance(appCtx).performKeepAlivePulse()
                                }
                                SipForegroundService.scheduleKeepAlivePulse(appCtx)
                            }
                        } else if (needsBg) {
                            // Service was killed (OEM battery manager / swipe /
                            // system trim). This pulse is an exact alarm, which is
                            // an exemption from background FGS-start limits, so
                            // restore the session and restart the service here
                            // instead of staying unreachable until the app is
                            // opened manually.
                            runCatching { restoreBackgroundSipIfEnabled(appCtx, sessionStore) }
                            if (!SipForegroundService.isServiceRunning) {
                                SipForegroundService.scheduleKeepAlivePulse(appCtx)
                            }
                        } else {
                            SipForegroundService.cancelKeepAlivePulse(appCtx)
                        }
                    }
                    ScheduledCallReminderManager.ACTION_FIRE_REMINDER -> {
                        val scheduleId = intent.getLongExtra(
                            ScheduledCallReminderManager.EXTRA_SCHEDULE_ID,
                            -1L
                        )
                        val offsetMinutes = intent.getIntExtra(
                            ScheduledCallReminderManager.EXTRA_OFFSET_MINUTES,
                            0
                        )
                        if (scheduleId > 0L) {
                            val repo = DialerRepository.getInstance(appCtx)
                            val item = repo.getScheduledCallById(scheduleId)
                            if (item != null && !item.isCompleted) {
                                ScheduledCallReminderManager.showReminderNotification(
                                    context = appCtx,
                                    item = item,
                                    offsetMinutes = offsetMinutes
                                )
                            }
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun restoreBackgroundSipIfEnabled(
        appCtx: Context,
        sessionStore: SecureSessionStore
    ) {
        val mode = sessionStore.getCallingMode()
        val sipEnabled = mode != AppCallingMode.DEFAULT_DIALER_PLUS_SIP || sessionStore.isSipFeatureEnabled()
        if (!sipEnabled) return
        val accounts = sessionStore.getSavedSession()?.accounts.orEmpty()
        val pausedIds = sessionStore.getPausedSipAccountIds()
        if (!SipManager.shouldKeepServiceAliveInBackground(
                sipFeatureEnabled = true,
                accounts = accounts,
                pausedIds = pausedIds,
                hasActiveCall = false
            )
        ) {
            return
        }
        val sipManager = SipManager.getInstance(appCtx)
        sipManager.setAppInForeground(false)
        if (sipManager.accountStatus.value.configuredCount == 0 && accounts.isNotEmpty()) {
            sipManager.syncAccounts(
                accounts = accounts,
                goOnline = true,
                pausedIds = pausedIds
            )
        }
        SipForegroundService.start(appCtx)
        SipForegroundService.scheduleKeepAlivePulse(appCtx)
    }
}

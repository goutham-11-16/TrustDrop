package com.trustdrop.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.state.TrustDropAppHolder

/**
 * Restores the Always Ready listener service automatically after device reboot or app update
 * when the user opted into persistent background availability.
 */
class TrustDropBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = TrustDropSessionPrefs(context.applicationContext).load()
        if (prefs.hasSession && prefs.alwaysReadyEnabled) {
            TrustDropAppHolder.syncAlwaysReadyService(
                context = context.applicationContext,
                enabled = true,
                hasSession = true,
            )
        }
    }
}

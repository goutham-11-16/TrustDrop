package com.trustdrop.app.state

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.notifications.TrustDropAlwaysReadyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Application-scoped singleton holder for [TrustDropStore].
 * Ensures MainActivity, TvMainActivity, TrustDropAlwaysReadyService, TrustDropFcmService,
 * and TransferNotificationActionReceiver share one live store, WebSocket, and LAN server.
 */
object TrustDropAppHolder {
    private val lock = Any()

    @Volatile
    private var sharedStore: TrustDropStore? = null

    @Volatile
    private var appScope: CoroutineScope? = null

    fun getOrCreate(context: Context): TrustDropStore {
        sharedStore?.let { return it }
        synchronized(lock) {
            sharedStore?.let { return it }
            val appCtx = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            appScope = scope
            return TrustDropStore(scope, appCtx).also { sharedStore = it }
        }
    }

    fun getIfCreated(): TrustDropStore? = sharedStore

    fun syncAlwaysReadyService(context: Context, enabled: Boolean, hasSession: Boolean) {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, TrustDropAlwaysReadyService::class.java)
        if (enabled && hasSession) {
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
        } else {
            runCatching { appCtx.stopService(intent) }
        }
    }

    fun hasConfiguredFirebaseApp(context: Context): Boolean {
        return runCatching {
            val id = context.resources.getIdentifier("google_app_id", "string", context.packageName)
            id != 0 && context.getString(id).isNotBlank()
        }.getOrDefault(false)
    }

    fun isAlwaysReadyEnabled(context: Context): Boolean =
        TrustDropSessionPrefs(context.applicationContext).load().alwaysReadyEnabled
}

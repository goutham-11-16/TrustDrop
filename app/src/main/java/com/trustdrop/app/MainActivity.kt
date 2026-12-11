package com.trustdrop.app

import android.Manifest
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.trustdrop.app.notifications.TransferNotificationBridge
import com.trustdrop.app.notifications.TrustDropNotifications
import com.trustdrop.app.state.TrustDropAppHolder
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.BottomFadeScrim
import com.trustdrop.app.ui.components.BottomTab
import com.trustdrop.app.ui.components.FloatingBottomBar
import com.trustdrop.app.ui.components.FrostedTopBar
import com.trustdrop.app.ui.components.LocalLiquidGlassEnabled
import com.trustdrop.app.ui.components.LocalReduceBlur
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.floatingBottomBarPadding
import com.trustdrop.app.ui.components.liquidGlass
import com.trustdrop.app.ui.components.topBarContentPadding
import com.trustdrop.app.ui.screens.AddContactSheet
import com.trustdrop.app.ui.screens.ContactDetailsScreen
import com.trustdrop.app.ui.screens.ContactsScreen
import com.trustdrop.app.ui.screens.DeviceManagementScreen
import com.trustdrop.app.ui.screens.DeviceSelectionScreen
import com.trustdrop.app.ui.screens.GroupDetailsScreen
import com.trustdrop.app.ui.screens.GroupsScreen
import com.trustdrop.app.ui.screens.HistoryDetailsScreen
import com.trustdrop.app.ui.screens.HomeScreen
import com.trustdrop.app.ui.screens.IncomingTransferSheet
import com.trustdrop.app.ui.screens.MyQrSheet
import com.trustdrop.app.ui.screens.NotificationsScreen
import com.trustdrop.app.ui.screens.OnboardingScreen
import com.trustdrop.app.ui.screens.ProfileScreen
import com.trustdrop.app.ui.screens.QuickTransferScreen
import com.trustdrop.app.ui.screens.SecurityScreen
import com.trustdrop.app.ui.screens.SendFileScreen
import com.trustdrop.app.ui.screens.SettingsScreen
import com.trustdrop.app.ui.screens.TransfersScreen
import com.trustdrop.app.ui.screens.TrustDropTvRoot
import com.trustdrop.app.ui.theme.LocalIsDarkTheme
import com.trustdrop.app.ui.theme.SystemBarIcons
import com.trustdrop.app.ui.theme.ThemeMode
import com.trustdrop.app.ui.theme.TrustDropColors
import com.trustdrop.app.ui.theme.TrustDropTheme
import kotlinx.coroutines.delay

sealed interface AppRoute {
    data object Root : AppRoute
    data class ContactDetails(val contactId: String) : AppRoute
    data class DeviceSelection(val contactId: String) : AppRoute
    data class GroupDetails(val groupId: String) : AppRoute
    data class SendFile(
        val recipientName: String,
        val recipientUsername: String,
        val deviceName: String,
    ) : AppRoute
    data class QuickTransfer(val initialMode: Int? = null) : AppRoute
    data class HistoryDetails(val transferId: String) : AppRoute
    data object Notifications : AppRoute
    data object Profile : AppRoute
    data object DeviceManagement : AppRoute
    data object Security : AppRoute
    data object Settings : AppRoute
}

class MainActivity : ComponentActivity() {
    private val pendingShareIntentState = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TrustDropNotifications.ensureChannels(applicationContext)
        handleIntentExtras(intent)
        captureShareIntentIfPresent(intent)
        setContent {
            val store = remember { TrustDropAppHolder.getOrCreate(applicationContext) }
            val incomingShareIntent by pendingShareIntentState
            LaunchedEffect(incomingShareIntent) {
                val target = incomingShareIntent ?: return@LaunchedEffect
                pendingShareIntentState.value = null
                val uris = extractSharedUris(target)
                if (uris.isNotEmpty()) {
                    store.stageSharedUris(uris)
                }
            }
            TrustDropRoot(store = store)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
        captureShareIntentIfPresent(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        if (intent?.getBooleanExtra(TrustDropNotifications.EXTRA_OPEN_TRANSFERS, false) == true) {
            TransferNotificationBridge.onOpenTransfersTabRequested?.invoke()
        }
    }

    private fun captureShareIntentIfPresent(intent: Intent?) {
        val action = intent?.action
        if (action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) {
            pendingShareIntentState.value = intent
        }
    }

    private fun extractSharedUris(intent: Intent): List<Uri> {
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::add)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::addAll)
            }
        }
        if (uris.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let(uris::add)
                }
            }
        }
        if (uris.isEmpty()) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                runCatching {
                    val shareDir = File(cacheDir, "shared_outgoing").apply { mkdirs() }
                    val txtFile = File(shareDir, "shared_text_${System.currentTimeMillis()}.txt")
                    txtFile.writeText(sharedText)
                    uris.add(FileProvider.getUriForFile(this, "${packageName}.fileprovider", txtFile))
                }
            }
        }
        return uris.distinct()
    }
}

fun isTelevisionDevice(context: Context): Boolean {
    val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    val isTvMode = uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    val hasLeanback = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    return isTvMode || hasLeanback
}

@Composable
fun TrustDropRoot(
    store: TrustDropStore,
    forceTvMode: Boolean = false,
) {
    val context = LocalContext.current
    val isTv = forceTvMode || remember(context) { isTelevisionDevice(context) }

    TrustDropTheme(themeMode = if (isTv) ThemeMode.DARK else store.settings.themeMode) {
        val isDark = LocalIsDarkTheme.current
        SystemBarIcons(dark = if (isTv || store.showOnboarding) false else !isDark)

        when {
            isTv -> TrustDropTvRoot(store = store)
            store.showOnboarding -> {
                val currentDevice = store.myDevices.firstOrNull { it.isCurrentDevice }
                OnboardingScreen(
                    initialUsername = store.userProfile.username,
                    initialDisplayName = store.userProfile.displayName,
                    initialDeviceName = currentDevice?.name ?: "My Android Phone",
                    permanentUserId = store.userProfile.userId,
                    initialBackendUrl = store.settings.backendUrl,
                    onBackendUrlChange = store::updateBackendUrl,
                    onCheckUsername = store::isUsernameAvailable,
                    onGenerateUsername = store::regenerateUsername,
                    onComplete = { u, d, dev -> store.completeOnboarding(u, d, dev) },
                    store = store,
                )
            }
            else -> TrustDropShell(store = store)
        }
    }
}

@Composable
fun TrustDropShell(store: TrustDropStore) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val backStack = remember { mutableStateListOf<AppRoute>(AppRoute.Root) }
    var showAddContactSheet by remember { mutableStateOf(false) }
    var showMyQrSheet by remember { mutableStateOf(false) }
    var qrSheetInitialTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current

    TransferNotificationBridge.onOpenTransfersTabRequested = {
        backStack.clear()
        backStack.add(AppRoute.Root)
        selectedTab = 3
    }

    TransferNotificationBridge.onOpenQuickTransferSendRequested = {
        store.consumeQuickSendNavigationFlag()
        backStack.clear()
        backStack.add(AppRoute.Root)
        backStack.add(AppRoute.QuickTransfer(initialMode = 0))
    }

    LaunchedEffect(store.pendingQuickSendFromShare) {
        if (store.pendingQuickSendFromShare) {
            store.consumeQuickSendNavigationFlag()
            backStack.clear()
            backStack.add(AppRoute.Root)
            backStack.add(AppRoute.QuickTransfer(initialMode = 0))
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val notifLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { }
        LaunchedEffect(Unit) {
            val act = context as? ComponentActivity ?: return@LaunchedEffect
            val granted = ContextCompat.checkSelfPermission(
                act,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }

    val currentRoute = backStack.lastOrNull() ?: AppRoute.Root
    val isRoot = currentRoute == AppRoute.Root

    BackHandler(
        enabled = store.pendingIncomingRequest != null ||
            showMyQrSheet ||
            showAddContactSheet ||
            backStack.size > 1 ||
            selectedTab != 0,
    ) {
        when {
            store.pendingIncomingRequest != null -> store.rejectIncomingTransfer()
            showMyQrSheet -> showMyQrSheet = false
            showAddContactSheet -> showAddContactSheet = false
            backStack.size > 1 -> backStack.removeAt(backStack.lastIndex)
            selectedTab != 0 -> selectedTab = 0
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                store.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(store.statusBanner, store.statusBannerIsError) {
        if (store.statusBanner != null) {
            delay(if (store.statusBannerIsError) 3800L else 2600L)
            store.dismissStatusBanner()
        }
    }

    val pageColor = MaterialTheme.colorScheme.background

    val unreadCount = store.notifications.count { it.unread }
    val activeCount = store.activeTransfers.size
    val pendingContactsCount = store.contacts.count { it.status == com.trustdrop.app.data.ContactStatus.PENDING_INCOMING }

    val tabs = listOf(
        BottomTab("Home", Icons.Rounded.Home),
        BottomTab("Devices", Icons.Rounded.Devices, badgeCount = pendingContactsCount),
        BottomTab("Groups", Icons.Rounded.Groups),
        BottomTab("Transfers", Icons.Rounded.SwapVert, badgeCount = activeCount),
    )

    val topPadding = topBarContentPadding()
    val bottomPadding = if (isRoot) floatingBottomBarPadding() else 28.dp
    val contentPadding = PaddingValues(
        top = topPadding,
        bottom = bottomPadding,
    )

    fun push(route: AppRoute) {
        backStack.add(route)
    }

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides store.settings.liquidGlassEnabled,
        LocalReduceBlur provides store.settings.reduceBlur,
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = pageColor,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = currentRoute,
                    transitionSpec = {
                        val isForward = targetState != AppRoute.Root
                        if (isForward) {
                            (slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(220)))
                                .togetherWith(slideOutHorizontally(tween(220)) { -it / 6 } + fadeOut(tween(160)))
                        } else {
                            (slideInHorizontally(tween(260)) { -it / 5 } + fadeIn(tween(220)))
                                .togetherWith(slideOutHorizontally(tween(220)) { it / 4 } + fadeOut(tween(160)))
                        }
                    },
                    label = "routeTransition",
                    modifier = Modifier.fillMaxSize(),
                ) { route ->
                    when (route) {
                        AppRoute.Root -> AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                val forward = targetState > initialState
                                (slideInHorizontally(tween(240)) { if (forward) it / 8 else -it / 8 } + fadeIn(tween(200)))
                                    .togetherWith(slideOutHorizontally(tween(200)) { if (forward) -it / 8 else it / 8 } + fadeOut(tween(140)))
                            },
                            label = "tabTransition",
                            modifier = Modifier.fillMaxSize(),
                        ) { tab ->
                            when (tab) {
                                0 -> HomeScreen(
                                    store = store,
                                    contentPadding = contentPadding,
                                    onOpenContact = { push(AppRoute.ContactDetails(it)) },
                                    onSendToContact = { push(AppRoute.DeviceSelection(it)) },
                                    onSendToMyDevice = { dev ->
                                        push(
                                            AppRoute.SendFile(
                                                recipientName = "My Devices",
                                                recipientUsername = store.userProfile.username,
                                                deviceName = dev.name,
                                            ),
                                        )
                                    },
                                    onOpenAddContact = { showAddContactSheet = true },
                                    onOpenScanQr = {
                                        qrSheetInitialTab = 1
                                        showMyQrSheet = true
                                    },
                                    onOpenTransfers = { selectedTab = 3 },
                                    onOpenDevicesTab = { selectedTab = 1 },
                                    onOpenDevices = { push(AppRoute.DeviceManagement) },
                                    onOpenQuickTransfer = { mode -> push(AppRoute.QuickTransfer(mode)) },
                                    onOpenHistoryDetails = { transferId -> push(AppRoute.HistoryDetails(transferId)) },
                                )
                                1 -> ContactsScreen(
                                    store = store,
                                    contentPadding = contentPadding,
                                    onOpenContact = { push(AppRoute.ContactDetails(it)) },
                                    onOpenAddContact = { showAddContactSheet = true },
                                    onOpenScanQr = {
                                        qrSheetInitialTab = 1
                                        showMyQrSheet = true
                                    },
                                    onOpenMyDevices = { push(AppRoute.DeviceManagement) },
                                    onSendToMyDevice = { dev ->
                                        push(
                                            AppRoute.SendFile(
                                                recipientName = "My Devices",
                                                recipientUsername = store.userProfile.username,
                                                deviceName = dev.name,
                                            ),
                                        )
                                    },
                                )
                                2 -> GroupsScreen(
                                    store = store,
                                    contentPadding = contentPadding,
                                    onOpenGroup = { push(AppRoute.GroupDetails(it)) },
                                    onSendToGroup = { group ->
                                        push(
                                            AppRoute.SendFile(
                                                recipientName = group.name,
                                                recipientUsername = "${group.members.size} members",
                                                deviceName = "All permitted online devices",
                                            ),
                                        )
                                    },
                                )
                                else -> TransfersScreen(
                                    store = store,
                                    contentPadding = contentPadding,
                                    onOpenSendFile = {
                                        val firstContact = store.contacts.firstOrNull {
                                            it.status == com.trustdrop.app.data.ContactStatus.ACCEPTED && it.devices.isNotEmpty()
                                        } ?: store.contacts.firstOrNull {
                                            it.status == com.trustdrop.app.data.ContactStatus.ACCEPTED
                                        }
                                        val ownOther = store.myDevices.firstOrNull { !it.isCurrentDevice && !it.isRevoked }
                                        push(
                                            AppRoute.SendFile(
                                                recipientName = firstContact?.effectiveName ?: "My Devices",
                                                recipientUsername = firstContact?.username ?: store.userProfile.username,
                                                deviceName = firstContact?.devices?.firstOrNull { it.isOnline }?.name
                                                    ?: firstContact?.devices?.firstOrNull()?.name
                                                    ?: ownOther?.name
                                                    ?: "No Paired Device",
                                            ),
                                        )
                                    },
                                    onOpenHistoryDetails = { transferId -> push(AppRoute.HistoryDetails(transferId)) },
                                )
                            }
                        }

                        is AppRoute.ContactDetails -> ContactDetailsScreen(
                            store = store,
                            contactId = route.contactId,
                            contentPadding = contentPadding,
                            onSelectDeviceAndSend = { contact, device ->
                                push(
                                    AppRoute.SendFile(
                                        recipientName = contact.effectiveName,
                                        recipientUsername = contact.username,
                                        deviceName = device.name,
                                    ),
                                )
                            },
                            onBack = ::pop,
                        )

                        is AppRoute.DeviceSelection -> DeviceSelectionScreen(
                            store = store,
                            contactId = route.contactId,
                            contentPadding = contentPadding,
                            onContinueToSend = { contact, devices ->
                                val devLabel = if (devices.size == 1) devices.first().name else "${devices.size} devices"
                                push(
                                    AppRoute.SendFile(
                                        recipientName = contact.effectiveName,
                                        recipientUsername = contact.username,
                                        deviceName = devLabel,
                                    ),
                                )
                            },
                        )

                        is AppRoute.GroupDetails -> GroupDetailsScreen(
                            store = store,
                            groupId = route.groupId,
                            contentPadding = contentPadding,
                            onSendToGroup = { group ->
                                push(
                                    AppRoute.SendFile(
                                        recipientName = group.name,
                                        recipientUsername = "${group.members.size} members",
                                        deviceName = "All permitted online devices",
                                    ),
                                )
                            },
                            onBack = ::pop,
                        )

                        is AppRoute.SendFile -> SendFileScreen(
                            store = store,
                            initialRecipientName = route.recipientName,
                            initialRecipientUsername = route.recipientUsername,
                            initialDeviceName = route.deviceName,
                            contentPadding = contentPadding,
                            onBackAfterSend = {
                                backStack.clear()
                                backStack.add(AppRoute.Root)
                                selectedTab = 3
                            },
                        )

                        is AppRoute.QuickTransfer -> QuickTransferScreen(
                            store = store,
                            initialMode = route.initialMode,
                            contentPadding = contentPadding,
                            onTransferStarted = {
                                backStack.clear()
                                backStack.add(AppRoute.Root)
                                selectedTab = 3
                            },
                            onBack = ::pop,
                        )

                        is AppRoute.HistoryDetails -> HistoryDetailsScreen(
                            store = store,
                            transferId = route.transferId,
                            contentPadding = contentPadding,
                            onBack = ::pop,
                        )

                        AppRoute.Notifications -> NotificationsScreen(
                            store = store,
                            contentPadding = contentPadding,
                        )

                        AppRoute.Profile -> ProfileScreen(
                            store = store,
                            contentPadding = contentPadding,
                            onOpenDevices = { push(AppRoute.DeviceManagement) },
                            onOpenSecurity = { push(AppRoute.Security) },
                            onOpenSettings = { push(AppRoute.Settings) },
                        )

                        AppRoute.DeviceManagement -> DeviceManagementScreen(
                            store = store,
                            contentPadding = contentPadding,
                        )

                        AppRoute.Security -> SecurityScreen(
                            store = store,
                            contentPadding = contentPadding,
                        )

                        AppRoute.Settings -> SettingsScreen(
                            store = store,
                            contentPadding = contentPadding,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = isRoot,
                    enter = fadeIn(tween(200)) + slideInVertically(tween(240)) { it / 2 },
                    exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 2 },
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    Box {
                        BottomFadeScrim(modifier = Modifier.align(Alignment.BottomCenter))
                        FloatingBottomBar(
                            tabs = tabs,
                            selectedIndex = selectedTab,
                            onTabSelected = { selectedTab = it },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }

                FrostedTopBar(
                    onBack = if (!isRoot) ::pop else null,
                    unreadNotifications = unreadCount,
                    userInitial = store.userProfile.displayName,
                    onNotificationsClick = if (currentRoute != AppRoute.Notifications) {
                        { push(AppRoute.Notifications) }
                    } else null,
                    onQrClick = {
                        qrSheetInitialTab = 0
                        showMyQrSheet = true
                    },
                    onProfileClick = if (currentRoute != AppRoute.Profile) {
                        { push(AppRoute.Profile) }
                    } else null,
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                AnimatedVisibility(
                    visible = store.statusBanner != null,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomPadding + 8.dp, start = PAGE_GUTTER, end = PAGE_GUTTER),
                ) {
                    store.statusBanner?.let { msg ->
                        val isError = store.statusBannerIsError
                        Row(
                            modifier = Modifier
                                .liquidGlass(CircleShape)
                                .clickable { store.dismissStatusBanner() }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (isError) TrustDropColors.Error else TrustDropColors.Online,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddContactSheet) {
        AddContactSheet(
            store = store,
            onDismiss = { showAddContactSheet = false },
        )
    }

    if (showMyQrSheet) {
        MyQrSheet(
            store = store,
            onDismiss = { showMyQrSheet = false },
            initialTab = qrSheetInitialTab,
        )
    }

    store.pendingIncomingRequest?.let { req ->
        IncomingTransferSheet(
            request = req,
            onAccept = {
                store.acceptIncomingTransfer()
                backStack.clear()
                backStack.add(AppRoute.Root)
                selectedTab = 3
            },
            onReject = { store.rejectIncomingTransfer() },
        )
    }

    store.deletionCancelledPopupInfo?.let { msg ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { store.dismissDeletionCancelledPopup() },
            title = { Text("Account Deletion Terminated") },
            text = { Text(msg) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { store.dismissDeletionCancelledPopup() },
                ) {
                    Text("Got It")
                }
            },
        )
    }
}

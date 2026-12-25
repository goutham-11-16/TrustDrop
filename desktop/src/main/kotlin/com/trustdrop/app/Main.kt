package com.trustdrop.app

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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.notifications.DesktopNotifier
import com.trustdrop.app.platform.DesktopFilePicker
import com.trustdrop.app.platform.PlatformInfo
import com.trustdrop.app.platform.SingleInstanceLock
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
import com.trustdrop.app.ui.theme.TrustDropColors
import com.trustdrop.app.ui.theme.TrustDropTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.SystemTray
import java.awt.Taskbar
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import javax.imageio.ImageIO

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

fun main(args: Array<String>) {
    if (PlatformInfo.isLinux) {
        val wmClass = configureLinuxWindowClassAndIcons()
        ensureLocalDesktopIntegration(wmClass)
    } else {
        configureTaskbarIcon()
    }

    val externalActivatedFiles = java.util.concurrent.ConcurrentLinkedQueue<List<File>>()
    val externalFocusTrigger = java.util.concurrent.atomic.AtomicInteger(0)
    val instanceLock = SingleInstanceLock()
    val isPrimary = instanceLock.acquireOrForward(args) { forwardedArgs ->
        val files = forwardedArgs.filter { !it.startsWith("--") }.map { File(it) }.filter { it.exists() }
        if (files.isNotEmpty()) {
            externalActivatedFiles.add(files)
        }
        externalFocusTrigger.incrementAndGet()
    }
    if (!isPrimary) {
        return
    }

    application {
        val startMinimized = args.any { it == "--minimized" }
        val cliFiles = args.filter { !it.startsWith("--") }.map { File(it) }.filter { it.exists() }
        val traySupported = remember {
            runCatching {
                SystemTray.isSupported() && run {
                    SystemTray.getSystemTray()
                    true
                }
            }.getOrDefault(false)
        }

        val appScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
        val store = remember { TrustDropStore(scope = appScope) }
        var isWindowVisible by remember { mutableStateOf(!startMinimized || !traySupported) }
        val windowState = rememberWindowState(size = DpSize(660.dp, 900.dp))
        val appIcon = painterResource("icon.png")

        DisposableEffect(Unit) {
            onDispose {
                DesktopNotifier.setTrayNotificationHandler(null)
                instanceLock.close()
            }
        }

        LaunchedEffect(cliFiles) {
            if (cliFiles.isNotEmpty()) {
                store.stageSharedFiles(cliFiles)
                isWindowVisible = true
            }
        }

        LaunchedEffect(Unit) {
            var lastHandled = 0
            while (true) {
                val cur = externalFocusTrigger.get()
                if (cur != lastHandled) {
                    lastHandled = cur
                    isWindowVisible = true
                    store.onAppResumed()
                }
                while (true) {
                    val batch = externalActivatedFiles.poll() ?: break
                    if (batch.isNotEmpty()) {
                        store.stageSharedFiles(batch)
                        isWindowVisible = true
                    }
                }
                delay(250L)
            }
        }

        if (traySupported) {
            val trayState = rememberTrayState()
            DisposableEffect(trayState) {
                DesktopNotifier.setTrayNotificationHandler { title, body, isError ->
                    trayState.sendNotification(
                        Notification(
                            title = title,
                            message = body,
                            type = if (isError) Notification.Type.Error else Notification.Type.Info,
                        ),
                    )
                }
                onDispose {
                    DesktopNotifier.setTrayNotificationHandler(null)
                }
            }
            Tray(
                state = trayState,
                icon = appIcon,
                tooltip = "TrustDrop · ${if (store.wsConnected) "Live Ready" else "Standby"}",
                onAction = {
                    isWindowVisible = true
                    store.onAppResumed()
                },
                menu = {
                    Item(if (isWindowVisible) "Focus TrustDrop" else "Open TrustDrop") {
                        isWindowVisible = true
                        store.onAppResumed()
                    }
                    Item("Quick Send Files…") {
                        isWindowVisible = true
                        appScope.launch {
                            val picked = withContext(Dispatchers.IO) {
                                DesktopFilePicker.pickMultipleFiles("Select Files for Quick Drop")
                            }
                            if (picked.isNotEmpty()) {
                                store.stageSharedFiles(picked)
                            }
                        }
                    }
                    Item("Sync Devices & Transfers") {
                        store.manualRefresh()
                    }
                    Separator()
                    Item("Quit TrustDrop") {
                        exitApplication()
                    }
                },
            )
        }

        Window(
            onCloseRequest = {
                if (traySupported && store.settings.minimizeToTrayOnClose && store.settings.alwaysReadyEnabled && !store.showOnboarding) {
                    isWindowVisible = false
                } else {
                    exitApplication()
                }
            },
            visible = isWindowVisible,
            state = windowState,
            title = "TrustDrop",
            icon = appIcon,
        ) {
            // Attach explicit AWT window icon + OS Drag & Drop onto the desktop window so dropped files stage into Quick Send
            DisposableEffect(window) {
                runCatching {
                    val img = Thread.currentThread().contextClassLoader
                        ?.getResourceAsStream("icon.png")
                        ?.use { ImageIO.read(it) }
                    if (img != null) {
                        window.iconImage = img
                    }
                }
                val dropTarget = DropTarget(
                    window,
                    object : DropTargetAdapter() {
                        override fun drop(dtde: DropTargetDropEvent) {
                            runCatching {
                                dtde.acceptDrop(DnDConstants.ACTION_COPY)
                                val transferable = dtde.transferable
                                if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                                    @Suppress("UNCHECKED_CAST")
                                    val dropped = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                    if (!dropped.isNullOrEmpty()) {
                                        store.stageSharedFiles(dropped)
                                        dtde.dropComplete(true)
                                        return
                                    }
                                }
                                dtde.dropComplete(false)
                            }.onFailure {
                                runCatching { dtde.dropComplete(false) }
                            }
                        }
                    },
                )
                onDispose {
                    dropTarget.removeDropTargetListener(null)
                }
            }

            TrustDropRoot(store = store)
        }
    }
}

private fun configureTaskbarIcon() {
    runCatching {
        if (Taskbar.isTaskbarSupported()) {
            val tb = Taskbar.getTaskbar()
            if (tb.isSupported(Taskbar.Feature.ICON_IMAGE)) {
                val img = Thread.currentThread().contextClassLoader
                    ?.getResourceAsStream("icon.png")
                    ?.use { ImageIO.read(it) }
                if (img != null) {
                    tb.iconImage = img
                }
            }
        }
    }
}

private fun configureLinuxWindowClassAndIcons(): String {
    var wmClass = "com-trustdrop-app-MainKt"
    runCatching {
        val toolkit = Toolkit.getDefaultToolkit()
        val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
        if (xToolkitClass.isInstance(toolkit)) {
            val field = xToolkitClass.getDeclaredField("awtAppClassName")
            field.isAccessible = true
            field.set(null, "TrustDrop")
            wmClass = "TrustDrop"
        }
    }
    configureTaskbarIcon()
    return wmClass
}

private fun ensureLocalDesktopIntegration(wmClass: String) {
    if (!System.getenv("SNAP").isNullOrBlank()) return
    runCatching {
        val home = System.getProperty("user.home").orEmpty().ifBlank { return }
        val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            ?: File(home, ".local/share").absolutePath
        val iconDir = File(dataHome, "icons/hicolor/512x512/apps").apply { mkdirs() }
        val iconFile = File(iconDir, "trustdrop.png")
        Thread.currentThread().contextClassLoader?.getResourceAsStream("icon.png")?.use { input ->
            iconFile.outputStream().use { out -> input.copyTo(out) }
        }

        val appsDir = File(dataHome, "applications").apply { mkdirs() }
        val desktopFile = File(appsDir, "trustdrop.desktop")
        val appImage = System.getenv("APPIMAGE")?.takeIf { it.isNotBlank() }
        val execBinary = appImage
            ?: ProcessHandle.current().info().command().orElse(null)
                ?.takeIf { it.endsWith("/TrustDrop") }
            ?: "trustdrop"
        val quotedExec = if (execBinary.contains(" ")) "\"$execBinary\"" else execBinary

        val content = """
            [Desktop Entry]
            Type=Application
            Name=TrustDrop
            Comment=Trusted cross-device file sharing for Phone, Android TV, Windows & Linux
            Exec=$quotedExec %U
            Icon=${iconFile.absolutePath}
            Terminal=false
            Categories=Network;FileTransfer;
            StartupWMClass=$wmClass
        """.trimIndent() + "\n"
        desktopFile.writeText(content, Charsets.UTF_8)
        runCatching { ProcessBuilder("update-desktop-database", appsDir.absolutePath).start() }
    }
}

@Composable
fun TrustDropRoot(store: TrustDropStore) {
    TrustDropTheme(themeMode = store.settings.themeMode) {
        if (store.showOnboarding) {
            val currentDevice = store.myDevices.firstOrNull { it.isCurrentDevice }
            OnboardingScreen(
                initialUsername = store.userProfile.username,
                initialDisplayName = store.userProfile.displayName,
                initialDeviceName = currentDevice?.name ?: TrustDropStore.resolveDesktopDeviceName(),
                permanentUserId = store.userProfile.userId,
                initialBackendUrl = store.settings.backendUrl,
                onBackendUrlChange = store::updateBackendUrl,
                onCheckUsername = store::isUsernameAvailable,
                onGenerateUsername = store::regenerateUsername,
                onComplete = { u, d, dev -> store.completeOnboarding(u, d, dev) },
                store = store,
            )
        } else {
            TrustDropShell(store = store)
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

    LaunchedEffect(store.pendingQuickSendFromShare) {
        if (store.pendingQuickSendFromShare) {
            store.consumeQuickSendNavigationFlag()
            backStack.clear()
            backStack.add(AppRoute.Root)
            backStack.add(AppRoute.QuickTransfer(initialMode = 0))
        }
    }

    val currentRoute = backStack.lastOrNull() ?: AppRoute.Root
    val isRoot = currentRoute == AppRoute.Root

    LaunchedEffect(store.statusBanner, store.statusBannerIsError) {
        if (store.statusBanner != null) {
            delay(if (store.statusBannerIsError) 3800L else 2600L)
            store.dismissStatusBanner()
        }
    }

    val pageColor = MaterialTheme.colorScheme.background
    val unreadCount = store.notifications.count { it.unread }
    val activeCount = store.activeTransfers.size
    val pendingContactsCount = store.contacts.count { it.status == ContactStatus.PENDING_INCOMING }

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
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        when {
                            store.pendingIncomingRequest != null -> {
                                store.rejectIncomingTransfer()
                                true
                            }
                            showMyQrSheet -> {
                                showMyQrSheet = false
                                true
                            }
                            showAddContactSheet -> {
                                showAddContactSheet = false
                                true
                            }
                            backStack.size > 1 -> {
                                pop()
                                true
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                },
            color = pageColor,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 780.dp),
                ) {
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
                                                it.status == ContactStatus.ACCEPTED && it.devices.isNotEmpty()
                                            } ?: store.contacts.firstOrNull {
                                                it.status == ContactStatus.ACCEPTED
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
        AlertDialog(
            onDismissRequest = { store.dismissDeletionCancelledPopup() },
            title = { Text("Account Deletion Terminated") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { store.dismissDeletionCancelledPopup() }) {
                    Text("Got It")
                }
            },
        )
    }
}

package com.trustdrop.app.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.ui.theme.TrustDropColors

val TopBarContentHeight = 52.dp
val TopBarContentGap = 10.dp
private val TOP_CONTROL_SIZE = 44.dp

@Composable
fun topBarHeight(): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + TopBarContentHeight

@Composable
fun topBarContentPadding(): Dp = topBarHeight() + TopBarContentGap

@Composable
fun floatingBottomBarPadding(): Dp =
    floatingBarInsets.asPaddingValues().calculateBottomPadding() + 92.dp

/**
 * Bitcord's floating top chrome: circular back control on pushed pages,
 * and a right-aligned pill containing notifications, QR quick action, and avatar.
 */
@Composable
fun FrostedTopBar(
    modifier: Modifier = Modifier,
    title: String? = null,
    onBack: (() -> Unit)? = null,
    unreadNotifications: Int = 0,
    userInitial: String = "G",
    onNotificationsClick: (() -> Unit)? = null,
    onQrClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    trailingActions: (@Composable () -> Unit)? = null,
) {
    val pageColor = MaterialTheme.colorScheme.background
    val topScrim = Brush.verticalGradient(
        0f to pageColor.copy(alpha = 0.88f),
        0.65f to pageColor.copy(alpha = 0.45f),
        1f to Color.Transparent,
    )
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported() && !LocalReduceBlur.current
    val contentTint = if (useGlass) glassContentColor() else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(topScrim)
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(TopBarContentHeight + 6.dp),
    ) {
        if (onBack != null) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = PAGE_GUTTER)
                    .size(TOP_CONTROL_SIZE)
                    .liquidGlass(CircleShape),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = contentTint,
                )
            }
        }

        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = PAGE_GUTTER)
                .liquidGlass(CircleShape)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides TOP_CONTROL_SIZE) {
                if (trailingActions != null) {
                    trailingActions()
                } else {
                    if (onQrClick != null) {
                        IconButton(
                            onClick = onQrClick,
                            modifier = Modifier.size(TOP_CONTROL_SIZE),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = "My QR Code",
                                tint = contentTint,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    if (onNotificationsClick != null) {
                        IconButton(
                            onClick = onNotificationsClick,
                            modifier = Modifier.size(TOP_CONTROL_SIZE),
                        ) {
                            Box(contentAlignment = Alignment.TopEnd) {
                                Icon(
                                    imageVector = Icons.Rounded.Notifications,
                                    contentDescription = "Notifications",
                                    tint = contentTint,
                                    modifier = Modifier.size(22.dp),
                                )
                                if (unreadNotifications > 0) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = 4.dp, y = (-2).dp)
                                            .size(15.dp)
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Accent),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (unreadNotifications > 9) "9+" else "$unreadNotifications",
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (onProfileClick != null) {
                        Box(
                            modifier = Modifier
                                .size(TOP_CONTROL_SIZE)
                                .clip(CircleShape)
                                .clickable(onClick = onProfileClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(TrustDropColors.Accent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = userInitial.take(1).uppercase(),
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

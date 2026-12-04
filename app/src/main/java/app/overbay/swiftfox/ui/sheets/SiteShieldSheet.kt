package app.overbay.swiftfox.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.data.db.SiteOverrideEntity
import app.overbay.swiftfox.ui.icons.rounded.ChevronRight
import app.overbay.swiftfox.ui.icons.rounded.ContentCopy
import app.overbay.swiftfox.ui.icons.rounded.LockOpen
import app.overbay.swiftfox.ui.icons.rounded.Security
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.icons.rounded.Tune
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteShieldSheet(
    host: String,
    url: String,
    isSecureHttps: Boolean,
    isPrivate: Boolean,
    blockedCount: Int,
    override: SiteOverrideEntity?,
    zappedRuleCount: Int,
    globalAdblockEnabled: Boolean,
    isNativeRust: Boolean,
    onDismiss: () -> Unit,
    onSetAdblockDisabled: (Boolean) -> Unit,
    onOpenSiteRules: () -> Unit,
    onCopyUrl: () -> Unit,
    snackbarMessage: String? = null,
    snackbarId: Long = 0L,
    onClearSnackbar: () -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetSnackbarHostState = remember { SnackbarHostState() }
    val foxColors = LocalSwiftfoxColors.current

    LaunchedEffect(snackbarId, snackbarMessage) {
        if (snackbarMessage == null) {
            sheetSnackbarHostState.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        sheetSnackbarHostState.currentSnackbarData?.dismiss()
        sheetSnackbarHostState.showSnackbar(
            message = snackbarMessage,
            duration = SnackbarDuration.Short
        )
        onClearSnackbar()
    }
    val isShieldPaused = !globalAdblockEnabled || override?.adblockDisabled == true
    val isShieldActive = !isShieldPaused
    val accentColor = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val accentContainer = if (isPrivate) foxColors.privateContainer else MaterialTheme.colorScheme.primaryContainer

    val badgeContainer = when {
        !isSecureHttps -> MaterialTheme.colorScheme.errorContainer
        isShieldPaused -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> accentContainer
    }
    val badgeTint = when {
        !isSecureHttps -> MaterialTheme.colorScheme.error
        isShieldPaused -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> accentColor
    }
    val customRuleCount = countActiveSiteRules(override, zappedRuleCount)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Host + HTTPS status header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = badgeContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when {
                                isPrivate -> Icons.Rounded.Shield
                                isSecureHttps -> Icons.Rounded.Security
                                else -> Icons.Rounded.LockOpen
                            },
                            contentDescription = null,
                            tint = badgeTint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = host,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isSecureHttps) "Connection is secure (HTTPS)" else "Not secure (HTTP)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isSecureHttps) accentColor else MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (url.isNotBlank()) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = onCopyUrl,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy page URL",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Shields toggle + live blocked count card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = when {
                                    !globalAdblockEnabled -> "Shields disabled globally"
                                    isShieldPaused -> "Shields paused"
                                    else -> "Swiftfox Shields"
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = when {
                                    !globalAdblockEnabled -> "Enable ad & tracker blocking in Settings"
                                    isShieldPaused -> "Ads & trackers allowed on $host"
                                    isNativeRust -> "Blocking ads & trackers via Native Rust engine"
                                    else -> "Blocking ads & trackers"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isShieldActive,
                            enabled = globalAdblockEnabled,
                            onCheckedChange = { enabled -> onSetAdblockDisabled(!enabled) }
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = blockedCount.toString(),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = if (isShieldActive && blockedCount > 0) {
                                accentColor
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    !globalAdblockEnabled -> "Ad & tracker blocking is off globally"
                                    isShieldPaused -> "Shields paused for this site"
                                    blockedCount == 1 -> "Ad or tracker blocked on this page"
                                    else -> "Ads & trackers blocked on this page"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (zappedRuleCount > 0) {
                                Text(
                                    text = if (zappedRuleCount == 1) {
                                        "1 zapped element active"
                                    } else {
                                        "$zappedRuleCount zapped elements active"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Entry point to full Site Rules sheet
            Surface(
                onClick = onOpenSiteRules,
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Site rules & permissions",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                        )
                        Text(
                            text = when {
                                customRuleCount == 1 -> "1 custom rule active on this site"
                                customRuleCount > 1 -> "$customRuleCount custom rules active on this site"
                                else -> "JavaScript, cookies, dark mode, desktop view & zapper"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        SnackbarHost(
            hostState = sheetSnackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )
        }
    }
}

internal fun countActiveSiteRules(override: SiteOverrideEntity?, zappedRuleCount: Int): Int {
    var count = zappedRuleCount
    if (override != null) {
        if (override.adblockDisabled) count++
        if (!override.javascriptEnabled) count++
        if (!override.cookiesEnabled) count++
        if (override.httpsOnlyBypass) count++
        if (override.webDarkModeOverride != null) count++
        if (override.siteModeOverride != null) count++
        if (!override.customUserAgent.isNullOrBlank()) count++
        if (override.externalAppPolicyOverride != null) count++
        if (override.allowCamera != null) count++
        if (override.allowMic != null) count++
        if (override.allowLocation != null) count++
        if (override.allowNotifications != null) count++
        if (override.allowProtectedMedia != null) count++
    }
    return count
}

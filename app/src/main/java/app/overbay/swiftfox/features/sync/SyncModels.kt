package app.overbay.swiftfox.features.sync

import app.overbay.swiftfox.data.db.SyncedRemoteTabEntity

sealed class SyncAccountState {
    data object SignedOut : SyncAccountState()
    data object Authenticating : SyncAccountState()
    data class Connected(
        val email: String? = null,
        val displayName: String? = null
    ) : SyncAccountState()

    data class NeedsReauth(
        val email: String? = null,
        val message: String = "Session expired. Please sign in again."
    ) : SyncAccountState()
}

/**
 * Permanent auth/configuration failure that periodic background workers should not retry.
 */
class SyncAuthRequiredException(message: String) : IllegalStateException(message)

data class SyncStatusSnapshot(
    val accountState: SyncAccountState = SyncAccountState.SignedOut,
    val isSyncing: Boolean = false,
    val isEngineAvailable: Boolean = true,
    val lastSyncAtMs: Long = 0L,
    val lastSyncSummary: String? = null,
    val lastSyncError: String? = null,
    val zenStatusNote: String? = null,
    val swiftfoxStatusNote: String? = null
)

data class SyncSelection(
    val bookmarks: Boolean = true,
    val history: Boolean = true,
    val tabs: Boolean = true,
    val zenSpaces: Boolean = true,
    val swiftfox: Boolean = true
) {
    val anyEnabled: Boolean
        get() = bookmarks || history || tabs || zenSpaces || swiftfox
}

internal fun formatSyncCompletionSummary(
    summaryParts: List<String>,
    selection: SyncSelection
): String = if (summaryParts.isEmpty()) {
    if (!selection.anyEnabled) {
        "No sync categories enabled"
    } else {
        "Sync complete"
    }
} else {
    "Synced ${summaryParts.joinToString(" · ")}"
}

data class RemoteDeviceTabsGroup(
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val tabs: List<SyncedRemoteTabEntity>
)

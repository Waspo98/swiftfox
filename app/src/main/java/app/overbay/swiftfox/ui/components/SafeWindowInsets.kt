package app.overbay.swiftfox.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable

/**
 * Shared edge-to-edge WindowInsets helpers that always include [WindowInsets.captionBar]
 * (required for Android 15/16 split-screen drag handles and desktop/freeform title bars where
 * [WindowInsets.statusBars] is 0px) and [WindowInsets.displayCutout] (landscape camera cutouts),
 * while excluding IME so chrome containers and keyboards never double-pad.
 */
internal val WindowInsets.Companion.safeChrome: WindowInsets
    @Composable
    get() = WindowInsets.systemBars
        .union(WindowInsets.captionBar)
        .union(WindowInsets.displayCutout)

internal val WindowInsets.Companion.topSafeChrome: WindowInsets
    @Composable
    get() = WindowInsets.safeChrome.only(WindowInsetsSides.Top)

internal val WindowInsets.Companion.captionBarTop: WindowInsets
    @Composable
    get() = WindowInsets.captionBar.only(WindowInsetsSides.Top)

internal val WindowInsets.Companion.horizontalSafeChrome: WindowInsets
    @Composable
    get() = WindowInsets.safeChrome.only(WindowInsetsSides.Horizontal)

internal val WindowInsets.Companion.bottomSafeChrome: WindowInsets
    @Composable
    get() = WindowInsets.safeChrome.only(WindowInsetsSides.Bottom)

internal val WindowInsets.Companion.topAppBarSafeChrome: WindowInsets
    @Composable
    get() = WindowInsets.safeChrome.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

@Composable
internal fun WindowInsets.Companion.horizontalSafeChromeForEdges(
    includeStart: Boolean,
    includeEnd: Boolean
): WindowInsets = when {
    includeStart && includeEnd -> WindowInsets.horizontalSafeChrome
    includeStart -> WindowInsets.safeChrome.only(WindowInsetsSides.Start)
    includeEnd -> WindowInsets.safeChrome.only(WindowInsetsSides.End)
    else -> WindowInsets(0, 0, 0, 0)
}

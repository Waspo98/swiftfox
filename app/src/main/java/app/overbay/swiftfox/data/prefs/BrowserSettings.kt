package app.overbay.swiftfox.data.prefs

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DAY("Day"),
    NIGHT("Night");

    fun isDarkActive(isSystemDark: Boolean): Boolean = when (this) {
        DAY -> false
        NIGHT -> true
        SYSTEM -> isSystemDark
    }
}

enum class NightSurfaceStyle(val label: String) {
    DARK("Dark"),
    AMOLED("AMOLED Black")
}

enum class AccentPreset(val label: String, val previewHex: Long) {
    FOX_AMBER("Fox Amber", 0xFFE86A17),
    MIDNIGHT_INDIGO("Midnight Indigo", 0xFF5B6CFA),
    FOREST("Forest", 0xFF2E8B57),
    MONOCHROME("Monochrome", 0xFF6B6A70)
}

enum class AppIconBackgroundMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    FOLLOW_THEME("Follow theme")
}

enum class AppIconColorStyle(val label: String) {
    CHANNEL_DEFAULT("Default"),
    FOX_AMBER("Fox Amber"),
    MIDNIGHT_INDIGO("Midnight Indigo"),
    FOREST("Forest"),
    MONOCHROME("Monochrome")
}

enum class AppIconPalette(val label: String) {
    FOX_AMBER("Fox Amber"),
    BETA_VIOLET("Beta Violet"),
    MIDNIGHT_INDIGO("Midnight Indigo"),
    FOREST("Forest"),
    MONOCHROME("Monochrome")
}

data class ResolvedAppIcon(
    val palette: AppIconPalette,
    val isLightBackground: Boolean,
    val usesChannelDefaultAlias: Boolean
)

enum class DevicePosture(val label: String) {
    FOLDED("Folded"),
    UNFOLDED("Unfolded")
}

enum class ToolbarPlacement(val label: String, val unfoldedOnly: Boolean = false) {
    TOP("Top"),
    BOTTOM("Bottom"),
    SPLIT("Split"),
    SIDE_RAIL("Side Rail", unfoldedOnly = true),
    FLOATING_PILL("Floating Pill", unfoldedOnly = true)
}

enum class SiteMode(val label: String) {
    MOBILE("Mobile"),
    DESKTOP("Desktop")
}

enum class SearchEngineId(
    val label: String,
    val searchUrlTemplate: String,
    val suggestUrlTemplate: String?,
    val homepageUrl: String
) {
    GOOGLE(
        label = "Google",
        searchUrlTemplate = "https://www.google.com/search?q=%s",
        suggestUrlTemplate = "https://suggestqueries.google.com/complete/search?client=chrome&q=%s",
        homepageUrl = "https://www.google.com/"
    ),
    DUCKDUCKGO(
        label = "DuckDuckGo",
        searchUrlTemplate = "https://duckduckgo.com/?q=%s",
        suggestUrlTemplate = "https://duckduckgo.com/ac/?q=%s&type=list",
        homepageUrl = "https://duckduckgo.com/"
    ),
    KAGI(
        label = "Kagi",
        searchUrlTemplate = "https://kagi.com/search?q=%s",
        suggestUrlTemplate = "https://kagi.com/api/autosuggest?q=%s",
        homepageUrl = "https://kagi.com/"
    ),
    BRAVE(
        label = "Brave Search",
        searchUrlTemplate = "https://search.brave.com/search?q=%s",
        suggestUrlTemplate = "https://search.brave.com/api/suggest?q=%s",
        homepageUrl = "https://search.brave.com/"
    ),
    STARTPAGE(
        label = "Startpage",
        searchUrlTemplate = "https://www.startpage.com/do/dsearch?query=%s",
        suggestUrlTemplate = null,
        homepageUrl = "https://www.startpage.com/"
    ),
    CUSTOM(
        label = "Custom",
        searchUrlTemplate = "https://www.google.com/search?q=%s",
        suggestUrlTemplate = null,
        homepageUrl = ""
    );

    fun resolveSearchTemplate(customSearchUrlTemplate: String): String {
        if (this != CUSTOM) return searchUrlTemplate
        val candidate = customSearchUrlTemplate.trim()
        val isHttpOrHttps = candidate.startsWith("https://", ignoreCase = true) ||
            candidate.startsWith("http://", ignoreCase = true)
        return if (isHttpOrHttps && candidate.contains("%s")) {
            candidate
        } else {
            searchUrlTemplate
        }
    }

    fun resolvedHomepageUrl(customSearchUrlTemplate: String): String {
        if (this != CUSTOM) return homepageUrl
        val candidate = customSearchUrlTemplate.trim()
        val isHttpOrHttps = candidate.startsWith("https://", ignoreCase = true) ||
            candidate.startsWith("http://", ignoreCase = true)
        if (!isHttpOrHttps || !candidate.contains("%s")) return ""
        return runCatching {
            val uri = java.net.URI(candidate.replace("%s", "q"))
            val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return@runCatching ""
            val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return@runCatching ""
            "$scheme://$authority/"
        }.getOrDefault("")
    }

    fun hasDistinctCustomTemplate(customSearchUrlTemplate: String): Boolean {
        if (this != CUSTOM) return false
        val trimmed = customSearchUrlTemplate.trim()
        val isHttpOrHttps = trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        return isHttpOrHttps &&
            trimmed.contains("%s") &&
            !trimmed.equals(GOOGLE.searchUrlTemplate, ignoreCase = true)
    }

    fun displayName(customSearchUrlTemplate: String): String {
        if (this != CUSTOM || !hasDistinctCustomTemplate(customSearchUrlTemplate)) return label
        val homepage = resolvedHomepageUrl(customSearchUrlTemplate)
        val host = runCatching {
            java.net.URI(homepage).host
                ?.trim()
                ?.lowercase(java.util.Locale.ROOT)
                ?.removePrefix("[")
                ?.removeSuffix("]")
                ?.removePrefix("www.")
        }.getOrNull()
        return host?.takeIf { it.isNotBlank() } ?: label
    }
}

enum class ExternalAppLinkPolicy(val label: String, val description: String) {
    ASK("Ask each time", "Prompt before opening native apps"),
    ALWAYS_IN_SWIFTFOX("Always in Swiftfox", "Keep links inside the browser"),
    NATIVE_APP("Open native apps", "Hand off supported links directly")
}

enum class WebDarkModePreference(val label: String) {
    OFF("Off"),
    FOLLOW_APP("Follow theme"),
    ALWAYS_ON("Always dark")
}

enum class ReaderFontFamily(val label: String) {
    SANS("Sans"),
    SERIF("Serif"),
    MONO("Mono")
}

enum class ReaderSurfaceMode(val label: String) {
    FOLLOW_APP("Follow app"),
    DAY("Day"),
    SEPIA("Sepia"),
    DARK("Dark"),
    AMOLED("AMOLED")
}

enum class TabAutoClearDuration(
    val label: String,
    val description: String,
    val durationMs: Long?
) {
    HOURS_24("24 hours", "After 1 day of inactivity", 24L * 60L * 60L * 1000L),
    HOURS_48("48 hours", "After 2 days of inactivity", 48L * 60L * 60L * 1000L),
    WEEK_1("1 week", "After 7 days of inactivity · Default", 7L * 24L * 60L * 60L * 1000L),
    MONTH_1("1 month", "After 30 days of inactivity", 30L * 24L * 60L * 60L * 1000L),
    NEVER("Never", "Keep open tabs until closed manually", null);

    fun isMoreAggressiveThan(previous: TabAutoClearDuration): Boolean {
        val nextMs = durationMs ?: return false
        val prevMs = previous.durationMs ?: return true
        return nextMs < prevMs
    }
}

data class PostureProfile(
    val toolbarPlacement: ToolbarPlacement,
    val defaultSiteMode: SiteMode,
    val showSpacesSidebar: Boolean = false,
    val toolbarInSidebar: Boolean = false
)

data class BrowserSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val nightSurfaceStyle: NightSurfaceStyle = NightSurfaceStyle.DARK,
    val accentPreset: AccentPreset = AccentPreset.FOX_AMBER,
    val useDynamicColor: Boolean = false,
    val appIconBackgroundMode: AppIconBackgroundMode = AppIconBackgroundMode.DARK,
    val appIconColorStyle: AppIconColorStyle = AppIconColorStyle.CHANNEL_DEFAULT,
    val appIconMatchAccent: Boolean = false,
    val syncAppIconInApp: Boolean = false,
    val webDarkMode: WebDarkModePreference = WebDarkModePreference.FOLLOW_APP,
    val darkReaderAmoled: Boolean = false,
    val darkReaderBrightness: Int = 100,
    val darkReaderContrast: Int = 100,
    val darkReaderSepia: Int = 0,
    val darkReaderSkipNativeDark: Boolean = true,
    val adblockEnabled: Boolean = true,
    val adblockCosmeticEnabled: Boolean = true,
    val userscriptsEnabled: Boolean = true,
    val readerFontFamily: ReaderFontFamily = ReaderFontFamily.SANS,
    val readerFontSizeSp: Int = 18,
    val readerLineHeight: Float = 1.6f,
    val readerSurfaceMode: ReaderSurfaceMode = ReaderSurfaceMode.FOLLOW_APP,
    val foldedProfile: PostureProfile = PostureProfile(
        toolbarPlacement = ToolbarPlacement.SPLIT,
        defaultSiteMode = SiteMode.MOBILE,
        showSpacesSidebar = false
    ),
    val unfoldedProfile: PostureProfile = PostureProfile(
        toolbarPlacement = ToolbarPlacement.TOP,
        defaultSiteMode = SiteMode.MOBILE,
        showSpacesSidebar = true
    ),
    val searchEngine: SearchEngineId = SearchEngineId.GOOGLE,
    val customSearchUrlTemplate: String = "https://www.google.com/search?q=%s",
    val searchSuggestionsEnabled: Boolean = true,
    val httpsOnlyMode: Boolean = true,
    val externalAppLinkPolicy: ExternalAppLinkPolicy = ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX,
    val pullToRefreshEnabled: Boolean = true,
    val swipeUrlBarSwitchTabs: Boolean = true,
    val hideToolbarsOnScroll: Boolean = true,
    val confirmClosePinnedOnSecondTap: Boolean = true,
    val confirmExitOnBack: Boolean = false,
    val tabAutoClearDuration: TabAutoClearDuration = TabAutoClearDuration.WEEK_1,
    val backgroundMediaEnabled: Boolean = false,
    val pictureInPictureEnabled: Boolean = false,
    val blockThirdPartyCookies: Boolean = false,
    val allowExternalFaviconFallback: Boolean = false,
    val syncBookmarksEnabled: Boolean = true,
    val syncHistoryEnabled: Boolean = true,
    val syncTabsEnabled: Boolean = true,
    val syncZenSpacesEnabled: Boolean = true,
    val syncSwiftfoxEnabled: Boolean = true,
    val syncPeriodicIntervalMinutes: Int = 60,
    val syncLastTimestampMs: Long = 0L,
    val swiftfoxSettingsUpdatedAtMs: Long = 0L,
    val syncLocalHistorySeeded: Boolean = false,
    val syncZenSeparateEssentials: Boolean? = null,
    val syncHasConnectedAccount: Boolean = false,
    val hasSeededDefaults: Boolean = false,
    val hasClearedLegacyWebDarkOverrides: Boolean = false,
    val hasMigratedUnfoldedDefaultSiteMode: Boolean = false
) {
    fun profileFor(posture: DevicePosture): PostureProfile = when (posture) {
        DevicePosture.FOLDED -> foldedProfile
        DevicePosture.UNFOLDED -> unfoldedProfile
    }

    fun resolvedSearchTemplate(engineOverride: SearchEngineId? = null): String {
        return (engineOverride ?: searchEngine).resolveSearchTemplate(customSearchUrlTemplate)
    }

    fun resolveAppIcon(isChromeDark: Boolean, isBetaBuild: Boolean): ResolvedAppIcon {
        val isLightBackground = when (appIconBackgroundMode) {
            AppIconBackgroundMode.DARK -> false
            AppIconBackgroundMode.LIGHT -> true
            AppIconBackgroundMode.FOLLOW_THEME -> !isChromeDark
        }
        val effectiveStyle = if (appIconMatchAccent) {
            when (accentPreset) {
                AccentPreset.FOX_AMBER -> AppIconColorStyle.FOX_AMBER
                AccentPreset.MIDNIGHT_INDIGO -> AppIconColorStyle.MIDNIGHT_INDIGO
                AccentPreset.FOREST -> AppIconColorStyle.FOREST
                AccentPreset.MONOCHROME -> AppIconColorStyle.MONOCHROME
            }
        } else {
            appIconColorStyle
        }
        val palette = when (effectiveStyle) {
            AppIconColorStyle.CHANNEL_DEFAULT -> {
                if (isBetaBuild) AppIconPalette.BETA_VIOLET else AppIconPalette.FOX_AMBER
            }
            AppIconColorStyle.FOX_AMBER -> AppIconPalette.FOX_AMBER
            AppIconColorStyle.MIDNIGHT_INDIGO -> AppIconPalette.MIDNIGHT_INDIGO
            AppIconColorStyle.FOREST -> AppIconPalette.FOREST
            AppIconColorStyle.MONOCHROME -> AppIconPalette.MONOCHROME
        }
        val usesChannelDefaultAlias = effectiveStyle == AppIconColorStyle.CHANNEL_DEFAULT ||
            (!isBetaBuild && effectiveStyle == AppIconColorStyle.FOX_AMBER)
        return ResolvedAppIcon(
            palette = palette,
            isLightBackground = isLightBackground,
            usesChannelDefaultAlias = usesChannelDefaultAlias
        )
    }
}

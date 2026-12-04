package app.overbay.swiftfox.ui.sheets

import app.overbay.swiftfox.data.db.SiteOverrideEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteShieldSheetTest {

    @Test
    fun returnsZeroForNullOrDefaultOverrideWithoutZappedRules() {
        val defaultOverride = SiteOverrideEntity(host = "example.com")
        assertTrue(defaultOverride.isDefault())
        assertEquals(0, countActiveSiteRules(override = null, zappedRuleCount = 0))
        assertEquals(0, countActiveSiteRules(override = defaultOverride, zappedRuleCount = 0))
        assertEquals(3, countActiveSiteRules(override = defaultOverride, zappedRuleCount = 3))
    }

    @Test
    fun countsAllSiteOverrideFieldsIncludingPermissionsAndExternalAppPolicy() {
        val fullOverride = SiteOverrideEntity(
            host = "example.com",
            siteModeOverride = "DESKTOP",
            httpsOnlyBypass = true,
            externalAppPolicyOverride = "NEVER",
            allowCamera = true,
            allowMic = false,
            allowLocation = true,
            allowNotifications = false,
            allowProtectedMedia = true,
            javascriptEnabled = false,
            webDarkModeOverride = true,
            adblockDisabled = true,
            cookiesEnabled = false,
            customUserAgent = "CustomAgent/1.0"
        )
        assertFalse(fullOverride.isDefault())
        assertEquals(13, countActiveSiteRules(override = fullOverride, zappedRuleCount = 0))
        assertEquals(15, countActiveSiteRules(override = fullOverride, zappedRuleCount = 2))
    }

    @Test
    fun countsPermissionOnlyOverridesAsNonZero() {
        val permissionOnly = SiteOverrideEntity(
            host = "meet.example.com",
            allowCamera = true,
            allowMic = true,
            externalAppPolicyOverride = "ALWAYS"
        )
        assertFalse(permissionOnly.isDefault())
        assertEquals(3, countActiveSiteRules(override = permissionOnly, zappedRuleCount = 0))
    }
}

package com.apkupdateross

import com.apkupdateross.ui.screen.RefreshHost
import com.apkupdateross.ui.screen.canUseInstallButton
import com.apkupdateross.ui.screen.isInstallButtonVisible
import com.apkupdateross.ui.screen.refreshHost
import org.junit.Assert.*
import org.junit.Test

class MorphRefreshTest {
    @Test fun visibilityUsesClippedHeightAcrossDensities() {
        for (scale in 1..5) {
            val h = 48 * scale
            assertTrue(isInstallButtonVisible(-h / 4, h, 0, 800))
            assertFalse(isInstallButtonVisible(-h / 4 - 1, h, 0, 800))
            assertTrue(isInstallButtonVisible(-h / 4 - 8, h, -8, 800))
        }
    }

    @Test fun clippedBottomAndUnmeasuredItemsFallBack() {
        assertFalse(isInstallButtonVisible(70, 48, 0, 100))
        assertFalse(isInstallButtonVisible(0, 0, 0, 100))
        assertFalse(isInstallButtonVisible(0, 48, 0, 0))
        assertFalse(isInstallButtonVisible(-80, 48, 0, 100))
    }

    @Test fun scrollingSwitchesBetweenExclusiveHosts() {
        val hosts = listOf(true, false, true).map { refreshHost(false, 5, it) }
        assertEquals(listOf(RefreshHost.BUTTON, RefreshHost.FLOATING, RefreshHost.BUTTON), hosts)
    }

    @Test fun emptyOrFilteredResultsIgnoreOldGridMeasurements() {
        assertEquals(RefreshHost.FLOATING, refreshHost(false, 0, true))
        assertEquals(RefreshHost.FLOATING, refreshHost(false, 0, false))
    }

    @Test fun transfersSuppressOverlayAndLeaveCancelAvailable() {
        for (visible in listOf(true, false)) {
            assertEquals(RefreshHost.NONE, refreshHost(true, 3, visible))
            assertEquals(RefreshHost.NONE, refreshHost(true, 0, visible))
        }
        assertTrue(canUseInstallButton(cancelling = true, count = 0, active = true, settled = false))
    }

    @Test fun installRequiresIdleRefreshAndCompletedExpansion() {
        assertFalse(canUseInstallButton(false, 2, true, true))
        assertFalse(canUseInstallButton(false, 2, false, false))
        assertFalse(canUseInstallButton(false, 0, false, true))
        assertTrue(canUseInstallButton(false, 2, false, true))
    }
}

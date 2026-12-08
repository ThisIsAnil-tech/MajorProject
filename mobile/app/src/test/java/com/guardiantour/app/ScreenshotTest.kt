package com.guardiantour.app

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.guardiantour.app.data.Headline
import com.guardiantour.app.data.NewsDetail
import com.guardiantour.app.data.Place
import com.guardiantour.app.data.RiskDto
import com.guardiantour.app.data.WeatherObs
import com.guardiantour.app.mesh.MeshRouter
import com.guardiantour.app.service.MonitorState
import com.guardiantour.app.ui.AuthScreen
import com.guardiantour.app.ui.ContactsScreen
import com.guardiantour.app.ui.CountdownOverlay
import com.guardiantour.app.ui.OnboardingScreen
import com.guardiantour.app.sos.SosManager
import com.guardiantour.app.protocol.Trigger
import com.guardiantour.app.ui.GuardianTheme
import com.guardiantour.app.ui.MainTabs
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the main screens to PNG (app/build/outputs/roborazzi/) with made-up sample state,
 * to check layout without a device. Opt-in:
 *   ./gradlew testDebugUnitTest -Pscreenshots --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h2200dp-xhdpi")
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var c: AppContainer

    @Before fun setUp() {
        assumeTrue("screenshots are opt-in (-Pscreenshots)", System.getProperty("gt.screenshots") == "true")
        c = AppContainer(ApplicationProvider.getApplicationContext())
        MonitorState.flow.value = MonitorState(
            running = true, audioActive = true, lastDistress = 0.18f, lastLabel = "SCREAM", lastInferenceMs = 14,
            threshold = 0.51f, risk = 61, riskUpdatedAt = 1, gpsActive = true, stillCount = 0, zonesCached = 3,
            meshActive = true, meshNeighbours = 2, meshWaiting = 0, meshRelayed = 1, meshMyHops = 2,
            meshLastRelayAt = 1_765_000_000_000,
            meshPeers = listOf(
                MeshRouter.Peer("a91f02", hasConnectivity = false, hopsToGateway = 1, cost = 2),
                MeshRouter.Peer("7c3e55", hasConnectivity = false, hopsToGateway = null, cost = 8),
            ),
        )
        c.riskDetail.value = RiskDto(
            risk = 61, components = mapOf("hist" to 20, "weather" to 40, "news" to 50), inHighRiskZone = false,
            zone = null, weightsUsed = mapOf("hist" to 0.25, "weather" to 0.40, "news" to 0.35),
            weather = WeatherObs(windKmh = 38.0, rainMm = 4.2, visibilityM = 3500.0),
            news = NewsDetail(
                place = Place("Rudraprayag", "Uttarakhand"), articles = 5, windowHours = 72,
                headlines = listOf(
                    Headline("Sample headline: landslide blocks highway near Kedarnath", "https://example.org/1", "example.org"),
                    Headline("Sample headline: pilgrims stranded after heavy rain", "https://example.org/2", "example.org"),
                ),
            ),
        )
        c.riskDetailAt.value = 1_765_000_000_000
    }

    private fun shoot(tab: Int, name: String) {
        compose.setContent { GuardianTheme { MainTabs(c, onContacts = {}, initialTab = tab) } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun hub() = shoot(0, "1-safety-hub")
    @Test fun risk() = shoot(1, "2-risk")
    @Test fun mesh() = shoot(2, "3-mesh")
    @Test fun settings() = shoot(3, "4-settings")
    @Test fun custom() {
        compose.setContent { GuardianTheme { com.guardiantour.app.ui.CustomScreen(c, onDone = {}) } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/9-custom.png")
    }

    @Test fun login() {
        compose.setContent { GuardianTheme { AuthScreen(c, onCustom = {}) } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/5-login.png")
    }

    @Test fun contacts() {
        compose.setContent { GuardianTheme { ContactsScreen(c, onBack = {}) } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/6-contacts.png")
    }

    @Test fun onboarding() {
        compose.setContent { GuardianTheme { OnboardingScreen {} } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/7-onboarding.png")
    }

    @Test fun countdown() {
        compose.setContent { GuardianTheme { CountdownOverlay(SosManager.Pending(Trigger.SCREAM, 91, 7), onCancel = {}, onSendNow = {}) } }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/8-countdown.png")
    }
}

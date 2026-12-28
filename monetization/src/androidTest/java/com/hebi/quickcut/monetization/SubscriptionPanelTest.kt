package com.hebi.quickcut.monetization

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class SubscriptionPanelTest {
    @get:Rule val rule = createComposeRule()
    private val screen = mutableStateOf(StoreState())
    private val rates = rates(listOf(
        Rate("monthly", "P1M", "₩1,000", 1_000_000_000, "KRW", "m"),
        Rate("yearly", "P1Y", "₩9,900", 9_900_000_000, "KRW", "y"),
        Rate("lifetime", "once", "₩20,000", 20_000_000_000, "KRW", "l"),
    ))
    private var selected: Plan? = null
    private var restored = false
    private var managed = false
    private var privacy = false

    private fun mount(state: StoreState, large: Boolean = false) {
        screen.value = state
        rule.setContent {
            val scheme = if (large) darkColorScheme(
                primary = Color(0xFFF1F1F1), onPrimary = Color(0xFF121212),
                outline = Color(0xFF666666), onSurfaceVariant = Color(0xFFF4F4F4), surface = Color(0xFF1C1C1C), onSurface = Color(0xFFF4F4F4),
            ) else lightColorScheme(
                primary = Color(0xFF1C1C1C), onPrimary = Color.White,
                outline = Color(0xFF999999), onSurfaceVariant = Color(0xFF171717), surface = Color.White, onSurface = Color(0xFF171717),
            )
            MaterialTheme(colorScheme = scheme) {
                Surface {
                    val density = Density(LocalDensity.current.density, if (large) 1.65f else 1f)
                    CompositionLocalProvider(LocalDensity provides density) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            SubscriptionPanel(screen.value, true, false, false,
                                onChoose = { selected = it }, onRestore = { restored = true },
                                onPrivacy = { privacy = true }, onManage = { managed = true })
                        }
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        val folder = checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(folder, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun showsPlayLabelsAndRoutesTheThreeButtonsIndependently() {
        mount(StoreState(Access.Free, rates))
        rule.onNodeWithText("결제되지 않습니다.", substring = true).assertIsDisplayed()
        assertFalse(BuildConfig.PLAY_CHECKOUT_ENABLED)
        capture("offers")
        listOf("₩1,000" to Plan.MONTHLY, "₩9,900" to Plan.YEARLY, "₩20,000" to Plan.LIFETIME)
            .forEach { (price, expected) ->
                rule.onNodeWithText(price, substring = true).performScrollTo().assertIsDisplayed().performClick()
                rule.runOnIdle { assertEquals(expected, selected) }
            }
        rule.onNodeWithText("구매 복원").performScrollTo().performClick()
        rule.onNodeWithText("광고 개인정보 선택 변경").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(restored && privacy) }
    }

    @Test fun paidAndPendingCannotPurchaseAgainAndManagementIsReachable() {
        mount(StoreState(Access.Pending, rates), large = true)
        rule.onNodeWithText("₩", substring = true).assertDoesNotExist()
        rule.runOnIdle { screen.value = StoreState(Access.Verified(Plan.YEARLY, 1893542400000, false), rates) }
        rule.onNodeWithText("이용 종료일", substring = true).assertIsDisplayed()
        rule.onNodeWithText("₩", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Play에서 구독 관리").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(managed) }
        rule.runOnIdle { screen.value = StoreState(Access.Lifetime(true), rates) }
        rule.onNodeWithText("자동으로 취소되지", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("₩", substring = true).assertDoesNotExist()
        capture("lifetime-dark")
    }

    @Test fun unavailableStateAllowsRetryButBusyStateLocksCheckoutAndRestore() {
        mount(StoreState(Access.Unknown))
        rule.onNodeWithText("구매 복원").performScrollTo().performClick()
        rule.runOnIdle {
            assertTrue(restored)
            screen.value = StoreState(Access.Free, rates, busy = true)
        }
        rule.onNodeWithText("구매 복원").assertIsNotEnabled()
        rule.onNodeWithText("₩", substring = true).assertDoesNotExist()
    }

    @Test fun malformedResponsesAndFakeSubscriptionLifetimesAreRejected() {
        assertEquals(Access.Unknown, parseVerification("not JSON", PRODUCT))
        assertEquals(Access.Unknown, parseVerification("""{"status":"lifetime"}""", PRODUCT))
        assertEquals(Access.Unknown, parseVerification("""{"status":"verified","plan":"yearly"}""", PRODUCT))
        assertEquals(Access.Lifetime(false), parseVerification("""{"status":"lifetime"}""", PERMANENT))
        assertEquals(Access.Verified(Plan.YEARLY, 1893542400000, true),
            parseVerification("""{"status":"verified","plan":"yearly","expiresMs":1893542400000,"renewing":true}""", PRODUCT))
    }
}

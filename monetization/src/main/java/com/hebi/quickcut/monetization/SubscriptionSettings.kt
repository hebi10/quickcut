package com.hebi.quickcut.monetization

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.text.DateFormat
import java.util.Date

/** Scope one instance above the host's tabs. Only for isolated testing, never a release entry point. */
class QuickCutTestSession internal constructor(
    internal val billing: PlaySubscriptions,
    internal val privacy: Privacy,
    internal val activity: Activity,
)

@Composable
fun rememberQuickCutTestSession(activity: Activity, verification: TestVerification): QuickCutTestSession {
    val session = remember(activity, verification) {
        QuickCutTestSession(PlaySubscriptions(activity, verification), Privacy(activity), activity)
    }
    DisposableEffect(session) {
        onDispose {
            session.billing.close()
            session.privacy.close()
        }
    }
    LifecycleResumeEffect(session) {
        session.billing.resumed()
        session.privacy.request()
        onPauseOrDispose { session.billing.paused() }
    }
    return session
}

/** The host supplies true only when Home is the topmost surface, with no editor or dialog open. */
@Composable
fun QuickCutTestSession.HomeFooter(homeVisible: Boolean) {
    val state = billing.state
    val eligible = homeVisible && state.access == Access.Free && !state.busy
    LifecycleResumeEffect(privacy, eligible) {
        privacy.homeVisibility(eligible)
        onPauseOrDispose { privacy.homeVisibility(false) }
    }
    HomeBanner(state.access, eligible, privacy.allowed)
}

/** Place inside the existing scrolling settings column. */
@Composable
fun QuickCutTestSession.AdFreeSettings() {
    var manageFailed by remember(this) { mutableStateOf(false) }
    SubscriptionPanel(
        state = billing.state,
        privacyRequired = privacy.required || privacy.failed,
        privacyBusy = privacy.presenting,
        privacyFailed = privacy.failed,
        onChoose = billing::buy,
        onRestore = billing::refresh,
        onPrivacy = privacy::change,
        onManage = {
            val url = "https://play.google.com/store/account/subscriptions".toUri()
                .buildUpon().appendQueryParameter("sku", PRODUCT)
                .appendQueryParameter("package", "com.hebi.quickcut").build()
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, url))
                manageFailed = false
            } catch (_: ActivityNotFoundException) {
                manageFailed = true
            }
        },
    )
    if (manageFailed) Text("Play 스토어의 결제 및 정기 결제에서 구독을 관리해 주세요.")
}

@Composable
internal fun SubscriptionPanel(
    state: StoreState,
    privacyRequired: Boolean,
    privacyBusy: Boolean,
    privacyFailed: Boolean,
    onChoose: (Plan) -> Unit,
    onRestore: () -> Unit,
    onPrivacy: () -> Unit,
    onManage: () -> Unit,
) {
    val control = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    val shape = RoundedCornerShape(8.dp)
    val access = state.access
    val status = when {
        state.busy -> "Google Play에서 결제를 확인하고 있습니다."
        access is Access.Lifetime -> if (access.alsoSubscribed) {
            "광고 영구 제거가 적용됐습니다. 기존 구독은 자동으로 취소되지 않습니다. Play에서 확인해 주세요."
        } else {
            "광고 영구 제거가 적용됐습니다. 다시 결제할 필요가 없습니다."
        }
        access is Access.Verified -> {
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(access.expiresMs))
            val period = if (access.plan == Plan.MONTHLY) "월간" else "연간"
            val end = if (access.renewing) "다음 갱신일" else "이용 종료일"
            "$period 구독으로 홈 광고를 숨겼습니다. $end $date"
        }
        access == Access.Checking -> "구매 내역을 확인하고 있습니다."
        access == Access.Unknown -> "구매 내역을 확인할 수 없습니다. Play 계정과 연결 상태를 확인해 주세요."
        access == Access.Pending -> "결제 대기 중입니다. 승인되면 홈 광고가 사라집니다."
        state.prices.isEmpty() -> "현재 이용할 수 있는 요금제가 없습니다."
        else -> "홈 하단의 광고를 숨깁니다. 편집 도구는 계속 무료로 이용할 수 있습니다."
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("광고 제거", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        Text(status, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (access == Access.Free && state.prices.isNotEmpty() && !state.busy) {
            if (!BuildConfig.PLAY_CHECKOUT_ENABLED) {
                Text("테스트 화면입니다. 요금을 선택해도 결제되지 않습니다.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (state.prices.keys.any { it != Plan.LIFETIME }) {
                Text("월간·연간 구독은 취소할 때까지 자동 갱신됩니다. Google Play에서 언제든 취소할 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall)
            }
            for (plan in Plan.entries) {
                val price = state.prices[plan]?.price ?: continue
                val label = when (plan) {
                    Plan.MONTHLY -> "월간 구독 · 매월"
                    Plan.YEARLY -> "연간 구독 · 매년"
                    Plan.LIFETIME -> "광고 영구 제거 · 1회 결제"
                }
                OutlinedButton(
                    onClick = { onChoose(plan) }, modifier = control,
                    enabled = access.canStart(plan, state.prices, state.busy) && !privacyBusy,
                    shape = shape,
                ) { Text("$label $price") }
            }
        }
        if (access is Access.Verified || access == Access.Pending || access == Access.Unknown ||
            (access is Access.Lifetime && access.alsoSubscribed)) {
            Button(onClick = onManage, modifier = control, shape = shape) { Text("Play에서 구독 관리") }
        }
        state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        TextButton(onClick = onRestore, modifier = control, shape = shape,
            enabled = !state.busy && access != Access.Checking && !privacyBusy) { Text("구매 복원") }
        if (privacyRequired) {
            TextButton(onClick = onPrivacy, modifier = control, shape = shape,
                enabled = !privacyBusy && !state.busy) {
                Text(if (privacyFailed) "광고 개인정보 설정 다시 시도" else "광고 개인정보 선택 변경")
            }
        }
    }
}

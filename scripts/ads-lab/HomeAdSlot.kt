package com.hebi.quickcut.ui

import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hebi.ads.preview.BannerContext
import com.hebi.ads.preview.HomeBannerPreview

/** Private debug preview only. Opt-in lasts for this instance of the studio. */
internal class DemoSession {
    var enabled by mutableStateOf(false)
    var options by mutableStateOf(false)
    var preview: HomeBannerPreview? = null
}

@Composable
internal fun DemoSettings(session: DemoSession) {
    Text("성인 테스터만 참여할 수 있습니다. 홈에서 Google의 테스트 광고를 요청합니다.",
        style = MaterialTheme.typography.bodySmall, color = LocalCutPalette.current.secondaryText)
    TextButton(onClick = { session.enabled = !session.enabled },
        modifier = Modifier.heightIn(min = CutSizes.touchTarget).testTag("demo-ad-toggle")) {
        Text(if (session.enabled) "테스트 광고 끄기" else "성인임을 확인하고 테스트 광고 켜기")
    }
    if (session.options) {
        TextButton(onClick = { session.preview?.showPrivacyOptions() },
            modifier = Modifier.heightIn(min = CutSizes.touchTarget)) {
            Text("광고 개인정보 선택")
        }
    }
}

@Composable
internal fun HomeAdSlot(session: DemoSession, home: Boolean) {
    val host = LocalActivity.current as? ComponentActivity ?: return
    val focused = LocalWindowInfo.current.isWindowFocused
    val show = session.enabled && home && focused
    val state = BannerContext(enabledByTester = session.enabled, adultConfirmed = session.enabled,
        idleHome = show)
    // Keep the controller for the settings privacy button, detach its view off home.
    val container = remember(host) { FrameLayout(host) }
    DisposableEffect(host, session) {
        val preview = HomeBannerPreview(host, container) { session.options = it }
        session.preview = preview
        onDispose {
            preview.close()
            session.preview = null
        }
    }
    SideEffect { session.preview?.update(state) }
    if (show) {
        AndroidView(factory = { container },
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("demo-ad-slot"))
    }
}

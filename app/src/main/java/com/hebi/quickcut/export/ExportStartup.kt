package com.hebi.quickcut.export

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

/** Only our own readiness deadline is a startup error. Caller cancellation propagates. */
internal suspend fun awaitExportStartup(ready: Deferred<Unit>, timeoutMs: Long = 10_000L) {
    withTimeoutOrNull(timeoutMs) { ready.await() }
        ?: error("저장 서비스가 제시간에 시작되지 않았습니다. 앱을 열고 다시 시도해 주세요.")
}

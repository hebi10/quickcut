package com.hebi.quickcut.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportStartupTest {
    @Test fun stalledServiceReportsAStartupFailureWithoutCancellingTheCaller() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val failure = runCatching { awaitExportStartup(ready, timeoutMs = 10L) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException && failure !is CancellationException)
        assertTrue(failure?.message?.contains("저장 서비스") == true)
        ready.complete(Unit)
        awaitExportStartup(ready)
    }

    @Test fun actualCancellationAndServiceErrorsPropagate() = runBlocking {
        val cancelled = CompletableDeferred<Unit>().apply { cancel() }
        assertTrue(runCatching { awaitExportStartup(cancelled) }.exceptionOrNull() is CancellationException)
        val rejected = CompletableDeferred<Unit>().apply { completeExceptionally(SecurityException("denied")) }
        assertTrue(runCatching { awaitExportStartup(rejected) }.exceptionOrNull() is SecurityException)
    }
}

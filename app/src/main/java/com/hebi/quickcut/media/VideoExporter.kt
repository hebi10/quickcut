package com.hebi.quickcut.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.hebi.quickcut.editor.EditTimeline
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(UnstableApi::class, ExperimentalApi::class)
class VideoExporter(private val context: Context) {
    suspend fun export(
        timeline: EditTimeline,
        onProgress: (Int?) -> Unit,
        onFinalizing: () -> Unit,
        saveDateMode: SaveDateMode = SaveDateMode.CURRENT,
        outputBaseName: String? = null,
        exportMode: ExportMode = ExportMode.ALLOW_REENCODE,
        outputQuality: ExportQualitySettings = ExportQualitySettings(),
        onOutputCreated: (Uri) -> Unit = {},
        onCommitted: (Uri) -> Unit = {},
        resolvedOriginalDate: OriginalTimestamp? = null,
        onReport: (ExportReport) -> Unit = {},
        onDiagnostics: (ExportDiagnostics) -> Unit = {},
        onStage: (ExportStage) -> Unit = {},
        onDiagnosticStarted: (String) -> Unit = {},
    ): Uri {
        val diagnostic = ExportDiagnosticStore.begin(context, timeline)
        runCatching { onDiagnosticStarted(diagnostic.operationId) }
        val main = Handler(Looper.getMainLooper())
        var displayedStage: ExportStage? = null
        val stage: (ExportStage) -> Unit = { value ->
            diagnostic.stage(value)
            val update = Runnable {
                if (displayedStage != value) {
                    displayedStage = value
                    runCatching { onProgress(null) }
                    runCatching { onStage(value) }
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) update.run() else main.post(update)
        }
        try {
            stage(ExportStage.PREPARING)
            try { diagnostic.inspect(timeline) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Optional diagnostics must not prevent an export. */ }
            val output = exportInternal(timeline, onProgress,
                onFinalizing = { stage(ExportStage.PUBLISHING); onFinalizing() },
                saveDateMode, outputBaseName, exportMode, outputQuality,
                onOutputCreated, onCommitted, resolvedOriginalDate,
                onReport = { diagnostic.report(it); onReport(it) },
                onDiagnostics = { diagnostic.reasons(it); onDiagnostics(it) }, onStage = stage)
            stage(ExportStage.COMPLETE)
            diagnostic.finish("완료")
            return output
        } catch (cancelled: CancellationException) {
            diagnostic.finish("취소", cancelled)
            throw cancelled
        } catch (error: Exception) {
            diagnostic.finish("실패", error)
            throw error
        }
    }

    private suspend fun exportInternal(
        timeline: EditTimeline,
        onProgress: (Int?) -> Unit,
        onFinalizing: () -> Unit,
        saveDateMode: SaveDateMode,
        outputBaseName: String?,
        exportMode: ExportMode,
        outputQuality: ExportQualitySettings,
        onOutputCreated: (Uri) -> Unit,
        onCommitted: (Uri) -> Unit,
        resolvedOriginalDate: OriginalTimestamp?,
        onReport: (ExportReport) -> Unit,
        onDiagnostics: (ExportDiagnostics) -> Unit,
        onStage: (ExportStage) -> Unit,
    ): android.net.Uri {
        require(!timeline.isEmpty) { "편집할 영상이 없습니다." }
        require(timeline.clips.all { it.durationUs >= 100_000L }) { "저장할 영상 구간은 0.1초 이상이어야 합니다." }
        val startedAt = SystemClock.elapsedRealtime()
        var diagnostics = ExportDiagnostics()
        suspend fun showDiagnostics() {
            withContext(Dispatchers.Main.immediate) {
                try { onDiagnostics(diagnostics) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Log.w("QuickCutExport", "Could not display processing reasons", error) }
            }
        }
        val expectedDurationMs = timeline.totalDurationMs
        val expectAudio = timeline.clips.any { !it.muted && it.hasAudio }
        val outputPlan = if (outputQuality.isAutomatic) null else {
            val assessment = ExportQualityInspector.inspect(context, timeline, outputQuality)
            assessment.plan ?: throw IOException(assessment.error
                ?: "선택한 출력 품질을 적용할 수 없습니다.")
        }
        val hasEffects = timeline.clips.any {
            it.crop != null || it.textLayers.isNotEmpty() ||
                (it.hasAudio && !it.muted && !it.audio.isDefault)
        }
        if ((outputPlan != null || hasEffects) && exportMode == ExportMode.FAST_ONLY) {
            throw ReencodeRequiredException(
                "화면 비율·크롭 또는 출력 품질을 변경하려면 재인코딩 동의가 필요합니다.")
        }
        ExportInputPreflight.inspect(context, timeline, checkSamples = false)?.let {
            throw ExportInputException(it, timeline.clips.size)
        }
        val originalDate = if (saveDateMode == SaveDateMode.ORIGINAL) {
            withContext(Dispatchers.IO) {
                resolvedOriginalDate ?: OriginalMediaDates.resolve(context, Uri.parse(timeline.clips.first().uri))
                    ?: throw IOException(
                        "원본에 확인 가능한 촬영/수정 날짜가 없어 원본 날짜로 저장할 수 없습니다."
                    )
            }
        } else null
        val outputTimestampMs = originalDate?.epochMs ?: System.currentTimeMillis()

        // Fast path: a single unmodified MP4 clip with a safe sync-sample boundary.
        // Original dates change MP4 headers, not compressed pictures.
        onStage(ExportStage.ANALYZING)
        if (outputPlan == null && !hasEffects && timeline.clips.size == 1) {
            val clip = timeline.clips.first()
            val inspection = withContext(Dispatchers.IO) {
                FastMp4Trimmer.inspect(context, clip)
            }
            val plan = inspection.plan
            if (plan == null) {
                diagnostics = diagnostics.copy(copyReason =
                    FastExportReason.fromCopyReasonName(inspection.reason?.name) ?: FastExportReason.UNKNOWN)
                showDiagnostics()
            }
            if (plan != null) {
                onStage(ExportStage.COPYING)
                val output = try {
                    try {
                        GalleryWriter(context).saveDirectDescriptor(
                            outputBaseName = outputBaseName,
                            expectedDurationMs = clip.durationMs,
                            expectAudio = !clip.muted && clip.hasAudio,
                            writer = { destination ->
                                FastMp4Trimmer.write(context, plan, destination.fileDescriptor, onProgress)
                            },
                            onFinalizing = onFinalizing,
                            estimatedOutputBytes = withContext(Dispatchers.IO) {
                                ExportStorage.estimateOutputBytes(context, timeline, directWrite = true)
                            },
                            onOutputCreated = onOutputCreated,
                            onCommitted = onCommitted,
                            onValidating = { onStage(ExportStage.VALIDATING) },
                            originalTimestampMs = originalDate?.epochMs,
                        )
                    } catch (unsupported: FastTrimUnavailableException) {
                        if (originalDate == null) throw unsupported
                        saveDatedCopy(timeline, plan, originalDate.epochMs, outputBaseName,
                            onProgress, onFinalizing, onOutputCreated, onCommitted, onStage)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unsupported: FastTrimUnavailableException) {
                    diagnostics = diagnostics.copy(copyReason = FastExportReason.COPY_FAILED)
                    showDiagnostics()
                    Log.w("QuickCutExport", "Fast remux unsupported; using Media3", unsupported)
                    null
                }
                if (output != null) {
                    Log.i(
                        "QuickCutExport",
                        "method=fast_remux elapsedMs=" +
                            (SystemClock.elapsedRealtime() - startedAt) +
                            " startShiftUs=" + (plan.startUs - clip.startUs),
                    )
                    // Publication already succeeded. Reporting must never enter the
                    // remux-fallback catch and start another export of the same clip.
                    reportPublished(
                        ExportReport(ExportMethod.ORIGINAL_COPY, SystemClock.elapsedRealtime() - startedAt),
                        onReport,
                    )
                    return output
                }
            }
        } else if (timeline.clips.size > 1) {
            diagnostics = diagnostics.copy(copyReason = FastExportReason.MULTIPLE_CLIPS)
            showDiagnostics()
        }

        withContext(Dispatchers.IO) {
            val estimate = ExportStorage.estimateOutputBytes(context, timeline, directWrite = false)
            ExportStorage.requireSpace(context, outputPlan?.storageEstimate(estimate) ?: estimate, directWrite = false)
        }
        // Merely choose a unique path here. Creating a temp file in a cancellable
        // withContext can lose the cleanup handle while dispatching back to Main.
        val temporary = File(context.cacheDir, "quickcut_" + UUID.randomUUID().toString() + ".mp4")
        try {
            var nativeReason: FastExportReason? = null
            val nativeEligible = outputPlan == null && !hasEffects
            if (nativeEligible) onStage(ExportStage.NATIVE_PROCESSING)
            // The native muxer reopens its output by path. On newer Android,
            // MediaStore can deny that reopen even while its descriptor is writable.
            val supportsNativePendingOutput = Build.VERSION.SDK_INT == Build.VERSION_CODES.Q
            if (nativeEligible && supportsNativePendingOutput &&
                NativeSmartCutPlan.unavailableReason(timeline) == null
            ) {
                var pendingResult: NativeSmartCutResult? = null
                val direct = try {
                    GalleryWriter(context).saveLazyDescriptor(
                        outputBaseName = outputBaseName,
                        expectedDurationMs = expectedDurationMs,
                        expectAudio = expectAudio,
                        writer = { openDestination ->
                            pendingResult = NativeSmartCutTrimmer.tryExport(
                                context, timeline, temporary, onProgress,
                                onUnavailable = { nativeReason = it },
                                copyVideoOnly = exportMode == ExportMode.FAST_ONLY,
                                openPendingDestinationFd = { openDestination().fd },
                            ) ?: throw FastTrimUnavailableException("Native pending export declined")
                        },
                        onFinalizing = onFinalizing,
                        estimatedOutputBytes = withContext(Dispatchers.IO) {
                            ExportStorage.estimateOutputBytes(context, timeline, directWrite = true)
                        },
                        onOutputCreated = onOutputCreated,
                        onCommitted = onCommitted,
                        onValidating = { onStage(ExportStage.VALIDATING) },
                        originalTimestampMs = originalDate?.epochMs,
                    )
                } catch (unsupported: FastTrimUnavailableException) {
                    Log.d("QuickCutExport", "Native pending output declined", unsupported)
                    null
                }
                if (direct != null) {
                    reportPublished(ExportReport(
                        nativeExportMethod(checkNotNull(pendingResult), expectAudio),
                        SystemClock.elapsedRealtime() - startedAt, diagnostics = diagnostics,
                    ), onReport)
                    return direct
                }
            }
            // A source-level refusal is independent of the output descriptor.
            // Retry in private storage only when the destination may be the issue.
            val stagedAllowed = nativeReason == null || nativeReason == FastExportReason.OUTPUT_VALIDATION
            val nativeResult = if (!nativeEligible || !stagedAllowed) null else try {
                    NativeSmartCutTrimmer.tryExport(context, timeline, temporary, onProgress,
                        onUnavailable = { nativeReason = it },
                        copyVideoOnly = exportMode == ExportMode.FAST_ONLY)
                        ?.also {
                            onStage(ExportStage.VALIDATING)
                            withContext(Dispatchers.IO) {
                                originalDate?.let { Mp4HeaderDates.update(temporary, it.epochMs) }
                                MediaReader.validateExport(temporary, expectedDurationMs, expectAudio, originalDate?.epochMs)
                            }
                        }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (invalidOutput: IOException) {
                    Log.w("QuickCutExport", "Native output validation failed; using exact Media3 export",
                        invalidOutput)
                    nativeReason = FastExportReason.OUTPUT_VALIDATION
                    null
                }
            val media3Result = if (nativeResult == null) {
                if (outputPlan == null && !hasEffects) {
                    diagnostics = diagnostics.copy(smartCutReason = nativeReason ?: FastExportReason.UNKNOWN)
                    showDiagnostics()
                }
                if (exportMode == ExportMode.FAST_ONLY) {
                    throw ReencodeRequiredException(
                        "고속 저장을 완료하지 못했습니다. 선택한 구간을 유지하며 정확한 위치로 자동 저장을 선택할 수 있습니다.")
                }
                withContext(Dispatchers.IO) {
                    if (temporary.exists() && !temporary.delete()) {
                        throw IOException("이전 저장 시도의 임시 파일을 정리할 수 없습니다.")
                    }
                }
                if (nativeEligible && timeline.clips.size == 1) {
                    PlatformCut.checkFallback(context, timeline.clips.first())
                }
                val optimizeTrim = if (outputPlan == null && !hasEffects) timeline.clips.singleOrNull()?.let { clip ->
                    withContext(Dispatchers.IO) { ExactTrimOptimization.canOptimize(context, clip) }
                } ?: false else false
                onStage(ExportStage.MEDIA3_PROCESSING)
                withContext(Dispatchers.Main.immediate) {
                    transform(timeline, temporary, onProgress, outputTimestampMs,
                        optimizeTrim && outputPlan == null, onStage, outputPlan)
                }
            } else {
                val engine = if (nativeResult.independent) "platform_cut" else "native_smart_cut"
                Log.i("QuickCutExport", "method=$engine copiedVideoPackets=" +
                    nativeResult.copiedPackets + " encodedVideoPackets=" + nativeResult.encodedPackets)
                null
            }
            onStage(ExportStage.VALIDATING)
            withContext(Dispatchers.IO) {
                MediaReader.validateExport(temporary, expectedDurationMs, expectAudio, originalDate?.epochMs)
                outputPlan?.let { ExportQualityInspector.verifyEncodedFile(temporary, it) }
            }
            onStage(ExportStage.SAVING)
            val output = GalleryWriter(context).save(
                temporary,
                originalTimestampMs = originalDate?.epochMs,
                outputBaseName = outputBaseName,
                expectedDurationMs = expectedDurationMs,
                expectAudio = expectAudio,
                onFinalizing = onFinalizing,
                onOutputCreated = onOutputCreated,
                onCommitted = onCommitted,
                onValidating = { onStage(ExportStage.VALIDATING) },
            )
            reportPublished(
                ExportReport(
                    if (nativeResult != null) {
                        nativeExportMethod(nativeResult, expectAudio)
                    } else ExportReportMapper.method(
                        checkNotNull(media3Result).videoConversionProcess,
                        media3Result.audioConversionProcess,
                    ),
                    SystemClock.elapsedRealtime() - startedAt,
                    media3Result?.optimizationResult,
                    diagnostics,
                ),
                onReport,
            )
            return output
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { temporary.delete() }
            }
        }
    }

    private fun nativeExportMethod(result: NativeSmartCutResult, expectAudio: Boolean): ExportMethod =
        when {
            result.encodedPackets > 0 -> ExportMethod.PARTIAL_REENCODE
            expectAudio -> ExportMethod.AUDIO_REENCODE
            else -> ExportMethod.ORIGINAL_COPY
        }

    /** Stage dated copies privately: malformed headers can never reach the gallery. */
    private suspend fun saveDatedCopy(
        timeline: EditTimeline,
        plan: FastMp4Trimmer.Plan,
        timestampMs: Long,
        outputBaseName: String?,
        onProgress: (Int?) -> Unit,
        onFinalizing: () -> Unit,
        onOutputCreated: (Uri) -> Unit,
        onCommitted: (Uri) -> Unit,
        onStage: (ExportStage) -> Unit,
    ): Uri {
        val file = File(context.cacheDir, "quickcut_date_" + UUID.randomUUID() + ".mp4")
        val expectAudio = timeline.clips.any { it.hasAudio && !it.muted }
        try {
            withContext(Dispatchers.IO) {
                val estimate = ExportStorage.estimateOutputBytes(context, timeline, directWrite = false)
                ExportStorage.requireSpace(context, estimate, directWrite = false)
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE).use {
                    FastMp4Trimmer.write(context, plan, it.fileDescriptor, onProgress)
                }
                try {
                    onStage(ExportStage.VALIDATING)
                    Mp4HeaderDates.update(file, timestampMs)
                    MediaReader.validateExport(file, timeline.totalDurationMs, expectAudio, timestampMs)
                } catch (invalid: IOException) {
                    throw FastTrimUnavailableException("Dated copy validation failed", invalid)
                }
            }
            // Publication is outside the fallback-producing validation block.
            onStage(ExportStage.SAVING)
            return GalleryWriter(context).save(file, timestampMs, outputBaseName,
                timeline.totalDurationMs, expectAudio, onFinalizing, onOutputCreated, onCommitted,
                onValidating = { onStage(ExportStage.VALIDATING) })
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    private suspend fun transform(
        timeline: EditTimeline,
        file: File,
        onProgress: (Int?) -> Unit,
        outputTimestampMs: Long,
        optimizeTrim: Boolean,
        onStage: (ExportStage) -> Unit,
        outputPlan: ResolvedExportQuality?,
    ): ExportResult = recoverMedia3ExportFile(
        file,
        newRetryFile = { File(context.cacheDir, "quickcut_retry_" + UUID.randomUUID() + ".mp4") },
        classifyCodec = ::codecRetryFacts,
    ) { attemptFile, retry ->
        if (retry != null) {
            onStage(ExportStage.RECOVERING)
            Log.w("QuickCutExport", "Retrying classified Media3 processing failure mode=$retry")
        }
        onStage(ExportStage.MEDIA3_PROCESSING)
        transformAttempt(timeline, attemptFile, onProgress, outputTimestampMs,
            optimizeTrim = optimizeTrim && retry != ExportRetryMode.SOFTWARE_VIDEO,
            softwareVideo = retry == ExportRetryMode.SOFTWARE_VIDEO, onStage = onStage,
            outputPlan = outputPlan)
    }

    private fun codecRetryFacts(error: Exception): ExportCodecRetryFacts? {
        // Do not reinterpret a storage/validation/callback wrapper as a codec failure.
        if (error !is ExportException) return null
        val evidence = ExportFailureEvidence.capture(error) ?: return null
        val codecStatus = ExportFailureEvidence.boundedCauses(error)
            .filterIsInstance<MediaCodec.CodecException>().firstOrNull()?.errorCode
        val videoDecoder = evidence.codecKind == ExportCodecKind.VIDEO_DECODER
        val software = if (videoDecoder) {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .firstOrNull { it.name == evidence.codecName }?.let {
                        isSoftwareVideoDecoder(Build.VERSION.SDK_INT, it.name, it.isSoftwareOnly,
                            it.isHardwareAccelerated, it.isVendor)
                    }
            }.getOrNull()
        } else null
        return ExportCodecRetryFacts(evidence.media3ErrorCode, codecStatus ?: evidence.codecErrorCode,
            evidence.recoverable == true, evidence.transient == true,
            // Unknown decoder identity cannot prove that software selection changes the path.
            videoDecoder = videoDecoder && software != null,
            failedSoftwareVideoDecoder = software == true)
    }

    private suspend fun transformAttempt(
        timeline: EditTimeline,
        file: File,
        onProgress: (Int?) -> Unit,
        outputTimestampMs: Long,
        optimizeTrim: Boolean,
        softwareVideo: Boolean,
        onStage: (ExportStage) -> Unit,
        outputPlan: ResolvedExportQuality?,
    ): ExportResult {
        val main = Handler(Looper.getMainLooper())
        var transformer: Transformer? = null
        var poller: Runnable? = null
        var released = false
        var releaseFailure: Exception? = null
        fun stop() {
            releaseFailure?.let { throw it }
            if (released) return
            released = true
            poller?.let(main::removeCallbacks)
            transformer?.cancel()
        }
        return withReleasedExportAttempt(release = {
            withContext(Dispatchers.Main.immediate) { stop() }
        }) {
            suspendCancellableCoroutine { continuation ->
                val frameGuard = ExactExportFrameGuard()
                val progress = ProgressHolder()
                val progressPoller = object : Runnable {
                    override fun run() {
                        if (!continuation.isActive) return
                        val value = try {
                            when (checkNotNull(transformer).getProgress(progress)) {
                                Transformer.PROGRESS_STATE_AVAILABLE -> progress.progress
                                else -> null
                            }
                        } catch (_: Exception) { null }
                        runCatching { onProgress(value) }
                        if (continuation.isActive) main.postDelayed(this, 250L)
                    }
                }
                poller = progressPoller
                val activeTransformer = Transformer.Builder(context)
                    .apply {
                        if (outputPlan != null) setVideoMimeType(MimeTypes.VIDEO_H264)
                        val timestampSeconds = Mp4TimestampData.unixTimeToMp4TimeSeconds(
                            outputTimestampMs
                        )
                        setMuxerFactory(
                            InAppMp4Muxer.Factory(
                                InAppMp4Muxer.MetadataProvider { entries ->
                                    entries.removeAll { it is Mp4TimestampData }
                                    entries.add(Mp4TimestampData(timestampSeconds, timestampSeconds))
                                }
                            )
                        )
                    }
                    .setVideoFrameProcessorFactory(GuardedVideoFrameProcessorFactory(frameGuard))
                    .setAssetLoaderFactory(exportAssetLoaderFactory(context, softwareVideo))
                    .setEncoderFactory(TrackingEncoderFactory(
                        DefaultEncoderFactory.Builder(context).apply {
                            if (outputPlan != null) {
                                setEnableFormatFallback(false)
                                setRequestedVideoEncoderSettings(
                                    VideoEncoderSettings.Builder().setBitrate(outputPlan.bitrate).build()
                                )
                            }
                        }.build(), onStage))
                    .experimentalSetTrimOptimizationEnabled(optimizeTrim && outputPlan == null)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            main.removeCallbacks(progressPoller)
                            Log.i(
                                "QuickCutExport",
                                "method=media3 optimization=" + exportResult.optimizationResult +
                                    " videoProcess=" + exportResult.videoConversionProcess +
                                    " audioProcess=" + exportResult.audioConversionProcess,
                            )
                            if (continuation.isActive) {
                                try {
                                    if (outputPlan?.targetFps == null) frameGuard.verify(exportResult.videoFrameCount,
                                        fullyTranscoded = exportResult.videoConversionProcess ==
                                            ExportResult.CONVERSION_PROCESS_TRANSCODED)
                                    continuation.resume(exportResult)
                                } catch (missing: ExactExportFrameCountException) {
                                    Log.w("QuickCutExport", "Exact export frame mismatch expected=" +
                                        missing.expectedFrames + " output=" + missing.outputFrames, missing)
                                    continuation.resumeWithException(missing)
                                }
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            main.removeCallbacks(progressPoller)
                            if (continuation.isActive) continuation.resumeWithException(exportException)
                        }
                    })
                    .build()
                transformer = activeTransformer

                continuation.invokeOnCancellation {
                    val cancel = Runnable {
                        // The suspend boundary's finally reports release failures; the callback must
                        // never throw into coroutine cancellation or a main-thread handler.
                        try { stop() } catch (error: Exception) {
                            releaseFailure = error
                        }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) cancel.run()
                    else main.post(cancel)
                }

                // The cancellation callback runs immediately for an already cancelled continuation.
                // On this main-thread path, do not start a transformer that was just cancelled.
                if (!continuation.isActive) return@suspendCancellableCoroutine
                try {
                    if (outputPlan != null) {
                        activeTransformer.start(CompositionFactory.withExportQuality(timeline, outputPlan), file.absolutePath)
                    } else if (timeline.clips.size == 1) {
                        activeTransformer.start(CompositionFactory.editedClip(timeline.clips.first()), file.absolutePath)
                    } else {
                        activeTransformer.start(CompositionFactory.from(timeline), file.absolutePath)
                    }
                    main.post(progressPoller)
                } catch (error: Exception) {
                    main.removeCallbacks(progressPoller)
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
    }

    private suspend fun reportPublished(report: ExportReport, consumer: (ExportReport) -> Unit) {
        // Keep the outer context's dispatcher so cancellation while returning from
        // Main cannot discard a URI which GalleryWriter has already committed.
        withContext(NonCancellable) {
            withContext(Dispatchers.Main.immediate) {
                try {
                    consumer(report)
                } catch (error: Throwable) {
                    if (error is VirtualMachineError || error is ThreadDeath || error is LinkageError) throw error
                    Log.w("QuickCutExport", "Published export report consumer failed", error)
                }
            }
        }
    }
}

class ReencodeRequiredException(message: String, cause: Throwable? = null) : IOException(message, cause)



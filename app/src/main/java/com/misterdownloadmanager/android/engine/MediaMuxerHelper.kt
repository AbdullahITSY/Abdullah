package com.misterdownloadmanager.android.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.misterdownloadmanager.android.data.ContainerFormat
import com.misterdownloadmanager.android.data.DownloadCategory
import com.misterdownloadmanager.android.data.MediaConvertFormat
import com.misterdownloadmanager.android.data.VdmStorage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer

object MediaMuxerHelper {
    data class StreamCodecInfo(
        val hasVideo: Boolean = true,
        val isHevc: Boolean = false,
        val hasAudio: Boolean = true,
        val isAacAudio: Boolean = true,
    )

    fun muxHlsSegments(
        context: Context,
        segmentFiles: List<File>,
        initSegmentFile: File?,
        outputFile: File,
        container: ContainerFormat,
    ): Result<File> = runCatching {
        check(segmentFiles.isNotEmpty()) { "No HLS segments available to mux" }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val workDir = segmentFiles.first().parentFile ?: outputFile.parentFile!!
        val combinedTs = File(workDir, "combined_stream.ts")

        FileOutputStream(combinedTs).use { out ->
            if (initSegmentFile != null && initSegmentFile.exists()) {
                FileInputStream(initSegmentFile).use { it.copyTo(out) }
            }
            segmentFiles.forEach { seg ->
                if (seg.exists() && seg.length() > 0) {
                    FileInputStream(seg).use { it.copyTo(out) }
                }
            }
        }

        val remuxed = remuxCombinedFile(context, combinedTs, outputFile, container).getOrThrow()
        combinedTs.delete()
        remuxed
    }

    /**
     * Remuxes an already concatenated progressive stream file (e.g. `<Title>.ts`) into a strictly
     * spec-compliant [outputFile] (`.mp4` or `.mkv`) using FFmpeg.
     *
     * Stage 1: Fast lossless copy (`-c copy`, conditional `-bsf:a aac_adtstoasc` / `-tag:v hvc1`).
     * Stage 2: Copy video stream + re-encode audio to AAC (`-c:v copy -c:a aac -b:a 192k`).
     * Stage 3: Safe H.264/AAC fallback transcode (`-c:v libx264 -preset veryfast -crf 22 -c:a aac`),
     *          followed by Android `MediaMuxer` if FFmpeg binary is unavailable.
     *
     * NEVER modifies or deletes [combinedStreamFile] on failure so the `.ts` remains intact & playable.
     */
    fun remuxCombinedFile(
        context: Context,
        combinedStreamFile: File,
        outputFile: File,
        container: ContainerFormat,
    ): Result<File> {
        val targetFormat = when (container) {
            ContainerFormat.MP4 -> MediaConvertFormat.MP4
            ContainerFormat.MKV -> MediaConvertFormat.MKV
        }
        return convertMediaFile(
            context = context,
            inputFile = combinedStreamFile,
            outputFile = outputFile,
            targetFormat = targetFormat,
        )
    }

    fun convertMediaFile(
        context: Context,
        inputFile: File,
        outputFile: File,
        targetFormat: MediaConvertFormat,
    ): Result<File> = runCatching {
        check(inputFile.exists() && inputFile.length() > 0L) {
            "Source stream file missing or empty: ${inputFile.name}"
        }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val streamInfo = inspectStreamCodecs(inputFile)
        val ffmpegExe = ensureFfmpegExecutable(context)
        val tempOutput = tempOutputForFormat(outputFile, targetFormat)
        if (tempOutput.exists()) tempOutput.delete()

        val diagnostics = mutableListOf<String>()

        if (ffmpegExe != null) {
            if (targetFormat == MediaConvertFormat.MP3) {
                val mp3Args = buildMp3ConvertArgs(
                    ffmpegPath = ffmpegExe.absolutePath,
                    inputPath = inputFile.absolutePath,
                    outputPath = tempOutput.absolutePath,
                )
                val mp3Attempt = runFfmpegProcess(context, mp3Args)
                if (mp3Attempt.exitCode == 0 && validateMuxedOutput(tempOutput, MediaConvertFormat.MP3, requireVideoTrack = false)) {
                    moveTempToOutput(tempOutput, outputFile)
                    VdmLogger.info(context, "FFMPEG", "Converted ${inputFile.name} -> ${outputFile.name} (${outputFile.length()} bytes)")
                    return@runCatching outputFile
                }
                tempOutput.delete()
                val detail = formatFfmpegFailure("MP3", mp3Attempt)
                diagnostics += detail
                VdmLogger.error(context, "FFMPEG", detail)
                throw IllegalStateException(
                    "FFmpeg failed to build a valid MP3 file (source preserved).\n$detail",
                )
            }

            val containerForStage1 = if (targetFormat == MediaConvertFormat.MKV) ContainerFormat.MKV else ContainerFormat.MP4
            // Stage 1: Lossless stream copy
            val stage1Args = buildFfmpegArgs(
                ffmpegPath = ffmpegExe.absolutePath,
                inputPath = inputFile.absolutePath,
                outputPath = tempOutput.absolutePath,
                container = containerForStage1,
                useAacAdtsFilter = streamInfo.hasAudio && streamInfo.isAacAudio && targetFormat != MediaConvertFormat.MKV,
                useHevcTag = streamInfo.isHevc && targetFormat != MediaConvertFormat.MKV,
                muxerOverride = targetFormat.ffmpegMuxer,
            )
            val stage1 = runFfmpegProcess(context, stage1Args)
            if (stage1.exitCode == 0 && validateMuxedOutput(tempOutput, targetFormat, streamInfo.hasVideo)) {
                moveTempToOutput(tempOutput, outputFile)
                VdmLogger.info(context, "FFMPEG", "Muxed Stage 1 ${outputFile.name} (${outputFile.length()} bytes)")
                return@runCatching outputFile
            }
            tempOutput.delete()
            val stage1Err = formatFfmpegFailure("Stage1-Copy", stage1)
            diagnostics += stage1Err
            VdmLogger.warn(context, "FFMPEG", "$stage1Err | cmd=${stage1Args.joinToString(" ")}")

            val detectedHevc = streamInfo.isHevc ||
                stage1.output.contains("Video: hevc", ignoreCase = true) ||
                stage1.output.contains("h265", ignoreCase = true)

            // Retry Stage 1 without aac_adtstoasc (or with HEVC tag if newly detected)
            if (targetFormat != MediaConvertFormat.MKV) {
                val stage1RetryArgs = buildFfmpegArgs(
                    ffmpegPath = ffmpegExe.absolutePath,
                    inputPath = inputFile.absolutePath,
                    outputPath = tempOutput.absolutePath,
                    container = containerForStage1,
                    useAacAdtsFilter = false,
                    useHevcTag = detectedHevc,
                    muxerOverride = targetFormat.ffmpegMuxer,
                )
                val stage1Retry = runFfmpegProcess(context, stage1RetryArgs)
                if (stage1Retry.exitCode == 0 && validateMuxedOutput(tempOutput, targetFormat, streamInfo.hasVideo)) {
                    moveTempToOutput(tempOutput, outputFile)
                    VdmLogger.info(context, "FFMPEG", "Muxed Stage 1b ${outputFile.name} (${outputFile.length()} bytes)")
                    return@runCatching outputFile
                }
                tempOutput.delete()
                diagnostics += formatFfmpegFailure("Stage1b-CopyNoBsf", stage1Retry)
            }

            // Stage 2: Copy video stream + re-encode audio to AAC
            val stage2Args = buildAudioReencodeArgs(
                ffmpegPath = ffmpegExe.absolutePath,
                inputPath = inputFile.absolutePath,
                outputPath = tempOutput.absolutePath,
                targetFormat = targetFormat,
                useHevcTag = detectedHevc && targetFormat != MediaConvertFormat.MKV,
            )
            val stage2 = runFfmpegProcess(context, stage2Args)
            if (stage2.exitCode == 0 && validateMuxedOutput(tempOutput, targetFormat, streamInfo.hasVideo)) {
                moveTempToOutput(tempOutput, outputFile)
                VdmLogger.info(context, "FFMPEG", "Muxed Stage 2 (copy video + AAC audio) ${outputFile.name} (${outputFile.length()} bytes)")
                return@runCatching outputFile
            }
            tempOutput.delete()
            val stage2Err = formatFfmpegFailure("Stage2-VideoCopyAac", stage2)
            diagnostics += stage2Err
            VdmLogger.warn(context, "FFMPEG", stage2Err)

            // Stage 3: Safe fallback transcode (only when stream copy failed due to corrupt frames/timestamps)
            val stage3Args = buildSafeTranscodeArgs(
                ffmpegPath = ffmpegExe.absolutePath,
                inputPath = inputFile.absolutePath,
                outputPath = tempOutput.absolutePath,
                targetFormat = targetFormat,
            )
            val stage3 = runFfmpegProcess(context, stage3Args)
            if (stage3.exitCode == 0 && validateMuxedOutput(tempOutput, targetFormat, streamInfo.hasVideo)) {
                moveTempToOutput(tempOutput, outputFile)
                VdmLogger.info(context, "FFMPEG", "Muxed Stage 3 (transcode) ${outputFile.name} (${outputFile.length()} bytes)")
                return@runCatching outputFile
            }
            tempOutput.delete()
            val stage3Err = formatFfmpegFailure("Stage3-Transcode", stage3)
            diagnostics += stage3Err
            VdmLogger.error(context, "FFMPEG", stage3Err)

            // Last-chance MP4 attempt using Android MediaMuxer before failing
            if (targetFormat == MediaConvertFormat.MP4) {
                val muxOk = runCatching { remuxWithAndroidMediaMuxer(inputFile, tempOutput) }
                    .onFailure { VdmLogger.warn(context, "MUXER", "Android MediaMuxer fallback failed: ${it.message}") }
                    .getOrDefault(false)
                if (muxOk && validateMuxedOutput(tempOutput, MediaConvertFormat.MP4, streamInfo.hasVideo)) {
                    moveTempToOutput(tempOutput, outputFile)
                    VdmLogger.info(context, "MUXER", "Muxed ${outputFile.name} via Android MediaMuxer fallback")
                    return@runCatching outputFile
                }
                tempOutput.delete()
            }

            throw IllegalStateException(
                "FFmpeg failed to build a valid ${targetFormat.label} file (playable source preserved).\n" +
                    (diagnostics.lastOrNull() ?: "Unknown FFmpeg error"),
            )
        }

        // FFmpeg executable completely unavailable: attempt Android MediaExtractor + MediaMuxer for MP4
        VdmLogger.warn(context, "FFMPEG", "FFmpeg binary unavailable; attempting Android MediaMuxer for ${outputFile.name}")
        if (targetFormat == MediaConvertFormat.MP4) {
            val muxOk = runCatching { remuxWithAndroidMediaMuxer(inputFile, outputFile) }
                .onFailure { VdmLogger.error(context, "MUXER", "Android MediaMuxer fallback failed", it) }
                .getOrDefault(false)
            if (muxOk && validateMuxedOutput(outputFile, MediaConvertFormat.MP4, streamInfo.hasVideo)) {
                VdmLogger.info(context, "MUXER", "Muxed & verified ${outputFile.name} via Android MediaMuxer")
                return@runCatching outputFile
            }
            outputFile.delete()
        }

        throw IllegalStateException(
            "Unable to build a valid ${targetFormat.label} file (FFmpeg binary unavailable and MediaMuxer validation failed); playable source preserved.",
        )
    }

    internal fun tempOutputForFormat(outputFile: File, targetFormat: MediaConvertFormat): File {
        val base = outputFile.nameWithoutExtension.ifBlank { "vdm_mux" }
        return File(outputFile.parentFile, "$base.tmp.${targetFormat.extension}")
    }

    internal fun buildFfmpegArgs(
        ffmpegPath: String,
        inputPath: String,
        outputPath: String,
        container: ContainerFormat,
        useAacAdtsFilter: Boolean,
        useHevcTag: Boolean,
        muxerOverride: String? = null,
    ): List<String> {
        val args = mutableListOf(
            ffmpegPath,
            "-y",
            "-nostdin",
            "-hide_banner",
            "-loglevel", "warning",
            "-fflags", "+genpts",
            "-avoid_negative_ts", "make_zero",
            "-i", inputPath,
            "-c", "copy",
        )
        if (container == ContainerFormat.MP4) {
            if (useAacAdtsFilter) {
                args += listOf("-bsf:a", "aac_adtstoasc")
            }
            if (useHevcTag) {
                args += listOf("-tag:v", "hvc1")
            }
            args += listOf("-movflags", "+faststart")
        }
        val muxer = muxerOverride ?: if (container == ContainerFormat.MKV) "matroska" else "mp4"
        args += listOf("-f", muxer, outputPath)
        return args
    }

    internal fun buildAudioReencodeArgs(
        ffmpegPath: String,
        inputPath: String,
        outputPath: String,
        targetFormat: MediaConvertFormat,
        useHevcTag: Boolean,
    ): List<String> {
        val args = mutableListOf(
            ffmpegPath,
            "-y",
            "-nostdin",
            "-hide_banner",
            "-loglevel", "warning",
            "-fflags", "+genpts",
            "-avoid_negative_ts", "make_zero",
            "-i", inputPath,
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
        )
        if (targetFormat == MediaConvertFormat.MP4 || targetFormat == MediaConvertFormat.MOV) {
            if (useHevcTag) {
                args += listOf("-tag:v", "hvc1")
            }
            args += listOf("-movflags", "+faststart")
        }
        args += listOf("-f", targetFormat.ffmpegMuxer, outputPath)
        return args
    }

    internal fun buildSafeTranscodeArgs(
        ffmpegPath: String,
        inputPath: String,
        outputPath: String,
        targetFormat: MediaConvertFormat,
    ): List<String> {
        val args = mutableListOf(
            ffmpegPath,
            "-y",
            "-nostdin",
            "-hide_banner",
            "-loglevel", "warning",
            "-fflags", "+genpts+discardcorrupt",
            "-avoid_negative_ts", "make_zero",
            "-i", inputPath,
            "-c:v", "libx264",
            "-preset", "veryfast",
            "-crf", "22",
            "-c:a", "aac",
            "-b:a", "192k",
        )
        if (targetFormat == MediaConvertFormat.MP4 || targetFormat == MediaConvertFormat.MOV) {
            args += listOf("-movflags", "+faststart")
        }
        args += listOf("-f", targetFormat.ffmpegMuxer, outputPath)
        return args
    }

    internal fun buildMp3ConvertArgs(
        ffmpegPath: String,
        inputPath: String,
        outputPath: String,
    ): List<String> = listOf(
        ffmpegPath,
        "-y",
        "-nostdin",
        "-hide_banner",
        "-loglevel", "warning",
        "-i", inputPath,
        "-vn",
        "-c:a", "libmp3lame",
        "-b:a", "192k",
        "-f", "mp3",
        outputPath,
    )

    private fun moveTempToOutput(tempOutput: File, outputFile: File) {
        if (outputFile.exists()) outputFile.delete()
        if (!tempOutput.renameTo(outputFile)) {
            FileInputStream(tempOutput).use { input ->
                FileOutputStream(outputFile).use { out -> input.copyTo(out) }
            }
            tempOutput.delete()
        }
        check(outputFile.exists() && outputFile.length() > 0L) {
            "Converted output file missing after write: ${outputFile.name}"
        }
    }

    internal fun tailMeaningfulLines(stderr: String, maxLines: Int = 10): String {
        val lines = stderr.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return "(no stderr output)"
        return lines.takeLast(maxLines).joinToString("\n")
    }

    private fun formatFfmpegFailure(stage: String, result: FfmpegRunResult): String =
        "$stage exitCode=${result.exitCode}\n${tailMeaningfulLines(result.output, 10)}"

    private data class FfmpegRunResult(
        val exitCode: Int,
        val output: String,
    )

    private fun runFfmpegProcess(context: Context, args: List<String>): FfmpegRunResult {
        return try {
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            val extraLibDirs = listOfNotNull(
                File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.exists() }?.absolutePath,
                File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.exists() }?.absolutePath,
                File(context.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib").takeIf { it.exists() }?.absolutePath,
                context.applicationInfo.nativeLibraryDir.takeIf { it.isNotBlank() },
                System.getenv("LD_LIBRARY_PATH")?.takeIf { it.isNotBlank() },
            ).distinct()
            if (extraLibDirs.isNotEmpty()) {
                pb.environment()["LD_LIBRARY_PATH"] = extraLibDirs.joinToString(":")
            }
            val process = pb.start()
            val log = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")
            val exitCode = process.waitFor()
            FfmpegRunResult(exitCode = exitCode, output = log)
        } catch (t: Throwable) {
            FfmpegRunResult(
                exitCode = -1,
                output = "Process start error: ${t.javaClass.simpleName}: ${t.message}",
            )
        }
    }

    private fun inspectStreamCodecs(inputFile: File): StreamCodecInfo {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var hasVideo = false
            var isHevc = false
            var hasAudio = false
            var isAac = false
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    if (mime.contains("hevc") || mime.contains("h265")) {
                        isHevc = true
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    if (mime.contains("aac") || mime.contains("mp4a")) {
                        isAac = true
                    }
                }
            }
            if (!hasVideo && !hasAudio) {
                StreamCodecInfo()
            } else {
                StreamCodecInfo(
                    hasVideo = hasVideo,
                    isHevc = isHevc,
                    hasAudio = hasAudio,
                    isAacAudio = if (hasAudio) isAac else false,
                )
            }
        } catch (_: Throwable) {
            StreamCodecInfo()
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun validateMuxedOutput(
        outputFile: File,
        container: ContainerFormat,
        requireVideoTrack: Boolean = true,
    ): Boolean {
        val fmt = when (container) {
            ContainerFormat.MP4 -> MediaConvertFormat.MP4
            ContainerFormat.MKV -> MediaConvertFormat.MKV
        }
        return validateMuxedOutput(outputFile, fmt, requireVideoTrack)
    }

    fun validateMuxedOutput(
        outputFile: File,
        targetFormat: MediaConvertFormat,
        requireVideoTrack: Boolean = true,
    ): Boolean {
        if (!outputFile.exists() || outputFile.length() < 32L) return false
        val header = ByteArray(64)
        val readCount = runCatching {
            FileInputStream(outputFile).use { it.read(header) }
        }.getOrDefault(0)
        if (readCount < 16) return false

        when (targetFormat) {
            MediaConvertFormat.MP4, MediaConvertFormat.MOV -> {
                if (isMpegTsPacketStream(header, readCount)) return false
                if (!hasIsoBmffFtypHeader(header, readCount)) return false
            }
            MediaConvertFormat.MKV -> {
                if (isMpegTsPacketStream(header, readCount)) return false
                if (!hasEbmlHeader(header, readCount)) return false
            }
            MediaConvertFormat.MP3 -> {
                if (isMpegTsPacketStream(header, readCount)) return false
            }
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(outputFile.absolutePath)
            var foundVideo = false
            var foundAudio = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.startsWith("video/")) foundVideo = true
                if (mime.startsWith("audio/")) foundAudio = true
            }
            when (targetFormat) {
                MediaConvertFormat.MP3 -> foundAudio
                else -> if (requireVideoTrack) foundVideo else (foundVideo || foundAudio)
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    internal fun hasIsoBmffFtypHeader(bytes: ByteArray, count: Int = bytes.size): Boolean {
        if (count < 12) return false
        val boxSize = ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        if (boxSize < 12 || boxSize > 4096) return false
        return bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
    }

    internal fun hasEbmlHeader(bytes: ByteArray, count: Int = bytes.size): Boolean {
        if (count < 4) return false
        return (bytes[0].toInt() and 0xFF) == 0x1A &&
            (bytes[1].toInt() and 0xFF) == 0x45 &&
            (bytes[2].toInt() and 0xFF) == 0xDF &&
            (bytes[3].toInt() and 0xFF) == 0xA3
    }

    internal fun isMpegTsPacketStream(bytes: ByteArray, count: Int = bytes.size): Boolean {
        return count > 0 && (bytes[0].toInt() and 0xFF) == 0x47
    }

    private fun remuxWithAndroidMediaMuxer(inputFile: File, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val trackMap = mutableMapOf<Int, Int>()
        val lastPtsByTrack = mutableMapOf<Int, Long>()
        var minPtsOffsetUs: Long? = null
        var maxSampleSize = 512 * 1024

        try {
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        val size = format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        if (size > maxSampleSize) maxSampleSize = size
                    }
                }
            }
            if (trackMap.isEmpty()) return false

            muxer.start()
            val buffer = ByteBuffer.allocate(maxSampleSize)
            val info = android.media.MediaCodec.BufferInfo()

            while (true) {
                info.offset = 0
                info.size = extractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                val trackIndex = extractor.sampleTrackIndex
                val muxTrack = trackMap[trackIndex]
                if (muxTrack != null) {
                    val rawPts = extractor.sampleTime
                    if (minPtsOffsetUs == null) {
                        minPtsOffsetUs = rawPts
                    }
                    val normalizedPts = (rawPts - (minPtsOffsetUs ?: 0L)).coerceAtLeast(0L)
                    val prevPts = lastPtsByTrack[muxTrack] ?: -1L
                    val safePts = if (normalizedPts <= prevPts) prevPts + 1L else normalizedPts
                    lastPtsByTrack[muxTrack] = safePts

                    info.presentationTimeUs = safePts
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxTrack, buffer, info)
                }
                extractor.advance()
            }
            muxer.stop()
            return true
        } finally {
            runCatching { extractor.release() }
            runCatching { muxer.release() }
        }
    }

    private fun ensureFfmpegExecutable(context: Context): File? {
        findCandidateFfmpeg(context)?.let { return it }

        runCatching { com.yausername.ffmpeg.FFmpeg.getInstance().init(context) }
            .onFailure { VdmLogger.warn(context, "FFMPEG", "FFmpeg.init warning: ${it.message}") }

        return findCandidateFfmpeg(context)
    }

    private fun findCandidateFfmpeg(context: Context): File? {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val candidates = listOf(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(nativeDir, "libffmpeg.so"),
        )
        return candidates.firstOrNull { isValidExecutableBinary(it) }
    }

    private fun isValidExecutableBinary(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 16L) return false
        val magic = ByteArray(4)
        val read = runCatching { FileInputStream(file).use { it.read(magic) } }.getOrDefault(0)
        if (read < 4) return false
        val isElf = (magic[0].toInt() and 0xFF) == 0x7F &&
            magic[1] == 'E'.code.toByte() &&
            magic[2] == 'L'.code.toByte() &&
            magic[3] == 'F'.code.toByte()
        val isScript = magic[0] == '#'.code.toByte() && magic[1] == '!'.code.toByte()
        if (!isElf && !isScript) return false
        if (!file.canExecute()) {
            runCatching { file.setExecutable(true, false) }
        }
        return file.canExecute()
    }

    /**
     * Exports a finished download file to:
     * 1. User-selected SAF folder URI (if set)
     * 2. Public `Downloads/VDM/<category>/` directly (zero-copy rename if already `.part` in target folder)
     * 3. Public `Downloads/VDM/<category>/` via `MediaStore.Downloads` (`RELATIVE_PATH`) on Android 10+
     */
    fun exportToDestination(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        saveFolderUri: String?,
        category: DownloadCategory = VdmStorage.categorize(fileName, mimeType),
    ): Result<String> = runCatching {
        check(sourceFile.exists() && sourceFile.length() > 0L) { "Source file missing or empty" }

        // 1. Custom SAF directory chosen by the user
        if (!saveFolderUri.isNullOrBlank()) {
            val treeUri = Uri.parse(saveFolderUri)
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val targetUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mimeType, fileName)
                ?: throw IllegalStateException("Could not create file in selected folder")
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("Unable to open output stream for selected folder")
            return@runCatching targetUri.toString()
        }

        // 2. Direct Downloads/VDM/<Category> when All Files Access (Android 11+) or legacy storage is granted
        if (VdmStorage.canDirectWritePublicDownloads(context) && VdmStorage.ensureVdmFoldersExist(context)) {
            val destDir = VdmStorage.publicCategoryDir(category).apply { mkdirs() }
            val destFile = resolveUniqueFile(destDir, fileName)
            if (sourceFile.parentFile?.absolutePath == destDir.absolutePath && sourceFile.name.endsWith(".part")) {
                if (!sourceFile.renameTo(destFile)) {
                    FileInputStream(sourceFile).use { input ->
                        FileOutputStream(destFile).use { out -> input.copyTo(out) }
                    }
                    sourceFile.delete()
                }
            } else {
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
            return@runCatching destFile.absolutePath
        }

        // 3. Android 10+ Scoped MediaStore Downloads/VDM/<Category>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${VdmStorage.ROOT_FOLDER_NAME}/${category.folderName}"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = resolver.insert(collection, values)
                ?: throw IllegalStateException("MediaStore failed to allocate $relativePath/$fileName")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } ?: throw IllegalStateException("Failed to open MediaStore output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                return@runCatching itemUri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        }

        // 4. Legacy fallback into app-scoped external Downloads/VDM/<Category>
        val fallbackDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            "${VdmStorage.ROOT_FOLDER_NAME}/${category.folderName}",
        ).apply { mkdirs() }
        val fallbackFile = resolveUniqueFile(fallbackDir, fileName)
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(fallbackFile).use { out -> input.copyTo(out) }
        }
        fallbackFile.absolutePath
    }

    fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = fileName.substringBeforeLast('.')
        val ext = fileName.substringAfterLast('.', "")
        var counter = 1
        while (candidate.exists()) {
            val nextName = if (ext.isNotEmpty()) "${base}_($counter).$ext" else "${base}_($counter)"
            candidate = File(dir, nextName)
            counter++
        }
        return candidate
    }
}

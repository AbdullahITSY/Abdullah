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
        val combinedTs = File(workDir, "combined_stream.bin")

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
     * spec-compliant [outputFile] (`.mp4` or `.mkv`) using FFmpeg with timestamp normalization and
     * compatibility flags (`-fflags +genpts -avoid_negative_ts make_zero`, `-bsf:a aac_adtstoasc`,
     * `-tag:v hvc1` when HEVC, `-movflags +faststart`).
     *
     * NEVER copies raw MPEG-TS bytes into an `.mp4` destination. If remuxing or container
     * validation fails, deletes any broken output file, logs the exact command and stderr to
     * [VdmLogger], and fails so [combinedStreamFile] stays intact and playable.
     */
    fun remuxCombinedFile(
        context: Context,
        combinedStreamFile: File,
        outputFile: File,
        container: ContainerFormat,
    ): Result<File> = runCatching {
        check(combinedStreamFile.exists() && combinedStreamFile.length() > 0L) {
            "Combined stream file missing or empty"
        }
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val streamInfo = inspectStreamCodecs(combinedStreamFile)
        val ffmpegExe = ensureFfmpegExecutable(context)
        val diagnosticTrail = mutableListOf<String>()

        if (ffmpegExe != null) {
            val primaryArgs = buildFfmpegArgs(
                ffmpegPath = ffmpegExe.absolutePath,
                inputPath = combinedStreamFile.absolutePath,
                outputPath = outputFile.absolutePath,
                container = container,
                useAacAdtsFilter = streamInfo.hasAudio && streamInfo.isAacAudio,
                useHevcTag = streamInfo.isHevc,
            )
            val primaryAttempt = runFfmpegProcess(context, primaryArgs)
            if (primaryAttempt.exitCode == 0 && validateMuxedOutput(outputFile, container, streamInfo.hasVideo)) {
                VdmLogger.info(
                    context,
                    "FFMPEG",
                    "Muxed & verified ${outputFile.name} (${outputFile.length()} bytes) cmd=${primaryArgs.joinToString(" ")}",
                )
                return@runCatching outputFile
            }
            outputFile.delete()
            val primaryErr = "CMD=${primaryArgs.joinToString(" ")} | EXIT=${primaryAttempt.exitCode} | STDERR=${primaryAttempt.output}"
            diagnosticTrail += primaryErr
            VdmLogger.error(context, "FFMPEG", "Primary mux failed for ${outputFile.name}: $primaryErr")

            if (container == ContainerFormat.MP4) {
                val detectedHevc = streamInfo.isHevc ||
                    primaryAttempt.output.contains("Video: hevc", ignoreCase = true) ||
                    primaryAttempt.output.contains("h265", ignoreCase = true)
                val retryWithHevcOnly = detectedHevc && !streamInfo.isHevc
                val retryArgs = buildFfmpegArgs(
                    ffmpegPath = ffmpegExe.absolutePath,
                    inputPath = combinedStreamFile.absolutePath,
                    outputPath = outputFile.absolutePath,
                    container = container,
                    useAacAdtsFilter = retryWithHevcOnly && streamInfo.hasAudio,
                    useHevcTag = detectedHevc,
                )
                val retryAttempt = runFfmpegProcess(context, retryArgs)
                if (retryAttempt.exitCode == 0 && validateMuxedOutput(outputFile, container, streamInfo.hasVideo)) {
                    VdmLogger.info(
                        context,
                        "FFMPEG",
                        "Muxed & verified ${outputFile.name} on retry (${outputFile.length()} bytes)",
                    )
                    return@runCatching outputFile
                }
                outputFile.delete()
                val retryErr = "CMD=${retryArgs.joinToString(" ")} | EXIT=${retryAttempt.exitCode} | STDERR=${retryAttempt.output}"
                diagnosticTrail += retryErr
                VdmLogger.error(context, "FFMPEG", "Retry mux failed for ${outputFile.name}: $retryErr")
            }

            throw IllegalStateException(
                "FFmpeg failed to build a valid ${container.label} container (playable .ts preserved). " +
                    (diagnosticTrail.lastOrNull()?.take(240) ?: ""),
            )
        }

        // FFmpeg executable completely unavailable: attempt Android MediaExtractor + MediaMuxer
        // ONLY for MP4 and ONLY accept if strict ISO BMFF + video track validation passes.
        VdmLogger.warn(context, "FFMPEG", "FFmpeg binary unavailable; attempting MediaMuxer fallback for ${outputFile.name}")
        if (container == ContainerFormat.MP4) {
            val muxOk = runCatching { remuxWithAndroidMediaMuxer(combinedStreamFile, outputFile) }
                .onFailure { VdmLogger.error(context, "MUXER", "Android MediaMuxer fallback failed", it) }
                .getOrDefault(false)
            if (muxOk && validateMuxedOutput(outputFile, container, streamInfo.hasVideo)) {
                VdmLogger.info(context, "MUXER", "Muxed & verified ${outputFile.name} via Android MediaMuxer")
                return@runCatching outputFile
            }
            outputFile.delete()
        }

        throw IllegalStateException(
            "Unable to produce a valid ${container.label} file (FFmpeg unavailable and MediaMuxer validation failed); playable .ts preserved.",
        )
    }

    internal fun buildFfmpegArgs(
        ffmpegPath: String,
        inputPath: String,
        outputPath: String,
        container: ContainerFormat,
        useAacAdtsFilter: Boolean,
        useHevcTag: Boolean,
    ): List<String> {
        val args = mutableListOf(
            ffmpegPath,
            "-y",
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
        args += outputPath
        return args
    }

    private data class FfmpegRunResult(
        val exitCode: Int,
        val output: String,
    )

    private fun runFfmpegProcess(context: Context, args: List<String>): FfmpegRunResult {
        val pb = ProcessBuilder(args).redirectErrorStream(true)
        val extraLibDirs = listOfNotNull(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.exists() }?.absolutePath,
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.exists() }?.absolutePath,
            context.applicationInfo.nativeLibraryDir.takeIf { it.isNotBlank() },
            System.getenv("LD_LIBRARY_PATH")?.takeIf { it.isNotBlank() },
        ).distinct()
        if (extraLibDirs.isNotEmpty()) {
            pb.environment()["LD_LIBRARY_PATH"] = extraLibDirs.joinToString(":")
        }
        val process = pb.start()
        val log = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")
        val exitCode = process.waitFor()
        return FfmpegRunResult(exitCode = exitCode, output = log)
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
        if (!outputFile.exists() || outputFile.length() < 32L) return false
        val header = ByteArray(64)
        val readCount = runCatching {
            FileInputStream(outputFile).use { it.read(header) }
        }.getOrDefault(0)
        if (readCount < 16) return false

        when (container) {
            ContainerFormat.MP4 -> {
                if (isMpegTsPacketStream(header, readCount)) return false
                if (!hasIsoBmffFtypHeader(header, readCount)) return false
            }
            ContainerFormat.MKV -> {
                if (isMpegTsPacketStream(header, readCount)) return false
                if (!hasEbmlHeader(header, readCount)) return false
            }
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(outputFile.absolutePath)
            var foundVideo = false
            var foundAnyTrack = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    foundAnyTrack = true
                }
                if (mime.startsWith("video/")) {
                    foundVideo = true
                }
            }
            if (requireVideoTrack) foundVideo else foundAnyTrack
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
        val extractedPaths = listOf(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
        )
        extractedPaths.firstOrNull { isValidExecutableBinary(it) }?.let { return it }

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

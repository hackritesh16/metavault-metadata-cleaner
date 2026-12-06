package com.metavault.cleaner

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import java.io.File
import java.util.Locale
import kotlin.math.abs
import org.json.JSONObject

/**
 * Restricted metadata-only MP4 remux. Video/audio streams use -c copy (no transcoding).
 * Unsupported codecs/streams, damaged inputs or failed verification never produce a copy.
 * This processes container-level tags, NOT per-frame, embedded or stream-level metadata.
 */
internal object Mp4Metadata {
    val editable = linkedMapOf(
        "Title" to "title", "Artist" to "artist", "Album" to "album",
        "Genre" to "genre", "Comment" to "comment", "Copyright" to "copyright"
    )
    private val structural = setOf("major_brand", "minor_version", "compatible_brands", "encoder")
    private val videoCodecs = setOf("h264", "hevc", "mpeg4", "av1")
    private val audioCodecs = setOf("aac", "mp3", "alac")
    private data class Track(val kind: String, val codec: String, val width: Int, val height: Int)
    private data class Probe(val duration: Double, val tracks: List<Track>, val tags: Map<String, String>)

    private fun looksLikeMp4(bytes: ByteArray): Boolean {
        if (bytes.size < 16 || String(bytes, 4, 4, Charsets.US_ASCII) != "ftyp") return false
        val brand = String(bytes, 8, 4, Charsets.US_ASCII)
        return brand in setOf("isom", "iso2", "mp41", "mp42", "avc1", "dash", "M4V ")
    }

    private fun probe(file: File, requireCopyable: Boolean = false): Probe {
        val args = arrayOf("-v", "error", "-protocol_whitelist", "file",
            "-format_whitelist", "mov", "-show_format", "-show_streams", "-of", "json", file.path)
        val session = FFprobeKit.executeWithArguments(args)
        require(ReturnCode.isSuccess(session.returnCode)) { "MP4 could not be inspected by FFprobe" }
        val json = JSONObject(session.output ?: "")
        val fmt = json.optJSONObject("format") ?: error("MP4 container metadata unavailable")
        val duration = fmt.optString("duration").toDoubleOrNull()
        require(duration != null && duration.isFinite() && duration in 0.001..14400.0) {
            "Video must have a valid duration of up to four hours"
        }
        val streams = json.optJSONArray("streams") ?: error("MP4 streams unavailable")
        val tracks = (0 until streams.length()).map { i ->
            val stream = streams.getJSONObject(i)
            Track(stream.optString("codec_type"), stream.optString("codec_name"),
                stream.optInt("width", 0), stream.optInt("height", 0))
        }
        require(tracks.isNotEmpty() && tracks.any { it.kind == "video" }) {
            "MP4 contains no video stream"
        }
        if (requireCopyable) require(tracks.all {
            when (it.kind) {
                "video" -> it.codec in videoCodecs
                "audio" -> it.codec in audioCodecs
                else -> false
            }
        }) { "Only compatible MP4 video/audio streams can be edited without re-encoding" }
        val metadata = linkedMapOf<String, String>()
        fmt.optJSONObject("tags")?.let { tags ->
            val names = tags.keys()
            while (names.hasNext()) {
                val originalKey = names.next()
                val key = originalKey.lowercase(Locale.ROOT)
                val value = tags.optString(originalKey).trim()
                if (value.isNotBlank()) metadata[key] = value
            }
        }
        return Probe(duration, tracks, metadata)
    }

    private inline fun <T> withInput(context: Context, bytes: ByteArray, body: (File) -> T): T {
        require(looksLikeMp4(bytes) && bytes.size <= MetadataEngine.MAX_BYTES) {
            "Only MP4 containers up to 64 MB are supported"
        }
        val source = File.createTempFile("metavault-mp4-source-", ".mp4", context.cacheDir)
        try {
            source.writeBytes(bytes)
            return body(source)
        } finally {
            source.delete()
        }
    }

    fun canEdit(context: Context, bytes: ByteArray): Boolean =
        runCatching { withInput(context, bytes) { probe(it, requireCopyable = true) }; true }.getOrDefault(false)

    fun inspect(context: Context, bytes: ByteArray): List<MetaField> =
        withInput(context, bytes, ::readTags)

    /** Reuse the seekable scratch file for platform fields when the source is a SAF pipe. */
    internal fun inspectStream(context: Context, bytes: ByteArray, platformFields: (File) -> List<MetaField>): List<MetaField> =
        withInput(context, bytes) { input ->
            val container = runCatching { readTags(input) }.getOrDefault(emptyList())
            container + platformFields(input).filterNot { field -> container.any { it.key == field.key } }
        }

    private fun readTags(input: File): List<MetaField> =
        probe(input).tags.filterKeys { it !in structural }.map { (key, value) ->
            val label = editable.entries.firstOrNull { it.value == key }?.key
                ?: key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
            MetaField(label, value)
        }

    private fun verifyTracks(before: Probe, after: Probe) {
        check(before.tracks == after.tracks) {
            "MP4 stream verification failed: a codec, track or video dimension changed"
        }
        check(abs(before.duration - after.duration) <= maxOf(0.1, before.duration * 0.02)) {
            "MP4 stream verification failed: duration changed"
        }
    }

    private fun process(context: Context, bytes: ByteArray, edits: Map<String, String>?): CleanResult =
        withInput(context, bytes) { input ->
            val before = probe(input, requireCopyable = true)
            val out = File.createTempFile("metavault-mp4-output-", ".mp4", context.cacheDir)
            try {
                val args = mutableListOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                    "-protocol_whitelist", "file", "-format_whitelist", "mov",
                    "-i", input.path, "-map", "0", "-c", "copy")
                if (edits == null) {
                    args += listOf("-map_metadata", "-1", "-map_chapters", "-1")
                } else {
                    args += listOf("-map_metadata", "0", "-map_chapters", "0")
                    edits.forEach { (label, value) ->
                        require(label in editable && value.length <= 4096 && '\u0000' !in value) {
                            "Unsupported MP4 metadata field or invalid value"
                        }
                        args += listOf("-metadata", editable.getValue(label) + "=" + value)
                    }
                }
                args += listOf("-f", "mp4", out.path)
                val session = FFmpegKit.executeWithArguments(args.toTypedArray())
                require(ReturnCode.isSuccess(session.returnCode)) {
                    "MP4 stream-copy remux failed; no edited file was created"
                }
                require(out.length() in 1..MetadataEngine.MAX_BYTES) { "Output MP4 exceeds 64 MB" }
                val after = probe(out, requireCopyable = true)
                verifyTracks(before, after)
                if (edits == null) {
                    val previousTags = before.tags.filterKeys { it !in structural }
                    check(previousTags.keys.none { key -> after.tags[key].orEmpty().isNotBlank() }) {
                        "MP4 metadata verification failed; container tags remain"
                    }
                } else {
                    edits.forEach { (label, value) ->
                        val got = after.tags[editable.getValue(label)].orEmpty()
                        check(got == value) { "MP4 metadata edit verification failed: " + label }
                    }
                }
                CleanResult(out.readBytes(),
                    if (edits == null) before.tags.count { it.key !in structural } else edits.size,
                    after.tags.count { it.key !in structural },
                    "Verified MP4 container metadata " + (if (edits == null) "removal" else "edits") +
                        ". Video/audio streams were copied without re-encoding. Stream-level, " +
                        "embedded and timed metadata may remain.")
            } finally {
                out.delete()
            }
        }


    /** Larger MP4s must never go through the in-memory ByteArray metadata pipeline. */
    const val LARGE_FILE_LIMIT = 512L * 1024 * 1024

    data class CleanedFile(val file: File, val removed: Int, val remaining: Int, val note: String, val inputHash: ByteArray)

    /** Content URIs often have unknown AssetFileDescriptor lengths. Prefer OpenableColumns.SIZE. */
    fun inputSize(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        val reported = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
        if (reported > 0L) return reported
        return runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L }
            .getOrDefault(-1L)
    }

    /**
     * Disk-backed, cancellable metadata-only remux for single-file MP4 removal.
     * Only compatible streams are copied; the original URI is never modified.
     * Caller owns the returned temporary file and must delete it when finished.
     */
    suspend fun cleanFile(context: Context, uri: Uri, report: (VideoProgress) -> Unit = {}): CleanedFile {
        val advertised = inputSize(context, uri)
        val hasKnownSize = advertised > 0L
        if (hasKnownSize) {
            require(advertised <= LARGE_FILE_LIMIT) {
                "Choose a nonempty MP4 with a readable size of up to 512 MB."
            }
        }
        val cache = context.cacheDir
        // Input spool + output remux both need space; fail before touching the original.
        val requiredFree = if (hasKnownSize) advertised * 2L + 64L * 1024 * 1024 else 64L * 1024 * 1024
        check(cache.usableSpace > requiredFree) {
            "Insufficient temporary storage. Free space for two video copies and try again."
        }
        val input = File.createTempFile("metavault-large-source-", ".mp4", cache)
        val output = File.createTempFile("metavault-large-clean-", ".mp4", cache)
        var delivered = false
        try {
            val ctx = currentCoroutineContext()
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            var last = -1
            fun update(percent: Int, stage: String, bytes: Long? = null, totalSize: Long = advertised) {
                report(VideoProgress(stage, percent, totalSize, bytes))
            }
            update(0, "Reading original")
            val header = ByteArray(16)
            var total = 0L
            context.contentResolver.openInputStream(uri)?.use { reader ->
                input.outputStream().buffered().use { writer ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ctx.ensureActive()
                        val count = reader.read(buffer)
                        if (count == -1) break
                        if (count == 0) continue
                        if (total < header.size) {
                            val prefix = minOf(count, header.size - total.toInt())
                            System.arraycopy(buffer, 0, header, total.toInt(), prefix)
                        }
                        total += count
                        check(total <= LARGE_FILE_LIMIT) { "MP4 exceeds the 512 MB safe processing limit." }
                        if (!hasKnownSize) {
                            check(cache.usableSpace > 32L * 1024 * 1024) {
                                "Insufficient temporary storage. Free space for two video copies and try again."
                            }
                        }
                        writer.write(buffer, 0, count)
                        hash.update(buffer, 0, count)
                        if (hasKnownSize) {
                            val percent = (total * 48 / advertised).coerceAtMost(48).toInt()
                            if (percent != last) { update(percent, "Reading original"); last = percent }
                        } else if (last < 0 || total - last.toLong() * 1024 * 1024 >= 2L * 1024 * 1024) {
                            last = (total / (1024 * 1024)).toInt()
                            update((total * 48 / LARGE_FILE_LIMIT).coerceIn(1, 48).toInt(), "Reading original")
                        }
                    }
                }
            } ?: error("Cannot read this MP4 file")
            require(total in 1..LARGE_FILE_LIMIT) { "Choose a nonempty MP4 up to 512 MB." }
            if (hasKnownSize) {
                require(total == advertised) { "Video file changed while it was being read. Choose it again." }
            } else {
                check(cache.usableSpace > total + 32L * 1024 * 1024) {
                    "Insufficient temporary storage. Free space for two video copies and try again."
                }
            }
            val expectedSize = if (hasKnownSize) advertised else total
            require(looksLikeMp4(header)) { "Unsupported or invalid MP4 container." }
            ctx.ensureActive()
            update(48, "Checking video tracks", totalSize = expectedSize)
            val before = probe(input, requireCopyable = true)
            ctx.ensureActive()
            update(49, "Removing container metadata", 0, expectedSize)
            val args = arrayOf(
                "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                "-protocol_whitelist", "file", "-format_whitelist", "mov",
                "-i", input.path, "-map", "0", "-c", "copy",
                "-map_metadata", "-1", "-map_chapters", "-1",
                "-f", "mp4", output.path
            )
            val finished = CountDownLatch(1)
            val session = FFmpegKit.executeWithArgumentsAsync(args, { finished.countDown() })
            try {
                while (!finished.await(250, TimeUnit.MILLISECONDS)) {
                    ctx.ensureActive()
                    val written = output.length()
                    update(49 + (written * 48 / expectedSize).coerceIn(0, 48).toInt(), "Removing container metadata", written, expectedSize)
                    check(written <= LARGE_FILE_LIMIT && cache.usableSpace > 24L * 1024 * 1024) {
                        "MP4 output exceeds the safe limit or temporary storage ran out."
                    }
                }
                ctx.ensureActive()
            } finally {
                if (finished.count != 0L) {
                    FFmpegKit.cancel(session.sessionId)
                    // Keep temporary input alive until the native writer has stopped.
                    while (!finished.await(250, TimeUnit.MILLISECONDS)) FFmpegKit.cancel(session.sessionId)
                }
            }
            require(ReturnCode.isSuccess(session.returnCode)) {
                "MP4 stream-copy failed. Your original video remains unchanged."
            }
            check(output.length() in 1..LARGE_FILE_LIMIT) { "Output is empty or exceeds 512 MB." }
            update(98, "Verifying tracks and metadata", output.length(), expectedSize)
            val after = probe(output, requireCopyable = true)
            ctx.ensureActive()
            verifyTracks(before, after)
            val originalTags = before.tags.filterKeys { it !in structural }
            check(originalTags.keys.none { after.tags[it].orEmpty().isNotBlank() }) {
                "MP4 metadata verification failed; some original container tags remain."
            }
            update(100, "Copy verified", output.length(), expectedSize)
            delivered = true
            return CleanedFile(
                file = output,
                removed = originalTags.size,
                remaining = after.tags.count { it.key !in structural },
                note = "Verified MP4 container metadata removal. Video and audio were copied without re-encoding. " +
                    "Stream-level or embedded metadata may still be present.", inputHash = hash.digest()
            )
        } finally {
            input.delete()
            if (!delivered) output.delete()
        }
    }

    fun edit(context: Context, bytes: ByteArray, edits: Map<String, String>): CleanResult {
        require(edits.isNotEmpty() && edits.keys.all { it in editable }) {
            "No supported MP4 metadata fields selected"
        }
        return process(context, bytes, edits)
    }

    fun clean(context: Context, bytes: ByteArray): CleanResult = process(context, bytes, null)
}

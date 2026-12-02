package com.metavault.cleaner

import com.antonkarpenko.ffmpegkit.FFprobeKit
import com.antonkarpenko.ffmpegkit.ReturnCode
import java.io.File
import kotlin.math.abs
import org.json.JSONObject

private val audioInput = listOf("-protocol_whitelist", "file", "-format_whitelist", "mp3,mov,flac,ogg")
private data class AudioTrack(val codec: String, val seconds: Double, val channels: Int, val sampleRate: Int)

private fun audioTrack(file: File): AudioTrack {
    val args = listOf("-v", "error") + audioInput + listOf("-show_entries",
        "stream=codec_type,codec_name,channels,sample_rate:format=duration", "-of", "json", file.path)
    val session = FFprobeKit.executeWithArguments(args.toTypedArray())
    require(ReturnCode.isSuccess(session.returnCode)) { "Cannot read this audio container." }
    val json = JSONObject(session.output)
    val streams = json.getJSONArray("streams")
    val track = (0 until streams.length()).map { streams.getJSONObject(it) }
        .singleOrNull { it.optString("codec_type") == "audio" }
        ?: error("Select a file with exactly one audio track.")
    val duration = json.getJSONObject("format").optDouble("duration")
    val rate = track.optInt("sample_rate")
    val channels = track.optInt("channels")
    require(duration.isFinite() && duration in 0.001..14400.0 && channels in 1..8 && rate in 8000..192000) {
        "Audio duration, channel count or sample rate exceeds the supported range."
    }
    return AudioTrack(track.getString("codec_name"), duration, channels, rate)
}

internal fun transformAudio(input: File, output: File, plan: TransformPlan, active: () -> Unit, progress: (Float) -> Unit): String {
    active()
    val before = audioTrack(input)
    val flac = plan.audio == Output.FLAC
    require(flac || plan.audio == Output.M4A) { "Unsupported audio encoder." }
    val upper = (32_000 + (plan.quality - 35).coerceIn(0, 65) * 288_000L / 65)
    val rate = plannedRate(32_000L..upper, before.seconds, 0, plan.target)
    val encoding = if (flac) listOf("-c:a", "flac", "-compression_level", "8", "-f", "flac")
        else listOf("-c:a", "aac", "-b:a", rate.toString(), "-f", "ipod")
    val args = listOf("-v", "error", "-nostdin", "-y", "-xerror") + audioInput +
        listOf("-i", input.path, "-map", "0:a:0", "-vn", "-map_metadata", "-1", "-map_chapters", "-1", "-threads", "2") +
        encoding + output.path
    val estimate = if (flac) before.seconds * before.sampleRate * before.channels * 2 else rate * before.seconds / 8
    runMediaEncoder(args, output, estimate, active, progress)
    val after = audioTrack(output)
    check(after.codec == (if (flac) "flac" else "aac") && after.channels == before.channels &&
        (if (flac) after.sampleRate == before.sampleRate else true) &&
        abs(after.seconds - before.seconds) <= maxOf(.15, 2048.0 / before.sampleRate)) { "Audio verification failed." }
    return "${after.codec.uppercase()} · ${after.channels} ch · ${after.sampleRate} Hz · verified duration"
}

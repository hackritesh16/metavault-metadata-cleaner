package com.metavault.cleaner

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Format-aware ID3 editor. Audio bytes and unrelated frames are copied unchanged.
 *  Only standard ID3v2.3 tags are editable. Other formats remain view-only.
 */
internal object Mp3Metadata {
    val editable = linkedMapOf(
        "Title" to "TIT2", "Artist" to "TPE1", "Album" to "TALB",
        "Year" to "TYER", "Genre" to "TCON", "Comment" to "COMM"
    )
    private data class Tag(val version: Int, val flags: Int, val bodyEnd: Int, val end: Int)
    private data class Frame(val id: String, val offset: Int, val size: Int, val flags: Int)

    private fun tag(bytes: ByteArray): Tag? {
        if (bytes.size < 3 || bytes[0] != 73.toByte() ||
            bytes[1] != 68.toByte() || bytes[2] != 51.toByte()) return null
        require(bytes.size >= 10) { "Truncated ID3 header" }
        val version = bytes[3].toInt() and 255
        require(version in 2..4 && (6..9).all { bytes[it].toInt() and 128 == 0 }) {
            "Invalid or unsupported ID3 header"
        }
        val size = ((bytes[6].toInt() and 127) shl 21) or
            ((bytes[7].toInt() and 127) shl 14) or
            ((bytes[8].toInt() and 127) shl 7) or (bytes[9].toInt() and 127)
        val bodyEnd = 10L + size
        val footer = if (version == 4 && (bytes[5].toInt() and 16) != 0) 10 else 0
        require(bodyEnd + footer <= bytes.size) { "ID3 tag length exceeds file" }
        return Tag(version, bytes[5].toInt() and 255, bodyEnd.toInt(), (bodyEnd + footer).toInt())
    }

    private fun id3v1Start(bytes: ByteArray, start: Int): Int? {
        val p = bytes.size - 128
        return if (p >= start && bytes[p] == 84.toByte() &&
            bytes[p + 1] == 65.toByte() && bytes[p + 2] == 71.toByte()) p else null
    }

    private fun frames(bytes: ByteArray, t: Tag): List<Frame> {
        require(t.version == 3 && t.flags == 0) {
            "This ID3 version or special tag flags cannot be edited safely"
        }
        val out = mutableListOf<Frame>()
        var p = 10
        while (p + 10 <= t.bodyEnd) {
            if (bytes[p] == 0.toByte()) {
                require((p until t.bodyEnd).all { bytes[it] == 0.toByte() }) { "Invalid ID3 padding" }
                break
            }
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            require(id.matches(Regex("[A-Z0-9]{4}"))) { "Invalid frame ID" }
            val size = ByteBuffer.wrap(bytes, p + 4, 4).int
            require(size >= 0 && p.toLong() + 10 + size <= t.bodyEnd) { "Truncated ID3 frame" }
            val flags = ((bytes[p + 8].toInt() and 255) shl 8) or (bytes[p + 9].toInt() and 255)
            out += Frame(id, p, size, flags)
            p += 10 + size
        }
        return out
    }

    /**
     * Require a plausible first MPEG audio frame before changing tags. An .mp3 suffix or
     * valid ID3 header alone does not prove the file contains actual MPEG audio.
     * This is a conservative header check, not a substitute for playback QA.
     */
    private fun hasAudioFrame(bytes: ByteArray, offset: Int): Boolean {
        if (offset + 4 > bytes.size) return false
        val b0 = bytes[offset].toInt() and 255
        val b1 = bytes[offset + 1].toInt() and 255
        val b2 = bytes[offset + 2].toInt() and 255
        return b0 == 255 && (b1 and 0xe0) == 0xe0 &&
            (b1 and 0x18) != 0x18 && (b1 and 0x06) != 0 &&
            (b2 and 0xf0) != 0xf0 && (b2 and 0x0c) != 0x0c
    }

    fun canEdit(bytes: ByteArray): Boolean = runCatching {
        val current = tag(bytes)
        current?.let { frames(bytes, it) }
        hasAudioFrame(bytes, current?.end ?: 0)
    }.getOrDefault(false)

    private fun decode(bytes: ByteArray, comment: Boolean): String? {
        if (bytes.isEmpty()) return null
        val enc = bytes[0].toInt() and 255
        if (enc !in 0..1) return null
        var start = 1
        if (comment) {
            if (bytes.size < 5) return null
            start = 4 // language code followed by a terminated description
            if (enc == 0) {
                while (start < bytes.size && bytes[start] != 0.toByte()) start++
                start++
            } else {
                if (start + 1 < bytes.size &&
                    ((bytes[start] == 0xff.toByte() && bytes[start + 1] == 0xfe.toByte()) ||
                     (bytes[start] == 0xfe.toByte() && bytes[start + 1] == 0xff.toByte()))) start += 2
                while (start + 1 < bytes.size &&
                    !(bytes[start] == 0.toByte() && bytes[start + 1] == 0.toByte())) start += 2
                start += 2
            }
        }
        if (start > bytes.size) return null
        val raw = bytes.copyOfRange(start, bytes.size)
        return (if (enc == 0) String(raw, Charsets.ISO_8859_1) else String(raw, Charsets.UTF_16))
            .trim('\u0000', ' ', '\r', '\n').take(500).takeIf { it.isNotBlank() }
    }

    fun inspect(bytes: ByteArray): List<MetaField> {
        val found = linkedMapOf<String, String>()
        val t = tag(bytes)
        if (t != null && t.version == 3 && t.flags == 0) {
            frames(bytes, t).forEach { f ->
                val label = editable.entries.firstOrNull { it.value == f.id }?.key
                if (label != null && label !in found && f.flags == 0)
                    decode(bytes.copyOfRange(f.offset + 10, f.offset + 10 + f.size), f.id == "COMM")
                        ?.let { found[label] = it }
            }
        }
        id3v1Start(bytes, t?.end ?: 0)?.let { p ->
            listOf("Title" to 3, "Artist" to 33, "Album" to 63,
                "Year" to 93, "Comment" to 97).forEach { (label, offset) ->
                val size = if (label == "Year") 4 else 30
                val value = String(bytes, p + offset, size, Charsets.ISO_8859_1)
                    .trim('\u0000', ' ')
                if (value.isNotBlank() && label !in found) found[label] = value
            }
        }
        return found.map { (key, value) -> MetaField(key, value) }
    }

    private fun frame(id: String, text: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(1) // UTF-16 with BOM
        if (id == "COMM") {
            body.write("eng".toByteArray(Charsets.US_ASCII))
            body.write(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, 0)) // empty description
        }
        body.write(text.toByteArray(Charsets.UTF_16))
        val bytes = body.toByteArray()
        return id.toByteArray(Charsets.US_ASCII) +
            ByteBuffer.allocate(4).putInt(bytes.size).array() + byteArrayOf(0, 0) + bytes
    }

    fun edit(bytes: ByteArray, edits: Map<String, String>): CleanResult {
        require(edits.isNotEmpty() && edits.keys.all { it in editable }) {
            "Only supported ID3 text fields can be edited"
        }
        val t = tag(bytes)
        require(hasAudioFrame(bytes, t?.end ?: 0)) {
            "This file does not begin with a supported MPEG audio frame; metadata editing is unavailable"
        }
        val existing = if (t == null) emptyList() else frames(bytes, t)
        val replace = edits.keys.map { editable.getValue(it) }.toSet()
        require(existing.none { it.id in replace && it.flags != 0 }) {
            "Cannot edit protected ID3 frames"
        }
        val body = ByteArrayOutputStream()
        existing.filterNot { it.id in replace }.forEach { body.write(bytes, it.offset, it.size + 10) }
        edits.forEach { (key, value) ->
            require(value.length <= 4096 && '\u0000' !in value) { "Invalid or overly long metadata value" }
            if (value.isNotBlank()) body.write(frame(editable.getValue(key), value))
        }
        val data = body.toByteArray()
        require(data.size < (1 shl 28)) { "ID3 tag too large" }
        val start = t?.end ?: 0
        val end = id3v1Start(bytes, start) ?: bytes.size
        val audio = bytes.copyOfRange(start, end)
        val output = byteArrayOf(73, 68, 51, 3, 0, 0,
            ((data.size shr 21) and 127).toByte(), ((data.size shr 14) and 127).toByte(),
            ((data.size shr 7) and 127).toByte(), (data.size and 127).toByte()) + data + audio
        require(output.size <= MetadataEngine.MAX_BYTES) { "Edited file exceeds size limit" }
        val verified = inspect(output).associate { it.key to it.value }
        edits.forEach { (key, value) ->
            check(if (value.isBlank()) key !in verified else verified[key] == value) {
                "MP3 field verification failed: " + key
            }
        }
        check(output.takeLast(audio.size).toByteArray().contentEquals(audio)) { "Audio changed" }
        return CleanResult(output, edits.size, 0,
            "Verified edited ID3v2.3 fields. MPEG audio and unrelated frames retained. " +
                "Old ID3v1 tags were replaced; APE tags are not edited.")
    }

    fun clean(bytes: ByteArray): CleanResult {
        val t = tag(bytes)
        val start = t?.end ?: 0
        val end = id3v1Start(bytes, start) ?: bytes.size
        val output = bytes.copyOfRange(start, end)
        check(tag(output) == null && id3v1Start(output, 0) == null) {
            "ID3 metadata removal verification failed"
        }
        return CleanResult(output, (if (t != null) 1 else 0) + (if (end < bytes.size) 1 else 0),
            0, "Removed and verified ID3v2 and ID3v1 tags. Audio bytes are unchanged; " +
                "APE tags and other embedded metadata are not covered.")
    }
}

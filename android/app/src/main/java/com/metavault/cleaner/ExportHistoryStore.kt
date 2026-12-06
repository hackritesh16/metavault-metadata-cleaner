package com.metavault.cleaner

import android.content.Context
import java.io.File
import java.util.Base64

/**
 * Persists minimal local export history (output name, action summary, timestamp) in private app storage.
 * Never retains URIs, GPS coordinates, extracted metadata, or original file copies.
 */
internal object ExportHistoryStore {
    private const val FILE_NAME = "export_history.log"
    private const val MAX_ENTRIES = 100
    private val lock = Any()

    private fun encode(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun decode(encoded: String): String? =
        runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull()

    internal fun serialize(entries: List<HistoryEntry>): String =
        entries.take(MAX_ENTRIES).joinToString("\n") { entry ->
            "${entry.recordedAt}\t${encode(entry.name)}\t${encode(entry.detail)}"
        }

    internal fun deserialize(raw: String): List<HistoryEntry> =
        raw.lineSequence()
            .mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@mapNotNull null
                val recordedAt = parts[0].toLongOrNull() ?: return@mapNotNull null
                val name = decode(parts[1])?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val detail = decode(parts[2])?.trim().orEmpty()
                HistoryEntry(name, detail, recordedAt)
            }
            .take(MAX_ENTRIES)
            .toList()

    fun load(context: Context): List<HistoryEntry> = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return emptyList()
        return runCatching { deserialize(file.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
    }

    fun append(context: Context, entry: HistoryEntry): List<HistoryEntry> = synchronized(lock) {
        val updated = (listOf(entry) + load(context)).take(MAX_ENTRIES)
        write(context, updated)
        updated
    }

    fun clear(context: Context) = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists()) file.delete()
        File(context.filesDir, "$FILE_NAME.tmp").delete()
    }

    private fun write(context: Context, entries: List<HistoryEntry>) {
        val target = File(context.filesDir, FILE_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        temp.writeText(serialize(entries), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(serialize(entries), Charsets.UTF_8)
            temp.delete()
        }
    }
}

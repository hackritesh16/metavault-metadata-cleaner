package com.metavault.cleaner

import org.junit.Assert.*
import org.junit.Test

class ExportHistoryStoreTest {
    @Test fun roundTripPreservesEntriesAndSpecialCharacters() {
        val entries = listOf(
            HistoryEntry("trip photo (1).jpg", "Clean copy saved · no GPS", 1733500000123L),
            HistoryEntry("मेरा वीडियो.mp4", "Batch export\tverified", 1733500000456L)
        )
        val decoded = ExportHistoryStore.deserialize(ExportHistoryStore.serialize(entries))
        assertEquals(2, decoded.size)
        assertEquals("trip photo (1).jpg", decoded[0].name)
        assertEquals("Clean copy saved · no GPS", decoded[0].detail)
        assertEquals(1733500000123L, decoded[0].recordedAt)
        assertEquals("मेरा वीडियो.mp4", decoded[1].name)
        assertEquals("Batch export\tverified", decoded[1].detail)
        assertEquals(1733500000456L, decoded[1].recordedAt)
    }

    @Test fun malformedLinesAreSkippedSafely() {
        val raw = "not-a-number\ta\tb\nbadline\n12345\t" +
            java.util.Base64.getEncoder().encodeToString("ok.png".toByteArray()) + "\t" +
            java.util.Base64.getEncoder().encodeToString("Saved".toByteArray())
        val decoded = ExportHistoryStore.deserialize(raw)
        assertEquals(1, decoded.size)
        assertEquals("ok.png", decoded[0].name)
        assertEquals("Saved", decoded[0].detail)
    }
}

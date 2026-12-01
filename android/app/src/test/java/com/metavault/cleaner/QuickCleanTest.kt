package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickCleanTest {
    @Test fun countsOnlyIdentifyingFields() {
        val fields = listOf("GPS latitude", "GPS longitude", "Artist", "Camera serial", "Image width", "Software", "C2PA · claim")
            .map { MetaField(it, "x") }
        assertEquals(4, sensitiveFieldCount(fields))
        assertEquals(0, sensitiveFieldCount(emptyList()))
    }

    @Test fun formatLabelNamesTheFile() {
        assertEquals("JPEG", formatLabel("IMG_1.jpg", "image/jpeg"))
        assertEquals("PNG", formatLabel("shot.png", "image/png"))
        assertEquals("PDF", formatLabel("a.pdf", ""))
        assertEquals("PNG", formatLabel("noext", "image/png"))
    }

    @Test fun imageEditSheetListsOnlySavableFields() {
        assertEquals(listOf("Artist", "Description", "Copyright", "Software", "Date taken"), quickEditLabels(MetadataEngine.Kind.IMAGE))
        assertEquals(emptyList<String>(), quickEditLabels(MetadataEngine.Kind.UNSUPPORTED))
    }
}

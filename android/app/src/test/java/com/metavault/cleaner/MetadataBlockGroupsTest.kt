package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataBlockGroupsTest {
    private val image = MetadataEngine.Kind.IMAGE
    private fun block(key: String, kind: MetadataEngine.Kind = image) = metadataBlock(kind, key)

    @Test fun imageDescriptiveFieldsAreBasic() {
        listOf("Camera make", "Camera model", "Software", "Date taken", "Artist", "Copyright", "Description")
            .forEach { assertEquals(it, MetadataBlocks.BASIC, block(it)) }
    }

    @Test fun otherExifFieldsAndTheExifBlockAreExif() {
        listOf("Exposure time", "Aperture", "ISO", "Flash", "Orientation", "Image width", "EXIF block")
            .forEach { assertEquals(it, MetadataBlocks.EXIF, block(it)) }
    }

    @Test fun gpsFieldsAreGps() {
        listOf("GPS position", "Gps latitude", "Gps longitude ref", "Gps altitude")
            .forEach { assertEquals(it, MetadataBlocks.GPS, block(it)) }
    }

    @Test fun xmpIptcAndC2paUseTheLabelsTheScannersEmit() {
        assertEquals(MetadataBlocks.XMP, block("XMP block"))
        assertEquals(MetadataBlocks.XMP, block("XMP · dc:creator"))
        assertEquals(MetadataBlocks.IPTC, block("IPTC / Photoshop block"))
        assertEquals(MetadataBlocks.C2PA, block("C2PA content credentials"))
        assertEquals(MetadataBlocks.C2PA, block("C2PA · c2pa.actions.v2 · actions[0].action"))
    }

    @Test fun iccProfileIsItsOwnBlock() {
        assertEquals(MetadataBlocks.ICC, block("ICC Profile"))
    }

    @Test fun commentsTextChunksAndRawChunksAreOtherEmbeddedBlocks() {
        listOf("JPEG comment", "Other app block", "Text · Author", "AI · parameters", "Compressed text",
            "International text", "Last modified", "Embedded blocks", "pHYs", "gAMA")
            .forEach { assertEquals(it, MetadataBlocks.OTHER, block(it)) }
    }

    @Test fun nonImageFormatsUseDocumentOrMediaProperties() {
        assertEquals(MetadataBlocks.DOCUMENT, block("Title", MetadataEngine.Kind.PDF))
        assertEquals(MetadataBlocks.DOCUMENT, block("Creator", MetadataEngine.Kind.OFFICE))
        assertEquals(MetadataBlocks.XMP, block("Document XMP", MetadataEngine.Kind.PDF))
        assertEquals(MetadataBlocks.MEDIA, block("Title", MetadataEngine.Kind.MP3))
        assertEquals(MetadataBlocks.MEDIA, block("Duration", MetadataEngine.Kind.MP4))
        assertEquals(MetadataBlocks.MEDIA, block("Bitrate", MetadataEngine.Kind.OTHER_MEDIA))
    }

    @Test fun blocksAreOrderedAndEveryFieldAppearsExactlyOnce() {
        val fields = listOf(
            MetaField("C2PA content credentials", "10 bytes"), MetaField("Exposure time", "1/100"),
            MetaField("XMP block", "5 bytes"), MetaField("Camera make", "X"), MetaField("GPS position", "1, 2"),
            MetaField("JPEG comment", "hi"), MetaField("Aperture", "2.8"), MetaField("IPTC / Photoshop block", "9 bytes")
        )
        val grouped = groupMetadata(image, fields)
        assertEquals(listOf(MetadataBlocks.BASIC, MetadataBlocks.EXIF, MetadataBlocks.GPS, MetadataBlocks.XMP,
            MetadataBlocks.IPTC, MetadataBlocks.C2PA, MetadataBlocks.OTHER), grouped.map { it.first })
        assertEquals(fields.size, grouped.sumOf { it.second.size })
        assertEquals(fields.toSet(), grouped.flatMap { it.second }.toSet())
        // Fields keep their original order inside a block.
        assertEquals(listOf("Exposure time", "Aperture"), grouped.first { it.first == MetadataBlocks.EXIF }.second.map { it.key })
    }

    @Test fun emptyInputGivesNoBlocks() {
        assertTrue(groupMetadata(image, emptyList()).isEmpty())
    }
}

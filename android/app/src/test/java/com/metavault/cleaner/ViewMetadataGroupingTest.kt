package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewMetadataGroupingTest {
    private val exif = setOf("Exposure time", "Aperture", "ISO", "Gps latitude", "Image width", "Color space")

    private fun f(key: String, value: String = "x") = MetaField(key, value)

    private fun groups(vararg keys: String, kind: MetadataEngine.Kind = MetadataEngine.Kind.IMAGE) =
        groupMetadata(keys.map { f(it) }, kind, exif)

    @Test
    fun imageFieldsLandInTheExpectedBlocksInFixedOrder() {
        val result =
            groups(
                "C2PA content credentials",
                "C2PA · Issuer",
                "XMP block",
                "XMP · creator",
                "IPTC / Photoshop block",
                "Exposure time",
                "GPS position",
                "Gps latitude",
                "Camera make",
                "EXIF block",
                "JPEG comment",
            )
        assertEquals(
            listOf(
                MetaBlock.BASIC,
                MetaBlock.EXIF,
                MetaBlock.GPS,
                MetaBlock.XMP,
                MetaBlock.IPTC,
                MetaBlock.C2PA,
                MetaBlock.OTHER,
            ),
            result.map { it.block },
        )
        assertEquals(listOf("Camera make"), result[0].fields.map { it.key })
        assertEquals(listOf("Exposure time", "EXIF block"), result[1].fields.map { it.key })
        assertEquals(listOf("GPS position", "Gps latitude"), result[2].fields.map { it.key })
        assertEquals(listOf("XMP block", "XMP · creator"), result[3].fields.map { it.key })
        assertEquals(listOf("C2PA content credentials", "C2PA · Issuer"), result[5].fields.map { it.key })
        assertEquals(listOf("JPEG comment"), result[6].fields.map { it.key })
    }

    @Test
    fun noFieldIsEverDroppedOrDuplicated() {
        val keys =
            listOf(
                "Camera make", "Exposure time", "GPS position", "XMP block", "AI · parameters",
                "Text · Comment", "Last modified", "Some future block", "Image width", "Color space",
            )
        val result = groupMetadata(keys.map { f(it) }, MetadataEngine.Kind.IMAGE, exif)
        assertEquals(keys.sorted(), result.flatMap { g -> g.fields.map { it.key } }.sorted())
        assertEquals(keys.size, result.sumOf { it.fields.size })
    }

    @Test
    fun unknownLabelsGoToAdditionalBlocks() {
        val result = groups("AI · parameters", "Text · Comment", "Last modified", "Some future block")
        assertEquals(1, result.size)
        assertEquals(MetaBlock.OTHER, result.single().block)
        assertEquals(4, result.single().fields.size)
    }

    @Test
    fun emptyBlocksAreNotListed() {
        assertTrue(groups().isEmpty())
        assertEquals(listOf(MetaBlock.GPS), groups("GPS position").map { it.block })
    }

    @Test
    fun officeFieldsFormOneDocumentPropertiesBlock() {
        val result = groups("creator", "lastModifiedBy", "Company", kind = MetadataEngine.Kind.OFFICE)
        assertEquals(1, result.size)
        assertEquals("Document properties", result.single().title)
        assertEquals(3, result.single().fields.size)
    }

    @Test
    fun mediaLocationIsShownAsGpsAndTheRestAsMediaProperties() {
        val result = groups("Title", "Artist", "Location", kind = MetadataEngine.Kind.OTHER_MEDIA)
        assertEquals(listOf("Media properties", "GPS"), result.map { it.title }.sortedByDescending { it.length }.let { listOf(it[0], it[1]) })
        assertEquals(listOf("Location"), result.first { it.block == MetaBlock.GPS }.fields.map { it.key })
        assertEquals(2, result.first { it.block == MetaBlock.PROPERTIES }.fields.size)
    }

    @Test
    fun fileTypeLabelCombinesExtensionAndMime() {
        assertEquals("JPG · image/jpeg", fileTypeLabel("photo.jpg", "image/jpeg"))
        assertEquals("DOCX", fileTypeLabel("report.docx", "application/octet-stream"))
        assertEquals("audio/mpeg", fileTypeLabel("track", "audio/mpeg"))
        assertEquals("Unknown type", fileTypeLabel("file", ""))
    }
}

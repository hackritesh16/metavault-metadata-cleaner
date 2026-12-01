package com.metavault.cleaner

import java.util.Locale

/** Blocks shown on the View Metadata page, in display order. */
internal object MetadataBlocks {
    const val BASIC = "Basic"
    const val EXIF = "EXIF"
    const val GPS = "GPS"
    const val XMP = "XMP"
    const val IPTC = "IPTC"
    const val C2PA = "C2PA"
    const val ICC = "ICC profile"
    const val MEDIA = "Media properties"
    const val DOCUMENT = "Document properties"
    const val OTHER = "Other embedded blocks"

    val order = listOf(BASIC, EXIF, GPS, XMP, IPTC, C2PA, ICC, MEDIA, DOCUMENT, OTHER)
}

/** Descriptive EXIF fields the engine lists first for images (see MetadataEngine.DISPLAY_TAGS). */
private val BASIC_IMAGE_FIELDS = setOf(
    "Camera make", "Camera model", "Software", "Date", "Date taken", "Date digitized",
    "Artist", "Copyright", "Description"
)

// Raw PNG chunk names such as "pHYs" or "gAMA" are listed by their four-letter type. EXIF labels are Title case.
private val RAW_CHUNK_NAME = Regex("[A-Za-z]{4}")
private val TITLE_CASE_WORD = Regex("[A-Z][a-z]{3}")

/**
 * Chooses the display block for one field the engine returned. This only classifies existing fields by the labels
 * the scanners emit; it never reads the file and never drops a field.
 */
internal fun metadataBlock(kind: MetadataEngine.Kind, key: String): String {
    val k = key.lowercase(Locale.ROOT)
    return when {
        k.startsWith("c2pa") -> MetadataBlocks.C2PA
        "xmp" in k -> MetadataBlocks.XMP
        "iptc" in k || "photoshop" in k -> MetadataBlocks.IPTC
        k.startsWith("gps") -> MetadataBlocks.GPS
        kind == MetadataEngine.Kind.IMAGE -> imageBlock(key, k)
        kind == MetadataEngine.Kind.PDF || kind == MetadataEngine.Kind.OFFICE -> MetadataBlocks.DOCUMENT
        else -> MetadataBlocks.MEDIA
    }
}

private fun imageBlock(key: String, k: String): String = when {
    k == "exif block" -> MetadataBlocks.EXIF
    k.startsWith("icc") -> MetadataBlocks.ICC
    key in BASIC_IMAGE_FIELDS -> MetadataBlocks.BASIC
    k == "jpeg comment" || k == "other app block" || k == "embedded blocks" || k == "compressed text" ||
        k == "international text" || k == "last modified" ||
        k.startsWith("text · ") || k.startsWith("ai · ") ||
        (RAW_CHUNK_NAME.matches(key) && !TITLE_CASE_WORD.matches(key)) -> MetadataBlocks.OTHER
    else -> MetadataBlocks.EXIF
}

/** Groups fields into blocks in a fixed order. Every input field appears in exactly one block, in its original order. */
internal fun groupMetadata(kind: MetadataEngine.Kind, fields: List<MetaField>): List<Pair<String, List<MetaField>>> =
    fields.groupBy { metadataBlock(kind, it.key) }.toList().sortedBy { (title, _) ->
        MetadataBlocks.order.indexOf(title).let { if (it < 0) Int.MAX_VALUE else it }
    }

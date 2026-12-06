package com.metavault.cleaner

import org.junit.Assert.*
import org.junit.Test

class MetadataInspectionStateTest {
    private val photo = MetadataDocumentRef("content://photos/1", "photo.jpg", "image/jpeg")
    private val other = MetadataDocumentRef("content://photos/2", "other.jpg", "image/jpeg")
    private val metadata = listOf(MetaField("Artist", "Original"), MetaField("Image width", "1080"))

    @Test fun inspectorToEditKeepsTheExactCompletedInspection() {
        val inspected = MetadataInspectionState().begin(photo).complete(photo, metadata, true)
        assertSame(metadata, inspected.forFile(photo).fields)
        assertTrue(inspected.forFile(photo).canEdit)
        assertFalse(inspected.forFile(photo).loading)
    }

    @Test fun selectingAnotherFileImmediatelyMasksOldMetadata() {
        val inspected = MetadataInspectionState().begin(photo).complete(photo, metadata, true)
        val next = inspected.forFile(other)
        assertNull(next.fields)
        assertFalse(next.canEdit)
        assertTrue(next.loading)
        assertEquals(other, next.document)
    }

    @Test fun retryKeepsPreviousFieldsUntilNewResultsArrive() {
        val inspected = MetadataInspectionState().begin(photo).complete(photo, metadata, true)
        val retry = inspected.begin(photo)
        assertSame(metadata, retry.fields)
        assertTrue(retry.loading)
        assertEquals(metadata, retry.complete(photo, metadata, true).fields)
    }

    @Test fun staleScanCannotOverwriteTheNewDocument() {
        val pendingOther = MetadataInspectionState().begin(other)
        assertSame(pendingOther, pendingOther.complete(photo, metadata, true))
        assertSame(pendingOther, pendingOther.fail(photo, "late error"))
    }

    @Test fun fieldsAppearBeforeEditProbeAndRejectStaleProbeResults() {
        val ready = MetadataInspectionState().begin(photo).fieldsReady(photo, metadata)
        assertSame(metadata, ready.fields)
        assertFalse(ready.loading)
        assertTrue(ready.checkingEdit)
        assertFalse(ready.canEdit)
        val next = ready.begin(other)
        assertSame(next, next.fieldsReady(photo, metadata))
        assertSame(next, next.complete(photo, metadata, true))
        assertFalse(ready.complete(photo, metadata, true).checkingEdit)
    }

    @Test fun cleanerEditCategoryAndSizeRules() {
        assertTrue(CleanerGroup.Visual.acceptsEdit("clip.mp4", "video/mp4"))
        assertFalse(CleanerGroup.Visual.acceptsEdit("clip.mov", "video/quicktime"))
        assertFalse(CleanerGroup.Documents.acceptsEdit("photo.png", "image/png"))
        assertTrue(CleanerGroup.Documents.acceptsEdit("paper.pdf", "application/pdf"))
        assertFalse(CleanerGroup.Visual.acceptsEdit("paper.pdf", "application/pdf"))
        assertFalse(exceedsMetadataLimit(null))
        assertFalse(exceedsMetadataLimit(MetadataEngine.MAX_BYTES))
        assertTrue(exceedsMetadataLimit(MetadataEngine.MAX_BYTES + 1))
        assertFalse(exceedsCleanLimit(MetadataEngine.Kind.MP4, MetadataEngine.MAX_BYTES + 1))
        assertFalse(exceedsCleanLimit(MetadataEngine.Kind.MP4, Mp4Metadata.LARGE_FILE_LIMIT))
        assertTrue(exceedsCleanLimit(MetadataEngine.Kind.MP4, Mp4Metadata.LARGE_FILE_LIMIT + 1))
        assertTrue(exceedsCleanLimit(MetadataEngine.Kind.IMAGE, MetadataEngine.MAX_BYTES + 1))
    }

    @Test fun failedScanHasAnExplicitErrorInsteadOfSilentBlankEditor() {
        val failed = MetadataInspectionState().begin(photo).fail(photo, "Read failed")
        assertFalse(failed.loading)
        assertEquals("Read failed", failed.error)
        assertNull(failed.fields)
    }

    @Test fun sameUriWithDifferentFileMetadataIsTreatedAsNew() {
        val updated = photo.copy(name = "renamed.jpg")
        val inspected = MetadataInspectionState().begin(photo).complete(photo, metadata, true)
        assertNull(inspected.forFile(updated).fields)
        assertTrue(inspected.forFile(updated).loading)
    }
}

package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataWorkflowLogicTest {
    private val original = listOf(MetaField("Title", "Old"), MetaField("Artist", "Someone"))

    @Test fun changedMetadata_returnsOnlyEditedValues() {
        assertEquals(mapOf("Title" to "New"), changedMetadata(original, mapOf("Title" to "New", "Artist" to "Someone")))
    }

    @Test fun changedMetadata_unchangedValuesGiveNoEdits() {
        assertTrue(changedMetadata(original, mapOf("Title" to "Old", "Artist" to "Someone")).isEmpty())
    }

    @Test fun changedMetadata_clearingAFieldIsAChange() {
        assertEquals(mapOf("Title" to ""), changedMetadata(original, mapOf("Title" to "")))
    }

    @Test fun changedMetadata_newValueForAbsentFieldIsAChange() {
        assertEquals(mapOf("Album" to "A"), changedMetadata(original, mapOf("Album" to "A")))
    }

    @Test fun changedMetadata_blankValueForAbsentFieldIsNotAChange() {
        assertTrue(changedMetadata(original, mapOf("Album" to "")).isEmpty())
    }

    @Test fun metadataExtension_usesLowercasedFileNameExtension() {
        assertEquals("jpg", metadataExtension("Photo.JPG", "image/jpeg"))
    }

    @Test fun readOnlyMetadata_whenEditableListsOnlyFieldsWithoutAnEditor() {
        val fields = listOf(MetaField("Title", "T"), MetaField("Encoder", "E"), MetaField("GPS position", "G"))
        assertEquals(listOf("Encoder", "GPS position"), readOnlyMetadata(fields, setOf("Title"), editable = true).map { it.key })
    }

    @Test fun readOnlyMetadata_whenEditingUnavailableListsEveryField() {
        val fields = listOf(MetaField("Title", "T"), MetaField("Encoder", "E"))
        assertEquals(listOf("Title", "Encoder"), readOnlyMetadata(fields, setOf("Title"), editable = false).map { it.key })
    }

    @Test fun readOnlyMetadata_isEmptyWhenEveryFieldIsEditable() {
        assertTrue(readOnlyMetadata(listOf(MetaField("Title", "T")), setOf("Title"), editable = true).isEmpty())
    }
}

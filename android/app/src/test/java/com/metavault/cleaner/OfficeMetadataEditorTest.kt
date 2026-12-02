package com.metavault.cleaner

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficeMetadataEditorTest {
    private val core = """
        <cp:coreProperties
          xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
          xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:title>Old</dc:title><dc:creator>Alice</dc:creator>
        </cp:coreProperties>
    """.trimIndent().toByteArray()

    private fun archive(coreXml: ByteArray = core, signed: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun part(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = entry.size
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            part("[Content_Types].xml", "<Types/>".toByteArray(), true)
            part("word/document.xml", "<w:document>Important body</w:document>".toByteArray())
            part("docProps/core.xml", coreXml)
            if (signed) part("_xmlsignatures/sig1.xml", "<Signature/>".toByteArray())
        }
        return out.toByteArray()
    }

    private fun parts(bytes: ByteArray): Map<String, Pair<Int, ByteArray>> {
        val result = linkedMapOf<String, Pair<Int, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                result[entry.name] = entry.method to zip.readBytes()
                entry = zip.nextEntry
            }
        }
        return result
    }

    @Test fun editsCoreValuesAndPreservesAllOtherPartBytesAndMethods() {
        val original = archive()
        val edited = OfficeMetadataEditor.edit(original, "docx",
            mapOf("Title" to "Personal & <safe>", "Author" to "New author"))
        val before = parts(original)
        val after = parts(edited.bytes)
        assertEquals(before.keys, after.keys)
        before.filterKeys { it != "docProps/core.xml" }.forEach { (name, originalPart) ->
            assertEquals(originalPart.first, after.getValue(name).first)
            assertTrue(originalPart.second.contentEquals(after.getValue(name).second))
        }
        val outCore = String(after.getValue("docProps/core.xml").second)
        assertTrue(outCore.contains("Personal &amp; &lt;safe&gt;"))
        assertTrue(outCore.contains("New author"))
        assertTrue(OfficeMetadataEditor.canEdit(edited.bytes, "docx"))
        assertTrue(String(before.getValue("docProps/core.xml").second).contains("Alice"))
    }

    @Test fun editingSignedOrWrongFormatIsNotAdvertised() {
        assertFalse(OfficeMetadataEditor.canEdit(archive(signed = true), "docx"))
        assertFalse(OfficeMetadataEditor.canEdit(archive(), "xlsx"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun cleaningSignedDocumentIsRejected() {
        MetadataEngine.cleanOffice(archive(signed = true))
    }

    @Test fun cleaningUnsignedDocumentPreservesNonPropertyParts() {
        val source = archive()
        val cleaned = MetadataEngine.cleanOffice(source)
        OfficeMetadataEditor.verifyClean(source, cleaned.bytes, "docx")
        val content = parts(cleaned.bytes)
        assertEquals("<w:document>Important body</w:document>",
            String(content.getValue("word/document.xml").second))
    }

    @Test fun disallowsDtdInCoreProperties() {
        val malicious = """<!DOCTYPE x [<!ENTITY xx SYSTEM "file:///secret">]><cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"/>"""
        assertFalse(OfficeMetadataEditor.canEdit(archive(malicious.toByteArray()), "docx"))
    }
}

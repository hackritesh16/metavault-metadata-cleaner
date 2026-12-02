package com.metavault.cleaner

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfMetadataInstrumentedTest {
    @Test
    fun readAndCleanInfoAndXmp_preservesPages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val before = ByteArrayOutputStream()
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.documentInformation.title = "Private title"
            document.documentInformation.author = "Private author"
            document.documentInformation.setCustomMetadataValue("PrivateTag", "private-value")
            val xmp = PDMetadata(document)
            xmp.importXMPMetadata(
                """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/" dc:description="Private details"/></rdf:RDF></x:xmpmeta>""".toByteArray()
            )
            document.documentCatalog.metadata = xmp
            document.save(before)
        }

        val fields = PdfMetadata.inspect(context, before.toByteArray())
        assertTrue(fields.any { it.key == "Author" && it.value == "Private author" })
        assertTrue(fields.any { it.key == "PrivateTag" && it.value == "private-value" })
        assertTrue(fields.any { it.key == "Document XMP" })

        val cleaned = PdfMetadata.clean(context, before.toByteArray())
        assertTrue(PdfMetadata.inspect(context, prepareBatchCopy(BatchFormat.PDF, before.toByteArray(), context).bytes).isEmpty())
        assertTrue(cleaned.removed >= 4)
        assertFalse(cleaned.bytes.isEmpty())
        PDDocument.load(cleaned.bytes).use { verified ->
            assertEquals(1, verified.numberOfPages)
            assertTrue(verified.documentInformation.metadataKeys.isEmpty())
            assertNull(verified.documentCatalog.metadata)
        }
        assertTrue(PdfMetadata.inspect(context, cleaned.bytes).isEmpty())
    }

    @Test
    fun editPdfInfo_verifiesNewValuesAndPreservesPageCount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val original = ByteArrayOutputStream()
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.documentInformation.title = "Old title"
            document.documentInformation.author = "Old author"
            document.save(original)
        }
        val edited = PdfMetadata.edit(context, original.toByteArray(),
            mapOf("Title" to "New title", "Author" to "New author"))
        assertEquals("New title", PdfMetadata.inspect(context, edited.bytes)
            .first { it.key == "Title" }.value)
        PDDocument.load(edited.bytes).use { result ->
            assertEquals(1, result.numberOfPages)
            assertEquals("New author", result.documentInformation.author)
        }
        PDDocument.load(original.toByteArray()).use { untouched ->
            assertEquals("Old title", untouched.documentInformation.title)
        }
    }
}

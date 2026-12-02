package com.metavault.cleaner

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MetadataWorkflowTest {
    @Test fun editedCopyRoundTripsThroughConversionAndVerifier() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = File.createTempFile("workflow-", ".jpg", context.cacheDir)
        val output = File.createTempFile("workflow-", ".png", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            original.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            image.recycle()
            val source = original.readBytes()
            val edits = changedMetadata(listOf(MetaField("Software", "Existing")), mapOf("Artist" to "MetaVault QA", "Software" to "Existing"))
            assertEquals(mapOf("Artist" to "MetaVault QA"), edits)
            val prepared = MetadataEngine.editImage(context, Uri.fromFile(original), mapOf("Artist" to "MetaVault QA"))
            output.writeBytes(convertMetadataCopy(context, prepared.bytes, "png", edits))
            verifyMetadataEdits(context, Uri.fromFile(output), "png", edits)
            assertTrue(runCatching { verifyMetadataEdits(context, Uri.fromFile(output), "png", mapOf("Artist" to "Wrong")) }.isFailure)
            assertArrayEquals(source, original.readBytes())
        } finally {
            original.delete()
            output.delete()
        }
    }
}

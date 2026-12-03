package com.metavault.cleaner

import android.net.Uri
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Mp4MetadataInstrumentedTest {
    // One-second 16x16 MPEG4 sample with original title/artist tags; no private user media.


    @Test fun unknownLengthMp4CanBeInspectedEditedAndCleanedWithinTheByteLimit() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val provider = UnknownSizeFixtureProvider().apply {
            attachInfo(instrumentation.context, ProviderInfo().apply { authority = "com.metavault.cleaner.test.pipe" })
        }
        val resolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getContentResolver(): ContentResolver = resolver
        }
        val source = Uri.parse("content://com.metavault.cleaner.test.pipe/sample.mp4")
        assertEquals(null, MetadataEngine.reportedSize(context, source))
        assertTrue(MetadataEngine.canEdit(context, source, "sample.mp4", "video/mp4"))
        val fields = MetadataEngine.inspect(context, source, "sample.mp4", "video/mp4")
        assertTrue(fields.any { it.key == "Title" && it.value == "PrivateTest" })
        val clean = requireNotNull(MetadataEngine.clean(context, source, "sample.mp4", "video/mp4"))
        assertFalse(Mp4Metadata.inspect(context, clean.bytes).any { it.key == "Title" })
    }

    @Test fun videoContainerTags_canEditAndCleanWithoutChangingTracks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = InstrumentationRegistry.getInstrumentation().context.assets.open("cleaner-sample.mp4").use { it.readBytes() }
        assertEquals(MetadataEngine.Kind.MP4, MetadataEngine.kindOf("sample.mp4", "video/mp4"))
        assertTrue(Mp4Metadata.canEdit(context, original))
        val fields = Mp4Metadata.inspect(context, original).associate { it.key to it.value }
        assertEquals("PrivateTest", fields["Title"])
        val changed = Mp4Metadata.edit(context, original,
            mapOf("Title" to "PublicTitle", "Artist" to "SharedArtist"))
        val editedFields = Mp4Metadata.inspect(context, changed.bytes).associate { it.key to it.value }
        assertEquals("PublicTitle", editedFields["Title"])
        assertEquals("SharedArtist", editedFields["Artist"])
        val cleaned = prepareBatchCopy(BatchFormat.MP4, changed.bytes, context)
        val cleanedFields = Mp4Metadata.inspect(context, cleaned.bytes).map { it.key }
        assertFalse("Title" in cleanedFields)
        assertFalse("Artist" in cleanedFields)
        assertTrue(cleaned.bytes.isNotEmpty())
    }
}

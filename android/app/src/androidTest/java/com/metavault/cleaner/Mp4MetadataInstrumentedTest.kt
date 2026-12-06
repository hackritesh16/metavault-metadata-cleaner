package com.metavault.cleaner

import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.DataOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private fun sample() = InstrumentationRegistry.getInstrumentation().context.assets.open("video/metadata-sample.mp4").use { it.readBytes() }

    @Test fun largeVideoProgressCancelOverwriteAndRestore() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val gallery = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val stem = "metavault-test-" + System.nanoTime()
        val source = requireNotNull(resolver.insert(gallery, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$stem.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/MetaVault/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val generated = mutableListOf<File>()
        try {
            // Valid top-level free atom makes this a >64 MiB source without extra heap use.
            val fixtureBytes = sample()
            DataOutputStream(requireNotNull(resolver.openOutputStream(source))).use { out ->
                out.write(fixtureBytes)
                out.writeInt(64 * 1024 * 1024 + 8)
                out.writeBytes("free")
                val slab = ByteArray(64 * 1024)
                repeat(1024) { out.write(slab) }
            }
            resolver.update(source, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val orig = requireNotNull(resolver.openInputStream(source)).use { backupDigest(it, limit = Mp4Metadata.LARGE_FILE_LIMIT) }
            val initial = context.cacheDir.list().orEmpty().toSet()
            var producedAfterCancel = false
            val job = launch {
                Mp4Metadata.cleanFile(context, source) {
                    if (it.percent in 3..48) cancel()
                }
                producedAfterCancel = true
            }
            job.join()
            assertTrue(job.isCancelled)
            assertFalse(producedAfterCancel)
            assertTrue(context.cacheDir.list().orEmpty().none { it.startsWith("metavault-large-") && it !in initial })
            val reports = mutableListOf<VideoProgress>()
            val prepared = Mp4Metadata.cleanFile(context, source, reports::add)
            generated += prepared.file
            assertTrue(reports.zipWithNext().all { it.first.percent <= it.second.percent })
            assertEquals(100, reports.last().percent)
            assertEquals(prepared.file.length(), reports.last().output)
            assertTrue(orig.contentEquals(prepared.inputHash))
            val backup = backupOriginal(context, source, "$stem.mp4", Mp4Metadata.LARGE_FILE_LIMIT)
            generated += backup
            generated += File(backup.path + ".uri")
            replaceVideo(context, source, prepared.file, backup, prepared.inputHash)
            verifySavedFile(prepared.file) { requireNotNull(resolver.openInputStream(source)) }
            replaceVideo(context, source, backup, backup)
            assertTrue(requireNotNull(resolver.openInputStream(source)).use {
                backupDigest(it, limit = Mp4Metadata.LARGE_FILE_LIMIT)
            }.contentEquals(orig))
        } finally {
            resolver.delete(source, null, null)
            generated.forEach { it.delete() }
        }
    }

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
        val original = sample()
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

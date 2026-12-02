package com.metavault.cleaner

import android.util.Base64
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
    private val fixture = "AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAAAhmcmVlAAAAHG1kYXQAAAGzABAHAAABthYJGFBtgsgeDwAAA4dtb292AAAAbG12aGQAAAAAAAAAAAAAAAAAAAPoAAAD6AABAAABAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAAACa3RyYWsAAABcdGtoZAAAAAMAAAAAAAAAAAAAAAEAAAAAAAAD6AAAAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAEAAAABAAAAAAACRlZHRzAAAAHGVsc3QAAAAAAAAAAQAAA+gAAAAAAAEAAAAAAeNtZGlhAAAAIG1kaGQAAAAAAAAAAAAAAAAAAEAAAABAAFXEAAAAAAAtaGRscgAAAAAAAAAAdmlkZQAAAAAAAAAAAAAAAFZpZGVvSGFuZGxlcgAAAAGObWluZgAAABR2bWhkAAAAAQAAAAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAABTnN0YmwAAADqc3RzZAAAAAAAAAABAAAA2m1wNHYAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAEAAQAEgAAABIAAAAAAAAAAETTGF2YzYxLjE5LjEwMSBtcGVnNAAAAAAAAAAAAAAAAAAY//8AAABgZXNkcwAAAAADgICATwABAASAgIBBIBEAAAAAAw1AAAAAoAWAgIAvAAABsAEAAAG1iRMAAAEAAAABIADEjYgADQCEAhRjAAABskxhdmM2MS4xOS4xMDEGgICAAQIAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAAMNQAAAAKAAAAAYc3R0cwAAAAAAAAABAAAAAQAAQAAAAAAcc3RzYwAAAAAAAAABAAAAAQAAAAEAAAABAAAAFHN0c3oAAAAAAAAAFAAAAAEAAAAUc3RjbwAAAAAAAAABAAAALAAAAKh1ZHRhAAAAoG1ldGEAAAAAAAAAIWhkbHIAAAAAAAAAAG1kaXJhcHBsAAAAAAAAAAAAAAAAc2lsc3QAAAAjqW5hbQAAABtkYXRhAAAAAQAAAABQcml2YXRlVGVzdAAAACSpQVJUAAAAHGRhdGEAAAABAAAAAEhpZGRlbkFydGlzdAAAACSpdG9vAAAAHGRhdGEAAAABAAAAAExhdmY2MS43LjEwMw=="

    @Test fun videoContainerTags_canEditAndCleanWithoutChangingTracks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = Base64.decode(fixture, Base64.DEFAULT)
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

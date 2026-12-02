package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp3MetadataTest {
    // MPEG-like bytes are fixed input; tests check byte preservation, not playback decoding.
    private val audio = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64) +
        ByteArray(250) { (it and 127).toByte() }

    @Test fun editWritesReadableId3AndPreservesAudio() {
        val edited = Mp3Metadata.edit(audio, mapOf(
            "Title" to "Safe song", "Artist" to "An artist", "Comment" to "A comment"
        ))
        val fields = Mp3Metadata.inspect(edited.bytes).associate { it.key to it.value }
        assertEquals("Safe song", fields["Title"])
        assertEquals("An artist", fields["Artist"])
        assertEquals("A comment", fields["Comment"])
        assertTrue(edited.bytes.takeLast(audio.size).toByteArray().contentEquals(audio))
        assertTrue(Mp3Metadata.canEdit(edited.bytes))
    }

    @Test fun changingOneTagPreservesOtherFrames() {
        val original = Mp3Metadata.edit(audio, mapOf("Title" to "Before", "Artist" to "Keep"))
        val updated = Mp3Metadata.edit(original.bytes, mapOf("Title" to "After"))
        val fields = Mp3Metadata.inspect(updated.bytes).associate { it.key to it.value }
        assertEquals("After", fields["Title"])
        assertEquals("Keep", fields["Artist"])
        assertTrue(updated.bytes.takeLast(audio.size).toByteArray().contentEquals(audio))
    }

    @Test fun emptyEditedFieldAlsoRemovesConflictingId3v1() {
        val old = ByteArray(128)
        "TAG".toByteArray().copyInto(old, 0)
        "Old title".toByteArray().copyInto(old, 3)
        val output = Mp3Metadata.edit(audio + old, mapOf("Title" to ""))
        assertFalse(Mp3Metadata.inspect(output.bytes).any { it.key == "Title" })
        assertTrue(output.bytes.takeLast(audio.size).toByteArray().contentEquals(audio))
    }

    @Test fun cleanVerifiesId3RemovalWithoutChangingAudio() {
        val edited = Mp3Metadata.edit(audio, mapOf("Title" to "Private"))
        val cleaned = MetadataEngine.cleanMp3(edited.bytes)
        assertEquals(1, cleaned.removed)
        assertTrue(cleaned.bytes.contentEquals(audio))
    }

    @Test fun fakeMp3WithoutMpegAudioCannotBeEdited() {
        val fake = "ID3 is not an audio stream".toByteArray()
        assertFalse(Mp3Metadata.canEdit(fake))
        assertFalse(Mp3Metadata.canEdit(ByteArray(300) { 0x55.toByte() }))
    }

    @Test fun invalidAndV24TagsAreNotEditable() {
        val invalid = byteArrayOf(73, 68, 51, 3, 0, 0, 127, 127, 127, 127) + audio
        assertFalse(Mp3Metadata.canEdit(invalid))
        val v24 = byteArrayOf(73, 68, 51, 4, 0, 0, 0, 0, 0, 0) + audio
        assertFalse(Mp3Metadata.canEdit(v24))
        assertTrue(Mp3Metadata.inspect(v24).isEmpty())
    }
}

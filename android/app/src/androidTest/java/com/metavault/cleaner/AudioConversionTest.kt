package com.metavault.cleaner

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class AudioConversionTest {
    @Test fun convertAndVerifyAllFourAudioInputs() {
        val test = InstrumentationRegistry.getInstrumentation()
        val app = test.targetContext
        val dir = File.createTempFile("audio-test-", "", app.cacheDir).apply { delete(); mkdir() }
        try {
            fun convert(file: File, output: Output): File {
                val result = prepareTransform(app, ToolSource(Uri.fromFile(file), file.name, "", file.length()),
                    TransformPlan(audio = output), dir, {}, {})
                assertEquals(output.mime, result.mime)
                assertEquals(output.ext, result.ext)
                assertTrue(result.detail.contains("verified duration"))
                val named = File(dir, "${file.nameWithoutExtension}-out.${result.ext}")
                assertTrue(result.file.renameTo(named))
                return named
            }
            for (ext in listOf("mp3", "ogg")) {
                val input = File(dir, "tone.$ext")
                test.context.assets.open("audio/tone.$ext").use { source -> input.outputStream().use { source.copyTo(it) } }
                val original = input.readBytes()
                val aac = convert(input, Output.M4A)
                val flac = convert(aac, Output.FLAC)
                assertEquals("fLaC", flac.inputStream().use { stream -> ByteArray(4).also { assertEquals(4, stream.read(it)) }.decodeToString() })
                assertTrue(convert(flac, Output.M4A).length() > 0)
                assertArrayEquals(original, input.readBytes())
            }
            val bad = File(dir, "broken.mp3").apply { writeText("Invalid audio") }
            assertTrue(runCatching { convert(bad, Output.M4A) }.isFailure)
            val input = File(dir, "tone.mp3")
            val before = dir.list()!!.toSet()
            val failure = runCatching {
                prepareTransform(app, ToolSource(Uri.fromFile(input), input.name, "", input.length()),
                    TransformPlan(), dir, { throw CancellationException() }, {})
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(before, dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }
}

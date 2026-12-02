package com.metavault.cleaner

import android.net.Uri
import android.provider.DocumentsContract.Document
import org.junit.Assert.*
import org.junit.Test

class BrowserFilesTest {
    private fun file(name: String, mime: String, category: String, size: Long, date: Long) =
        DeviceMedia(Uri.parse("content://test/$name"), name, mime, category, size, date)

    private val image = file("z.JPG", "image/jpeg", "Photo", 1024, 30)
    private val pdf = file("alpha.pdf", "application/pdf", "PDF", 2048, 10)
    private val movie = file("b.webm", "video/webm", "Video", 512, 20)
    private val folder = file("folder", Document.MIME_TYPE_DIR, "Other", 0, 0)
    private val items = listOf(movie, image, folder, pdf)

    @Test fun sortAndFilterAcrossTypesKeepFoldersNavigable() {
        fun names(sort: BrowserSort, asc: Boolean) = sortBrowserFiles(items, sort, asc)
        assertEquals(listOf(folder, pdf, movie, image), names(BrowserSort.Name, true))
        assertEquals(listOf(folder, image, movie, pdf), names(BrowserSort.Date, false))
        assertEquals(listOf(folder, pdf, image, movie), names(BrowserSort.Size, false))
        assertEquals(listOf(folder, image, pdf, movie), names(BrowserSort.Type, true))
        assertEquals(listOf(image), filterBrowserFiles(names(BrowserSort.Name, true), ".jPg", "Photo"))
        assertEquals(listOf(folder, pdf), filterBrowserFiles(names(BrowserSort.Name, true), "", "PDF"))
        assertTrue(filterBrowserFiles(items, "missing", "").isEmpty())
    }

    @Test fun actionsRespectEngineFormatAndMetadataSizeLimit() {
        assertTrue(image.cleanableFormat)
        assertTrue(pdf.cleanableFormat)
        assertFalse(movie.cleanableFormat)
        assertTrue(movie.compressibleFormat)
        assertFalse(pdf.copy(size = MetadataEngine.MAX_BYTES + 1).compressibleFormat)
        assertFalse(movie.copy(size = TRANSFORM_LIMIT + 1).compressibleFormat)
        assertFalse(image.copy(size = MetadataEngine.MAX_BYTES + 1).cleanableFormat)
    }
}

package com.metavault.cleaner

/** Identity of a file whose metadata is being inspected. Independent of the screen used to open it. */
internal data class MetadataDocumentRef(val uri: String, val name: String, val mime: String)

/**
 * A single scan result shared by View, Edit, Remove and Advanced Save.
 * Its document key prevents an older file's fields from leaking into the new editor.
 */
internal data class MetadataInspectionState(
    val document: MetadataDocumentRef? = null,
    val fields: List<MetaField>? = null,
    val canEdit: Boolean = false,
    val checkingEdit: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null
) {
    /** Mask stale fields immediately while Compose schedules the new file's scan. */
    fun forFile(file: MetadataDocumentRef?): MetadataInspectionState = when {
        file == null -> MetadataInspectionState()
        document == file -> this
        else -> MetadataInspectionState(document = file, loading = true)
    }

    /** A retry retains the prior fields until replacement data is actually ready. */
    fun begin(file: MetadataDocumentRef): MetadataInspectionState =
        if (document == file) copy(loading = true, checkingEdit = false, canEdit = false, error = null)
        else MetadataInspectionState(document = file, loading = true)

    fun fieldsReady(file: MetadataDocumentRef, result: List<MetaField>): MetadataInspectionState =
        if (document == file) copy(fields = result, loading = false, canEdit = false, checkingEdit = true, error = null) else this

    fun complete(file: MetadataDocumentRef, result: List<MetaField>, editable: Boolean): MetadataInspectionState =
        if (document == file) copy(fields = result, canEdit = editable, checkingEdit = false, loading = false, error = null)
        else this

    fun fail(file: MetadataDocumentRef, message: String): MetadataInspectionState =
        if (document == file) copy(loading = false, checkingEdit = false, error = message)
        else this
}

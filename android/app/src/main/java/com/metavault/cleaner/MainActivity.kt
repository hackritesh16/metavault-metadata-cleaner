package com.metavault.cleaner

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.saveable.rememberSaveable
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.net.Uri as AndroidUri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.sync.withPermit

private enum class Page(val label: String) {
    VIEW("View Metadata"), REMOVE("Remove Metadata"), EDIT("Edit Metadata"), SAVE("Advanced Save"),
    HOME("Home"), BROWSE("Browse"), PHOTOS("Photos"), VIDEOS("Videos"),
    AUDIO("Audio"), PDFS("PDF files"), DOCS("Documents"), CLEANER("Cleaner"),
    HISTORY("History"), SETTINGS("Settings"), ABOUT("About"), APPEARANCE("Appearance")
}

private val LibraryPages = setOf(Page.PHOTOS, Page.VIDEOS, Page.AUDIO, Page.PDFS, Page.DOCS)
private fun pageDepth(page: Page): Int = when (page) {
    Page.VIEW, Page.ABOUT, Page.APPEARANCE, Page.PHOTOS, Page.VIDEOS, Page.AUDIO, Page.PDFS, Page.DOCS -> 1
    Page.EDIT, Page.REMOVE -> 2
    Page.SAVE -> 3
    else -> 0
}
private val SwipeTabPages = listOf(Page.HOME, Page.BROWSE, Page.CLEANER, Page.HISTORY, Page.SETTINGS)

internal data class HistoryEntry(val name: String, val detail: String, val recordedAt: Long = System.currentTimeMillis())
internal data class DeviceMedia(val uri: Uri, val name: String, val mime: String, val category: String, val size: Long?, val modified: Long?, val folder: String? = null)
private data class BackupEntry(val file: File, val name: String, val uriString: String, val time: Long)

/** One place that says what each category supports; used by the Browse cards and the gallery header. */
private fun supportShort(page: Page): Pair<String, Boolean> = when (page) {
    Page.PHOTOS -> "View · edit · clean" to true
    Page.VIDEOS -> "MP4 metadata · others view only" to true
    Page.AUDIO -> "MP3 clean · others view only" to true
    Page.PDFS -> "View · remove document metadata" to true
    else -> "DOCX · XLSX · PPTX clean" to true
}

private fun categoryKey(page: Page) = when (page) {
    Page.PHOTOS -> "Photo"; Page.VIDEOS -> "Video"; Page.AUDIO -> "Audio"; Page.PDFS -> "PDF"; else -> "Document"
}

private fun permissionCategory(page: Page) = when (page) {
    Page.PHOTOS -> MediaAccessPolicy.Category.PHOTOS
    Page.VIDEOS -> MediaAccessPolicy.Category.VIDEOS
    Page.AUDIO -> MediaAccessPolicy.Category.AUDIO
    else -> MediaAccessPolicy.Category.DOCUMENTS
}

private fun mediaAccess(context: Context, page: Page): MediaAccessPolicy.Access {
    val granted = listOf(MediaAccessPolicy.STORAGE, MediaAccessPolicy.IMAGES,
        MediaAccessPolicy.VIDEO, MediaAccessPolicy.AUDIO, MediaAccessPolicy.SELECTED)
        .filter { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
    return MediaAccessPolicy.access(Build.VERSION.SDK_INT, permissionCategory(page), granted, hasAllFilesAccess())
}

// ---------- Device library ----------

private fun hasAllFilesAccess(): Boolean = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

private fun loadDeviceMedia(context: Context): List<DeviceMedia> {
    val resolver = context.contentResolver
    val results = mutableListOf<DeviceMedia>()

    fun read(collection: Uri, category: String, allowed: Boolean, selection: String? = null, args: Array<String>? = null) {
        if (!allowed) return
        val folderColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val projection = arrayOf(folderColumn, MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        runCatching {
            resolver.query(collection, projection, selection, args, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                fun number(col: Int) = if (col >= 0 && !cursor.isNull(col)) cursor.getLong(col) else null
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "Unnamed file"
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "application/octet-stream" else "application/octet-stream"
                    val path = cursor.getString(cursor.getColumnIndexOrThrow(folderColumn))
                    val folder = if (Build.VERSION.SDK_INT >= 29) path else path?.let { File(it).parent }
                    results.add(DeviceMedia(android.content.ContentUris.withAppendedId(collection, id), name, mime, category, number(sizeCol), number(dateCol), folder))
                }
            }
        }
    }

    val visualAccess = setOf(MediaAccessPolicy.Access.FULL, MediaAccessPolicy.Access.SELECTED)
    val imagesOk = mediaAccess(context, Page.PHOTOS) in visualAccess
    val videosOk = mediaAccess(context, Page.VIDEOS) in visualAccess
    val audioOk = mediaAccess(context, Page.AUDIO) == MediaAccessPolicy.Access.FULL
    read(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Photo", imagesOk)
    read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Video", videosOk)
    read(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Audio", audioOk)

    // PDF and Office files are only listed by Android with all-files access (or on Android 9 and below).
    val filesOk = mediaAccess(context, Page.DOCS) == MediaAccessPolicy.Access.FULL
    val files = MediaStore.Files.getContentUri("external")
    val nameCol = MediaStore.MediaColumns.DISPLAY_NAME
    read(files, "PDF", filesOk, "$nameCol LIKE ?", arrayOf("%.pdf"))
    read(files, "Document", filesOk, "$nameCol LIKE ? OR $nameCol LIKE ? OR $nameCol LIKE ?", arrayOf("%.docx", "%.xlsx", "%.pptx"))
    return results
}

/** Android hides GPS tags of gallery photos unless we ask for the original (needs ACCESS_MEDIA_LOCATION). */
internal fun originalUri(context: Context, uri: Uri): Uri {
    if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY &&
        context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    ) {
        return runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
    }
    return uri
}

private val thumbCache = object : LruCache<String, Bitmap>(48 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
}

private val thumbnailSlots = kotlinx.coroutines.sync.Semaphore(4)
private fun loadThumb(context: Context, uri: Uri, size: Int, modified: Long?): Bitmap? {
    val key = "$uri@$size@$modified"
    thumbCache.get(key)?.let { return it }
    val bitmap = runCatching {
        if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(uri, Size(size, size), null)
        else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > size * 2) sample *= 2
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }
    }.getOrNull()
    if (bitmap != null) thumbCache.put(key, bitmap)
    return bitmap
}

/** Decode only a display-sized bitmap; a camera photo must not exhaust the UI heap. */
private fun decodeBackground(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    return resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

// ---------- Saving and backups ----------

internal fun sanitizeName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "metavault-file" }

private fun mimeForExt(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "jpg", "jpeg" -> "image/jpeg"
    else -> "application/octet-stream"
}

private fun isImageExt(ext: String) = ext.lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp")

private fun loadBackups(context: Context): List<BackupEntry> {
    val dir = File(context.filesDir, "backups")
    return (dir.listFiles()?.toList() ?: emptyList()).filter { it.name.endsWith(".bak") }.mapNotNull { f ->
        val uriFile = File(dir, f.name + ".uri")
        if (!uriFile.exists()) return@mapNotNull null
        val stem = f.name.removeSuffix(".bak")
        BackupEntry(f, stem.substringAfter("__"), uriFile.readText().trim(), stem.substringBefore("__").toLongOrNull() ?: f.lastModified())
    }.sortedByDescending { it.time }
}

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == FileToolsService.SHOW) FileToolsSession.get(this).visible = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val batch = androidx.lifecycle.ViewModelProvider(this)[BatchCleanerModel::class.java]
        AppearanceState.load(this)
        if (intent.action == FileToolsService.SHOW) FileToolsSession.get(this).visible = true
        setContent { MetaVaultApp(batch) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MetaVaultApp(batch: BatchCleanerModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    // The 32-bit ARM and x86 builds keep the original lightweight glass UI.
    val glassState = remember { if (supportsArm64LiquidGlass()) dev.chrisbanes.haze.HazeState() else null }
    val snackbar = remember { SnackbarHostState() }
    var page by remember { mutableStateOf(Page.HOME) }
    var primarySlideDirection by remember { mutableIntStateOf(0) }
    var customPhotoUri by remember { mutableStateOf(context.getSharedPreferences("metavault_ui", Context.MODE_PRIVATE).getString("background_photo", null)) }
    val previewThemes = AppearanceState.current.preview
    val homeScrollState = rememberScrollState()
    val otherScrollState = key(page) { rememberScrollState() }
    val mainScrollState = if (page == Page.HOME) homeScrollState else otherScrollState
    var status by remember { mutableStateOf("Your files stay on this device.") }
    var customPhotoBitmap by remember(customPhotoUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(customPhotoUri) {
        customPhotoBitmap = customPhotoUri?.let { raw ->
            withContext(Dispatchers.IO) { runCatching { decodeBackground(context, Uri.parse(raw)) }.getOrNull() }
        }
    }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            customPhotoUri = uri.toString()
            context.getSharedPreferences("metavault_ui", Context.MODE_PRIVATE).edit().putString("background_photo", uri.toString()).apply()
            status = "Custom background photo applied."
        }
    }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("No file selected") }
    var mime by remember { mutableStateOf("image/jpeg") }
    var originPage by remember { mutableStateOf(Page.HOME) }
    var removeFrom by remember { mutableStateOf(Page.HOME) }
    var editFrom by remember { mutableStateOf(Page.HOME) }
    // Quick Clean: pick any file and go straight to the Copy ready screen. Back from it returns to Home.
    var quickFlow by remember { mutableStateOf(false) }
    var preparedFrom by remember { mutableStateOf(Page.REMOVE) }
    var saveTitle by remember { mutableStateOf("Metadata Removed") }
    var pendingPage by rememberSaveable { mutableStateOf(Page.VIEW) }
    var browseForMetadata by rememberSaveable { mutableStateOf(false) }
    var expectedEdits by remember { mutableStateOf(emptyMap<String, String>()) }
    var sourceFormatBytes by remember { mutableStateOf<ByteArray?>(null) }
    var sourceFormat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var metadataJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var activeEditGroup by rememberSaveable { mutableStateOf<CleanerGroup?>(null) }
    var cleanerGroup by rememberSaveable { mutableStateOf(CleanerGroup.Visual) }
    var readyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var videoProgress by remember { mutableStateOf<VideoProgress?>(null) }
    var videoStarted by remember { mutableLongStateOf(0L) }
    var stoppingVideo by remember { mutableStateOf(false) }
    var videoInputHash by remember { mutableStateOf<ByteArray?>(null) }
    // Single-video removal keeps the prepared copy on disk through Advanced Save.
    var readyFile by remember { mutableStateOf<File?>(null) }
    // Do not tie the prepared video's lifetime to Compose disposal:
    // Android's DocumentsUI folder picker can temporarily dispose this composition.
    // Release only after saving, changing files, cancelling or leaving Advanced Save.
    fun releasePreparedVideo() {
        val old = readyFile
        readyFile = null
        old?.delete()
    }
    var outBase by remember { mutableStateOf("metavault-clean") }
    var outExt by remember { mutableStateOf("jpg") }
    var lastAction by remember { mutableStateOf("Clean copy saved") }
    val fileTools = remember { FileToolsSession.get(context) }
    var history by batch.history
    var backups by remember { mutableStateOf(listOf<BackupEntry>()) }
    var deviceMedia by remember { mutableStateOf(emptyList<DeviceMedia>()) }
    var libraryLoading by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var metadataReloadTick by remember { mutableIntStateOf(0) }
    var requestedCategory by remember { mutableStateOf<Page?>(null) }
    var confirmOverwrite by remember { mutableStateOf(false) }
    val retryOverwrite = remember { mutableStateOf<(() -> Unit)?>(null) }
    // All metadata entry points share one inspection, keyed by the selected document.
    // A page change alone must never clear an already-successful inspection.
    var inspectionState by remember { mutableStateOf(MetadataInspectionState()) }
    val selectedDocument = selectedUri?.let { MetadataDocumentRef(it.toString(), fileName, mime) }
    val currentInspection = inspectionState.forFile(selectedDocument)
    val fields = currentInspection.fields
    val inspecting = currentInspection.loading
    // A rescan of the same file keeps its earlier fields, so only a first read blocks the screen.
    // Removing metadata reads the file itself and never needs the scan to be finished.
    val scanBlocking = inspecting && fields == null
    val inspectError = currentInspection.error
    val editAvailable = currentInspection.canEdit
    val editValues = remember { mutableStateMapOf<String, String>() }
    val hasLocationAccess = remember(reloadTick, metadataReloadTick) {
        Build.VERSION.SDK_INT < 29 || context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val allFiles = remember(reloadTick) { hasAllFilesAccess() }
    val accessByPage = remember(reloadTick) { LibraryPages.associateWith { mediaAccess(context, it) } }
    val browserState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val kind = if (selectedUri != null) MetadataEngine.kindOf(fileName, mime) else MetadataEngine.Kind.UNSUPPORTED

    val editPickerGroup = cleanerGroup.takeIf { page == Page.BROWSE && browseForMetadata &&
        pendingPage == Page.EDIT && originPage == Page.CLEANER }
    val selectedBytes by key(selectedUri, metadataReloadTick) {
        produceState<Long?>(null) {
            val uri = selectedUri
            if (uri != null) value = withContext(Dispatchers.IO) { MetadataEngine.reportedSize(context, uri) }
        }
    }
    val overEditLimit = exceedsMetadataLimit(selectedBytes)
    val overCleanLimit = exceedsCleanLimit(kind, selectedBytes)
    val formatEditable = BatchFormat.resolve(fileName, mime) != null && !overEditLimit
    val formatCleanable = BatchFormat.resolve(fileName, mime) != null && !overCleanLimit

    // Keep persisted history synchronized whenever FileToolsSession saves an export.
    LaunchedEffect(fileTools.refresh) {
        if (fileTools.refresh > 0) history = ExportHistoryStore.load(context)
    }

    // Main tabs share swipe/tap navigation; nested metadata and save screens never join the pager.
    fun navigateMainTab(target: Page) {
        if (busy || target !in SwipeTabPages || target == page) return
        val oldIndex = SwipeTabPages.indexOf(page)
        val newIndex = SwipeTabPages.indexOf(target)
        primarySlideDirection = if (oldIndex < 0) 0 else if (newIndex > oldIndex) 1 else -1
        browseForMetadata = false
        activeEditGroup = null
        if (page == Page.SAVE) releasePreparedVideo()
        page = target
    }
    LaunchedEffect(page) {
        if (page !in SwipeTabPages) primarySlideDirection = 0
    }
    // Direction of the page change: tabs follow their order, nested pages go deeper or back.
    val previousPage = remember { arrayOf(page) }
    val transitionDirection = remember(page) {
        val before = previousPage[0]
        previousPage[0] = page
        if (page in SwipeTabPages && before in SwipeTabPages) 0 else depthDirection(pageDepth(before), pageDepth(page))
    }
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val mainPageSwipe = if (page in SwipeTabPages && !busy && !browseForMetadata) {
        Modifier.pointerInput(page, isRtl) {
            var dragged = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragged = 0f },
                onDragCancel = { dragged = 0f },
                onDragEnd = {
                    val index = SwipeTabPages.indexOf(page)
                    val nextIndex = nextSwipeTabIndex(
                        index, dragged, size.width.toFloat(), isRtl, SwipeTabPages.size
                    )
                    if (nextIndex != index) navigateMainTab(SwipeTabPages[nextIndex])
                }
            ) { change, delta ->
                dragged += delta
                change.consume()
            }
        }
    } else Modifier

    fun say(message: String, saved: Boolean = false) {
        status = message
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (saved) snackbar.showSnackbar(SavedNotice(message)) else snackbar.showSnackbar(message)
        }
    }

    fun editBack(): Page {
        activeEditGroup = null
        return editFrom
    }

    BackHandler(enabled = page != Page.HOME || busy) {
        if (busy) say("Please wait for the current file operation to finish.")
        else {
            if (page == Page.SAVE) releasePreparedVideo()
            page = when (page) {
            Page.SAVE -> preparedFrom
            Page.REMOVE -> removeFrom
            Page.EDIT -> editBack()
            Page.VIEW -> originPage
            in LibraryPages -> Page.BROWSE
            Page.ABOUT, Page.APPEARANCE -> Page.SETTINGS
            else -> Page.HOME
            }
        }
    }

    // Reload the library whenever the app returns to the foreground (e.g. after granting access in Settings).
    DisposableEffect(context) {
        val lifecycle = (context as? ComponentActivity)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) reloadTick++
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(batch.refresh, fileTools.refresh) {
        if (batch.refresh + fileTools.refresh > 0) thumbCache.evictAll()
    }
    LaunchedEffect(reloadTick, batch.refresh, fileTools.refresh) {
        libraryLoading = true
        val (list, saved) = withContext(Dispatchers.IO) { loadDeviceMedia(context) to loadBackups(context) }
        deviceMedia = list
        backups = saved
        libraryLoading = false
    }

    // Keep the last inspection when navigating to Advanced Save and back.
    // Batch/history refreshes must not restart a potentially expensive metadata read.
    LaunchedEffect(selectedUri, fileName, mime, hasLocationAccess, metadataReloadTick) {
        val uri = selectedUri
        editValues.clear()
        if (uri == null) {
            inspectionState = MetadataInspectionState()
            return@LaunchedEffect
        }
        val document = MetadataDocumentRef(uri.toString(), fileName, mime)
        inspectionState = inspectionState.begin(document)
        try {
            // Do not let a slow metadata reader or edit-capability probe hold the UI
            // in an infinite loading state. A new selection cancels this inspection.
            val result = blockingWithTimeout(20_000L) {
                val source = originalUri(context, uri)
                MetadataEngine.inspect(context, source, fileName, mime)
            }
            val supported = MetadataEngine.EDITABLE_IMAGE_TAGS.keys +
                MetadataEngine.editableFields(MetadataEngine.kindOf(fileName, mime))
            result.forEach { f -> if (f.key in supported) editValues[f.key] = f.value }
            inspectionState = inspectionState.fieldsReady(document, result)
            // Capability detection must not block metadata display.
            val editable = try {
                blockingWithTimeout(5_000L) {
                    MetadataEngine.canEdit(context, originalUri(context, uri), fileName, mime)
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) { false }
            inspectionState = inspectionState.complete(document, result, editable)
        } catch (cancelled: kotlinx.coroutines.TimeoutCancellationException) {
            inspectionState = inspectionState.fail(document, "Metadata reading timed out. Try another file or retry the scan.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            inspectionState = inspectionState.fail(document, "Could not read metadata: ${error.message ?: "Unknown error"}")
        }
    }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        reloadTick++
        if (grants.values.none { it }) say("Access was not granted. You can still use the file picker, or change access in Android Settings.")
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) metadataReloadTick++
        else say("Location metadata access was not granted. Android may hide GPS fields.")
    }
    val openAppPermissions: () -> Unit = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")))
        }.onFailure { say("Could not open Android settings. Use the system file picker instead.") }
    }

    val openAllFilesAccess: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 30) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply { data = AndroidUri.parse("package:${context.packageName}") }
            runCatching { context.startActivity(intent) }.onFailure { say("Could not open Android settings.") }
        } else say("Use the file picker to choose files on this Android version.")
    }

    fun inspectDocument(uri: Uri, group: CleanerGroup? = null): Boolean {
            // Keep SAF access for later backup restore where the provider allows it.
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onFailure {
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            var resolvedName = "Selected file"
            runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) resolvedName = c.getString(0) ?: resolvedName
                }
            }
            if (resolvedName == "Selected file") {
                resolvedName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected file"
            }
            val providerMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val resolvedMime = providerMime?.takeUnless { it.isBlank() || it == "application/octet-stream" }
                ?: android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(resolvedName.substringAfterLast('.', "").lowercase(Locale.ROOT))
                ?: providerMime
                ?: "application/octet-stream"
            if (group != null && !group.acceptsEdit(resolvedName, resolvedMime)) {
                say("Choose an editable file in ${group.label}.")
                return false
            }
            // Re-picking the same URI must still re-read it if its contents changed.
            if (selectedUri == uri) metadataReloadTick++
            selectedUri = uri
            fileName = resolvedName
            mime = resolvedMime
            readyBytes = null
            releasePreparedVideo()
            status = "File selected."
            if (page !in listOf(Page.VIEW, Page.EDIT, Page.REMOVE, Page.SAVE)) originPage = page
            page = if (browseForMetadata) pendingPage else Page.VIEW
            browseForMetadata = false
            return true
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requestedGroup = if (page == Page.EDIT && pendingPage == Page.EDIT) activeEditGroup else editPickerGroup
        if (uri != null && inspectDocument(uri, requestedGroup)) {
            activeEditGroup = requestedGroup
            page = pendingPage
            browseForMetadata = false
        }
    }
    fun homePick(destination: Page) {
        if (busy) return
        browseForMetadata = true
        pendingPage = destination
        originPage = Page.HOME
        page = Page.BROWSE
    }
    fun enter(destination: Page, pick: Boolean = false, types: Array<String> = arrayOf("*/*")) {
        if (busy) return
        quickFlow = false
        if (destination == Page.REMOVE) removeFrom = page
        if (destination == Page.EDIT) {
            if (page != Page.CLEANER) activeEditGroup = null
            editFrom = page
            // Build #294: entering Edit from Inspector re-reads that selected file.
            if (page == Page.VIEW) metadataReloadTick++
        }
        if (page !in listOf(Page.VIEW, Page.EDIT, Page.REMOVE, Page.SAVE)) originPage = page
        pendingPage = destination
        readyBytes = null
            releasePreparedVideo()
        sourceFormatBytes = null
        expectedEdits = emptyMap()
        status = ""
        if (selectedUri == null || pick) picker.launch(types) else page = destination
    }
    val writeConsentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) retryOverwrite.value?.invoke()
        else { say("Permission to overwrite was not granted. Your original is unchanged."); busy = false }
    }

    fun openMedia(item: DeviceMedia, action: BrowserAction? = null) {
        if (busy) return
        if (action == BrowserAction.Compress) {
            if (fileTools.busy || (fileTools.sources.isNotEmpty() && fileTools.sources.singleOrNull()?.uri != item.uri)) {
                say("Finish or close the current compression session first.")
                fileTools.open(null)
            } else fileTools.open(item.uri)
            return
        }
        activeEditGroup = editPickerGroup
        val destination = when (action) {
            BrowserAction.Edit -> Page.EDIT
            BrowserAction.Remove -> Page.REMOVE
            BrowserAction.View -> Page.VIEW
            else -> if (browseForMetadata) pendingPage else Page.VIEW
        }
        originPage = page
        if (destination == Page.REMOVE) removeFrom = page
        if (destination == Page.EDIT) editFrom = page
        quickFlow = false
        if (selectedUri == item.uri && fileName == item.name && mime == item.mime) metadataReloadTick++
        selectedUri = item.uri
        fileName = item.name
        mime = item.mime
        readyBytes = null
            releasePreparedVideo()
        sourceFormatBytes = null
        expectedEdits = emptyMap()
        status = "File selected."
        page = destination
        browseForMetadata = false
    }

    fun overwriteOriginal(uri: Uri, bytes: ByteArray?, label: String, detail: String, backup: File, retried: Boolean = false, verify: (Uri) -> Unit = {}, video: File? = null, expectedOriginal: ByteArray? = null) {
        scope.launch {
            busy = true
            val outcome: Pair<String, IntentSender?> = withContext(Dispatchers.IO) {
                try {
                    if (video != null) replaceVideo(context, uri, video, backup, expectedOriginal)
                    else writeWithRecovery(context, uri, requireNotNull(bytes), backup, verify)
                    "ok" to null
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 29 && e is android.app.RecoverableSecurityException) "consent" to e.userAction.actionIntent.intentSender
                    else "consent" to null
                } catch (e: FileNotFoundException) {
                    val m = e.message ?: ""
                    if (m.contains("denied", true) || m.contains("EACCES")) "consent" to null else ("error:" + m) to null
                } catch (e: Exception) {
                    ("error:" + (e.message ?: "unknown")) to null
                }
            }
            val (code, sender) = outcome
            when {
                code == "ok" -> {
                    say("Done. The original was replaced. A backup is kept; restore it from History.", saved = true)
                    history = ExportHistoryStore.append(context, HistoryEntry(label, detail))
                    readyBytes = null
            releasePreparedVideo()
                    sourceFormatBytes = null
                    if (page == Page.SAVE) page = preparedFrom
                    thumbCache.evictAll()
                    metadataReloadTick++
                    reloadTick++
                    busy = false
                }
                code == "consent" && !retried -> {
                    retryOverwrite.value = { overwriteOriginal(uri, bytes, label, detail, backup, true, verify, video, expectedOriginal) }
                    val request = sender ?: runCatching {
                        if (Build.VERSION.SDK_INT >= 30) MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender else null
                    }.getOrNull()
                    if (request != null) writeConsentLauncher.launch(IntentSenderRequest.Builder(request).build())
                    else { say("Android does not allow overwriting this file. Use Save as new instead. Your original is unchanged."); busy = false }
                }
                code == "consent" -> { say("Permission to overwrite was not granted. Your original is unchanged."); busy = false }
                else -> { say("Overwrite failed: " + code.removePrefix("error:") + ". A backup of the original is kept in History."); busy = false }
            }
        }
    }

    fun verifyEdits(uri: Uri) {
        if (expectedEdits.isNotEmpty()) verifyMetadataEdits(context, uri, outExt, expectedEdits)
    }

    fun startOverwrite() {
        val video = readyFile
        val uri = selectedUri ?: return
        val bytes = readyBytes
        if (bytes == null && video == null) return
        scope.launch {
            busy = true; status = "Backing up the original first…"
            try {
                val backup = withContext(Dispatchers.IO) { backupOriginal(context, uri, fileName, if (video != null) Mp4Metadata.LARGE_FILE_LIMIT else MetadataEngine.MAX_BYTES) }
                backups = withContext(Dispatchers.IO) { loadBackups(context) }
                overwriteOriginal(uri, bytes, fileName, "$lastAction (original overwritten)", backup, verify = ::verifyEdits, video = video, expectedOriginal = if (video != null) videoInputHash else null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                busy = false
                throw e
            } catch (e: Exception) {
                say("Could not back up the original: ${e.message}")
                busy = false
            }
        }
    }

    fun saveSingleCopy(tree: Uri?, pictures: Boolean = false) {
        val bytes = readyBytes
        val file = readyFile
        if (bytes == null && file == null) return
        val source = selectedUri ?: return
        val stem = outBase
        val ext = outExt
        val outputMime = if (file != null) "video/mp4" else if (isImageExt(ext)) mimeForExt(ext) else mime
        if (busy || !validStem(stem)) return
        busy = true
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) {
                    val selected = SelectedSources(context, listOf(source))
                    if (file != null) {
                        val destination = if (pictures) videoAlbum(context, requireNotNull(tree)) else tree
                        saveCopyFromFile(context, destination, file, stem, ext, outputMime, selected, batch::decide)
                    } else {
                        saveCopy(context, tree, requireNotNull(bytes), stem, ext, outputMime,
                            selected, batch::decide, ::verifyEdits)
                    }
                }
                if (name == null) say("Skipped. Your processed file is still ready.")
                else {
                    say("Saved and verified $name.", saved = true)
                    history = ExportHistoryStore.append(context, HistoryEntry(name, lastAction))
                    readyBytes = null
            releasePreparedVideo()
                    sourceFormatBytes = null
                    page = preparedFrom
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Save failed: ${e.localizedMessage}. You can choose another folder or name.")
            } finally {
                busy = false
                reloadTick++
            }
        }
    }
    val singleFolder = rememberLauncherForActivityResult(LocalFolder) { uri -> if (uri != null) saveSingleCopy(uri) }

    val picturesFolder = rememberLauncherForActivityResult(LocalFolder) { uri ->
        if (uri != null && isVideoAlbumGrant(uri)) {
            retainWriteGrant(context, uri)
            saveSingleCopy(uri, pictures = true)
        } else if (uri != null) say("Select Pictures or Pictures/MetaVault to save there.")
    }
    fun saveVideoToPictures() {
        val granted = context.contentResolver.persistedUriPermissions.firstOrNull {
            it.isReadPermission && it.isWritePermission && isVideoAlbumGrant(it.uri)
        }
        if (granted != null) saveSingleCopy(granted.uri, pictures = true)
        else {
            say("Allow access to Pictures to save in Pictures/MetaVault.")
            picturesFolder.launch(android.provider.DocumentsContract.buildDocumentUri(STORAGE_AUTHORITY, PICTURES_ID))
        }
    }

    fun restoreBackup(entry: BackupEntry) {
        if (busy) return
        busy = true
        scope.launch {
            if (entry.file.length() > MetadataEngine.MAX_BYTES) {
                overwriteOriginal(Uri.parse(entry.uriString), null, entry.name, "Original restored from backup", entry.file, video = entry.file)
                return@launch
            }
            val bytes = withContext(Dispatchers.IO) { runCatching { entry.file.readBytes() }.getOrNull() }
            if (bytes == null) { busy = false; say("The backup file could not be read."); return@launch }
            overwriteOriginal(Uri.parse(entry.uriString), bytes, entry.name, "Original restored from backup", entry.file)
        }
    }

    fun deleteBackup(entry: BackupEntry) {
        scope.launch {
            withContext(Dispatchers.IO) {
                entry.file.delete()
                File(entry.file.parentFile, entry.file.name + ".uri").delete()
            }
            backups = backups.filter { it.file != entry.file }
        }
    }

    fun prepareMetadata(edit: Boolean) {
        val uri = selectedUri ?: return
        if (busy) return
        val changes = if (edit) changedMetadata(fields.orEmpty(), editValues) else emptyMap()
        if (edit && (!editAvailable || changes.isEmpty())) return
        busy = true
        releasePreparedVideo()
        status = if (edit) "Applying changes…" else "Preparing cleaned copy…"
        val video = !edit && MetadataEngine.kindOf(fileName, mime) == MetadataEngine.Kind.MP4
        if (video) {
            videoStarted = android.os.SystemClock.elapsedRealtime()
            videoProgress = VideoProgress("Opening video", 0, -1, null)
            stoppingVideo = false
        }
        metadataJob = scope.launch {
            var producedFile: File? = null
            try {
                var videoResult: Mp4Metadata.CleanedFile? = null
                val result = withContext(Dispatchers.IO) {
                    val input = originalUri(context, uri)
                    if (video) {
                        val copy = Mp4Metadata.cleanFile(context, input) { videoProgress = it }
                        producedFile = copy.file
                        videoResult = copy
                        null
                    } else {
                        when {
                            !edit -> MetadataEngine.clean(context, input, fileName, mime)
                                ?: error("MetaVault cannot clean this file type yet.")
                            kind == MetadataEngine.Kind.IMAGE -> MetadataEngine.editImage(context, input,
                                changes.mapKeys { MetadataEngine.EDITABLE_IMAGE_TAGS.getValue(it.key) })
                            else -> MetadataEngine.edit(context, input, fileName, mime, changes)
                        }
                    }
                }
                expectedEdits = changes
                sourceFormat = if (video) "mp4" else metadataExtension(fileName, mime)
                videoInputHash = videoResult?.inputHash
                sourceFormatBytes = result?.bytes
                readyBytes = result?.bytes
                readyFile = producedFile
                outBase = fileName.substringBeforeLast('.', fileName) + if (edit) "-edited" else "-clean"
                outExt = sourceFormat
                lastAction = if (edit) "Edited copy saved" else "Clean copy saved"
                saveTitle = if (edit) "Metadata Edited" else "Metadata Removed"
                status = videoResult?.note ?: result?.note.orEmpty()
                preparedFrom = if (quickFlow) Page.HOME else page
                page = Page.SAVE
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (readyFile != producedFile) producedFile?.delete()
                status = "Metadata preparation cancelled."
                if (quickFlow) { quickFlow = false; page = Page.HOME }
                throw e
            } catch (e: Exception) {
                if (readyFile != producedFile) producedFile?.delete()
                status = e.localizedMessage ?: "Metadata processing failed."
                if (quickFlow) { quickFlow = false; page = Page.HOME; say(status) }
            } finally { videoProgress = null; metadataJob = null; busy = false }
        }
    }
    val quickPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            expectedEdits = emptyMap()
            quickFlow = true
            inspectDocument(uri)
            prepareMetadata(false)
        }
    }
    fun selectSaveFormat(ext: String) {
        val prepared = sourceFormatBytes ?: return
        if (busy || ext == outExt) return
        busy = true
        scope.launch {
            try {
                readyBytes = if (ext == sourceFormat) prepared else withContext(Dispatchers.IO) {
                    convertMetadataCopy(context, prepared, ext, expectedEdits)
                }
                outExt = ext
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { say(e.localizedMessage ?: "Conversion failed.") }
            finally { busy = false }
        }
    }

    AuroraTheme(photoBackground = customPhotoBitmap != null) {
        CompositionLocalProvider(LocalFrostedGlass provides glassState) {
        videoProgress?.let { update ->
            VideoProcessing(fileName, videoStarted, update, stoppingVideo) {
                stoppingVideo = true
                metadataJob?.cancel()
            }
        }
        BatchCleanerDialog(batch)
        requestedCategory?.let { requested ->
            AlertDialog(
                onDismissRequest = { requestedCategory = null },
                title = { Text("Access to ${requested.label.lowercase(Locale.ROOT)}") },
                text = { Text("MetaVault uses this access to list ${requested.label.lowercase(Locale.ROOT)} on your device. Files stay local. You can choose selected items where Android supports it, or use the file picker without library access.") },
                confirmButton = {
                    AuroraTextButton(onClick = {
                        requestedCategory = null
                        mediaPermissionLauncher.launch(MediaAccessPolicy.permissions(
                            Build.VERSION.SDK_INT, permissionCategory(requested)).toTypedArray())
                    }) { Text("Continue") }
                },
                dismissButton = {
                    AuroraTextButton(onClick = { requestedCategory = null; picker.launch(arrayOf("*/*")) }) { Text("Use file picker") }
                }
            )
        }
        if (confirmOverwrite) {
            AlertDialog(
                onDismissRequest = { confirmOverwrite = false },
                containerColor = Surface2,
                title = { Text("Overwrite original?") },
                text = { Text("$fileName will be replaced by the processed version. MetaVault first stores a backup inside the app, and you can restore it from History.") },
                confirmButton = { AuroraTextButton(onClick = { confirmOverwrite = false; startOverwrite() }) { Text("Overwrite", color = Warn) } },
                dismissButton = { AuroraTextButton(onClick = { confirmOverwrite = false }) { Text("Cancel") } }
            )
        }
        Box(Modifier.fillMaxSize().background(Bg)) {
            // Sample the background once; the interactive glass controls stay above it.
            Box(Modifier.fillMaxSize().frostedGlassSource()) {
                AuroraBackground(scrollOffset = { mainScrollState.value.toFloat() },
                    photo = customPhotoBitmap, showTheme = previewThemes || customPhotoBitmap != null)
            }
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                snackbarHost = {
                    SnackbarHost(snackbar) { data ->
                        if (data.visuals is SavedNotice) Snackbar(containerColor = Surface2, contentColor = TextMain) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AuroraLayout.compact)) {
                                AuroraSuccessMark()
                                Text(data.visuals.message)
                            }
                        } else Snackbar(data)
                    }
                },
                bottomBar = {
                    StableGlassBottomBar(page = page, enabled = !busy, onPageSelected = { navigateMainTab(it) })
                }
            ) { padding ->
                AuroraContentFrame(padding) {
                    Header(home = page == Page.HOME)
                    AuroraPageMotion(
                        page, Modifier.weight(1f).fillMaxWidth().then(mainPageSwipe),
                        slideDirection = (if (page in SwipeTabPages && primarySlideDirection != 0) primarySlideDirection
                            else transitionDirection) * (if (isRtl) -1 else 1),
                        soft = page !in SwipeTabPages
                    ) {
                        if (page == Page.BROWSE) {
                            browserState.SaveableStateProvider("browse") {
                                val requests = listOf(Page.PHOTOS, Page.VIDEOS, Page.AUDIO).filter {
                                    accessByPage[it] in setOf(MediaAccessPolicy.Access.NONE, MediaAccessPolicy.Access.SELECTED)
                                }
                                AdvancedBrowser(deviceMedia, libraryLoading, reloadTick,
                                    pickingFor = if (browseForMetadata) pendingPage.label else null,
                                    editGroup = editPickerGroup,
                                    accessNeeded = requests.map { it.label },
                                    onAccess = { label ->
                                        if (!browseForMetadata) pendingPage = Page.VIEW
                                        requestedCategory = requests.firstOrNull { it.label == label }
                                    },
                                    onRefresh = { reloadTick++ },
                                    onPick = {
                                        if (!browseForMetadata) pendingPage = Page.VIEW
                                        if (pendingPage == Page.REMOVE) removeFrom = Page.BROWSE
                                        if (pendingPage == Page.EDIT) editFrom = Page.BROWSE
                                        quickFlow = false
                                        picker.launch(editPickerGroup?.typesFor(BrowserAction.Edit) ?: arrayOf("*/*"))
                                    }, onFile = ::openMedia)
                            }
                        } else if (page in LibraryPages) {
                            // Gallery pages use lazy lists, so they must not sit inside a scrolling column.
                            LibraryPage(
                                page = page, items = deviceMedia, loading = libraryLoading,
                                hasAllFiles = allFiles, access = accessByPage.getValue(page),
                                onRequestAccess = { requestedCategory = page }, onAppPermissions = openAppPermissions,
                                onOpen = { openMedia(it) },
                                onSystemPick = {
                                    if (browseForMetadata) pendingPage = Page.VIEW
                                    enter(Page.VIEW, true,
                                        when (page) {
                                            Page.PHOTOS -> arrayOf("image/jpeg", "image/png", "image/webp")
                                            Page.VIDEOS -> arrayOf("video/*")
                                            Page.AUDIO -> arrayOf("audio/*")
                                            Page.PDFS -> arrayOf("application/pdf")
                                            else -> arrayOf("*/*")
                                        }
                                    )
                                },
                                onRefresh = { reloadTick++ }, onAllFiles = openAllFilesAccess
                            )
                        } else {
                            Column(Modifier.fillMaxSize().verticalScroll(mainScrollState).padding(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                when (page) {
                                    Page.HOME -> HomePage(
                                        currentName = selectedUri?.let { fileName },
                                        onBatch = { if (!busy) batch.visible = true },
                                        onResize = { fileTools.open(null) },
                                        media = deviceMedia, loading = libraryLoading,
                                        recent = history.sortedByDescending { it.recordedAt },
                                        reloadTick = reloadTick, onCategory = { page = it }, onHistory = { navigateMainTab(Page.HISTORY) },
                                        onInspect = { homePick(Page.VIEW) }, onEdit = { homePick(Page.EDIT) },
                                        onRemove = { homePick(Page.REMOVE) }, onBrowse = { navigateMainTab(Page.BROWSE) },
                                        onQuickClean = { if (!busy) quickPicker.launch(arrayOf("*/*")) },
                                        onResumeFile = { enter(Page.VIEW) }
                                    )
                                    Page.CLEANER -> CleanerDashboard(
                                        bytes = selectedBytes,
                                        canClean = formatCleanable && inspectError == null,
                                        canEdit = formatEditable && editAvailable,
                                        checking = inspecting || currentInspection.checkingEdit,
                                        issue = inspectError,
                                        onChoose = { enter(Page.CLEANER, true, cleanerGroup.types) },
                                        name = selectedUri?.let { fileName }, mime = mime,
                                        group = cleanerGroup, onGroup = { cleanerGroup = it },
                                        onAction = { group, action ->
                                            if (!busy) {
                                                activeEditGroup = group.takeIf { action == BrowserAction.Edit }
                                                val currentValid = selectedUri != null && group.includes(fileName, mime) &&
                                                    when (action) {
                                                        BrowserAction.View -> true
                                                        BrowserAction.Edit -> formatEditable && editAvailable
                                                        BrowserAction.Remove -> formatCleanable && inspectError == null
                                                        else -> false
                                                    }
                                                if (currentValid) {
                                                    val target = when (action) {
                                                        BrowserAction.Edit -> Page.EDIT
                                                        BrowserAction.Remove -> Page.REMOVE
                                                        else -> Page.VIEW
                                                    }
                                                    enter(target)
                                                } else {
                                                    browseForMetadata = true
                                                    pendingPage = when (action) {
                                                        BrowserAction.Edit -> Page.EDIT
                                                        BrowserAction.Remove -> Page.REMOVE
                                                        else -> Page.VIEW
                                                    }
                                                    originPage = Page.BROWSE
                                                    if (pendingPage == Page.EDIT) editFrom = Page.BROWSE
                                                    if (pendingPage == Page.REMOVE) removeFrom = Page.BROWSE
                                                    quickFlow = false
                                                    page = Page.BROWSE
                                                }
                                            }
                                        },
                                        onConvert = { fileTools.open(selectedUri?.takeIf { family(fileName, mime) != FileFamily.OTHER }, converter = true) },
                                        onBatch = { batch.visible = true }, queueTotal = batch.selected.size,
                                        results = batch.results, running = batch.running, finished = batch.finished
                                    )
                                    Page.VIEW, Page.EDIT, Page.REMOVE, Page.SAVE -> if (selectedUri != null) key(page, selectedUri) {
                                        val uri = selectedUri!!
                                        AuroraTextButton(enabled = !busy, onClick = {
                                            if (page == Page.SAVE) releasePreparedVideo()
                                            page = when (page) {
                                                Page.SAVE -> preparedFrom
                                                Page.REMOVE -> removeFrom
                                                Page.EDIT -> editBack()
                                                else -> originPage
                                            }
                                        }) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Back")
                                        }
                                        MetadataInspectorTitle(
                                            when (page) {
                                                Page.VIEW -> "Metadata Inspector"
                                                Page.SAVE -> saveTitle
                                                else -> page.label
                                            },
                                            when (page) {
                                                Page.VIEW -> Icons.Default.Search
                                                Page.REMOVE -> Icons.Default.CleaningServices
                                                Page.EDIT -> Icons.Default.Edit
                                                else -> if (saveTitle == "Metadata Edited") Icons.Default.Edit else Icons.Default.CleaningServices
                                            },
                                            done = page == Page.SAVE)
                                        if (page != Page.VIEW) MetadataFileInfo(uri, fileName, mime)
                                        if (metadataJob != null && videoProgress == null) {
                                            AuroraLoadingLabel("Preparing a copy…")
                                            AuroraTextButton(onClick = { metadataJob?.cancel() }) { Text("Cancel preparation") }
                                        }
                                        if (page != Page.SAVE) AuroraTextButton(enabled = !busy, onClick = {
                                            pendingPage = page
                                            val types = if (page == Page.EDIT) activeEditGroup?.typesFor(BrowserAction.Edit) else null
                                            picker.launch(types ?: arrayOf("*/*"))
                                        }) { Text("Change file") }
                                        // selectedBytes is read off the main thread; unknown size counts as within limit.
                                        val mp4WithinLimit = kind != MetadataEngine.Kind.MP4 ||
                                            (selectedBytes ?: 0L) <= Mp4Metadata.LARGE_FILE_LIMIT
                                        val supported = kind !in setOf(MetadataEngine.Kind.OTHER_MEDIA, MetadataEngine.Kind.UNSUPPORTED) && mp4WithinLimit
                                        if (scanBlocking && page != Page.SAVE) AuroraLoadingLabel("Reading metadata…")
                                        else if (inspecting && page == Page.VIEW) AuroraLoadingLabel("Refreshing metadata…")
                                        inspectError?.let { Text(it, color = Warn) }
                                        if (inspectError != null && page != Page.EDIT && page != Page.SAVE)
                                            AuroraTextButton(enabled = !busy, onClick = { metadataReloadTick++ }) { Text("Retry metadata scan") }
                                        when (page) {
                                            Page.VIEW -> {
                                                MetadataInspectorHeader(uri, fileName, mime, kind, fields.orEmpty())
                                                if (fields != null && inspectError == null) MetadataGroups(fields.orEmpty(), kind)
                                                if (kind == MetadataEngine.Kind.IMAGE && !hasLocationAccess)
                                                    AuroraTextButton(onClick = { locationPermissionLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) { Text("Allow location metadata") }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Button(onClick = { enter(Page.EDIT) },
                                                        enabled = editAvailable && !busy && !inspecting && inspectError == null,
                                                        modifier = Modifier.weight(1f).heightIn(min = AuroraLayout.actionHeight)
                                                            .clip(AuroraLayout.buttonShape)
                                                            .background(Brush.horizontalGradient(listOf(
                                                                androidx.compose.ui.graphics.lerp(Accent, Color.Black, 0.22f),
                                                                androidx.compose.ui.graphics.lerp(AccentSoft, Color.Black, 0.38f)))),
                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = Color.Transparent,
                                                            disabledContainerColor = Surface2,
                                                            contentColor = TextMain,
                                                            disabledContentColor = Muted)) {
                                                        Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text("Edit Metadata", maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelLarge)
                                                    }
                                                    Button(onClick = { enter(Page.REMOVE) },
                                                        enabled = supported && !busy && !scanBlocking && inspectError == null,
                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                        modifier = Modifier.weight(1f).heightIn(min = AuroraLayout.actionHeight)) {
                                                        Icon(Icons.Default.CleaningServices, null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text("Remove Metadata", maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelLarge)
                                                    }
                                                }
                                            }
                                            Page.REMOVE -> {
                                                if (kind == MetadataEngine.Kind.MP4 && !mp4WithinLimit)
                                                    Text("MP4 removal supports files up to 512 MB. This video cannot be safely processed.", color = Warn)
                                                else if (kind == MetadataEngine.Kind.MP4 && (selectedBytes ?: 0L) > MetadataEngine.MAX_BYTES)
                                                    Text("Large MP4: removal copies the streams without re-encoding. " +
                                                        "Review the verified copy in Advanced Save.", color = Muted)
                                                if (fields != null && inspectError == null) MetadataRemovalSummary(kind, fields.orEmpty())
                                                if (status.isNotBlank()) Text(status, color = Muted)
                                                AuroraGlassButton("Remove Metadata", Icons.Default.CleaningServices, { prepareMetadata(false) },
                                                    enabled = supported && !busy && !scanBlocking && inspectError == null)
                                            }
                                            Page.EDIT -> {
                                                // Never show a blank editor when inspection has not produced fields.
                                                // The shared inspector worker will populate fields when ready.
                                                if (currentInspection.checkingEdit) AuroraLoadingLabel("Checking editable fields…")
                                                else if (!inspecting && fields == null) {
                                                    AuroraGlassCard {
                                                        Text("Metadata could not be loaded for editing.", color = Warn)
                                                        AuroraTextButton(enabled = !busy, onClick = { metadataReloadTick++ }) {
                                                            Text("Retry metadata scan")
                                                        }
                                                    }
                                                } else if (!inspecting && inspectError == null) {
                                                    MetadataEditor(kind, editAvailable, fields, editValues, busy)
                                                }
                                                if (status.isNotBlank()) Text(status, color = Muted)
                                                AuroraGlassButton("Save Changes", Icons.Default.Save, { prepareMetadata(true) },
                                                    enabled = editAvailable && !busy && !inspecting && inspectError == null &&
                                                        fields != null && changedMetadata(fields.orEmpty(), editValues).isNotEmpty())
                                            }
                                            Page.SAVE -> {
                                                Text(status, color = Muted)
                                                val afterSize = readyFile?.length() ?: readyBytes?.size?.toLong()
                                                if (selectedBytes != null && afterSize != null) {
                                                    Text("Size: ${sizeText(selectedBytes ?: 0L)} → ${sizeText(afterSize)}", color = Clean,
                                                        style = MaterialTheme.typography.bodyMedium)
                                                }
                                                if (isImageExt(sourceFormat)) {
                                                    Text("Output format · conversion re-encodes pixels and drops other metadata. Edited fields are reapplied.", color = Muted)
                                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        listOf(sourceFormat, "jpg", "png", "webp").distinctBy { it.replace("jpeg", "jpg") }.forEach { ext ->
                                                            FilterChip(selected = ext == outExt, enabled = !busy, onClick = { selectSaveFormat(ext) }, label = { Text(ext.uppercase()) })
                                                        }
                                                    }
                                                }
                                            val origExt = sourceFormat.replace("jpeg", "jpg")
                                            ResultCard(
                                                outBase = outBase, onOutBase = { outBase = it }, outExt = outExt,
                                                canOverwrite = selectedUri != null &&
                                                    outExt.lowercase(Locale.ROOT).replace("jpeg", "jpg") == origExt,
                                                busy = busy, onSaveNew = { singleFolder.launch(null) },
                                                onGallery = when {
                                                    readyFile != null -> ::saveVideoToPictures
                                                    isImageExt(outExt) && Build.VERSION.SDK_INT >= 29 -> ({ saveSingleCopy(null) })
                                                    else -> null
                                                },
                                                onOverwrite = { confirmOverwrite = true }
                                            )

                                            }
                                            else -> Unit
                                        }
                                    }
                                    Page.HISTORY -> HistoryPage(
                                        history = history,
                                        backups = backups,
                                        busy = busy,
                                        onRestore = { restoreBackup(it) },
                                        onDeleteBackup = { deleteBackup(it) },
                                        onClearHistory = {
                                            ExportHistoryStore.clear(context)
                                            fileTools.history.clear()
                                            history = emptyList()
                                            say("Export history cleared.")
                                        }
                                    )
                                    Page.SETTINGS -> SettingsPage(
                                        allFiles = allFiles, themeName = AppearanceState.current.let { if (it.theme == CUSTOM_THEME) "Custom colour" else it.theme },
                                        onAppearance = { page = Page.APPEARANCE },
                                        onAbout = { page = Page.ABOUT }, onPermissions = openAllFilesAccess
                                    )
                                    Page.APPEARANCE -> AppearancePage(
                                        photo = customPhotoBitmap, hasCustomPhoto = customPhotoUri != null,
                                        onCustomPhoto = { backgroundPicker.launch(arrayOf("image/*")) },
                                        onClearPhoto = { customPhotoUri = null; context.getSharedPreferences("metavault_ui", Context.MODE_PRIVATE).edit().remove("background_photo").apply() },
                                        onMessage = { say(it) }
                                    )
                                    Page.ABOUT -> AboutPage()
                                    else -> {}
                                }
                                Text(
                                    "MetaVault is in beta. Your files stay on this device.",
                                    color = Muted, style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        // Drawn last so it covers the main screen; it uses the activity window insets (see FileToolsDialog).
        FileToolsDialog(fileTools)
        }
    }
}

@Composable
private fun BrandMark(markSize: Dp, backing: Color = Accent) {
    Canvas(Modifier.size(markSize)) {
        val s = size.minDimension
        val w = s * 0.07f
        val c = s / 2f
        drawRoundRect(backing, cornerRadius = CornerRadius(s * 0.29f, s * 0.29f))
        drawCircle(Color.White, radius = s * 0.25f, style = Stroke(width = w))
        drawCircle(Color.White, radius = s * 0.07f)
        drawLine(Color.White, Offset(c, s * 0.14f), Offset(c, s * 0.25f), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(Color.White, Offset(c, s * 0.75f), Offset(c, s * 0.86f), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(Color.White, Offset(s * 0.14f, c), Offset(s * 0.25f, c), strokeWidth = w, cap = StrokeCap.Round)
        drawLine(Color.White, Offset(s * 0.75f, c), Offset(s * 0.86f, c), strokeWidth = w, cap = StrokeCap.Round)
    }
}

@Composable
private fun Header(home: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(32.dp, if (home) Clean else Accent)
            Spacer(Modifier.width(10.dp))
            Text("MetaVault", color = TextMain, fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 21.sp, letterSpacing = (-0.4).sp)
        }
        AuroraStatusChip("On device", Clean)
    }
}

@Composable
private fun HomePage(
    currentName: String?, media: List<DeviceMedia>, loading: Boolean, recent: List<HistoryEntry>,
    reloadTick: Int, onCategory: (Page) -> Unit, onHistory: () -> Unit, onBatch: () -> Unit,
    onResize: () -> Unit, onInspect: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit,
    onBrowse: () -> Unit, onQuickClean: () -> Unit, onResumeFile: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeading("Inspect your files", "View detailed information about your files, including EXIF, GPS, and more.")
        AuroraGlassCard(onClick = onBrowse) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Search, null, tint = AccentSoft)
                Text("Search files…", color = Muted, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Text("Tap on a feature to explore more options", color = Muted, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                Triple("View", Icons.Default.Visibility, onInspect), Triple("Edit", Icons.Default.Edit, onEdit),
                Triple("Remove", Icons.Default.Delete, onRemove), Triple("Compress", Icons.Default.AspectRatio, onResize)
            ).forEach { (label, icon, action) ->
                AuroraGlassCard(Modifier.weight(1f), onClick = action) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(icon, null, tint = AccentSoft)
                        Text(label, color = TextMain, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AuroraOutlinedButton(onClick = onQuickClean, modifier = Modifier.weight(1f)) { Text("Quick Clean") }
            AuroraOutlinedButton(onClick = onBatch, modifier = Modifier.weight(1f)) { Text("Batch Clean") }
        }
        currentName?.let {
            AuroraGlassCard(onClick = onResumeFile) {
                Text("Continue with current file", color = Muted, style = MaterialTheme.typography.labelLarge)
                Text(it, color = TextMain, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Text("Supported formats: Images, Videos, Audio, PDF, DOCX, XLSX, PPTX", color = Muted, style = MaterialTheme.typography.bodySmall)
        val counts = remember(media) { media.groupingBy { it.category }.eachCount() }
        val sizes = remember(media) { media.groupBy { it.category }.mapValues { e -> e.value.sumOf { it.size ?: 0L } } }
        fun summary(target: Page): String {
            if (loading) return "Loading…"
            val key = categoryKey(target)
            return "${counts[key] ?: 0} files • ${android.text.format.Formatter.formatShortFileSize(context, sizes[key] ?: 0L)}"
        }
        listOf(
            listOf(Triple(Page.PHOTOS, "Images", Icons.Default.Image), Triple(Page.VIDEOS, "Videos", Icons.Default.VideoLibrary)),
            listOf(Triple(Page.AUDIO, "Audio", Icons.Default.MusicNote), Triple(Page.PDFS, "PDF", Icons.Default.PictureAsPdf))
        ).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { (target, label, icon) ->
                    AuroraGlassCard(Modifier.weight(1f).fillMaxHeight(), onClick = { onCategory(target) }) {
                        AuroraIconContainer(icon)
                        Text(label, style = MaterialTheme.typography.titleMedium, color = TextMain)
                        Text(summary(target), style = MaterialTheme.typography.bodySmall, color = Muted)
                        Text("Browse ›", color = AccentSoft, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        AuroraGlassCard(onClick = { onCategory(Page.DOCS) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AuroraIconContainer(Icons.Default.Description)
                Column(Modifier.weight(1f)) {
                    Text("Documents", style = MaterialTheme.typography.titleMedium, color = TextMain)
                    Text(summary(Page.DOCS), style = MaterialTheme.typography.bodySmall, color = Muted)
                    Text("DOCX, XLSX, PPTX and more…", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Text("Browse ›", color = AccentSoft, style = MaterialTheme.typography.labelLarge)
            }
        }
        HomeHeading("Storage Usage")
        HomeStorage(reloadTick, recent.size)
        AuroraGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent Processing", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = TextMain)
                AuroraTextButton(onClick = onHistory) { Text("View All") }
            }
            if (recent.isEmpty()) Text("Files you process this session will appear here.", color = Muted)
            recent.take(3).forEach {
                Text(it.name, color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(it.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// ---------- Library (in-app gallery) ----------

@Composable
internal fun Thumb(uri: Uri, size: Int, modifier: Modifier, fallback: ImageVector, modified: Long? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var bitmap by remember(uri, size, modified) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, size, modified) {
        bitmap = thumbnailSlots.withPermit { withContext(Dispatchers.IO) { loadThumb(context, uri, size, modified) } }
    }
    Box(modifier.background(Surface2), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(fallback, null, tint = Muted)
    }
}

@Composable
private fun LibraryPage(
    page: Page, items: List<DeviceMedia>, loading: Boolean, hasAllFiles: Boolean,
    access: MediaAccessPolicy.Access, onRequestAccess: () -> Unit, onAppPermissions: () -> Unit,
    onOpen: (DeviceMedia) -> Unit, onSystemPick: () -> Unit, onRefresh: () -> Unit, onAllFiles: () -> Unit
) {
    val category = categoryKey(page)
    var query by rememberSaveable(category) { mutableStateOf("") }
    var order by rememberSaveable(category) { mutableStateOf("Newest first") }
    var choosingOrder by remember(category) { mutableStateOf(false) }
    val files = remember(items, category) { items.filter { it.category == category } }
    val list = remember(files, query, order) {
        val matches = files.filter { it.name.contains(query.trim(), ignoreCase = true) }
        val byName = compareBy<DeviceMedia, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.uri.toString() }
        when (order) {
            "Name A–Z" -> matches.sortedWith(byName)
            "Largest first" -> matches.sortedWith(compareByDescending<DeviceMedia> { it.size }.then(byName))
            else -> matches.sortedWith(compareByDescending<DeviceMedia> { it.modified }.then(byName))
        }
    }
    val icon = when (category) { "Photo" -> Icons.Default.Image; "Video" -> Icons.Default.VideoLibrary; "Audio" -> Icons.Default.MusicNote; "PDF" -> Icons.Default.PictureAsPdf; else -> Icons.Default.Description }
    val emptyScroll = if (list.isEmpty()) Modifier.verticalScroll(rememberScrollState()) else Modifier
    Column(Modifier.fillMaxSize().then(emptyScroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) { PageHeading(page.label, list.size.toString() + " files · " + supportShort(page).first) }
            AuroraTextButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Refresh") }
        }
        if (files.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                    label = { Text("Search filenames") }, singleLine = true)
                Box {
                    AuroraTextButton(onClick = { choosingOrder = true }) { Text(order) }
                    DropdownMenu(choosingOrder, { choosingOrder = false }) {
                        listOf("Newest first", "Name A–Z", "Largest first").forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { order = option; choosingOrder = false })
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AuroraOutlinedButton(onClick = onSystemPick) { Text("File picker") }
            if (access == MediaAccessPolicy.Access.NONE || access == MediaAccessPolicy.Access.SELECTED) {
                AuroraOutlinedButton(onClick = onRequestAccess) {
                    Text(if (access == MediaAccessPolicy.Access.SELECTED) "Manage access" else "Allow access")
                }
            }
        }
        if (access == MediaAccessPolicy.Access.SELECTED) {
            Text("Only your selected photos/videos are accessible. Manage access to select more.", color = Muted, style = MaterialTheme.typography.bodySmall)
        } else if (access == MediaAccessPolicy.Access.NONE) {
            Text("Library access is not granted. Choose Allow access or pick an individual file.", color = Muted, style = MaterialTheme.typography.bodySmall)
            AuroraTextButton(onClick = onAppPermissions) { Text("App permission settings") }
        }
        when {
            loading && list.isEmpty() -> AuroraGlassCard { AuroraLoadingLabel("Loading files…") }
            files.isNotEmpty() && list.isEmpty() -> AuroraGlassCard {
                Text("No matching filenames", color = TextMain)
                AuroraTextButton(onClick = { query = "" }) { Text("Clear search") }
            }
            list.isEmpty() -> AuroraGlassCard {
                Icon(icon, null, tint = AccentSoft)
                Text("No files to show", color = TextMain, style = MaterialTheme.typography.titleMedium)
                Text(if (access == MediaAccessPolicy.Access.FULL) "No accessible files in this category. Try Refresh or the file picker." else "Files you allow MetaVault to access will appear here.", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (Build.VERSION.SDK_INT >= 30 && !hasAllFiles && (category == "PDF" || category == "Document")) {
                    Text("Use the file picker without extra permissions. Optional all-files access can list documents on supported Android versions.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    AuroraGlassButton("Allow all-files access", Icons.Default.Security, onAllFiles)
                }
                AuroraGlassButton("Use file picker", Icons.Default.FolderOpen, onSystemPick, primary = false)
            }
            category == "Photo" || category == "Video" -> LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp), modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(list, key = { it.uri.toString() }) { item ->
                    Box(
                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                            .border(1.dp, Line, RoundedCornerShape(12.dp))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button,
                                onClickLabel = "Open ${item.name}", onClick = { onOpen(item) })
                            .semantics { contentDescription = item.name }
                    ) {
                        Thumb(item.uri, 256, Modifier.fillMaxSize(), icon)
                        if (category == "Video") {
                            Icon(Icons.Default.PlayCircle, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(30.dp))
                        }
                    }
                }
            }
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list, key = { it.uri.toString() }) { item ->
                    AuroraGlassCard(onClick = { onOpen(item) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, tint = AccentSoft)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, color = TextMain, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(item.mime, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = Muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultCard(
    outBase: String, onOutBase: (String) -> Unit, outExt: String, canOverwrite: Boolean,
    overwriteHint: String? = null,
    busy: Boolean, onSaveNew: () -> Unit, onGallery: (() -> Unit)?, onOverwrite: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth()
            .background(Clean.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .border(1.dp, Clean.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Verified, null, tint = Clean, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Copy ready", color = TextMain, style = MaterialTheme.typography.titleMedium)
                Text("Name it, then choose how to save.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        ExportNameField(outBase, onOutBase, outExt, "File name", enabled = !busy)
        AuroraTextButton(onClick = { onOutBase(cleanStem(outBase)) }, enabled = !busy && validStem(outBase)) { Text("Add _clean") }
        Button(onClick = onSaveNew, enabled = !busy && validStem(outBase), modifier = Modifier.fillMaxWidth()) {
            Text(if (isImageExt(outExt)) "Save as new image in folder" else "Save as new file in folder")
        }
        if (onGallery != null) AuroraOutlinedButton(onClick = onGallery, enabled = !busy && validStem(outBase),
            modifier = Modifier.fillMaxWidth()) { Text("Save to Pictures/MetaVault") }
        AuroraOutlinedButton(
            onClick = onOverwrite, enabled = canOverwrite && !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = AuroraLayout.actionHeight), shape = AuroraLayout.buttonShape,
            border = BorderStroke(1.dp, if (canOverwrite) Warn else LineStrong),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Warn, disabledContentColor = Muted)
        ) {
            Icon(Icons.Default.Warning, null)
            Spacer(Modifier.width(9.dp))
            Text("Overwrite original", style = MaterialTheme.typography.labelLarge)
        }
        Text(
            if (canOverwrite) "Choose a folder to save a copy. For an existing name, choose Overwrite, Rename or Skip. Replacements are backed up in History."
            else overwriteHint ?: "Overwrite is unavailable because the output format differs from the original.",
            color = Muted, style = MaterialTheme.typography.bodySmall
        )
    }
}

// ---------- History, Settings, About ----------

@Composable
private fun HistoryPage(
    history: List<HistoryEntry>,
    backups: List<BackupEntry>,
    busy: Boolean,
    onRestore: (BackupEntry) -> Unit,
    onDeleteBackup: (BackupEntry) -> Unit,
    onClearHistory: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()) }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear export history?") },
            text = { Text("This clears the list of saved exports stored on this device. Backups of overwritten originals stay intact.") },
            confirmButton = {
                AuroraTextButton(onClick = { confirmClear = false; onClearHistory() }) {
                    Text("Clear", color = Warn)
                }
            },
            dismissButton = {
                AuroraTextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            }
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                PageHeading("History", "Local export log on this device, and backups of originals you overwrote.")
            }
            if (history.isNotEmpty()) {
                AuroraTextButton(enabled = !busy, onClick = { confirmClear = true }) { Text("Clear history") }
            }
        }
        if (history.isEmpty() && backups.isEmpty()) {
            AuroraGlassCard {
                Icon(Icons.Default.History, null, tint = AccentSoft, modifier = Modifier.size(32.dp))
                Text("Nothing here yet", color = TextMain, style = MaterialTheme.typography.titleMedium)
                Text("Saved copies appear here locally without retaining GPS or extracted metadata.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        history.forEach {
            AuroraGlassCard {
                Text(it.name, color = TextMain, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(it.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(dateFormat.format(Date(it.recordedAt)), color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (backups.isNotEmpty()) {
            Text("Backups", color = TextMain, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 6.dp))
            backups.forEach { b ->
                AuroraGlassCard {
                    Text(b.name, color = TextMain, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(dateFormat.format(Date(b.time)), color = Muted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuroraOutlinedButton(onClick = { onRestore(b) }, enabled = !busy, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, LineStrong)) { Text("Restore") }
                        AuroraOutlinedButton(onClick = { onDeleteBackup(b) }, enabled = !busy, modifier = Modifier.weight(1f), border = BorderStroke(1.dp, LineStrong)) { Text("Delete") }
                    }
                }
            }
            Text("A backup is the original file with its metadata. It stays inside MetaVault until you delete it.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SettingsPage(
    allFiles: Boolean, themeName: String, onAppearance: () -> Unit, onAbout: () -> Unit, onPermissions: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeading("Settings", "Personalise your MetaVault experience.")
        AuroraGlassCard {
            SettingsAction("Theme & appearance", "$themeName · gradients, colours, motion and wallpaper", Icons.Default.Palette, onAppearance)
        }
        AuroraGlassCard {
            SettingsAction(
                "All-files access",
                if (allFiles) "Allowed. PDF and Office files are listed in Browse." else "Not allowed. Needed only to list PDF and Office files.",
                Icons.Default.FolderOpen, onPermissions
            )
            HorizontalDivider(color = Line)
            SettingsAction("About MetaVault", "How local processing works and what is supported", Icons.Default.Shield, onAbout)
        }
    }
}

@Composable
private fun AboutPage() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeading("About MetaVault", "A private workspace for cleaner file sharing.")
        AuroraGlassCard {
            BrandMark(48.dp)
            Text("MetaVault", color = TextMain, style = MaterialTheme.typography.headlineMedium)
            Text("Files can carry hidden details such as capture time, device, location and author names. MetaVault shows what is inside, lets you edit image fields, and saves a cleaner copy. All processing happens on your device and nothing is uploaded.", color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        AuroraGlassCard {
            InfoBullet("Originals stay safe", "Results are saved as a new file. Overwriting needs your confirmation and keeps a restorable backup.")
            InfoBullet("What can be cleaned", "JPG, PNG and WEBP images; MP4 container metadata (up to 64 MB for editing, 512 MB for single-file stream-copy removal); MP3 ID3v1/v2 audio tags; PDF document-level Info and catalog XMP; and selected DOCX, XLSX and PPTX properties.")
            InfoBullet("What cannot yet", "Non-MP4 video and non-MP3 audio cleaning are unsupported (view-only). MP4 remuxing does not scrub stream-level or timed metadata. PDF cleaning covers document Info and catalog XMP only, not embedded objects, signatures, history or hidden document content. Images cover supported metadata blocks, not invisible pixel watermarks.")
        }
        Text("Android beta. Features are being developed incrementally.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

// ---------- Shared pieces ----------

@Composable
internal fun PageHeading(title: String, subtitle: String) {
    Column(Modifier.padding(top = 8.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = TextMain, style = MaterialTheme.typography.headlineMedium)
        Text(subtitle, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StableGlassBottomBar(page: Page, enabled: Boolean, onPageSelected: (Page) -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    val shape = AuroraLayout.pill
    val activeTab = when (page) {
        Page.VIEW, Page.REMOVE, Page.EDIT, Page.SAVE -> Page.CLEANER
        Page.PHOTOS, Page.VIDEOS, Page.AUDIO, Page.PDFS, Page.DOCS -> Page.BROWSE
        Page.ABOUT, Page.APPEARANCE -> Page.SETTINGS
        else -> page
    }
    val tabs = remember { listOf(Page.HOME, Page.BROWSE, Page.CLEANER, Page.HISTORY, Page.SETTINGS) }
    val selectedIndex = tabs.indexOf(activeTab).coerceAtLeast(0)
    val motionEnabled = LocalMotionEnabled.current
    val startEdge = remember { Animatable(selectedIndex.toFloat()) }
    val endEdge = remember { Animatable(selectedIndex + 1f) }
    // The pointer writes these values directly. Only the indicator's draw pass observes moves.
    var finger by remember { mutableFloatStateOf(Float.NaN) }
    var stretch by remember { mutableFloatStateOf(0f) }
    var release by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val selectTab by rememberUpdatedState<(Page) -> Unit> { item ->
        if (enabled) {
            if (page != item) view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            onPageSelected(item)
        }
    }
    LaunchedEffect(selectedIndex, motionEnabled, release) {
        if (dragging) return@LaunchedEffect
        if (!finger.isNaN()) {
            val position = finger
            startEdge.snapTo(position - stretch)
            endEdge.snapTo(position + 1f + stretch)
            if (!dragging) finger = Float.NaN
        }
        val target = selectedIndex.toFloat()
        if (!motionEnabled) {
            startEdge.snapTo(target)
            endEdge.snapTo(target + 1f)
        } else {
            val right = target >= startEdge.value
            val lead = spring<Float>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
            val lag = spring<Float>(dampingRatio = 0.82f, stiffness = 500f)
            launch { startEdge.animateTo(target, if (right) lag else lead) }
            launch { endEdge.animateTo(target + 1f, if (right) lead else lag) }
        }
    }
    Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = AuroraLayout.barMaxWidth).fillMaxWidth()
            .padding(horizontal = AuroraLayout.padding, vertical = AuroraLayout.small)
            .frostedGlassSurface(shape).auroraGlass(shape).padding(AuroraLayout.small)) {
            val tabWidth = (maxWidth / tabs.size).coerceAtLeast(AuroraLayout.touchTarget)
            val tooNarrow = maxWidth < AuroraLayout.touchTarget * tabs.size
            val overflow = if (tooNarrow)
                Modifier.horizontalScroll(rememberScrollState()) else Modifier
            Box(overflow) {
                // On a very narrow window dragging scrolls the tab strip to reveal hidden tabs.
                val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
                val swipe = if (!enabled || tooNarrow) Modifier else Modifier.pointerInput(page, motionEnabled, rtl) {
                    fun position(x: Float): Float {
                        val logicalX = if (rtl) size.width - x else x
                        return (logicalX / size.width * tabs.size - 0.5f).coerceIn(0f, tabs.lastIndex.toFloat())
                    }
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = { down ->
                                dragging = true
                                finger = position(down.x)
                                stretch = 0f
                            },
                            onDragEnd = {
                                dragging = false
                                val target = finger.roundToInt()
                                release++
                                if (target != selectedIndex) selectTab(tabs[target])
                            },
                            onDragCancel = { dragging = false; release++ }
                        ) { change, delta ->
                            change.consume()
                            finger = position(change.position.x)
                            stretch = if (motionEnabled) (abs(delta) * tabs.size / size.width * 0.28f).coerceAtMost(0.12f) else 0f
                        }
                    } finally {
                        if (dragging) {
                            dragging = false
                            release++
                        }
                    }
                }
                Box(Modifier.width(tabWidth * tabs.size).then(swipe)) {
                    val premiumLiquid = LocalFrostedGlass.current != null
                    val pillFill = remember(premiumLiquid) { Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (premiumLiquid) 0.50f else 0.44f),
                        0.42f to Color.White.copy(alpha = if (premiumLiquid) 0.15f else 0.17f),
                        1f to Color.White.copy(alpha = if (premiumLiquid) 0.30f else 0.28f)
                    ) }
                    Canvas(Modifier.matchParentSize().graphicsLayer()) {
                        val cell = size.width / tabs.size
                        val inset = 2.dp.toPx()
                        val start = if (finger.isNaN()) startEdge.value else finger - stretch
                        val end = if (finger.isNaN()) endEdge.value else finger + 1f + stretch
                        val elongation = (end - start - 1f).coerceIn(0f, 1f)
                        val pillHeight = (size.height - 4.dp.toPx()) * (1f - 0.13f * elongation)
                        val left = (if (rtl) tabs.size - end else start).coerceAtLeast(0f) * cell + inset
                        val right = (if (rtl) tabs.size - start else end).coerceAtMost(tabs.size.toFloat()) * cell - inset
                        if (right > left) {
                            val top = (size.height - pillHeight) / 2f
                            val pillSize = androidx.compose.ui.geometry.Size(right - left, pillHeight)
                            val pillCorner = CornerRadius(pillHeight / 2f, pillHeight / 2f)
                            // Strong enough to remain visible over the Aurora backdrop; the two
                            // independently animated edges create the liquid stretch and recoil.
                            translate(left, top) {
                                drawRoundRect(brush = pillFill, size = pillSize, cornerRadius = pillCorner)
                            }
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.68f),
                                topLeft = Offset(left, top), size = pillSize,
                                cornerRadius = pillCorner,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.20f),
                                topLeft = Offset(left + pillHeight / 2f, top + 2.dp.toPx()),
                                size = androidx.compose.ui.geometry.Size(
                                    (right - left - pillHeight).coerceAtLeast(0f), 1.dp.toPx()),
                                cornerRadius = CornerRadius(2.dp.toPx())
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                        tabs.forEach { item ->
                            val icon = when (item) {
                                Page.HOME -> Icons.Default.Home
                                Page.BROWSE -> Icons.Default.FolderOpen
                                Page.CLEANER -> Icons.Default.AutoAwesome
                                Page.HISTORY -> Icons.Default.History
                                else -> Icons.Default.Settings
                            }
                            val selected = activeTab == item
                            Column(Modifier.weight(1f).heightIn(min = AuroraLayout.touchTarget).clip(AuroraLayout.buttonShape)
                                .selectable(selected, enabled = enabled, role = androidx.compose.ui.semantics.Role.Tab) {
                                    selectTab(item)
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                val tint by androidx.compose.animation.animateColorAsState(
                                    if (selected) TextMain else Muted,
                                    animationSpec = tween(if (motionEnabled) 220 else 0),
                                    label = "liquid-nav-tint")
                                val iconScale by androidx.compose.animation.core.animateFloatAsState(
                                    targetValue = if (selected) 1.17f else 1f,
                                    animationSpec = if (motionEnabled)
                                        androidx.compose.animation.core.spring(
                                            dampingRatio = 0.55f,
                                            stiffness = androidx.compose.animation.core.Spring.StiffnessMedium)
                                    else androidx.compose.animation.core.snap(),
                                    label = "liquid-nav-icon-scale")
                                Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp)
                                    .graphicsLayer { scaleX = iconScale; scaleY = iconScale })
                                Text(item.label, color = if (selected) AccentSoft else Muted,
                                    style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoBullet(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = TextMain, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun SettingsAction(title: String, detail: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = title, onClick = onClick)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = AccentSoft)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = TextMain, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}

@Composable
internal fun SettingRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = TextMain, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Accent,
                uncheckedThumbColor = TextMain, uncheckedTrackColor = Line,
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

package com.kealart.bfdiscount

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.foundation.Image
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import android.widget.Toast
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private val RelaxBlue = Color(0xFF2B6CB0)
private val RelaxBlueLight = Color(0xFF7CC0F8)
private val ScanLineBlue = Color(0xFF63B3ED)
private val MidnightBg = Color(0xFF0C1524)
private val MidnightSurface = Color(0xFF142136)
private val MidnightCard = Color(0xFF101B2D)
private val MidnightOverlay = Color(0xCC16243A)
private val MidnightDivider = Color(0xFF2E4360)
private val MidnightBorder = Color(0xFF7FA6CF)
private val CoolTextSecondary = Color(0xFFB3C5D9)
private val MintPrice = Color(0xFF4FD1C5)
private val DiscountTeal = Color(0xFF0E7C66)
private val SoftAmber = Color(0xFFB7791F)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        setContent { BFScannerApp() }
    }
}

@Composable
private fun BFScannerApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var repository by remember { mutableStateOf<DataRepository?>(null) }
    var loadingError by remember { mutableStateOf<String?>(null) }
    var searchMode by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<DiscountItem?>(null) }
    var scannedValue by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var articleMode by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf(PrefixResult(emptyList(), 0)) }

    var showDatasets by remember { mutableStateOf(false) }
    var savedDatasets by remember { mutableStateOf<List<SavedDatasetMeta>>(emptyList()) }
    var isImporting by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<ParsedSpreadsheet?>(null) }

    var readingGallery by remember { mutableStateOf(false) }
    var galleryError by remember { mutableStateOf<String?>(null) }
    var pendingPhotoCandidates by remember { mutableStateOf<List<String>?>(null) }

    fun applyScannedCandidates(candidates: List<String>, repo: DataRepository?) {
        val matchedCode = if (repo != null) {
            candidates.firstOrNull { repo.exact(it) != null } ?: candidates.first()
        } else {
            candidates.first()
        }
        scannedValue = matchedCode
        latest = repo?.exact(matchedCode)
            ?: DiscountItem(DataRepository.normalize(matchedCode), "", -1, "Product not found", isFound = false)
        galleryError = null
    }

    fun handlePhotoSelection(uri: Uri?) {
        if (uri == null) return
        readingGallery = true
        galleryError = null
        scope.launch {
            try {
                when (val scanResult = PhotoBarcodeScanner.scanUri(context, uri)) {
                    is PhotoScanResult.Found -> {
                        val repo = repository
                        if (repo != null) {
                            applyScannedCandidates(scanResult.candidates, repo)
                            triggerScanFeedback(context)
                        } else {
                            pendingPhotoCandidates = scanResult.candidates
                        }
                    }
                    PhotoScanResult.NoBarcodeFound -> {
                        val msg = "No barcode found in this photo. Try cropping closer or taking a clearer shot."
                        galleryError = msg
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                    is PhotoScanResult.UnreadableImage -> {
                        galleryError = scanResult.message
                        Toast.makeText(context, scanResult.message, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                readingGallery = false
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        handlePhotoSelection(uri)
    }
    val fallbackImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        handlePhotoSelection(uri)
    }
    fun launchPhotoPicker() {
        if (readingGallery) return
        try {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            try {
                fallbackImagePicker.launch("image/*")
            } catch (_: ActivityNotFoundException) {
                val msg = "No gallery or file picker found on this device."
                galleryError = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun refreshDatasetsAndRepo() {
        savedDatasets = DatasetStorage.listDatasets(context)
        scope.launch {
            try {
                repository = DataRepository.load(context)
                loadingError = null
            } catch (e: Exception) {
                loadingError = e.message ?: "Unable to load saved data"
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importError = null
            isImporting = true
            scope.launch {
                try {
                    val parsed = withContext(Dispatchers.IO) { ExcelImporter.parseUri(context, uri) }
                    pendingImport = parsed
                } catch (e: Exception) {
                    importError = e.message ?: "Could not read selected file"
                } finally {
                    isImporting = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        savedDatasets = DatasetStorage.listDatasets(context)
        try { repository = DataRepository.load(context) }
        catch (e: Exception) { loadingError = e.message ?: "Unable to load saved data" }
    }
    LaunchedEffect(pendingPhotoCandidates, repository) {
        val candidates = pendingPhotoCandidates
        val repo = repository
        if (candidates != null && repo != null) {
            pendingPhotoCandidates = null
            applyScannedCandidates(candidates, repo)
            triggerScanFeedback(context)
        }
    }
    LaunchedEffect(query, articleMode, repository) {
        repository?.let { matches = it.prefix(query, articleMode) }
    }
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(
        primary = RelaxBlueLight,
        onPrimary = Color(0xFF0A1929),
        background = MidnightBg,
        surface = MidnightSurface,
        surfaceVariant = Color(0xFF1D304D),
        onSurface = Color(0xFFEAF2FA),
        onSurfaceVariant = Color(0xFFA4BAD1),
        error = Color(0xFFE6B465)
    ) else lightColorScheme(
        primary = RelaxBlue,
        onPrimary = Color.White,
        background = Color(0xFFF2F6FA),
        surface = Color.White,
        surfaceVariant = Color(0xFFE3ECF5),
        onSurface = Color(0xFF132030),
        onSurfaceVariant = Color(0xFF586E87),
        error = SoftAmber
    )
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (showDatasets) {
                DatasetManagerDialog(
                    datasets = savedDatasets,
                    totalLoaded = repository?.totalCount ?: 0,
                    isBusy = isImporting,
                    errorMessage = importError,
                    onUploadClick = { filePicker.launch(arrayOf("*/*")) },
                    onToggleDataset = { id, enabled ->
                        DatasetStorage.setDatasetEnabled(context, id, enabled)
                        refreshDatasetsAndRepo()
                    },
                    onDeleteDataset = { meta ->
                        DatasetStorage.deleteDataset(context, meta.id)
                        refreshDatasetsAndRepo()
                    },
                    onDismiss = { showDatasets = false; importError = null }
                )
            }

            if (pendingImport != null) {
                val parsed = pendingImport!!
                ImportPreviewDialog(
                    parsed = parsed,
                    onConfirm = { finalMapping ->
                        pendingImport = null
                        isImporting = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val items = parsed.extractItems(finalMapping, parsed.fileName)
                                    DatasetStorage.saveDataset(
                                        context = context,
                                        fileName = parsed.fileName,
                                        sheetName = parsed.sheetName,
                                        columnSummary = finalMapping.summary(),
                                        items = items
                                    )
                                }
                                refreshDatasetsAndRepo()
                            } catch (e: Exception) {
                                importError = e.message ?: "Failed to save dataset"
                            } finally {
                                isImporting = false
                            }
                        }
                    },
                    onCancel = { pendingImport = null }
                )
            }

            when {
                repository == null && loadingError == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                    Text("Loading data…", Modifier.padding(top = 76.dp))
                }
                loadingError != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("Could not load data\n$loadingError", color = MaterialTheme.colorScheme.error)
                }
                searchMode -> SearchScreen(query, { query = it }, articleMode, { articleMode = it }, matches,
                    onBack = { searchMode = false }, onPick = { latest = it; scannedValue = it.ean.ifBlank { it.article }; searchMode = false })
                else -> CameraScreen(
                    item = latest,
                    scannedValue = scannedValue,
                    activeCount = repository?.totalCount ?: 0,
                    readingGallery = readingGallery,
                    galleryError = galleryError,
                    onResult = { code ->
                        galleryError = null
                        scannedValue = code
                        latest = repository?.exact(code)
                            ?: DiscountItem(DataRepository.normalize(code), "", -1, "Product not found", isFound = false)
                    },
                    onPickPhoto = ::launchPhotoPicker,
                    onSearch = { searchMode = true },
                    onOpenDatasets = { showDatasets = true }
                )
            }
        }
    }
}

@Composable
private fun CameraScreen(
    item: DiscountItem?,
    scannedValue: String,
    activeCount: Int,
    readingGallery: Boolean,
    galleryError: String?,
    onResult: (String) -> Unit,
    onPickPhoto: () -> Unit,
    onSearch: () -> Unit,
    onOpenDatasets: () -> Unit
) {
    val context = LocalContext.current
    var permission by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permission = it; denied = !it }

    Column(Modifier.fillMaxSize().background(MidnightBg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().height(88.dp).background(MidnightBg).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(painterResource(id = R.drawable.ic_launcher), contentDescription = "BF Discount Scanner logo", modifier = Modifier.size(54.dp))
            Box(Modifier.padding(horizontal = 12.dp).width(1.dp).height(54.dp).background(MidnightDivider))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text("BF Discount Scanner", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    if (activeCount > 0) "$activeCount items • Excel/CSV lookup"
                    else "No Excel data • Tap upload to add",
                    color = CoolTextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onOpenDatasets, modifier = Modifier.size(46.dp).background(MidnightSurface, RoundedCornerShape(14.dp))) {
                Icon(Icons.Default.UploadFile, contentDescription = "Upload Excel data", tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onSearch, modifier = Modifier.size(46.dp).background(RelaxBlue, RoundedCornerShape(14.dp))) {
                Icon(Icons.Default.Search, contentDescription = "Search products", tint = Color.White, modifier = Modifier.size(25.dp))
            }
        }

        Box(Modifier.fillMaxWidth().weight(1f).background(MidnightBg)) {
            if (permission) {
                CameraPreview(onBarcode = { raw ->
                    if (!readingGallery) {
                        onResult(raw)
                        triggerScanFeedback(context)
                    }
                }, torchOn, Modifier.fillMaxSize())
                ScanGuide(Modifier.fillMaxSize())
                Row(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = { torchOn = !torchOn },
                            modifier = Modifier.size(58.dp).background(if (torchOn) Color.White else MidnightOverlay, CircleShape)
                        ) {
                            Icon(if (torchOn) Icons.Default.FlashOn else Icons.Default.FlashOff, contentDescription = "Toggle flashlight", tint = if (torchOn) MidnightBg else Color.White, modifier = Modifier.size(27.dp))
                        }
                        Text("Torch", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = onPickPhoto,
                            enabled = !readingGallery,
                            modifier = Modifier.size(58.dp).background(MidnightOverlay, CircleShape)
                        ) {
                            if (readingGallery) CircularProgressIndicator(modifier = Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Default.PhotoLibrary, contentDescription = "Scan barcode from gallery", tint = Color.White, modifier = Modifier.size(27.dp))
                        }
                        Text(if (readingGallery) "Reading…" else "Gallery", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                    }
                }
            } else {
                Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Camera access required", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text("Allow camera access to scan live, or upload a barcode photo from your gallery.", color = CoolTextSecondary)
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text(if (denied) "Grant camera permission" else "Enable camera") }
                    OutlinedButton(
                        onClick = onPickPhoto,
                        enabled = !readingGallery,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        if (readingGallery) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Reading photo…")
                        } else {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Upload barcode photo")
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp).heightIn(min = 92.dp),
            color = MidnightCard,
            shape = RoundedCornerShape(24.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MidnightBorder)
        ) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
                Box(Modifier.padding(horizontal = 14.dp).width(1.dp).height(48.dp).background(MidnightDivider))
                Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    val pricing = if (item != null && item.isFound) item.pricing else null
                    val discPrice = pricing?.discountedPrice
                    val savings = pricing?.savings
                    when {
                        readingGallery -> {
                            Text("Scanning photo…", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Reading barcode from selected photo…", color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        !galleryError.isNullOrBlank() -> {
                            Text("No barcode found", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(galleryError.orEmpty(), color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        activeCount == 0 && scannedValue.isNotBlank() -> {
                            Text("Barcode: $scannedValue", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Tap the upload icon above to load an Excel/CSV file.", color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        activeCount == 0 -> {
                            Text("No Excel data uploaded", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Tap the upload icon above to load an Excel/CSV file.", color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        item == null -> {
                            Text("Scan or upload a barcode", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Use the camera or Gallery button to check discount.", color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        !item.isFound -> {
                            Text("Product not found", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(scannedValue, color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        discPrice != null -> {
                            Text(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(color = MintPrice, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)) {
                                        append(discPrice)
                                    }
                                    if (item.price.isNotBlank() && item.price != discPrice) {
                                        append("  ")
                                        withStyle(
                                            SpanStyle(
                                                color = CoolTextSecondary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Normal,
                                                textDecoration = TextDecoration.LineThrough
                                            )
                                        ) {
                                            append(item.price)
                                        }
                                    }
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val offerInfo = buildList {
                                val label = item.effectiveDiscountLabel
                                if (label.isNotBlank()) add(label)
                                if (savings != null && !label.contains(savings, ignoreCase = true)) {
                                    add("Save $savings")
                                }
                            }.joinToString("  •  ")
                            if (offerInfo.isNotBlank()) {
                                Text(
                                    offerInfo,
                                    color = RelaxBlueLight,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                item.name.ifBlank { scannedValue },
                                color = CoolTextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        else -> {
                            val headline = when {
                                item.hasDiscount && item.price.isNotBlank() -> "${item.discount} • ${item.price}"
                                item.hasDiscount -> "${item.discount} discount"
                                item.price.isNotBlank() -> "No discount • ${item.price}"
                                else -> "No discount"
                            }
                            Text(
                                headline,
                                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.name.ifBlank { scannedValue },
                                color = CoolTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                val badgeText = item?.takeIf { it.isFound && it.hasDiscount }?.badgePercent
                Box(
                    Modifier.padding(start = 10.dp).width(80.dp).fillMaxHeight()
                        .background(RelaxBlue, RoundedCornerShape(topStart = 30.dp, bottomStart = 42.dp, topEnd = 22.dp, bottomEnd = 22.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (badgeText != null) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                badgeText,
                                color = Color.White,
                                fontSize = if (badgeText.length > 4) 18.sp else 21.sp,
                                fontWeight = FontWeight.Black,
                                maxLines = 1
                            )
                            Text(
                                "OFF",
                                color = Color.White.copy(alpha = 0.88f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    } else {
                        Text("%", color = Color.White, fontSize = 42.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanGuide(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "scan")
    val progress by transition.animateFloat(0.18f, 0.82f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Reverse), label = "scan-position")
    Canvas(modifier) {
        drawRect(Color.Black.copy(alpha = 0.16f))
        val w = size.width * 0.72f
        val h = size.height * 0.34f
        val l = (size.width - w) / 2f
        val t = (size.height - h) / 2f
        val r = l + w
        val b = t + h
        val c = size.width * 0.075f
        val stroke = 5.dp.toPx()
        val white = Color.White.copy(alpha = 0.96f)
        val corners = listOf(Triple(l,t,1), Triple(r,t,2), Triple(l,b,3), Triple(r,b,4))
        corners.forEach { (x,y,corner) ->
            val sx = if (corner == 1 || corner == 3) 1f else -1f
            val sy = if (corner == 1 || corner == 2) 1f else -1f
            drawLine(white, androidx.compose.ui.geometry.Offset(x,y), androidx.compose.ui.geometry.Offset(x+c*sx,y), stroke, cap = StrokeCap.Round)
            drawLine(white, androidx.compose.ui.geometry.Offset(x,y), androidx.compose.ui.geometry.Offset(x,y+c*sy), stroke, cap = StrokeCap.Round)
        }
        val y = t + h * progress
        drawLine(ScanLineBlue, androidx.compose.ui.geometry.Offset(l+8.dp.toPx(),y), androidx.compose.ui.geometry.Offset(r-8.dp.toPx(),y), 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
private fun CameraPreview(onBarcode: (String) -> Unit, torchOn: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnBarcode by rememberUpdatedState(onBarcode)
    val lastScanAt = remember { AtomicLong(0L) }
    val lastValue = remember { mutableStateOf("") }
    val cameraState = remember { mutableStateOf<Camera?>(null) }
    val providerState = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val analysisState = remember { mutableStateOf<ImageAnalysis?>(null) }
    val scanner = remember {
        val options = BarcodeScannerOptions.Builder().setBarcodeFormats(
            Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A,
            Barcode.FORMAT_UPC_E, Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_ITF
        ).build()
        BarcodeScanning.getClient(options)
    }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { analysisState.value?.clearAnalyzer() }
            runCatching { providerState.value?.unbindAll() }
            runCatching { executor.execute { runCatching { scanner.close() } } }
            executor.shutdown()
        }
    }

    LaunchedEffect(torchOn) { cameraState.value?.cameraControl?.enableTorch(torchOn) }
    AndroidView(modifier = modifier, factory = { ctx ->
        val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = future.get()
            providerState.value = provider
            val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
            val analysis = ImageAnalysis.Builder().setTargetResolution(android.util.Size(1280, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysisState.value = analysis
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes ->
                        val value = codes.firstNotNullOfOrNull { it.rawValue?.takeIf(String::isNotBlank) }
                        if (value != null) {
                            val now = System.currentTimeMillis()
                            if (value != lastValue.value || now - lastScanAt.get() > 1500L) {
                                lastValue.value = value
                                lastScanAt.set(now)
                                view.post { currentOnBarcode(value) }
                            }
                        }
                    }.addOnCompleteListener { proxy.close() }
            }
            try { provider.unbindAll(); val camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis); cameraState.value = camera; camera.cameraControl.enableTorch(torchOn) }
            catch (_: Exception) { }
        }, ContextCompat.getMainExecutor(ctx))
        view
    })
}

private fun triggerScanFeedback(context: Context) {
    runCatching {
        val vibrator = if (android.os.Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
        if (android.os.Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(65, VibrationEffect.DEFAULT_AMPLITUDE)) else vibrator.vibrate(65)
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).apply { startTone(ToneGenerator.TONE_PROP_BEEP, 70) }
    }
}

@Composable
private fun ResultCard(item: DiscountItem?, scannedValue: String, modifier: Modifier = Modifier) {
    val found = item?.hasDiscount == true
    val accent = if (item == null) MaterialTheme.colorScheme.primary else if (found) DiscountTeal else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(accent))
            Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.Center) {
                if (item == null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(30.dp))
                        Text("Point the camera at a barcode", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                    }
                    Text("Your discount will appear here", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 42.dp, top = 6.dp))
                } else if (found) {
                    Text(item.discount, fontSize = 54.sp, lineHeight = 58.sp, fontWeight = FontWeight.Bold, color = DiscountTeal, maxLines = 1)
                    Text(item.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Text("EAN  " + item.ean, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (item.article.isNotBlank()) Text("ARTICLE  " + item.article, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text("No discount", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("EAN  " + (scannedValue.ifBlank { item.ean }), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    query: String, onQuery: (String) -> Unit, articleMode: Boolean, onMode: (Boolean) -> Unit,
    result: PrefixResult, onBack: () -> Unit, onPick: (DiscountItem) -> Unit
) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text("Product search", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query, onValueChange = { onQuery(it) }, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Enter 3+ digits or product name") }, singleLine = true,
            textStyle = MaterialTheme.typography.titleLarge,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Close, contentDescription = "Clear search") } },
            shape = RoundedCornerShape(18.dp)
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("EAN" to false, "Article" to true).forEach { (label, article) ->
                val selected = articleMode == article
                Surface(onClick = { onMode(article) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(11.dp),
                    color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent, shadowElevation = if (selected) 1.dp else 0.dp) {
                    Box(Modifier.padding(vertical = 11.dp), contentAlignment = Alignment.Center) {
                        Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (query.isBlank() || (!query.any(Char::isLetter) && DataRepository.normalize(query).length < 3)) {
            Text("Type at least 3 digits (or 2+ letters for name)", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        } else {
            Text("${result.total} items match \"$query\"", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(result.items, key = { idx, it -> "$idx-${it.ean}-${it.article}-${it.name}" }) { _, item -> SearchResultRow(item) { onPick(item) } }
        }
    }
}

@Composable
private fun SearchResultRow(item: DiscountItem, onClick: () -> Unit) {
    val pricing = item.pricing
    val discPrice = pricing.discountedPrice
    val priceHighlight = if (isSystemInDarkTheme()) MintPrice else DiscountTeal
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 1.dp) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Surface(shape = RoundedCornerShape(10.dp), color = if (item.hasDiscount) DiscountTeal.copy(alpha = 0.12f) else if (item.price.isNotBlank()) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant) {
                Text(item.discount, Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    color = if (item.hasDiscount) priceHighlight else if (item.price.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Column(Modifier.weight(1f)) {
                Text(item.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (discPrice != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = priceHighlight, fontWeight = FontWeight.Bold)) {
                                append(discPrice)
                            }
                            if (item.price.isNotBlank() && item.price != discPrice) {
                                append("  ")
                                withStyle(
                                    SpanStyle(
                                        textDecoration = TextDecoration.LineThrough,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                ) {
                                    append(item.price)
                                }
                            }
                            pricing.savings?.let { save ->
                                append("  •  Save $save")
                            }
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(4.dp))
                val details = buildList {
                    if (item.ean.isNotBlank()) add("EAN ${item.ean}")
                    if (item.article.isNotBlank()) add("ART ${item.article}")
                    if (discPrice == null && item.hasDiscount && item.price.isNotBlank()) add(item.price)
                }.joinToString("  •  ")
                if (details.isNotBlank()) {
                    Text(details, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

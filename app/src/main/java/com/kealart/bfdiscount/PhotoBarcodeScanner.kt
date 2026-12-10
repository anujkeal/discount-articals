package com.kealart.bfdiscount

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

sealed class PhotoScanResult {
    data class Found(val candidates: List<String>) : PhotoScanResult()
    data object NoBarcodeFound : PhotoScanResult()
    data class UnreadableImage(val message: String) : PhotoScanResult()
}

object PhotoBarcodeScanner {
    private const val MAX_DECODE_SIDE = 2200
    private const val PRIMARY_MAX_SIDE = 1600
    private const val MIN_SCAN_SIDE = 900

    private val retailFormats = setOf(
        Barcode.FORMAT_EAN_13,
        Barcode.FORMAT_EAN_8,
        Barcode.FORMAT_UPC_A,
        Barcode.FORMAT_UPC_E,
        Barcode.FORMAT_CODE_128,
        Barcode.FORMAT_CODE_39,
        Barcode.FORMAT_CODE_93,
        Barcode.FORMAT_ITF,
        Barcode.FORMAT_CODABAR
    )

    suspend fun scanUri(context: Context, uri: Uri): PhotoScanResult = withContext(Dispatchers.IO) {
        val baseBitmap = try {
            decodeUprightBitmap(context, uri)
        } catch (_: OutOfMemoryError) {
            return@withContext PhotoScanResult.UnreadableImage("Photo is too large to open. Try a cropped photo.")
        } catch (_: SecurityException) {
            return@withContext PhotoScanResult.UnreadableImage("Permission denied for the selected photo.")
        } catch (_: Exception) {
            return@withContext PhotoScanResult.UnreadableImage("Unable to open selected photo.")
        } ?: return@withContext PhotoScanResult.UnreadableImage("Unable to open selected photo.")

        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()
        val scanner = BarcodeScanning.getClient(options)

        try {
            val candidates = scanWithPasses(scanner, baseBitmap)
            if (candidates.isNotEmpty()) PhotoScanResult.Found(candidates)
            else PhotoScanResult.NoBarcodeFound
        } catch (_: OutOfMemoryError) {
            PhotoScanResult.UnreadableImage("Photo is too large to scan. Try cropping closer to the barcode.")
        } catch (_: Exception) {
            PhotoScanResult.UnreadableImage("Could not scan this photo. Try a clearer image.")
        } finally {
            scanner.close()
            if (!baseBitmap.isRecycled) baseBitmap.recycle()
        }
    }

    private suspend fun scanWithPasses(scanner: BarcodeScanner, base: Bitmap): List<String> {
        // 1. Primary pass: normalized size (upscale tiny screenshots/WhatsApp photos, downscale huge ones)
        val normalized = normalizeSize(base, PRIMARY_MAX_SIDE, MIN_SCAN_SIDE)
        try {
            detectCandidates(scanner, normalized).let { if (it.isNotEmpty()) return it }
        } finally {
            if (normalized !== base) normalized.recycle()
        }

        // 2. Full-resolution center crops (removes surrounding packaging clutter and keeps barcode crisp)
        for (fraction in listOf(0.68f, 0.45f)) {
            val crop = centerCrop(base, fraction)
            val scaledCrop = normalizeSize(crop, PRIMARY_MAX_SIDE, MIN_SCAN_SIDE)
            try {
                detectCandidates(scanner, scaledCrop).let { if (it.isNotEmpty()) return it }
            } finally {
                if (scaledCrop !== crop) scaledCrop.recycle()
                if (crop !== base) crop.recycle()
            }
        }

        // 3. Rotated orientations (90, 270, 180) on normalized image and center crop
        val baseForRotation = normalizeSize(base, PRIMARY_MAX_SIDE, MIN_SCAN_SIDE)
        try {
            for (angle in listOf(90f, 270f, 180f)) {
                val rotated = rotateBitmap(baseForRotation, angle)
                try {
                    detectCandidates(scanner, rotated).let { if (it.isNotEmpty()) return it }
                } finally {
                    rotated.recycle()
                }
            }
        } finally {
            if (baseForRotation !== base) baseForRotation.recycle()
        }

        val extraCrop = centerCrop(base, 0.68f)
        val centerForExtra = normalizeSize(extraCrop, PRIMARY_MAX_SIDE, MIN_SCAN_SIDE)
        try {
            val rotatedCenter = rotateBitmap(centerForExtra, 90f)
            try {
                detectCandidates(scanner, rotatedCenter).let { if (it.isNotEmpty()) return it }
            } finally {
                rotatedCenter.recycle()
            }

            // 4. High-contrast grayscale for dim/low-contrast labels
            val contrast = applyColorMatrix(centerForExtra, highContrastGrayMatrix())
            try {
                detectCandidates(scanner, contrast).let { if (it.isNotEmpty()) return it }
            } finally {
                contrast.recycle()
            }

            // 5. Inverted colors for light-on-dark barcodes
            val inverted = applyColorMatrix(centerForExtra, invertMatrix())
            try {
                detectCandidates(scanner, inverted).let { if (it.isNotEmpty()) return it }
            } finally {
                inverted.recycle()
            }
        } finally {
            if (centerForExtra !== extraCrop) centerForExtra.recycle()
            if (extraCrop !== base) extraCrop.recycle()
        }

        // 6. Overlapping 2x2 tiles in case the barcode sits off-center in a wide product photo
        val tileSizeW = (base.width * 0.60f).roundToInt().coerceAtLeast(1)
        val tileSizeH = (base.height * 0.60f).roundToInt().coerceAtLeast(1)
        if (tileSizeW < base.width && tileSizeH < base.height) {
            val offsets = listOf(
                0 to 0,
                (base.width - tileSizeW) to 0,
                0 to (base.height - tileSizeH),
                (base.width - tileSizeW) to (base.height - tileSizeH)
            )
            for ((x, y) in offsets) {
                val tile = Bitmap.createBitmap(base, x, y, tileSizeW, tileSizeH)
                val scaledTile = normalizeSize(tile, PRIMARY_MAX_SIDE, MIN_SCAN_SIDE)
                try {
                    detectCandidates(scanner, scaledTile).let { if (it.isNotEmpty()) return it }
                } finally {
                    if (scaledTile !== tile) scaledTile.recycle()
                    tile.recycle()
                }
            }
        }

        return emptyList()
    }

    private suspend fun detectCandidates(scanner: BarcodeScanner, bitmap: Bitmap): List<String> =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            scanner.process(image)
                .addOnSuccessListener { codes ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val sorted = codes.sortedBy { if (it.format in retailFormats) 0 else 1 }
                    val values = sorted.mapNotNull { barcode ->
                        barcode.rawValue?.takeIf(String::isNotBlank)
                            ?: barcode.displayValue?.takeIf(String::isNotBlank)
                    }.distinct()
                    cont.resume(values)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    private fun decodeUprightBitmap(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            val decoded = try {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = max(info.size.width, info.size.height)
                    if (maxDim > MAX_DECODE_SIDE) {
                        val scale = MAX_DECODE_SIDE.toFloat() / maxDim.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * scale).roundToInt().coerceAtLeast(1),
                            (info.size.height * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                }
            } catch (_: Exception) {
                null
            }
            if (decoded != null) return decoded
        }

        val resolver = context.contentResolver
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        var maxSide = max(bounds.outWidth, bounds.outHeight)
        while (maxSide / sampleSize > MAX_DECODE_SIDE) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val matrix = exifMatrix(orientation)
        if (matrix.isIdentity) return raw
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun exifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
        }
    }

    private fun normalizeSize(bitmap: Bitmap, maxSideLimit: Int, minSideFloor: Int): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= 0) return bitmap
        val scale = when {
            maxSide > maxSideLimit -> maxSideLimit.toFloat() / maxSide.toFloat()
            maxSide < minSideFloor -> (minSideFloor.toFloat() / maxSide.toFloat()).coerceAtMost(2.5f)
            else -> 1f
        }
        if (scale == 1f) return bitmap
        val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun centerCrop(bitmap: Bitmap, fraction: Float): Bitmap {
        val w = (bitmap.width * fraction).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * fraction).roundToInt().coerceAtLeast(1)
        if (w >= bitmap.width && h >= bitmap.height) return bitmap
        val x = ((bitmap.width - w) / 2).coerceAtLeast(0)
        val y = ((bitmap.height - h) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(bitmap, x, y, w, h)
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun applyColorMatrix(bitmap: Bitmap, colorMatrix: ColorMatrix): Bitmap {
        val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(colorMatrix)
        }
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        return out
    }

    private fun highContrastGrayMatrix(): ColorMatrix {
        val gray = ColorMatrix().apply { setSaturation(0f) }
        val contrast = 1.8f
        val shift = (-0.5f * contrast + 0.5f) * 255f
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, shift,
                0f, contrast, 0f, 0f, shift,
                0f, 0f, contrast, 0f, shift,
                0f, 0f, 0f, 1f, 0f
            )
        )
        gray.postConcat(contrastMatrix)
        return gray
    }

    private fun invertMatrix(): ColorMatrix = ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )
}

package com.agentdesk.tools.multimodal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.agentdesk.core.common.di.IoDispatcher
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Offline [DocumentScanProcessor] backed by bundled ML Kit Text Recognition v2
 * (`com.google.mlkit:text-recognition`) and Android [PdfRenderer] for scanned PDFs.
 *
 * Zero cloud dependencies: all OCR and image preprocessing execute strictly on-device.
 */
@Singleton
class MlKitDocumentScanProcessor @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DocumentScanProcessor {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override suspend fun scanDocument(uri: String): ScanResult = withContext(ioDispatcher) {
        val parsedUri = Uri.parse(uri)
        val mimeType = context.contentResolver.getType(parsedUri)?.lowercase().orEmpty()
        val isPdf = mimeType == "application/pdf" || uri.lowercase().endsWith(".pdf")

        if (isPdf) {
            scanPdfPages(parsedUri)
        } else {
            val bitmap = decodeBitmap(parsedUri)
                ?: throw IllegalArgumentException("Unable to decode image from URI: $uri")
            try {
                val text = recognizeBitmap(bitmap)
                val outUri = persistProcessedBitmap(bitmap, "scan")
                ScanResult(
                    pageCount = 1,
                    ocrTextLength = text.length,
                    outputUri = outUri
                )
            } finally {
                bitmap.recycle()
            }
        }
    }

    private suspend fun scanPdfPages(uri: Uri): ScanResult {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("Unable to open PDF descriptor: $uri")
        return pfd.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                val pages = renderer.pageCount
                if (pages <= 0) {
                    return@use ScanResult(pageCount = 0, ocrTextLength = 0, outputUri = null)
                }
                var totalChars = 0
                var firstPageUri: String? = null
                for (i in 0 until pages) {
                    renderer.openPage(i).use { page ->
                        val bitmap = Bitmap.createBitmap(
                            page.width.coerceAtLeast(1),
                            page.height.coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888
                        )
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            totalChars += recognizeBitmap(bitmap).length
                            if (i == 0) {
                                firstPageUri = persistProcessedBitmap(bitmap, "pdf_p0")
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                ScanResult(
                    pageCount = pages,
                    ocrTextLength = totalChars,
                    outputUri = firstPageUri
                )
            }
        }
    }

    override suspend fun preprocessImage(uri: String, mode: PreprocessMode): String = withContext(ioDispatcher) {
        val parsedUri = Uri.parse(uri)
        val src = decodeBitmap(parsedUri)
            ?: throw IllegalArgumentException("Unable to decode image for preprocessing: $uri")
        val processed = when (mode) {
            PreprocessMode.GRAYSCALE -> toGrayscale(src)
            PreprocessMode.BINARY -> toBinary(src)
            PreprocessMode.EDGE -> toEdgeHighlight(src)
        }
        try {
            persistProcessedBitmap(processed, mode.name.lowercase())
        } finally {
            src.recycle()
            if (processed !== src) processed.recycle()
        }
    }

    override suspend fun detectDocumentBounds(uri: String): DocumentBounds = withContext(ioDispatcher) {
        val parsedUri = Uri.parse(uri)
        val bitmap = decodeBitmap(parsedUri)
            ?: throw IllegalArgumentException("Unable to decode image for boundary detection: $uri")
        try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) {
                return@withContext DocumentBounds("0,0", "0,0", "0,0", "0,0", 0f)
            }
            var minX = w
            var minY = h
            var maxX = 0
            var maxY = 0
            val stepX = (w / 64).coerceAtLeast(1)
            val stepY = (h / 64).coerceAtLeast(1)
            var nonBorderSamples = 0
            for (y in 0 until h step stepY) {
                for (x in 0 until w step stepX) {
                    val px = bitmap.getPixel(x, y)
                    val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                    if (lum < 245) {
                        nonBorderSamples++
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (nonBorderSamples == 0) {
                DocumentBounds("0,0", "$w,0", "0,$h", "$w,$h", 0.5f)
            } else {
                DocumentBounds(
                    topLeft = "$minX,$minY",
                    topRight = "$maxX,$minY",
                    bottomLeft = "$minX,$maxY",
                    bottomRight = "$maxX,$maxY",
                    confidence = 0.85f
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val MAX_BITMAP_DIMENSION_PX = 2048
        private const val SCANNED_DOCS_MAX_AGE_MS = 60L * 60L * 1000L // 1 hour
    }

    private fun decodeBitmap(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_BITMAP_DIMENSION_PX)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        if (width > maxDim || height > maxDim) {
            var halfW = width / 2
            var halfH = height / 2
            while ((halfW / inSampleSize) >= maxDim || (halfH / inSampleSize) >= maxDim) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    private suspend fun recognizeBitmap(bitmap: Bitmap): String {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(image).awaitTask()
        return result.text
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { error ->
            if (cont.isActive) cont.resumeWithException(error)
        }
        addOnCanceledListener {
            cont.cancel()
        }
    }

    private fun persistProcessedBitmap(bitmap: Bitmap, tag: String): String {
        val outDir = File(context.cacheDir, "scanned_docs").apply { if (!exists()) mkdirs() }
        pruneStaleScannedDocs(outDir)
        val outFile = File(outDir, "${tag}_${System.currentTimeMillis()}.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        return Uri.fromFile(outFile).toString()
    }

    private fun pruneStaleScannedDocs(outDir: File) {
        try {
            val cutoff = System.currentTimeMillis() - SCANNED_DOCS_MAX_AGE_MS
            outDir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        } catch (_: Exception) {
            // Best-effort cache cleanup
        }
    }

    private fun toGrayscale(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun toBinary(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val px = src.getPixel(x, y)
                val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                out.setPixel(x, y, if (lum >= 128) Color.WHITE else Color.BLACK)
            }
        }
        return out
    }

    private fun toEdgeHighlight(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        for (y in 1 until src.height) {
            for (x in 1 until src.width) {
                val c = src.getPixel(x, y)
                val left = src.getPixel(x - 1, y)
                val top = src.getPixel(x, y - 1)
                val diff = kotlin.math.abs(Color.red(c) - Color.red(left)) +
                    kotlin.math.abs(Color.red(c) - Color.red(top))
                val edge = (diff * 2).coerceIn(0, 255)
                out.setPixel(x, y, Color.rgb(edge, edge, edge))
            }
        }
        return out
    }
}

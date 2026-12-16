package com.agentdesk.tools.multimodal

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local offline document scanning contract and preprocessing interface.
 *
 * This tool is an interface contract — it describes what the scan pipeline
 * accepts and returns without binding to any concrete Android Camera or ML
 * library. The actual heavy lifting (edge detection, dewarping, binarisation,
 * OCR pre-processing) is delegated to [DocumentScanProcessor], which callers
 * supply via constructor injection so it can be swapped or mocked in tests.
 *
 * Zero cloud dependencies — MUST NOT be changed to send pixel data or OCR
 * results to any remote service. All processing happens in the app process.
 *
 * Risk: LOCAL_WRITE, LOW — image bytes stay on-device; no network calls.
 *
 * Supported toolIds:
 *   - scan_document       params: "uri" (required, content:// scoped app URI)
 *   - preprocess_image    params: "uri" (required), "mode" ("grayscale"|"binary"|"edge", default "grayscale")
 *   - detect_document     params: "uri" (required) — edge-based document boundary detection
 */
@Singleton
class DocumentScannerTool @Inject constructor(
    private val processor: DocumentScanProcessor = NoOpDocumentScanProcessor
) : Tool {

    override val definition = ToolDefinition(
        id = "document_scanner",
        name = "Document Scanner",
        description = "Local offline document scanning with edge detection and OCR preprocessing. Zero cloud dependencies.",
        category = ToolCategory.PRODUCTIVITY,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult = when (request.toolId) {
        "scan_document"    -> scanDocument(request.parameters)
        "preprocess_image" -> preprocessImage(request.parameters)
        "detect_document"  -> detectDocument(request.parameters)
        else -> ToolResult.Error(request.toolId, "Unknown document scanner operation: ${request.toolId}")
    }

    // -------------------------------------------------------------------------
    // Scan document — full pipeline
    // -------------------------------------------------------------------------

    private suspend fun scanDocument(params: Map<String, String>): ToolResult {
        val uri = params["uri"]?.trim()
            ?: return ToolResult.Error("scan_document", "Parameter 'uri' is required.")
        validateUri(uri)?.let { return ToolResult.Error("scan_document", it) }

        return try {
            val result = processor.scanDocument(uri)
            ToolResult.Success(
                "scan_document",
                "Document scanned. Pages: ${result.pageCount}, text length: ${result.ocrTextLength} chars.",
                mapOf(
                    "pageCount" to result.pageCount.toString(),
                    "ocrTextLength" to result.ocrTextLength.toString(),
                    "outputUri" to result.outputUri.orEmpty()
                )
            )
        } catch (e: Exception) {
            ToolResult.Error("scan_document", "Scan failed: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Preprocess image
    // -------------------------------------------------------------------------

    private suspend fun preprocessImage(params: Map<String, String>): ToolResult {
        val uri = params["uri"]?.trim()
            ?: return ToolResult.Error("preprocess_image", "Parameter 'uri' is required.")
        validateUri(uri)?.let { return ToolResult.Error("preprocess_image", it) }

        val mode = params["mode"]?.trim()?.lowercase() ?: "grayscale"
        val validModes = setOf("grayscale", "binary", "edge")
        if (mode !in validModes) {
            return ToolResult.Error("preprocess_image", "Invalid mode '$mode'. Use: ${validModes.joinToString("|")}.")
        }

        return try {
            val outputUri = processor.preprocessImage(uri, PreprocessMode.valueOf(mode.uppercase()))
            ToolResult.Success(
                "preprocess_image",
                "Image preprocessed (mode=$mode).",
                mapOf("outputUri" to outputUri)
            )
        } catch (e: Exception) {
            ToolResult.Error("preprocess_image", "Preprocessing failed: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Detect document boundaries
    // -------------------------------------------------------------------------

    private suspend fun detectDocument(params: Map<String, String>): ToolResult {
        val uri = params["uri"]?.trim()
            ?: return ToolResult.Error("detect_document", "Parameter 'uri' is required.")
        validateUri(uri)?.let { return ToolResult.Error("detect_document", it) }

        return try {
            val bounds = processor.detectDocumentBounds(uri)
            ToolResult.Success(
                "detect_document",
                "Document boundary detected: ${bounds.description}",
                mapOf(
                    "topLeft" to bounds.topLeft,
                    "topRight" to bounds.topRight,
                    "bottomLeft" to bounds.bottomLeft,
                    "bottomRight" to bounds.bottomRight,
                    "confidence" to bounds.confidence.toString()
                )
            )
        } catch (e: Exception) {
            ToolResult.Error("detect_document", "Boundary detection failed: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun validateUri(uri: String): String? = when {
        uri.isBlank() -> "URI must not be blank."
        uri.length > MAX_URI_LENGTH -> "URI exceeds maximum length of $MAX_URI_LENGTH."
        uri.contains("http://") || uri.contains("https://") ->
            "Remote URLs are not permitted. Only local URIs."
        !uri.startsWith("content://") && !uri.startsWith("file://") ->
            "Only content:// or file:// URIs are accepted (no remote URLs)."
        !isUriStringSafe(uri) ->
            "Unsafe URI rejected (file://, traversal, or private storage access is blocked)."
        else -> null
    }

    private fun isUriStringSafe(uriString: String): Boolean {
        if (uriString.contains("\u0000") || uriString.contains("%00")) return false
        val scheme = uriString.substringBefore(":", "").lowercase()
        val path = uriString.substringAfter("://", "")
        if (scheme == "file" || scheme.startsWith("file") || path.startsWith("file:", ignoreCase = true)) {
            return false
        }
        var decoded = path.replace('\\', '/')
        repeat(3) {
            val next = try {
                java.net.URLDecoder.decode(decoded, "UTF-8").replace('\\', '/')
            } catch (_: Exception) {
                decoded
            }
            if (next.contains("\u0000")) return false
            if (next == decoded) return@repeat
            decoded = next
        }
        for (p in listOf(path, decoded)) {
            val normalized = p.replace('\\', '/').lowercase()
            if (normalized.contains("..") ||
                normalized.contains("/data/data/") ||
                normalized.contains("/data/user/") ||
                normalized.contains("/databases") ||
                normalized.contains("/shared_prefs") ||
                normalized.contains("/app_webview") ||
                normalized.contains("/no_backup")
            ) {
                return false
            }
        }
        return true
    }

    companion object {
        private const val MAX_URI_LENGTH = 2048
    }
}

// =============================================================================
// Supporting contract types (pure data, no Android dependencies)
// =============================================================================

/** Processing mode for image preprocessing. */
enum class PreprocessMode { GRAYSCALE, BINARY, EDGE }

/** Result of a full document scan pipeline. */
data class ScanResult(
    /** Number of pages (or image frames) processed. */
    val pageCount: Int,
    /** Total character count of OCR text extracted (0 if OCR not run). */
    val ocrTextLength: Int,
    /** Content URI of the processed output image, or null if not persisted. */
    val outputUri: String?
)

/** Detected document boundary quadrilateral (corner coordinates as "x,y" strings). */
data class DocumentBounds(
    val topLeft: String,
    val topRight: String,
    val bottomLeft: String,
    val bottomRight: String,
    /** Confidence score [0.0, 1.0]. */
    val confidence: Float
) {
    val description: String get() =
        "TL=$topLeft TR=$topRight BL=$bottomLeft BR=$bottomRight (confidence=${String.format(java.util.Locale.US, "%.2f", confidence)})"
}

/**
 * Contract for the actual image processing implementation.
 * Implementations must be purely on-device — no network calls permitted.
 */
interface DocumentScanProcessor {
    /** Run the full scan pipeline on [uri] and return a [ScanResult]. */
    suspend fun scanDocument(uri: String): ScanResult

    /** Apply [mode] preprocessing to the image at [uri] and return the output content URI. */
    suspend fun preprocessImage(uri: String, mode: PreprocessMode): String

    /** Detect document boundaries in the image at [uri] and return [DocumentBounds]. */
    suspend fun detectDocumentBounds(uri: String): DocumentBounds
}

/**
 * No-op implementation used when no real processor is injected (e.g. in unit tests
 * or when the feature is not yet fully implemented).
 *
 * Returns safe, deterministic placeholder results without touching disk or network.
 */
object NoOpDocumentScanProcessor : DocumentScanProcessor {
    override suspend fun scanDocument(uri: String) = ScanResult(pageCount = 1, ocrTextLength = 0, outputUri = null)
    override suspend fun preprocessImage(uri: String, mode: PreprocessMode) = uri
    override suspend fun detectDocumentBounds(uri: String) = DocumentBounds(
        topLeft = "0,0", topRight = "100,0",
        bottomLeft = "0,100", bottomRight = "100,100",
        confidence = 0f
    )
}

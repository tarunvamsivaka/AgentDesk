package com.agentdesk.knowledge.parser

import kotlin.math.abs

internal data class PdfTextFragment(
    val x: Float,
    val y: Float,
    val text: String,
    val lineBreak: Boolean = false
)

/**
 * Spatial layout sorter that detects multi-column PDF text regions and orders fragments
 * top-to-bottom within each column to preserve natural reading order.
 */
internal object PdfColumnLayoutSorter {

    private const val MIN_MULTI_COLUMN_WIDTH_PT = 150f
    private const val LEFT_CLUSTER_RATIO = 0.4f
    private const val RIGHT_CLUSTER_RATIO = 0.6f
    private const val LINE_HEIGHT_BUCKET_PT = 6f
    private const val NEWLINE_DELTA_Y_PT = 8f

    fun orderFragments(fragments: List<PdfTextFragment>): String {
        if (fragments.isEmpty()) return ""

        val minX = fragments.minOf { it.x }
        val maxX = fragments.maxOf { it.x }
        val width = maxX - minX

        // Multi-column detection: fragments span > 150pt with distinct left and right clusters
        val isMultiColumn = width > MIN_MULTI_COLUMN_WIDTH_PT &&
            fragments.any { it.x < minX + width * LEFT_CLUSTER_RATIO } &&
            fragments.any { it.x > minX + width * RIGHT_CLUSTER_RATIO }

        val sortedFragments = if (isMultiColumn) {
            val midX = minX + width * 0.5f
            fragments.sortedWith(
                compareBy<PdfTextFragment> { if (it.x < midX) 0 else 1 }
                    .thenByDescending { Math.round(it.y / LINE_HEIGHT_BUCKET_PT) * 6 }
                    .thenBy { it.x }
            )
        } else {
            fragments.sortedWith(
                compareByDescending<PdfTextFragment> { Math.round(it.y / LINE_HEIGHT_BUCKET_PT) * 6 }
                    .thenBy { it.x }
            )
        }

        val out = StringBuilder()
        var lastY = Float.NaN

        for (frag in sortedFragments) {
            if (!lastY.isNaN() && abs(lastY - frag.y) > NEWLINE_DELTA_Y_PT) {
                if (out.isNotEmpty() && !out.endsWith("\n")) {
                    out.append("\n")
                }
            } else if (out.isNotEmpty() && !out.endsWith(" ") && !out.endsWith("\n")) {
                out.append(" ")
            }
            out.append(frag.text)
            lastY = frag.y
        }

        return out.toString().trim()
    }
}

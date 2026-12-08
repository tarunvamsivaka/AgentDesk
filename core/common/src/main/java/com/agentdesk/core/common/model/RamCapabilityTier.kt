package com.agentdesk.core.common.model

/**
 * 4-tier physical RAM capability classification for AgentDesk v3.0.
 *
 * - [TIER_4GB_LITE]: `<= 4.5 GB` physical RAM — 0.5B INT4 (`<= 450 MB`), no UI automation
 * - [TIER_6GB_MODEST]: `4.5–6.5 GB` physical RAM — 1B–1.5B INT4 (`<= 1.1 GB`), up to 4 UI steps
 * - [TIER_8GB_EXPANDED]: `6.5–10 GB` physical RAM — 2B–3B INT4 (`<= 2.2 GB`) or AICore, up to 8 UI steps
 * - [TIER_12GB_PLUS_SUPER]: `>= 10 GB` physical RAM (12/16/24 GB phones) — 3B–8B INT4, concurrent embedding, up to 15 UI steps
 */
enum class RamCapabilityTier {
    TIER_4GB_LITE,
    TIER_6GB_MODEST,
    TIER_8GB_EXPANDED,
    TIER_12GB_PLUS_SUPER
}

/**
 * Concrete runtime budget and feature capability profile derived from [RamCapabilityTier].
 */
data class RamCapabilityProfile(
    val tier: RamCapabilityTier,
    val displayName: String,
    val recommendedModelLabel: String,
    val maxModelSizeMb: Int,
    val maxContextTokens: Int,
    val maxStepsPerTask: Int,
    val idleUnloadMs: Long,
    val allowUiAutomation: Boolean,
    val maxUiSteps: Int,
    val allowConcurrentEmbedding: Boolean,
    val allowOfflineOcr: Boolean
) {
    /**
     * Human-readable list of capabilities unlocked at this tier for display in Health UI.
     */
    fun unlockedCapabilities(): List<String> = buildList {
        add("Model Budget: $recommendedModelLabel")
        add("Context Window: $maxContextTokens tokens")
        add("Max Task Steps: $maxStepsPerTask")
        add("SLM Idle Unload: ${idleUnloadMs / 1000}s")
        if (allowUiAutomation) {
            add("UI Automation (max $maxUiSteps steps)")
        }
        if (allowOfflineOcr) {
            add("Offline ML Kit OCR")
        }
        if (allowConcurrentEmbedding) {
            add("Concurrent SLM + LiteRT Embeddings")
        }
    }

    companion object {
        const val TIER_4GB_MAX_MB = 4608L // 4.5 GB
        const val TIER_6GB_MAX_MB = 6656L // 6.5 GB
        const val TIER_8GB_MAX_MB = 10240L // 10.0 GB

        fun classifyRamMb(totalRamMb: Long): RamCapabilityTier = when {
            totalRamMb <= TIER_4GB_MAX_MB -> RamCapabilityTier.TIER_4GB_LITE
            totalRamMb <= TIER_6GB_MAX_MB -> RamCapabilityTier.TIER_6GB_MODEST
            totalRamMb < TIER_8GB_MAX_MB -> RamCapabilityTier.TIER_8GB_EXPANDED
            else -> RamCapabilityTier.TIER_12GB_PLUS_SUPER
        }

        fun forTier(tier: RamCapabilityTier): RamCapabilityProfile = when (tier) {
            RamCapabilityTier.TIER_4GB_LITE -> RamCapabilityProfile(
                tier = RamCapabilityTier.TIER_4GB_LITE,
                displayName = "4 GB Lite",
                recommendedModelLabel = "0.5B INT4 (<= 450 MB)",
                maxModelSizeMb = 450,
                maxContextTokens = 1024,
                maxStepsPerTask = 2,
                idleUnloadMs = 30_000L,
                allowUiAutomation = false,
                maxUiSteps = 0,
                allowConcurrentEmbedding = false,
                allowOfflineOcr = false
            )
            RamCapabilityTier.TIER_6GB_MODEST -> RamCapabilityProfile(
                tier = RamCapabilityTier.TIER_6GB_MODEST,
                displayName = "6 GB Modest",
                recommendedModelLabel = "1B–1.5B INT4 (<= 1.1 GB)",
                maxModelSizeMb = 1126,
                maxContextTokens = 2048,
                maxStepsPerTask = 4,
                idleUnloadMs = 60_000L,
                allowUiAutomation = true,
                maxUiSteps = 4,
                allowConcurrentEmbedding = false,
                allowOfflineOcr = true
            )
            RamCapabilityTier.TIER_8GB_EXPANDED -> RamCapabilityProfile(
                tier = RamCapabilityTier.TIER_8GB_EXPANDED,
                displayName = "8 GB Expanded",
                recommendedModelLabel = "2B–3B INT4 (<= 2.2 GB) or AICore",
                maxModelSizeMb = 2252,
                maxContextTokens = 4096,
                maxStepsPerTask = 8,
                idleUnloadMs = 120_000L,
                allowUiAutomation = true,
                maxUiSteps = 8,
                allowConcurrentEmbedding = false,
                allowOfflineOcr = true
            )
            RamCapabilityTier.TIER_12GB_PLUS_SUPER -> RamCapabilityProfile(
                tier = RamCapabilityTier.TIER_12GB_PLUS_SUPER,
                displayName = "12 GB+ Super",
                recommendedModelLabel = "3B–8B INT4",
                maxModelSizeMb = 4096,
                maxContextTokens = 8192,
                maxStepsPerTask = 15,
                idleUnloadMs = 180_000L,
                allowUiAutomation = true,
                maxUiSteps = 15,
                allowConcurrentEmbedding = true,
                allowOfflineOcr = true
            )
        }

        fun forRamMb(totalRamMb: Long): RamCapabilityProfile = forTier(classifyRamMb(totalRamMb))
    }
}

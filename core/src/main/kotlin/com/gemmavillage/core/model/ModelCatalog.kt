package com.gemmavillage.core.model

/** Model families on the shelf. One loader serves every family. */
enum class ModelFamily(val label: String) {
    GEMMA("Gemma"),
    QWEN("Qwen"),
    LLAMA("Llama"),
    OTHER("Other"),
}

/** Official builds and abliterated builds are both first-class shelf entries. */
enum class ModelVariant(val label: String) {
    OFFICIAL("Official"),
    ABLITERATED("Abliterated"),
    OTHER("Other"),
}

enum class NativeToolSupport(val label: String) {
    YES("Native tools"),
    NO("Text format only"),
    UNKNOWN("Not yet checked"),
}

enum class BackendKind(val label: String) {
    GOOGLE_TENSOR("Google Tensor"),
    GPU("GPU"),
    CPU("CPU"),
}

/**
 * One pinned model file.
 *
 * Every entry, whatever its family or variant, carries the same trust data: pinned commit, byte
 * size, SHA-256, licence, and capability notes. The app never downloads from a moving branch.
 */
data class ModelEntry(
    val id: String,
    val displayName: String,
    val family: ModelFamily,
    val variant: ModelVariant,
    val repo: String,
    val commit: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val licenseName: String,
    val licenseUrl: String,
    val gated: Boolean,
    val importOnly: Boolean,
    val nativeTools: NativeToolSupport,
    val backends: List<BackendKind>,
    val contextTokens: Int,
    val quantization: String,
    val note: String,
    /**
     * Live worlds ask for thinking where the model supports it, with a fixed token budget
     * ([com.gemmavillage.core.turn.TurnPolicy.LIVE_THINKING_BUDGET_TOKENS]). LiteRT-LM counts
     * thinking tokens and the final reply against the same output-token cap, so the cap leaves
     * room for the tool call. The text goes only to the observer.
     */
    val liveThinking: Boolean = false,
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9._-]*"))) { "Bad model id: $id" }
        require(repo.count { it == '/' } == 1 && repo.none { it.isWhitespace() }) { "Bad repo: $repo" }
        require(commit.matches(Regex("[0-9a-f]{40}"))) { "Commit must be a 40-char lowercase SHA for $id" }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "SHA-256 must be 64 lowercase hex chars for $id" }
        require(fileName.endsWith(".litertlm") && fileName.none { it == '/' }) { "Bad file name: $fileName" }
        require(sizeBytes > 0) { "Size must be positive for $id" }
        require(backends.isNotEmpty()) { "No backends listed for $id" }
        require(contextTokens > 0) { "Context must be positive for $id" }
    }

    /** Direct resolve URL at the pinned commit, never at main. */
    val downloadUrl: String get() = "https://huggingface.co/$repo/resolve/$commit/$fileName"

    val pageUrl: String get() = "https://huggingface.co/$repo"

    val isAbliterated: Boolean get() = variant == ModelVariant.ABLITERATED

    /** File name under the app-private models directory. */
    val storageName: String get() = "models/$id.litertlm"
}

/**
 * Pinned shelf catalog, checked against the Hugging Face API on 2026-12-24.
 * Sizes and SHA-256 values are for the files at the listed commits, not at latest main.
 */
object ModelCatalog {
    /** Baseline for live worlds on the Galaxy S24 after the Phase 0 bench. */
    const val DEFAULT_MODEL_ID = "gemma4-e2b-abliterated"

    private const val APACHE_2 = "Apache-2.0"
    private const val APACHE_2_URL = "https://www.apache.org/licenses/LICENSE-2.0"
    private const val LLAMA_3_2 = "Llama 3.2 Community Licence"
    private const val LLAMA_3_2_URL = "https://huggingface.co/litert-community/Llama-3.2-1B/blob/fd0e16d32f23ffc87473750e294fef8d8bf081e1/LICENSE.txt"

    private const val GEMMA_E2B_REPO = "litert-community/gemma-4-E2B-it-litert-lm"
    private const val GEMMA_E2B_COMMIT = "c6a1202a829ddd234650c1adaebfa7215c935c8b"
    private const val GEMMA_E4B_REPO = "litert-community/gemma-4-E4B-it-litert-lm"
    private const val GEMMA_E4B_COMMIT = "b36a48015f01c40eb6f973fc4dd3b7e67d1f734e"

    val entries: List<ModelEntry> = listOf(
        ModelEntry(
            id = "gemma4-e2b-g5",
            displayName = "Gemma 4 E2B IT — Tensor G5",
            family = ModelFamily.GEMMA,
            variant = ModelVariant.OFFICIAL,
            repo = GEMMA_E2B_REPO,
            commit = GEMMA_E2B_COMMIT,
            fileName = "gemma-4-E2B-it_Google_Tensor_G5.litertlm",
            sizeBytes = 3_206_299_658L,
            sha256 = "72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GOOGLE_TENSOR, BackendKind.CPU),
            contextTokens = 32_768,
            quantization = "Google Tensor build (INT4 per model card)",
            note = "Kept in the catalog for Google Tensor G5 phones; not a candidate on the Galaxy S24.",
            liveThinking = true,
        ),
        ModelEntry(
            id = "gemma4-e2b",
            displayName = "Gemma 4 E2B IT",
            family = ModelFamily.GEMMA,
            variant = ModelVariant.OFFICIAL,
            repo = GEMMA_E2B_REPO,
            commit = GEMMA_E2B_COMMIT,
            fileName = "gemma-4-E2B-it.litertlm",
            sizeBytes = 2_481_831_936L,
            sha256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 32_768,
            quantization = "INT4 per model card",
            note = "Generic GPU/CPU build. Bench on the S24: 92.9% valid first actions. Fallback baseline.",
            liveThinking = true,
        ),
        ModelEntry(
            id = "gemma4-e4b",
            displayName = "Gemma 4 E4B IT",
            family = ModelFamily.GEMMA,
            variant = ModelVariant.OFFICIAL,
            repo = GEMMA_E4B_REPO,
            commit = GEMMA_E4B_COMMIT,
            fileName = "gemma-4-E4B-it.litertlm",
            sizeBytes = 3_486_040_064L,
            sha256 = "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 32_768,
            quantization = "INT4 per model card",
            note = "Larger official model. Stretch experiment only on the Galaxy S24 (bench: thermal severe).",
            liveThinking = true,
        ),
        ModelEntry(
            id = "gemma4-e2b-abliterated",
            displayName = "Gemma 4 E2B IT — Abliterated",
            family = ModelFamily.GEMMA,
            variant = ModelVariant.ABLITERATED,
            repo = "csabag76/gemma-4-E2B-it-abliterated-litert-lm",
            commit = "6e6d6e68ab2ff9873e01d69d6c3421658fb4c840",
            fileName = "gemma-4-E2B-it-abliterated.litertlm",
            sizeBytes = 2_588_147_712L,
            sha256 = "0ebc29dcd1533a46a84b0078656ffa7010eaa07282fd2b0b6586556373409fd9",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 32_768,
            quantization = "INT4 text weights, in-place abliteration",
            note = "Baseline for live worlds on the Galaxy S24 (bench: 90.5% valid first actions, about 1 s turns, thermal light). First-class entry.",
            liveThinking = true,
        ),
        ModelEntry(
            id = "gemma4-e4b-abliterated",
            displayName = "Gemma 4 E4B IT — Abliterated",
            family = ModelFamily.GEMMA,
            variant = ModelVariant.ABLITERATED,
            repo = "olekk/gemma-4-E4B-it-abliterated-litert-lm",
            commit = "a4eecccd3b0ba1777660180cda60a396eedcb8aa",
            fileName = "gemma-4-E4B-it-abliterated.litertlm",
            sizeBytes = 3_659_530_240L,
            sha256 = "f5a6625e0368e853743c91b39fa6ac6a8add1fc4825b18f98f518966610f2a88",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 32_768,
            quantization = "INT4/INT8 mobile mix with MTP",
            note = "Refusal-reduced larger build. Stretch experiment only on the Galaxy S24. First-class entry.",
            liveThinking = true,
        ),
        ModelEntry(
            id = "qwen3-1.7b",
            displayName = "Qwen3 1.7B — INT4",
            family = ModelFamily.QWEN,
            variant = ModelVariant.OTHER,
            repo = "litert-community/Qwen3-1.7B",
            commit = "3e71fdc616e563401dead2e0992fbf39c79390f6",
            fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 977_184_032L,
            sha256 = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
            licenseName = APACHE_2,
            licenseUrl = "https://huggingface.co/Qwen/Qwen3-1.7B/blob/main/LICENSE",
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.YES,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 4_096,
            quantization = "INT4 (block 32), FP32 activations",
            note = "Non-Gemma comparison; cross-family comparison waits for 1.7B-class results. Official qwen3 tool parsing. Runtime thinking is disabled for every turn.",
        ),
        ModelEntry(
            id = "qwen3-0.6b",
            displayName = "Qwen3 0.6B — INT4",
            family = ModelFamily.QWEN,
            variant = ModelVariant.OTHER,
            repo = "litert-community/Qwen3-0.6B",
            commit = "8d42ab5f1db14cad987fac57aeb17d070f9e180d",
            fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 343_490_560L,
            sha256 = "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
            licenseName = APACHE_2,
            licenseUrl = APACHE_2_URL,
            gated = false,
            importOnly = false,
            nativeTools = NativeToolSupport.UNKNOWN,
            backends = listOf(BackendKind.GPU, BackendKind.CPU),
            contextTokens = 4_096,
            quantization = "INT4 (block 32), FP32 activations",
            note = "Smallest entry. Too small for the tool format in bench; kept for the shelf only.",
        ),
        ModelEntry(
            id = "llama3.2-1b",
            displayName = "Llama 3.2 1B — INT4",
            family = ModelFamily.LLAMA,
            variant = ModelVariant.OTHER,
            repo = "litert-community/Llama-3.2-1B",
            commit = "fd0e16d32f23ffc87473750e294fef8d8bf081e1",
            fileName = "llama3_2_1b_mixed_int4_gpu.litertlm",
            sizeBytes = 963_903_488L,
            sha256 = "c6f21c5304c40f45b69e5bfb15bb45acbaad7938e941d25a0a391aef0ec6ac27",
            licenseName = LLAMA_3_2,
            licenseUrl = LLAMA_3_2_URL,
            gated = true,
            importOnly = true,
            nativeTools = NativeToolSupport.UNKNOWN,
            backends = listOf(BackendKind.CPU),
            contextTokens = 2_048,
            quantization = "TorchAO mixed INT4, float KV",
            note = "Licence-gated. Accept the Meta licence, download the pinned file from Hugging Face, then import it here. No token is stored.",
        ),
    )

    private val byId: Map<String, ModelEntry> = entries.associateBy { it.id }

    fun byId(id: String): ModelEntry? = byId[id]

    fun require(id: String): ModelEntry = byId[id] ?: error("Unknown model id: $id")

    fun abliteratedEntries(): List<ModelEntry> = entries.filter { it.variant == ModelVariant.ABLITERATED }

    fun nonGemmaEntries(): List<ModelEntry> = entries.filter { it.family != ModelFamily.GEMMA }
}

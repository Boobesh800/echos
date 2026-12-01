package com.example.model

enum class ModelType {
    STT,
    LLM
}

data class CatalogModel(
    val id: String,
    val name: String,
    val family: String,
    val type: ModelType,
    val quantization: String,
    val approxSizeLabel: String,
    val approxSizeBytes: Long,
    val minRamLabel: String,
    val downloadUrl: String,
    val fileName: String,
    val description: String,
    val languageTag: String = "English",
    val isRecommended: Boolean = false,
    val requiresAuthToken: Boolean = false
)

object ModelCatalog {

    val sttModels: List<CatalogModel> = listOf(
        CatalogModel(
            id = "vosk-en-us-lgraph",
            name = "Vosk Accurate English v0.22 (LGraph)",
            family = "Vosk Kaldi LGraph",
            type = ModelType.STT,
            quantization = "Dynamic Graph",
            approxSizeLabel = "128 MB",
            approxSizeBytes = 134_217_728L,
            minRamLabel = "600 MB RAM",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-en-us-0.22-lgraph.zip",
            fileName = "vosk-model-en-us-0.22-lgraph.zip",
            description = "Recommended offline English ear with dynamic graph for significantly higher word accuracy in background & screen-off mode.",
            languageTag = "US / Global English",
            isRecommended = true
        ),
        CatalogModel(
            id = "vosk-en-in-small",
            name = "Vosk Indian English v0.4 (Small)",
            family = "Vosk Kaldi (en-IN)",
            type = ModelType.STT,
            quantization = "INT8 Acoustic",
            approxSizeLabel = "36 MB",
            approxSizeBytes = 37_748_736L,
            minRamLabel = "300 MB RAM",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip",
            fileName = "vosk-model-small-en-in-0.4.zip",
            description = "Lightweight offline speech ear specifically trained for Indian English pronunciation & fast mobile response.",
            languageTag = "Indian English",
            isRecommended = true
        ),
        CatalogModel(
            id = "vosk-en-us-small",
            name = "Vosk Small English v0.15",
            family = "Vosk Kaldi",
            type = ModelType.STT,
            quantization = "INT8 Acoustic",
            approxSizeLabel = "40 MB",
            approxSizeBytes = 41_205_760L,
            minRamLabel = "300 MB RAM",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
            fileName = "vosk-model-small-en-us-0.15.zip",
            description = "Ultra-compact offline US English ear for entry-level devices and minimal storage footprint.",
            languageTag = "US English",
            isRecommended = false
        ),
        CatalogModel(
            id = "vosk-en-in-large",
            name = "Vosk High-Accuracy Indian English v0.5",
            family = "Vosk Kaldi Large (en-IN)",
            type = ModelType.STT,
            quantization = "Full Vocabulary",
            approxSizeLabel = "1.0 GB",
            approxSizeBytes = 1_048_576_000L,
            minRamLabel = "3.0 GB RAM",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-en-in-0.5.zip",
            fileName = "vosk-model-en-in-0.5.zip",
            description = "Full-vocabulary offline Indian English speech model for maximum transcription accuracy on higher-RAM phones.",
            languageTag = "Indian English (Pro)",
            isRecommended = false
        ),
        CatalogModel(
            id = "vosk-en-us-large",
            name = "Vosk High-Accuracy US English v0.22",
            family = "Vosk Kaldi Large",
            type = ModelType.STT,
            quantization = "Full Vocabulary",
            approxSizeLabel = "1.8 GB",
            approxSizeBytes = 1_932_735_283L,
            minRamLabel = "3.5 GB RAM",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-en-us-0.22.zip",
            fileName = "vosk-model-en-us-0.22.zip",
            description = "Studio-grade full-vocabulary US English offline speech model for phones with 6+ GB device RAM.",
            languageTag = "US English (Pro)",
            isRecommended = false
        )
    )

    val llmModels: List<CatalogModel> = listOf(
        CatalogModel(
            id = "qwen25-05b-q8",
            name = "Qwen2.5 0.5B Instruct",
            family = "Qwen",
            type = ModelType.LLM,
            quantization = "Q8_EKV1280",
            approxSizeLabel = "550 MB",
            approxSizeBytes = 576_716_800L,
            minRamLabel = "1.5 GB RAM",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            fileName = "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            description = "Best compact low-GB offline model for fast voice-to-voice Q&A, explanations, and daily tasks.",
            languageTag = "English",
            isRecommended = true
        ),
        CatalogModel(
            id = "qwen25-15b-q8",
            name = "Qwen2.5 1.5B Instruct",
            family = "Qwen",
            type = ModelType.LLM,
            quantization = "Q8_EKV1280",
            approxSizeLabel = "1.6 GB",
            approxSizeBytes = 1_717_986_918L,
            minRamLabel = "3.0 GB RAM",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            description = "Strongest low-GB offline model under 2 GB for deeper reasoning and detailed spoken answers.",
            languageTag = "English",
            isRecommended = false
        ),
        CatalogModel(
            id = "smollm-135m-q8",
            name = "SmolLM 135M Instruct",
            family = "SmolLM",
            type = ModelType.LLM,
            quantization = "Q8_EKV1280",
            approxSizeLabel = "167 MB",
            approxSizeBytes = 175_112_192L,
            minRamLabel = "750 MB RAM",
            downloadUrl = "https://huggingface.co/litert-community/SmolLM-135M-Instruct/resolve/main/SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task",
            fileName = "SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task",
            description = "Ultra-lightweight model for entry-level phones and fastest voice turnaround.",
            languageTag = "English",
            isRecommended = false
        ),
        CatalogModel(
            id = "gemma3-1b-q4",
            name = "Gemma 3 1B IT",
            family = "Gemma",
            type = ModelType.LLM,
            quantization = "Q4_EKV2048",
            approxSizeLabel = "580 MB",
            approxSizeBytes = 608_174_080L,
            minRamLabel = "2.0 GB RAM",
            downloadUrl = "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task",
            fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task",
            description = "4-bit quantized Gemma 3 1B. Requires accepting Gemma license and pasting an HF token.",
            languageTag = "English",
            isRecommended = false,
            requiresAuthToken = true
        )
    )

    val allCatalogModels: List<CatalogModel> = sttModels + llmModels

    fun findById(id: String): CatalogModel? = allCatalogModels.firstOrNull { it.id == id }
}

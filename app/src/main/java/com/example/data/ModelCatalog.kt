package com.example.data

import com.example.phonon.LanguageCatalog

data class RemoteModelSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val languages: List<String>,
    val approxSizeMb: Int,
    val license: String,
    val isGated: Boolean,
    val isFeatured: Boolean = false,
) {
    val huggingFaceUrl: String get() = "https://huggingface.co/$id"
}

data class CatalogVoiceEntry(
    val name: String,
    val filename: String,
    val voiceId: String?,
    val language: String?,
    val locale: String?,
    val description: String?,
)

object ModelCatalog {
    const val DEFAULT_MODEL_ID = "gradium/phonon-40m-pl"
    const val VOICE_CATALOG_REPO = "gradium/phonon-voices"
    const val VOICE_CATALOG_URL = "https://huggingface.co/$VOICE_CATALOG_REPO/resolve/main/voices.jsonl"

    val REQUIRED_DOWNLOAD_FILES = listOf(
        "config.json",
        "tokenizer.json",
        "model.q8.gguf",
        "default-voice.safetensors",
    )

    val CURATED_MODELS: List<RemoteModelSpec> = buildList {
        add(
            RemoteModelSpec(
                id = "gradium/phonon-40m-pl",
                title = "Phonon 40M Polski",
                subtitle = "Najnowszy model dla języka polskiego z ulepszonym normalizatorem",
                languages = listOf("pl"),
                approxSizeMb = 82,
                license = "CC BY-NC 4.0",
                isGated = true,
                isFeatured = true,
            ),
        )
        add(
            RemoteModelSpec(
                id = "gradium/phonon-40m-multilingual",
                title = "Phonon 40M Wielojęzyczny",
                subtitle = "Jeden model dla en, fr, de, es, pt",
                languages = listOf("en", "fr", "de", "es", "pt"),
                approxSizeMb = 85,
                license = "CC BY-NC 4.0",
                isGated = true,
            ),
        )
        add(
            RemoteModelSpec(
                id = "gradium/phonon-31m-en",
                title = "Phonon 31M English (Public)",
                subtitle = "Model otwarty bez wymaganego tokena HF",
                languages = listOf("en"),
                approxSizeMb = 70,
                license = "Apache 2.0",
                isGated = false,
            ),
        )
        LanguageCatalog.ALL
            .filter { it.iso1 != "pl" }
            .forEach { lang ->
                add(
                    RemoteModelSpec(
                        id = "gradium/phonon-40m-${lang.iso1}",
                        title = "Phonon 40M ${lang.polishName}",
                        subtitle = "${lang.nativeName} (${lang.iso1} / ${lang.iso3T})",
                        languages = listOf(lang.iso1),
                        approxSizeMb = 82,
                        license = "CC BY-NC 4.0",
                        isGated = true,
                    ),
                )
            }
    }

    fun findSpec(modelId: String): RemoteModelSpec? =
        CURATED_MODELS.firstOrNull { it.id == modelId }
}

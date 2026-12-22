package com.screen.classifier.classifier

import java.io.File

data class ModelConfig(
    val modelId: String = DEFAULT_MODEL_ID,
    val entailmentId: Int = DEFAULT_ENTAILMENT_ID,
    val neutralId: Int = DEFAULT_NEUTRAL_ID,
    val contradictionId: Int = DEFAULT_CONTRADICTION_ID,
    val maxLength: Int = DEFAULT_MAX_LENGTH,
    val clsTokenId: Int? = null,
    val sepTokenId: Int? = null,
    val padTokenId: Int? = null,
    val unkTokenId: Int? = null,
) {
    companion object {
        const val DEFAULT_MODEL_ID = "MoritzLaurer/mDeBERTa-v3-base-mnli-xnli"
        const val DEFAULT_ENTAILMENT_ID = 0
        const val DEFAULT_NEUTRAL_ID = 1
        const val DEFAULT_CONTRADICTION_ID = 2
        const val DEFAULT_MAX_LENGTH = 512

        private val STRING_FIELD_REGEX = Regex(""""([^"]+)"\s*:\s*"((?:\\.|[^"\\])*)"""")
        private val NUMBER_FIELD_REGEX = Regex(""""([^"]+)"\s*:\s*(-?\d+)""")

        fun fromFileOrDefault(file: File?): ModelConfig {
            if (file == null || !file.exists() || !file.isFile) {
                return ModelConfig()
            }
            return fromJson(file.readText(Charsets.UTF_8))
        }

        fun fromJson(json: String): ModelConfig {
            val strings = HashMap<String, String>()
            for (match in STRING_FIELD_REGEX.findAll(json)) {
                strings[match.groupValues[1]] = match.groupValues[2]
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }

            val ints = HashMap<String, Int>()
            for (match in NUMBER_FIELD_REGEX.findAll(json)) {
                match.groupValues[2].toIntOrNull()?.let { value ->
                    ints[match.groupValues[1]] = value
                }
            }

            return ModelConfig(
                modelId = strings["model_id"] ?: DEFAULT_MODEL_ID,
                entailmentId = ints["entailment_id"] ?: DEFAULT_ENTAILMENT_ID,
                neutralId = ints["neutral_id"] ?: DEFAULT_NEUTRAL_ID,
                contradictionId = ints["contradiction_id"] ?: DEFAULT_CONTRADICTION_ID,
                maxLength = (ints["max_length"] ?: DEFAULT_MAX_LENGTH).coerceAtLeast(16),
                clsTokenId = ints["cls_token_id"],
                sepTokenId = ints["sep_token_id"],
                padTokenId = ints["pad_token_id"],
                unkTokenId = ints["unk_token_id"],
            )
        }
    }
}

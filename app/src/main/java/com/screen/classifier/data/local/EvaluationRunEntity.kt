package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationRun

@Entity(
    tableName = "evaluation_runs",
    foreignKeys = [
        ForeignKey(
            entity = EvaluationDatasetEntity::class,
            parentColumns = ["id"],
            childColumns = ["dataset_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["dataset_id"]),
        Index(value = ["dataset_id", "created_at_millis"]),
    ],
)
data class EvaluationRunEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "dataset_id")
    val datasetId: Long,
    @ColumnInfo(name = "backend_type")
    val backendType: String,
    @ColumnInfo(name = "model_name")
    val modelName: String,
    @ColumnInfo(name = "candidate_labels")
    val candidateLabels: String,
    @ColumnInfo(name = "hypothesis_template")
    val hypothesisTemplate: String?,
    @ColumnInfo(name = "prompt_id")
    val promptId: Long?,
    @ColumnInfo(name = "prompt_name")
    val promptName: String?,
    @ColumnInfo(name = "prompt_instructions")
    val promptInstructions: String?,
    @ColumnInfo(name = "prompt_classes_encoded")
    val promptClassesEncoded: String,
    @ColumnInfo(name = "negative_class_label")
    val negativeClassLabel: String?,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "processed_units")
    val processedUnits: Int,
    @ColumnInfo(name = "total_units")
    val totalUnits: Int,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "completed_at_millis")
    val completedAtMillis: Long?,
    @ColumnInfo(name = "last_error")
    val lastError: String?,
) {
    fun toDomain(): EvaluationRun = EvaluationRun(
        id = id,
        datasetId = datasetId,
        backendType = ClassifierBackendType.fromStorageValue(backendType),
        modelName = modelName,
        candidateLabels = LabelListCodec.decode(candidateLabels),
        hypothesisTemplate = hypothesisTemplate,
        promptId = promptId,
        promptName = promptName,
        promptInstructions = promptInstructions,
        promptClasses = PromptClassListCodec.decode(promptClassesEncoded),
        negativeClassLabel = negativeClassLabel,
        status = EvaluationClassificationStatus.fromStorageValue(status),
        processedUnits = processedUnits,
        totalUnits = totalUnits,
        createdAtMillis = createdAtMillis,
        completedAtMillis = completedAtMillis,
        lastError = lastError,
    )
}

internal object PromptClassListCodec {
    private const val RECORD_DELIMITER = "\u001E"
    private const val FIELD_DELIMITER = "\u001F"

    fun encode(classes: List<ClassificationPromptClass>): String =
        classes.joinToString(RECORD_DELIMITER) { entry ->
            "${entry.label.trim()}$FIELD_DELIMITER${entry.code.trim()}"
        }

    fun decode(encoded: String): List<ClassificationPromptClass> {
        if (encoded.isEmpty()) return emptyList()
        return encoded.split(RECORD_DELIMITER).mapNotNull { record ->
            val parts = record.split(FIELD_DELIMITER)
            if (parts.size < 2) {
                null
            } else {
                val label = parts[0].trim()
                val code = parts[1].trim()
                if (label.isEmpty() || code.isEmpty()) {
                    null
                } else {
                    ClassificationPromptClass(label = label, code = code)
                }
            }
        }
    }
}

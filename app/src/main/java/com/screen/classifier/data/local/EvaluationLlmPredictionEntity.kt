package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.EvaluationLlmPrediction
import com.screen.classifier.domain.LlmParseStatus

@Entity(
    tableName = "evaluation_llm_predictions",
    foreignKeys = [
        ForeignKey(
            entity = EvaluationRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EvaluationDatasetEntity::class,
            parentColumns = ["id"],
            childColumns = ["dataset_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EvaluationUnitEntity::class,
            parentColumns = ["id"],
            childColumns = ["unit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["run_id"]),
        Index(value = ["dataset_id"]),
        Index(value = ["unit_id"]),
        Index(value = ["run_id", "unit_id"], unique = true),
    ],
)
data class EvaluationLlmPredictionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "run_id")
    val runId: Long,
    @ColumnInfo(name = "dataset_id")
    val datasetId: Long,
    @ColumnInfo(name = "unit_id")
    val unitId: Long,
    @ColumnInfo(name = "predicted_code")
    val predictedCode: String?,
    @ColumnInfo(name = "predicted_label")
    val predictedLabel: String?,
    @ColumnInfo(name = "raw_output")
    val rawOutput: String,
    @ColumnInfo(name = "parse_status")
    val parseStatus: String,
    @ColumnInfo(name = "scored_at_millis")
    val scoredAtMillis: Long,
    /** Written by [ClassProbabilityListCodec]. Null when the model gave no probabilities. */
    @ColumnInfo(name = "class_probabilities")
    val classProbabilities: String? = null,
) {
    fun toDomain(): EvaluationLlmPrediction = EvaluationLlmPrediction(
        id = id,
        runId = runId,
        datasetId = datasetId,
        unitId = unitId,
        predictedCode = predictedCode,
        predictedLabel = predictedLabel,
        rawOutput = rawOutput,
        parseStatus = LlmParseStatus.fromStorageValue(parseStatus),
        scoredAtMillis = scoredAtMillis,
        classProbabilities = ClassProbabilityListCodec.decode(classProbabilities),
    )
}

package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.ContentUnitLlmPrediction
import com.screen.classifier.domain.LlmParseStatus

@Entity(
    tableName = "content_unit_llm_predictions",
    foreignKeys = [
        ForeignKey(
            entity = SessionClassificationRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["run_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ContentUnitEntity::class,
            parentColumns = ["id"],
            childColumns = ["content_unit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["run_id"]),
        Index(value = ["session_id"]),
        Index(value = ["content_unit_id"]),
        Index(value = ["run_id", "content_unit_id"], unique = true),
    ],
)
data class ContentUnitLlmPredictionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "run_id")
    val runId: Long,
    @ColumnInfo(name = "session_id")
    val sessionId: Long,
    @ColumnInfo(name = "content_unit_id")
    val contentUnitId: Long,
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
    fun toDomain(): ContentUnitLlmPrediction = ContentUnitLlmPrediction(
        id = id,
        runId = runId,
        sessionId = sessionId,
        contentUnitId = contentUnitId,
        predictedCode = predictedCode,
        predictedLabel = predictedLabel,
        rawOutput = rawOutput,
        parseStatus = LlmParseStatus.fromStorageValue(parseStatus),
        scoredAtMillis = scoredAtMillis,
        classProbabilities = ClassProbabilityListCodec.decode(classProbabilities),
    )
}

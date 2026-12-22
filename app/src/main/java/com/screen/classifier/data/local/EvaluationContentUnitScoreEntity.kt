package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.EvaluationScore

@Entity(
    tableName = "evaluation_content_unit_scores",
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
            entity = ContentUnitEntity::class,
            parentColumns = ["id"],
            childColumns = ["content_unit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["run_id"]),
        Index(value = ["dataset_id"]),
        Index(value = ["content_unit_id"]),
        Index(value = ["run_id", "content_unit_id", "label"], unique = true),
    ],
)
data class EvaluationContentUnitScoreEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "run_id")
    val runId: Long,
    @ColumnInfo(name = "dataset_id")
    val datasetId: Long,
    @ColumnInfo(name = "content_unit_id")
    val contentUnitId: Long,
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "probability")
    val probability: Float,
    @ColumnInfo(name = "scored_at_millis")
    val scoredAtMillis: Long,
) {
    fun toDomain(): EvaluationScore = EvaluationScore(
        id = id,
        runId = runId,
        datasetId = datasetId,
        unitId = contentUnitId,
        label = label,
        probability = probability,
        scoredAtMillis = scoredAtMillis,
    )
}

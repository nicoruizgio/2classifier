package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.EvaluationScore

@Entity(
    tableName = "evaluation_scores",
    foreignKeys = [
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
        Index(value = ["dataset_id"]),
        Index(value = ["unit_id", "label"], unique = true),
    ],
)
data class EvaluationScoreEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "dataset_id")
    val datasetId: Long,
    @ColumnInfo(name = "unit_id")
    val unitId: Long,
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "probability")
    val probability: Float,
    @ColumnInfo(name = "scored_at_millis")
    val scoredAtMillis: Long,
) {
    fun toDomain(): EvaluationScore = EvaluationScore(
        id = id,
        datasetId = datasetId,
        unitId = unitId,
        label = label,
        probability = probability,
        scoredAtMillis = scoredAtMillis,
    )
}

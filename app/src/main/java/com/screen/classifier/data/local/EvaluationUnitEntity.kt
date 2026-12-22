package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.EvaluationUnit

@Entity(
    tableName = "evaluation_units",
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
    ],
)
data class EvaluationUnitEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "dataset_id")
    val datasetId: Long,
    @ColumnInfo(name = "row_index")
    val rowIndex: Int,
    @ColumnInfo(name = "text")
    val text: String,
    @ColumnInfo(name = "ground_truth_labels")
    val groundTruthLabels: String,
    @ColumnInfo(name = "is_labeled", defaultValue = "1")
    val isLabeled: Boolean = true,
) {
    fun toDomain(): EvaluationUnit = EvaluationUnit(
        id = id,
        datasetId = datasetId,
        rowIndex = rowIndex,
        text = text,
        groundTruthLabels = if (isLabeled) LabelListCodec.decode(groundTruthLabels) else emptyList(),
        isLabeled = isLabeled,
    )
}

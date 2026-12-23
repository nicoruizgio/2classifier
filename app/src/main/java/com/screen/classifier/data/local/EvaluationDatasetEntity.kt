package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.screen.classifier.domain.EvaluationClassificationStatus
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationDatasetSourceType

@Entity(tableName = "evaluation_datasets")
data class EvaluationDatasetEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "source_file_name")
    val sourceFileName: String?,
    @ColumnInfo(name = "imported_at_millis")
    val importedAtMillis: Long,
    @ColumnInfo(name = "candidate_labels")
    val candidateLabels: String,
    @ColumnInfo(name = "hypothesis_template")
    val hypothesisTemplate: String,
    @ColumnInfo(name = "classification_status")
    val classificationStatus: String,
    @ColumnInfo(name = "classified_unit_count")
    val classifiedUnitCount: Int = 0,
    @ColumnInfo(name = "classified_at_millis")
    val classifiedAtMillis: Long? = null,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "source_type", defaultValue = "'CSV'")
    val sourceType: String = EvaluationDatasetSourceType.CSV.name,
)

data class EvaluationDatasetWithUnitCount(
    @ColumnInfo(name = "id")
    val id: Long,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "source_file_name")
    val sourceFileName: String?,
    @ColumnInfo(name = "imported_at_millis")
    val importedAtMillis: Long,
    @ColumnInfo(name = "candidate_labels")
    val candidateLabels: String,
    @ColumnInfo(name = "hypothesis_template")
    val hypothesisTemplate: String,
    @ColumnInfo(name = "classification_status")
    val classificationStatus: String,
    @ColumnInfo(name = "classified_unit_count")
    val classifiedUnitCount: Int,
    @ColumnInfo(name = "classified_at_millis")
    val classifiedAtMillis: Long?,
    @ColumnInfo(name = "last_error")
    val lastError: String?,
    @ColumnInfo(name = "source_type")
    val sourceType: String,
    @ColumnInfo(name = "unit_count")
    val unitCount: Int,
    @ColumnInfo(name = "labeled_unit_count")
    val labeledUnitCount: Int,
    @ColumnInfo(name = "session_count")
    val sessionCount: Int,
    @ColumnInfo(name = "has_results")
    val hasResults: Boolean,
) {
    fun toDomain(): EvaluationDataset = EvaluationDataset(
        id = id,
        name = name,
        sourceFileName = sourceFileName,
        importedAtMillis = importedAtMillis,
        unitCount = unitCount,
        candidateLabels = LabelListCodec.decode(candidateLabels),
        hypothesisTemplate = hypothesisTemplate,
        classificationStatus = EvaluationClassificationStatus.fromStorageValue(classificationStatus),
        classifiedUnitCount = classifiedUnitCount,
        classifiedAtMillis = classifiedAtMillis,
        lastError = lastError,
        sourceType = EvaluationDatasetSourceType.fromStorageValue(sourceType),
        sessionCount = sessionCount,
        labeledUnitCount = labeledUnitCount,
        hasResults = hasResults,
    )
}

internal object LabelListCodec {
    private const val DELIMITER = "\u001F"

    fun encode(labels: List<String>): String =
        labels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(DELIMITER)

    fun decode(encoded: String): List<String> =
        if (encoded.isEmpty()) {
            emptyList()
        } else {
            encoded.split(DELIMITER).filter { it.isNotEmpty() }
        }
}

package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.SessionClassificationStatus

@Entity(
    tableName = "session_classification_runs",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["session_id"]),
    ],
)
data class SessionClassificationRunEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "session_id")
    val sessionId: Long,
    @ColumnInfo(name = "model_name")
    val modelName: String,
    @ColumnInfo(name = "hypothesis_template")
    val hypothesisTemplate: String,
    @ColumnInfo(name = "labels")
    val labels: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "processed_units")
    val processedUnits: Int = 0,
    @ColumnInfo(name = "total_units")
    val totalUnits: Int = 0,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "completed_at_millis")
    val completedAtMillis: Long? = null,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "backend_type", defaultValue = "'ONNX'")
    val backendType: String = ClassifierBackendType.ONNX.name,
    @ColumnInfo(name = "prompt_id")
    val promptId: Long? = null,
    @ColumnInfo(name = "prompt_name")
    val promptName: String? = null,
    @ColumnInfo(name = "prompt_instructions")
    val promptInstructions: String? = null,
    @ColumnInfo(name = "prompt_classes_encoded", defaultValue = "''")
    val promptClassesEncoded: String = "",
    @ColumnInfo(name = "negative_class_label")
    val negativeClassLabel: String? = null,
) {
    fun toDomain(): SessionClassificationRun = SessionClassificationRun(
        id = id,
        sessionId = sessionId,
        modelName = modelName,
        hypothesisTemplate = hypothesisTemplate,
        labels = LabelListCodec.decode(labels),
        status = SessionClassificationStatus.fromStorageValue(status),
        processedUnits = processedUnits,
        totalUnits = totalUnits,
        createdAtMillis = createdAtMillis,
        completedAtMillis = completedAtMillis,
        lastError = lastError,
        backendType = ClassifierBackendType.fromStorageValue(backendType),
        promptId = promptId,
        promptName = promptName,
        promptInstructions = promptInstructions,
        promptClasses = PromptClassListCodec.decode(promptClassesEncoded),
        negativeClassLabel = negativeClassLabel,
    )
}

package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptClass

@Entity(tableName = "classification_prompts")
data class ClassificationPromptEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "instructions")
    val instructions: String,
    @ColumnInfo(name = "negative_class_label")
    val negativeClassLabel: String? = null,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long,
)

@Entity(
    tableName = "classification_prompt_classes",
    foreignKeys = [
        ForeignKey(
            entity = ClassificationPromptEntity::class,
            parentColumns = ["id"],
            childColumns = ["prompt_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["prompt_id"]),
        Index(value = ["prompt_id", "sort_order"], unique = true),
    ],
)
data class ClassificationPromptClassEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "prompt_id")
    val promptId: Long,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "code")
    val code: String,
)

data class ClassificationPromptWithClasses(
    @Embedded
    val prompt: ClassificationPromptEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "prompt_id",
    )
    val classes: List<ClassificationPromptClassEntity>,
) {
    fun toDomain(): ClassificationPrompt = ClassificationPrompt(
        id = prompt.id,
        name = prompt.name,
        instructions = prompt.instructions,
        classes = classes
            .sortedBy { it.sortOrder }
            .map { ClassificationPromptClass(label = it.label, code = it.code) },
        negativeClassLabel = prompt.negativeClassLabel,
        createdAtMillis = prompt.createdAtMillis,
        updatedAtMillis = prompt.updatedAtMillis,
    )
}

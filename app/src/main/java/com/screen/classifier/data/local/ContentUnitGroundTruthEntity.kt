package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.ContentUnitGroundTruth

@Entity(
    tableName = "content_unit_ground_truth",
    foreignKeys = [
        ForeignKey(
            entity = ContentUnitEntity::class,
            parentColumns = ["id"],
            childColumns = ["content_unit_id"],
            onDelete = ForeignKey.CASCADE,
        ),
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
data class ContentUnitGroundTruthEntity(
    @PrimaryKey
    @ColumnInfo(name = "content_unit_id")
    val contentUnitId: Long,
    @ColumnInfo(name = "session_id")
    val sessionId: Long,
    @ColumnInfo(name = "labels")
    val labels: String,
    @ColumnInfo(name = "labeled_at_millis")
    val labeledAtMillis: Long,
) {
    fun toDomain(): ContentUnitGroundTruth = ContentUnitGroundTruth(
        contentUnitId = contentUnitId,
        sessionId = sessionId,
        labels = LabelListCodec.decode(labels),
        labeledAtMillis = labeledAtMillis,
    )
}

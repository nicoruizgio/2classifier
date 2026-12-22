package com.screen.classifier.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit

@Entity(
    tableName = "content_units",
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
data class ContentUnitEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "session_id")
    val sessionId: Long,
    @ColumnInfo(name = "content_type")
    val contentType: String,
    @ColumnInfo(name = "text")
    val text: String,
    @ColumnInfo(name = "author_handle")
    val authorHandle: String?,
    @ColumnInfo(name = "is_sponsored")
    val isSponsored: Boolean,
    @ColumnInfo(name = "captured_at_millis")
    val capturedAtMillis: Long,
) {
    fun toDomain(): ContentUnit = ContentUnit(
        id = id,
        sessionId = sessionId,
        contentType = ContentType.fromStorageValue(contentType),
        text = text,
        authorHandle = authorHandle,
        isSponsored = isSponsored,
        capturedAtMillis = capturedAtMillis,
    )
}

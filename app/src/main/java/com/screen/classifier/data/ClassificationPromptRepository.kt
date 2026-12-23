package com.screen.classifier.data

import com.screen.classifier.data.local.ClassificationPromptClassEntity
import com.screen.classifier.data.local.ClassificationPromptDao
import com.screen.classifier.data.local.ClassificationPromptEntity
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassificationPromptDraft
import com.screen.classifier.domain.ClassificationPromptValidator
import com.screen.classifier.domain.Clock
import com.screen.classifier.domain.SystemClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ClassificationPromptRepository(
    private val dao: ClassificationPromptDao,
    private val clock: Clock = SystemClock,
) {

    fun observePrompts(): Flow<List<ClassificationPrompt>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observePrompt(promptId: Long): Flow<ClassificationPrompt?> =
        dao.observeById(promptId).map { it?.toDomain() }

    suspend fun getAllPrompts(): List<ClassificationPrompt> =
        dao.getAll().map { it.toDomain() }

    suspend fun getPrompt(promptId: Long): ClassificationPrompt? =
        dao.getById(promptId)?.toDomain()

    suspend fun createPrompt(draft: ClassificationPromptDraft): ClassificationPrompt {
        val valid = ClassificationPromptValidator.requireValid(draft)
        val now = clock.nowMillis()
        val promptEntity = ClassificationPromptEntity(
            name = valid.name,
            instructions = valid.instructions,
            negativeClassLabel = valid.negativeClassLabel,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        val classEntities = valid.classes.mapIndexed { index, entry ->
            ClassificationPromptClassEntity(
                promptId = 0L,
                sortOrder = index,
                label = entry.label,
                code = entry.code,
            )
        }
        val promptId = dao.insertPromptWithClasses(promptEntity, classEntities)
        return ClassificationPrompt(
            id = promptId,
            name = valid.name,
            instructions = valid.instructions,
            classes = valid.classes,
            negativeClassLabel = valid.negativeClassLabel,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
    }

    suspend fun updatePrompt(
        promptId: Long,
        draft: ClassificationPromptDraft,
    ): ClassificationPrompt {
        val valid = ClassificationPromptValidator.requireValid(draft)
        val existing = dao.getById(promptId)
            ?: throw IllegalArgumentException("Classification Prompt $promptId not found.")
        val now = clock.nowMillis()
        val updatedEntity = existing.prompt.copy(
            name = valid.name,
            instructions = valid.instructions,
            negativeClassLabel = valid.negativeClassLabel,
            updatedAtMillis = now,
        )
        val classEntities = valid.classes.mapIndexed { index, entry ->
            ClassificationPromptClassEntity(
                promptId = promptId,
                sortOrder = index,
                label = entry.label,
                code = entry.code,
            )
        }
        val updated = dao.updatePromptWithClasses(updatedEntity, classEntities)
        if (!updated) {
            throw IllegalArgumentException("Classification Prompt $promptId not found.")
        }
        return ClassificationPrompt(
            id = promptId,
            name = valid.name,
            instructions = valid.instructions,
            classes = valid.classes,
            negativeClassLabel = valid.negativeClassLabel,
            createdAtMillis = existing.prompt.createdAtMillis,
            updatedAtMillis = now,
        )
    }

    suspend fun deletePrompt(promptId: Long) {
        dao.deletePromptById(promptId)
    }
}

package com.screen.classifier.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ClassificationPromptDao {

    @Transaction
    @Query("SELECT * FROM classification_prompts ORDER BY updated_at_millis DESC, id DESC")
    fun observeAll(): Flow<List<ClassificationPromptWithClasses>>

    @Transaction
    @Query("SELECT * FROM classification_prompts WHERE id = :promptId")
    fun observeById(promptId: Long): Flow<ClassificationPromptWithClasses?>

    @Transaction
    @Query("SELECT * FROM classification_prompts ORDER BY updated_at_millis DESC, id DESC")
    suspend fun getAll(): List<ClassificationPromptWithClasses>

    @Transaction
    @Query("SELECT * FROM classification_prompts WHERE id = :promptId")
    suspend fun getById(promptId: Long): ClassificationPromptWithClasses?

    @Insert
    suspend fun insertPrompt(entity: ClassificationPromptEntity): Long

    @Update
    suspend fun updatePrompt(entity: ClassificationPromptEntity): Int

    @Insert
    suspend fun insertClasses(entities: List<ClassificationPromptClassEntity>)

    @Query("DELETE FROM classification_prompt_classes WHERE prompt_id = :promptId")
    suspend fun deleteClassesForPrompt(promptId: Long)

    @Query("DELETE FROM classification_prompts WHERE id = :promptId")
    suspend fun deletePromptById(promptId: Long): Int

    @Transaction
    suspend fun insertPromptWithClasses(
        prompt: ClassificationPromptEntity,
        classes: List<ClassificationPromptClassEntity>,
    ): Long {
        val promptId = insertPrompt(prompt)
        insertClasses(classes.map { it.copy(promptId = promptId) })
        return promptId
    }

    @Transaction
    suspend fun updatePromptWithClasses(
        prompt: ClassificationPromptEntity,
        classes: List<ClassificationPromptClassEntity>,
    ): Boolean {
        val updatedRows = updatePrompt(prompt)
        if (updatedRows == 0) return false
        deleteClassesForPrompt(prompt.id)
        insertClasses(classes.map { it.copy(promptId = prompt.id) })
        return true
    }
}

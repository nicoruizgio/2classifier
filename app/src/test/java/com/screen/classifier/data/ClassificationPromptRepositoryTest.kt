package com.screen.classifier.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.screen.classifier.data.local.AppDatabase
import com.screen.classifier.domain.ClassificationPromptClass
import com.screen.classifier.domain.ClassificationPromptDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClassificationPromptRepositoryTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: ClassificationPromptRepository
    private var nowMillis: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ClassificationPromptRepository(
            dao = database.classificationPromptDao(),
            clock = { nowMillis },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun createsReadsUpdatesAndDeletesPromptsPreservingClassOrderAndTimestamps() = runTest {
        val created = repository.createPrompt(
            ClassificationPromptDraft(
                name = "  Political Coding  ",
                instructions = "Classify whether the post is political.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("non-political", "2"),
                ),
                negativeClassLabel = "non-political",
            ),
        )

        assertTrue(created.id > 0L)
        assertEquals("Political Coding", created.name)
        assertEquals(1_700_000_000_000L, created.createdAtMillis)
        assertEquals(1_700_000_000_000L, created.updatedAtMillis)
        assertEquals("non-political", created.negativeClassLabel)
        assertEquals(
            listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("non-political", "2"),
            ),
            created.classes,
        )

        val fetched = repository.getPrompt(created.id)
        assertEquals(created, fetched)
        assertEquals(listOf(created), repository.observePrompts().first())
        assertEquals(created, repository.observePrompt(created.id).first())

        nowMillis = 1_700_000_060_000L
        val updated = repository.updatePrompt(
            promptId = created.id,
            draft = ClassificationPromptDraft(
                name = "Topic Coding",
                instructions = "Assign the primary topic:\n{{text}}",
                classes = listOf(
                    ClassificationPromptClass("commercial", "C"),
                    ClassificationPromptClass("political", "P"),
                    ClassificationPromptClass("personal", "N"),
                ),
                negativeClassLabel = null,
            ),
        )

        assertEquals(created.id, updated.id)
        assertEquals("Topic Coding", updated.name)
        assertEquals(1_700_000_000_000L, updated.createdAtMillis)
        assertEquals(1_700_000_060_000L, updated.updatedAtMillis)
        assertNull(updated.negativeClassLabel)
        assertEquals(
            listOf(
                ClassificationPromptClass("commercial", "C"),
                ClassificationPromptClass("political", "P"),
                ClassificationPromptClass("personal", "N"),
            ),
            updated.classes,
        )
        assertEquals(updated, repository.getPrompt(created.id))

        repository.deletePrompt(created.id)
        assertNull(repository.getPrompt(created.id))
        assertTrue(repository.getAllPrompts().isEmpty())
        assertTrue(repository.observePrompts().first().isEmpty())
    }

    @Test
    fun ordersPromptsByMostRecentlyUpdatedFirst() = runTest {
        val first = repository.createPrompt(
            ClassificationPromptDraft(
                name = "First",
                instructions = "Classify.",
                classes = listOf(
                    ClassificationPromptClass("a", "1"),
                    ClassificationPromptClass("b", "2"),
                ),
            ),
        )
        nowMillis += 10_000L
        val second = repository.createPrompt(
            ClassificationPromptDraft(
                name = "Second",
                instructions = "Classify.",
                classes = listOf(
                    ClassificationPromptClass("x", "1"),
                    ClassificationPromptClass("y", "2"),
                ),
            ),
        )

        assertEquals(listOf(second.id, first.id), repository.getAllPrompts().map { it.id })

        nowMillis += 10_000L
        repository.updatePrompt(first.id, first.toDraft().copy(name = "First Updated"))
        assertEquals(listOf(first.id, second.id), repository.observePrompts().first().map { it.id })
    }

    @Test
    fun rejectsInvalidPromptOnCreateAndUpdate() = runTest {
        val invalidDraft = ClassificationPromptDraft(
            name = "Invalid",
            instructions = "Classify.",
            classes = listOf(
                ClassificationPromptClass("political", "1"),
                ClassificationPromptClass("other", "1"),
            ),
        )

        var createFailed = false
        try {
            repository.createPrompt(invalidDraft)
        } catch (_: IllegalArgumentException) {
            createFailed = true
        }
        assertTrue(createFailed)
        assertTrue(repository.getAllPrompts().isEmpty())

        val valid = repository.createPrompt(
            ClassificationPromptDraft(
                name = "Valid",
                instructions = "Classify.",
                classes = listOf(
                    ClassificationPromptClass("political", "1"),
                    ClassificationPromptClass("other", "2"),
                ),
            ),
        )

        var updateFailed = false
        try {
            repository.updatePrompt(valid.id, invalidDraft)
        } catch (_: IllegalArgumentException) {
            updateFailed = true
        }
        assertTrue(updateFailed)
        assertEquals("Valid", repository.getPrompt(valid.id)?.name)
    }
}

package com.screen.classifier.classification

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

sealed interface ClassificationOutcome {
    data object Completed : ClassificationOutcome

    data class Failed(val errorMessage: String) : ClassificationOutcome

    /** The run had already ended, for example because the researcher cancelled it. */
    data object AlreadyEnded : ClassificationOutcome
}

/**
 * The Classification Runs of one kind of target, from request to end.
 *
 * Only [cancel] and a newer [request] cancel a run. If its worker is stopped for any other reason,
 * such as Android's time limit or the app dying, the run stays in progress, and [execute] resumes it
 * from the first unit without a result.
 *
 * Use one instance per kind of target: it keeps two workers from executing the same run at once.
 */
class ClassificationRuns(
    private val store: ClassificationRunStore,
    private val engines: ClassifierEngines,
    private val queue: ClassificationWorkQueue,
) {
    private val executionLocks = ConcurrentHashMap<Long, Mutex>()

    /** Queues a new run, replacing any run of the same target still in progress. Returns its id. */
    suspend fun request(targetId: Long, configuration: ClassifierConfiguration): Long {
        val runId = store.createQueuedRun(
            targetId = targetId,
            configuration = configuration,
            totalUnits = store.getUnits(targetId).size,
        )
        queue.enqueue(targetId, runId)
        return runId
    }

    suspend fun cancel(targetId: Long) {
        // First, so that the stopping worker finds its run cancelled instead of requeuing it.
        store.cancelRunsInProgress(targetId)
        queue.cancel(targetId)
    }

    /** Called by workers only. */
    suspend fun execute(runId: Long): ClassificationOutcome =
        // A restarted worker waits here until the stopped one has finished its last unit.
        executionLocks.computeIfAbsent(runId) { Mutex() }.withLock {
            val run = store.getRun(runId)
                ?: return ClassificationOutcome.Failed("Classification Run #$runId not found.")
            if (!run.isInProgress) return ClassificationOutcome.AlreadyEnded

            try {
                classifyRemainingUnits(run)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { store.requeueRun(runId) }
                throw cancelled
            } catch (error: Exception) {
                fail(run, error)
            }
        }

    private suspend fun classifyRemainingUnits(run: StoredClassificationRun): ClassificationOutcome {
        // The app may have died while the run was RUNNING, and loading the model can take a while.
        store.requeueRun(run.id)

        val units = store.getUnits(run.targetId)
        if (units.isEmpty()) return fail(run, IllegalStateException("There are no units to classify."))
        val classifiedUnitIds = store.getClassifiedUnitIds(run.id)
        val remainingUnits = units.filterNot { it.id in classifiedUnitIds }
        if (remainingUnits.isEmpty()) return complete(run)

        val classifier = engines.prepare(run.configuration).getOrElse { return fail(run, it) }
        var processedUnits = units.size - remainingUnits.size
        if (processedUnits > 0) {
            findModelChange(run, classifier)?.let { return fail(run, IllegalStateException(it)) }
        }

        if (!store.startRun(run.id, classifier.modelName, processedUnits, units.size)) {
            return ClassificationOutcome.AlreadyEnded
        }
        for (unit in remainingUnits) {
            currentCoroutineContext().ensureActive()
            val result = classifier.classify(unit.text).getOrElse { return fail(run, it) }
            currentCoroutineContext().ensureActive()
            processedUnits++
            store.recordResult(run, unit.id, result, processedUnits)
        }
        return complete(run)
    }

    /** Why an interrupted run cannot resume with [classifier], or null if it has the model of the stored results. */
    private suspend fun findModelChange(run: StoredClassificationRun, classifier: PreparedClassifier): String? {
        val recordedModelName = run.configuration.modelName
        val importedAtMillis = classifier.modelImportedAtMillis
        val firstResultAtMillis = store.getFirstResultMillis(run.id)
        val change = when {
            classifier.modelName != recordedModelName ->
                "The model changed from $recordedModelName to ${classifier.modelName}"
            // Same name, but this file did not exist yet when the run got its first result.
            importedAtMillis != null && firstResultAtMillis != null && importedAtMillis > firstResultAtMillis ->
                "The model file of $recordedModelName was replaced"
            else -> return null
        }
        return "$change while this run was interrupted. Start a new run to use the new model."
    }

    private suspend fun complete(run: StoredClassificationRun): ClassificationOutcome =
        if (store.completeRun(run.id)) ClassificationOutcome.Completed else ClassificationOutcome.AlreadyEnded

    private suspend fun fail(run: StoredClassificationRun, error: Throwable): ClassificationOutcome {
        if (error is CancellationException) throw error
        val message = error.message?.takeIf { it.isNotBlank() }
            ?: "Classification failed (${error.javaClass.simpleName})"
        val failed = withContext(NonCancellable) { store.failRun(run.id, message) }
        return if (failed) ClassificationOutcome.Failed(message) else ClassificationOutcome.AlreadyEnded
    }
}
